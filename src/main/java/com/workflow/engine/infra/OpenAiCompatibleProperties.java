package com.workflow.engine.infra;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * OpenAI 兼容大模型服务的连接配置。
 *
 * <p><b>为什么叫「OpenAI 兼容」而不是「DeepSeek 配置」</b>：
 * 现在绝大多数模型服务商都提供与 OpenAI {@code POST /chat/completions} 一致的接口
 * （DeepSeek、通义千问、Kimi、智谱、硅基流动、vLLM、Ollama、one-api / new-api 网关……），
 * 请求体与响应体形状相同，只有 {@code base-url} 和 {@code api-key} 不同。
 * 所以这里只描述「怎么连上一个兼容端点」这一组通用参数，
 * 换供应商时<b>只改配置、不改代码</b>。
 *
 * <p><b>配置前缀</b>：{@code llm.openai}，example：
 * <pre>
 * llm:
 *   stub-enabled: false          # 关掉占位实现
 *   openai:
 *     base-url: https://api.deepseek.com
 *     api-key: ${LLM_API_KEY:}   # 从环境变量注入，不硬编码
 *     path: /chat/completions    # 可选，默认即此值
 *     timeout-seconds: 60        # 可选，默认 60
 * </pre>
 *
 * <p><b>为什么用 {@code @ConfigurationProperties} 而不是一堆 {@code @Value}</b>：
 * 一组相关配置聚在一个不可变的 POJO 里，字段有类型、有默认值、有 IDE 提示，
 * 也便于在测试里直接 {@code new OpenAiCompatibleProperties()} 造对象，不必起容器。
 */
@ConfigurationProperties(prefix = "llm.openai")
public class OpenAiCompatibleProperties {

    /**
     * 兼容端点的根地址，例如 {@code https://api.deepseek.com}、{@code https://api.openai.com}、
     * 或自建网关 {@code http://127.0.0.1:3000}。
     *
     * <p><b>不含</b> {@code /chat/completions} 路径，路径由 {@link #path} 单独配置，
     * 这样网关把接口挂在带前缀的路径（如 {@code /v1/chat/completions}）时只改 path 即可。
     */
    private String baseUrl = "";

    /**
     * API Key，放在请求头 {@code Authorization: Bearer <key>} 里。
     *
     * <p>默认空串，便于本地/内网免鉴权端点（如 Ollama、未开鉴权的 one-api）。
     * 生产环境务必用环境变量注入（{@code ${LLM_API_KEY}}），不要提交到仓库。
     */
    private String apiKey = "";

    /**
     * 请求路径，拼接在 {@link #baseUrl} 之后。默认 {@code /v1/chat/completions}。
     *
     * <p>注意：OpenAI 官方是 {@code /v1/chat/completions}；DeepSeek 两种都支持
     * （{@code /chat/completions} 与 {@code /v1/chat/completions}）。为最大兼容，默认用带 {@code /v1} 的。
     */
    private String path = "/v1/chat/completions";

    /** 连接与读取超时（秒）。大模型首字节经常要几秒，默认给到 60 秒。 */
    private int timeoutSeconds = 60;

    /**
     * 请求时使用的默认模型名覆盖值（可选）。
     *
     * <p>节点 config 里通常已经写了 {@code model}；只有 config 没写时才用这里的值。
     * 留空则沿用 {@link com.workflow.engine.executor.LlmExecutor} 的默认模型名。
     */
    private String defaultModel = "";

    /**
     * 占位实现开关 {@code llm.stub-enabled} 的只读影像。
     *
     * <p>本类只绑定 {@code llm.openai.*}，拿不到 {@code llm.stub-enabled}。
     * 但 {@link com.workflow.engine.settings.LlmSettingsHolder} 初始化时需要一个「当前是否用真模型」的初值，
     * 所以这里用一个独立字段接收它 —— 由启动类通过 {@code @Value} 在
     * {@link #setStubEnabled(Boolean)} 里注入（见 {@code WorkflowEngineApplication}）。
     *
     * <p>未注入时为 {@code null}，语义等同 yml 默认（即 stub 开启）。
     */
    private Boolean stubEnabled;

    public Boolean getStubEnabled() {
        return stubEnabled;
    }

    public void setStubEnabled(Boolean stubEnabled) {
        this.stubEnabled = stubEnabled;
    }

    /** {@code stub-enabled} 是否有效开启（null/缺省视为 true，与 yml 的 matchIfMissing 语义一致）。 */
    public boolean isStubEnabledOrDefault() {
        return stubEnabled == null || stubEnabled;
    }

    public String getBaseUrl() {
        return baseUrl;
    }

    public void setBaseUrl(String baseUrl) {
        this.baseUrl = baseUrl;
    }

    public String getApiKey() {
        return apiKey;
    }

    public void setApiKey(String apiKey) {
        this.apiKey = apiKey;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }

    public int getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public void setTimeoutSeconds(int timeoutSeconds) {
        this.timeoutSeconds = timeoutSeconds;
    }

    public String getDefaultModel() {
        return defaultModel;
    }

    public void setDefaultModel(String defaultModel) {
        this.defaultModel = defaultModel;
    }
}
