package com.workflow.engine.settings;

import static org.assertj.core.api.Assertions.assertThat;

import com.workflow.engine.infra.OpenAiCompatibleProperties;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * {@link LlmSettingsHolder} 单元测试（纯单测，不起容器）。
 *
 * <p>覆盖三件最容易出错的语义：
 * <ul>
 *   <li>启动初值来自 yml 属性，且 {@code stub-enabled=true} 时 {@code enabled=false}（用占位）；</li>
 *   <li>update 时 <b>apiKey 传空表示保持原值</b>（前端编辑其它字段不应清空 key）；</li>
 *   <li>update 时 enabled / baseUrl / defaultModel 能热改，且 updatedAt 会刷新。</li>
 * </ul>
 */
class LlmSettingsHolderTest {

    /** 造一个带初始 yml 值的属性对象。 */
    private OpenAiCompatibleProperties props(boolean stubEnabled) {
        OpenAiCompatibleProperties p = new OpenAiCompatibleProperties();
        p.setBaseUrl("https://api.deepseek.com");
        p.setApiKey("sk-original-123456");
        p.setPath("/v1/chat/completions");
        p.setDefaultModel("deepseek-chat");
        p.setTimeoutSeconds(60);
        p.setStubEnabled(stubEnabled);
        return p;
    }

    @Test
    @DisplayName("初值：stub-enabled=true 时 enabled=false，且保留 yml 的 baseUrl/key")
    void initialFromYmlWhenStubEnabled() {
        LlmSettingsHolder holder = new LlmSettingsHolder(props(true));
        LlmSettings s = holder.get();
        assertThat(s.enabled()).isFalse();
        assertThat(s.baseUrl()).isEqualTo("https://api.deepseek.com");
        assertThat(s.apiKey()).isEqualTo("sk-original-123456");
        assertThat(s.defaultModel()).isEqualTo("deepseek-chat");
    }

    @Test
    @DisplayName("初值：stub-enabled=false 时 enabled=true（用真实模型）")
    void initialEnabledWhenStubDisabled() {
        LlmSettingsHolder holder = new LlmSettingsHolder(props(false));
        assertThat(holder.get().enabled()).isTrue();
    }

    @Test
    @DisplayName("update：apiKey 传空表示保持原 key，同时其它字段可热改")
    void updateKeepsApiKeyWhenBlank() {
        LlmSettingsHolder holder = new LlmSettingsHolder(props(true));
        LlmSettings incoming = new LlmSettings(
                "openai", "https://api.openai.com", "", "/v1/chat/completions",
                "gpt-4o-mini", 30, true, null);
        LlmSettings saved = holder.update(incoming);

        assertThat(saved.enabled()).isTrue();
        assertThat(saved.baseUrl()).isEqualTo("https://api.openai.com");
        assertThat(saved.defaultModel()).isEqualTo("gpt-4o-mini");
        assertThat(saved.timeoutSeconds()).isEqualTo(30);
        assertThat(saved.apiKey()).isEqualTo("sk-original-123456");
        assertThat(saved.updatedAt()).isNotNull();
    }

    @Test
    @DisplayName("update：传新 key 则替换；时间戳刷新")
    void updateReplacesApiKeyWhenProvided() {
        LlmSettingsHolder holder = new LlmSettingsHolder(props(true));
        java.time.Instant before = holder.get().updatedAt();
        LlmSettings incoming = new LlmSettings(
                "deepseek", "https://api.deepseek.com", "sk-new-key-9999",
                "/v1/chat/completions", "deepseek-chat", 60, true, null);
        LlmSettings saved = holder.update(incoming);
        assertThat(saved.apiKey()).isEqualTo("sk-new-key-9999");
        assertThat(saved.updatedAt()).isAfterOrEqualTo(before);
    }

    @Test
    @DisplayName("masked：对外视图不回显明文 key，只留首尾几位")
    void maskedHidesApiKey() {
        LlmSettings s = new LlmSettings("deepseek", "https://x", "sk-abcdefgh1234",
                "/v1/chat/completions", "m", 60, true, java.time.Instant.now());
        String masked = s.maskedApiKey();
        assertThat(masked).isEqualTo("sk-a****1234");
        assertThat(s.masked().get("apiKey")).isEqualTo("sk-a****1234");
        assertThat(s.masked().get("hasApiKey")).isEqualTo(true);
    }

    @Test
    @DisplayName("masked：空 key 时 hasApiKey=false、apiKey 为空串")
    void maskedEmptyKey() {
        LlmSettings s = new LlmSettings("ollama", "http://127.0.0.1:11434", "",
                "/v1/chat/completions", "llama3", 60, true, null);
        assertThat(s.maskedApiKey()).isEqualTo("");
        assertThat(s.masked().get("hasApiKey")).isEqualTo(false);
    }

    @Test
    @DisplayName("guessProvider：按 base-url 猜服务商")
    void guessProviderByUrl() {
        assertThat(LlmSettingsHolder.guessProvider("https://api.deepseek.com")).isEqualTo("deepseek");
        assertThat(LlmSettingsHolder.guessProvider("https://api.openai.com")).isEqualTo("openai");
        assertThat(LlmSettingsHolder.guessProvider("http://127.0.0.1:11434")).isEqualTo("ollama");
        assertThat(LlmSettingsHolder.guessProvider(null)).isEqualTo("custom");
    }
}
