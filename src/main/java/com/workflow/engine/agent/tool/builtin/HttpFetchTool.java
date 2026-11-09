package com.workflow.engine.agent.tool.builtin;

import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;

/**
 * 内置工具：抓取一个 URL 的文本内容（GET）。
 *
 * <p><b>为什么需要它</b>：Agent「自主决策」最常见的一类动作就是「去查一个东西再回来回答」。
 * 有了抓取工具，Agent 才能真正做到「先取数据、再基于数据推理」，而不是全靠模型记忆胡编。
 * 这也是混合编排卖点里 "[HTTP 数据获取] → [Agent]" 那一步的 Agent 内版本。
 *
 * <p><b>参数 schema</b>：{@code {"url": string}}（必填）。
 *
 * <p><b>安全边界（写明不做的事）</b>：只做 GET、只读取响应文本、限时 10 秒、
 * 响应体截断到 {@link #MAX_CHARS} 字符。不做重定向链分析、不做 POST/PUT、不解析二进制。
 * 这是「演示与最小闭环」的定位，不是通用爬虫。
 */
@Component
public class HttpFetchTool implements Tool {

    /** 单次响应最多回传给模型的字符数 —— 防止一个巨大页面把 ReAct 上下文撑爆。 */
    private static final int MAX_CHARS = 2000;

    /** 抓取超时。 */
    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    /** 复用的 HttpClient（可长连接、线程安全）。 */
    private final HttpClient httpClient = HttpClient.newBuilder()
            .connectTimeout(TIMEOUT)
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** Jackson 解析器（线程安全）。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入。
     *
     * @param objectMapper JSON 解析器
     */
    public HttpFetchTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "http_fetch";
    }

    @Override
    public String description() {
        return "对指定 URL 发起 HTTP GET 请求并返回响应文本（截断到 " + MAX_CHARS + " 字符）";
    }

    @Override
    public String parametersSchema() {
        return "{\"type\":\"object\",\"properties\":{\"url\":{\"type\":\"string\"}},\"required\":[\"url\"]}";
    }

    @Override
    public ToolResult execute(String argumentsJson) {
        String url;
        try {
            JsonNode root = objectMapper.readTree(argumentsJson == null ? "{}" : argumentsJson);
            url = root.path("url").asString(null);
        } catch (Exception e) {
            return ToolResult.failure("http_fetch 参数不是合法 JSON：" + e.getMessage());
        }
        if (url == null || url.isBlank()) {
            return ToolResult.failure("http_fetch 缺少参数 url");
        }
        try {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .timeout(TIMEOUT)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
            String body = resp.body() == null ? "" : resp.body();
            boolean truncated = body.length() > MAX_CHARS;
            String shown = truncated ? body.substring(0, MAX_CHARS) : body;
            String out = "HTTP " + resp.statusCode() + (truncated ? "（响应过长，已截断）" : "") + "：\n" + shown;
            // 非 2xx 也回给模型看，让模型自己决定要不要换个 URL 或报告失败 —— 不算工具层失败。
            return ToolResult.success(out);
        } catch (Exception e) {
            return ToolResult.failure("http_fetch 请求失败：" + e.getMessage());
        }
    }
}
