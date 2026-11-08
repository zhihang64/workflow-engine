package com.workflow.engine.common;

import org.slf4j.MDC;

import java.util.UUID;

/**
 * 全链路追踪上下文（V1.1）。
 *
 * <p><b>解决什么问题</b>：一次执行会跨越 HTTP 请求线程 → 线程池异步线程 → N 个节点执行，
 * 日志散落在不同线程、不同时间点。没有 traceId 时，排查线上问题只能靠时间戳猜；
 * 有了 traceId，{@code grep <traceId> app.log} 就能把这整条执行的故事按顺序拉出来。
 *
 * <p><b>用 ThreadLocal 还是 MDC</b>：两者都要。
 * <ul>
 *   <li>{@link MDC}（Mapped Diagnostic Context）让 logback 的 pattern 里能写 {@code %X{traceId}}，
 *       每条日志自动带上前缀——这是"不用手写参数就能带出 traceId"的关键。</li>
 *   <li>{@link ThreadLocal} 让业务代码（Service/DagScheduler）不依赖 MDC 这个日志框架的概念，
 *       也能读到当前 traceId（例如落库时写进 {@code workflow_executions.trace_id}）。</li>
 * </ul>
 *
 * <p><b>⚠️ 跨线程的大坑</b>：MDC 和 ThreadLocal 都<b>不会</b>自动传播到线程池里的新线程。
 * 所以 {@code ExecutionServiceImpl} 在线程池 {@code submit} 之前，必须把 traceId 从当前线程
 * 取出来，在子线程的 run 方法里重新 {@link #set(String)} 一次，finally 里 {@link #clear()}。
 * 这是本项目最容易漏的一步（漏了的话，异步节点日志全都没有 traceId）。
 *
 * <p><b>为什么不用 Spring Cloud Sleuth / Micrometer Tracing</b>：
 * 本项目不引 Spring Cloud，为一个 traceId 拉进整套分布式追踪依赖不值得。
 * 一个 ThreadLocal + 一个 Filter + 一行 logback pattern 就能解决 90% 的排查需求。
 */
public final class TraceContext {

    /** MDC 里的键名，logback pattern 用 {@code %X{traceId}} 引用，两边必须一致。 */
    public static final String MDC_KEY = "traceId";

    /** HTTP 请求头里承载 traceId 的名字，允许上游网关/前端透传自己的 traceId。 */
    public static final String HEADER = "X-Trace-Id";

    private static final ThreadLocal<String> HOLDER = new ThreadLocal<>();

    private TraceContext() {
        // 工具类禁止实例化
    }

    /**
     * 为一次执行生成 traceId，格式 {@code trace-{executionId}-{8位随机}}。
     *
     * <p>为什么带 executionId 前缀：日志里一眼能看出这条是哪个执行的，
     * 且 executionId 是落库后才有的，天然唯一。
     *
     * @param executionId 执行记录主键
     * @return 生成的 traceId
     */
    public static String generateForExecution(Long executionId) {
        // ★ V1.1 关键：如果当前线程已经绑定了 traceId（来自 TraceFilter 读到的 X-Trace-Id 或上游），
        // 必须复用它，否则「请求这一跳」和「异步执行这一跳」的 traceId 会对不上，链路断成两截。
        // 只有上游没带 traceId 时，才在这个执行上生成一个带 executionId 前缀的新 id。
        String existing = get();
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        return "trace-" + executionId + "-" + UUID.randomUUID().toString().substring(0, 8);
    }

    /**
     * 生成一个独立的 traceId（无 executionId 时用，例如请求还没落库）。
     */
    public static String generate() {
        return "trace-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    /**
     * 绑定 traceId 到当前线程：同时写进 ThreadLocal 和 MDC。
     *
     * <p>顺手返回入参，方便链式书写（{@code String tid = TraceContext.set(...)}）。
     */
    public static String set(String traceId) {
        if (traceId == null || traceId.isBlank()) {
            return traceId;
        }
        HOLDER.set(traceId);
        MDC.put(MDC_KEY, traceId);
        return traceId;
    }

    /**
     * 读当前线程的 traceId，可能为 null（例如定时任务、不经过 Filter 的场景）。
     */
    public static String get() {
        return HOLDER.get();
    }

    /**
     * 清理当前线程的 traceId。
     *
     * <p><b>必须在 finally 里调用</b>：Tomcat 线程是复用的，不清理会让 traceId 串到下个请求，
     * 线上表现为"两个无关的请求日志混在一起"，极难排查。
     */
    public static void clear() {
        HOLDER.remove();
        MDC.remove(MDC_KEY);
    }
}
