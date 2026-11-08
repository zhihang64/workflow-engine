package com.workflow.engine.common;

import java.time.Instant;

/**
 * 统一响应体（企业级 API 契约）。
 *
 * <p>为什么要有它：
 * <ul>
 *   <li><b>前端统一处理</b>：无论成功失败，前端只认 {code, message, data}，一套拦截器搞定，
 *       不必每个接口判断返回形状。</li>
 *   <li><b>可观测</b>：每次响应带 timestamp，配合 traceId（后续加）能串起一次请求全链路。</li>
 *   <li><b>契约稳定</b>：业务代码只返回数据本身（data），成功包装、异常映射由框架层统一完成，
 *       改包装格式只改一处。</li>
 * </ul>
 *
 * <p>约定：{@code code=0} 表示成功；非 0 为业务错误码（对照 LLD §4.4：1001 参数 / 1002 DAG /
 * 1003 不存在 / 1004 状态冲突 / 2001 服务内部）。HTTP 状态码仍单独表达传输层语义（200/400/404/409/500）。
 *
 * @param code      业务码，0 成功
 * @param message   人类可读消息
 * @param data      业务数据（成功时）；错误时为 null
 * @param timestamp 响应时间戳（毫秒）
 * @param <T>       数据类型
 */
public record ApiResponse<T>(int code, String message, T data, long timestamp) {

    /** 成功（带数据）：code=0。 */
    public static <T> ApiResponse<T> ok(T data) {
        return new ApiResponse<>(0, "success", data, Instant.now().toEpochMilli());
    }

    /** 成功（无数据体，如删除）：code=0。 */
    public static ApiResponse<Void> ok() {
        return new ApiResponse<>(0, "success", null, Instant.now().toEpochMilli());
    }

    /** 失败：给定业务码 + 消息，data 恒为 null。 */
    public static <T> ApiResponse<T> fail(int code, String message) {
        return new ApiResponse<>(code, message, null, Instant.now().toEpochMilli());
    }
}
