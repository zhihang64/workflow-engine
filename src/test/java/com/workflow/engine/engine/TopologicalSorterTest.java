package com.workflow.engine.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;                 // AssertJ：流式断言，读起来像英文句子
import static org.junit.jupiter.api.Assertions.assertThrows;              // JUnit：专门测「这里应该抛异常」

/**
 * {@link TopologicalSorter} 的单元测试。
 *
 * <p><b>为什么要写测试？</b>算法现在是对的，不代表以后改还是对的。拓扑排序后面会被调度器、
 * 并行编排复用，改动一次就可能悄悄改坏某个分支（比如把孤立节点改没了）。单元测试的作用就是
 * 「给现在的正确行为拍照存证」——以后每次改动跑一遍，哪里坏了立刻报红，不用等线上才发现。
 *
 * <p><b>每个测试方法都是三段式</b>：
 * <ol>
 *   <li><b>准备</b>（Arrange）——造输入数据</li>
 *   <li><b>调用</b>（Act）——调用被测方法，拿到结果</li>
 *   <li><b>断言</b>（Assert）——检查结果是否符合预期；不符合，这个测试就失败</li>
 * </ol>
 *
 * <p><b>注意</b>：这里被测的是纯算法，不碰 Spring 容器、不连数据库，所以<b>不要加
 * {@code @SpringBootTest}</b> —— 加了会去启动整个应用、连 MySQL，慢十倍且毫无意义。
 * 只有 {@code WorkflowEngineApplicationTests} 那种「验证容器能否装载」的测试才需要它。
 *
 * <p>类与方法都写成包级私有（没有 {@code public}）：JUnit 6 能直接发现它们，
 * 而这些测试只服务于本包，没必要对外暴露。
 */
class TopologicalSorterTest {

    /**
     * 用例 1：直线图。只有一个执行顺序，最基本的情况。
     *
     * <p>期望分层：{@code [[A], [B], [C]]} —— 三层，每层恰好一个节点。
     */
    @Test
    @DisplayName("直线图 A→B→C：应分成三层，每层一个节点")
    void linearGraph() {
        // ---------- ① 准备输入 ----------
        // 节点全集：注意必须**单独**传进来，不能只靠边表推出来（否则孤立节点会被漏掉，见用例 4）
        List<String> nodeKeys = List.of("A", "B", "C");
        // 边表：每条边是一个长度为 2 的字符串数组，约定 [起点, 终点] 表示「起点执行完才轮到终点」
        List<String[]> edges = List.of(
                new String[]{"A", "B"},
                new String[]{"B", "C"}
        );

        // ---------- ② 调用被测方法 ----------
        List<List<String>> result = TopologicalSorter.sort(nodeKeys, edges);

        // ---------- ③ 断言 ----------
        // satisfiesExactly：「按层的顺序逐个检查」，第 1 个 lambda 管第 1 层，第 2 个管第 2 层……
        // 它同时验证了两件事：层数正好是 3（多了少了都失败），以及每层里是谁
        assertThat(result).satisfiesExactly(
                // 每层只有一个节点，顺序无歧义，所以这里用 containsExactly（顺序敏感的严格比较）
                level -> assertThat(level).containsExactly("A"),
                level -> assertThat(level).containsExactly("B"),
                level -> assertThat(level).containsExactly("C")
        );
    }

    /**
     * 用例 2：菱形图（本项目最典型的形状 —— 一个节点分叉、再汇聚）。
     *
     * <p>期望分层：{@code [[A], [B, C], [D]]}。关键在于 <b>B 和 C 必须在同一层</b>：
     * 它们互不依赖，调度器可以扔两个线程同时跑。这正是「层内并行」的证据。
     */
    @Test
    @DisplayName("菱形图 A→{B,C}→D：B、C 应在同一层（可并行）")
    void diamondGraph() {
        List<String> nodeKeys = List.of("A", "B", "C", "D");
        List<String[]> edges = List.of(
                new String[]{"A", "B"},
                new String[]{"A", "C"},
                new String[]{"B", "D"},
                new String[]{"C", "D"}
        );

        List<List<String>> result = TopologicalSorter.sort(nodeKeys, edges);

        assertThat(result).satisfiesExactly(
                level -> assertThat(level).containsExactly("A"),
                // ⚠️ 内层必须用 containsExactlyInAnyOrder（忽略同层顺序），不能用 containsExactly：
                // 同层节点的先后取决于 HashMap 的遍历顺序，换个 JDK 版本就可能变成 [C, B]，
                // 断言写死顺序会让测试「无缘无故」变红，而代码其实没问题
                level -> assertThat(level).containsExactlyInAnyOrder("B", "C"),
                level -> assertThat(level).containsExactly("D")
        );
    }

