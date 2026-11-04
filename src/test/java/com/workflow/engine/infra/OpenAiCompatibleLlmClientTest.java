package com.workflow.engine.infra;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

/**
 * {@link OpenAiCompatibleLlmClient} 的单元测试。
 *
 * <p><b>为什么不连真模型</b>：真调会烧 token、依赖外网与 key，测试不稳定且慢。
 * 这里用 JDK 自带的 {@code com.sun.net.httpserver.HttpServer} 在 {@code 127.0.0.1:0}
 * 起一个假端点，模拟 OpenAI 兼容服务的响应，从而<b>验证我们自己的协议拼装与解析逻辑</b>
 * （请求体形状、Authorization 头、choices[0].message.content 提取、错误处理）。
 *
 * <p><b>测试覆盖</b>：
 * <ol>
 *   <li>成功：返回 {@code choices[0].message.content}，并断言请求体确实带了 model/messages/stream=false</li>
 *   <li>带 key 时请求头有 {@code Authorization: Bearer xxx}</li>
 *   <li>非 2xx（401）→ 抛 {@link LlmCallException}，消息含状态码</li>
 *   <li>响应缺少 choices → 抛 {@link LlmCallException}</li>
 *   <li>base-url 未配置 → 抛 {@link LlmCallException}（前置校验）</li>
 * </ol>
 */
class OpenAiCompatibleLlmClientTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    private HttpServer server;
    private String baseUrl;

    /** 记录最近一次收到的请求体，供断言"我们发出去的 body 长什么样"。 */
    private final AtomicReference<String> lastRequestBody = new AtomicReference<>();
    /** 记录最近一次收到的 Authorization 头。 */
    private final AtomicReference<String> lastAuthHeader = new AtomicReference<>();

    @BeforeEach
    void startFakeServer() throws IOException {
        // 端口 0 = 让操作系统分配一个空闲端口，避免与其它测试/服务端口冲突
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", this::handleChat);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopFakeServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    /** 假端点：根据请求里的 model 决定返回成功还是错误，便于同一套处理器测多种分支。 */
    private void handleChat(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        lastRequestBody.set(body);
        lastAuthHeader.set(exchange.getRequestHeaders().getFirst("Authorization"));

        // 用请求体里的 model 作为"剧本"开关：缺 choices 场景由调用方按需构造
        boolean failAuth = body.contains("\"model\":\"fail-401\"");
        boolean missingChoices = body.contains("\"model\":\"no-choices\"");

        if (failAuth) {
            byte[] err = "{\"error\":{\"message\":\"invalid api key\"}}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(401, err.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(err);
            }
            return;
        }

        String respJson;
        if (missingChoices) {
            respJson = "{\"id\":\"x\",\"object\":\"chat.completion\"}";
        } else {
            // 标准 OpenAI 兼容响应的最小子集
            respJson = "{\"id\":\"chatcmpl-1\",\"object\":\"chat.completion\","
                    + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\","
                    + "\"content\":\"你好，这是真实模型的回复\"},\"finish_reason\":\"stop\"}],"
                    + "\"usage\":{\"prompt_tokens\":10,\"completion_tokens\":8}}";
        }
        byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(200, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    /**
     * 构造一个指向假服务器、带或不带 key 的客户端。
     *
     * <p>改造后 {@link OpenAiCompatibleLlmClient} 不再直接吃 properties，而是每次调用时从
     * {@link com.workflow.engine.settings.LlmSettingsHolder} 现取设置（这样才能运行期热切换）。
     * 所以这里先把 properties 塞进 holder，再交给客户端。
     */
    private OpenAiCompatibleLlmClient newClient(String apiKey) {
        OpenAiCompatibleProperties props = new OpenAiCompatibleProperties();
        props.setBaseUrl(baseUrl);
        props.setApiKey(apiKey);
        props.setPath("/v1/chat/completions");
        props.setTimeoutSeconds(10);
        props.setStubEnabled(false);
        return new OpenAiCompatibleLlmClient(
                objectMapper, new com.workflow.engine.settings.LlmSettingsHolder(props));
    }

    @Test
    @DisplayName("成功：返回 choices[0].message.content，请求体形状正确")
    void chatShouldReturnContentAndBuildCorrectRequest() {
        OpenAiCompatibleLlmClient client = newClient("");
        String text = client.chat("deepseek-chat", "你好", 0.5);

        assertThat(text).isEqualTo("你好，这是真实模型的回复");
        // 断言我们发出去的请求体：model / messages / temperature / stream=false 都在
        assertThat(lastRequestBody.get())
                .contains("\"model\":\"deepseek-chat\"")
                .contains("\"role\":\"user\"")
                .contains("\"content\":\"你好\"")
                .contains("\"temperature\":0.5")
                .contains("\"stream\":false");
    }

    @Test
    @DisplayName("带 api key 时请求头应包含 Authorization: Bearer")
    void chatShouldSendAuthorizationHeaderWhenKeyPresent() {
        OpenAiCompatibleLlmClient client = newClient("sk-test-123");
        client.chat("deepseek-chat", "hi", 0.0);
        assertThat(lastAuthHeader.get()).isEqualTo("Bearer sk-test-123");
    }

    @Test
    @DisplayName("非 2xx（401）应抛 LlmCallException，消息含状态码与响应体")
    void chatShouldThrowOnNon2xx() {
        OpenAiCompatibleLlmClient client = newClient("");
        assertThatThrownBy(() -> client.chat("fail-401", "hi", 0.0))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("401")
                .hasMessageContaining("invalid api key");
    }

    @Test
    @DisplayName("响应缺少 choices 应抛 LlmCallException")
    void chatShouldThrowWhenChoicesMissing() {
        OpenAiCompatibleLlmClient client = newClient("");
        assertThatThrownBy(() -> client.chat("no-choices", "hi", 0.0))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("choices");
    }

    @Test
    @DisplayName("base-url 未配置时应前置校验直接抛 LlmCallException，不发请求")
    void chatShouldFailFastWhenBaseUrlMissing() {
        OpenAiCompatibleProperties props = new OpenAiCompatibleProperties();
        props.setBaseUrl("");
        OpenAiCompatibleLlmClient client = new OpenAiCompatibleLlmClient(
                objectMapper, new com.workflow.engine.settings.LlmSettingsHolder(props));
        assertThatThrownBy(() -> client.chat("deepseek-chat", "hi", 0.0))
                .isInstanceOf(LlmCallException.class)
                .hasMessageContaining("base-url");
    }
}
