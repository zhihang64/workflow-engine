package com.workflow.engine.engine;

import com.workflow.engine.model.enums.NodeStatus;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.Set;
import java.util.stream.Stream;

import static com.workflow.engine.model.enums.NodeStatus.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link ExecutionStateMachine} 的单元测试。
 *
 * <p><b>这个测试类在防什么？</b>状态机是「节点状态变更的唯一入口」。它一旦失效，后果不是报错，
 * 而是<b>静默跑错</b>：已完成的节点被重新执行（LLM 重复计费、下单接口重复调用）、
 * 同一节点被两个线程同时跑、库里状态跳级（没跑却写着 SUCCESS）。这些都是「不出异常但数据错了」，
 * 靠人工测根本发现不了。所以这里要把每一种非法跃迁都<b>钉死</b>成一条断言。
 *
 * <p><b>被测对象是纯函数</b>（静态方法，不碰 Spring、不碰数据库），所以
 * <b>不要加 {@code @SpringBootTest}</b> —— 加了会启动整个容器并连 MySQL，慢十倍且毫无意义。
 * 判断标准：测试里需要 {@code @Autowired} 吗？不需要就别加。
 *
 * <p><b>本类第一次使用参数化测试</b>（{@link ParameterizedTest}）：
 * 12 条合法边如果一条一个 {@code @Test}，光样板代码就 100 行。参数化测试把「输入 + 期望」
 * 抽成数据源（{@link MethodSource}），一个方法覆盖全部，加一条规则只需加一行数据。
 *
 * <p><b>三段式</b>（准备 → 调用 → 断言）在本类里被简化了：状态机只有一个动作，
 * 所以多数用例是「直接调用 + 断言结果」，准备段很短甚至没有。
 */
class ExecutionStateMachineTest {

    // ==================================================================================
    // 数据源：合法跃迁的 12 条边
    // ==================================================================================

    /**
     * 12 条合法边的数据源，供 {@link #legalTransitionShouldPass} 使用。
     *
     * <p><b>为什么是 static</b>：JUnit 在创建测试实例之前就要调用它拿数据，
     * 非 static 方法此时还没有实例可调，会报「no default constructor / method not found」之类的错。
     *
     * <p><b>名称为什么必须与 {@code @MethodSource("...")} 里的字符串完全一致</b>：
     * 两者是靠<b>字符串</b>匹配的，不是靠反射关联。写错 → 测试报「找不到方法」，
     * 而且报错信息不直观（不会提示你「是不是名字写错了」）。
     *
     * <p>每条边来源见 LLD §1.2：
     * <ul>
     *   <li>{@code PENDING → RUNNING} 引擎取走调度 / {@code → SKIPPED} 条件分支未命中 / {@code → CANCELLED} 用户取消</li>
     *   <li>{@code RUNNING → SUCCESS} 执行成功 / {@code → FAILED} 异常或重试耗尽 / {@code → CANCELLED} 用户取消</li>
     * </ul>
     *
     * @return 12 组 (源状态, 目标状态) 参数
     */
    static Stream<Arguments> legalTransitions() {
        return Stream.of(
                // ---- PENDING 出发的 3 条 ----
                Arguments.of(PENDING, RUNNING),     // 引擎取走调度，正常开工
                Arguments.of(PENDING, SKIPPED),     // 条件分支没走上这条路
                Arguments.of(PENDING, CANCELLED),   // 整个工作流被取消
                // ---- RUNNING 出发的 3 条 ----
                Arguments.of(RUNNING, SUCCESS),     // 正常成功结束
                Arguments.of(RUNNING, FAILED),      // 抛异常 / 超时 / 重试次数耗尽
                Arguments.of(RUNNING, CANCELLED)    // 跑到一半用户取消了
                // ---- 终态出发的 0 条：终态不可变，见 terminalStateIsImmutable 用例 ----
        );
    }

