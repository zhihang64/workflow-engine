package com.workflow.engine.engine;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link ExecutionContext} 协作式取消标志的单元测试（纯单测，不启动 Spring）。
 *
 * <p><b>为什么写这个测试</b>：取消功能是 M3 的加固点之一，靠的是「共享 Context 里放一个
 * {@code AtomicBoolean} 标志，执行线程在节点边界主动检查后退出」。这个标志必须满足两条
 * 语义，都是编译期查不出来、只能靠测试锁住的：
 * <ul>
 *   <li><b>首次取消返回 true</b>：调用方（{@code cancelExecution}）靠这个返回值决定是回
 *       202 Accepted 还是 409 Conflict，返错了接口语义就错。</li>
 *   <li><b>幂等</b>：重复取消必须返回 false。若用 {@code set(true)} 实现，第二次永远返回
 *       true，会把「已经决定取消」误报成「这次请求生效」，前端会以为点两次取消是两次事件。</li>
 * </ul>
 * {@code compareAndSet(false, true)} 天然满足这两点（CAS 只有第一次能把 false 改成 true）。
 */
class ExecutionContextCancelTest {

    @Test
    @DisplayName("cancel() 首次返回 true、重复返回 false，且 isCancelled() 为 true")
    void cancelShouldBeIdempotent() {
        ExecutionContext ctx = new ExecutionContext(Map.of());

        // 初始未取消
        assertThat(ctx.isCancelled()).isFalse();

        // 第一次取消：CAS 成功，返回 true
        assertThat(ctx.cancel()).isTrue();

        // 第二次取消：CAS 失败（已经是 true），返回 false —— 这就是幂等
        assertThat(ctx.cancel()).isFalse();

        // 状态始终是「已取消」
        assertThat(ctx.isCancelled()).isTrue();
    }

    @Test
    @DisplayName("未调用 cancel 前，isCancelled() 恒为 false（不会误报）")
    void shouldNotBeCancelledByDefault() {
        ExecutionContext ctx = new ExecutionContext(new HashMap<>(Map.of("query", "hi")));

        assertThat(ctx.isCancelled()).isFalse();
    }
}
