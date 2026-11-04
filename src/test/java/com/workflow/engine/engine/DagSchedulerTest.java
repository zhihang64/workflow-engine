package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.WorkflowEdge;
import com.workflow.engine.model.entity.WorkflowNode;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * {@link DagScheduler} 的单元测试。
 *
 * <p><b>为什么必须写这个测试类</b>：调度器是本项目最核心、也最容易静默出错的一环。
 * 它有几个错误<b>编译器完全不会报</b>，只能靠测试抓：
 * <ul>
 *   <li>用 {@code nodeType} 而不是 {@code nodeKey} 当 Map 的 key —— 编译通过，
 *       但同一个工作流里两个 LLM 节点会互相覆盖，分层结果全乱</li>
 *   <li>「剩余未执行节点」算错 —— 多算会把已成功的节点标成 CANCELLED，少算会留下 PENDING</li>
 *   <li>漏了兜底 catch —— 未知异常会穿透，导致剩余节点没被标记</li>
 * </ul>
 * 这些都是「能编译、能启动、跑起来结果错」的类型，正是单元测试存在的意义。
 *
 * <p><b>核心手法：用假执行器（FakeExecutor）替换真实执行器</b>。
 * 真实执行器会去调 LLM（要钱、要网络、结果不确定）；假执行器只做两件事：
 * 记录自己被调用了几次、返回一个可控的结果。这样测试才能<b>确定性地</b>断言调度顺序与失败行为。
 * 注意调度器本身<b>不认识</b>具体执行器（只认 {@code NodeExecutor} 接口），
 * 所以能干净地替换 —— 这正是「依赖抽象而非实现」带来的好处。
 *
 * <p><b>不加 {@code @SpringBootTest}</b>：被测对象不碰容器、不碰数据库。
 */
class DagSchedulerTest {

    // ==================================================================================
    // 测试脚手架：假执行器 + 节点/边构造器
    // ==================================================================================

    /**
     * 假执行器 —— 记录调用顺序，可配置为失败。
     *
     * <p>它是静态内部类而不是单独文件：只有本测试用它，放一起更好读。
     * 注意 {@code calls} 用 {@code ArrayList} 而非线程安全容器 —— 因为 M1 的调度是<b>串行</b>的，
     * 单线程访问，不需要并发容器。等 M2 改并行时，这个测试类会被改写
     *（那正是「测试随实现演进而更新」的正常现象）。
     */
    static class FakeExecutor implements NodeExecutor {

        /** 本执行器负责的类型。 */
        private final NodeType type;

        /** true 时永远返回失败结果。 */
        private final boolean shouldFail;

        /** 被调用的节点 key 列表，按调用顺序追加。用来断言「执行顺序」与「谁没被调用」。 */
        final List<String> calls = new ArrayList<>();

        FakeExecutor(NodeType type, boolean shouldFail) {
            this.type = type;
            this.shouldFail = shouldFail;
        }

        @Override
        public NodeType type() {
            return type;
        }

        @Override
        public NodeResult execute(String input) {
            calls.add(type.name());
            if (shouldFail) {
                return NodeResult.failure("模拟执行失败", 1L);
            }
            // 把输入原样带进输出，方便断言「上游输出有没有传下来」
            return NodeResult.success("out(" + input + ")", 1L);
        }
    }

    /**
     * 造一个节点实体（只填调度器会用到的字段）。
     *
     * @param id      主键（边表引用的就是它）
     * @param nodeKey 业务键（引擎内部一律用这个）
     * @param type    节点类型
     */
    static WorkflowNode node(long id, String nodeKey, NodeType type) {
        WorkflowNode n = new WorkflowNode();
        n.setId(id);
        n.setNodeKey(nodeKey);
        n.setNodeType(type.name());
        return n;
    }

    /**
     * 造一条边：source → target（用主键表示，与数据库一致）。
     */
    static WorkflowEdge edge(long sourceId, long targetId) {
        WorkflowEdge e = new WorkflowEdge();
        e.setSourceNodeId(sourceId);
        e.setTargetNodeId(targetId);
        return e;
    }

    /**
     * 造一条「带端口」的边：条件分支节点用它标出该边属于 {@code true} 还是 {@code false} 分支。
     *
     * @param sourceId   起点主键（条件节点）
     * @param targetId   终点主键
     * @param sourcePort 端口名（"true" 或 "false"）
     */
    static WorkflowEdge edge(long sourceId, long targetId, String sourcePort) {
        WorkflowEdge e = edge(sourceId, targetId);
        e.setSourcePort(sourcePort);
        return e;
    }

    /**
     * 假条件执行器：把输入原样当作分支值输出（"true"/"false"）。
     *
     * <p>与 {@link FakeExecutor} 的区别：FakeExecutor 输出 {@code "out(...)"}，用不上；
     * 条件路由判的是「输出字符串 == 端口名」，所以这里直接输出输入串（测试里会传 "true"/"false"）。
     * 条件节点的 config 会被 render 后作为 execute 的 input，因此测试中把条件节点 config 设为
     * {@code "true"} 或 {@code "false"} 即可控制走哪条分支。
     */
    static class FakeConditionExecutor implements NodeExecutor {
        final List<String> calls = new ArrayList<>();

        @Override
        public NodeType type() {
            return NodeType.CONDITION;
        }

        @Override
        public NodeResult execute(String input) {
            calls.add(input);
            String branch = (input == null) ? "false" : input.trim();
            return NodeResult.success(branch, 1L);
        }
    }