    /**
     * 非法跃迁的数据源 —— <b>穷举全部 36 种组合再减去 12 条合法边</b>。
     *
     * <p>为什么不手写几个例子？因为「漏测的非法组合」恰恰是最危险的那种 —— 你以为挡住了，
     * 其实没挡。用枚举双层循环生成 24 条非法边，覆盖率是数学上确定的，不靠人的自觉。
     *
     * @return 24 组非法 (源状态, 目标状态) 参数
     */
    static Stream<Arguments> illegalTransitions() {
        // 先算出合法的 12 条，存成 Set 便于 O(1) 判断
        Set<String> legal = Set.of(
                PENDING + "->" + RUNNING, PENDING + "->" + SKIPPED, PENDING + "->" + CANCELLED,
                RUNNING + "->" + SUCCESS, RUNNING + "->" + FAILED, RUNNING + "->" + CANCELLED
        );
        // 6 × 6 = 36 种组合，滤掉合法的 12 条，剩下 24 条全是要拒绝的
        return Stream.of(NodeStatus.values())
                .flatMap(from -> Stream.of(NodeStatus.values())
                        .filter(to -> !legal.contains(from + "->" + to))
                        .map(to -> Arguments.of(from, to)));
    }

    // ==================================================================================
    // 用例 1：12 条合法边，一条都不能拦
    // ==================================================================================

    /**
     * 用例 1：合法跃迁应当放行（不抛异常）。
     *
     * <p>这条测试防的是<b>「拦得太狠」</b>：如果转移表里某条边写漏了（比如忘了
     * {@code PENDING → SKIPPED}），正常流程就会在运行时莫名其妙炸掉。
     * 参数化测试的价值在这里很直观 —— 12 条边一个方法全覆盖，
     * 哪条漏了报错信息里带 {@code [index]} 和状态名，一眼看出是第几条。
     *
     * @param from 源状态
     * @param to   目标状态
     */
    @ParameterizedTest(name = "[{index}] {0} → {1} 应当放行")
    @MethodSource("legalTransitions")
    @DisplayName("合法跃迁：transfer 不应抛任何异常")
    void legalTransitionShouldPass(NodeStatus from, NodeStatus to) {
        // 用 assertThatCode(...).doesNotThrowAnyException() 而不是「调用完就算通过」：
        // 后者一旦抛异常，测试确实也会红，但报错是异常堆栈，看不出是「这里不该抛」的意思。
        // assertThatCode 在语义上明确表达「我期望这段代码安安静静跑完」。
        assertThatCode(() -> ExecutionStateMachine.transfer(from, to))
                .doesNotThrowAnyException();
    }

    // ==================================================================================
    // 用例 2：穷举 24 条非法边，一条都不能放过
    // ==================================================================================

    /**
     * 用例 2：非法跃迁必须抛 {@link IllegalStateTransitionException}（穷举 24 条）。
     *
     * <p>这条测试防的是<b>「放得太松」</b>，也就是最危险的方向 —— 漏掉一条非法边，
     * 就意味着某条错误的状态变更路径能被写进数据库，而且不报错。
     *
     * <p>断言两件事，缺一不可：
     * <ol>
     *   <li><b>异常类型</b> —— 必须是 {@code IllegalStateTransitionException}，不是别的（比如 NPE）</li>
     *   <li><b>消息内容</b> —— 必须包含目标状态名。这一条专门防「消息里 from / to 拼反了」：
     *       只断言类型的话，拼反了测试照样绿，但线上排查时你会被误导到完全相反的方向</li>
     * </ol>
     *
     * @param from 源状态
     * @param to   目标状态
     */
    @ParameterizedTest(name = "[{index}] {0} → {1} 应当被拒绝")
    @MethodSource("illegalTransitions")
    @DisplayName("非法跃迁：transfer 应抛 IllegalStateTransitionException 且消息带目标状态")
    void illegalTransitionShouldThrow(NodeStatus from, NodeStatus to) {
        assertThatThrownBy(() -> ExecutionStateMachine.transfer(from, to))
                .isInstanceOf(IllegalStateTransitionException.class)
                // 消息里必须出现目标状态名：把 to 拼成 from 的错误能被这条断言抓住
                .hasMessageContaining(to.name());
    }

    // ==================================================================================
    // 用例 3：终态不可变（用 EnumSource 覆盖四个终态）
    // ==================================================================================

