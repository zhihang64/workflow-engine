package com.workflow.engine.agent.tool;

/**
 * 工具执行结果（不可变）。
 *
 * <p>用 {@code record}：纯数据搬运，自动生成构造器、访问器、{@code equals}/{@code hashCode}。
 *
 * <p>字段分工：成功看 {@code output}（{@code errorMessage} 为 null），失败看 {@code errorMessage}
 * （{@code output} 为 null）—— 与 {@code NodeResult} 保持一致的表达习惯，读代码不用切换心智模型。
 *
 * @param success      是否成功
 * @param output       成功时的输出文本（会作为 ReAct 的 Observation 喂回模型）
 * @param errorMessage 失败时的错误信息（同样作为 Observation 喂回模型，促其自我纠正）
 */
public record ToolResult(boolean success, String output, String errorMessage) {

    /**
     * 构造成功结果。
     *
     * @param output 输出文本
     * @return 成功结果
     */
    public static ToolResult success(String output) {
        return new ToolResult(true, output, null);
    }

    /**
     * 构造失败结果。
     *
     * @param errorMessage 错误信息
     * @return 失败结果
     */
    public static ToolResult failure(String errorMessage) {
        return new ToolResult(false, null, errorMessage);
    }

    /**
     * 转成喂回模型的 Observation 文本：成功给 output，失败给 {@code 工具执行失败：...}。
     *
     * <p>把「成功/失败取不同字段」这件事收敛在这里，ReAct 循环拼 Observation 时一行搞定，
     * 不必到处写三元判断。
     *
     * @return 观察文本
     */
    public String toObservation() {
        return success ? output : "工具执行失败：" + errorMessage;
    }
}
