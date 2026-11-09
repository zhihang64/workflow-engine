package com.workflow.engine.service;

import com.workflow.engine.agent.runtime.AgentOutputParser;
import com.workflow.engine.agent.runtime.AgentRuntime;
import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolRegistry;
import com.workflow.engine.agent.tool.ToolResult;
import com.workflow.engine.engine.DagScheduler;
import com.workflow.engine.engine.ExecutionContext;
import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.engine.event.AgentStepEvent;
import com.workflow.engine.engine.sse.SseEventHub;
import com.workflow.engine.executor.AgentExecutor;
import com.workflow.engine.infra.LlmClient;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Agent 节点 DAG 集成测试 —— V1.1 · D5-6「Agent 只是 DAG 里一个节点」的端到端证明。
 *
 * <p><b>核心命题</b>：把 {@link AgentExecutor} 像 {@code LlmExecutor}/{@code HttpExecutor} 一样
 * 丢进 {@link DagScheduler}，引擎<b>一行都不改</b>就能把它当一个普通节点调度、执行、产出输出。
 * 这就是「把 Agent 关进 DAG 的笼子里」的技术兑现：确定性的 START/END 节点和自主的 AGENT 节点
 * 共存于同一张图，下游节点仍能用 {@code {{agent_1}}} 引用它的结果。
 *
 * <p><b>为什么不走 @SpringBootTest</b>：容器里已有 {@code @Primary} 的 {@link com.workflow.engine.infra.RoutingLlmClient}
 * 路由到真实 LLM；再塞一个 @Primary 假 client 会「多重 primary」冲突（且污染全量测试）。
 * 所以这里手工装配一条最小链路——也更纯粹地隔离出「DAG 调度 + Agent 执行」这段逻辑本身，
 * 不受数据库、事务、bean 装配干扰。数据库落库能力已由其它集成测试覆盖，此处专证调度闭环。
 */
class AgentNodeIntegrationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 脚本化 LLM：第一次要求调 echo 工具，第二次（prompt 里已含 Observation）给最终答案。 */
    private static final class ScriptedLlmClient implements LlmClient {
        @Override
        public String chat(String model, String prompt, double temperature) {
            if (prompt.contains("Observation:")) {
                return "{\"thought\":\"看到观察了\",\"final_answer\":\"完成：echoed\"}";
            }
            return "{\"thought\":\"先回显\",\"action\":\"echo\",\"args\":{\"text\":\"hi\"}}";
        }
    }

    private Tool echoTool() {
        return new Tool() {
            @Override
            public String name() {
                return "echo";
            }

            @Override
            public String description() {
                return "回显输入";
            }

            @Override
            public String parametersSchema() {
                return "{\"type\":\"object\",\"properties\":{\"text\":{\"type\":\"string\"}}}";
            }

            @Override
            public ToolResult execute(String argumentsJson) {
                return ToolResult.success("echoed");
            }
        };
    }

    private WorkflowNode node(long id, String nodeKey, NodeType type, String config) {
        WorkflowNode n = new WorkflowNode();
        n.setId(id);
        n.setNodeKey(nodeKey);
        n.setName(nodeKey);
        n.setNodeType(type.name());
        n.setConfig(config);
        return n;
    }

    private WorkflowEdge edge(long sourceId, long targetId) {
        WorkflowEdge e = new WorkflowEdge();
        e.setSourceNodeId(sourceId);
        e.setTargetNodeId(targetId);
        return e;
    }

    /** START / END 用真实执行器（简单透传），这样整条图是「真图」。 */
    private NodeExecutor passthrough(NodeType type) {
        return new NodeExecutor() {
            @Override
            public NodeType type() {
                return type;
            }

            @Override
            public NodeResult execute(String input) {
                return NodeResult.success(input, 0L);
            }
        };
    }

    @Test
    @DisplayName("START → AGENT → END：Agent 在 DAG 内自主调工具，最终答案传给下游 END")
    void agentNodeRunsInsideDagAndFeedsDownstream() {
        // 装配 Agent 执行器（ReAct 运行时 + 工具注册表 + SSE hub）
        ToolRegistry toolRegistry = new ToolRegistry(List.of(echoTool()));
        AgentRuntime agentRuntime = new AgentRuntime(
                new ScriptedLlmClient(), toolRegistry, new AgentOutputParser(objectMapper));
        AgentExecutor agentExecutor = new AgentExecutor(objectMapper, agentRuntime, new SseEventHub());

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            DagScheduler scheduler = new DagScheduler(
                    List.of(passthrough(NodeType.START), agentExecutor, passthrough(NodeType.END)),
                    pool);

            List<WorkflowNode> nodes = List.of(
                    node(1L, "start", NodeType.START, null),
                    node(2L, "agent_1", NodeType.AGENT,
                            "{\"goal\":\"回显 hi\",\"model\":\"deepseek-chat\",\"temperature\":0.3,"
                                    + "\"allowedTools\":[\"echo\"]}"),
                    node(3L, "end", NodeType.END, "\"{{agent_1}}\"")
            );
            List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));
            ExecutionContext ctx = new ExecutionContext(java.util.Map.of("input", "跑 agent"));

            NodeStatus status = scheduler.schedule(nodes, edges, ctx);

            // ① 整张图跑成功
            assertThat(status).isEqualTo(NodeStatus.SUCCESS);

            // ② Agent 节点产出最终答案（ReAct 调工具后的 final_answer）
            NodeResult agentOut = ctx.getOutput("agent_1");
            assertThat(agentOut).isNotNull();
            assertThat(agentOut.isSuccess()).isTrue();
            assertThat(agentOut.output()).contains("完成：echoed");

            // ③ END 节点拿到了 Agent 的输出（{{agent_1}} 引用成功）——证明它就是个普通上游节点
            NodeResult endOut = ctx.getOutput("end");
            assertThat(endOut).isNotNull();
            assertThat(endOut.output()).contains("完成：echoed");
        } finally {
            pool.shutdownNow();
        }
    }

    /** 捕获式 SSE hub：把广播出来的 Agent 单步事件收进列表，供断言（无真实订阅者也可用）。 */
    private static final class CapturingSseHub extends SseEventHub {
        final List<AgentStepEvent> agentSteps = new CopyOnWriteArrayList<>();

        @Override
        public void broadcastAgentStep(AgentStepEvent event) {
            agentSteps.add(event);
        }
    }

    @Test
    @DisplayName("DAG 执行：Agent 节点按 ReAct 过程推 AGENT_STEP（Thought→Action→Observation→Final）")
    void agentNodeEmitsAgentStepEventsThroughHub() {
        ToolRegistry toolRegistry = new ToolRegistry(List.of(echoTool()));
        AgentRuntime agentRuntime = new AgentRuntime(
                new ScriptedLlmClient(), toolRegistry, new AgentOutputParser(objectMapper));
        CapturingSseHub hub = new CapturingSseHub();
        AgentExecutor agentExecutor = new AgentExecutor(objectMapper, agentRuntime, hub);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            DagScheduler scheduler = new DagScheduler(
                    List.of(passthrough(NodeType.START), agentExecutor, passthrough(NodeType.END)),
                    pool);

            List<WorkflowNode> nodes = List.of(
                    node(1L, "start", NodeType.START, null),
                    node(2L, "agent_1", NodeType.AGENT,
                            "{\"goal\":\"回显 hi\",\"model\":\"deepseek-chat\",\"temperature\":0.3,"
                                    + "\"allowedTools\":[\"echo\"]}"),
                    node(3L, "end", NodeType.END, "\"{{agent_1}}\"")
            );
            List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));
            // 关键：带上 executionId，DagScheduler 才会把 _executionId/_nodeKey 注入 AGENT config
            ExecutionContext ctx = new ExecutionContext(java.util.Map.of("input", "跑 agent"), 9527L);

            NodeStatus status = scheduler.schedule(nodes, edges, ctx);
            assertThat(status).isEqualTo(NodeStatus.SUCCESS);

            // ① 收到了单步事件，且都定位到 agent_1 与本次执行 9527
            assertThat(hub.agentSteps).isNotEmpty();
            assertThat(hub.agentSteps).allSatisfy(e -> {
                assertThat(e.executionId()).isEqualTo(9527L);
                assertThat(e.nodeKey()).isEqualTo("agent_1");
            });

            // ② 完整覆盖 4 类 phase：THOUGHT / ACTION / OBSERVATION / FINAL
            List<String> phases = hub.agentSteps.stream().map(AgentStepEvent::phase).toList();
            assertThat(phases).contains("THOUGHT", "ACTION", "OBSERVATION", "FINAL");

            // ③ Action 事件带上了工具名，Observation 带上了工具返回
            AgentStepEvent action = hub.agentSteps.stream()
                    .filter(e -> "ACTION".equals(e.phase())).findFirst().orElseThrow();
            assertThat(action.action()).isEqualTo("echo");
            AgentStepEvent observation = hub.agentSteps.stream()
                    .filter(e -> "OBSERVATION".equals(e.phase())).findFirst().orElseThrow();
            assertThat(observation.observation()).isEqualTo("echoed");

            // ④ Final 事件带最终答案
            AgentStepEvent finalStep = hub.agentSteps.stream()
                    .filter(e -> "FINAL".equals(e.phase())).reduce((a, b) -> b).orElseThrow();
            assertThat(finalStep.finalAnswer()).contains("完成：echoed");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @DisplayName("上下文未绑定 executionId 时，Agent 照常执行但不推 SSE（可观测是增强非前提）")
    void agentNodeWithoutExecutionIdRunsButEmitsNothing() {
        ToolRegistry toolRegistry = new ToolRegistry(List.of(echoTool()));
        AgentRuntime agentRuntime = new AgentRuntime(
                new ScriptedLlmClient(), toolRegistry, new AgentOutputParser(objectMapper));
        CapturingSseHub hub = new CapturingSseHub();
        AgentExecutor agentExecutor = new AgentExecutor(objectMapper, agentRuntime, hub);

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            DagScheduler scheduler = new DagScheduler(
                    List.of(passthrough(NodeType.START), agentExecutor, passthrough(NodeType.END)),
                    pool);
            List<WorkflowNode> nodes = List.of(
                    node(1L, "start", NodeType.START, null),
                    node(2L, "agent_1", NodeType.AGENT,
                            "{\"goal\":\"回显 hi\",\"model\":\"deepseek-chat\",\"allowedTools\":[\"echo\"]}"),
                    node(3L, "end", NodeType.END, "\"{{agent_1}}\"")
            );
            List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));
            // 单参构造：executionId = null
            ExecutionContext ctx = new ExecutionContext(java.util.Map.of("input", "跑 agent"));

            NodeStatus status = scheduler.schedule(nodes, edges, ctx);
            assertThat(status).isEqualTo(NodeStatus.SUCCESS);
            assertThat(ctx.getOutput("agent_1").output()).contains("完成：echoed");
            // 未注入定位字段 → 不推任何单步事件
            assertThat(hub.agentSteps).isEmpty();
        } finally {
            pool.shutdownNow();
        }
    }
}