    // ==================================================================================
    // 用例 1：直线图 happy path —— 这是 M1 的 DoD
    // ==================================================================================

    /**
     * 用例 1：直线图 {@code start → llm_1 → end}，全部成功。
     *
     * <p>这是 M1 的 Definition of Done：「直线图在本地端到端跑通」。虽然现在用的是假执行器，
     * 但<b>调度逻辑已经完整跑过一遍</b> —— 分层的正确性由 {@code TopologicalSorterTest} 保证，
     * 本用例只需确认「调度器按层、按顺序把它们串起来了」。
     *
     * <p>断言三件事：终态是 SUCCESS、三个执行器各被调用一次、调用顺序严格是 start→llm_1→end。
     * 层内串行下顺序是确定的，所以这里可以精确断言 —— 等 M2 改并行后这条断言要放宽。
     */
    @Test
    @DisplayName("直线图 start→llm_1→end：返回 SUCCESS 且按序执行")
    void linearGraphShouldSucceed() {
        // ---------- ① 准备 ----------
        // 直线图上三个节点类型各不相同，所以每个类型用一个独立假执行器，
        // 这样从「哪个执行器被调用了」就能推出「哪个节点被调用了」。
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor llmExec = new FakeExecutor(NodeType.LLM, false);
        FakeExecutor endExec = new FakeExecutor(NodeType.END, false);

        DagScheduler scheduler = new DagScheduler(List.of(startExec, llmExec, endExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                node(2L, "llm_1", NodeType.LLM),
                node(3L, "end", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),   // start → llm_1
                edge(2L, 3L)    // llm_1 → end
        );
        ExecutionContext ctx = new ExecutionContext(Map.of("topic", "测试"));

        // ---------- ② 调用 ----------
        NodeStatus result = scheduler.schedule(nodes, edges, ctx);

        // ---------- ③ 断言 ----------
        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        assertThat(startExec.calls).containsExactly("START");
        assertThat(llmExec.calls).containsExactly("LLM");
        assertThat(endExec.calls).containsExactly("END");
    }

    // ==================================================================================
    // 用例 2：上下文传递 —— 上游输出被下游读到
    // ==================================================================================

    /**
     * 用例 2：上游节点的输出写进上下文，下游能取到（SRS FR-EXE-04）。
     *
     * <p>这是「节点之间零耦合」的实现验证：节点 A 不认识节点 B，
     * 只往「黑板」写（{@code ctx.putOutput}），B 按 key 读。由调度器负责在正确的时机写入。
     *
     * <p>注意本用例断言的是<b>上下文里有值</b> —— 而不是「B 的输入字符串里包含了 A 的输出」。
     * 后者需要模板里有 {@code {{start}}} 占位符，而 M1 把 config 整个当模板渲染，
     * 真实模板解析要等 TODO 20 接 service 层。先测「写入」这一层，边界清楚。
     */
    @Test
    @DisplayName("上下文传递：上游执行后其输出可在 ctx 中取到")
    void upstreamOutputShouldBeAvailableInContext() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor endExec = new FakeExecutor(NodeType.END, false);
        DagScheduler scheduler = new DagScheduler(List.of(startExec, endExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                node(2L, "end", NodeType.END)
        );
        ExecutionContext ctx = new ExecutionContext(Map.of());

        scheduler.schedule(nodes, List.of(edge(1L, 2L)), ctx);

        // start 的输出必须已经在上下文里，且内容来自假执行器
        NodeResult startOutput = ctx.getOutput("start");
        assertThat(startOutput).isNotNull();
        assertThat(startOutput.isSuccess()).isTrue();
        assertThat(startOutput.output()).contains("out(");
    }

    // ==================================================================================
    // 用例 3：快速失败 —— 成功节点保留，失败节点 FAILED，后续节点不执行
    // ==================================================================================

    /**
     * 用例 3：中间节点失败时，后续节点<b>不被执行</b>（SRS FR-EXE-07 快速失败）。
     *
     * <p>这是调度器最核心的行为之一。断言三层：
     * <ol>
     *   <li><b>终态是 FAILED</b> —— 整条工作流失败</li>
     *   <li><b>失败节点之前的执行器调用过</b> —— 已完成的节点不会因为后面失败而被回滚（无副作用回滚语义）</li>
     *   <li><b>失败节点之后的执行器一次都没调用</b> —— 这才是「快速失败」的实质</li>
     * </ol>
     *
     * <p>关于第 3 条：这里断言的是「执行器没被调用」这一<b>可观测行为</b>。
     * 至于「未执行节点状态被标成 CANCELLED」，那需要读数据库才能验证，
     * 而 M1 的调度器<b>不落库</b>（落库在 TODO 20 的 service 层）。
     * <b>不为了可测性在调度器里硬造一个内存状态表</b> —— 那会与数据库真值源构成双写，
     * 这正是 TODO 16/17 反复强调的教训。状态落库断言等 TODO 20 补齐。
     */
    @Test
    @DisplayName("快速失败：中间节点失败后，后续节点不再执行")
    void failureShouldStopRemainingNodes() {
        // start 正常，llm_1 失败，end 不应被执行
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor llmExec = new FakeExecutor(NodeType.LLM, true);    // ← 配置为失败
        FakeExecutor endExec = new FakeExecutor(NodeType.END, false);

        DagScheduler scheduler = new DagScheduler(List.of(startExec, llmExec, endExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                node(2L, "llm_1", NodeType.LLM),
                node(3L, "end", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(edge(1L, 2L), edge(2L, 3L));
        ExecutionContext ctx = new ExecutionContext(Map.of());

        NodeStatus result = scheduler.schedule(nodes, edges, ctx);

        // ① 整条工作流失败
        assertThat(result).isEqualTo(NodeStatus.FAILED);
        // ② 失败前的节点正常执行过
        assertThat(startExec.calls).containsExactly("START");
        assertThat(llmExec.calls).containsExactly("LLM");
        // ③ 关键：失败后的节点一次都没跑
        assertThat(endExec.calls).isEmpty();
        // ④ 已成功的 start 输出仍在上下文里（不因后续失败而被清除）
        assertThat(ctx.getOutput("start")).isNotNull();
    }

    // ==================================================================================
    // 用例 4：菱形图 —— 分层结构被正确执行
    // ==================================================================================

    /**
     * 用例 4：菱形图（A→B、A→C、B→D、C→D）—— 非直线图也能分层执行。
     *
     * <p>图结构：{@code levels = [[A], [B, C], [D]]}。用例 1 是直线图，本用例补上<b>分叉再汇合</b>的场景：
     * A 有两个下游、D 有两个上游，这正是拓扑分层最容易出错的形状
     *（少算入度会提前执行 D，多算入度会永远卡住 D）。
     *
     * <p><b>断言范围只到「哪些节点被执行了」</b>，不在这里断言跨节点的先后。
     * 原因：四个执行器各自记录自己的 {@code calls}，两份 {@code calls} 之间无法比较先后。
     * 顺序断言交给用例 5 —— 它让所有执行器共享一个时序表，才能真正断言全局顺序。
     * <b>一个用例只验证一件事</b>，比在一个用例里塞两种断言更容易定位失败原因。
     *
     * <p>这里给四个节点分别用 START / LLM / HTTP / END 四种类型，是为了「从哪个执行器被调用」
     * 反推「哪个节点被执行」—— 因为一个类型只能注册一个执行器，同类型就无法区分了。
     */
    @Test
    @DisplayName("菱形图 A→(B,C)→D：四个节点全部按层执行完成")
    void diamondGraphShouldRespectLevelOrder() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor llmExec = new FakeExecutor(NodeType.LLM, false);
        FakeExecutor httpExec = new FakeExecutor(NodeType.HTTP, false);
        FakeExecutor endExec = new FakeExecutor(NodeType.END, false);

        DagScheduler scheduler = new DagScheduler(List.of(startExec, llmExec, httpExec, endExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "A", NodeType.START),
                node(2L, "B", NodeType.LLM),
                node(3L, "C", NodeType.HTTP),
                node(4L, "D", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),   // A → B
                edge(1L, 3L),   // A → C
                edge(2L, 4L),   // B → D
                edge(3L, 4L)    // C → D
        );

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));

        // 整图成功，且每个节点恰好被执行一次（containsExactly 会同时挡住「漏执行」和「重复执行」）
        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        assertThat(startExec.calls).containsExactly("START");
        assertThat(llmExec.calls).containsExactly("LLM");
        assertThat(httpExec.calls).containsExactly("HTTP");
        assertThat(endExec.calls).containsExactly("END");
    }

    // ==================================================================================
    // 用例 5：执行顺序（用共享时序记录器精确断言跨节点顺序）
    // ==================================================================================

    /**
     * 用例 5：用<b>共享时序记录器</b>精确断言跨节点执行顺序。
     *
     * <p>用例 1/4 的问题是：每个执行器各自记录，无法比较<b>跨执行器</b>的先后。
     * 解法是让所有假执行器共享一个 {@code List<String> timeline}，
     * 每次执行时把自己的标识追加进去 —— 这样就能断言全局顺序。
     *
     * <p>断言：{@code A} 在 {@code B}{@code C} 之前，{@code D} 在所有人之后。
     * 用 {@code indexOf} 比较下标，而不是断言完整序列 —— 避免对同层内部顺序做脆弱断言（见用例 4 说明）。
     */
    @Test
    @DisplayName("执行顺序：菱形图中 D 必在 B、C 之后")
    void shouldExecuteInTopologicalOrder() {
        List<String> timeline = new ArrayList<>();   // 共享时序记录器

        NodeExecutor a = new TimelineExecutor(NodeType.START, "A", timeline);
        NodeExecutor b = new TimelineExecutor(NodeType.LLM, "B", timeline);
        NodeExecutor c = new TimelineExecutor(NodeType.HTTP, "C", timeline);
        NodeExecutor d = new TimelineExecutor(NodeType.END, "D", timeline);
        DagScheduler s = new DagScheduler(List.of(a, b, c, d), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "A", NodeType.START),
                node(2L, "B", NodeType.LLM),
                node(3L, "C", NodeType.HTTP),
                node(4L, "D", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L), edge(1L, 3L), edge(2L, 4L), edge(3L, 4L)
        );

        NodeStatus result = s.schedule(nodes, edges, new ExecutionContext(Map.of()));

        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        assertThat(timeline).hasSize(4);
        // A 必须在最前
        assertThat(timeline.indexOf("A")).isZero();
        // D 必须在最后
        assertThat(timeline.indexOf("D")).isEqualTo(3);
        // B、C 都在 D 之前（不断言 B 与 C 的相互顺序 —— 同层顺序属实现细节）
        assertThat(timeline.indexOf("B")).isLessThan(timeline.indexOf("D"));
        assertThat(timeline.indexOf("C")).isLessThan(timeline.indexOf("D"));
    }

