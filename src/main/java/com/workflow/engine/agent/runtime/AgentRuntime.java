package com.workflow.engine.agent.runtime;

import com.workflow.engine.agent.tool.Tool;
import com.workflow.engine.agent.tool.ToolCall;
import com.workflow.engine.agent.tool.ToolRegistry;
import com.workflow.engine.agent.tool.ToolResult;
import com.workflow.engine.infra.LlmClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * ReAct 循环 —— Agent 的灵魂：让模型「边想边做、边做边看」地自主完成任务。
 *
 * <p><b>什么是 ReAct</b>：Reasoning + Acting。模型不再是一次性问答，而是循环：
 * <pre>
 *   Thought（我想做什么）→ Action（调个工具）→ Observation（工具回给我什么）→ 再 Thought ...
 *   直到某一步它说 FinalAnswer（我得出结论了）。
 * </pre>
 * 这正是「Agent 相对普通 LLM 节点」的全部区别 —— 普通 LLM 节点只有一步：给 prompt 出结果；
 * Agent 能多轮调用工具、根据观察修正方向。
 *
 * <p><b>它的边界（为什么敢做进 DAG）</b>：Agent 的自由被关在两层笼子里 ——
 * 上层 DAG 用前后确定性的节点框住它（数据准备、结果落库都不由模型决定），
 * 内层用 {@link #MAX_STEPS 最多 8 步}硬上限防止死循环。所以它是「可控的自主」，不是「放飞」。
 *
 * <p><b>为什么它是 {@code @Component} 而不是节点执行器本身</b>：
 * 循环逻辑（ReAct）与「作为 DAG 一个节点」是两件事。{@code AgentExecutor} 负责把前者包装成
 * {@code NodeExecutor} 并接 SSE；这里只管「给定目标，跑完一个 ReAct 循环，返回最终答案」。
 * 分离后，本类可以脱离 DAG 单独测试（注入假 LlmClient + 假 Tool 即可）。
 */
@Slf4j
@Component
public class AgentRuntime {

    /** ReAct 最大步数硬上限 —— 防止模型死循环乱调工具把执行卡死。 */
    public static final int MAX_STEPS = 8;

    /** 大模型调用端口（ReAct 每步都用它「问一下模型下一步」）。 */
    private final LlmClient llmClient;

    /** 工具注册表。 */
    private final ToolRegistry toolRegistry;

    /** 步骤解析器（容错灵魂）。 */
    private final AgentOutputParser parser;

    /**
     * 构造器注入。
     *
     * @param llmClient    大模型客户端
     * @param toolRegistry 工具注册表
     * @param parser       步骤解析器
     */
    public AgentRuntime(LlmClient llmClient, ToolRegistry toolRegistry, AgentOutputParser parser) {
        this.llmClient = llmClient;
        this.toolRegistry = toolRegistry;
        this.parser = parser;
    }

    /**
     * 运行一次 ReAct 循环。
     *
     * @param model        模型名
     * @param goal         用户目标（要实现的事）
     * @param temperature  采样温度
     * @param allowedTools 允许使用的工具白名单（null / 空 表示不限制）
     * @param listener     步骤监听器（传 {@link AgentStepListener#NOOP} 表示不需要）
     * @return 循环结果（最终答案 + 步数 + 是否因超限被强制收尾）
     */
    public AgentOutcome run(String model, String goal, double temperature,
                            List<String> allowedTools, AgentStepListener listener) {
        String systemPrompt = buildSystemPrompt(allowedTools);
        // 历史步骤以文本累积（每轮把 thought/action/observation 追加进去，作为下一轮的上下文）。
        StringBuilder history = new StringBuilder();

        String finalAnswer = null;
        int step = 0;
        boolean hitLimit = false;

        for (step = 1; step <= MAX_STEPS; step++) {
            String prompt = buildStepPrompt(systemPrompt, goal, history.toString(), step);
            String raw;
            try {
                raw = llmClient.chat(model, prompt, temperature);
            } catch (Exception e) {
                // 模型调用本身失败：不用硬扛，直接把当前进展作为答案收尾（避免整个节点 FAILED 后无信息）。
                log.warn("Agent 第 {} 步调用模型失败：{}", step, e.getMessage());
                finalAnswer = "（Agent 在第 " + step + " 步调用模型失败：" + e.getMessage() + "）";
                listener.onFinalAnswer(step, finalAnswer);
                return AgentOutcome.llmError(step, finalAnswer);
            }

            ParsedStep parsed = parser.parse(raw);
            listener.onThought(step, parsed.thought());

            if (parsed.isFinal()) {
                finalAnswer = parsed.finalAnswer();
                listener.onFinalAnswer(step, finalAnswer);
                return new AgentOutcome(finalAnswer, step, false, false);
            }

            // ===== 是 ACTION：执行工具 =====
            ToolCall call = parsed.toolCall();
            String toolName = call.toolName();
            listener.onAction(step, toolName, call.argumentsJson());

            String observation;
            Optional<Tool> toolOpt = toolRegistry.find(toolName);
            if (toolOpt.isEmpty()) {
                // 工具不存在：把「没有这个工具」作为 Observation 喂回去，让模型下一步自己纠正。
                observation = "错误：不存在名为 " + toolName + " 的工具。可用工具：" + String.join(", ", toolRegistry.names());
            } else if (allowedTools != null && !allowedTools.isEmpty() && !allowedTools.contains(toolName)) {
                // 白名单拦截：模型越界调工具，同样以 Observation 形式告知并拒绝。
                observation = "错误：工具 " + toolName + " 不在本次允许范围内（allowedTools=" + allowedTools + "）";
            } else {
                ToolResult result = toolOpt.get().execute(call.argumentsJson());
                observation = result.toObservation();
            }
            listener.onObservation(step, observation);

            // 把这步的 thought/action/observation 追加进历史，作为下一轮上下文。
            history.append("第 ").append(step).append(" 步：\n")
                    .append("Thought: ").append(parsed.thought()).append('\n')
                    .append("Action: ").append(toolName).append(' ').append(call.argumentsJson()).append('\n')
                    .append("Observation: ").append(observation).append('\n');
        }

        // 跑满 MAX_STEPS 仍未给出 final_answer —— 强制收尾，用最后一次的历史摘要当答案。
        hitLimit = true;
        finalAnswer = "（Agent 达到最大步数 " + MAX_STEPS + " 仍未得出结论，已基于已有观察强制收尾）\n" + history;
        listener.onFinalAnswer(MAX_STEPS, finalAnswer);
        log.warn("Agent 达到最大步数上限 {}，强制收尾", MAX_STEPS);
        return new AgentOutcome(finalAnswer, MAX_STEPS, true, false);
    }

    /**
     * 拼系统提示词：约定输出格式 + 可用工具清单。
     *
     * <p>这个提示词是「让模型吐出结构化 JSON」的关键。把格式约定、二选一的两种合法输出、
     * 工具清单一次性讲清，模型才有机会按格式走；剩下的脏输出交给 {@link AgentOutputParser} 兜。
     */
    private String buildSystemPrompt(List<String> allowedTools) {
        String toolDesc;
        if (allowedTools != null && !allowedTools.isEmpty()) {
            // 只描述白名单内的工具。
            StringBuilder sb = new StringBuilder();
            for (String name : allowedTools) {
                toolRegistry.find(name).ifPresent(t -> sb.append("- ").append(t.name()).append("：")
                        .append(t.description()).append("；参数 schema：").append(t.parametersSchema()).append('\n'));
            }
            toolDesc = sb.length() == 0 ? "（无可用工具）" : sb.toString();
        } else {
            toolDesc = toolRegistry.describe();
        }

        return """
                你是一个 ReAct 智能体。你必须通过「思考-行动-观察」循环完成任务，每一步只输出一个 JSON 对象。
                可用工具：
                %s
                输出规则（严格遵守，只输出 JSON，不要多余文字）：
                1) 需要调用工具时，输出：
                   {"thought":"你的推理","action":"工具名","args":{参数对象}}
                2) 已经能给出最终答案时，输出：
                   {"thought":"你的推理","final_answer":"给用户的最终答案"}
                只能用上面列出的工具；不要编造工具。
                """.formatted(toolDesc);
    }

    /**
     * 拼单步用户提示词：目标 + 已有步骤历史 + 当前是第几步。
     */
    private String buildStepPrompt(String systemPrompt, String goal, String history, int step) {
        return systemPrompt + "\n\n【任务目标】\n" + goal
                + "\n\n【已完成的步骤】\n" + (history.isEmpty() ? "（还没有，这是第一步）" : history)
                + "\n\n请给出第 " + step + " 步的 JSON（action 或 final_answer 二选一）：";
    }

    /**
     * ReAct 运行结果。
     *
     * @param answer   最终答案
     * @param steps    实际执行的步数
     * @param hitLimit 是否因达到 MAX_STEPS 被强制收尾
     * @param llmError 是否因模型调用失败而收尾
     */
    public record AgentOutcome(String answer, int steps, boolean hitLimit, boolean llmError) {

        /** 模型调用失败的收尾结果工厂。 */
        static AgentOutcome llmError(int steps, String answer) {
            return new AgentOutcome(answer, steps, false, true);
        }
    }
}
