package com.workflow.engine.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.controller.WorkflowNotFoundException;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.mapper.WorkflowDefinitionMapper;
import com.workflow.engine.mapper.WorkflowEdgeMapper;
import com.workflow.engine.mapper.WorkflowExecutionMapper;
import com.workflow.engine.mapper.WorkflowNodeMapper;
import com.workflow.engine.model.dto.ExecutionReplayVO;
import com.workflow.engine.model.dto.ReplayNodeVO;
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
 * {@link ExecutionService#replay(Long)} 集成测试 —— V1.1 · D2 执行链路可回放。
 *
 * <p><b>为什么单独建类</b>：{@code ExecutionServiceIntegrationTest} 验的是「落库写对没」；
 * 本类验的是「回放把落库数据按时序 + 依赖重组成时间轴对不对」——这是 D2 的核心交付，
 * 关注点不同，分开写更容易读懂。
 *
 * <p><b>为什么不用 @Transactional</b>：同 ExecutionServiceIntegrationTest，startExecution 是异步，
 * 数据必须真提交才能被异步线程看见；测试后手动 cleanup 删干净。
 */
@SpringBootTest
class ExecutionReplayIntegrationTest {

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

    /** START → LLM → END 直线图（同 ExecutionServiceIntegrationTest，走 stub LLM）。 */
    private Long buildStraightLineWorkflow() {
        Long wfId = insertDefinition("RP-直线图-" + System.nanoTime());
        Long startId = insertNode(wfId, "start", NodeType.START, null);
        Long llmId = insertNode(wfId, "llm_1", NodeType.LLM,
                "{\"model\":\"deepseek-chat\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}");
        Long endId = insertNode(wfId, "end", NodeType.END, "\"{{llm_1}}\"");
        insertEdge(wfId, startId, llmId);
        insertEdge(wfId, llmId, endId);
        return wfId;
    }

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

    @Test
    @DisplayName("回放-成功链路：节点按时序排列，每个节点带 offsetMs 与 dependsOn，并带出 traceId")
    void replayShouldRebuildTimelineInOrderWithDepsAndOffsets() {
        Long wfId = buildStraightLineWorkflow();
        Long executionId = executionService.startExecution(wfId, Map.of("topic", "回放测试"));
        awaitTerminal(executionId);

        ExecutionReplayVO replay = executionService.replay(executionId);

        // ① 顶层执行信息带全
        assertThat(replay.getExecutionId()).isEqualTo(executionId);
        assertThat(replay.getWorkflowId()).isEqualTo(wfId);
        assertThat(replay.getStatus()).isEqualTo(NodeStatus.SUCCESS.name());
        assertThat(replay.getTraceId()).isNotBlank();     // D1 已落 trace_id，回放要带出
        assertThat(replay.getInput()).contains("回放测试");

        // ② 三个节点按时序（start→llm_1→end）
        List<ReplayNodeVO> nodes = replay.getNodes();
        assertThat(nodes).hasSize(3);
        assertThat(nodes).extracting(ReplayNodeVO::getNodeKey)
                .containsExactly("start", "llm_1", "end");
        assertThat(nodes).extracting(ReplayNodeVO::getStatus)
                .containsOnly(NodeStatus.SUCCESS.name());

        // ③ 每个节点都算出了相对偏移 offsetMs（>=0 且单调不减，因已按 startedAt 排）
        Long prev = -1L;
        for (ReplayNodeVO n : nodes) {
            assertThat(n.getOffsetMs()).isNotNull().isGreaterThanOrEqualTo(0L);
            assertThat(n.getOffsetMs()).isGreaterThanOrEqualTo(prev);
            prev = n.getOffsetMs();
            assertThat(n.getDurationMs()).isNotNull();
        }

        // ④ 依赖关系正确：start 无上游，llm_1 依赖 start，end 依赖 llm_1
        Map<String, List<String>> deps = new java.util.HashMap<>();
        for (ReplayNodeVO n : nodes) {
            deps.put(n.getNodeKey(), n.getDependsOn());
        }
        assertThat(deps.get("start")).isEmpty();
        assertThat(deps.get("llm_1")).containsExactly("start");
        assertThat(deps.get("end")).containsExactly("llm_1");
    }

    @Test
    @DisplayName("回放-执行不存在：抛 WorkflowNotFoundException（映射 404/1003）")
    void replayMissingExecutionShouldThrowNotFound() {
        assertThatThrownBy(() -> executionService.replay(-999_999L))
                .isInstanceOf(WorkflowNotFoundException.class);
    }

    @Test
    @DisplayName("回放-参数为空：抛 IllegalArgumentException（映射 400/1001）")
    void replayNullIdShouldThrowIllegalArgument() {
        assertThatThrownBy(() -> executionService.replay(null))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