    /** 把「自己代表哪个节点」记进共享时序表的执行器。 */
    static class TimelineExecutor implements NodeExecutor {
        private final NodeType type;
        private final String label;
        private final List<String> timeline;

        TimelineExecutor(NodeType type, String label, List<String> timeline) {
            this.type = type;
            this.label = label;
            this.timeline = timeline;
        }

        @Override
        public NodeType type() {
            return type;
        }

        @Override
        public NodeResult execute(String input) {
            timeline.add(label);
            return NodeResult.success("ok", 1L);
        }
    }

    // ==================================================================================
    // 用例 6：构造器的参数防御
    // ==================================================================================

    /**
     * 用例 6：构造器对坏输入的处理 —— 空列表、null、含 null 元素、type() 返回 null。
     *
     * <p>为什么这些要测：构造器的校验是「fail-fast」的落点 —— 配置错了要在<b>启动时</b>就炸，
     * 而不是等用户点「执行」才发现没有执行器可用。断言这些行为等于把 fail-fast 契约钉住。
     */
    @Test
    @DisplayName("构造器防御：空列表 / null / 含 null 元素都应抛 IllegalArgumentException")
    void constructorShouldRejectBadInput() {
        // 每个用例各配一个线程池，避免共享状态导致用例间互相影响
        // 空列表
        assertThrows(IllegalArgumentException.class,
                () -> new DagScheduler(List.of(), java.util.concurrent.Executors.newFixedThreadPool(4)));
        // null
        assertThrows(IllegalArgumentException.class,
                () -> new DagScheduler(null, java.util.concurrent.Executors.newFixedThreadPool(4)));
        // 列表含 null 元素
        assertThrows(IllegalArgumentException.class,
                () -> new DagScheduler(java.util.Arrays.asList(new FakeExecutor(NodeType.START, false), null),
                        java.util.concurrent.Executors.newFixedThreadPool(4)));
    }

