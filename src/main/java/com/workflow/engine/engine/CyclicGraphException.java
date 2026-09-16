package com.workflow.engine.engine;

import java.util.List;

/**
 * 图中有环，无法进行拓扑排序。
 *
 * <p>继承 {@link RuntimeException} 而不是受检异常：环是「上游画错了图」导致的
 * 编程/数据错误，不该逼着每一层调用者都写 try-catch。
 *
 * <p>除了消息文本，还单独保存「涉及环的节点列表」，方便上游（如全局异常处理器）
 * 直接取出来返回给前端，而不必去解析错误字符串。
 */
public class CyclicGraphException extends RuntimeException {

    // 序列化版本号：Java 规定凡「可序列化」的类（Throwable 实现了 Serializable）都应显式声明它，
    // 不写编译器只给个警告。固定成 1L，可避免以后改动类结构时反序列化失败。
    private static final long serialVersionUID = 1L;

    /** 入度始终减不到 0 的节点，即环上的节点（以及挂在环下游的节点）。不可变，可能为空列表。 */
    private final List<String> cyclicNodes;

    /**
     * 只带消息的构造器。
     *
     * @param message 错误说明
     */
    public CyclicGraphException(String message) {
        super(message);              // 交给父类保管，之后 getMessage() 拿到的就是这句话
        this.cyclicNodes = List.of();
    }

    /**
     * 带消息 + 涉及节点的构造器。
     *
     * @param message     错误说明
     * @param cyclicNodes 涉及环的节点 key 列表，可为 null（按空列表处理）
     */
    public CyclicGraphException(String message, List<String> cyclicNodes) {
        super(message);
        // 复制一份并转为不可变：防止调用方事后改动传入的 list，导致异常内容被悄悄改掉
        this.cyclicNodes = cyclicNodes == null ? List.of() : List.copyOf(cyclicNodes);
    }

    /**
     * @return 涉及环的节点 key；无则返回空列表（保证不会返回 null）
     */
    public List<String> getCyclicNodes() {
        return cyclicNodes;
    }
}
