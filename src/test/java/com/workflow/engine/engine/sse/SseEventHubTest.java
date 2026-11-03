package com.workflow.engine.engine.sse;

import com.workflow.engine.engine.event.ExecutionStatusEvent;
import com.workflow.engine.engine.event.NodeStatusEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/**
 * {@link SseEventHub} 的单元测试 —— 纯内存，不连库、不起 Spring 容器。
 *
 * <p><b>为什么要这么测</b>：Hub 本身不依赖数据库、也不依赖 Web 容器，只依赖内存里的
 * 「订阅者表」和 {@link SseEmitter}。所以用普通 JUnit 直接 new 一个 Hub 就能测，
 * 无需 {@code @SpringBootTest}（那样会拖起 MySQL，慢且不必要）。
 *
 * <p><b>怎么「假装」一个前端连接</b>：真实前端来的是一条 HTTP 长连接，测试里没有网络。
 * 我们写一个 {@link RecordingEmitter} 继承 {@link SseEmitter}，覆写 {@code send(SseEventBuilder)}
 * 把「发了什么」记进列表而不真正写网络——这样就能断言「广播之后，订阅者确实收到了东西」。
 *
 * <p><b>关于 {@code subscribe} 的签名</b>：Hub 的 {@code subscribe(Long, long)} 内部自己 {@code new SseEmitter}，
 * 外部没法塞进我们的 RecordingEmitter。所以「真收到」这条用反射把一个 RecordingEmitter 塞进
 * 私有 {@code subscribers} 表来验证（见 {@link #broadcastNodeStatusShouldReachRecordingEmitter()}）；
 * 其余行为（计数、无订阅不炸、执行结束清理）用公开方法即可覆盖。
 */
class SseEventHubTest {

    /**
     * 可记录用的假 emitter：不真正走网络，只把每次 send 的 builder 记下来。
     *
     * <p>覆写的是 {@code send(SseEventBuilder)} 这个重载——Hub 广播节点/执行事件、
     * 心跳发注释帧，走的都是它（{@code SseEmitter.event().name(...).data(...)} 构造出的就是 SseEventBuilder）。
     */
    static class RecordingEmitter extends SseEmitter {

        /** 记录收到的每一个发送帧（按发生顺序）。 */
        final List<SseEventBuilder> sent = new ArrayList<>();

        /** 是否被 complete() 过（执行结束/断开时 Hub 会调）。 */
        final AtomicBoolean completed = new AtomicBoolean(false);

        RecordingEmitter() {
            super(0L); // 不超时，测试里无所谓
        }

        @Override
        public void send(SseEventBuilder builder) {
            // 只记录、不写网络，避免测试里需要真实响应对象。
            sent.add(builder);
        }

        @Override
        public void complete() {
            completed.set(true);
        }
    }

    // ------------------------------------------------------------------
    // 用例 1：无人订阅时广播不报错（静默返回）
    // ------------------------------------------------------------------
    @Test
    @DisplayName("无订阅者时广播节点/执行事件都不抛异常（静默返回）")
    void broadcastWithoutSubscriberShouldNotThrow() {
        SseEventHub hub = new SseEventHub();

        long now = System.currentTimeMillis();
        NodeStatusEvent nodeEvent = new NodeStatusEvent(999L, "n1", "LLM", "SUCCESS", 100L, now);
        ExecutionStatusEvent execEvent = new ExecutionStatusEvent(999L, "SUCCESS", null, null, now);

        // 关键断言：没人监听也必须安全返回，不能因为 get(executionId)==null 就 NPE。
        assertThatCode(() -> {
            hub.broadcastNodeStatus(nodeEvent);
            hub.broadcastExecutionStatus(execEvent);
        }).doesNotThrowAnyException();

        // 广播完仍然没有订阅者。
        assertThat(hub.subscriberCount(999L)).isZero();
    }