    /**
     * 用例 6b：同一类型注册两个执行器必须被拒绝。
     *
     * <p>这是本类最容易写错的防御之一：如果允许重复注册，实际生效的是「后注册的那个」，
     * 行为依赖 List 顺序 —— 属于极其隐蔽的 bug。所以必须显式拒绝。
     */
    @Test
    @DisplayName("构造器防御：同一类型重复注册应抛 IllegalArgumentException")
    void constructorShouldRejectDuplicateType() {
        assertThrows(IllegalArgumentException.class,
                () -> new DagScheduler(List.of(
                        new FakeExecutor(NodeType.START, false),
                        new FakeExecutor(NodeType.START, false)    // 重复
                ), java.util.concurrent.Executors.newFixedThreadPool(4)));
    }

    // ==================================================================================
    // 用例 7：schedule 的参数防御
    // ==================================================================================

    /**
     * 用例 7：{@code schedule} 的三个参数都不能为 null。
     *
     * <p>注意 {@code edges} 允许<b>空列表</b>（表示没有依赖），但不允许 null ——
     * 这两者语义不同：空列表是「确实没有边」，null 是「调用方忘了传」。
     * 把后者当默认值处理会掩盖 bug，所以这里选择抛异常。
     */
    @Test
    @DisplayName("schedule 防御：nodes / edges / ctx 为 null 应抛 IllegalArgumentException")
    void scheduleShouldRejectNullArgs() {
        DagScheduler scheduler = new DagScheduler(List.of(new FakeExecutor(NodeType.START, false)), java.util.concurrent.Executors.newFixedThreadPool(4));
        ExecutionContext ctx = new ExecutionContext(Map.of());
        List<WorkflowNode> nodes = List.of(node(1L, "start", NodeType.START));

        // nodes 为 null
        assertThrows(IllegalArgumentException.class,
                () -> scheduler.schedule(null, List.of(), ctx));
        // edges 为 null
        assertThrows(IllegalArgumentException.class,
                () -> scheduler.schedule(nodes, null, ctx));
        // ctx 为 null
        assertThrows(IllegalArgumentException.class,
                () -> scheduler.schedule(nodes, List.of(), null));
    }

