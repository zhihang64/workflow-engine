package com.workflow.engine.agent.tool;

import com.workflow.engine.agent.tool.builtin.CalculatorTool;
import com.workflow.engine.agent.tool.builtin.CurrentTimeTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * {@link ToolRegistry} + 内置工具单元测试 —— 工具层契约。
 *
 * <p>覆盖三件必测的事：
 * <ol>
 *   <li>注册表按名查找、重名/空名要炸（防止两个工具抢同一个名字，模型调谁都含糊）；</li>
 *   <li>Calculator 的表达式解析器算得对（这是 ReAct 验收 demo 的核心工具，3×7+1=22）；</li>
 *   <li>工具执行失败时返回 ToolResult.failure 而不是抛异常（失败信息要能被喂回模型当 Observation）。</li>
 * </ol>
 */
class ToolRegistryTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private ToolRegistry registryOf(Tool... tools) {
        return new ToolRegistry(List.of(tools));
    }

    @Test
    @DisplayName("注册表：按名能找到工具，names 按字典序、contains 正确")
    void registryFindAndNames() {
        Tool calc = new CalculatorTool(objectMapper);
        Tool now = new CurrentTimeTool(objectMapper);
        ToolRegistry registry = registryOf(calc, now);

        assertThat(registry.contains("calculator")).isTrue();
        assertThat(registry.find("calculator")).isPresent();
        assertThat(registry.find("nope")).isEmpty();
        assertThat(registry.names()).containsExactly("calculator", "current_time"); // TreeMap 排序
        assertThat(registry.describe()).contains("calculator").contains("current_time");
    }

    @Test
    @DisplayName("注册表：重名工具直接抛异常（避免模型调谁含糊）")
    void registryRejectsDuplicateName() {
        Tool a = fakeTool("dup");
        Tool b = fakeTool("dup");

        assertThatThrownBy(() -> registryOf(a, b))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    @DisplayName("Calculator：3*7+1 = 22（验收 demo 的算式）")
    void calculatorComputesDemoExpression() {
        ToolResult result = new CalculatorTool(objectMapper).execute("{\"expression\":\"3*7+1\"}");

        assertThat(result.success()).isTrue();
        assertThat(result.output()).isEqualTo("22");
    }

    @Test
    @DisplayName("Calculator：带括号与负号、小数去尾零")
    void calculatorHandlesParensAndDecimal() {
        CalculatorTool calc = new CalculatorTool(objectMapper);

        assertThat(calc.execute("{\"expression\":\"(1+2)*3\"}").output()).isEqualTo("9");
        assertThat(calc.execute("{\"expression\":\"-5+2\"}").output()).isEqualTo("-3");
        assertThat(calc.execute("{\"expression\":\"10/4\"}").output()).isEqualTo("2.5");
    }

    @Test
    @DisplayName("Calculator：除零返回 failure 而非抛异常")
    void calculatorDivideByZeroReturnsFailure() {
        ToolResult result = new CalculatorTool(objectMapper).execute("{\"expression\":\"1/0\"}");

        assertThat(result.success()).isFalse();
        assertThat(result.toObservation()).startsWith("工具执行失败：");
    }

    @Test
    @DisplayName("Calculator：缺 expression 参数返回 failure")
    void calculatorMissingArgReturnsFailure() {
        ToolResult result = new CalculatorTool(objectMapper).execute("{}");

        assertThat(result.success()).isFalse();
    }

    // ---------- 辅助 ----------

    private Tool fakeTool(String name) {
        return new Tool() {
            @Override
            public String name() {
                return name;
            }

            @Override
            public String description() {
                return "fake";
            }

            @Override
            public String parametersSchema() {
                return "{}";
            }

            @Override
            public ToolResult execute(String argumentsJson) {
                return ToolResult.success("ok");
            }
        };
    }
}
