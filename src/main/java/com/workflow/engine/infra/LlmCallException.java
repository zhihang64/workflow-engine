package com.workflow.engine.infra;

/**
 * 大模型调用失败时抛出。
 *
 * <p><b>为什么继承 {@code RuntimeException} 而非受检异常</b>：
 * 调用方（{@code LlmExecutor}）拿到它之后要做的事是「转成 NodeResult.failure」，
 * 不是「按异常类型走不同分支」。强制 try/catch 只会增加噪音。
 * 至于「节点失败要不要中断整个工作流」，那是调度器的决定，不在这里替它做主。
 *
 * <p><b>为什么消息在异常类内部拼</b>：调用方只需传「哪里错了」，
 * 不必每个抛出点都写一遍 {@code "调用模型 [" + model + "] 失败："} 这种格式。
 * 格式统一了，日志与前端展示才能一致（同 {@code IllegalStateTransitionException} 的手法）。
 */
public class LlmCallException extends RuntimeException {

    /** 出错的模型名，便于排查是配置问题还是供应商问题。 */
    private final String model;

    /**
     * @param model   模型名
     * @param message 失败描述（只写原因，前缀由本类补）
     * @param cause   原始异常（网络异常等），可为 null
     */
    public LlmCallException(String model, String message, Throwable cause) {
        super("调用模型 [" + model + "] 失败：" + message, cause);
        this.model = model;
    }

    /** @return 出错的模型名 */
    public String getModel() {
        return model;
    }
}
