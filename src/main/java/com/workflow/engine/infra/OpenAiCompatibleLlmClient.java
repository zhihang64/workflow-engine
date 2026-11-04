package com.workflow.engine.infra;

import com.workflow.engine.settings.LlmSettings;
import com.workflow.engine.settings.LlmSettingsHolder;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * {@link LlmClient} 的<b>真实实现</b>：调用任意「OpenAI 兼容」的 {@code /chat/completions} 端点。
 *
 * <p><b>一个实现兼容很多厂商</b>：OpenAI 的 chat completions 协议已是事实标准，
 * DeepSeek、通义千问、Kimi、智谱、硅基流动、vLLM、Ollama、one-api/new-api 网关都照此实现，
 * 请求体（{@code model / messages / temperature}）与响应体（{@code choices[0].message.content}）一致。
 *
 * <p><b>配置从哪来（关键改动）</b>：不再直接读 {@link OpenAiCompatibleProperties}
 *（那是启动期只读绑定），而是<b>每次调用现取</b> {@link LlmSettingsHolder#get()} 的最新值。
 * 这样前端在「设置」页改了 base-url / api-key / model，下一次节点执行立即生效，无需重启。
 *
 * <p><b>开关语义</b>：本类始终注册（不再用 {@code @ConditionalOnProperty} 做互斥）。
 * 真正的「用 stub 还是真模型」由调度方（{@link RoutingLlmClient}）按设置里的 {@code enabled}
 * 决定调谁 —— 这样才能做到<b>运行期切换</b>（条件注解只在启动时评估一次，做不到运行期切换）。
 *
 * <p><b>为什么用常量式默认值</b>：设置里某些字段允许为空（如 path、timeout），
 * 这里给它们兜底，避免空值拼出非法 URL。
 *
 * <p><b>分包约束</b>：本类在 {@code infra} 包，不得依赖 {@code engine}/{@code service}/{@code controller}，
 * 返回值纯 {@code String}，符合约束。
 */
@Component
public class OpenAiCompatibleLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(OpenAiCompatibleLlmClient.class);

    /** path 缺省值。 */
    private static final String DEFAULT_PATH = "/v1/chat/completions";
    /** timeout 缺省值（秒）。大模型首字节常见几秒，默认给 60。 */
    private static final int DEFAULT_TIMEOUT_SECONDS = 60;

    /** 请求/响应 JSON 编解码。Jackson 3 的 ObjectMapper 线程安全，可长期复用。 */
    private final ObjectMapper objectMapper;

    /** 运行时生效的配置容器（每次调用现取最新值，支持页面热改）。 */
    private final LlmSettingsHolder settingsHolder;

    /**
     * JDK 原生 HttpClient。
     *
     * <p>不引入 OkHttp/RestTemplate：JDK 11+ 的 HttpClient 已满足「发一个带 JSON 的 POST、读回 JSON」。
     * 注意：连接超时在建 client 时固定（取一个宽松值），单次请求超时在每次 buildRequest 时按设置设置，
     * 所以运行期改 timeout 仍能生效到读取阶段。
     */
    private final HttpClient httpClient;

    public OpenAiCompatibleLlmClient(ObjectMapper objectMapper, LlmSettingsHolder settingsHolder) {
        this.objectMapper = objectMapper;
        this.settingsHolder = settingsHolder;
        this.httpClient = HttpClient.newBuilder()
                // 连接超时给一个宽松固定值；真正的读取超时按每次请求的 timeout 分别设置
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    /**
     * 按 OpenAI chat completions 协议调用模型。
     *
     * @param model       模型名（为空时回退到设置里的 defaultModel）
     * @param prompt      已渲染的提示词
     * @param temperature 采样温度
     * @return 模型返回的文本（{@code choices[0].message.content}）
     * @throws LlmCallException 配置缺失 / 网络异常 / 非 2xx / 响应缺 content 时抛出
     */
    @Override
    public String chat(String model, String prompt, double temperature) {
        // 每次调用现取最新设置（支持前端热改）
        LlmSettings settings = settingsHolder.get();

        // ===== 第 0 步：前置校验 =====
        String baseUrl = settings.baseUrl();
        if (baseUrl == null || baseUrl.isBlank()) {
            throw new LlmCallException(model, "未配置大模型 base-url，请在「设置」页填写后重试", null);
        }
        String path = (settings.path() == null || settings.path().isBlank()) ? DEFAULT_PATH : settings.path();
        int timeout = settings.timeoutSeconds() > 0 ? settings.timeoutSeconds() : DEFAULT_TIMEOUT_SECONDS;

        // 节点没写 model 时用设置里的 defaultModel 兜底
        String effectiveModel = (model == null || model.isBlank())
                ? (settings.defaultModel() == null || settings.defaultModel().isBlank() ? model : settings.defaultModel())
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
            root.put("stream", false);
            requestBody = objectMapper.writeValueAsString(root);
        } catch (Exception e) {
            throw new LlmCallException(model, "构造请求体失败：" + e.getMessage(), e);
        }

        // ===== 第 2 步：发请求 =====
        String url = buildUrl(baseUrl, path);
        HttpResponse<String> response;
        try {
            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(Duration.ofSeconds(timeout))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(requestBody, StandardCharsets.UTF_8));
            String apiKey = settings.apiKey();
            if (apiKey != null && !apiKey.isBlank()) {
                builder.header("Authorization", "Bearer " + apiKey);
            }
            response = httpClient.send(builder.build(),
                    HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new LlmCallException(model, "调用被中断", e);
        } catch (Exception e) {
            throw new LlmCallException(model, "网络请求失败（" + url + "）：" + e.getMessage(), e);
        }

        // ===== 第 3 步：检查状态码 =====
        int status = response.statusCode();
        String body = response.body();
        if (status < 200 || status >= 300) {
            throw new LlmCallException(model, "HTTP " + status + "，" + truncate(body, 500), null);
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
            throw e;
        } catch (Exception e) {
            throw new LlmCallException(model, "解析响应失败：" + e.getMessage() + "，原文：" + truncate(body, 500), e);
        }
    }

    /**
     * 拼接完整 URL，容忍 base-url 末尾斜杠与 path 前导斜杠的任意组合。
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
