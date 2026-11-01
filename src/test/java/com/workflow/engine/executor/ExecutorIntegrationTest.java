package com.workflow.engine.executor;

import com.workflow.engine.engine.DagScheduler;
import com.workflow.engine.engine.ExecutionContext;
import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.infra.LlmClient;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 三个执行器 + 调度器的端到端串联测试。
 *
 * <p><b>为什么单独写这个测试类</b>：{@code DagSchedulerTest} 用的是假执行器，
 * 验证的是「调度逻辑对不对」；本测试类换成<b>真执行器</b>（LLM 部分用假客户端），
 * 验证的是「真执行器能不能被调度器正确驱动」—— 这是 M1 的 Definition of Done：
 * <b>直线图 START → LLM → END 端到端跑通</b>。
 *
 * <p><b>为什么不用 {@code @SpringBootTest}</b>：本测试只需要几个对象，
 * 手动 {@code new} 出来即可，不必启动 Spring 容器（启动约 5.6 秒，纯手工装配 0.1 秒级）。
 * 注意这不算「绕过 Spring」—— 执行器本身有 {@code @Component} 注解，
 * 容器扫描的逻辑已由启动冒烟测试覆盖；本测试关注的是行为正确性。
 *
 * <p><b>LLM 用假客户端</b>：真调 DeepSeek 要花钱、要网络、结果不确定，
 * 测试不能依赖它。用一个记录调用的假实现，既能断言「参数有没有正确传进去」，
 * 又能让输出可预测。
 */
class ExecutorIntegrationTest {

    /** 假大模型客户端：记录收到的参数，返回可预测文本。 */
    static class RecordingLlmClient implements LlmClient {
        /** 最后一次调用的模型名。 */
        String lastModel;
        /** 最后一次调用的提示词。 */
        String lastPrompt;
        /** 最后一次调用的温度。 */
        double lastTemperature;

        @Override
        public String chat(String model, String prompt, double temperature) {
            this.lastModel = model;
            this.lastPrompt = prompt;
            this.lastTemperature = temperature;
            return "模型回复(" + prompt + ")";
        }
    }

    // ---------- 构造工具 ----------

    static WorkflowNode node(long id, String key, NodeType type, String config) {
        WorkflowNode n = new WorkflowNode();
        n.setId(id);
        n.setNodeKey(key);
        n.setNodeType(type.name());
        n.setConfig(config);
        return n;
    }

    static WorkflowEdge edge(long sourceId, long targetId) {
        WorkflowEdge e = new WorkflowEdge();
        e.setSourceNodeId(sourceId);
        e.setTargetNodeId(targetId);
        return e;
    }

    /** 把三个真执行器装进调度器。 */
    static DagScheduler scheduler(ObjectMapper mapper, LlmClient client) {
        List<NodeExecutor> executors = List.of(
                new StartExecutor(),
                new EndExecutor(),
                new LlmExecutor(mapper, client));
        return new DagScheduler(executors, java.util.concurrent.Executors.newFixedThreadPool(4));
    }

