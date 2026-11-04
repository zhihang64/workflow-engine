package com.workflow.engine.infra;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link LlmClient} 的<b>真实实现</b>：调用任意「OpenAI 兼容」的 {@code /chat/completions} 端点。
 *
 * <p><b>为什么一个实现能兼容很多厂商</b>：OpenAI 的 chat completions 协议已成为事实标准，
 * DeepSeek、通义千问、Kimi、智谱、硅基流动、vLLM、Ollama、one-api/new-api 网关等都照此实现，
 * 请求体（{@code model / messages / temperature}）与响应体（{@code choices[0].message.content}）一致。
 * 因此本类只关心「按协议发一次 POST、把 content 取出来」，具体的 base-url / api-key 由
 * {@link OpenAiCompatibleProperties} 提供 —— 换供应商只改 yml，代码不动。
 *
 * <p><b>开关</b>：仅在 {@code llm.stub-enabled=false} 时生效。
 * 默认（{@code matchIfMissing=true} 的 StubLlmClient）仍走占位实现，保证开箱即用、测试稳定。
 * 两实现的启用条件严格互斥：Stub 是 {@code stub-enabled=true（或未配）}，本类是 {@code stub-enabled=false}。
 * <b>不会出现两个 LlmClient</b>，也不会出现零个（配了 false 才启用本类）。
 *
 * <p><b>踩坑提醒（沿用 StubLlmClient 的教训）</b>：这里用 {@code @ConditionalOnProperty} 做选择，
 * <b>不用</b> {@code @ConditionalOnMissingBean} —— 后者用在被组件扫描的 {@code @Component} 上会
 * 把自己也算进判断，导致两个实现都不注册、启动失败。
 *
 * <p><b>分包约束</b>：本类在 {@code infra} 包，按 {@code infra/package-info.java} 规定不得依赖
 * {@code engine}/{@code service}/{@code controller}，返回值是纯 {@code String}，符合约束。
 */
