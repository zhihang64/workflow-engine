package com.workflow.engine.agent.runtime;

import com.workflow.engine.agent.tool.ToolCall;

/**
 * 解析后的一步（不可变）—— {@link AgentOutputParser} 的输出，
 * 是「调工具」还是「给最终答案」二选一。
 *
 * <p><b>用一个类型表达两种可能</b>：ReAct 循环每步只有两种归宿 ——
 * {@link #action() 有工具调用} 或 {@link #finalAnswer() 有最终答案}。
 * 用「kind 枚举 + 两个可空字段」而不是两条继承体系，是因为这里状态太轻，
 * 一个 record + {@link Kind} 就够，读代码一行判断 {@code step.isFinal()} 即可分派。
 *
 * @param kind        本步类型
 * @param thought     模型的思考（可能为空串）
 * @param toolCall    若 {@code kind == ACTION}，要执行的工具调用；否则 null
 * @param finalAnswer 若 {@code kind == FINAL}，最终答案；否则 null
 * @param raw         模型原始输出（解析异常/兜底时保留，便于日志与 SSE 呈现）
 */
public record ParsedStep(Kind kind, String thought, ToolCall toolCall, String finalAnswer, String raw) {

    /** 本步类型。 */
    public enum Kind {
        /** 需要调用工具。 */
        ACTION,
        /** 产出最终答案，结束。 */
        FINAL
    }

    /** 构造「调工具」步骤。 */
    public static ParsedStep toolCall(String thought, ToolCall toolCall, String raw) {
        return new ParsedStep(Kind.ACTION, thought, toolCall, null, raw);
    }

    /** 构造「最终答案」步骤。 */
    public static ParsedStep finalAnswer(String thought, String finalAnswer) {
        return new ParsedStep(Kind.FINAL, thought, null, finalAnswer, finalAnswer);
    }

    /** 构造「非 JSON 文本当最终答案」步骤（招式②）。 */
    public static ParsedStep rawTextFinalAnswer(String raw) {
        String answer = raw == null ? "" : raw.trim();
        return new ParsedStep(Kind.FINAL, "", null, answer, raw);
    }

    /** @return 是否本步即为最终答案 */
    public boolean isFinal() {
        return kind == Kind.FINAL;
    }

    /** @return 是否本步要调用工具 */
    public boolean isAction() {
        return kind == Kind.ACTION;
    }
}
