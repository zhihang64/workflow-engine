package com.workflow.engine.executor;

import com.workflow.engine.agent.runtime.AgentRuntime;
import com.workflow.engine.agent.runtime.AgentStepListener;
import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.engine.event.AgentStepEvent;
import com.workflow.engine.engine.sse.SseEventHub;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.List;

/**
 * Agent 节点执行器 —— 把 {@link AgentRuntime} 那个 ReAct 循环包装成一个普通 {@link NodeExecutor}。
 *
 * <p><b>这个类的存在本身就是卖点</b>：它证明了「Agent 只是 DAG 里一个普通节点」——
 * 它实现的接口与 {@code LlmExecutor}/{@code HttpExecutor} 完全一样，
 * 所以 Agent 节点天生就拥有落库、SSE、乐观锁、条件路由、回放全部能力，
 * <b>DagScheduler 一行都不用改</b>。这一行字要能在面试时指着代码讲出来。
 *
 * <p><b>职责分工</b>：
 * <ul>
 *   <li>本类：解析 config（goal/model/temperature/allowedTools）→ 建一个推 SSE 的 {@link AgentStepListener}
 *       → 调 {@link AgentRuntime#run} → 把最终答案装进 {@link NodeResult}</li>
 *   <li>{@link AgentRuntime}：真正的 ReAct 循环（不关心 SSE、不关心 config 长什么样）</li>
 * </ul>
 * 这样「循环逻辑」与「节点适配」彻底解耦，各自可独立测试。
 *
 * <p><b>⚠️ SSE 定位的两个已知简化（写清楚，便于将来改）</b>：
 * <ol>
 *   <li>{@code executionId}：{@link NodeExecutor#execute(String)} 只拿到渲染好的 input，
 *       拿不到 executionId。这里通过解析 input（config JSON）里的可选字段
 *       {@code _executionId} 获得；没有就退化为「不推送 SSE」（仍能正常返回结果）。
 *       彻底方案是给 {@code NodeExecutor} 扩展上下文参数，但那要动接口——超出 D5-6 最小闭环范围。</li>
 *   <li>{@code nodeKey}：同理从 config 的可选字段 {@code _nodeKey} 取，缺失时用 {@code "_agent"}。</li>
 * </ol>
 * 这两个字段由 {@code ExecutionServiceImpl} 在注入 config 时补上（见 D6 文档），
 * 不影响核心执行正确性：<b>即使 SSE 不推，Agent 也照跑照返回</b>——这正是「可观测是增强、不是前提」。
 */
@Component
public class AgentExecutor implements NodeExecutor {

    /** 未指定 model 时的默认模型。 */
    private static final String DEFAULT_MODEL = "deepseek-chat";

    /** 未指定温度时的默认温度（Agent 需要一定探索性，0.3 折中）。 */
    private static final double DEFAULT_TEMPERATURE = 0.3;

    private final ObjectMapper objectMapper;
    private final AgentRuntime agentRuntime;
    private final SseEventHub hub;

    /**
     * 构造器注入。
     *
     * @param objectMapper JSON 解析器
     * @param agentRuntime ReAct 运行时
     * @param hub          SSE 事件中心（推 AGENT_STEP）
     */
    public AgentExecutor(ObjectMapper objectMapper, AgentRuntime agentRuntime, SseEventHub hub) {
        this.objectMapper = objectMapper;
        this.agentRuntime = agentRuntime;
        this.hub = hub;
    }

    @Override
    public NodeType type() {
        return NodeType.AGENT;
    }

