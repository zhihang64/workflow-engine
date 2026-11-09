package com.workflow.engine.agent.tool;

/**
 * 一次工具调用请求（不可变）—— 模型输出的 {@code action + args} 经解析后的产物。
 *
 * <p><b>为什么单独抽这个类型</b>：模型吐的是自由文本，解析器把它拆成
 * "调哪个工具（{@code toolName}）+ 参数是什么（{@code argumentsJson}）"。
 * 用一个 record 承载这对信息，ReAct 循环里「拿到 ToolCall → 查 ToolRegistry → execute」这条主线
 * 就非常干净，也不必把两个散落的字符串到处传。
 *
 * @param toolName      要调用的工具名（对应 {@link Tool#name()}）
 * @param argumentsJson 工具参数（JSON 对象字符串；模型没给参数时为空对象串 {@code "{}"}）
 */
public record ToolCall(String toolName, String argumentsJson) {
}
