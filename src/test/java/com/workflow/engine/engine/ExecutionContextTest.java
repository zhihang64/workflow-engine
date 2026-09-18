package com.workflow.engine.engine;

import com.workflow.engine.model.NodeResult;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;      // AssertJ：流式断言，可读性好
import static org.junit.jupiter.api.Assertions.assertThrows;   // JUnit：专测「预期会抛异常」的调用

/**
 * {@link ExecutionContext} 的单元测试，重点覆盖 {@code render()} 的边界情况与并发写入。
 *
 * <p><b>每个用例都是三段式</b>：
 * <ol>
 *   <li>① 准备输入（造数据、造上下文）</li>
 *   <li>② 调用被测方法</li>
 *   <li>③ 断言结果是否符合预期</li>
 * </ol>
 *
 * <p><b>为什么不加 {@code @SpringBootTest}</b>：被测的是纯逻辑，不碰 Spring 容器、不碰数据库。
 * 加上那个注解会去启动整个应用、连 MySQL，慢十倍且毫无意义。
 *
 * <p>类与方法是包级私有（不写 public）：JUnit 5 反射调用不需要 public，
 * 顺便表明「这个类只是测试，不对外暴露」。
 */
class ExecutionContextTest {

    /**
     * 用例 1：最基本的单变量替换。
     * 验证 render 能把 {{start}} 换成对应节点的输出。
     */
    @Test
    @DisplayName("单变量替换：{{start}} → 实际输出")
    void singleVariable() {
        // ① 准备：造一个上下文，并往「黑板」上写一个 start 节点的产出
        ExecutionContext ctx = new ExecutionContext(Map.of("city", "郑州"));
        ctx.putOutput("start", NodeResult.success("你好世界", 1L));

        // ② 调用：模板里引用 start
        String actual = ctx.render("总结：{{start}}");

        // ③ 断言：占位符被替换掉了，且前后的文字都还在
        assertThat(actual).isEqualTo("总结：你好世界");
    }

    /**
     * 用例 2：多个占位符 + 同一个占位符出现多次。
     * 顺带验证 appendTail 没漏 —— 模板末尾的「-结束」必须保留。
     */
    @Test
    @DisplayName("多变量 + 重复引用同一个变量")
    void multipleVariablesAndRepeatedReference() {
        ExecutionContext ctx = new ExecutionContext(Map.of());
        ctx.putOutput("a", NodeResult.success("A", 1L));
        ctx.putOutput("b", NodeResult.success("B", 1L));

        // a 和 b 各引用一次，a 再引用一次
        String actual = ctx.render("{{a}}-{{b}}-{{a}}-结束");

        assertThat(actual).isEqualTo("A-B-A-结束");
    }

    /**
     * 用例 3：模板里一个占位符都没有 → 原样返回。
     */
    @Test
    @DisplayName("模板没有占位符 → 原样返回")
    void templateWithoutPlaceholder() {
        ExecutionContext ctx = new ExecutionContext(Map.of());

        assertThat(ctx.render("没有任何变量")).isEqualTo("没有任何变量");
    }

    /**
     * 用例 4：null 与空串。
     * 这是「健壮性」用例：调用方传 null 时不能抛异常，否则调度器要写一堆判空。
     */
    @Test
    @DisplayName("模板为 null 或空串 → 原样返回，不抛异常")
    void nullAndEmptyTemplate() {
        ExecutionContext ctx = new ExecutionContext(Map.of());

        assertThat(ctx.render(null)).isNull();
        assertThat(ctx.render("")).isEmpty();
    }

    /**
     * 用例 5：引用了不存在的节点 → 抛 MissingReferenceException，且异常里带着缺失的 key。
     *
     * <p>为什么不用 try-catch 测异常：那样在「方法压根没抛异常」时测试会「静默通过」。
     * assertThrows 会在没抛异常时直接判定测试失败，更严格；它还把捕获到的异常返回出来，
     * 方便继续断言异常内部的字段。
     */
    @Test
    @DisplayName("引用不存在的节点 → MissingReferenceException，getMissingKey() 带出 key")
    void missingReferenceShouldThrow() {
        ExecutionContext ctx = new ExecutionContext(Map.of());
        ctx.putOutput("start", NodeResult.success("有输出的节点", 1L));

        MissingReferenceException ex = assertThrows(MissingReferenceException.class,
                () -> ctx.render("{{node_9}}"));   // 第 2 个参数是 lambda，里面放预期会抛异常的调用

        assertThat(ex.getMissingKey()).isEqualTo("node_9");
        // 错误消息里带上了「当前已有的 key」—— 排查用，这是留给运维/开发的第一手线索
        assertThat(ex.getMessage()).contains("start");
    }

