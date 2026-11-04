package com.workflow.engine.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.workflow.engine.infra.LlmCallException;
import com.workflow.engine.infra.OpenAiCompatibleLlmClient;
import com.workflow.engine.infra.OpenAiCompatibleProperties;
import com.workflow.engine.infra.RoutingLlmClient;
import com.workflow.engine.infra.StubLlmClient;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link RoutingLlmClient} 单元测试 —— 验证运行期「按设置路由到 stub / 真模型」。
 *
 * <p><b>核心待验证点</b>：这是「前端点一下就能切模型」的关键。用纯单测即可锁定：
 * <ul>
 *   <li>enabled=false（占位）→ 走到 StubLlmClient，返回串含 {@code [STUB:}；</li>
 *   <li>enabled=true 但 base-url 空 → 抛 {@link LlmCallException} 且提示去设置页填（不静默失败）；</li>
 *   <li>enabled=true 且 base-url 指向一个真实假服务 → 走真客户端。</li>
 * </ul>
 *
 * <p>真客户端那条用一个本地 {@code com.sun.net.httpserver} 假端点验证，不联网、不烧 token。
 */
class RoutingLlmClientTest {

    /** 造一个 router：stub 用真对象，real 用真对象（但其 holder 值会在各用例里被改）。 */
    private RoutingLlmClient buildRouter(LlmSettingsHolder holder) {
        StubLlmClient stub = new StubLlmClient();
        OpenAiCompatibleLlmClient real = new OpenAiCompatibleLlmClient(new ObjectMapper(), holder);
        return new RoutingLlmClient(stub, real, holder);
    }

    private LlmSettingsHolder holder(boolean enabled, String baseUrl) {
        OpenAiCompatibleProperties p = new OpenAiCompatibleProperties();
        p.setBaseUrl(baseUrl);
        p.setApiKey("");
        p.setPath("/v1/chat/completions");
        p.setDefaultModel("deepseek-chat");
        p.setTimeoutSeconds(10);
        p.setStubEnabled(!enabled);
        return new LlmSettingsHolder(p);
    }

    @Test
    @DisplayName("enabled=false：路由到 stub，返回 [STUB: 前缀")
    void routesToStubWhenDisabled() {
        RoutingLlmClient router = buildRouter(holder(false, "https://api.deepseek.com"));
        String reply = router.chat("deepseek-chat", "hello", 0.7);
        assertThat(reply).startsWith("[STUB:deepseek-chat]");
    }

    @Test
    @DisplayName("enabled=true 但 base-url 空：抛 LlmCallException 且提示去设置页")
    void throwsWhenEnabledButNoBaseUrl() {
        RoutingLlmClient router = buildRouter(holder(true, ""));
        assertThatThrownBy(() -> router.chat("m", "hi", 0.5))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("base-url");
    }

    @Test
    @DisplayName("enabled=true 且 base-url 指向假端点：走真客户端返回 content")
    void routesToRealWhenEnabled() throws Exception {
        com.sun.net.httpserver.HttpServer server =
                com.sun.net.httpserver.HttpServer.create(
                        new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            byte[] body = "{\"choices\":[{\"message\":{\"content\":\"pong\"}}]}"
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();
        try {
            String baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
            RoutingLlmClient router = buildRouter(holder(true, baseUrl));
            String reply = router.chat("gpt-x", "ping", 0.0);
            assertThat(reply).isEqualTo("pong");
        } finally {
            server.stop(0);
        }
    }
}
