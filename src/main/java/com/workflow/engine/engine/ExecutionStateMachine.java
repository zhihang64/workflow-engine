package com.workflow.engine.engine;

import com.workflow.engine.model.enums.NodeStatus;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

import static com.workflow.engine.model.enums.NodeStatus.*;

/**
 * 节点状态机 —— 校验一次状态跃迁是否合法。
 *
 * <p><b>它解决什么问题</b>：节点状态是数据库里真实存的字段（{@code node_executions.status}）。
 * 一旦写错不会报错，而是静默跑错：已完成的节点被重新执行（LLM 重复计费、下单接口重复调用）、
 * 同一节点被两个线程同时跑、库里状态跳级（没跑却写着 SUCCESS）。
 * 所以状态机的作用是<b>在状态变更的唯一入口上站岗</b> —— 合法放行、非法立刻抛异常，
 * 让错误在发生的那一秒暴露，而不是等数据乱了才发现。
 *
 * <p><b>约定</b>：所有想改 {@code node_executions.status} 的代码，改库之前都必须过这里。
 *
 * <p><b>为什么设计成无状态（stateless）的纯工具类</b> —— 与 LLD §1.3 伪代码
 * {@code stateMachine.transfer(node, RUNNING)} 有意不同，三点理由：
 * <ol>
 *   <li><b>线程安全</b>：调度器层内并行（LLD §1.3），两个线程会同时转移不同节点的状态。
 *       若内部存 {@code Map<String, NodeStatus>}，每次读写都要加锁</li>
 *   <li><b>单一真值源</b>：状态的权威存处在数据库（还有乐观锁版本号，LLD §2.6）。
 *       内存再存一份 = 双写，双写迟早不一致</li>
 *   <li><b>可测试性</b>：纯函数给两个参数就能测，不用构造前置状态</li>
 * </ol>
 *
 * <p><b>为什么用 final class + 私有构造器</b>：它没有多实现的需求（就是一张固定的表），
 * 静态方法最直接；私有构造器是为了禁止 {@code new ExecutionStateMachine()} ——
 * 无实例可用的类不该能被实例化。
 */
public final class ExecutionStateMachine {

    /**
     * 允许的状态跃迁表 —— <b>本类的全部业务规则都在这一张表里</b>。
     *
     * <p>key = 源状态，value = 允许转移到的目标状态集合。读法见 LLD §1.2：
     * <ul>
     *   <li>{@code PENDING} → RUNNING（引擎取走调度）| SKIPPED（条件分支未命中）| CANCELLED（用户取消）</li>
     *   <li>{@code RUNNING} → SUCCESS | FAILED（异常/超时/重试耗尽）| CANCELLED</li>
     *   <li>四个终态 → 空集，表示「不可再变」</li>
     * </ul>
     *
     * <p><b>表驱动的两个红利</b>（这是本类最值钱的设计，替代了一堆 if 判断）：
     * <ol>
     *   <li>LLD 的「终态不可变」<b>不需要写任何特判</b> —— 终态的目标集合是空集，
     *       {@code contains} 永远返回 false，规则自动成立</li>
     *   <li>LLD 的「{@code RUNNING → RUNNING} 幂等防重」也<b>不需要特判</b> ——
     *       RUNNING 的目标集合里压根没有 RUNNING</li>
     * </ol>
     * 以后加状态（比如 PAUSED）只需在表里加一行，业务逻辑一个字不用改。
     *
     * <p>⚠️ <b>终态那四行的 value 必须是 {@code Set.of()}，绝不能写 {@code null}</b>：
     * {@code Map.of} 的 key 和 value 都不允许 null，传 null 会在<b>类加载阶段</b>抛
     * {@code ExceptionInInitializerError}，堆栈指向 {@code Map.of}，
     * 一开始根本看不出是自己写了 null。
     */
    private static final Map<NodeStatus, Set<NodeStatus>> ALLOWED = Map.of(
            PENDING, Set.of(RUNNING, SKIPPED, CANCELLED),
            RUNNING, Set.of(SUCCESS, FAILED, CANCELLED),
            // 以下四个终态的目标集合是空集：终态不可变，任何跃迁都会被 contains 挡回 false。
            // 注意不能写成 null —— Map.of 不允许 null 值，会在类加载时炸掉。
            SUCCESS, Set.of(),
            FAILED, Set.of(),
            SKIPPED, Set.of(),
            CANCELLED, Set.of()
    );

