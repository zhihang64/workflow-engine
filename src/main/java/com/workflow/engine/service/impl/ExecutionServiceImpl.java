package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.common.TraceContext;
import com.workflow.engine.engine.DagScheduler;
import com.workflow.engine.engine.ExecutionContext;
import com.workflow.engine.engine.ExecutionListener;
import com.workflow.engine.engine.event.ExecutionStatusEvent;
import com.workflow.engine.engine.event.NodeStatusEvent;
import com.workflow.engine.mapper.*;
import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.dto.ExecutionReplayVO;
import com.workflow.engine.model.dto.ReplayNodeVO;
import com.workflow.engine.model.entity.*;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import com.workflow.engine.service.ExecutionService;
import com.workflow.engine.engine.sse.SseEventHub;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 执行服务实现：建执行记录 → 异步调度（后台线程池）→ 落库收尾 + 事件推送。
 *
 * <p><b>M2-B 相对 M1/M2-A 的三点变化</b>：
 * <ol>
 *   <li><b>异步化</b>：{@link #startExecution} 插完 RUNNING 记录后立刻返回 executionId，
 *       真正跑图交给 {@code schedulerPool}。HTTP 不再阻塞几十秒。</li>
 *   <li><b>事件推送</b>：给调度挂一个 {@link EventPublishingListener}，把节点/执行状态变化
 *       丢给 {@link SseEventHub}，前端实时可见。</li>
 *   <li><b>线程安全修正</b>：第一个失败原因改用 {@link AtomicReference}（M2-A 并行下原 String 字段有竞态）。</li>
 * </ol>
 *
 * <p><b>为什么整体不加 {@code @Transactional}</b>：同 M1 的理由——执行是长流程审计流水，
 * 每步各自提交；且现在是异步线程执行，@Transactional 也无法跨线程。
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
    private final ExecutorService schedulerPool;   // ★ M2-B：执行异步化
    private final SseEventHub hub;                 // ★ M2-B：事件推送

    /**
     * ★ M3：运行中执行的上下文登记表（executionId → ExecutionContext）。
     *
     * <p>作用：让 {@link #cancelExecution(Long)} 能跨线程找到正在跑的 {@link ExecutionContext}，
     * 置位其取消标志，从而让引擎在工作线程的节点边界处协作式退出。
     * 执行结束（成功/失败/取消）后必须在 finally 里 remove，否则执行对象永远无法回收 → 内存泄漏。
     *
     * <p>用 {@link ConcurrentHashMap}：多个请求线程/后台线程会并发读写。
     */
    private final Map<Long, ExecutionContext> runningContexts = new ConcurrentHashMap<>();

    public ExecutionServiceImpl(WorkflowDefinitionMapper definitionMapper,
                                WorkflowNodeMapper nodeMapper,
                                WorkflowEdgeMapper edgeMapper,
                                WorkflowExecutionMapper executionMapper,
                                NodeExecutionMapper nodeExecutionMapper,
                                DagScheduler scheduler,
                                ObjectMapper objectMapper,
                                ExecutorService schedulerPool,
                                SseEventHub hub) {
        this.definitionMapper = definitionMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.executionMapper = executionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.scheduler = scheduler;
        this.objectMapper = objectMapper;
        this.schedulerPool = schedulerPool;
        this.hub = hub;
    }

    @Override
    public Long startExecution(Long workflowId, Map<String, Object> input) {
        // ===== 第 1~3 步：校验 + 读定义 + 读节点/边（与 M1 一致，不变）=====

        if (workflowId == null) {
            throw new IllegalArgumentException("workflowId 不能为 null");
        }
        WorkflowDefinition definition = definitionMapper.selectById(workflowId);
        if (definition == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + workflowId);
        }
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法执行：id=" + workflowId);
        }
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, workflowId));

        // ===== 第 4 步：建执行记录（RUNNING）=====
        WorkflowExecution execution = new WorkflowExecution();
        execution.setWorkflowId(workflowId);
        execution.setStatus(NodeStatus.RUNNING.name());
        execution.setInput(toJson(input));
        execution.setStartedAt(LocalDateTime.now());
        executionMapper.insert(execution);
        Long executionId = execution.getId();

        // ★ V1.1：落库拿到自增 id 后，生成 traceId 并回写。
        // 为什么插完再 UPDATE 一次而不是插之前生成：traceId 想带 executionId 做前缀，
        // 而 executionId 只有 insert 之后才有。多一次 update 换取「日志里一眼看出是哪个执行」，值得。
        String traceId = TraceContext.generateForExecution(executionId);
        WorkflowExecution tracePatch = new WorkflowExecution();
        tracePatch.setId(executionId);
        tracePatch.setTraceId(traceId);
        executionMapper.updateById(tracePatch);
        execution.setTraceId(traceId);  // 内存对象也同步，后面捕给异步线程用

        // ===== 第 5 步：为每个节点预建明细（PENDING），与 M1 一致 =====
        Map<String, Long> nodeExecIds = new HashMap<>(nodes.size());
        for (WorkflowNode node : nodes) {
            NodeExecution record = new NodeExecution();
            record.setExecutionId(executionId);
            record.setNodeId(node.getId());
            record.setNodeKey(node.getNodeKey());
            record.setNodeType(node.getNodeType());
            record.setStatus(NodeStatus.PENDING.name());
            record.setRetryCount(0);
            nodeExecutionMapper.insert(record);
            nodeExecIds.put(node.getNodeKey(), record.getId());
        }

        // ===== 第 6 步（★ M2-B 改）：把「调度 + 收尾」整体丢后台线程池 =====
        // 关键：这里是【唯一】从请求线程移交到工作线程的边界。
        // 之后所有事（LLM 调用、落库、发事件）都在 workflow-scheduler-N 线程里发生。
        RecordingListener recording = new RecordingListener(nodeExecIds);
        EventPublishingListener listener = new EventPublishingListener(recording, executionId, nodes, hub);
        ExecutionContext ctx = new ExecutionContext(input == null ? Map.of() : input, executionId);

        runningContexts.put(executionId,ctx);

        // ★ V1.1 全链路追踪：把请求线程的 traceId 捕获下来，带进异步线程。
        // MDC / ThreadLocal 都不会自动跨线程传播 —— 必须在这里抓一次，子线程里重新 set。
        // traceId 在第 4 步已生成并落库（带 executionId 前缀），此处直接用，保证台账与日志一致。
        final String traceIdForAsync = execution.getTraceId();

        schedulerPool.submit(() -> {
            // 子线程重新绑定 traceId（父线程的 ThreadLocal/MDC 传不过来）
            TraceContext.set(traceIdForAsync);
            try {
                runAsync(execution, nodes, edges, ctx, listener, recording);
            } finally {
                TraceContext.clear();
            }
        });

        // ★ 立刻返回：HTTP 请求在这里就结束了，前端马上拿到 executionId 去连 SSE。
        log.info("工作流执行已提交后台：executionId={}, workflowId={}", executionId, workflowId);
        return executionId;
    }

    /**
     * 后台线程里真正跑执行：调度 → 收尾 → 兜底异常。
     *
     * <p><b>为什么单独抽方法</b>：lambda 里塞这么大一坨难读；抽出来还能写清楚的 Javadoc，
     * 且异常边界独立、便于排查。
     */
    private void runAsync(WorkflowExecution execution, List<WorkflowNode> nodes, List<WorkflowEdge> edges,
                          ExecutionContext ctx, ExecutionListener listener, RecordingListener recording) {
        Long executionId = execution.getId();
        NodeStatus finalStatus;
        try {
            // 执行开始事件（RUNNING）—— 前端据此点亮「整体进度条」。
            listener.onExecutionStart(executionId, NodeStatus.RUNNING);

            finalStatus = scheduler.schedule(nodes, edges, ctx, listener);

        } catch (RuntimeException e) {
            // 图不合法 / 参数错 / 被取消：没跑完。收尾成 FAILED 并推执行失败事件。
            log.warn("工作流调度失败：executionId={}", executionId, e);
            cancelPendingDetails(executionId);
            finish(execution, ctx, nodes, NodeStatus.FAILED, e.getMessage());
            listener.onExecutionFinish(executionId, NodeStatus.FAILED, null, e.getMessage());
            return;
        } finally {
            // ★ M3：无论成功/失败/取消，执行结束都要把上下文从登记表摘掉，防止内存泄漏。
            runningContexts.remove(executionId);
        }

        // 正常收尾（成功或「跑完但失败」）
        finish(execution, ctx, nodes, finalStatus, recording.firstErrorMessage());
        listener.onExecutionFinish(executionId, finalStatus, recording.firstFailedNodeKey(),
                recording.firstErrorMessage());
        log.info("工作流执行结束：executionId={}, status={}, 耗时={}ms",
                executionId, finalStatus, execution.getDurationMs());
    }

    // ---------- 以下 finish / cancelPendingDetails / toJsonColumn / toJson 与 M1 完全一致，不变 ----------

    @Override
    public WorkflowExecution getExecution(Long executionId) {
        return executionId == null ? null : executionMapper.selectById(executionId);
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>实现要点（D2 · 零改引擎 / 不加表）</b>：
     * <ol>
     *   <li>先取执行主记录；查不到抛 404/1003。</li>
     *   <li>取该次全部 node_executions，按 {@code started_at} 升序、无时间戳的按 id 兜底 —— 这就是真实时序。</li>
     *   <li>依赖边：一次查出该工作流的全部边，用 workflow_nodes 把 source/target 的 id 映射成 nodeKey，
     *       再按 targetKey 归组到每个节点的 dependsOn。</li>
     *   <li>offsetMs = 节点 startedAt − 执行 startedAt，供前端横向定位。</li>
     * </ol>
     * 全程只读，不重跑、不改库。
     */
    @Override
    public ExecutionReplayVO replay(Long executionId) {
        if (executionId == null) {
            throw new IllegalArgumentException("executionId 不能为空");
        }
        WorkflowExecution exec = executionMapper.selectById(executionId);
        if (exec == null) {
            throw new WorkflowNotFoundException("执行不存在：" + executionId);
        }

        // 1) 取该次执行的全部节点明细（真实一跑一批）
        List<NodeExecution> details = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId));

        // 2) 按真实先后排序：有 startedAt 的按时间，没有的（如 SKIPPED）排到末尾，再按 id 稳定兜底
        details.sort((a, b) -> {
            LocalDateTime sa = a.getStartedAt();
            LocalDateTime sb = b.getStartedAt();
            if (sa != null && sb != null) {
                int c = sa.compareTo(sb);
                if (c != 0) {
                    return c;
                }
            } else if (sa != null) {
                return -1;
            } else if (sb != null) {
                return 1;
            }
            return Long.compare(a.getId() == null ? 0 : a.getId(), b.getId() == null ? 0 : b.getId());
        });

        // 3) 依赖边：查该工作流全部边 + 全部节点，把 id → nodeKey 建映射，再按 targetKey 归组
        Map<Long, String> nodeIdToKey = new java.util.HashMap<>();
        for (WorkflowNode n : nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, exec.getWorkflowId()))) {
            nodeIdToKey.put(n.getId(), n.getNodeKey());
        }
        Map<String, List<String>> targetKeyToSources = new java.util.HashMap<>();
        for (WorkflowEdge e : edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, exec.getWorkflowId()))) {
            String srcKey = nodeIdToKey.get(e.getSourceNodeId());
            String tgtKey = nodeIdToKey.get(e.getTargetNodeId());
            if (srcKey != null && tgtKey != null) {
                targetKeyToSources.computeIfAbsent(tgtKey, k -> new java.util.ArrayList<>()).add(srcKey);
            }
        }

        // 4) 组装节点时间轴
        LocalDateTime execStart = exec.getStartedAt();
        List<ReplayNodeVO> nodeVOs = new java.util.ArrayList<>(details.size());
        for (NodeExecution d : details) {
            ReplayNodeVO vo = new ReplayNodeVO();
            vo.setNodeKey(d.getNodeKey());
            vo.setNodeType(d.getNodeType());
            vo.setStatus(d.getStatus());
            vo.setInput(d.getInput());
            vo.setOutput(d.getOutput());
            vo.setErrorMessage(d.getErrorMessage());
            vo.setRetryCount(d.getRetryCount());
            vo.setStartedAt(d.getStartedAt());
            vo.setFinishedAt(d.getFinishedAt());
            vo.setDurationMs(d.getDurationMs());
            if (d.getStartedAt() != null && execStart != null) {
                vo.setOffsetMs(java.time.Duration.between(execStart, d.getStartedAt()).toMillis());
            }
            vo.setDependsOn(targetKeyToSources.getOrDefault(d.getNodeKey(),
                    java.util.Collections.emptyList()));
            nodeVOs.add(vo);
        }

        // 5) 顶层执行信息
        ExecutionReplayVO replay = new ExecutionReplayVO();
        replay.setExecutionId(exec.getId());
        replay.setWorkflowId(exec.getWorkflowId());
        replay.setStatus(exec.getStatus());
        replay.setInput(exec.getInput());
        replay.setOutput(exec.getOutput());
        replay.setErrorMessage(exec.getErrorMessage());
        replay.setStartedAt(exec.getStartedAt());
        replay.setFinishedAt(exec.getFinishedAt());
        replay.setDurationMs(exec.getDurationMs());
        replay.setTraceId(exec.getTraceId());
        replay.setNodes(nodeVOs);
        return replay;
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>实现要点（D3-4 · 复用已成功节点）</b>：
     * <ol>
     *   <li>取源执行、源节点明细、节点定义、边；来源不存在抛 404/1003。</li>
     *   <li>状态守卫：RUNNING 不能续跑（会与在跑的上下文打架）；SUCCESS 无需续跑；
     *       仅 FAILED / CANCELLED 允许续跑。</li>
     *   <li>把源执行里 <b>SUCCESS 节点的输出</b> 预填进新的 {@link ExecutionContext}；
     *       DagScheduler 的 runNode 一进来就查 ctx，有输出即复用、跳过 execute()。</li>
     *   <li>为每个节点重新建 PENDING 明细（retryCount 沿用源值），异步起跑。</li>
     * </ol>
     */
    @Override
    public Long rerun(Long sourceExecutionId) {
        return rerunInternal(sourceExecutionId, null);
    }

    /**
     * {@inheritDoc}
     *
     * <p><b>实现要点（D3-4 · 单节点重试）</b>：
     * <ol>
     *   <li>同 {@link #rerun} 的前置校验与「SUCCESS 节点输出预填」。</li>
     *   <li>额外要求：目标节点在源执行里必须是 FAILED（否则无从重试），且它<b>不能被预填</b>
     *       —— 从预填集合里排除掉，让它真正重跑一次。</li>
     *   <li>目标节点的 retryCount = 源值 + 1；其余节点沿用源值的 retryCount。</li>
     * </ol>
     */
    @Override
    public Long retryNode(Long sourceExecutionId, String nodeKey) {
        if (nodeKey == null || nodeKey.isBlank()) {
            throw new IllegalArgumentException("nodeKey 不能为空");
        }
        return rerunInternal(sourceExecutionId, nodeKey);
    }

    /**
     * rerun / retryNode 的共用实现。
     *
     * @param retryNodeKey 为 null 表示整段续跑（rerun）；非 null 表示只重试该节点（retry）
     */
    private Long rerunInternal(Long sourceExecutionId, String retryNodeKey) {
        if (sourceExecutionId == null) {
            throw new IllegalArgumentException("sourceExecutionId 不能为空");
        }
        // 1) 源执行
        WorkflowExecution source = executionMapper.selectById(sourceExecutionId);
        if (source == null) {
            throw new WorkflowNotFoundException("源执行不存在：" + sourceExecutionId);
        }
        String sourceStatus = source.getStatus();
        if (NodeStatus.RUNNING.name().equals(sourceStatus) || NodeStatus.PENDING.name().equals(sourceStatus)) {
            throw new IllegalArgumentException("执行仍在进行中，不能续跑：" + sourceExecutionId);
        }

        // 2) 源节点明细
        List<NodeExecution> details = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, sourceExecutionId));

        // retry 模式：目标节点必须存在且为 FAILED
        NodeExecution retryTarget = null;
        if (retryNodeKey != null) {
            for (NodeExecution d : details) {
                if (retryNodeKey.equals(d.getNodeKey())) {
                    retryTarget = d;
                    break;
                }
            }
            if (retryTarget == null) {
                throw new IllegalArgumentException("源执行中不存在该节点：" + retryNodeKey);
            }
            if (!NodeStatus.FAILED.name().equals(retryTarget.getStatus())) {
                throw new IllegalArgumentException(
                        "节点 [" + retryNodeKey + "] 当前状态为 " + retryTarget.getStatus() + "，只有 FAILED 节点可重试");
            }
        } else {
            // rerun 模式：源执行必须处于「失败或已取消」，成功的没必要续跑
            if (NodeStatus.SUCCESS.name().equals(sourceStatus)) {
                throw new IllegalArgumentException("执行已成功，无需续跑：" + sourceExecutionId);
            }
        }

        Long workflowId = source.getWorkflowId();
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法续跑：id=" + workflowId);
        }
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, workflowId));

        // 3) 新建执行记录（RUNNING，沿用源输入）
        Map<String, Object> input = parseInput(source.getInput());
        WorkflowExecution execution = new WorkflowExecution();
        execution.setWorkflowId(workflowId);
        execution.setStatus(NodeStatus.RUNNING.name());
        execution.setInput(toJson(input));
        execution.setStartedAt(LocalDateTime.now());
        executionMapper.insert(execution);
        Long executionId = execution.getId();

        String traceId = TraceContext.generateForExecution(executionId);
        WorkflowExecution tracePatch = new WorkflowExecution();
        tracePatch.setId(executionId);
        tracePatch.setTraceId(traceId);
        executionMapper.updateById(tracePatch);
        execution.setTraceId(traceId);

        // 4) 为每节点预建 PENDING 明细，并把 SUCCESS 节点输出预填进新上下文
        ExecutionContext ctx = new ExecutionContext(input == null ? Map.of() : input, executionId);
        Map<String, Long> nodeExecIds = new HashMap<>(nodes.size());
        Map<String, Integer> retryById = new HashMap<>();
        for (WorkflowNode node : nodes) {
            String key = node.getNodeKey();
            // 找到该节点在源执行里的明细（可能没有，例如条件分支跳过/未跑到）
            NodeExecution srcDetail = null;
            for (NodeExecution d : details) {
                if (key.equals(d.getNodeKey())) {
                    srcDetail = d;
                    break;
                }
            }
            int retryCount = srcDetail != null && srcDetail.getRetryCount() != null
                    ? srcDetail.getRetryCount() : 0;
            // retry 模式：目标节点 retryCount +1，且不预填（要真跑）
            boolean isRetryTarget = key.equals(retryNodeKey);
            if (isRetryTarget) {
                retryCount = retryCount + 1;
            }
            retryById.put(key, retryCount);

            NodeExecution record = new NodeExecution();
            record.setExecutionId(executionId);
            record.setNodeId(node.getId());
            record.setNodeKey(key);
            record.setNodeType(node.getNodeType());
            record.setStatus(NodeStatus.PENDING.name());
            record.setRetryCount(retryCount);
            nodeExecutionMapper.insert(record);
            nodeExecIds.put(key, record.getId());

            // 预填：源节点是 SUCCESS，且不是本次要重试的目标节点 → 直接把旧输出塞进上下文，复用不重跑
            if (!isRetryTarget
                    && srcDetail != null
                    && NodeStatus.SUCCESS.name().equals(srcDetail.getStatus())) {
                String out = srcDetail.getOutput();
                // 落库时 output 是 JSON 字符串；NodeResult.output() 存的是原始业务串。
                // 这里尽量还原成「原始串」：能解析成 JSON 标量就取字面值，否则原样用。
                String outputText = unwrapJsonScalar(out);
                ctx.putOutput(key, NodeResult.success(outputText, 0L));
            }
        }

        // 5) 异步起跑（复用 runAsync）
        RecordingListener recording = new RecordingListener(nodeExecIds);
        EventPublishingListener listener = new EventPublishingListener(recording, executionId, nodes, hub);
        runningContexts.put(executionId, ctx);

        final String traceIdForAsync = execution.getTraceId();
        schedulerPool.submit(() -> {
            TraceContext.set(traceIdForAsync);
            try {
                runAsync(execution, nodes, edges, ctx, listener, recording);
            } finally {
                TraceContext.clear();
            }
        });

        log.info("断点续跑已提交后台：sourceExecutionId={}, newExecutionId={}, retryNode={}",
                sourceExecutionId, executionId, retryNodeKey);
        return executionId;
    }

    /**
     * 把源执行 input 的 JSON 字符串还原成 Map（失败则返回空 Map，续跑仍按全局输入可用）。
     */
    @SuppressWarnings("unchecked")
    private Map<String, Object> parseInput(String json) {
        if (json == null || json.isBlank()) {
            return new HashMap<>();
        }
        try {
            Object parsed = objectMapper.readValue(json, Map.class);
            return parsed instanceof Map ? (Map<String, Object>) parsed : new HashMap<>();
        } catch (Exception e) {
            log.warn("续跑解析源输入失败，按空输入处理：{}", e.getMessage());
            return new HashMap<>();
        }
    }

    /**
     * node_executions.output 落库时是 JSON 串（toJsonColumn 保证）。
     * 这里把「JSON 标量」还原成原始字符串供复用：字符串去掉引号，null 还原空串，对象/数组保留 JSON。
     */
    private String unwrapJsonScalar(String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        if (trimmed.startsWith("\"") && trimmed.endsWith("\"") && trimmed.length() >= 2) {
            try {
                return objectMapper.readValue(trimmed, String.class);
            } catch (Exception e) {
                return raw;
            }
        }
        if ("null".equals(trimmed)) {
            return "";
        }
        return raw;
    }

    @Override
    public List<WorkflowExecution> listExecutions(Long workflowId, int page, int size) {
        // MP 分页需要 Page 对象；这里直接用它自带的分页插件（MybatisPlusConfig 已注册拦截器）。
        // 为保持接口简单，page/size 从 1 起步。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<WorkflowExecution> p =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(page, size);
        return executionMapper.selectPage(p,
                Wrappers.<WorkflowExecution>lambdaQuery()
                        .eq(WorkflowExecution::getWorkflowId, workflowId)
                        .orderByDesc(WorkflowExecution::getStartedAt)).getRecords();
    }

    @Override
    public void cancel(Long executionId) {
        // M2 阶段「取消」= 把还没轮到的 PENDING 明细标 CANCELLED + 执行记录标 CANCELLED。
        // 正在跑的节点不打断（打断运行中线程是 M3 的取消传播）。
        cancelPendingDetails(executionId);
        WorkflowExecution update = new WorkflowExecution();
        update.setId(executionId);
        update.setStatus(NodeStatus.CANCELLED.name());
        update.setFinishedAt(LocalDateTime.now());
        executionMapper.updateById(update);
        hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId,
                NodeStatus.CANCELLED.name(), null, "用户取消", System.currentTimeMillis()));
    }

    @Override
    public boolean cancelExecution(Long executionId) {
        if (executionId == null) {
            return false;
        }
        ExecutionContext ctx = runningContexts.get(executionId);
        if (ctx != null) {
            // 先协作式通知引擎退出（运行中的节点会在下一个边界检查点抛出取消异常）
            // ctx.cancel() 用 CAS：首次返回 true，重复调用返回 false —— 用它作为「本次是否真的发起了取消」
            // 的判据，避免对同一执行重复取消时也回 202（第二次应回 409，语义是「已结束/无人在跑」）。
            boolean firstRequest = ctx.cancel();
            cancelPendingDetails(executionId);
            return firstRequest;
        }
        // ctx 不在运行表中：执行已结束、已取消或从未开始 —— 仍尝试清理残留 PENDING，但返回 false（→ 409）。
        cancelPendingDetails(executionId);
        return false;
    }

    private void finish(WorkflowExecution execution, ExecutionContext ctx, List<WorkflowNode> nodes,
                        NodeStatus status, String errorMessage) {
        LocalDateTime now = LocalDateTime.now();
        execution.setStatus(status.name());
        execution.setErrorMessage(errorMessage);
        execution.setFinishedAt(now);
        if (execution.getStartedAt() != null) {
            execution.setDurationMs((int) Duration.between(execution.getStartedAt(), now).toMillis());
        }
        String output = null;
        for (WorkflowNode node : nodes) {
            if (!NodeType.END.name().equals(node.getNodeType())) {
                continue;
            }
            String endKey = node.getNodeKey();
            NodeResult endResult = endKey == null ? null : ctx.getOutput(endKey);
            if (endResult != null) {
                output = endResult.output();
                break;
            }
        }
        execution.setOutput(toJsonColumn(output));
        executionMapper.updateById(execution);
    }

    private void cancelPendingDetails(Long executionId) {
        NodeExecution update = new NodeExecution();
        update.setStatus(NodeStatus.CANCELLED.name());
        update.setErrorMessage("工作流未正常启动，本节点未执行");
        nodeExecutionMapper.update(update,
                Wrappers.<NodeExecution>lambdaUpdate()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .eq(NodeExecution::getStatus, NodeStatus.PENDING.name()));
    }

    private String toJsonColumn(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            objectMapper.readTree(raw);
            return raw;
        } catch (Exception e) {
            return toJson(raw);
        }
    }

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
     * 落库监听器（M1 起）—— 只负责把节点状态写进 {@code node_executions}。
     *
     * <p>★ M2-B 修改：第一个失败原因从普通 String 改成 {@link AtomicReference}。
     * 原因：M2-A 起层内并行，两个节点可能同时失败同时写该字段（数据竞争）；
     * 另外还记下第一个失败节点的 key，供执行失败事件带上 {@code errorNode}。
     */
    private class RecordingListener implements ExecutionListener {
        private final Map<String, Long> nodeExecIds;
        private final Map<String, LocalDateTime> startedAt = new HashMap<>();
        private final AtomicReference<String> firstErrorMessage = new AtomicReference<>();
        private final AtomicReference<String> firstFailedNodeKey = new AtomicReference<>();

        RecordingListener(Map<String, Long> nodeExecIds) {
            this.nodeExecIds = nodeExecIds;
        }

        String firstErrorMessage() {
            return firstErrorMessage.get();
        }

        String firstFailedNodeKey() {
            return firstFailedNodeKey.get();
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

            if (status == NodeStatus.FAILED) {
                // compareAndSet 保证「只有第一个」写成功，其余并发失败的写入自动失败 → 无锁线程安全。
                if (firstErrorMessage.compareAndSet(null, "节点 [" + nodeKey + "] 失败：" + errorMessage)) {
                    firstFailedNodeKey.compareAndSet(null, nodeKey);
                }
            }
        }
    }

    /**
     * ★ M2-B 新增：事件转发监听器 —— 装饰器模式。
     *
     * <p>它把每个回调「先交给落库监听器（delegate），再翻译成事件丢给 Hub」。
     * 这样落库和推送互不干扰：落库失败会照常抛（会被 DagScheduler 的 notify 吞掉并 log），
     * 推送失败在 Hub 内部已处理（断开的订阅者被移除），都不影响引擎继续跑。
     */
    private static class EventPublishingListener implements ExecutionListener {
        private final ExecutionListener delegate;   // 落库监听器
        private final Long executionId;
        private final Map<String, String> nodeTypeByKey;
        private final SseEventHub hub;

        EventPublishingListener(ExecutionListener delegate, Long executionId,
                                List<WorkflowNode> nodes, SseEventHub hub) {
            this.delegate = delegate;
            this.executionId = executionId;
            this.hub = hub;
            // 预先把 nodeKey → nodeType 建好，事件里要带 nodeType（前端按类型上色）。
            Map<String, String> map = new HashMap<>();
            for (WorkflowNode n : nodes) {
                map.put(n.getNodeKey(), n.getNodeType());
            }
            this.nodeTypeByKey = map;
        }

        @Override
        public void onNodeStart(String nodeKey) {
            delegate.onNodeStart(nodeKey);
            hub.broadcastNodeStatus(new NodeStatusEvent(executionId, nodeKey,
                    nodeTypeByKey.get(nodeKey), NodeStatus.RUNNING.name(), null, System.currentTimeMillis()));
        }

        @Override
        public void onNodeFinish(String nodeKey, NodeStatus status, String output, String errorMessage) {
            delegate.onNodeFinish(nodeKey, status, output, errorMessage);
            hub.broadcastNodeStatus(new NodeStatusEvent(executionId, nodeKey,
                    nodeTypeByKey.get(nodeKey), status.name(), null, System.currentTimeMillis()));
        }

        @Override
        public void onExecutionStart(Long executionId, NodeStatus status) {
            // 执行开始：这个事件只能从这里发（落库监听器不管执行级）。
            hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId, status.name(),
                    null, null, System.currentTimeMillis()));
        }

        @Override
        public void onExecutionFinish(Long executionId, NodeStatus status, String errorNode, String errorMessage) {
            hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId, status.name(),
                    errorNode, errorMessage, System.currentTimeMillis()));
        }

    }


}