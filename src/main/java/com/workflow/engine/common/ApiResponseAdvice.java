package com.workflow.engine.common;

import org.springframework.core.MethodParameter;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.http.server.ServerHttpRequest;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.http.server.ServletServerHttpResponse;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.mvc.method.annotation.ResponseBodyAdvice;

/**
 * 统一响应体包装器：把 Controller 的返回值自动包成 {@link ApiResponse}。
 *
 * <p>为什么要用 ResponseBodyAdvice 而不是在每个 Controller 里手写 ApiResponse.ok(...)：
 * <ul>
 *   <li><b>零侵入</b>：业务代码照旧返回 List / Map / 实体，包装在框架层一次性完成，改格式只改这里。</li>
 *   <li><b>不漏</b>：新增接口自动纳入，不会因为某人忘了包而出现两种返回形状。</li>
 *   <li><b>与异常处理对齐</b>：全局异常处理器输出的也是 ApiResponse 结构，成功/失败前端一套逻辑。</li>
 * </ul>
 *
 * <p>排除规则（不能重复包装、或本身就不是业务数据的）：
 * <ul>
 *   <li>已经是 {@link ApiResponse} 的（幂等，防双包）；</li>
 *   <li>String 返回值（可能是视图名/纯文本，包装会破坏语义）；</li>
 *   <li>SSE 流（text/event-stream，由 SseEmitter 直接写流，不能包）；</li>
 *   <li>actuator 端点（/actuator/**，有自己固定的健康检查结构）。</li>
 * </ul>
 */
@RestControllerAdvice
public class ApiResponseAdvice implements ResponseBodyAdvice<Object> {

    @Override
    public boolean supports(MethodParameter returnType, Class<? extends HttpMessageConverter<?>> converterType) {
        // 对所有返回值生效，真正的取舍在 beforeBodyWrite 里判断
        return true;
    }

    @Override
    public Object beforeBodyWrite(Object body,
                                  MethodParameter returnType,
                                  MediaType selectedContentType,
                                  Class<? extends HttpMessageConverter<?>> selectedConverterType,
                                  ServerHttpRequest request,
                                  ServerHttpResponse response) {
        String path = request.getURI().getPath();

        // ① actuator 端点：保持原样
        if (path.startsWith("/actuator")) {
            return body;
        }
        // ② SSE 流：不包装
        if (selectedContentType != null
                && MediaType.TEXT_EVENT_STREAM.includes(selectedContentType)) {
            return body;
        }
        // ③ 已经包过 / String（视图名或纯文本）不包
        if (body instanceof ApiResponse || body instanceof String) {
            return body;
        }
        // ④ 无响应体（204 删除等）：不包（保留空 body 语义）
        if (body == null && response instanceof ServletServerHttpResponse servletResponse) {
            int status = servletResponse.getServletResponse().getStatus();
            if (status == HttpStatus.NO_CONTENT.value()) {
                return null;
            }
            // 其它 null body 也包一层成功空数据
        }

        return ApiResponse.ok(body);
    }
}