@Component
@ConditionalOnProperty(name = "llm.stub-enabled", havingValue = "false")
public class OpenAiCompatibleLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmClient.class);

    /** 请求/响应 JSON 编解码。Jackson 3 的 ObjectMapper 线程安全，可长期复用。 */
    private final ObjectMapper objectMapper;

    /** 连接参数（base-url / api-key / path / timeout）。 */
    private final OpenAiCompatibleProperties props;

    /**
     * JDK 原生 HttpClient。
     *
     * <p>不引入 OkHttp/RestTemplate：JDK 11+ 的 HttpClient 已满足「发一个带 JSON 的 POST、
     * 读回 JSON」这一需求，少一个依赖、少一层版本兼容风险。连接超时由本类统一设置，
     * 请求超时在建请求时按 {@link OpenAiCompatibleProperties#getTimeoutSeconds()} 设置。
     */
    private final HttpClient httpClient;

    public OpenAiCompatibleLlmClient(ObjectMapper objectMapper, OpenAiCompatibleProperties props) {
        this.objectMapper = objectMapper;
        this.props = props;
        this.httpClient = HttpClient.newBuilder()
                // 连接建立超时；单次请求的读取超时在 buildRequest 里按配置设置
                .connectTimeout(Duration.ofSeconds(Math.min(props.getTimeoutSeconds(), 10)))
                .build();
        // 启动即打一条日志，便于运维确认「现在真的接的是真实模型而不是 stub」
        log.info("OpenAiCompatibleLlmClient 已启用：baseUrl={}, path={}, timeout={}s",
                props.getBaseUrl(), props.getPath(), props.getTimeoutSeconds());
    }

    /**
     * 按 OpenAI chat completions 协议调用模型。
     *
     * @param model       模型名（节点 config 指定；为空时回退到 {@code defaultModel}）
     * @param prompt      已渲染的提示词
     * @param temperature 采样温度
     * @return 模型返回的文本（{@code choices[0].message.content}）
     * @throws LlmCallException 配置缺失 / 网络异常 / 非 2xx / 响应缺少 content 时抛出
     */
    @Override
    public String chat(String model, String prompt, double temperature) {
        // ===== 第 0 步：前置校验 =====
        String baseUrl = props.getBaseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new LlmCallException(model, "未配置 llm.openai.base-url，无法调用大模型", null);
        }

        // 节点没写 model 时用配置里的 defaultModel 兜底
        String effectiveModel = (model == null || model.isBlank())
                ? (props.getDefaultModel().isBlank() ? model : props.getDefaultModel())
                : model;

        // ===== 第 1 步：构造请求体 =====
        String requestBody;
        try {
            ObjectNode root = objectMapper.createObjectNode();
            root.put("model", effectiveModel);
            ArrayNode messages = root.putArray("messages");
            ObjectNode userMsg = messages.addObject();
            userMsg.put("role", "user");
            userMsg.put("content", prompt);
            root.put("temperature", temperature);
            // stream 固定 false：本实现是一次性拿整段回复，SSE 流式留给需要时再扩展
            root.put("stream", false);
            requestBody = objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            // 构造 JSON 失败通常是序列化层面问题，归为调用失败
            throw new LlmCallException(model, "构造请求体失败：" + e.getMessage(), e);
        }

        // ===== 第 2 步：发请求 =====
        String url = buildUrl(baseUrl, props.getPath());
        HttpResponse<String> response;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(props.getTimeoutSeconds()))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
            // 有 key 才加 Authorization 头：内网无鉴权端点（Ollama 等）可留空
            String apiKey = props.getApiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            // 恢复中断标志，避免吞掉中断信号（与 DagScheduler 处理 Future.get 中断的手法一致）
            Thread.currentThread().interrupt();
            throw new LlmCallException(model, "调用被中断", e);
        } catch (Exception e) {
            // 连接失败 / 超时 / URI 非法等
            throw new LlmCallException(model, "网络请求失败（" + url + "）：" + e.getMessage(), e);
        }

        // ===== 第 3 步：检查状态码 =====
        int status = response.statusCode();
        String body = response.body();
        if (status < 200 || status >= 300) {
            // 非 2xx：把响应体（往往含 error.message）截断带上，便于排查鉴权/额度/模型名问题
            throw new LlmCallException(model,
                    "HTTP " + status + "，" + truncate(body, 500), null);
        }

        // ===== 第 4 步：解析 choices[0].message.content =====
        try {
            JsonNode root = objectMapper.readTree(body);
            JsonNode choices = root.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                throw new LlmCallException(model, "响应缺少 choices 数组：" + truncate(body, 500), null);
            }
            JsonNode content = choices.get(0).path("message").path("content");
            if (content.isMissingNode() || content.isNull()) {
                throw new LlmCallException(model, "响应缺少 choices[0].message.content：" + truncate(body, 500), null);
            }
            return content.asString();
        } catch (LlmCallException e) {
            // 业务性失败，直接上抛（不要被下面的通用 catch 再包一层）
            throw e;
        } catch (Exception e) {
            throw new LlmCallException(model, "解析响应失败：" + e.getMessage() + "，原文：" + truncate(body, 500), e);
        }
    }

    /**
     * 拼接完整 URL，容忍 base-url 末尾斜杠与 path 前导斜杠的任意组合。
     *
     * <p>例：{@code https://api.deepseek.com} + {@code /v1/chat/completions}
     * 或 {@code https://api.deepseek.com/} + {@code v1/chat/completions} 都能得到正确 URL。
     */
    private String buildUrl(String baseUrl, String path) {
        String b = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String p = path.startsWith("/") ? path : "/" + path;
        return b + p;
    }

    /** 截断过长的响应体，避免异常消息/日志被整段 HTML 错误页灌爆。 */
    private String truncate(String s, int max) {
        if (s == null) {
            return "";
        }
        return s.length() <= max ? s : s.substring(0, max) + "...(已截断)";
    }
}
