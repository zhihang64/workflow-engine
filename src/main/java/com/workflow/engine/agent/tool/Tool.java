package com.workflow.engine.agent.tool;

/**
 * 工具协议 —— Agent 能调用的「一个能力」。
 *
 * <p><b>它解决什么问题</b>：ReAct 循环里，模型说「我要算 3*7+1」，引擎需要真的把这句意图
 * 变成一个可执行的调用。工具层就是「意图 → 执行」之间的桥：
 * <ul>
 *   <li>{@link #name()}：模型在 {@code action} 字段里报的名字，必须是稳定的短标识</li>
 *   <li>{@link #description()}：给模型看的自然语言说明，模型据此判断「该不该用这个工具」</li>
 *   <li>{@link #parametersSchema()}：参数契约（JSON Schema 字符串），既给模型看，也给调用前校验用</li>
 *   <li>{@link #execute(String)}：真正干活，入参是工具参数 JSON，返回 {@link ToolResult}</li>
 * </ul>
 *
 * <p><b>为什么 execute 的入参是 JSON 字符串而不是强类型对象</b>：
 * 工具的参数各不相同（计算器要 {@code expression}，时间工具要 {@code timezone}），
 * 用统一 JSON 入参 + 各工具自己解析，才让「一套注册表管所有工具」成为可能。
 * 这也和 ReAct 里模型输出 {@code args} 对象天然对齐。
 *
 * <p><b>为什么失败也返回 ToolResult 而不抛异常</b>：
 * 与 {@code NodeExecutor} 同一套哲学 —— 工具报错是「Observation」，要喂回给模型让它自我纠正，
 * 而不是炸掉整个 ReAct 循环。抛异常会把「模型纠错」这条最有价值的路径堵死。
 */
public interface Tool {

    /**
     * 工具名 —— 模型在 {@code action} 里引用的稳定标识（约定小写下划线，如 {@code calculator}）。
     *
     * @return 工具名，全局唯一
     */
    String name();

    /**
     * 工具说明 —— 给模型看的用途描述，模型据此挑选工具。
     *
     * @return 一句话说明
     */
    String description();

    /**
     * 参数 JSON Schema 字符串 —— 既回灌给模型作提示，也用于调用前的基础校验。
     *
     * @return JSON Schema 文本
     */
    String parametersSchema();

    /**
     * 执行工具。
     *
     * @param argumentsJson 工具参数（JSON 对象字符串，来自模型输出的 {@code args}）
     * @return 执行结果（成功携带输出，失败携带错误信息）
     */
    ToolResult execute(String argumentsJson);
}