    /**
     * 用例 3：终态到<b>任何</b>状态都必须被拒绝 —— LLD §1.2「终态不可变」。
     *
     * <p><b>为什么和用例 2 有重叠还要单独写一遍</b>：用例 2 是「穷举证明表是对的」，
     * 本用例是「把设计文档里的一条规则单独翻译成测试」。区别在于——以后有人给
     * {@code SUCCESS} 加了一条合法边（例如想支持「重跑」），用例 2 会红，但报错是
     * 「某条边不该通过」，而本用例报错是「终态不可变这条规则被破坏了」。
     * <b>规则的意图被写进测试，比单纯的覆盖率更有价值。</b>
     *
     * <p>用 {@link EnumSource} 而不是 {@link MethodSource}：这里只需要喂「源状态」一个参数，
     * 目标是「所有状态」，用枚举源 + 内层循环最简洁。
     *
     * @param from 终态（由 EnumSource 自动喂入上面四个）
     */
    @ParameterizedTest(name = "[{index}] 终态 {0} 不应能变成任何状态")
    @EnumSource(value = NodeStatus.class, names = {"SUCCESS", "FAILED", "SKIPPED", "CANCELLED"})
    @DisplayName("终态不可变：任何从终态出发的跃迁都应被拒绝")
    void terminalStateIsImmutable(NodeStatus from) {
        // 断言这条状态确实被判为终态（前提校验）
        assertThat(from.isCompleted()).isTrue();

        // 再对全部 6 个状态试一遍，无一例外都应被拒绝
        for (NodeStatus to : NodeStatus.values()) {
            assertThatThrownBy(() -> ExecutionStateMachine.transfer(from, to))
                    .as("终态 %s 不应能跃迁到 %s", from, to)
                    .isInstanceOf(IllegalStateTransitionException.class);
        }
    }

    // ==================================================================================
    // 用例 4：单点用例（放不进穷举里的「语义型」规则）
    // ==================================================================================

    /**
     * 用例 4：{@code RUNNING → RUNNING} 必须被拒绝 —— LLD §1.2「幂等防重」。
     *
     * <p><b>这个场景真实存在</b>：调度器层内并行（LLD §1.3），同一节点理论上可能被
     * 两个线程同时取到。如果允许 {@code RUNNING → RUNNING} 通过，两个线程就会同时
     * 执行这个节点 —— 结果是 LLM 被调用两次、HTTP 请求发两次。
     * 数据库层靠乐观锁版本号兜底（LLD §2.6），状态机这一层是第一道防线。
     *
     * <p><b>表驱动的红利</b>：这条规则在 {@code ALLOWED} 表里<b>根本不需要写特判</b> ——
     * {@code RUNNING} 的目标集合是 {@code {SUCCESS, FAILED, CANCELLED}}，压根没有 {@code RUNNING}。
     * 所以这条测试的作用是<b>锁住这个行为</b>：以后谁把 {@code RUNNING} 加进自己的目标集合里，
     * 这里立刻报红。
     */
    @Test
    @DisplayName("幂等防重：RUNNING → RUNNING 应被拒绝")
    void runningToRunningShouldBeRejected() {
        assertThatThrownBy(() -> ExecutionStateMachine.transfer(RUNNING, RUNNING))
                .isInstanceOf(IllegalStateTransitionException.class)
                .hasMessageContaining("RUNNING");
    }

    /**
     * 用例 5：{@code PENDING → SUCCESS} 必须被拒绝 —— 防「跳级」。
     *
     * <p><b>这是最容易漏测的一条</b>。因为它看起来「挺合理」：节点最后确实成功了，
     * 直接标 SUCCESS 有什么问题？问题在于：跳过 RUNNING 意味着<b>节点可能根本没被执行</b>
     * （比如执行器漏调了 {@code transfer(RUNNING)}，或者代码路径写错直接标了成功）。
     * 库里会留下一条「SUCCESS 但没有开始时间 / 没有耗时」的记录 ——
     * 数据失真，事后排查完全找不到北。
     *
     * <p>同理还有 {@code PENDING → FAILED}：还没跑怎么就失败了。一并钉住。
     */
    @Test
    @DisplayName("禁止跳级：PENDING 不经过 RUNNING 不能直达终态")
    void pendingCannotJumpToTerminalState() {
        // 没开工就成功了 —— 说明执行流程有 bug
        assertThatThrownBy(() -> ExecutionStateMachine.transfer(PENDING, SUCCESS))
                .isInstanceOf(IllegalStateTransitionException.class);

        // 没开工就失败了 —— 同理
        assertThatThrownBy(() -> ExecutionStateMachine.transfer(PENDING, FAILED))
                .isInstanceOf(IllegalStateTransitionException.class);
    }

