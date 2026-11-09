package com.workflow.engine.engine.event;

/**
 * Agent 单步事件 —— ReAct 循环每走一步就广播一条，供前端逐步骤可视化。
 *
 * <p><b>为什么需要它</b>：Agent 是黑盒——模型内部怎么想的肉眼看不见。
 * 把「Thought / Action / Observation / FinalAnswer」每一步都通过 SSE 推出去，
 * 前端就能画成一条「推理时间线」，这正是「可观测」卖点落到 Agent 上的体现。
 *
 * <p><b>字段设计</b>：
 * <ul>
 *   <li>{@code executionId} / {@code nodeKey}：定位是哪次执行、DAG 里的哪个 Agent 节点</li>
 *   <li>{@code step}：第几步（从 1 开始）</li>
 *   <li>{@code phase}：本步处于哪个阶段 —— THOUGHT / ACTION / OBSERVATION / FINAL</li>
 *   <li>{@code thought / action / actionArgs / observation / finalAnswer}：各阶段对应内容，未到该阶段的为 null</li>
 *   <li>{@code timestamp}：毫秒时间戳</li>
 * </ul>
 *
 * <p>用 {@code record}：与 {@link NodeStatusEvent} 一脉相承的纯数据体，自动生成访问器与序列化支持。
 *
 * @param executionId 执行 id
 * @param nodeKey     Agent 节点 key
 * @param step        第几步（从 1 起）
 * @param phase       阶段：THOUGHT / ACTION / OBSERVATION / FINAL
 * @param thought     思考内容
 * @param action      工具名
 * @param actionArgs  工具参数
 * @param observation 工具返回的观察
 * @param finalAnswer 最终答案
 * @param timestamp   时间戳（毫秒）
 */
public record AgentStepEvent(
        Long executionId,
        String nodeKey,
        int step,
        String phase,
        String thought,
        String action,
        String actionArgs,
        String observation,
        String finalAnswer,
        long timestamp) {
}