    /**
     * 私有构造器 —— 工具类不允许实例化。
     *
     * <p>抛异常而不是留空实现：万一有人通过反射（或以后不小心去掉 final）拿到实例，
     * 空构造器会<b>静默成功</b>，问题被藏起来；抛异常能让它立刻暴露。
     */
    private ExecutionStateMachine() {
        throw new UnsupportedOperationException("工具类不允许实例化");
    }

    /**
     * 校验状态跃迁，不合法则抛异常（<b>断言式</b> API）。
     *
     * <p>用在「真要改库之前卡一道」的场景 —— 调用方认为这里<b>应该</b>合法，
     * 不合法说明上游代码逻辑错了，就该炸。
     *
     * <p><b>注意参数校验放在查表之前</b>：宁可对 null 报 NPE，也不要对 null 报「非法跃迁」。
     * 因为「非法跃迁」会把你引去查状态机的表，而真正的问题在上游某个变量是 null —— 排查方向跑偏。
     *
     * @param from 源状态（不能为 null）
     * @param to   目标状态（不能为 null）
     * @throws NullPointerException            任一参数为 null
     * @throws IllegalStateTransitionException 该跃迁不在 {@link #ALLOWED} 表内
     */
    public static void transfer(NodeStatus from, NodeStatus to) {
        // 参数防御：顺序在查表之前，保证 null 抛出的是 NPE 而不是「非法跃迁」
        Objects.requireNonNull(from, "from不能为null");
        Objects.requireNonNull(to, "to不能为null");
        // 复用 canTransfer 而不是重写一遍判断，保证「规则只有一处」——
        // 以后改规则只改 ALLOWED 表，不用同步改两个方法的逻辑
        if (!canTransfer(from, to)) {
            throw new IllegalStateTransitionException(from, to);
        }
    }

    /**
     * 仅询问跃迁是否合法，不抛业务异常（<b>询问式</b> API）。
     *
     * <p>用在「需要先预判」的场景，比如决定要不要重试、要不要发状态变更事件。
     *
     * <p><b>与 {@link #transfer} 的区别必须保持</b>：本方法是纯查询，对 null 也说「不合法」，
     * 不抛异常。如果哪天改成内部调用 {@code transfer}，语义就退化成断言式了 ——
     * 所有用它做预判的调用方会在「本来就预期不合法」的场景下炸掉。
     *
     * @param from 源状态
     * @param to   目标状态
     * @return 合法返回 true；不合法或参数为 null 返回 false
     */
    public static boolean canTransfer(NodeStatus from, NodeStatus to) {
        // getOrDefault 兜住「表里没有这个 key」：直接 get 会拿到 null，下一行 .contains 立刻 NPE。
        // 目前 6 个状态都在表里，但这是防御性写法 —— 以后加状态忘了更新表时，
        // 行为退化成「拒绝」而不是「崩溃」。
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    /**
     * 查询某个状态下「允许转移到哪些状态」。
     *
     * <p>存在的目的：给 {@link IllegalStateTransitionException} 拼错误消息，
     * 排错时能一并看到合法选项（「允许的目标状态：[RUNNING, SKIPPED, CANCELLED]」），
     * 比只看到「不能去」有用得多。
     *
     * <p>⚠️ <b>已知行为（实测发现，反直觉）</b>：{@code allowedTargets(null)} <b>会抛 NPE</b>，
     * 不返回空集。因为 {@code ALLOWED} 由 {@code Map.of} 创建，不可变 Map 的实现
     * （{@code ImmutableCollections$MapN}）<b>连查都不允许 null 作 key</b>，
     * 直接在 {@code hashCode()} 上炸 —— 比 {@code HashMap}（允许 null key）严格得多。
     * <b>注意：这条行为无法靠 {@code getOrDefault} 的默认值兜住</b>，
     * 默认值只在「key 查不到」时生效，null key 是在查的过程中就炸了。
     * 当前调用链安全：异常类在 {@code transfer} 的 requireNonNull 之后才调它。
     *
     * @param from 源状态
     * @return 允许的目标状态集合；源状态不在表内时返回空集（决不返回 null）
     */
    public static Set<NodeStatus> allowedTargets(NodeStatus from) {
        return ALLOWED.getOrDefault(from, Set.of());
    }

}