    @Override
    public NodeResult execute(String input) {
        long start = System.currentTimeMillis();

        // ===== 第 1 步：解析 config =====
        String goal;
        String model = DEFAULT_MODEL;
        double temperature = DEFAULT_TEMPERATURE;
        List<String> allowedTools = new ArrayList<>();
        Long executionId = null;
        String nodeKey = "_agent";

        try {
            JsonNode cfg = objectMapper.readTree(input == null ? "{}" : input);
            goal = cfg.path("goal").asString("");
            model = cfg.path("model").asString(DEFAULT_MODEL);
            temperature = cfg.path("temperature").asDouble(DEFAULT_TEMPERATURE);

            if (cfg.has("allowedTools") && cfg.path("allowedTools").isArray()) {
                for (JsonNode t : cfg.path("allowedTools")) {
                    allowedTools.add(t.asString(""));
                }
            }
            // 可选的 SSE 定位字段（由 service 层补入，缺失则退化为不推 SSE）。
            if (cfg.has("_executionId") && cfg.path("_executionId").isNumber()) {
                executionId = cfg.path("_executionId").asLong();
            }
            if (cfg.has("_nodeKey")) {
                nodeKey = cfg.path("_nodeKey").asString("_agent");
            }
        } catch (Exception e) {
            return NodeResult.failure("Agent 节点 config 不是合法 JSON：" + e.getMessage(),
                    System.currentTimeMillis() - start);
        }

        if (goal == null || goal.isBlank()) {
            return NodeResult.failure("Agent 节点缺少 goal（任务目标）",
                    System.currentTimeMillis() - start);
        }

        // ===== 第 2 步：建 SSE 监听器（拿不到 executionId 就用 NOOP，绝不因此让节点失败）=====
        AgentStepListener listener = executionId == null
                ? AgentStepListener.NOOP
                : new SseAgentStepListener(hub, executionId, nodeKey);

        // ===== 第 3 步：跑 ReAct 循环 =====
        AgentRuntime.AgentOutcome outcome =
                agentRuntime.run(model, goal, temperature, allowedTools, listener);

        long duration = System.currentTimeMillis() - start;

        // ===== 第 4 步：结果判定 =====
        // —— 模型调用失败：节点判定 FAILED（这是真正的执行失败）。
        if (outcome.llmError()) {
            return NodeResult.failure(outcome.answer(), duration);
        }
        // —— 正常收尾（含达到步数上限的强制收尾）：都算成功，output 就是最终答案。
        // 达到上限不算失败：Agent 尽力了、给了基于观察的答案，硬失败反而丢失信息。
        return NodeResult.success(outcome.answer(), duration);
    }

    /**
     * 把 ReAct 步骤转成 {@code AGENT_STEP} SSE 事件推给前端。
     *
     * <p>每次回调都 new 一个 {@link AgentStepEvent}。这是纯传输适配层，
     * 放在执行器内部——因为只有这里同时知道 executionId/nodeKey 与 step 内容。
     */
    private static final class SseAgentStepListener implements AgentStepListener {
        private final SseEventHub hub;
        private final Long executionId;
        private final String nodeKey;

        SseAgentStepListener(SseEventHub hub, Long executionId, String nodeKey) {
            this.hub = hub;
            this.executionId = executionId;
            this.nodeKey = nodeKey;
        }

        @Override
        public void onThought(int step, String thought) {
            hub.broadcastAgentStep(new AgentStepEvent(executionId, nodeKey, step, "THOUGHT",
                    thought, null, null, null, null, System.currentTimeMillis()));
        }

        @Override
        public void onAction(int step, String toolName, String arguments) {
            hub.broadcastAgentStep(new AgentStepEvent(executionId, nodeKey, step, "ACTION",
                    null, toolName, arguments, null, null, System.currentTimeMillis()));
        }

        @Override
        public void onObservation(int step, String observation) {
            hub.broadcastAgentStep(new AgentStepEvent(executionId, nodeKey, step, "OBSERVATION",
                    null, null, null, observation, null, System.currentTimeMillis()));
        }

        @Override
        public void onFinalAnswer(int step, String answer) {
            hub.broadcastAgentStep(new AgentStepEvent(executionId, nodeKey, step, "FINAL",
                    null, null, null, null, answer, System.currentTimeMillis()));
        }
    }
}
