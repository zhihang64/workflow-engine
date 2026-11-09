package com.workflow.engine.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.controller.WorkflowNotFoundException;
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
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ExecutionService#rerun(Long)} / {@link ExecutionService#retryNode(Long, String)}
 * 的集成测试 —— V1.1 · D3-4 断点续跑 + 节点重试。
 *
 * <p><b>怎么造「前半段成功、后半段失败」的可控失败</b>：
 * 用一张四节点直线图 {@code START → LLM(必成功,走 StubLlmClient) → HTTP(必失败,指向 127.0.0.1:1 无监听端口) → END}。
 * 端口 1 上没有任何服务，连接会被立即拒绝，{@code HttpExecutor} 捕获异常返回失败结果，
 * 于是执行状态落为 FAILED，前两个节点（START/LLM）已是 SUCCESS —— 正好是续跑要用的「已完成前缀」。
 *
 * <p><b>为什么不用 @Transactional</b>：同 ExecutionServiceIntegrationTest，startExecution 是异步的，
 * 必须真提交才能被后台线程看见，测试后手动 cleanup。
 */
@SpringBootTest
class ExecutionRerunIntegrationTest {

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

    private final Set<Long> createdWorkflowIds = new HashSet<>();

    @AfterEach
    void cleanup() {
        for (Long wfId : createdWorkflowIds) {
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

    // ---------- 造数据 ----------

    private Long insertDefinition(String name) {
        WorkflowDefinition def = new WorkflowDefinition();
        def.setName(name);
        def.setStatus("ACTIVE");
        def.setVersion(1);
        definitionMapper.insert(def);
        createdWorkflowIds.add(def.getId());
        return def.getId();
    }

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

    private void insertEdge(Long workflowId, Long sourceId, Long targetId) {
        WorkflowEdge edge = new WorkflowEdge();
        edge.setWorkflowId(workflowId);
        edge.setSourceNodeId(sourceId);
        edge.setTargetNodeId(targetId);
        edgeMapper.insert(edge);
    }

    /**
     * 四节点直线图：START → LLM(成功) → HTTP(必然失败) → END。
     * LLM 用带温度的固定 config，HTTP 指向 127.0.0.1:1（无服务，连接立即被拒）。
     */
    private Long buildSuccessThenFailWorkflow() {
        Long wfId = insertDefinition("RR-断点续跑-" + System.nanoTime());
        Long startId = insertNode(wfId, "start", NodeType.START, null);
        Long llmId = insertNode(wfId, "llm_1", NodeType.LLM,
                "{\"model\":\"deepseek-chat\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}");
        Long httpId = insertNode(wfId, "http_1", NodeType.HTTP,
                "{\"method\":\"GET\",\"url\":\"http://127.0.0.1:1/unreachable\"}");
        Long endId = insertNode(wfId, "end", NodeType.END, "\"{{http_1}}\"");
        insertEdge(wfId, startId, llmId);
        insertEdge(wfId, llmId, httpId);
        insertEdge(wfId, httpId, endId);
        return wfId;
    }

    private WorkflowExecution awaitTerminal(Long executionId) {
        long deadline = System.currentTimeMillis() + 8_000L;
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
        throw new AssertionError("执行在 8 秒内未进入终态，最后状态=" + (last == null ? "null" : last.getStatus()));
    }

    private NodeExecution detailOf(Long executionId, String nodeKey) {
        List<NodeExecution> list = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .eq(NodeExecution::getNodeKey, nodeKey));
        assertThat(list).hasSize(1);
        return list.get(0);
    }

    /** 计数：某工作流的 node_executions 里 SUCCESS 状态下、被复用的 LLM 节点耗时是否≈0（复用时 executor 未跑）。 */
    private void assertReusedFast(NodeExecution n, String label) {
        assertThat(n.getStatus())
                .as(label + " 应复用为 SUCCESS")
                .isEqualTo(NodeStatus.SUCCESS.name());
        assertThat(n.getDurationMs())
                .as(label + " 复用节点应几乎零耗时（durationMs<500）")
                .isNotNull()
                .isLessThan(500);
    }

    // ---------- 测试 ----------

    @Test
    @DisplayName("续跑-复用已成功节点：源执行前半段 SUCCESS/后半段 FAILED，rerun 后 LLM 复用旧输出不重跑")
    void rerunShouldReuseSuccessfulNodesAndNotRerunThem() {
        // 1) 造源执行：LLM 成功、HTTP 失败
        Long wfId = buildSuccessThenFailWorkflow();
        Long sourceId = executionService.startExecution(wfId, Map.of("topic", "续跑测试"));
        WorkflowExecution sourceExec = awaitTerminal(sourceId);
        assertThat(sourceExec.getStatus())
                .as("源执行命中 HTTP 不可达节点应落 FAILED")
                .isEqualTo(NodeStatus.FAILED.name());

        NodeExecution srcLlm = detailOf(sourceId, "llm_1");
        assertThat(srcLlm.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());
        String srcLlmOutput = srcLlm.getOutput();
        assertThat(srcLlmOutput).isNotBlank();

        // 2) 关键证明：执行后把 LLM 节点 config 改掉。
        //    若 rerun 复用旧输出，则新执行 LLM 输出仍等于旧输出；
        //    若真重跑，会按新 config 得到不同输出（stub 会回显模型名，仍相同——故改 model 使其可辨）。
        WorkflowNode llmNode = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery()
                        .eq(WorkflowNode::getWorkflowId, wfId)
                        .eq(WorkflowNode::getNodeKey, "llm_1")).get(0);
        llmNode.setConfig("{\"model\":\"CHANGED-MODEL\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}");
        nodeMapper.updateById(llmNode);

        // 3) 续跑
        Long newId = executionService.rerun(sourceId);
        assertThat(newId).isNotEqualTo(sourceId);
        WorkflowExecution newExec = awaitTerminal(newId);
        // HTTP 仍不可达，新执行必然再次 FAILED；但我们关心的前半段已复用
        assertThat(newExec.getStatus()).isEqualTo(NodeStatus.FAILED.name());

        // 4) 断言：新执行 LLM 复用旧输出（不含 CHANGED-MODEL），且几乎零耗时
        NodeExecution newLlm = detailOf(newId, "llm_1");
        assertReusedFast(newLlm, "llm_1");
        assertThat(newLlm.getOutput())
                .as("复用节点应保留源输出，而非按改后的 config 重跑")
                .isEqualTo(srcLlmOutput);
        assertThat(newLlm.getOutput())
                .as("复用节点输出不应包含改后的模型名 CHANGED-MODEL")
                .doesNotContain("CHANGED-MODEL");

        // 5) 后半段 HTTP 仍真跑（并失败）——证明「只有后半段真重跑」
        NodeExecution newHttp = detailOf(newId, "http_1");
        assertThat(newHttp.getStatus()).isEqualTo(NodeStatus.FAILED.name());
        assertThat(newHttp.getErrorMessage()).isNotBlank();
    }

