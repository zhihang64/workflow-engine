package com.workflow.engine.agent.runtime;

/**
 * Agent 步骤监听器 —— ReAct 循环每走到一个关键节点就回调一次，用于把过程推给外部（SSE/日志）。
 *
 * <p><b>为什么用观察者模式而不是让 AgentRuntime 直接依赖 SseEventHub</b>：
 * {@link AgentRuntime} 是纯运行时逻辑（灵魂），不该认识 Web/SSE 这类传输细节。
 * 抽一个回调接口后：
 * <ul>
 *   <li>{@code AgentExecutor} 传入一个把事件转成 SSE 的实现</li>
 *   <li>单测里传入一个收集器实现，就能断言「循环确实走了这几步」</li>
 *   <li>将来换 WebSocket / 落日志，只要换实现，循环一行不改</li>
 * </ul>
 *
 * <p>这与引擎里 {@code ExecutionListener} 的套路完全一致 —— 同一套「核心不依赖传输层」的设计。
 *
 * <p><b>{@link #NOOP}</b>：不需要可观测时传它，省掉空判断。
 */
public interface AgentStepListener {

    /**
     * 模型产出一次思考（含本步的 action 或 final_answer 意图）。
     *
     * @param step    第几步
     * @param thought 思考内容
     */
    void onThought(int step, String thought);

    /**
     * 决定调用某个工具。
     *
     * @param step       第几步
     * @param toolName   工具名
     * @param arguments  参数 JSON
     */
    void onAction(int step, String toolName, String arguments);

    /**
     * 工具返回观察结果。
     *
     * @param step        第几步
     * @param observation 观察文本
     */
    void onObservation(int step, String observation);

    /**
     * 产出最终答案。
     *
     * @param step   第几步
     * @param answer 最终答案
     */
    void onFinalAnswer(int step, String answer);

    /** 空实现 —— 不需要可观测时用它。 */
    AgentStepListener NOOP = new AgentStepListener() {
        @Override
        public void onThought(int step, String thought) {
        }

        @Override
        public void onAction(int step, String toolName, String arguments) {
        }

        @Override
        public void onObservation(int step, String observation) {
        }

        @Override
        public void onFinalAnswer(int step, String answer) {
        }
    };
}
