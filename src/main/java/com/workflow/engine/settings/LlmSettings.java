package com.workflow.engine.settings;

import java.time.Instant;

/**
 * 大模型接入配置的<b>运行时可变值</b> —— 前端「设置」页读写的对象。
 *
 * <p><b>为什么不直接改 {@link com.workflow.engine.infra.OpenAiCompatibleProperties}</b>：
 * 那个类是 Spring 在启动时一次性绑定的配置（{@code @ConfigurationProperties}），
 * 生命周期与容器绑定，运行期改它的字段并不能保证被所有使用方看到，也不便持久化/回读。
 * 所以另设一个「当前生效值」的容器 {@link LlmSettingsHolder}，由前端通过 REST 改这里，
 * 真正的模型客户端每次调用时从这里取最新值 —— 改完立即生效，无需重启。
 *
 * <p><b>apiKey 的处理</b>：本对象内部保留真值（客户端要拿它发请求），
 * 但对外（{@code GET} 接口）必须<b>掩码</b>返回（{@link #masked()}），
 * 避免把密钥回显到浏览器/日志。写接口收到空串或掩码串时视为「不修改原有 key」。
 *
 * @param provider        展示用的服务商标识（deepseek / openai / ollama / custom ...），仅作 UI 预设提示
 * @param baseUrl         端点根地址，不含 /chat/completions
 * @param apiKey          API Key（对外掩码）
 * @param path            请求路径，默认 /v1/chat/completions
 * @param defaultModel    节点未指定 model 时的兜底模型名
 * @param timeoutSeconds  连接/读取超时（秒）
 * @param enabled         是否启用「真实模型」（true）还是「占位 stub」（false）
 * @param updatedAt       最后更新时间（前端展示）
 */
public record LlmSettings(
        String provider,
        String baseUrl,
        String apiKey,
        String path,
        String defaultModel,
        int timeoutSeconds,
        boolean enabled,
        Instant updatedAt
) {

    /** 掩码后的 key：只留前缀几位 + 结尾几位，中间打星；空 key 返回空串。 */
    public String maskedApiKey() {
        if (apiKey == null || apiKey.isBlank()) {
            return "";
        }
        String k = apiKey;
        if (k.length() <= 8) {
            return "****";
        }
        return k.substring(0, 4) + "****" + k.substring(k.length() - 4);
    }

    /**
     * 用于 REST 响应的「安全视图」：把 apiKey 换成掩码，避免密钥回显。
     * 其余字段原样保留（前端要显示 baseUrl / model / 是否启用）。
     */
    public java.util.Map<String, Object> masked() {
        java.util.Map<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("provider", provider);
        m.put("baseUrl", baseUrl);
        m.put("apiKey", maskedApiKey());
        m.put("hasApiKey", apiKey != null && !apiKey.isBlank());
        m.put("path", path);
        m.put("defaultModel", defaultModel);
        m.put("timeoutSeconds", timeoutSeconds);
        m.put("enabled", enabled);
        m.put("updatedAt", updatedAt == null ? null : updatedAt.toString());
        return m;
    }
}
