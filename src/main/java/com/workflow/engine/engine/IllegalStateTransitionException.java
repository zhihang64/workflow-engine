package com.workflow.engine.engine;

import com.workflow.engine.model.enums.NodeStatus;

/**
 * 非法的节点状态跃迁。
 *
 * <p><b>什么时候会抛</b>：试图做一次「不允许的状态变更」，例如
 * <ul>
 *   <li>终态（SUCCESS/FAILED/SKIPPED/CANCELLED）想再变成别的状态 —— 违反「终态不可变」</li>
 *   <li>{@code RUNNING → RUNNING} —— 并发下同一节点被重复调度（LLD §1.2「幂等防重」）</li>
 *   <li>跳级，如 {@code PENDING → SUCCESS} —— 没跑怎么就成功了</li>
 * </ul>
 *
 * <p><b>为什么继承 RuntimeException 而不是受检异常</b>：状态跃迁非法说明「调用方的代码逻辑写错了」，
 * 不是「运行环境出了意外」。这类错误不该逼着每一层调用者写 try-catch，
 * 而是要在发生的第一时间炸出来。理由与 {@link CyclicGraphException} 一致。
 *
 * <p><b>设计上的两个要点</b>：
 * <ol>
 *   <li><b>消息由本类自己拼</b>，构造器只收两个状态 —— 如果让调用方各自拼字符串，
 *       早晚会出现三种不同写法；而且拼错了（比如把 from/to 写反）测试也发现不了，
 *       因为异常类型是对的。格式集中在一处，改一次全生效。</li>
 *   <li><b>额外携带 from / to 两个字段</b> —— 上游（如全局异常处理器）想把状态直接
 *       返回给前端时，不必去解析错误字符串。与 {@link CyclicGraphException}
 *       携带 cyclicNodes 是同一个思路。</li>
 * </ol>
 *
 * <p><b>依赖说明</b>：拼消息时调用了 {@link ExecutionStateMachine#allowedTargets(NodeStatus)}
 * 以带上「允许去哪」。这构成「异常类 → 状态机」的单向依赖，是可接受的 ——
 * 两者同包、同用途，本来就是一对；而状态机并不依赖本类的<b>逻辑</b>（只是 new 它）。
 * 换来的是排查时能看到合法选项，速度快一个量级。
 */
public class IllegalStateTransitionException extends RuntimeException {

    // 序列化版本号：Throwable 实现了 Serializable，Java 规定这类类应显式声明。
    // 不写编译器只给警告；固定成 1L 可避免以后改动类结构时反序列化失败。
    private static final long serialVersionUID = 1L;

    /** 源状态（跃迁的起点）。不可变。 */
    private final NodeStatus from;

    /** 目标状态（本想变成的状态）。不可变。 */
    private final NodeStatus to;

    /**
     * 唯一构造器 —— 消息在内部拼好，调用方只负责给两个状态。
     *
     * <p>为什么不提供 {@code (String message, ...)} 的重载：消息模板永远只有这一句，
     * 让调用方传 message 等于把「格式」外包出去，早晚出现多种写法。
     * <b>调用方只给数据，格式由异常类负责。</b>
     *
     * @param from 源状态，不能为 null（为 null 时 {@code transfer} 在更早一步就抛 NPE 了）
     * @param to   目标状态，不能为 null
     */
    public IllegalStateTransitionException(NodeStatus from, NodeStatus to) {
        // super(...) 必须是构造器的第一条语句：把拼好的消息交给父类保管，
        // 之后 getMessage() 拿到的就是这句话。
        // 这里拼上 allowedTargets(from)，让消息形如：
        // 「非法状态跃迁SUCCESS->RUNNING,允许的目标状态:[]」—— 一眼看出「允许去哪」
        super("非法状态跃迁" + from + "->" + to + ",允许的目标状态:" + ExecutionStateMachine.allowedTargets(from));
        this.from = from;
        this.to = to;
    }

    /**
     * @return 源状态（跃迁的起点）
     */
    public NodeStatus getFrom() {
        return from;
    }

    /**
     * @return 目标状态（本想变成的状态）
     */
    public NodeStatus getTo() {
        return to;
    }
}
