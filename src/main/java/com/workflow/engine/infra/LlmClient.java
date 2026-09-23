package com.workflow.engine.infra;

/**
 * 大模型调用端口 —— 把「调用 LLM」这件事抽象成一个接口。
 *
 * <p><b>为什么要抽这层</b>：{@code LlmExecutor} 的职责是「按节点配置决定怎么调」，
 * 而不是「怎么发 HTTP」。把具体调用方式抽到本接口后：
 * <ul>
 *   <li>M1 可以用一个返回固定文本的占位实现（{@link StubLlmClient}）把整条链路先跑通，
 *       不花钱、不依赖网络，测试也稳定</li>
 *   <li>将来换成真 DeepSeek（或换别的厂商）只加一个实现类，{@code LlmExecutor} 一行不改</li>
 * </ul>
 * 这就是「<b>依赖抽象而非实现</b>」在工程上的实际价值，不是教科书概念。
 *
 * <p><b>为什么放在 {@code infra} 包</b>：{@code infra/package-info.java} 规定本包
 * 负责封装外部依赖（大模型、HTTP、SSE），具体实现（真的发 HTTP 请求）也属于本包职责。
 *
 * <p><b>⚠️ 一个必须遵守的约束</b>：该包规定<b>不得依赖 {@code engine}</b>。
 * 所以本接口的返回值必须是纯 {@code String}，<b>不能是 {@code NodeResult}</b>
 *（那在 {@code model} 包，会被 {@code engine} 引用）。
 * 这个约束看似麻烦，实则保护了依赖方向 —— {@code infra} 是底层，
 * 一旦它能反向依赖 {@code engine}，整个分层设计就白做了。
 */
public interface LlmClient {

    /**
     * 调用大模型生成文本。
     *
     * @param model       模型名（如 {@code deepseek-chat}），由节点 config 指定
     * @param prompt      已渲染好的提示词
     * @param temperature 采样温度，0 表示尽量确定
     * @return 模型生成的文本
     * @throws LlmCallException 调用失败（网络错误、鉴权失败、超时等）
     */
    String chat(String model, String prompt, double temperature);
}
