package com.workflow.engine.settings;

import com.workflow.engine.infra.LlmCallException;
import com.workflow.engine.infra.OpenAiCompatibleLlmClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 「设置」业务逻辑：读取/更新当前 LLM 配置，以及<b>测试连通性</b>。
 *
 * <p>把 REST 层（{@code SettingsController}）与底层 {@link LlmSettingsHolder} /
 * 真实客户端隔开，Controller 只管 HTTP 形状，业务判断（改 key 的语义、测连通超时）在这里。
 */
@Service
public class LlmSettingsService {

    private static final Logger log = LoggerFactory.getLogger(LlmSettingsService.class);

    private final LlmSettingsHolder holder;
    private final OpenAiCompatibleLlmClient realClient;

    public LlmSettingsService(LlmSettingsHolder holder, OpenAiCompatibleLlmClient realClient) {
        this.holder = holder;
        this.realClient = realClient;
    }

    /** 读取当前配置（apiKey 掩码）。 */
    public LlmSettings current() {
        return holder.get();
    }

    /**
     * 更新配置。apiKey 传空表示保持不变（见 {@link LlmSettingsHolder#update}）。
     *
     * @param incoming 前端提交的完整配置
     * @return 更新后的最新配置
     */
    public LlmSettings update(LlmSettings incoming) {
        if (incoming == null) {
            throw new IllegalArgumentException("配置不能为空");
        }
        if (incoming.enabled()
                && (incoming.baseUrl() == null || incoming.baseUrl().isBlank())) {
            throw new IllegalArgumentException("启用真实模型时必须填写 base-url");
        }
        if (incoming.timeoutSeconds() < 0) {
            throw new IllegalArgumentException("超时时间不能为负数");
        }
        return holder.update(incoming);
    }

    /**
     * 用<b>当前保存的</b>配置发一次最小化请求，验证端点是否可用。
     *
     * <p>不真的关心模型回复内容，只要能拿到 content（或哪怕 2xx），就说明
     * base-url / api-key / path 三项是通的。失败时把 {@link LlmCallException} 的消息原样带出，
     * 让用户看到「401 / 404 / 超时」这类具体原因。
     *
     * @return 测试结果：{ success, message, elapsedMs, replyPreview }
     */
    public java.util.Map<String, Object> test() {
        LlmSettings s = holder.get();
        long start = System.currentTimeMillis();
        try {
            String reply = realClient.chat(
                    (s.defaultModel() == null || s.defaultModel().isBlank()) ? "deepseek-chat" : s.defaultModel(),
                    "ping（这是一次连通性测试，请只回复 pong）",
                    0.0);
            long cost = System.currentTimeMillis() - start;
            log.info("LLM 连通性测试成功，耗时 {}ms", cost);
            return java.util.Map.of(
                    "success", true,
                    "message", "连接成功",
                    "elapsedMs", cost,
                    "replyPreview", preview(reply));
        } catch (LlmCallException e) {
            long cost = System.currentTimeMillis() - start;
            log.warn("LLM 连通性测试失败：{}", e.getMessage());
            return java.util.Map.of(
                    "success", false,
                    "message", e.getMessage(),
                    "elapsedMs", cost,
                    "replyPreview", "");
        }
    }

    private static String preview(String s) {
        if (s == null) {
            return "";
        }
        String t = s.strip();
        return t.length() <= 120 ? t : t.substring(0, 120) + "...";
    }
}
