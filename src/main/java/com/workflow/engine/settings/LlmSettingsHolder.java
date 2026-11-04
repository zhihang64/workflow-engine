package com.workflow.engine.settings;

import com.workflow.engine.infra.OpenAiCompatibleProperties;
import java.time.Instant;
import java.util.concurrent.atomic.AtomicReference;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 「当前生效的大模型配置」容器 —— 进程内唯一、线程安全、运行期可改。
 *
 * <p><b>解决的问题</b>：让前端设置页在<b>不重启后端</b>的前提下，把
 * 「用 stub 还是真模型 / 连哪个 base-url / 用哪个 key / 默认模型名」改掉并立即生效。
 *
 * <p><b>怎么做到</b>：
 * <ul>
 *   <li>启动时用 {@link OpenAiCompatibleProperties}（yml 里的值）作为<b>初始值</b>初始化；</li>
 *   <li>内部用 {@link AtomicReference} 持有一个不可变 {@link LlmSettings}，读无锁、写整体替换，
 *       天然线程安全，不需要加锁；</li>
 *   <li>真实模型客户端（{@code OpenAiCompatibleLlmClient}）每次调用<b>现取</b>本容器的最新值，
 *       所以改完下一次节点执行就生效。</li>
 * </ul>
 *
 * <p><b>为什么不用 {@code @RefreshScope} / Spring Cloud Config</b>：那需要引入额外依赖与
 * （或）配置中心，本项目是单体、要的是「页面点一下就生效」，一个内存容器足够，
 * 且不引入新的故障面。注意：本容器只在<b>进程内</b>生效，重启后会回到 yml 的值
 * ——若需要跨重启保留，后续可把 {@link #update} 落库（本项目当前不落库，保持简单）。
 */
@Component
public class LlmSettingsHolder {

    private static final Logger log = LoggerFactory.getLogger(LlmSettingsHolder.class);

    private final AtomicReference<LlmSettings> current = new AtomicReference<>();

    public LlmSettingsHolder(OpenAiCompatibleProperties props) {
        // 启动时以 yml 配置为初始值。stub-enabled=true → enabled=false（用占位）
        boolean enabled = !props.isStubEnabledOrDefault();
        LlmSettings init = new LlmSettings(
                guessProvider(props.getBaseUrl()),
                props.getBaseUrl(),
                props.getApiKey(),
                props.getPath(),
                props.getDefaultModel(),
                props.getTimeoutSeconds(),
                enabled,
                Instant.now()
        );
        current.set(init);
        log.info("LLM 设置初始化：enabled={}({}), baseUrl={}, defaultModel={}",
                init.enabled(), init.enabled() ? "真实模型" : "stub 占位",
                init.baseUrl(), init.defaultModel());
    }

    /** 取当前生效配置（不可变对象，可安全跨线程使用）。 */
    public LlmSettings get() {
        return current.get();
    }

    /**
     * 整体替换当前配置。apiKey 传 {@code null} 或空串表示「保持原有 key 不变」
     * （这样前端编辑其它字段时不至于把 key 清空）。
     *
     * @return 替换后的最新配置
     */
    public LlmSettings update(LlmSettings incoming) {
        LlmSettings old = current.get();
        String key = (incoming.apiKey() == null || incoming.apiKey().isBlank())
                ? old.apiKey()
                : incoming.apiKey();
        LlmSettings merged = new LlmSettings(
                blankTo(incoming.provider(), old.provider()),
                blankTo(incoming.baseUrl(), old.baseUrl()),
                key,
                blankTo(incoming.path(), "/v1/chat/completions"),
                blankTo(incoming.defaultModel(), old.defaultModel()),
                incoming.timeoutSeconds() > 0 ? incoming.timeoutSeconds() : old.timeoutSeconds(),
                incoming.enabled(),
                Instant.now()
        );
        current.set(merged);
        log.info("LLM 设置已更新：enabled={}, baseUrl={}, defaultModel={}, key={}",
                merged.enabled(), merged.baseUrl(), merged.defaultModel(), merged.maskedApiKey());
        return merged;
    }

    /** 按 base-url 猜一个展示用服务商标识（纯 UI 提示，不影响调用）。 */
    public static String guessProvider(String baseUrl) {
        if (baseUrl == null) {
            return "custom";
        }
        String u = baseUrl.toLowerCase();
        if (u.contains("deepseek")) return "deepseek";
        if (u.contains("openai.com")) return "openai";
        if (u.contains("dashscope") || u.contains("aliyun")) return "qwen";
        if (u.contains("moonshot") || u.contains("kimi")) return "kimi";
        if (u.contains("siliconflow")) return "siliconflow";
        if (u.contains("11434") || u.contains("ollama")) return "ollama";
        if (u.contains("127.0.0.1") || u.contains("localhost")) return "local";
        return "custom";
    }

    private static String blankTo(String v, String fallback) {
        return (v == null || v.isBlank()) ? fallback : v;
    }
}
