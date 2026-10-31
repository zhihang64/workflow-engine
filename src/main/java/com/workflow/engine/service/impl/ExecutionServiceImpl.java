package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.engine.DagScheduler;
import com.workflow.engine.engine.ExecutionContext;
import com.workflow.engine.engine.ExecutionListener;
import com.workflow.engine.mapper.*;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.*;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import com.workflow.engine.service.ExecutionService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 执行服务实现：读定义 → 建执行记录 → 调度 → 落库收尾。
 *
 * <p><b>本类解决的核心问题</b>：{@link DagScheduler} 完全不认识数据库，
 * 它跑完只会在内存里留一个终态。要让「这次执行」在库里留下痕迹，必须有人在旁边看着 ——
 * 本类就是那个「看着的人」，通过实现 {@link ExecutionListener} 把节点状态变化写进库。
 *
 * <p><b>落库时机（三处，缺一处库里就会留下错误状态）</b>：
 * <table border="1">
 *   <tr><th>时机</th><th>写入什么</th><th>漏了会怎样</th></tr>
 *   <tr><td>调度前</td><td>1 条 {@code workflow_executions}(RUNNING) + N 条 {@code node_executions}(PENDING)</td>
 *       <td>没有执行记录，历史查不到</td></tr>
 *   <tr><td>节点开始/结束</td><td>UPDATE 节点记录为 RUNNING / 终态</td>
 *       <td>库里看不到进度，永远停在 PENDING</td></tr>
 *   <tr><td>调度后（含异常路径）</td><td>UPDATE 执行记录为终态 + finishedAt + durationMs</td>
 *       <td>库里留下永远 RUNNING 的记录（状态黑洞）</td></tr>
 * </table>
 *
 * <p><b>为什么整个方法不加 {@code @Transactional}</b>：
 * 一次执行包含真实的 LLM 调用，可能持续几十秒甚至更久。若整段包在一个事务里，
 * 数据库连接会被长期占用，且「执行到一半时的进度」对其它连接不可见。
 * 执行记录属于<b>审计流水</b>，它的语义是「发生过什么就记什么」，天然不适合回滚 ——
 * 失败也应该留下痕迹。因此每步各自提交。
 */