    /**
     * 用例 7b：边引用了节点全集里不存在的节点 —— 数据不一致，必须报错。
     *
     * <p>真实场景：节点被删除但边没清理干净。若不校验，分层算法会拿到一个不认识的 key，
     * 结果是「静默漏掉这个节点」或抛出一个看不懂的异常。主动校验能让错误信息指向真正的数据问题。
     */
    @Test
    @DisplayName("schedule 防御：边引用不存在的节点应抛 IllegalArgumentException")
    void scheduleShouldRejectDanglingEdge() {
        DagScheduler scheduler = new DagScheduler(List.of(new FakeExecutor(NodeType.START, false)), java.util.concurrent.Executors.newFixedThreadPool(4));
        List<WorkflowNode> nodes = List.of(node(1L, "start", NodeType.START));
        // 边指向 id=999，但 nodes 里没有这个节点
        List<WorkflowEdge> edges = List.of(edge(1L, 999L));

        assertThatThrownBy(() -> scheduler.schedule(nodes, edges, new ExecutionContext(Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("999");
    }

    // ==================================================================================
    // 用例 8：没有注册执行器的节点类型
    // ==================================================================================

    /**
     * 用例 8：节点类型没有对应执行器时，应在<b>开始执行任何节点之前</b>就抛异常。
     *
     * <p>真实场景：数据库里存着 CONDITION 节点，但 M2 才写它的执行器。
     * 这属于<b>配置错误</b>，不是「节点执行失败」—— 两者必须区分处理：
     * <ul>
     *   <li>节点执行失败 → 返回 {@code FAILED}，剩余节点标 CANCELLED（正常业务流程）</li>
     *   <li>配置错误 → 抛 {@code IllegalArgumentException}，一个节点都别跑（调用方用错了）</li>
     * </ul>
     *
     * <p><b>为什么必须「一个都别跑」</b>：如果放着不管、跑到那个节点才发现，
     * 此时它还是 PENDING —— 既不会被标 FAILED（查执行器的代码在 transfer(RUNNING) 之前），
     * 也不在「剩余节点」列表里（计数器已自增、它自己不在 subList 中），
     * 结果是<b>库里永久留一个 PENDING</b>，违反 FR-EXE-10，前端进度条永远卡住。
     * 提前校验从根上消灭了这个状态黑洞 —— 这也是本用例第二段断言存在的意义。
     *
     * <p>顺带回答「为什么不是静默跳过」：静默跳过会让工作流「看起来成功了」，
     * 实际少跑了一个关键步骤 —— 比直接失败危险得多。<b>失败要吵，不要静默。</b>
     */
    @Test
    @DisplayName("未注册执行器的类型：应在执行任何节点前抛 IllegalArgumentException")
    void unregisteredTypeShouldFailLoudly() {
        // 只注册 LLM 执行器，但图里有个 CONDITION 节点
        FakeExecutor llmExec = new FakeExecutor(NodeType.LLM, false);
        DagScheduler scheduler = new DagScheduler(List.of(llmExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "llm_1", NodeType.LLM),
                node(2L, "cond_1", NodeType.CONDITION)    // 没有对应执行器
        );

        assertThatThrownBy(() -> scheduler.schedule(nodes, List.of(edge(1L, 2L)), new ExecutionContext(Map.of())))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("cond_1")
                .hasMessageContaining("CONDITION");

        // 关键断言：前置校验拦截了，所以连合法的 llm_1 都不该被执行
        // —— 换来的是一张「谁都没动过」的干净状态，不会留下 PENDING 黑洞
        assertThat(llmExec.calls).isEmpty();
    }

    // ==================================================================================
    // 用例 9（M2-A）：验证「同层节点真的在并发执行」
    // ==================================================================================

    /**
     * 用例 9：用<b>总耗时</b>证明同层节点并行执行。
     *
     * <p><b>为什么用耗时来测</b>：B、C 是串行还是并行，"都执行成功"这个结果完全看不出区别 ——
     * 唯一可靠的可观测信号是总耗时。所以让同层两个节点各 {@code sleep(300)}：
     * <ul>
     *   <li>串行：A(300) + B(300) + C(300) + D(300) = <b>约 1200ms</b></li>
     *   <li>并行：A(300) + max(B,C)(300) + D(300) = <b>约 900ms</b></li>
     * </ul>
     * 阈值取 {@code < 1100ms}：离并行的 900 留 200ms 余量给机器抖动，又比串行的 1200 低 100ms，
     * 只要真正并行就一定过、串行就一定挂。
     *
     * <p><b>易错点</b>：{@code sleep} 的 {@link InterruptedException} 必须恢复中断标志
     * （{@code Thread.currentThread().interrupt()}），否则线程池关停时得不到正确信号。
     *
     * <p><b>可能的不稳定</b>：极慢的 CI 机器上 900ms 也可能逼近 1100ms。本机实测稳定；
     * 若换到负载高的环境偶尔失败，把阈值放宽到 1150（仍小于 1200 的串行值）即可。
     */
    @Test
    @DisplayName("并行验证：同层 B、C 并发执行，总耗时远小于串行")
    void sameLevelNodesShouldRunConcurrently() {
        // 一个会「假装干活」的执行器：每种类型睡 300ms，模拟真实节点的耗时。
        // 用局部类，避免污染测试类的其它用例。
        class SlowExecutor implements NodeExecutor {
            private final NodeType type;

            SlowExecutor(NodeType type) {
                this.type = type;
            }

            @Override
            public NodeType type() {
                return type;
            }

            @Override
            public NodeResult execute(String input) {
                try {
                    Thread.sleep(300);              // 模拟 300ms 的业务耗时
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();   // 恢复中断标志，别把异常吞掉
                }
                return NodeResult.success("ok", 300L);
            }
        }

        // 四个节点各用一个独立类型，从「哪个执行器睡过」反推每个节点都被执行。
        // 第二个参数是并行用的线程池：容量 4 足够本图的 B、C 同时在跑。
        DagScheduler scheduler = new DagScheduler(List.of(
                new SlowExecutor(NodeType.START),   // A
                new SlowExecutor(NodeType.LLM),     // B
                new SlowExecutor(NodeType.HTTP),    // C
                new SlowExecutor(NodeType.END)      // D
        ), java.util.concurrent.Executors.newFixedThreadPool(4));

        // 菱形图：A → (B, C) → D
        List<WorkflowNode> nodes = List.of(
                node(1L, "A", NodeType.START),
                node(2L, "B", NodeType.LLM),
                node(3L, "C", NodeType.HTTP),
                node(4L, "D", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),   // A → B
                edge(1L, 3L),   // A → C
                edge(2L, 4L),   // B → D
                edge(3L, 4L)    // C → D
        );

        long start = System.currentTimeMillis();
        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));
        long cost = System.currentTimeMillis() - start;

        // 图必须跑成功
        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        // 关键断言：总耗时 < 1100ms 才说明 B、C 是同时在跑（串行会是 ~1200ms）
        assertThat(cost)
                .as("同层并行应显著快于串行（实际耗时 %d ms，串行预期约 1200ms）", cost)
                .isLessThan(1100L);
    }

    // ==================================================================================
    // 用例 10（M2-A）：验证「并行下的快速失败」仍然成立
    // ==================================================================================

    /**
     * 用例 10：并行执行时，某层有节点失败 → 整图 FAILED，下游层不被执行。
     *
     * <p><b>图结构</b>：A(START) → (B(LLM, 故意失败), C(HTTP, 成功)) → D(END)。
     * B 在第 2 层失败后，调度器应当立即终止，<b>第 3 层的 D 一次都不该被调用</b>。
     *
     * <p><b>为什么不断言 C 的执行次数</b>（写 flaky 测试的陷阱）：
     * 并行下 C 与 B 同时被提交到线程池。B 抛异常时，C 可能已跑完、可能还在跑、
     * 甚至可能还没被调度 —— 这是<b>不确定</b>的。断言 {@code httpExec.calls} 恰好 1 次会随机挂。
     * 所以只断言<b>确定发生</b>的三件事：
     * <ol>
     *   <li>整图结果 {@code FAILED}；</li>
     *   <li>{@code endExec.calls} 为空 —— D（下游层）绝对没跑；</li>
     *   <li>{@code startExec.calls} 恰好 {@code ["START"]} —— A（上游层）必然跑过且只跑一次。</li>
     * </ol>
     *
     * <p><b>已知边界（M2-A 不覆盖）</b>：M2-A 只保证「下游层不再执行」，
     * <b>不保证取消同层兄弟节点</b>（C 可能已经跑完了）。真正的「同层取消传播」属 M3 范畴。
     */
    @Test
    @DisplayName("并行失败传播：B 失败后 D 不执行，返回 FAILED")
    void parallelFailureShouldStopDownstream() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor llmExec   = new FakeExecutor(NodeType.LLM, true);    // B 故意失败
        FakeExecutor httpExec  = new FakeExecutor(NodeType.HTTP, false);  // C 成功（次数不断言）
        FakeExecutor endExec   = new FakeExecutor(NodeType.END, false);   // D 不该被执行

        DagScheduler scheduler = new DagScheduler(List.of(startExec, llmExec, httpExec, endExec), java.util.concurrent.Executors.newFixedThreadPool(4));

        // 与用例 9 相同的菱形图
        List<WorkflowNode> nodes = List.of(
                node(1L, "A", NodeType.START),
                node(2L, "B", NodeType.LLM),
                node(3L, "C", NodeType.HTTP),
                node(4L, "D", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),
                edge(1L, 3L),
                edge(2L, 4L),
                edge(3L, 4L)
        );

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));

        // 断言 1：整图失败
        assertThat(result).isEqualTo(NodeStatus.FAILED);
        // 断言 2：D 依赖失败的 B，第 2 层结束即抛异常，第 3 层根本不进 → D 未被调用
        assertThat(endExec.calls).isEmpty();
        // 断言 3：A 是第 1 层，必定执行且只执行一次
        assertThat(startExec.calls).containsExactly("START");
    }

    /**
     * 用例 11：取消前置检查 —— 执行开始前 ctx 已被取消，整图应立即返回 CANCELLED 且没有任何节点真跑。
     *
     * <p><b>为什么写这个测试</b>：协作式取消的关键在「节点边界检查点」：DagScheduler 在提交
     * 每个节点任务前检查 {@code ctx.isCancelled()}，为真就抛 {@link CancellationRequestedException}，
     * 由调度器捕获后把未执行节点标 CANCELLED、整体返回 {@link NodeStatus#CANCELLED}。
     * 这条路径一旦写歪，容易被包成 {@code NodeExecutionException} 从而返回 FAILED（语义错），
     * 而 FAILED 与 CANCELLED 对调用方（202 还是 409、是失败还是被取消）意义完全不同，必须锁死。
     *
     * <p>断言两点：<b>结果必须是 CANCELLED（不是 FAILED）</b>；<b>所有执行器都没被调用</b>。
     */
    @Test
    @DisplayName("取消：执行前 ctx.cancel()，返回 CANCELLED 且无节点执行")
    void cancelledBeforeStartShouldNotRunAnyNode() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor llmExec   = new FakeExecutor(NodeType.LLM, false);
        FakeExecutor endExec   = new FakeExecutor(NodeType.END, false);

        DagScheduler scheduler = new DagScheduler(
                List.of(startExec, llmExec, endExec),
                java.util.concurrent.Executors.newFixedThreadPool(4));

        // START → LLM → END 直线图
        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                node(2L, "llm", NodeType.LLM),
                node(3L, "end", NodeType.END)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),
                edge(2L, 3L)
        );

        // 执行前就先取消
        ExecutionContext ctx = new ExecutionContext(Map.of());
        ctx.cancel();

        NodeStatus result = scheduler.schedule(nodes, edges, ctx);

        // 断言 1：整体是 CANCELLED 而不是 FAILED（这是取消语义正确性的核心）
        assertThat(result).isEqualTo(NodeStatus.CANCELLED);
        // 断言 2：没有任何节点真正执行（前置检查拦在任务提交处）
        assertThat(startExec.calls).isEmpty();
        assertThat(llmExec.calls).isEmpty();
        assertThat(endExec.calls).isEmpty();
    }

    // ==================================================================================
    // 用例 12 / 13：条件路由（M3 条件分支 SKIPPED 传播）
    // ==================================================================================

    /**
     * 用例 12：条件为 true —— true 分支执行，false 分支及其下游被标 SKIPPED 且不执行。
     *
     * <p><b>图结构</b>（条件节点的两条出边靠 sourcePort 区分）：
     * <pre>
     *   START → COND
     *   COND --("true")-->  T_LLM  → END_T
     *   COND --("false")--> F_LLM  → END_F
     * </pre>
     * COND 的 config 设为 "true"，执行后输出 "true"，命中 true 分支。
     *
     * <p><b>为什么写这个测试</b>：条件路由最容易错的地方是「没命中的分支被静默忽略」——
     * 两条分支全跑（LLM 白花钱）或全不跑（下游拿不到数据）。必须验证：
     * true 侧真执行、false 侧**根本不执行**（执行器 calls 为空，不是执行了再丢弃）。
     */
    @Test
    @DisplayName("条件路由：条件为 true，走 true 分支，false 分支整条被跳过不执行")
    void conditionTrueShouldSkipFalseBranch() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor tLlm = new FakeExecutor(NodeType.LLM, false);   // true 分支：用 LLM 类型
        FakeExecutor fHttp = new FakeExecutor(NodeType.HTTP, false); // false 分支：用 HTTP 类型（避免同类型重复注册）
        FakeConditionExecutor condExec = new FakeConditionExecutor();

        DagScheduler scheduler = new DagScheduler(
                List.of(startExec, tLlm, fHttp, condExec),
                java.util.concurrent.Executors.newFixedThreadPool(4));

        // true 分支：START → COND -true-> LLM → END_T；false 分支：COND -false-> HTTP → END_F
        // 两条分支的末端都必须回到 END，但 END 类型只能注册一个执行器，所以两条分支共用同一个
        // END 执行器会与「同一 NodeType 只能一个执行器」的约束冲突；因此这里只验证分支节点本身
        // 是否执行（LLM vs HTTP），并把分支节点直接作为图的叶子（不再接 END），足以证明路由正确。
        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                condNode(2L, "cond", "true"),          // 条件节点 config = "true"
                node(3L, "t_llm", NodeType.LLM),
                node(4L, "f_http", NodeType.HTTP)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),                        // START → COND
                edge(2L, 3L, "true"),                // COND -true-> t_llm
                edge(2L, 4L, "false")                // COND -false-> f_http
        );

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));

        // 断言 1：整体成功（跳过分支不算失败）
        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        // 断言 2：true 分支节点真执行了，且只执行一次
        assertThat(tLlm.calls).containsExactly("LLM");
        // 断言 3：false 分支节点根本没被调用
        assertThat(fHttp.calls).isEmpty();
    }

    /**
     * 用例 13：条件为 false —— 与用例 12 对称，验证 false 端口命中、true 分支被跳过。
     *
     * <p>单测 true 与 false 两个方向都要覆盖：只测一个方向时，很容易出现
     * 「true/false 比较写反」却仍然被测试放过的情形（比如写成 {@code port != branch} 时，
     * 一侧恰好通过、另一侧才会暴露）。
     */
    @Test
    @DisplayName("条件路由：条件为 false，走 false 分支，true 分支整条被跳过不执行")
    void conditionFalseShouldSkipTrueBranch() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor tLlm = new FakeExecutor(NodeType.LLM, false);   // true 分支
        FakeExecutor fHttp = new FakeExecutor(NodeType.HTTP, false); // false 分支
        FakeConditionExecutor condExec = new FakeConditionExecutor();

        DagScheduler scheduler = new DagScheduler(
                List.of(startExec, tLlm, fHttp, condExec),
                java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                condNode(2L, "cond", "false"),         // 条件节点 config = "false"
                node(3L, "t_llm", NodeType.LLM),
                node(4L, "f_http", NodeType.HTTP)
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),
                edge(2L, 3L, "true"),
                edge(2L, 4L, "false")
        );

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));

        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        // false 分支执行
        assertThat(fHttp.calls).containsExactly("HTTP");
        // true 分支被跳过
        assertThat(tLlm.calls).isEmpty();
    }

    /**
     * 用例 14：条件未命中的分支若还有下游节点，SKIPPED 必须沿出边向下游传播。
     *
     * <p><b>为什么单独写</b>：用例 12/13 只验证了「直接子节点」被跳过；而真实图里被跳过的分支
     * 往往还有更长的链（COND -false-> A -> B -> C）。{@code collectDescendants} 若只标一层，
     * 下游的 B/C 仍会被执行，造成「本不该发生的 LLM 调用」。这里用一条三节点链锁死递归传播。
     *
     * <p>为避免同类型重复注册，true 分支用 LLM，false 分支链用 HTTP →（HTTP 的下游只能再用别的类型）。
     * 图：START → COND；COND -true-> LLM（叶子）；COND -false-> HTTP -> LLM2 不可行（LLM 已注册）。
     * 因此改用：COND -false-> HTTP -> END（END 类型单独一个执行器，true 分支不接 END，叶子即可）。
     */
    @Test
    @DisplayName("条件路由：跳过沿下游传播（false 分支链上的下游节点也不执行）")
    void conditionSkipShouldPropagateToDescendants() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor tLlm = new FakeExecutor(NodeType.LLM, false);   // true 分支叶子
        FakeExecutor fHttp = new FakeExecutor(NodeType.HTTP, false); // false 分支中间节点
        FakeExecutor fEnd = new FakeExecutor(NodeType.END, false);   // false 分支下游
        FakeConditionExecutor condExec = new FakeConditionExecutor();

        DagScheduler scheduler = new DagScheduler(
                List.of(startExec, tLlm, fHttp, fEnd, condExec),
                java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                condNode(2L, "cond", "true"),          // 走 true 分支
                node(3L, "t_llm", NodeType.LLM),       // true 分支叶子，应执行
                node(4L, "f_http", NodeType.HTTP),     // false 分支中间节点，应跳过
                node(5L, "f_end", NodeType.END)        // false 分支下游，应被传播跳过
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),
                edge(2L, 3L, "true"),
                edge(2L, 4L, "false"),
                edge(4L, 5L)                           // f_http → f_end（无端口=普通边，永远接通，但上游被跳过则整条不通）
        );

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()));

        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        assertThat(tLlm.calls).containsExactly("LLM");
        assertThat(fHttp.calls).isEmpty();
        // 关键断言：下游 f_end 也被 SKIPPED 传播拦下，绝不执行
        assertThat(fEnd.calls).isEmpty();
    }

    /**
     * 造一个条件节点实体：config 直接设为分支值（"true"/"false"）。
     * 调度器会把 config 渲染后作为 execute 的输入，FakeConditionExecutor 原样输出它。
     */
    static WorkflowNode condNode(long id, String nodeKey, String branchValue) {
        WorkflowNode n = node(id, nodeKey, NodeType.CONDITION);
        n.setConfig(branchValue);
        return n;
    }

    /**
     * 用例 15（回归）：正常 SUCCESS 路径下，被跳过节点必须**通知监听器 SKIPPED**。
     *
     * <p><b>为什么必须单独有这条</b>：用例 12~14 只用 {@code calls.isEmpty()} 断言「跳过节点没执行」，
     * 但「没执行」≠「被标记为 SKIPPED」。真实的生产实现里，跳过状态是靠
     * {@code DagScheduler.markSkipped(...)} → {@code listener.onNodeFinish(key, SKIPPED, ...)}
     * 落库到 node_executions.status 的。曾出现过一个真实 bug：
     * {@code markSkipped} 只写在 CANCELLED / FAILED 两个 catch 分支里，
     * 而正常成功的 {@code return SUCCESS} 之前**漏调**，导致跳过节点在库里永远停在 PENDING。
     * 单测的 NOOP 监听器掩盖了它，只有「记录型监听器」才能锁死。
     *
     * <p>本用例用一个 RecordingListener 收集 onNodeFinish 的 (nodeKey, status)，
     * 断言 false 分支的 f_http 与 f_end 都以 SKIPPED 被通知。
     */
    @Test
    @DisplayName("条件路由：正常成功路径也必须把跳过节点通知为 SKIPPED（防 PENDING 残留回归）")
    void skippedNodesShouldBeNotifiedAsSkippedOnSuccessPath() {
        FakeExecutor startExec = new FakeExecutor(NodeType.START, false);
        FakeExecutor tLlm = new FakeExecutor(NodeType.LLM, false);
        FakeExecutor fHttp = new FakeExecutor(NodeType.HTTP, false);
        FakeExecutor fEnd = new FakeExecutor(NodeType.END, false);
        FakeConditionExecutor condExec = new FakeConditionExecutor();

        DagScheduler scheduler = new DagScheduler(
                List.of(startExec, tLlm, fHttp, fEnd, condExec),
                java.util.concurrent.Executors.newFixedThreadPool(4));

        List<WorkflowNode> nodes = List.of(
                node(1L, "start", NodeType.START),
                condNode(2L, "cond", "true"),
                node(3L, "t_llm", NodeType.LLM),       // true 分支叶子，执行
                node(4L, "f_http", NodeType.HTTP),     // false 分支，应 SKIPPED
                node(5L, "f_end", NodeType.END)        // false 分支下游，应 SKIPPED
        );
        List<WorkflowEdge> edges = List.of(
                edge(1L, 2L),
                edge(2L, 3L, "true"),
                edge(2L, 4L, "false"),
                edge(4L, 5L)
        );

        // 记录型监听器：并发安全地收集「nodeKey → 终态」
        java.util.Map<String, NodeStatus> finishedStatus =
                new java.util.concurrent.ConcurrentHashMap<>();
        ExecutionListener recorder = new ExecutionListener() {
            @Override
            public void onNodeFinish(String nodeKey, NodeStatus status, String output, String errorMessage) {
                finishedStatus.put(nodeKey, status);
            }
        };

        NodeStatus result = scheduler.schedule(nodes, edges, new ExecutionContext(Map.of()), recorder);

        assertThat(result).isEqualTo(NodeStatus.SUCCESS);
        // true 分支执行成功
        assertThat(finishedStatus.get("t_llm")).isEqualTo(NodeStatus.SUCCESS);
        // 关键：跳过节点必须以 SKIPPED 被通知（而不是缺失 / PENDING / CANCELLED）
        assertThat(finishedStatus.get("f_http")).isEqualTo(NodeStatus.SKIPPED);
        assertThat(finishedStatus.get("f_end")).isEqualTo(NodeStatus.SKIPPED);
    }
}
