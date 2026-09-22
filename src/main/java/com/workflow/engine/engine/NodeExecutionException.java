package com.workflow.engine.engine;

/**
 * 节点执行失败，且已经无法继续（重试耗尽 / 非可重试错误）。
 *
 * <p><b>与 {@link NodeResult#failure} 的分工</b>（容易混，先说清）：
 * <ul>
 *   <li>{@link NodeResult#failure} —— <b>结果</b>层面的失败。执行器把失败如实返回，
 *       调度器拿到后<b>可以决定重试</b>，也可能最终接受这个失败</li>
 *   <li>本异常 —— <b>流程</b>层面的失败。表示「这个节点彻底没救了，整条工作流必须中断」，
 *       是调度器在重试策略用尽后主动抛出的信号</li>
 * </ul>
 * 所以本异常是<b>调度器抛的</b>，不是执行器抛的。执行器只返回 {@code NodeResult}。
 *
 * <p><b>为什么继承 RuntimeException</b>：与 {@link CyclicGraphException} 一致 ——
 * 节点失败是运行期状况，不该逼着每一层调用者写 try-catch。
 * 而且调度器的快速失败逻辑本来就要接住它，接在正确的位置（主循环）就够了。
 *
 * <p><b>为什么单独建类而不是复用 RuntimeException</b>：上游（service 层 / 全局异常处理器）
 * 需要区分「节点执行失败」与「参数错误 / 数据库错误」，才能给出合适的 HTTP 状态码和提示。
 * 靠异常类型区分，比靠解析消息字符串可靠得多。
 */
public class NodeExecutionException extends RuntimeException {

    // 序列化版本号：Throwable 实现了 Serializable，Java 规定这类类应显式声明。
    private static final long serialVersionUID = 1L;

    /** 失败的节点业务键（如 {@code llm_1}）。用于定位是哪个方块出了问题。 */
    private final String nodeKey;

    /**
     * 构造器。
     *
     * <p>用 {@code cause} 保留原始异常链 —— 这是排查的关键：
     * 如果只传消息，堆栈里就看不到「原始异常是在哪一行抛的」。
     * 例如 LLM 调用超时的 {@code SocketTimeoutException} 会被一路带上来。
     *
     * @param nodeKey 失败的节点业务键
     * @param message 失败说明
     * @param cause   导致失败的原始异常，可为 null
     */
    public NodeExecutionException(String nodeKey, String message, Throwable cause) {
        // 把 nodeKey 直接拼进消息：日志里出现「节点 [llm_1] 执行失败」比只写「执行失败」好定位得多。
        // 同时单独存字段，供上游结构化使用（不必解析字符串）。
        super("节点 [" + nodeKey + "] 执行失败：" + message, cause);
        this.nodeKey = nodeKey;
    }

    /**
     * @return 失败的节点业务键
     */
    public String getNodeKey() {
        return nodeKey;
    }
}