    /**
     * 用例 3：有环。这是最重要的「异常路径」测试 —— 环必须被<b>明确报错</b>，
     * 不能像旧骨架那样安静地返回一个缺了节点的结果。
     */
    @Test
    @DisplayName("有环 A→B→C→A：应抛 CyclicGraphException，并带出环上的节点")
    void cyclicGraph() {
        List<String> nodeKeys = List.of("A", "B", "C");
        List<String[]> edges = List.of(
                new String[]{"A", "B"},
                new String[]{"B", "C"},
                new String[]{"C", "A"}
        );

        // assertThrows(期望的异常类型, 预期会抛异常的代码)
        // 第 2 个参数是 lambda（可以理解成「一小段待执行的代码」），写成 () -> 方法调用 即可
        // 它的作用：① 如果真抛了指定类型的异常 → 测试通过，并把异常对象**返回**出来；
        //            ② 如果压根没抛异常 → 测试失败（这点比 try-catch 强，try-catch 会漏测）
        CyclicGraphException ex = assertThrows(CyclicGraphException.class,
                () -> TopologicalSorter.sort(nodeKeys, edges));

        // 拿到异常对象后可以继续断言它的内部状态：环上究竟是哪几个节点
        // 这个信息以后会被全局异常处理器直接返回给前端，所以值得验证
        assertThat(ex.getCyclicNodes()).containsExactlyInAnyOrder("A", "B", "C");
    }

    /**
     * 用例 4：孤立节点不能消失。这是旧骨架的真实缺陷，也是本项目「必须按 nodeKeys 初始化入度表」的原因。
     *
     * <p>C 不沾任何一条边，入度为 0，应该和第 1 层的 A 一起出现在结果里。
     */
    @Test
    @DisplayName("孤立节点：不沾任何边的 C 也必须出现在结果里")
    void isolatedNodeMustNotDisappear() {
        List<String> nodeKeys = List.of("A", "B", "C");
        // 只有一条边，C 完全不出现在边表里
        List<String[]> edges = List.<String[]>of(new String[]{"A", "B"});

        List<List<String>> result = TopologicalSorter.sort(nodeKeys, edges);

        assertThat(result).satisfiesExactly(
                // ⚠️ 断言必须把 C 写进去。如果只断言「结果是两层」，那么当 C 被漏掉时
                // 结果是 [[A], [B]] 也满足两层 —— 测试照样通过，等于没测到这个缺陷
                level -> assertThat(level).containsExactlyInAnyOrder("A", "C"),
                level -> assertThat(level).containsExactly("B")
        );
    }

    /**
     * 用例 5：空图。边界输入，要求「返回空列表而不是 null」——
     * 这样调用方可以直接 for 遍历，不用先判空。
     */
    @Test
    @DisplayName("空图：应返回空列表，不抛异常")
    void emptyGraph() {
        List<List<String>> result = TopologicalSorter.sort(List.of(), List.of());

        // isEmpty() 断言的语义是「结果不是 null，且一个元素都没有」
        assertThat(result).isEmpty();
    }

    /**
     * 用例 6：非法边 —— 边引用了节点全集里不存在的节点。
     *
     * <p>这属于「上游数据错误」（比如前端提交的图里连了一条指向已删除节点的线），
     * 应该在入口就拦住，而不是等排序时抛 NPE。
     */
    @Test
    @DisplayName("非法边：引用了不存在的节点，应抛 IllegalArgumentException")
    void edgeRefersToUnknownNode() {
        List<String> nodeKeys = List.of("A");
        // ⚠️ 只有一条边时，List.of(new String[]{...}) 会因为泛型推断退化而编译报错
        // （报「推论变量 E 具有不兼容的上限」），必须写成 List.<String[]>of(...) 显式指定元素类型。
        // 边有 2 条以上时 Java 能从其它参数推断出类型，就不会有这个问题。
        List<String[]> edges = List.<String[]>of(new String[]{"A", "ZZZ"});

        assertThrows(IllegalArgumentException.class,
                () -> TopologicalSorter.sort(nodeKeys, edges));
    }

    /**
     * 用例 7：入参为 null。额外补的一个，覆盖参数校验分支。
     *
     * <p>传 null 进来属于调用方的编程错误，必须快速失败并给出明确提示，
     * 而不是拖到后面某一行才莫名其妙地 NPE。
     */
    @Test
    @DisplayName("nodeKeys 为 null：应抛 IllegalArgumentException")
    void nullNodeKeysShouldThrow() {
        // 第一个参数传 null：这里 null 会匹配 sort(List<String>, List<String[]>) 的第一个形参
        assertThrows(IllegalArgumentException.class,
                () -> TopologicalSorter.sort(null, List.of()));
    }
}
