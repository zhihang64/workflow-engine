package com.workflow.engine.executor;

import com.workflow.engine.engine.NodeExecutor;
import com.workflow.engine.infra.LlmCallException;
import com.workflow.engine.infra.LlmClient;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.enums.NodeType;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * 大模型节点执行器 —— M1 里唯一「有实质逻辑」的执行器。
 *
 * <p><b>它做什么</b>：节点 config 是一段 JSON（形如
 * {@code {"model":"deepseek-chat","promptTemplate":"总结：{{node_1}}","temperature":0.7}}），
 * 本类从中取出模型名与温度，交给 {@link LlmClient} 调用，拿到文本作为输出。
 * 提示词本身（{@code promptTemplate}）已由 {@code ExecutionContext.render()} 在调用前渲染好，
 * 直接以 {@code input} 形式传入 —— 执行器不需要认识 {@code ExecutionContext}。
 *
 * <p><b>契约：本方法失败不抛异常，一律返回 {@link NodeResult} 失败结果</b>。
 * 理由：{@code NodeResult} 已有 {@code errorMessage} 字段能表达失败，
 * 再抛异常就成了「两套并存的失败表达」，调用方得同时处理两种情况、容易漏一边。
 * 「节点失败要不要中断工作流」由调度器决定，执行器不替它做主。
 *
 * <p><b>JSON 库注意</b>：本项目用 Spring Boot 4 内置的 <b>Jackson 3</b>，
 * 包名是 {@code tools.jackson}，<b>不是</b> {@code com.fasterxml.jackson}。
 */
@Component
public class LlmExecutor implements NodeExecutor {

    /** 节点 config 未指定 model 时使用的默认模型。 */
    private static final String DEFAULT_MODEL = "deepseek-chat";

    /**
     * 默认采样温度 0.7。
     *
     * <p>命名说明：常量名带 {@code DEFAULT_} 前缀是为了和「从 config 里读出来的值」区分开 ——
     * 后者叫 {@code temperature}。原实现命名为 {@code DOUBLE_TEMPERATURE} 只描述了类型，
     * 没描述含义，读代码时无法从名字判断它和 {@code temperature} 是什么关系。
     */
    private static final double DEFAULT_TEMPERATURE = 0.7;

    /** JSON 解析器。Jackson 3 的 ObjectMapper 线程安全，可作为不可变字段长期复用。 */
    private final ObjectMapper objectMapper;

    /** 大模型调用端口（M1 由 {@link com.workflow.engine.infra.StubLlmClient} 提供占位实现）。 */
    private final LlmClient llmClient;

    /**
     * 构造器注入。
     *
     * <p>用构造器而非 {@code @Autowired} 字段注入：依赖在构造时就必须备齐，
     * 对象一旦建出来就处于可用状态；单测里也能直接 {@code new LlmExecutor(mapper, client)}。
     *
     * @param objectMapper Spring Boot 自动配置好的 JSON 解析器
     * @param llmClient    大模型客户端
     */
    public LlmExecutor(ObjectMapper objectMapper, LlmClient llmClient) {
        this.objectMapper = objectMapper;
        this.llmClient = llmClient;
    }

    /**
     * @return 固定的 {@link NodeType#LLM}
     */
    @Override
    public NodeType type() {
        return NodeType.LLM;
    }

    /**
     * 解析 config → 调模型 → 把结果装进 {@link NodeResult}。
     *
     * @param input 已渲染好的提示词（由调度器完成 {{nodeKey}} 插值）
     * @return 成功时 output 为模型文本；失败时 errorMessage 说明原因
     */
    @Override
    public NodeResult execute(String input) {
        // 记录起始时间，用于填充 NodeResult.durationMs（执行记录落库后可供性能分析）
        long start = System.currentTimeMillis();

        // ===== 第 1 步：解析 config JSON =====
        // config 为 null 时 extractConfig 返回 "{}"，让后续逻辑走默认值，不必加额外分支。
        String config = extractConfig(input);

        String model;
        double temperature;
        try {
            JsonNode root = objectMapper.readTree(config);

            // ⚠️ 必须用 path() 而不是 get()：
            //    get("model")     字段缺失时返回 null，接着 .asString() 会 NPE
            //    path("model")    字段缺失时返回 MissingNode，.asString(默认值) 安全返回默认值
            // 用带默认值的重载，把「字段可省略」这件事压缩成一行，
            // 不必写 if (node == null || node.isMissingNode()) ... 这种样本代码。
            model = root.path("model").asString(DEFAULT_MODEL);
            temperature = root.path("temperature").asDouble(DEFAULT_TEMPERATURE);

        } catch (Exception e) {
            // config 不是合法 JSON —— 属于「这个节点跑不了」，返回失败结果。
            // 耗时也要照实记录：失败的执行同样需要写入执行记录。
            return NodeResult.failure("LLM 节点 config 不是合法 JSON：" + e.getMessage(),
                    System.currentTimeMillis() - start);
        }

        // ===== 第 2 步：调用大模型 =====
        try {
            String text = llmClient.chat(model, input, temperature);
            return NodeResult.success(text, System.currentTimeMillis() - start);

        } catch (LlmCallException e) {
            // 已知失败：模型调用失败（网络 / 鉴权 / 超时）。
            // 异常类的消息里已包含模型名，直接透出即可。
            return NodeResult.failure(e.getMessage(), System.currentTimeMillis() - start);

        } catch (Exception e) {
            // 兜底：实现类抛出了意料之外的异常（如 NPE）。
            // 这个 catch 不是可有可无的 —— 若让它穿透，调度器虽也有兜底 catch，
            // 但错误信息会丢掉「哪个节点、什么原因」的上下文，排查困难得多。
            return NodeResult.failure("调用模型时发生未预期错误：" + e.getMessage(),
                    System.currentTimeMillis() - start);
        }
    }

    /**
     * 从 input 中取出待解析的 config 文本。
     *
     * <p><b>⚠️ 这里有一个 M1 的已知简化，必须明确写出来</b>：
     * 调度器目前把整段 config 直接当模板渲染后作为 input 传入
     *（见 {@code DagScheduler.runNode} 的注释），所以本方法拿到的 input <b>就是 config 本身</b>。
     *
     * <p>正式的 TODO 20 要做的改动：由调度器先解析 config、取出 {@code promptTemplate}
     * 字段渲染成提示词，再把提示词传给执行器。届时本方法的语义会随之调整。
     *
     * <p>为什么现在就把这段逻辑单独抽成方法：把「暂时这样做」的假设<b>收敛在一处</b>，
     * 将来改动只动这一个方法，不会牵动整条 execute 流程。
     *
     * @param input 调度器传入的字符串
     * @return 待解析的 config 文本；input 为 null 时返回空对象串
     */
    private String extractConfig(String input) {
        // 返回 "{}" 而不是 null：让 readTree 拿到空对象，model/temperature 都走默认值，
        // 避免在 execute 里再多一层 null 判断。
        return input == null ? "{}" : input;
    }
}