    @Test
    @DisplayName("续跑-源执行不存在：抛 WorkflowNotFoundException（映射 404/1003）")
    void rerunMissingSourceShouldThrowNotFound() {
        assertThatThrownBy(() -> executionService.rerun(-999_999L))
                .isInstanceOf(WorkflowNotFoundException.class);
    }

    @Test
    @DisplayName("续跑-源执行已成功：抛 IllegalArgumentException（无需续跑）")
    void rerunSuccessfulSourceShouldThrowIllegalArgument() {
        // 直线图 START→LLM→END 全部成功（无失败节点）
        Long wfId = insertDefinition("RR-全成功-" + System.nanoTime());
        Long startId = insertNode(wfId, "start", NodeType.START, null);
        Long llmId = insertNode(wfId, "llm_1", NodeType.LLM,
                "{\"model\":\"deepseek-chat\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}");
        Long endId = insertNode(wfId, "end", NodeType.END, "\"{{llm_1}}\"");
        insertEdge(wfId, startId, llmId);
        insertEdge(wfId, llmId, endId);

        Long execId = executionService.startExecution(wfId, Map.of());
        WorkflowExecution exec = awaitTerminal(execId);
        assertThat(exec.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());

        assertThatThrownBy(() -> executionService.rerun(execId))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("已成功");
    }

    @Test
    @DisplayName("单节点重试-非 FAILED 节点：抛 IllegalArgumentException")
    void retryNonFailedNodeShouldThrowIllegalArgument() {
        Long wfId = buildSuccessThenFailWorkflow();
        Long sourceId = executionService.startExecution(wfId, Map.of());
        awaitTerminal(sourceId);

        // llm_1 在源执行里是 SUCCESS，不允许单节点重试
        assertThatThrownBy(() -> executionService.retryNode(sourceId, "llm_1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("只有 FAILED 节点可重试");
    }

    @Test
    @DisplayName("单节点重试-FAILED 节点：retryCount 递增，其余已成功节点复用")
    void retryFailedNodeShouldIncrementRetryCountAndReuseOthers() {
        Long wfId = buildSuccessThenFailWorkflow();
        Long sourceId = executionService.startExecution(wfId, Map.of());
        WorkflowExecution src = awaitTerminal(sourceId);
        assertThat(src.getStatus()).isEqualTo(NodeStatus.FAILED.name());

        NodeExecution srcLlm = detailOf(sourceId, "llm_1");
        String srcLlmOutput = srcLlm.getOutput();
        // 源 HTTP 节点 retryCount 初值应为 0
        int srcHttpRetry = detailOf(sourceId, "http_1").getRetryCount();
        assertThat(srcHttpRetry).isEqualTo(0);

        // 重试失败的 http_1
        Long newId = executionService.retryNode(sourceId, "http_1");
        awaitTerminal(newId);

        // ① http_1 的 retryCount = 源值 + 1
        NodeExecution newHttp = detailOf(newId, "http_1");
        assertThat(newHttp.getRetryCount())
                .as("重试目标节点 retryCount 应递增")
                .isEqualTo(srcHttpRetry + 1);

        // ② llm_1 已成功 → 复用旧输出、几乎零耗时
        NodeExecution newLlm = detailOf(newId, "llm_1");
        assertReusedFast(newLlm, "llm_1");
        assertThat(newLlm.getOutput()).isEqualTo(srcLlmOutput);
    }
}
