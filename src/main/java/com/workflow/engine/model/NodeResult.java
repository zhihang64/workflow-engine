package com.workflow.engine.model;

import com.workflow.engine.model.enums.NodeStatus;

/**
 * 单个节点的执行结果（不可变）。
 *
 * <p>用 {@code record} 而不是普通 class：这类「纯数据搬运工」不需要可变字段，
 * record 会自动生成构造器、访问器、{@code equals}/{@code hashCode}/{@code toString}，
 * 一行顶几十行样板代码。
 *
 * <p><b>注意访问器没有 {@code get} 前缀</b>：record 生成的是 {@code status()}、
 * {@code output()}，不是 {@code getStatus()}、{@code getOutput()}。
 *
 * <p>字段分工：成功看 {@code output}（{@code errorMessage} 为 null），
 * 失败看 {@code errorMessage}（{@code output} 为 null）。
 *
 * @param status       节点状态
 * @param output       节点输出内容，失败时为 null
 * @param errorMessage 失败原因，成功时为 null
 * @param durationMs   本次执行耗时（毫秒）
 */
public record NodeResult(NodeStatus status, String output, String errorMessage, long durationMs) {

    /**
     * 构造「成功」结果。
     *
     * @param output     节点输出内容
     * @param durationMs 耗时（毫秒）
     */
    public static NodeResult success(String output, long durationMs) {
        return new NodeResult(NodeStatus.SUCCESS, output, null, durationMs);
    }

    /**
     * 构造「失败」结果。
     *
     * @param errorMessage 失败原因
     * @param durationMs   耗时（毫秒）
     */
    public static NodeResult failure(String errorMessage, long durationMs) {
        return new NodeResult(NodeStatus.FAILED, null, errorMessage, durationMs);
    }

    /** @return 是否执行成功（下游判断要不要继续走这条分支时用） */
    public boolean isSuccess() {
        return status == NodeStatus.SUCCESS;
    }
}
