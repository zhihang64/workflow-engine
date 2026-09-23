package com.workflow.engine.infra;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

/**
 * {@link LlmClient} 的占位实现 —— 不真的调模型，返回一段可预测的固定文本。
 *
 * <p><b>为什么现在需要它</b>：M1 的目标是「直线图 START → LLM → END 端到端跑通」。
 * 如果这一个节点卡在「要先有 API key、先要能联外网」，整条链路就没法验证 ——
 * 而链路本身（分层、状态机、上下文传递、快速失败）才是 M1 要验证的东西。
 * 用占位实现把链路先打通，接真模型时只加一个实现类，其余代码零改动。
 *
 * <p><b>为什么要 {@code @Component}</b>：{@code LlmExecutor} 的构造器要注入
 * {@code LlmClient}，容器里必须有一个实现类可用。漏标会导致启动直接失败
 *（比 {@code EndExecutor} 漏标"幸运"—— 那个会静默不注册，这个会立刻炸）。
 *
 * <p><b>⚠️ 为什么用 {@code @ConditionalOnProperty} 而不是 {@code @ConditionalOnMissingBean}</b>
 *（本题实测踩过的坑）：
 * <p>最初写的是 {@code @ConditionalOnMissingBean(LlmClient.class)}，意图是
 * 「容器里没有别的实现时才用我」。结果<b>启动直接失败</b>：
 * <pre>
 * StubLlmClient:
 *   - @ConditionalOnMissingBean (types: LlmClient) found beans of type 'LlmClient' stubLlmClient
 * Description:
 * Parameter 1 of constructor in LlmExecutor required a bean of type 'LlmClient' that could not be found.
 * </pre>
 * <b>根因</b>：{@code @ConditionalOnMissingBean} 是给<b>自动配置类里的 {@code @Bean} 方法</b>
 * 设计的 —— 它按「注册顺序」判断，能保证自己的 {@code @Bean} 还没注册。
 * 但用在被<b>组件扫描</b>的 {@code @Component} 上时，Spring 判定条件的那一刻，
 * <b>已经把这个类自己的 bean 定义算进去了</b> → 判定「已有 LlmClient」→
 * 条件不成立 → 不注册 → <b>自己把自己排除了</b>。
 *
 * <p><b>这个错误为什么隐蔽</b>：注解语法完全正确、语义看上去完全对、
 * 手工 new 对象的单元测试也全绿 —— <b>只有真正启动 Spring 容器才会炸</b>。
 *
 * <p><b>通用教训</b>：Spring 条件注解分两类 —— 给自动配置用的
 *（{@code @ConditionalOnMissingBean} 等）和给组件扫描用的。用错场景时，
 * 代码看起来完全正确，但容器装配结果与预期相反。
 * 排查手段：{@code --debug} 启动，看条件评估报告（上面那段就是它打出来的）。
 */
@Component
@ConditionalOnProperty(
        name = "llm.stub-enabled",
        havingValue = "true",
        // matchIfMissing = true：配置项没写时也生效，保证 M1 开箱可用（默认走占位实现）
        matchIfMissing = true)
public class StubLlmClient implements LlmClient {

    /**
     * 返回固定格式的占位文本，不发起任何网络请求。
     *
     * @param model       模型名（本实现忽略它，仅回显在输出里便于识别）
     * @param prompt      已渲染的提示词（回显进输出，便于核对上下文传递是否生效）
     * @param temperature 温度（本实现忽略）
     * @return 形如 {@code [STUB:deepseek-chat] 这是占位模型的回复，收到提示词：...} 的文本
     */
    @Override
    public String chat(String model, String prompt, double temperature) {
        // 把 prompt 回显进返回值：这样下游节点通过 {{llm_1}} 引用时能看到输入确实传下来了，
        // 比返回死字符串 "ok" 有用得多（可人工核对上下文传递是否生效）。
        return "[STUB:" + model + "] 这是占位模型的回复，收到提示词：" + prompt;
    }
}
