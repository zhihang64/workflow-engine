package com.workflow.engine.agent.tool.builtin;

import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolResult;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.ZonedDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 内置工具：查询当前时间。
 *
 * <p><b>为什么需要它</b>：时间是 LLM 的「知识盲区」—— 模型不知道"现在几点"。
 * 提供一个确定的时间工具，是 ReAct「把模型不该瞎猜的事交给工具」这一原则的典型体现。
 * 对面试也能讲：Agent 的价值不在于模型自己会，而在于它能<b>在需要时调对工具</b>。
 *
 * <p><b>参数 schema</b>：{@code {"timezone": string}}（可选，IANA 时区名如 {@code Asia/Shanghai}，
 * 缺省用系统默认时区）。
 */
@Component
public class CurrentTimeTool implements Tool {

    /** Jackson 解析器（线程安全）。 */
    private final ObjectMapper objectMapper;

    /** 输出格式：ISO-8601 风格带时区偏移，机器可读又能人看。 */
    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX");

    /**
     * 构造器注入。
     *
     * @param objectMapper JSON 解析器
     */
    public CurrentTimeTool(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public String name() {
        return "current_time";
    }

    @Override
    public String description() {
        return "获取当前日期时间，可选时区（如 Asia/Shanghai），缺省用系统默认时区";
    }

    @Override
    public String parametersSchema() {
        return "{\"type\":\"object\",\"properties\":{\"timezone\":{\"type\":\"string\"}},\"required\":[]}";
    }

    @Override
    public ToolResult execute(String argumentsJson) {
        String timezone = null;
        try {
            JsonNode root = objectMapper.readTree(argumentsJson == null ? "{}" : argumentsJson);
            timezone = root.path("timezone").asString(null);
        } catch (Exception e) {
            // 参数坏了不致命：忽略时区、用系统默认时区照样能给时间，只在输出里说明一下。
            return currentTime(ZoneId.systemDefault(), "参数解析失败已忽略：" + e.getMessage());
        }
        ZoneId zone = ZoneId.systemDefault();
        if (timezone != null && !timezone.isBlank()) {
            try {
                zone = ZoneId.of(timezone);
            } catch (Exception e) {
                return ToolResult.failure("未知时区：" + timezone + "（请用 IANA 名称，如 Asia/Shanghai）");
            }
        }
        return currentTime(zone, null);
    }

    private ToolResult currentTime(ZoneId zone, String note) {
        ZonedDateTime now = ZonedDateTime.now(zone);
        String text = now.format(FORMATTER);
        return ToolResult.success(note == null ? text : text + "（" + note + "）");
    }
}
