package com.workflow.engine.common;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * HTTP 入口的 traceId 过滤器（V1.1）。
 *
 * <p><b>职责只有一个</b>：在请求进入时确定本次请求的 traceId，绑到当前线程，
 * 请求结束时清理。业务代码从此可以随时 {@link TraceContext#get()} 拿到它。
 *
 * <p><b>traceId 从哪来</b>（按优先级）：
 * <ol>
 *   <li>请求头 {@code X-Trace-Id} —— 上游网关/前端已经生成了 traceId，透传即可（分布式追踪的标准做法）；</li>
 *   <li>没有就自己生成一个 {@code trace-{16位随机}}。</li>
 * </ol>
 *
 * <p><b>为什么 extends OncePerRequestFilter</b>：Spring 保证一次请求只走一次，
 * 避免 forward/include 时重复生成 traceId。
 *
 * <p><b>为什么 {@code @Order(Ordered.HIGHEST_PRECEDENCE)}</b>：
 * 尽可能早地绑定 traceId，让后面所有 Filter（包括日志、鉴权）都能用上。
 * 数字越小越靠前。
 *
 * <p><b>为什么不拦截 /actuator</b>：健康检查、指标采集有自己的链路，不需要业务 traceId，
 * 生成反而是噪音。放行即可（不绑 traceId，日志里就显示为空）。
 */
@Slf4j
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // actuator 与静态资源不走业务 traceId
        String uri = request.getRequestURI();
        return uri != null && (uri.startsWith("/actuator") || uri.startsWith("/favicon"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String traceId = request.getHeader(TraceContext.HEADER);
        if (traceId == null || traceId.isBlank()) {
            traceId = TraceContext.generate();
        }
        // 回写给客户端：前端/调用方拿到 traceId，报障时直接给我们，反查日志秒定位
        response.setHeader(TraceContext.HEADER, traceId);

        TraceContext.set(traceId);
        try {
            filterChain.doFilter(request, response);
        } finally {
            // 必须清理：Tomcat 线程复用，不清理会让 traceId 串到下个请求
            TraceContext.clear();
        }
    }
}
