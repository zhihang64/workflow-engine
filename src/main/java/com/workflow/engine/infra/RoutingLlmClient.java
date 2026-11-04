package com.workflow.engine.infra;

import com.workflow.engine.settings.LlmSettings;
import com.workflow.engine.settings.LlmSettingsHolder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

/**
 * {@link LlmClient} 的<b>路由实现</b>：按「当前设置」决定这次调用走占位（stub）还是真实模型。
 *
 * <p><b>为什么需要它（而不是用条件注解互斥）</b>：
 * 原来的方案用 {@code @ConditionalOnProperty(llm.stub-enabled)} 让两个实现二选一，
 * 但条件注解<b>只在启动时评估一次</b> —— 想让用户在「设置」页点一下就从 stub 切到真模型，
 * 条件注解做不到（切完得重启）。所以改为：两个实现<b>都常驻注册</b>，
 * 由一个 {@code @Primary} 的路由器在<b>每次调用时</b>读 {@link LlmSettingsHolder#get()} 的
 * {@code enabled} 字段决定委派给谁。这样就实现了<b>运行期热切换</b>。
 *
 * <p><b>{@code @Primary} 的作用</b>：容器里此时有 3 个 {@code LlmClient}
 *（stub、openai、本路由器），{@code LlmExecutor} 的构造器按类型注入会歧义，
 * 标 {@code @Primary} 后 Spring 优先注入本路由器 —— 引擎侧（{@code LlmExecutor}）一行不改。
 */
@Component
@Primary
public class RoutingLlmClient implements LlmClient {

    private static final Logger log = LoggerFactory.getLogger(RoutingLlmClient.class);

    private final StubLlmClient stub;
    private final OpenAiCompatibleLlmClient real;
    private final LlmSettingsHolder settingsHolder;

    public RoutingLlmClient(StubLlmClient stub,
                            OpenAiCompatibleLlmClient real,
                            LlmSettingsHolder settingsHolder) {
        this.stub = stub;
        this.real = real;
        this.settingsHolder = settingsHolder;
    }

    /**
     * 按当前设置路由。
     *
     * @param model       模型名
     * @param prompt      已渲染提示词
     * @param temperature 采样温度
     * @return 由被选中的实现返回文本
     */
    @Override
    public String chat(String model, String prompt, double temperature) {
        LlmSettings s = settingsHolder.get();
        if (s.enabled()) {
            // 真模型：base-url 未配置时给出清晰提示（避免只在调用时报错，用户不知道去哪改）
            if (s.baseUrl() == null || s.baseUrl().isBlank()) {
                throw new LlmCallException(model,
                        "已启用真实模型但未配置 base-url，请在「设置」页填写后重试", null);
            }
            log.debug("LLM 路由：真实模型 baseUrl={} model={}", s.baseUrl(), model);
            return real.chat(model, prompt, temperature);
        }
        log.debug("LLM 路由：占位 stub model={}", model);
        return stub.chat(model, prompt, temperature);
    }
}
