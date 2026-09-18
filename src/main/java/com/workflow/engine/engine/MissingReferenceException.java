package com.workflow.engine.engine;

/**
 * 模板引用了不存在的节点输出。
 *
 * <p>典型场景：节点配置写的是 {@code "总结：{{sart}}"}（key 拼错了），
 * 或者引用的节点位于当前节点<b>之后</b>（还没跑，黑板上自然没有它的输出）。
 *
 * <p>继承 {@link RuntimeException} 而不是受检异常：这属于「图配错了」的运行期错误，
 * 不该逼着每一层调用者都写 try-catch。
 *
 * @see ExecutionContext#render(String)
 */
public class MissingReferenceException extends RuntimeException {

    /** 序列化版本号：Java 规定凡「可序列化」的类（Throwable 实现了 Serializable）都应显式声明它。 */
    private static final long serialVersionUID = 1L;

    /** 缺失的那个 nodeKey，单独存一份方便上层程序化处理（不用去解析错误文本）。 */
    private final String missingKey;

    /**
     * @param message 错误说明
     */
    public MissingReferenceException(String message) {
        this(message, null);
    }

    /**
     * @param message    错误说明；建议把「当前已有哪些 key」拼进去，方便一眼看出是拼错还是上游没跑
     * @param missingKey 缺失的 nodeKey
     */
    public MissingReferenceException(String message, String missingKey) {
        super(message);   // 交给父类保管，之后 getMessage() 拿到的就是这句话
        this.missingKey = missingKey;
    }

    /** @return 缺失的 nodeKey；未指定时为 null */
    public String getMissingKey() {
        return missingKey;
    }
}
