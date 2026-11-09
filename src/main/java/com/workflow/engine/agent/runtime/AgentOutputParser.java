package com.workflow.engine.agent.runtime;

import com.workflow.engine.agent.tool.ToolCall;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Agent 步骤解析器 —— 把模型吐出的一步「自由文本」翻译成引擎能执行的结构。这是 ReAct 的容错灵魂。
 *
 * <p><b>它解决什么问题</b>：ReAct 约定模型每步返回一个 JSON：
 * <pre>
 *   调用工具：{"thought":"...","action":"calculator","args":{...}}
 *   给出答案：{"thought":"...","final_answer":"..."}
 * </pre>
 * 但真实模型的输出<b>极不稳定</b> —— 会包 ```json 代码块、会带前言"好的，我来..."、
 * 会返回纯文本、会返回半个坏 JSON。解析器若不够皮实，整个 Agent 一遇脏输出就崩。
 *
 * <p><b>容错三招（这正是面试要深挖的点）</b>：
 * <ol>
 *   <li><b>剥代码块</b>：去掉 {@code ```json ... ```} 或 {@code ``` ... ```} 的围栏，
 *       再用「取第一个 { 到最后一个 }」兜住前后多余文字</li>
 *   <li><b>非 JSON 当 final_answer</b>：如果实在解析不出 JSON 对象，
 *       就把整段文本当作最终答案返回 —— 模型直接说话，也应当能正常收尾，而不是报错卡死</li>
 *   <li><b>解析异常记录 raw</b>：解析过程任何异常都吞掉，把原始文本塞进 {@code raw}，
 *       保证循环永远能拿到一个「可理解的下一步」，绝不因一步脏输出抛穿整个 Agent</li>
 * </ol>
 *
 * <p><b>为什么解析器只做翻译、不做执行</b>：<b>单一职责</b>。解析只关心「文本→结构」，
 * 调用工具、拼 Observation、决定继续还是结束，都在 {@link AgentRuntime}。
 * 两者分开后，解析器可以被穷举测试（各种脏输入），不必启动整个 ReAct。
 */
@Component
public class AgentOutputParser {

    /** Jackson 解析器（线程安全）。 */
    private final ObjectMapper objectMapper;

    /**
     * 构造器注入。
     *
     * @param objectMapper JSON 解析器
     */
    public AgentOutputParser(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    /**
     * 解析模型的一步输出。
     *
     * @param rawOutput 模型返回的原始文本（可能很脏）
     * @return 结构化的 {@link ParsedStep}（永不返回 null，永不抛异常）
     */
    public ParsedStep parse(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            // 空输出：当作「模型没话说」的最终答案，让循环正常收尾。
            return ParsedStep.finalAnswer("", "(模型返回了空内容)");
        }

        String candidate = extractJsonCandidate(rawOutput);
        try {
            JsonNode root = objectMapper.readTree(candidate);
            if (root != null && root.isObject()) {
                return fromJsonObject(root, rawOutput);
            }
        } catch (Exception e) {
            // 招式③：解析异常不抛，落到下面「非 JSON 当 final_answer」，raw 保留原文。
        }
        // 招式②：压根不是 JSON 对象 —— 把整段文本当最终答案。
        return ParsedStep.rawTextFinalAnswer(rawOutput);
    }

    /**
     * 从 JSON 对象按约定取字段。
     *
     * <p>优先看 {@code action}（要调工具），没有再看 {@code final_answer}（要收尾），
     * 都没有则把整个 JSON 当最终答案兜底。
     */
    private ParsedStep fromJsonObject(JsonNode root, String rawOutput) {
        String thought = root.path("thought").asString("");

        // 情况 A：模型给出了 action —— 要调工具
        if (root.has("action") && !root.path("action").asString("").isBlank()) {
            String action = root.path("action").asString("");
            // args 允许是对象或字符串；统一序列化成 JSON 字符串交给工具。
            String argsJson = "{}";
            JsonNode args = root.path("args");
            if (args.isObject() || args.isArray()) {
                argsJson = args.toString();
            } else if (args.isString()) {
                // 有些模型把 args 写成 JSON 字符串，直接取用。
                String s = args.asString("");
                argsJson = s.isBlank() ? "{}" : s;
            }
            return ParsedStep.toolCall(thought, new ToolCall(action, argsJson), rawOutput);
        }

        // 情况 B：模型给出了 final_answer —— 要收尾
        if (root.has("final_answer")) {
            JsonNode fa = root.path("final_answer");
            String answer;
            if (fa.isString()) {
                answer = fa.asString("");
            } else if (fa.isValueNode()) {
                answer = fa.toString();
            } else {
                answer = fa.toString();
            }
            return ParsedStep.finalAnswer(thought, answer);
        }

        // 情况 C：是个合法 JSON 但既没 action 也没 final_answer —— 整段当答案兜底。
        return ParsedStep.finalAnswer(thought, root.toString());
    }

    /**
     * 招式①：从脏文本中抽出「最像 JSON 对象」的那一段。
     *
     * <p>步骤：剥 {@code ```json} / {@code ```} 围栏 → 找第一个 {@code {} 与最后一个 {@code }}
     * → 截取中间。找不到大括号就原样返回（后面会走「非 JSON 兜底」）。
     */
    private String extractJsonCandidate(String text) {
        String s = text.trim();
        // 剥 Markdown 代码围栏
        if (s.startsWith("```")) {
            int firstNewline = s.indexOf('\n');
            if (firstNewline >= 0) {
                s = s.substring(firstNewline + 1);
            }
            int fence = s.lastIndexOf("```");
            if (fence >= 0) {
                s = s.substring(0, fence);
            }
            s = s.trim();
        }
        // 取第一个 { 到最后一个 } —— 兜住模型在 JSON 前后说的废话
        int begin = s.indexOf('{');
        int end = s.lastIndexOf('}');
        if (begin >= 0 && end > begin) {
            return s.substring(begin, end + 1);
        }
        return s;
    }
}
