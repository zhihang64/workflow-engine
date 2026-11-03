package com.workflow.engine.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.mapper.WorkflowDefinitionMapper;
import com.workflow.engine.mapper.WorkflowEdgeMapper;
import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.mapper.WorkflowNodeMapper;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowDefinition;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ExecutionService} 落库集成测试 —— M1 收尾（TODO 20 §7.4 第 5 步）。
 *
 * <p><b>为什么单独写这个测试类</b>：{@code ExecutorIntegrationTest} 验证的是
 * 「调度器 + 真执行器能不能把图画跑通」，全程在内存里，<b>不碰数据库</b>；
 * 本测试类验证的是「跑完之后，三张表（execution / node_execution）是不是写对了」——
 * 这是 TODO 20 的核心交付：把执行过程落库。二者缺一不可，所以分开写。
 *
 * <p><b>为什么用 {@code @SpringBootTest}</b>：这里要真的经过 MyBatis-Plus 的
 * insert / updateById / 自增主键回填 / 自动填充 createdAt，手搓 Mapper 做不到。
 * 因此和 {@code WorkflowEngineApplicationTests} 一样依赖本机 MySQL（3306 + schema.sql 已建）。
 *
 * <p><b>为什么加 {@code @Transactional}</b>：每个测试方法跑完自动 rollback，
 * 不会在 {@code workflow_engine} 库里留下测试垃圾数据，也不影响其他测试的隔离。
 * 这也意味着本类可以在同一个库上反复跑而不用清库。
 */
@SpringBootTest
class ExecutionServiceIntegrationTest {

    @Autowired
    private ExecutionService executionService;

    @Autowired
    private WorkflowDefinitionMapper definitionMapper;

    @Autowired
    private WorkflowNodeMapper nodeMapper;

    @Autowired
    private WorkflowEdgeMapper edgeMapper;

    @Autowired
    private WorkflowExecutionMapper executionMapper;

    @Autowired
    private NodeExecutionMapper nodeExecutionMapper;

    /**
     * 本测试建过的工作流 id 集合，供 {@link #cleanup()} 在 @AfterEach 里精确删除。
     *
     * <p><b>为什么不再用 {@code @Transactional} 回滚</b>：M2-B 起 {@code startExecution} 是<b>异步</b>的，
     * 节点在另一个线程用另一个数据库连接执行。若测试方法仍包在 {@code @Transactional} 里，它插入的
     * 工作流定义/节点/边对异步线程是不可见的（未提交），异步执行会读不到数据卡住或失败 —— 这正是
     * 「测试挂 5 秒后超时」的根因。所以改为<b>不用事务</b>：造的数据真提交、异步线程能看见，
     * 测试结束后由 cleanup() 手动删干净，不留垃圾。
     */
    private final java.util.Set<Long> createdWorkflowIds = new java.util.HashSet<>();

