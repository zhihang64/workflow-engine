package com.workflow.engine.executor;

import com.sun.net.httpserver.HttpServer;
import com.workflow.engine.model.NodeResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link HttpExecutor} 的单元测试（纯单测，不启动 Spring）。
 *
 * <p><b>为什么写这个测试</b>：HTTP 节点要真发一次网络请求，最靠谱的验证方式是「起一个
 * 本地假服务器，让它按固定规则应答，再看执行器怎么解读响应」。这里用 JDK 自带的
 * {@code com.sun.net.httpserver.HttpServer}，绑定 {@code 127.0.0.1:0}（端口 0 = 让操作系统
 * 分配一个空闲随机端口），因此不会和本机其它服务抢端口、也不需要外网。
 *
 * <p>覆盖两个关键分支：
 * <ul>
 *   <li>2xx → 判定成功，output 为响应体；</li>
 *   <li>5xx → 判定失败，errorMessage 带状态码（这条最容易漏，把异常当成功会导致下游拿到脏数据）。</li>
 * </ul>
 */
class HttpExecutorTest {

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final HttpExecutor executor = new HttpExecutor(objectMapper);

    /** 起一个只应答一次的假服务器，返回它的 base url（形如 http://127.0.0.1:端口）。 */
    private static String startFakeServer(int statusCode, String responseBody) throws Exception {
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            byte[] bytes = responseBody.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(statusCode, bytes.length);
            try (OutputStream os = exchange.getResponseBody()) {
                os.write(bytes);
            }
        });
        server.start();
        int port = server.getAddress().getPort();
        return "http://127.0.0.1:" + port + "/";
    }

    @Test
    @DisplayName("GET 返回 200 时，执行成功且 output 为响应体")
    void getShouldReturnBodyOn2xx() throws Exception {
        String baseUrl = startFakeServer(200, "{\"ok\":true, \"from\":\"fake\"}");

        String config = "{\"method\":\"GET\",\"url\":\"" + baseUrl + "\"}";
        NodeResult result = executor.execute(config);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.output()).contains("ok").contains("true");
    }

    @Test
    @DisplayName("POST 带上 body，服务端正常回 200 —— 请求体被正确发出")
    void postShouldSendBodyAndSucceed() throws Exception {
        // 这个假服务器不管收到什么都回 200，主要验证「带 body 的 POST 分支能走通不炸」
        String baseUrl = startFakeServer(200, "{\"received\":true}");

        String config = "{\"method\":\"POST\",\"url\":\"" + baseUrl + "\",\"bodyTemplate\":\"{\\\"x\\\":1}\"}";
        NodeResult result = executor.execute(config);

        assertThat(result.isSuccess()).isTrue();
        assertThat(result.output()).contains("received");
    }

    @Test
    @DisplayName("服务端返回 500 时，执行失败且错误信息带状态码")
    void serverErrorShouldFail() throws Exception {
        String baseUrl = startFakeServer(500, "boom");

        String config = "{\"method\":\"GET\",\"url\":\"" + baseUrl + "\"}";
        NodeResult result = executor.execute(config);

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.errorMessage()).contains("500");
    }

    @Test
    @DisplayName("config 缺少 url 时，明确失败而不是抛异常")
    void missingUrlShouldFailGracefully() {
        NodeResult result = executor.execute("{\"method\":\"GET\"}");

        assertThat(result.isSuccess()).isFalse();
        assertThat(result.errorMessage()).contains("url");
    }
}