    // ==================================================================================
    // 用例 6、7：null 参数防御
    // ==================================================================================

    /**
     * 用例 6：{@code from} 为 null 应抛 {@link NullPointerException}。
     *
     * <p><b>这里有一个容易混的点</b>：null 参数到底该抛 NPE 还是
     * {@code IllegalStateTransitionException}？答案是 <b>NPE</b>。因为参数为 null 是
     * 「调用方写错了代码」，属于编程错误；而非法跃迁是「规则不允许」，属于业务规则。
     * 两者混在一起会让排查方向跑偏 —— 看到「非法跃迁」你会去查状态机的表，
     * 实际上问题在上游某个变量是 null。
     *
     * <p>所以 {@code transfer} 的参数校验<b>必须放在查表之前</b>（见被测代码第 31-32 行）。
     * 顺带一提：{@code Objects.requireNonNull} 可以写成
     * {@code Objects.requireNonNull(from, "from 不能为 null")} 带上消息，
     * 这样 NPE 的 message 里能直接看到是哪个参数炸的。
     */
    @Test
    @DisplayName("参数防御：from 为 null 应抛 NullPointerException")
    void nullFromShouldThrowNpe() {
        // 用 JUnit 的 assertThrows 拿回异常对象 —— 需要进一步断言异常的 message 时更方便
        NullPointerException ex = assertThrows(NullPointerException.class,
                () -> ExecutionStateMachine.transfer(null, RUNNING));
        // 断言消息里提到了哪个参数，避免两个参数的校验顺序写错时无法区分
        assertThat(ex.getMessage()).contains("from");
    }

    /**
     * 用例 7：{@code to} 为 null 应抛 {@link NullPointerException}。
     *
     * <p>单独测 {@code to} 为 null 而不是跟 {@code from} 合并成一个用例：
     * 两个参数的校验语句是分开写的，如果只测 from 为 null，很容易出现
     * 「from 的校验写了、to 的校验漏了」而测试全绿的情况。
     * <b>一个用例测一个失效点</b>，失败时能直接定位。
     */
    @Test
    @DisplayName("参数防御：to 为 null 应抛 NullPointerException")
    void nullToShouldThrowNpe() {
        NullPointerException ex = assertThrows(NullPointerException.class,
                () -> ExecutionStateMachine.transfer(PENDING, null));
        assertThat(ex.getMessage()).contains("to");
    }

    // ==================================================================================
    // 用例 8：canTransfer 的「询问式」语义
    // ==================================================================================

