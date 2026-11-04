package com.workflow.engine.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * 跨域（CORS）配置。
 *
 * <p>为什么需要它：本项目前端（可视化编排画布）在开发期由 Vite 以独立端口（默认 5173）提供服务，
 * 浏览器会因「协议/域名/端口任一不同」而判为跨域，从而拦截 fetch 与 EventSource 请求。
 * 这里显式放行来自 {@code http://localhost:5173} 的 {@code /api/**} 请求，
 * 覆盖普通 JSON 接口与 SSE（text/event-stream）两类场景。
 *
 * <p>生产环境通常改为同源部署（前端静态产物由 nginx 或后端静态目录托管），
 * 那时本配置不会生效，也无副作用。{@code allowCredentials=false} 表示前端不带 Cookie/凭证，
 * 与当前后端无鉴权的形态一致；若将来引入登录态，需同步改为具体 origin + true（不能再用通配）。
 */
@Configuration
public class CorsConfig implements WebMvcConfigurer {

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                // 仅放行 Vite 开发服务器地址，避免对任意来源开放
                .allowedOrigins("http://localhost:5173", "http://127.0.0.1:5173")
                .allowedMethods("GET", "POST", "PUT", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                // 前端不发 Cookie，保持 false 即可；若后续启用鉴权需改 true 并收敛 origin
                .allowCredentials(false)
                // 让浏览器缓存 CORS 预检结果，减少 OPTIONS 往返
                .maxAge(3600);
    }
}