@Slf4j
@Service
public class ExecutionServiceImpl implements ExecutionService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowEdgeMapper edgeMapper;
    private final WorkflowExecutionMapper executionMapper;
    private final NodeExecutionMapper nodeExecutionMapper;
    private final DagScheduler scheduler;
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入。七个依赖全部是 final，装配后不可变 —— 比字段注入更安全，
     * 也让「本类需要什么」一眼可见。
     */
    public ExecutionServiceImpl(WorkflowDefinitionMapper definitionMapper,
                                WorkflowNodeMapper nodeMapper,
                                WorkflowEdgeMapper edgeMapper,
                                WorkflowExecutionMapper executionMapper,
                                NodeExecutionMapper nodeExecutionMapper,
                                DagScheduler scheduler,
                                ObjectMapper objectMapper) {
        this.definitionMapper = definitionMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.executionMapper = executionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.scheduler = scheduler;
        this.objectMapper = objectMapper;
    }

    @Override
    public Long startExecution(Long workflowId, Map<String, Object> input) {
        // ===== 第 1 步：入参校验 =====
        if (workflowId == null) {
            throw new IllegalArgumentException("workflowId 不能为 null");
        }

        // ===== 第 2 步：读工作流定义 =====
        // 定义不存在就直接抛。这是「调用方用错了」，不是「执行失败」——
        // 所以抛异常而不是返回一个失败的 executionId。
        WorkflowDefinition definition = definitionMapper.selectById(workflowId);
        if (definition == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + workflowId);
        }

        // ===== 第 3 步：读节点与边 =====
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法执行：id=" + workflowId);
        }
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, workflowId));

        // ===== 第 4 步：建执行记录（RUNNING）=====
        // 状态直接给 RUNNING：本方法同步执行，插入后立刻开始跑，中间不存在空窗。
        WorkflowExecution execution = new WorkflowExecution();
        execution.setWorkflowId(workflowId);
        execution.setStatus(NodeStatus.RUNNING.name());
        execution.setInput(toJson(input));
        execution.setStartedAt(LocalDateTime.now());
        executionMapper.insert(execution);

        // insert 之后 MP 会把自增主键回填到实体上，直接取 id。
        Long executionId = execution.getId();

        // ===== 第 5 步：为每个节点预建一条明细（PENDING）=====
        // 预建而不是「节点开始跑时再插入」：
        //  ① 监听器只做 UPDATE，不关心 INSERT；
        //  ② 执行一开始库里就能看到「这次执行一共有哪些节点」。
        Map<String, Long> nodeExecIds = new HashMap<>(nodes.size());
        for (WorkflowNode node : nodes) {
            NodeExecution record = new NodeExecution();
            record.setExecutionId(executionId);
            record.setNodeId(node.getId());
            record.setNodeKey(node.getNodeKey());
            record.setNodeType(node.getNodeType());   // 类型快照
            record.setStatus(NodeStatus.PENDING.name());
            record.setRetryCount(0);                  // M1 不重试
            nodeExecutionMapper.insert(record);
            nodeExecIds.put(node.getNodeKey(), record.getId());
        }

        // ===== 第 6 步：调度 =====
        RecordingListener listener = new RecordingListener(nodeExecIds);
        ExecutionContext ctx = new ExecutionContext(input == null ? Map.of() : input);

        NodeStatus finalStatus;
        try {
            finalStatus = scheduler.schedule(nodes, edges, ctx, listener);

        } catch (RuntimeException e) {
            // 这条 catch 不能省。schedule 抛异常只有两种可能：
            //   ① 调用方给的图不合法（有环 / 边指向不存在的节点 / 类型没执行器）
            //   ② 参数为 null
            // 都是「根本没跑起来」。但第 4 步已插入一条 RUNNING 记录 ——
            // 不收尾的话，库里就留下一条永远 RUNNING 的记录。
            log.warn("工作流调度失败，执行记录将收尾为 FAILED：executionId={}", executionId, e);
            cancelPendingDetails(executionId);
            finish(execution, ctx, nodes, NodeStatus.FAILED, e.getMessage());
            throw e;
        }

        // ===== 第 7 步：正常收尾 =====
        // 失败原因从监听器取 —— 它记录了第一个失败节点，比 schedule 的返回值更有信息量。
        finish(execution, ctx, nodes, finalStatus, listener.firstErrorMessage());
        log.info("工作流执行结束：executionId={}, status={}, 耗时={}ms",
                executionId, finalStatus, execution.getDurationMs());
        return executionId;
    }

    /**
     * 收尾：把执行记录更新成终态。
     */
    private void finish(WorkflowExecution execution, ExecutionContext ctx, List<WorkflowNode> nodes,
                        NodeStatus status, String errorMessage) {
        LocalDateTime now = LocalDateTime.now();

        // 只 set 需要改的字段，其余留 null —— MP 的 updateById 默认只更新非 null 字段。
        execution.setStatus(status.name());
        execution.setErrorMessage(errorMessage);
        execution.setFinishedAt(now);
        if (execution.getStartedAt() != null) {
            execution.setDurationMs((int) Duration.between(execution.getStartedAt(), now).toMillis());
        }

        // 最终输出取 END 节点的输出 —— END 是整条链路的出口。
        // 刻意用显式循环而不是 stream：stream 中间操作惰性，异常堆栈指向终端操作那行，看不出哪一步炸的。
        String output = null;
        for (WorkflowNode node : nodes) {
            if (!NodeType.END.name().equals(node.getNodeType())) {
                continue;
            }
            String endKey = node.getNodeKey();
            // 防 ConcurrentHashMap.get(null) 抛 NPE。
            NodeResult endResult = endKey == null ? null : ctx.getOutput(endKey);
            if (endResult != null) {
                output = endResult.output();
                break;
            }
        }
        execution.setOutput(toJsonColumn(output));

        executionMapper.updateById(execution);
    }

    /**
     * 把某次执行里所有仍是 {@code PENDING} 的节点明细统一标为 {@code CANCELLED}。
     *
     * <p>{@link DagScheduler} 正常返回 FAILED 时，已通过监听器把没轮到的节点标成 CANCELLED；
     * 但如果它直接抛异常（图有环、边指向不存在的节点、某类型没执行器），监听器一次都不会被触发，
     * 库里这些明细会全是 PENDING —— 状态看起来像「还在排队」，实际这次执行已经失败了。
     */
    private void cancelPendingDetails(Long executionId) {
        NodeExecution update = new NodeExecution();
        update.setStatus(NodeStatus.CANCELLED.name());
        update.setErrorMessage("工作流未正常启动，本节点未执行");
        nodeExecutionMapper.update(update,
                Wrappers.<NodeExecution>lambdaUpdate()
                        .eq(NodeExecution::getExecutionId, executionId)
                        // 必须带这个条件：只动 PENDING 的，无差别覆盖会把已成功的记录改坏。
                        .eq(NodeExecution::getStatus, NodeStatus.PENDING.name()));
    }

    /**
     * 把「节点产出的纯文本」转换成 JSON 列能接受的合法 JSON 值。
     *
     * <p>{@code node_executions.output} 与 {@code workflow_executions.output} 列类型是 MySQL 的
     * {@code JSON}，不是文本列。节点产出（尤其 LLM 回复）是普通字符串，直接写会被数据库拒收：
     * <pre>
     * Data truncation: Invalid JSON text: "Invalid value." at position 1 in value for column 'node_executions.output'
     * </pre>
     *
     * <p>策略：能当 JSON 用就当 JSON（原样存，保留结构），不能就包成 JSON 字符串。
     */
    private String toJsonColumn(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            objectMapper.readTree(raw);   // 能解析 → 本身就是合法 JSON
            return raw;
        } catch (Exception e) {
            return toJson(raw);           // 纯文本 → 包成 JSON 字符串
        }
    }

    /**
     * 把对象序列化成 JSON 字符串，供 JSON 列存储。
     *
     * <p>Jackson 3 的 {@code writeValueAsString} 抛非受检异常，但捕获后包成
     * {@code IllegalArgumentException} 能让错误语义更清楚。
     */
    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("input 无法序列化为 JSON：" + e.getMessage(), e);
        }
    }

    /**
     * 落库监听器：把调度器广播的节点状态变化写进 {@code node_executions}。
     *
     * <p>写成内部类而不是独立 Bean：它必须绑定「这一次执行」的
     * {@code nodeKey → 明细 id} 映射，状态天然属于调用而非应用。
     */
    private class RecordingListener implements ExecutionListener {

        /** nodeKey → node_executions.id，由 {@link #startExecution} 预建时填好。 */
        private final Map<String, Long> nodeExecIds;

        /** nodeKey → 该节点开始执行的时刻，用于算单节点耗时。 */
        private final Map<String, LocalDateTime> startedAt = new HashMap<>();

        /**
         * 第一个失败节点的错误描述，供工作流级记录使用。
         *
         * <p>M1 是串行调度，只有一个线程写它，不加同步也安全。
         * M2 改层内并行后必须加同步。
         */
        private String firstErrorMessage;

        RecordingListener(Map<String, Long> nodeExecIds) {
            this.nodeExecIds = nodeExecIds;
        }

        /**
         * 供 {@link #startExecution} 收尾时读取失败原因。
         *
         * @return 形如「节点 [llm_1] 失败：xxx」；全部成功时返回 null
         */
        String firstErrorMessage() {
            return firstErrorMessage;
        }

        @Override
        public void onNodeStart(String nodeKey) {
            LocalDateTime now = LocalDateTime.now();
            startedAt.put(nodeKey, now);

            NodeExecution update = new NodeExecution();
            update.setId(nodeExecIds.get(nodeKey));
            update.setStatus(NodeStatus.RUNNING.name());
            update.setStartedAt(now);
            nodeExecutionMapper.updateById(update);
        }

        @Override
        public void onNodeFinish(String nodeKey, NodeStatus status, String output, String errorMessage) {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime begin = startedAt.get(nodeKey);

            NodeExecution update = new NodeExecution();
            update.setId(nodeExecIds.get(nodeKey));
            update.setStatus(status.name());
            update.setOutput(toJsonColumn(output));
            update.setErrorMessage(errorMessage);
            update.setFinishedAt(now);
            if (begin != null) {
                update.setDurationMs((int) Duration.between(begin, now).toMillis());
            }
            nodeExecutionMapper.updateById(update);

            // 只记第一个失败节点：快速失败策略下，第一个失败就是整条链路中断的原因。
            if (status == NodeStatus.FAILED && firstErrorMessage == null) {
                firstErrorMessage = "节点 [" + nodeKey + "] 失败：" + errorMessage;
            }
        }
    }
}