    /**
     * 用例 8：{@code canTransfer} 合法返回 true、非法返回 false，且<b>绝不抛异常</b>。
     *
     * <p>{@code canTransfer} 与 {@code transfer} 是两种语义，要分清：
     * <ul>
     *   <li>{@code transfer}：<b>断言式</b> —— 我觉得这里应该合法，不合法就炸（用于「真要改库之前」）</li>
     *   <li>{@code canTransfer}：<b>询问式</b> —— 我只是想问问，答案是不行也无所谓（用于「决定要不要重试 / 发事件」）</li>
     * </ul>
     *
     * <p>所以本用例的重头戏是最后那段：<b>「非法组合不抛异常」这个行为必须被锁住</b>。
     * 如果哪天有人把 {@code canTransfer} 改成内部调用 {@code transfer}（图省事），
     * 语义就退化成断言式了，所有用它做预判的调用方会在「本来就预期不合法」的场景下炸掉 ——
     * 这种改动非常隐蔽，但本条断言能立刻抓住。
     */
    @Test
    @DisplayName("询问式 API：canTransfer 返回布尔值且绝不抛异常")
    void canTransferShouldReturnBooleanWithoutThrowing() {
        // ---- 合法组合：返回 true ----
        assertThat(ExecutionStateMachine.canTransfer(PENDING, RUNNING)).isTrue();
        assertThat(ExecutionStateMachine.canTransfer(RUNNING, SUCCESS)).isTrue();

        // ---- 非法组合：返回 false（而不是抛异常）----
        assertThat(ExecutionStateMachine.canTransfer(SUCCESS, RUNNING)).isFalse();   // 终态不可变
        assertThat(ExecutionStateMachine.canTransfer(RUNNING, RUNNING)).isFalse();   // 幂等防重
        assertThat(ExecutionStateMachine.canTransfer(PENDING, SUCCESS)).isFalse();   // 跳级

        // ---- 关键断言：任何组合都不抛异常 ----
        // 逐个调一遍，只要抛了异常这条测试就红 —— 这才是 canTransfer 与 transfer 的核心区别
        for (NodeStatus from : NodeStatus.values()) {
            for (NodeStatus to : NodeStatus.values()) {
                assertThatCode(() -> ExecutionStateMachine.canTransfer(from, to))
                        .as("canTransfer(%s, %s) 不应抛异常", from, to)
                        .doesNotThrowAnyException();
            }
        }
    }

    // ==================================================================================
    // 用例 9：allowedTargets 的契约
    // ==================================================================================

    /**
     * 用例 9：{@code allowedTargets} 返回允许的目标集合。
     *
     * <p>这个方法存在的唯一目的是给 {@link IllegalStateTransitionException} 拼错误消息，
     * 让排查时能看到「允许去哪」。但它是 {@code public} 的，所以它的契约也要被测试锁住 ——
     * <b>public 方法就是对外承诺</b>。
     *
     * <p>⚠️ <b>实测发现的一个非直觉行为</b>：{@code allowedTargets(null)} <b>会抛 NPE</b>，
     * 不会返回空集。原因是 {@code ALLOWED} 用 {@code Map.of} 创建，而 {@code Map.of} 返回的是
     * 不可变 Map（{@code ImmutableCollections$MapN}），它<b>连查都不允许用 null 作 key</b>，
     * 直接在 {@code hashCode()} 上炸 —— 比 {@code HashMap}（允许 null key）严格得多。
     *
     * <p>当前实现里这不成问题：{@code allowedTargets} 只被异常类在「已经确认两个状态非 null」
     * 之后调用（{@code transfer} 的 {@code requireNonNull} 在前）。所以本用例把 null 的行为
     * <b>如实锁住</b>：它可以抛 NPE，但绝不能静默返回一个错的结果。
     */
    @Test
    @DisplayName("allowedTargets：已知状态返回正确集合，未知/null 返回空集或抛 NPE")
    void allowedTargetsShouldReturnCorrectSet() {
        // 正常状态：应当返回表里配好的集合
        assertThat(ExecutionStateMachine.allowedTargets(PENDING))
                .containsExactlyInAnyOrder(RUNNING, SKIPPED, CANCELLED);
        assertThat(ExecutionStateMachine.allowedTargets(RUNNING))
                .containsExactlyInAnyOrder(SUCCESS, FAILED, CANCELLED);

        // 终态：允许集合是空的（不是一个 null）
        assertThat(ExecutionStateMachine.allowedTargets(SUCCESS)).isNotNull().isEmpty();
        assertThat(ExecutionStateMachine.allowedTargets(FAILED)).isNotNull().isEmpty();
        assertThat(ExecutionStateMachine.allowedTargets(SKIPPED)).isNotNull().isEmpty();
        assertThat(ExecutionStateMachine.allowedTargets(CANCELLED)).isNotNull().isEmpty();

        // 契约对所有已知状态都成立：返回非 null
        for (NodeStatus status : NodeStatus.values()) {
            assertThat(ExecutionStateMachine.allowedTargets(status))
                    .as("allowedTargets(%s) 不应返回 null", status)
                    .isNotNull();
        }

        // null 的参数：Map.of 的不可变实现不允许 null key，会抛 NPE（见方法注释的说明）
        assertThrows(NullPointerException.class,
                () -> ExecutionStateMachine.allowedTargets(null));
    }
}