    /**
     * 用例 6：{{n.title}} 这种 JSON 路径语法。
     *
     * <p>v1 不支持，必须<b>显式抛 UnsupportedOperationException</b>。
     * 关键点：绝不能「忽略 .title、直接把整个输出填进去」—— 那是静默的错误结果，
     * 比直接崩溃难查得多。
     */
    @Test
    @DisplayName("JSON 路径语法 {{n.title}} → 抛 UnsupportedOperationException，不静默忽略")
    void jsonPathSyntaxShouldThrow() {
        ExecutionContext ctx = new ExecutionContext(Map.of());
        ctx.putOutput("n", NodeResult.success("{\"title\":\"标题\"}", 1L));

        assertThrows(UnsupportedOperationException.class, () -> ctx.render("{{n.title}}"));
    }

    /**
     * 用例 7：**本测试类最值钱的一条**。
     *
     * <p>节点输出里出现 {@code $} 或反斜杠完全正常（LLM 经常输出「价格 $100」）。
     * 而 {@code matcher.appendReplacement(sb, value)} 的第二个参数不是普通字符串 ——
     * 里面的 {@code $1} 会被当成「第 1 个捕获组」、{@code \} 会被当成转义符。
     *
     * <p>所以实现里必须用 {@code Matcher.quoteReplacement(value)} 转义。
     * 把那一行改成裸 {@code value}，本用例立刻失败，报
     * {@code IllegalArgumentException: character to be escaped is missing}。
     */
    @Test
    @DisplayName("输出含 $ 与反斜杠 → 原样替换（quoteReplacement 的作用）")
    void replacementWithSpecialChars() {
        ExecutionContext ctx = new ExecutionContext(Map.of());
        // Java 源码里写 \\ 才表示一个反斜杠
        ctx.putOutput("llm", NodeResult.success("价格 $100 与反斜杠 \\", 1L));

        String actual = ctx.render("回答：{{llm}}");

        assertThat(actual).isEqualTo("回答：价格 $100 与反斜杠 \\");
    }

    /**
     * 用例 8：并发写入。
     *
     * <p>验证 {@code nodeOutputs} 用的是 {@code ConcurrentHashMap}：
     * 8 个线程各写 125 条，最终必须精确等于 1000 条 —— 少一条就说明有覆盖/丢失。
     *
     * <p>为什么要用 {@code CountDownLatch}：如果直接 submit，任务可能被线程池
     * 依次跑完（根本没并发），测不出问题。latch 的作用是让 8 个线程先一起等在起跑线，
     * 再同时放行，尽可能逼近「同时写」的场景。
     *
     * <p>注意：这类并发 bug 是概率性的 —— 就算把容器换成 HashMap，本用例也未必每次都红。
     * 所以它不是「证明HashMap有问题」的证据，而是「守门人」：改动后一旦跑红，
     * 就说明并发写入真的出了问题。
     */
    @Test
    @DisplayName("8 线程并发写入 1000 条 → 一条都不能少")
    void concurrentPutOutput() throws InterruptedException {
        ExecutionContext ctx = new ExecutionContext(Map.of());

        int threads = 8;                              // 模拟同一层有 8 个节点并行执行
        int perThread = 125;                          // 每个线程写 125 条，合计正好 1000
        ExecutorService pool = Executors.newFixedThreadPool(threads);

        CountDownLatch startGun = new CountDownLatch(1);          // 发令枪
        CountDownLatch finished = new CountDownLatch(threads);    // 收工计数器

        for (int t = 0; t < threads; t++) {
            final int threadId = t;                   // lambda 里只能用 final/effectively final 变量
            pool.submit(() -> {
                try {
                    startGun.await();                 // 所有线程卡在这里，等发令枪响
                    for (int i = 0; i < perThread; i++) {
                        // key 里带上线程号和序号，保证 1000 个 key 互不重复
                        ctx.putOutput("node_" + threadId + "_" + i, NodeResult.success("v", 0L));
                    }
                } catch (InterruptedException e) {
                    // 被中断时恢复中断标志（不要吞掉它），并让线程结束
                    Thread.currentThread().interrupt();
                } finally {
                    // 无论正常结束还是抛异常，都要把收工计数减一，否则主线程会一直等到超时
                    finished.countDown();
                }
            });
        }

        startGun.countDown();                         // 发令：8 个线程同时开始写
        boolean allDone = finished.await(10, TimeUnit.SECONDS);   // 最多等 10 秒
        pool.shutdown();                              // 不再接新任务，让线程池收尾

        assertThat(allDone).isTrue();                 // 先确认 8 个线程真的都跑完了
        assertThat(ctx.getOutputs()).hasSize(threads * perThread);   // 再确认一条都没丢
    }
}