    /** 每个测试跑完清理本次造的数据（node_execution → execution → edge → node → definition 顺序删）。 */
    @org.junit.jupiter.api.AfterEach
    void cleanup() {
        for (Long wfId : createdWorkflowIds) {
            // 先删子表 node_execution（子查询依赖 workflow_executions 还在，所以必须在删 execution 之前）
            nodeExecutionMapper.delete(Wrappers.<NodeExecution>lambdaQuery()
                    .inSql(NodeExecution::getExecutionId,
                            "SELECT id FROM workflow_executions WHERE workflow_id = " + wfId));
            executionMapper.delete(Wrappers.<WorkflowExecution>lambdaQuery()
                    .eq(WorkflowExecution::getWorkflowId, wfId));
            edgeMapper.delete(Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, wfId));
            nodeMapper.delete(Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, wfId));
            definitionMapper.deleteById(wfId);
        }
        createdWorkflowIds.clear();
    }

    // ---------- 造数据工具 ----------

    /** 插入一个工作流定义，返回自增 id（并登记，供清理）。 */
    private Long insertDefinition(String name) {
        WorkflowDefinition def = new WorkflowDefinition();
        def.setName(name);
        def.setStatus("ACTIVE");
        def.setVersion(1);
        definitionMapper.insert(def);
        createdWorkflowIds.add(def.getId());
        return def.getId();
    }

    /** 插入一个节点，返回自增 id。 */
    private Long insertNode(Long workflowId, String nodeKey, NodeType type, String config) {
        WorkflowNode node = new WorkflowNode();
        node.setWorkflowId(workflowId);
        node.setNodeKey(nodeKey);
        node.setName(nodeKey);
        node.setNodeType(type.name());
        node.setConfig(config);
        nodeMapper.insert(node);
        return node.getId();
    }

    /** 插入一条边。 */
    private void insertEdge(Long workflowId, Long sourceId, Long targetId) {
        WorkflowEdge edge = new WorkflowEdge();
        edge.setWorkflowId(workflowId);
        edge.setSourceNodeId(sourceId);
        edge.setTargetNodeId(targetId);
        edgeMapper.insert(edge);
    }

    /**
     * 造一条 START → LLM → END 的直线图，返回 workflowId。
     * LLM 用 stub（配置 stub-enabled 时 StubLlmClient 生效，不真调 DeepSeek）。
     */
    private Long buildStraightLineWorkflow() {
        Long wfId = insertDefinition("IT-直线图-" + System.nanoTime());
        Long startId = insertNode(wfId, "start", NodeType.START, null);
        Long llmId = insertNode(wfId, "llm_1", NodeType.LLM,
                "{\"model\":\"deepseek-chat\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}");
        // ⚠️ config 列是 MySQL JSON 列，必须是「合法 JSON」才能入库。
        // 但 DagScheduler 又把 config 整个字符串当模板交给 ctx.render()（见 DagScheduler.runNode：
        // `String input = ctx.render(node.getConfig())`）。END 节点的语义是「把上游输出作为最终结果」，
        // 我们想让它渲染 {{llm_1}}。若直接写裸模板 "{{llm_1}}" 会因不是合法 JSON 而被 JSON 列拒绝；
        // 因此把它存成一个「JSON 字符串字面量」——即带转义双引号的 \"{{llm_1}}\"。
        // 读回来 render 后得到的是 "模型回复(...)"（外层引号是 JSON string 的一部分），
        // 断言 contains("模型回复") 依然成立，且真正走通了 output 落库这条路径。
        Long endId = insertNode(wfId, "end", NodeType.END, "\"{{llm_1}}\"");
        insertEdge(wfId, startId, llmId);
        insertEdge(wfId, llmId, endId);
        return wfId;
    }

    /**
     * 等待某次执行进入终态（SUCCESS/FAILED/CANCELLED）再返回。
     *
     * <p><b>为什么需要它</b>：M2-B 把 {@code startExecution} 改成了<b>异步</b> ——
     * 它插入 PENDING 记录、把任务丢进线程池就立即返回 executionId，真正的节点执行在别的线程跑。
     * 而 M1 时代写的这几个落库测试是「调用后立刻查库断言终态」的同步假设，异步化后就必然读到
     * 中间态 RUNNING/PENDING。这里用轮询把测试重新对齐到异步语义：最多等 5 秒（每 20ms 查一次），
     * 一旦到了终态就停，超时直接失败并带上最后一次读到的状态，方便排查。
     *
     * @param executionId 目标执行 id
     * @return 进入终态后的 execution 记录
     */
    private WorkflowExecution awaitTerminal(Long executionId) {
        long deadline = System.currentTimeMillis() + 5_000L;
        WorkflowExecution last = null;
        while (System.currentTimeMillis() < deadline) {
            last = executionMapper.selectById(executionId);
            if (last != null && NodeStatus.valueOf(last.getStatus()).isCompleted()) {
                return last;
            }
            try {
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("等待执行终态时被中断", e);
            }
        }
        throw new AssertionError("执行在 5 秒内未进入终态，最后状态=" + (last == null ? "null" : last.getStatus()));
    }

    // ---------- 测试 ----------

    /**
     * 核心：直线图跑通后，execution 表应有一条 SUCCESS 记录，
     * 且 status / finishedAt / durationMs / output 四样都写对了。
     */
    @Test
    @DisplayName("落库-成功路径：execution 表写 SUCCESS，含 finishedAt/durationMs/output")
    void successPathShouldPersistExecutionTerminalState() {
        Long wfId = buildStraightLineWorkflow();

        Long executionId = executionService.startExecution(wfId, Map.of("topic", "碳足迹"));

        // ① 返回了一个有效 executionId
        assertThat(executionId).isNotNull().isPositive();

        // ② 等异步执行进入终态后，从库里重新查出来核对（不复用内存对象，验证真的落进了库）
        WorkflowExecution saved = awaitTerminal(executionId);
        assertThat(saved).isNotNull();
        assertThat(saved.getWorkflowId()).isEqualTo(wfId);
        assertThat(saved.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());
        assertThat(saved.getErrorMessage()).isNull();
        assertThat(saved.getStartedAt()).isNotNull();
        assertThat(saved.getFinishedAt()).isNotNull();
        assertThat(saved.getFinishedAt()).isAfterOrEqualTo(saved.getStartedAt());
        assertThat(saved.getDurationMs()).isNotNull().isGreaterThanOrEqualTo(0);
        // ③ END 节点的输出被写进了 execution.output，且含 stub 模型的回复文本
        assertThat(saved.getOutput()).isNotNull().contains("占位模型的回复");
        // ④ 入参也被序列化存进去了
        assertThat(saved.getInput()).isNotNull().contains("碳足迹");
    }

    /**
     * 核心：每个节点各写一条 node_execution，且状态最终都是 SUCCESS。
     * 这是「节点明细先 PENDING、跑完 UPDATE 终态」这条设计的结果验证。
     */
    @Test
    @DisplayName("落库-节点明细：三个节点各一条，终态均 SUCCESS")
    void eachNodeShouldHaveOneDetailRowInSuccessState() {
        Long wfId = buildStraightLineWorkflow();
        Long executionId = executionService.startExecution(wfId, Map.of());

        // 等异步执行跑完，再查节点明细
        awaitTerminal(executionId);

        List<NodeExecution> details = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .orderByAsc(NodeExecution::getNodeId));

        // ① 三个节点各一条
        assertThat(details).hasSize(3);

        // ② nodeKey / nodeType 是快照，落库后能独立读懂
        assertThat(details).extracting(NodeExecution::getNodeKey)
                .containsExactly("start", "llm_1", "end");
        assertThat(details).extracting(NodeExecution::getNodeType)
                .containsExactly("START", "LLM", "END");

        // ③ 每个节点最终都是 SUCCESS，且都有 startedAt/finishedAt
        for (NodeExecution d : details) {
            assertThat(d.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());
            assertThat(d.getStartedAt()).isNotNull();
            assertThat(d.getFinishedAt()).isNotNull();
            assertThat(d.getErrorMessage()).isNull();
            assertThat(d.getRetryCount()).isEqualTo(0);   // M1 不重试
        }
    }

    /**
     * 失败路径：让 LLM 节点的 config 引用一个不存在的上游节点（{{no_such_node}}），
     * 调度器在 render 阶段抛 MissingReferenceException → 节点失败、整条工作流 FAILED。
     *
     * <p>为什么不直接写非法 JSON：config 列是 MySQL JSON 列，非法 JSON 根本插不进库，
     * 那样失败会发生在「造数据」而不是「执行」，测不到落库的失败分支。
     * 用一个合法 JSON + 悬空引用，才能让失败发生在执行期，从而验证落库逻辑。
     */
    @Test
    @DisplayName("落库-失败路径：execution 写 FAILED，errorMessage 非空，END 非 SUCCESS")
    void failurePathShouldPersistFailedAndCancelRemaining() {
        Long wfId = insertDefinition("IT-失败图-" + System.nanoTime());
        Long startId = insertNode(wfId, "start", NodeType.START, null);
        // 合法 JSON，但 promptTemplate 引用了不存在的 {{no_such_node}} → 运行期渲染失败
        Long llmId = insertNode(wfId, "llm_1", NodeType.LLM,
                "{\"model\":\"deepseek-chat\",\"promptTemplate\":\"总结：{{no_such_node}}\"}");
        Long endId = insertNode(wfId, "end", NodeType.END, null);
        insertEdge(wfId, startId, llmId);
        insertEdge(wfId, llmId, endId);

        Long executionId = executionService.startExecution(wfId, Map.of());

        // ① 等异步执行进入终态：execution 落库为 FAILED，且有失败原因
        WorkflowExecution saved = awaitTerminal(executionId);
        assertThat(saved).isNotNull();
        assertThat(saved.getStatus()).isEqualTo(NodeStatus.FAILED.name());
        assertThat(saved.getErrorMessage()).isNotBlank();
        assertThat(saved.getFinishedAt()).isNotNull();
        // 失败时 END 没产出，output 为空
        assertThat(saved.getOutput()).isNull();

        // ② LLM 节点失败
        NodeExecution llm = nodeExecutionMapper.selectOne(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .eq(NodeExecution::getNodeKey, "llm_1"));
        assertThat(llm.getStatus()).isEqualTo(NodeStatus.FAILED.name());
        assertThat(llm.getErrorMessage()).isNotBlank();

        // ③ END 未被成功执行（快速失败：要么 CANCELLED 要么没开始）
        NodeExecution end = nodeExecutionMapper.selectOne(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .eq(NodeExecution::getNodeKey, "end"));
        assertThat(end.getStatus()).isNotEqualTo(NodeStatus.SUCCESS.name());
    }

    /**
     * 入参校验：workflowId 为 null 或不存在应显式抛异常，不产生任何执行记录。
     */
    @Test
    @DisplayName("入参校验：workflowId 不存在抛 IllegalArgumentException")
    void nonExistentWorkflowShouldThrow() {
        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> executionService.startExecution(999999999L, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("工作流不存在");
    }

    /**
     * 入参校验：空节点的工作流应抛异常。
     */
    @Test
    @DisplayName("入参校验：无节点的工作流抛 IllegalArgumentException")
    void workflowWithoutNodesShouldThrow() {
        Long wfId = insertDefinition("IT-空图-" + System.nanoTime());

        org.assertj.core.api.Assertions
                .assertThatThrownBy(() -> executionService.startExecution(wfId, Map.of()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有任何节点");
    }
}