    /**
     * M1 的 Definition of Done：直线图 START → LLM → END 端到端跑通。
     *
     * <p>这是 TODO 19 最核心的一条 —— 它同时验证了：调度器分层、状态机、上下文传递、
     * 以及三个真执行器都能被正确驱动。跑通它，M1-B 的主体功能就算打通了。
     */
    @Test
    @DisplayName("端到端：START → LLM → END 直线图跑通，最终输出含模型回复")
    void straightLineGraphShouldRunEndToEnd() {
        ObjectMapper mapper = new ObjectMapper();
        RecordingLlmClient client = new RecordingLlmClient();
        DagScheduler s = scheduler(mapper, client);

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START, null),
                node(2L, "llm_1", NodeType.LLM,
                        "{\"model\":\"deepseek-chat\",\"temperature\":0.3,\"promptTemplate\":\"总结：{{start}}\"}"),
                node(3L, "end", NodeType.END, "最终结果：{{llm_1}}"));
        List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));

        ExecutionContext ctx = new ExecutionContext(Map.of("topic", "碳足迹"));

        NodeStatus result = s.schedule(nodes, edges, ctx);

        // ① 工作流整体成功
        assertThat(result).isEqualTo(NodeStatus.SUCCESS);

        // ② 模型参数被正确解析并传给了客户端
        assertThat(client.lastModel).isEqualTo("deepseek-chat");
        assertThat(client.lastTemperature).isEqualTo(0.3);

        // ③ 三个节点的输出都写进了上下文（可被下游 {{nodeKey}} 引用）
        assertThat(ctx.getOutput("start")).isNotNull();
        assertThat(ctx.getOutput("llm_1")).isNotNull();
        assertThat(ctx.getOutput("end")).isNotNull();

        // ④ 端到端数据流验证：END 的输出里应包含模型回复
        assertThat(ctx.getOutput("end").output()).contains("模型回复");
    }

    /**
     * 模型参数缺省时应走默认值 —— 验证 config 里的字段是可选的。
     *
     * <p>为什么这条值得测：用户在画布上新建 LLM 节点时可能只填提示词、不填模型名。
     * 若实现里直接 {@code root.get("model")} 拿 null 再传下去，
     * 就会把一个 null 模型名发给客户端 —— 到真调用时才会报一个莫名其妙的错。
     * 断言默认值存在，等于把「字段可省略」这个约定钉住。
     */
    @Test
    @DisplayName("LLM config 缺省字段：应使用默认 model 与 temperature")
    void llmConfigShouldFallBackToDefaults() {
        ObjectMapper mapper = new ObjectMapper();
        RecordingLlmClient client = new RecordingLlmClient();
        DagScheduler s = scheduler(mapper, client);

        // config 里只有 promptTemplate，没有 model / temperature
        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START, null),
                node(2L, "llm_1", NodeType.LLM, "{\"promptTemplate\":\"你好\"}"),
                node(3L, "end", NodeType.END, null));
        List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));

        NodeStatus result = s.schedule(nodes, edges, new ExecutionContext(Map.of()));

        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        assertThat(client.lastModel).isEqualTo("deepseek-chat");   // 默认模型
        assertThat(client.lastTemperature).isEqualTo(0.7);         // 默认温度
    }

    /**
     * config 是非法 JSON 时，LLM 节点应返回失败、整条工作流失败、且 END 不执行。
     *
     * <p>这验证的是「执行器内部出错时，错误被正确转成 NodeResult.failure 并向上传递」，
     * 而不是让异常穿透整个调度链路。也顺便验证了快速失败：END 节点一次都没跑。
     */
    @Test
    @DisplayName("非法 config：LLM 节点失败并快速中断，END 不执行")
    void invalidConfigShouldFailFast() {
        ObjectMapper mapper = new ObjectMapper();
        RecordingLlmClient client = new RecordingLlmClient();
        DagScheduler s = scheduler(mapper, client);

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START, null),
                node(2L, "llm_1", NodeType.LLM, "这不是合法JSON{{{"),   // 故意写坏
                node(3L, "end", NodeType.END, "结果：{{llm_1}}"));
        List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));

        ExecutionContext ctx = new ExecutionContext(Map.of());
        NodeStatus result = s.schedule(nodes, edges, ctx);

        // 工作流整体失败
        assertThat(result).isEqualTo(NodeStatus.FAILED);
        // 快速失败：END 没有执行，所以它没有输出
        assertThat(ctx.getOutput("end")).isNull();
        // 失败节点自身留有失败信息
        assertThat(ctx.getOutput("llm_1")).isNull();   // 失败节点不写上下文（只写成功的）
    }

    /**
     * START / END 执行器：透传输入。
     *
     * <p>这两个执行器逻辑极简，但「极简」不等于「不必测」——
     * 测它们的价值在于固定契约：输入什么就输出什么，不做任何加工。
     * 将来若有人想给 START 加「校验输入」的逻辑，这条测试会立刻失败，
     * 迫使改动者先想清楚「这样加对不对」。
     */
    @Test
    @DisplayName("START / END 执行器：输入原样透传")
    void startAndEndShouldPassThrough() {
        StartExecutor startExecutor = new StartExecutor();
        EndExecutor endExecutor = new EndExecutor();

        assertThat(startExecutor.type()).isEqualTo(NodeType.START);
        assertThat(endExecutor.type()).isEqualTo(NodeType.END);

        NodeResult startResult = startExecutor.execute("原始输入");
        assertThat(startResult.isSuccess()).isTrue();
        assertThat(startResult.output()).isEqualTo("原始输入");

        NodeResult endResult = endExecutor.execute("最终结果");
        assertThat(endResult.isSuccess()).isTrue();
        assertThat(endResult.output()).isEqualTo("最终结果");
    }
}
