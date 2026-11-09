package com.workflow.engine.agent.runtime;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AgentOutputParser} 单元测试 —— ReAct 解析容错灵魂。
 *
 * <p>模型输出格式极不稳定：可能裹 ```json 围栏、可能夹带解释文字、可能干脆不返回 JSON。
 * 解析器的铁律是「永不抛、永不 null」——任何怪输入都要退化成「把原文当最终答案」，
 * 让 ReAct 循环能继续跑而不是崩在解析上。本类就把这些异常形态逐个钉死。
 */
class AgentOutputParserTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final AgentOutputParser parser = new AgentOutputParser(objectMapper);

    @Test
    @DisplayName("标准 action：解析出工具名与参数字符串")
    void parsePlainAction() {
        String raw = "{\"thought\":\"我要算一下\",\"action\":\"calculator\",\"args\":{\"expression\":\"3*7+1\"}}";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isAction()).isTrue();
        assertThat(step.thought()).isEqualTo("我要算一下");
        assertThat(step.toolCall().toolName()).isEqualTo("calculator");
        assertThat(step.toolCall().argumentsJson()).contains("3*7+1");
    }

    @Test
    @DisplayName("标准 final：解析出最终答案")
    void parsePlainFinal() {
        String raw = "{\"thought\":\"得出结果\",\"final_answer\":\"22\"}";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isFinal()).isTrue();
        assertThat(step.finalAnswer()).isEqualTo("22");
        assertThat(step.thought()).isEqualTo("得出结果");
    }

    @Test
    @DisplayName("裹了 ```json 围栏：剥掉围栏仍能解析")
    void parseFencedJson() {
        String raw = "```json\n{\"thought\":\"思考\",\"action\":\"current_time\",\"args\":{}}\n```";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isAction()).isTrue();
        assertThat(step.toolCall().toolName()).isEqualTo("current_time");
    }

    @Test
    @DisplayName("JSON 前后夹带解释文字：截取第一个 { 到最后一个 } 后解析")
    void parseJsonWithSurroundingText() {
        String raw = "好的，我这样想：{\"thought\":\"算数\",\"action\":\"calculator\",\"args\":\"{\\\"expression\\\":\\\"1+1\\\"}\"} 就是这样。";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isAction()).isTrue();
        assertThat(step.toolCall().toolName()).isEqualTo("calculator");
    }

    @Test
    @DisplayName("整段不是 JSON：退化为「把原文当最终答案」，不抛异常")
    void parseNonJsonFallsBackToRawFinalAnswer() {
        String raw = "答案是 42，我不需要用工具。";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isFinal()).isTrue();
        assertThat(step.finalAnswer()).isEqualTo(raw);
    }

    @Test
    @DisplayName("空输出：退化为占位最终答案，不抛异常")
    void parseEmptyOutput() {
        ParsedStep step = parser.parse("");

        assertThat(step.isFinal()).isTrue();
        assertThat(step.finalAnswer()).isNotBlank();
    }

    @Test
    @DisplayName("JSON 但既无 action 也无 final_answer：整段当作最终答案")
    void parseJsonWithoutKnownKeys() {
        String raw = "{\"foo\":\"bar\"}";

        ParsedStep step = parser.parse(raw);

        assertThat(step.isFinal()).isTrue();
        assertThat(step.finalAnswer()).contains("foo");
    }
}
