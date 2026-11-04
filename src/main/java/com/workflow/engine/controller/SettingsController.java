package com.workflow.engine.controller;

import com.workflow.engine.settings.LlmSettings;
import com.workflow.engine.settings.LlmSettingsService;
import java.util.Map;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 「大模型接入设置」REST 接口 —— 前端设置页与后端配置之间的桥。
 *
 * <p><b>端点</b>（前缀 {@code /api/settings}）：
 * <ul>
 *   <li>{@code GET  /api/settings/llm}       —— 读取当前配置（apiKey 掩码，不回显明文）</li>
 *   <li>{@code PUT  /api/settings/llm}       —— 保存配置（apiKey 传空表示不改动）</li>
 *   <li>{@code POST /api/settings/llm/test}  —— 用当前配置发一次连通性测试</li>
 * </ul>
 *
 * <p><b>为什么单独一个 Controller</b>：设置是横切关注点，不属于「工作流定义」也不属于「执行」，
 * 单列出来语义清晰；将来若加更多设置（日志级别、线程池大小）也归这里。
 */
@RestController
@RequestMapping("/api/settings")
public class SettingsController {

    private final LlmSettingsService service;

    public SettingsController(LlmSettingsService service) {
        this.service = service;
    }

    /** 读取当前 LLM 配置。apiKey 已掩码（形如 {@code sk-1****abcd}）。 */
    @GetMapping("/llm")
    public Map<String, Object> get() {
        return service.current().masked();
    }

    /**
     * 保存 LLM 配置。请求体字段与 {@link LlmSettings} 对应；
     * 其中 {@code apiKey} 传空串或省略表示「保持原有 key 不变」。
     */
    @PutMapping("/llm")
    public Map<String, Object> update(@RequestBody LlmSettings req) {
        LlmSettings saved = service.update(req);
        return saved.masked();
    }

    /** 用当前已保存的配置测试连通性。返回 { success, message, elapsedMs, replyPreview }。 */
    @PostMapping("/llm/test")
    public Map<String, Object> test() {
        return service.test();
    }
}