    // ------------------------------------------------------------------
    // 用例 2：subscribe 之后订阅者计数 +1；多个执行互不干扰
    // ------------------------------------------------------------------
    @Test
    @DisplayName("subscribe 增加订阅计数，且按 executionId 隔离")
    void subscribeShouldIncreaseCountPerExecution() {
        SseEventHub hub = new SseEventHub();

        hub.subscribe(1L, 0L);
        hub.subscribe(1L, 0L); // 同一执行第二个订阅者（模拟前端开两个标签页）
        hub.subscribe(2L, 0L); // 另一个执行

        assertThat(hub.subscriberCount(1L)).isEqualTo(2);
        assertThat(hub.subscriberCount(2L)).isEqualTo(1);
        // 没订阅过的执行 id 计数为 0。
        assertThat(hub.subscriberCount(3L)).isZero();
    }

    // ------------------------------------------------------------------
    // 用例 3：广播到 RecordingEmitter —— 验证「订阅者真正收到帧」
    // ------------------------------------------------------------------
    @Test
    @DisplayName("广播节点事件后，订阅者收到 1 个发送帧")
    void broadcastNodeStatusShouldReachRecordingEmitter() throws Exception {
        SseEventHub hub = new SseEventHub();
        RecordingEmitter emitter = new RecordingEmitter();

        // Hub.subscribe(Long,long) 内部 new 自己的 SseEmitter，我们没法传自己的 →
        // 用反射把 RecordingEmitter 直接注册进私有 subscribers 表，以此来断言「真收到」。
        registerViaReflection(hub, 1L, emitter);

        hub.broadcastNodeStatus(new NodeStatusEvent(1L, "n1", "LLM", "RUNNING", null, 0L));

        assertThat(emitter.sent).hasSize(1); // 收到一帧
    }

    // ------------------------------------------------------------------
    // 用例 4：执行到终态后 Hub 主动清理订阅者（防泄漏）
    // ------------------------------------------------------------------
    @Test
    @DisplayName("广播执行终态事件后，该执行的订阅被清理（complete + 表移除）")
    void broadcastExecutionStatusShouldCleanupSubscribers() {
        SseEventHub hub = new SseEventHub();
        hub.subscribe(1L, 0L);
        assertThat(hub.subscriberCount(1L)).isEqualTo(1);

        // 执行到终态：broadcastExecutionStatus 内部会调 complete(executionId)。
        hub.broadcastExecutionStatus(new ExecutionStatusEvent(1L, "SUCCESS", null, null, 0L));

        // 关键断言：终态之后订阅表里不该再留着这次执行（否则 emitter 泄漏）。
        assertThat(hub.subscriberCount(1L)).isZero();
    }

    // ------------------------------------------------------------------
    // 用例 5：心跳对空表 / 有订阅者都不报错
    // ------------------------------------------------------------------
    @Test
    @DisplayName("心跳方法在无订阅与有订阅时都能安全执行")
    void heartbeatShouldBeSafeWithAndWithoutSubscribers() {
        SseEventHub hub = new SseEventHub();

        assertThatCode(hub::heatbeat).doesNotThrowAnyException(); // 空表

        hub.subscribe(1L, 0L);
        assertThatCode(hub::heatbeat).doesNotThrowAnyException(); // 有订阅者
    }

    /**
     * 把给定的 emitter 直接塞进 Hub 的私有 {@code subscribers} 表。
     *
     * <p>为什么允许反射：Hub 的 {@code subscribe(Long,long)} 内部自己创建 SseEmitter，
     * 无法注入测试替身。为了验证「广播确实发到了订阅者手里」，只能绕过工厂、直接注入。
     * 这是测试替身场景下可接受的妥协；生产代码不受影响。
     */
    @SuppressWarnings("unchecked")
    private static void registerViaReflection(SseEventHub hub, Long executionId, SseEmitter emitter) throws Exception {
        java.lang.reflect.Field field = SseEventHub.class.getDeclaredField("subscribers");
        field.setAccessible(true);
        java.util.Map<Long, List<SseEmitter>> map =
                (java.util.Map<Long, List<SseEmitter>>) field.get(hub);
        map.computeIfAbsent(executionId, k -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(emitter);
    }
}
