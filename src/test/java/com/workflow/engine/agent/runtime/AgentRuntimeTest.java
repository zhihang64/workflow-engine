package com.workflow.engine.agent.runtime;

import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolRegistry;
import com.workflow.engine.agent.tool.ToolResult;
import com.workflow.engine.agent.tool.builtin.CalculatorTool;
import com.workflow.engine.infra.LlmClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AgentRuntime} 单元测试 —— ReAct 循环灵魂。
 *
 * <p><b>为什么要自带一个 FakeLlmClient</b>：真实 LLM 输出不确定、还要联网、要花钱。
 * 用一个「按预设脚本逐条吐 JSON」的假 client，就能把「第一步调工具→拿到观察→第二步给最终答案」
 * 这条 ReAct 主路径确定性地跑通、并验证每一步的 SSE 回调顺序。这是把不确定的 Agent 变成可测的关键一招。
 */
class AgentRuntimeTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 假 LLM：按脚本顺序一条条返回，脚本用完就返回兜底最终答案。 */
    private static final class ScriptedLlmClient implements LlmClient {
        private final Deque<String> script = new ArrayDeque<>();
        private final List<String> seenPrompts = new ArrayList<>();

        ScriptedLlmClient(String... responses) {
            for (String r : responses) {
                script.add(r);
            }
        }

        @Override
        public String chat(String model, String prompt, double temperature) {
            seenPrompts.add(prompt);
            return script.isEmpty() ? "{\"thought\":\"结束\",\"final_answer\":\"完成\"}" : script.poll();
        }
    }

    /** 记录所有回调，验证 SSE 顺序。 */
    private static final class RecordingListener implements AgentStepListener {
        final List<String> events = new ArrayList<>();

        @Override
        public void onThought(int step, String thought) {
            events.add(step + ":THOUGHT:" + thought);
        }

        @Override
        public void onAction(int step, String toolName, String args) {
            events.add(step + ":ACTION:" + toolName);
        }

        @Override
        public void onObservation(int step, String observation) {
            events.add(step + ":OBSERVATION:" + observation);
        }

        @Override
        public void onFinalAnswer(int step, String answer) {
            events.add(step + ":FINAL:" + answer);
        }
    }

    private AgentRuntime runtimeWith(LlmClient client, Tool... tools) {
        ToolRegistry registry = new ToolRegistry(List.of(tools));
        AgentOutputParser parser = new AgentOutputParser(objectMapper);
        return new AgentRuntime(client, registry, parser);
    }

    @Test
    @DisplayName("ReAct 主路径：先调 calculator 得观察 22，再给最终答案 22；SSE 回调顺序正确")
    void reactLoopCallsToolThenFinalAnswer() {
        ScriptedLlmClient llm = new ScriptedLlmClient(
                "{\"thought\":\"我需要算数\",\"action\":\"calculator\",\"args\":{\"expression\":\"3*7+1\"}}",
                "{\"thought\":\"算出来了\",\"final_answer\":\"22\"}"
        );
        AgentRuntime runtime = runtimeWith(llm, new CalculatorTool(objectMapper));
        RecordingListener listener = new RecordingListener();

        AgentRuntime.AgentOutcome outcome =
                runtime.run("deepseek-chat", "算一下 3*7+1", 0.3, List.of("calculator"), listener);

        assertThat(outcome.answer()).isEqualTo("22");
        assertThat(outcome.steps()).isEqualTo(2);
        assertThat(outcome.llmError()).isFalse();

        // 步骤 1：思考→动作→观察（观察里含工具结果 22）；步骤 2：思考→最终答案
        assertThat(listener.events).containsExactly(
                "1:THOUGHT:我需要算数",
                "1:ACTION:calculator",
                "1:OBSERVATION:22",
                "2:THOUGHT:算出来了",
                "2:FINAL:22"
        );
    }

    @Test
    @DisplayName("工具不存在：把错误当观察喂回模型，不崩")
    void unknownToolFeedsErrorAsObservation() {
        ScriptedLlmClient llm = new ScriptedLlmClient(
                "{\"thought\":\"乱调\",\"action\":\"ghost\",\"args\":{}}",
                "{\"thought\":\"算了\",\"final_answer\":\"ok\"}"
        );
        AgentRuntime runtime = runtimeWith(llm, new CalculatorTool(objectMapper));

        AgentRuntime.AgentOutcome outcome =
                runtime.run("deepseek-chat", "随便", 0.3, List.of(), AgentStepListener.NOOP);

        assertThat(outcome.answer()).isEqualTo("ok");
        // 第二轮的 prompt 里应含「不存在名为 ghost 的工具」
        assertThat(llm.seenPrompts.get(1)).contains("ghost");
    }

    @Test
    @DisplayName("白名单拦截：allowedTools 未含该工具时拒绝执行并说明")
    void allowedToolsEnforcesWhitelist() {
        ScriptedLlmClient llm = new ScriptedLlmClient(
                "{\"thought\":\"调计算器\",\"action\":\"calculator\",\"args\":{\"expression\":\"1+1\"}}",
                "{\"thought\":\"好\",\"final_answer\":\"2\"}"
        );
        AgentRuntime runtime = runtimeWith(llm, new CalculatorTool(objectMapper));

        // 白名单含一个别的工具、不含 calculator → calculator 被拦截
        AgentRuntime.AgentOutcome outcome =
                runtime.run("deepseek-chat", "算 1+1", 0.3, List.of("http_fetch"), AgentStepListener.NOOP);

        assertThat(llm.seenPrompts.get(1)).contains("不在本次允许范围内");
        assertThat(outcome.answer()).isEqualTo("2");
    }

    @Test
    @DisplayName("LLM 调用异常：判定 llmError，返回错误不做死循环")
    void llmExceptionBecomesLlmError() {
        LlmClient broken = (model, prompt, temperature) -> {
            throw new RuntimeException("网络断了");
        };
        AgentRuntime runtime = runtimeWith(broken, new CalculatorTool(objectMapper));

        AgentRuntime.AgentOutcome outcome =
                runtime.run("deepseek-chat", "做点什么", 0.3, List.of(), AgentStepListener.NOOP);

        assertThat(outcome.llmError()).isTrue();
        assertThat(outcome.answer()).contains("网络断了");
    }

    @Test
    @DisplayName("达到最大步数：强制收尾、hitLimit=true，不死循环")
    void hitsMaxStepsAndForceFinishes() {
        // 一个永远要求调工具的 client —— 模拟 Agent 死循环
        LlmClient looping = (model, prompt, temperature) ->
                "{\"thought\":\"还要继续\",\"action\":\"calculator\",\"args\":{\"expression\":\"1+1\"}}";
        AgentRuntime runtime = runtimeWith(looping, new CalculatorTool(objectMapper));

        AgentRuntime.AgentOutcome outcome =
                runtime.run("deepseek-chat", "永远算不完", 0.3, List.of("calculator"), AgentStepListener.NOOP);

        assertThat(outcome.hitLimit()).isTrue();
        assertThat(outcome.steps()).isEqualTo(AgentRuntime.MAX_STEPS);
        assertThat(outcome.answer()).isNotBlank();
    }

    /** 确认 Tool 接口在测试中可被自定义实现（工具层可扩展）。 */
    @Test
    @DisplayName("自定义工具可被注册并调用")
    void customToolWorks() {
        Tool echo = new Tool() {
            @Override
            public String name() {
                return "echo";
            }

            @Override
            public String description() {
                return "回显";
            }

            @Override
            public String parametersSchema() {
                return "{\"text\":\"string\"}";
            }

            @Override
            public ToolResult execute(String argumentsJson) {
                return ToolResult.success("echoed");
            }
        };
        ScriptedLlmClient llm = new ScriptedLlmClient(
                "{\"thought\":\"回显\",\"action\":\"echo\",\"args\":{}}",
                "{\"thought\":\"完\",\"final_answer\":\"done\"}"
        );
        AgentRuntime runtime = runtimeWith(llm, echo);
        RecordingListener listener = new RecordingListener();

        runtime.run("deepseek-chat", "回显一下", 0.3, List.of("echo"), listener);

        assertThat(listener.events).contains("1:OBSERVATION:echoed");
    }
}
