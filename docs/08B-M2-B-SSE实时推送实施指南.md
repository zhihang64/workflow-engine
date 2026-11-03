# 08B · M2-B SSE 实时推送 —— 手把手实施指南

> **学习模式说明**：这份文档**每一步都给出完整答案代码 + 讲解 + 判断依据 + 自查题**，你照着看懂、然后**自己在项目里敲一遍**。
> 注意分寸：**文档给答案，项目里我不代你写** —— 代码要你自己填进下面列出的每个文件。
> 每步末尾的「🤔 自查」请先自己想答案，再看讲解，答对了才算真懂。
>
> 配套：`08-项目计划与里程碑.md` §7.1 M2-B、`04-详细设计说明书-LLD.md` §1.1 §4.2 §4.3 §5 §6、`08A-M2-A同层并行实施指南.md`（同一个写法套路）。
>
> **本次改动只碰 8 个文件**（6 新建 + 2 改），见 §1 全景表。`DagScheduler` 一行都不用动（原因见 §0.3）。

---

## 0. 先搞懂「现在是什么、要变成什么」

### 0.1 现状（M2-A 完成为止，能跑但「跑完才知道」）

现在执行一个工作流是这样：

```
用户 POST /api/executions  →（同步）→ startExecution() 里一路跑完 → 才返回 executionId
```

问题：`startExecution` 是**同步**的。如果里面有一个 LLM 节点要调 30 秒，HTTP 请求就得**阻塞 30 秒**，前端干等，而且**中途什么都看不到**——只有跑完才知道成功还是失败。真实产品里这是不可接受的：

- 用户点「运行」，界面应该**立刻**收到 HTTP 响应（拿到 executionId）；
- 然后节点一个个变绿/变红，**实时**推到浏览器上；
- 哪个节点、什么时候、花了多久、失败了报什么错，都要看得见。

**M2-B 要解决的就是「看得见」这件事。**

### 0.2 目标（M2-B）

三件事，缺一件都不算完成：

1. **执行改成异步**：`POST /api/executions` 立刻返回 `{"executionId":1001}`，真正的调度丢到后台线程池去跑，不阻塞 HTTP。
2. **引擎状态变化时发出「领域事件」**：节点从 PENDING→RUNNING→SUCCESS/FAILED、整个执行从 RUNNING→SUCCESS/FAILED，都要变成一个事件对象。
3. **SSE 把事件实时推给前端**：前端连 `GET /api/executions/{id}/events`，服务端保持这条连接不断，来一个事件就写一段过去，浏览器 `EventSource` 就能实时收到。

### 0.3 为什么这么设计是安全的、且「不污染引擎」

这是 M2-B 最重要的设计判断，面试必问：**引擎（DagScheduler）不应该知道 SSE 的存在。**

```
        ┌─────────────────────── 上层 ───────────────────────┐
        │  ExecutionController（HTTP 入口，新建）              │
        │  ExecutionServiceImpl（编排：异步+监听器，改）        │
        └───────────────────────┬───────────────────────────┘
                                │ 依赖（向下）
        ┌───────────────────────▼───────────────────────────┐
        │  SseEventHub（新建，订阅者管理+推送）  event/*（新建） │
        └───────────────────────┬───────────────────────────┘
                                │ 引擎只「发事件」，不知道谁在听
        ┌───────────────────────▼───────────────────────────┐
        │  DagScheduler / ExecutionListener（已有，几乎不动）  │
        └───────────────────────────────────────────────────┘
```

- 「事件」是一个**纯数据对象**（`NodeStatusEvent` / `ExecutionStatusEvent`），只依赖 `model` 包里的枚举——符合 `engine/event/package-info.java` 那句「只依赖 model，不依赖任何上层包」。
- **谁把事件推给前端？** 不是引擎，是 `SseEventHub`。引擎只管「我发了个事件」，谁订阅、怎么推，全在 Hub 里。
- **天然的接入点已经有了**：`ExecutionListener` 接口（M1 为落库而设计）就是现成的「事件出口」。我们再加一个**转发器**监听器，它把 `onNodeStart/onNodeFinish` 翻译成事件扔给 Hub 就行。**引擎的 `notifyNodeStart/notifyNodeFinish` 不用改一行**（它们本就负责调监听器）。

一句话：**M2-A 改的是引擎内部（并行）；M2-B 改的是引擎外面（异步 + 事件出口 + 推送），中间靠已有的 `ExecutionListener` 缝合。**

---

## 1. 改动全景（先看地图，再动手）

| 序号 | 文件 | 动作 | 大概行数 | 为什么 |
|------|------|------|----------|--------|
| 步骤 1 | `src/main/java/com/workflow/engine/engine/event/NodeStatusEvent.java` | **新建** | ~45 行 | 节点状态事件的载体 |
| 步骤 2 | `src/main/java/com/workflow/engine/engine/event/ExecutionStatusEvent.java` | **新建** | ~40 行 | 执行状态事件的载体 |
| 步骤 3 | `src/main/java/com/workflow/engine/engine/ExecutionListener.java` | 改（+2 方法） | ~15 行 | 补 `onExecutionStart/onExecutionFinish`，让「执行级状态」也有出口 |
| 步骤 4 | `src/main/java/com/workflow/engine/sse/SseEventHub.java` | **新建** | ~130 行 | 订阅者表 + 推送 + 心跳 + 清理 |
| 步骤 5 | `src/main/java/com/workflow/engine/config/ThreadPoolConfig.java` | **新建** | ~40 行 | 执行调度线程池 `schedulerPool`（异步化必需）|
| 步骤 6 | `src/main/java/com/workflow/engine/service/ExecutionService.java` | 改（+3 方法） | ~10 行 | 补 `getExecution` / `listExecutions` / `cancel` |
| 步骤 7 | `src/main/java/com/workflow/engine/service/impl/ExecutionServiceImpl.java` | 改（异步+事件，最大块）| ~120 行 | 核心：把同步改成异步 + 挂事件转发器 |
| 步骤 8 | `src/main/java/com/workflow/engine/controller/ExecutionController.java` | **新建** | ~110 行 | 5 个 REST 端点，含 SSE |
| 步骤 9 | `src/test/java/com/workflow/engine/sse/SseEventHubTest.java` | **新建** | ~90 行 | Hub 单测（不连库、不起容器）|

> **先读再改**：行号会因你的编辑而漂移，**按代码内容定位，不要死记行号**。
> **改前必读**：`04-详细设计说明书-LLD.md` §4.2 / §4.3（事件负载字段）、§5（线程模型）、§6（时序图）。

---

## 2. 步骤 1：事件对象 `NodeStatusEvent`

### 2.1 为什么用 `record`、为什么字段是这些

事件是**一次性的数据快照**，发出后没人再改它——这正是 Java `record` 的语义（隐式 final、自动生成构造器/`equals`/`hashCode`/`toString`）。项目里 `NodeResult` 已经是 `record`，保持风格一致。

字段完全照抄 LLD §4.3 的 NODE_STATUS 负载：

```jsonc
{ "executionId": 1001, "nodeKey": "node_3", "nodeType": "LLM",
  "status": "SUCCESS", "durationMs": 2310, "timestamp": 1760000000000 }
```

### 2.2 完整代码

**文件**：`src/main/java/com/workflow/engine/engine/event/NodeStatusEvent.java`（新建）

```java
package com.workflow.engine.engine.event;

/**
 * 节点状态变化事件 —— 节点从「开始执行」到「到达终态」产生一次（或两次）这样的快照。
 *
 * <p><b>它是纯数据</b>：不引用任何 Spring / SSE / 数据库类型，只带原始字段。
 * 这样引擎发它、Hub 推它、测试断言它，三方都零耦合（对应 event/package-info 的依赖约束）。
 *
 * <p><b>为什么是 record</b>：事件发出后不应被修改，record 的不可变语义天然匹配；
 * 且 record 自动给的 toString 在日志里打印事件内容非常好读。
 *
 * <p><b>字段口径与 LLD §4.3 一致</b>，前端 EventSource 按这些 key 解析，不要随意改名。
 *
 * @param executionId 所属执行 ID
 * @param nodeKey     节点业务键（不是数据库主键，前端用它定位图上的方块）
 * @param nodeType    节点类型字符串：START/END/LLM/HTTP/CONDITION
 * @param status      节点终态或运行态：RUNNING/SUCCESS/FAILED/CANCELLED/SKIPPED
 * @param durationMs  节点耗时（毫秒）；RUNNING 阶段为 null
 * @param timestamp   事件产生的 epoch 毫秒，前端用来做时间线
 */
public record NodeStatusEvent(
        Long executionId,
        String nodeKey,
        String nodeType,
        String status,
        Long durationMs,
        long timestamp
) {
}
```

---

## 3. 步骤 2：事件对象 `ExecutionStatusEvent`

### 3.1 字段来源

同样照抄 LLD §4.3 的 EXECUTION_STATUS：

```jsonc
{ "executionId": 1001, "status": "FAILED", "errorNode": "node_3", "errorMessage": "LLM timeout" }
```

注意：`errorNode` / `errorMessage` 只在失败时有值，成功时是 null。所以用 `String`（可 null）。

### 3.2 完整代码

**文件**：`src/main/java/com/workflow/engine/engine/event/ExecutionStatusEvent.java`（新建）

```java
package com.workflow.engine.engine.event;

/**
 * 执行级状态变化事件 —— 一次工作流执行开始时发一次（RUNNING）、到达终态时发一次。
 *
 * <p><b>和 {@link NodeStatusEvent} 的区别</b>：这是「整条链路」的状态，
 * 一个执行只有寥寥几条；节点事件是「某个方块」的状态，一个执行会有很多条。
 * 前端用本事件来决定「整体进度条走完没有 / 弹成功还是失败」。
 *
 * @param executionId  所属执行 ID
 * @param status       整体状态：RUNNING/SUCCESS/FAILED
 * @param errorNode    失败时第一个出错节点的 nodeKey；成功时为 null
 * @param errorMessage 失败原因摘要；成功时为 null
 * @param timestamp    事件产生的 epoch 毫秒
 */
public record ExecutionStatusEvent(
        Long executionId,
        String status,
        String errorNode,
        String errorMessage,
        long timestamp
) {
}
```

---

## 4. 步骤 3：给 `ExecutionListener` 补「执行级」回调

### 4.1 为什么要加

现在的 `ExecutionListener` 只有**节点级**的 `onNodeStart` / `onNodeFinish`。但 LLD §4.3 要求还有 `EXECUTION_STATUS`（整条执行开始/结束）。**事件出口必须由监听器提供**——否则引擎跑完，`ExecutionServiceImpl` 里虽然知道结果，却没有一个「广播执行状态」的统一口子。

看现在的接口（`src/main/java/com/workflow/engine/engine/ExecutionListener.java`）：

```java
public interface ExecutionListener {
    ExecutionListener NOOP = new ExecutionListener() { };
    default void onNodeStart(String nodeKey){ }
    default void onNodeFinish(String nodeKey, NodeStatus status,String output,String errorMessage){ }
}
```

### 4.2 改哪里（**只加 2 个 default 方法，不动已有方法**）

因为都是 `default` 方法，**已有的实现类（`RecordingListener` / `NOOP`）一行都不用改**——这是「加方法不破坏兼容」的关键。`RecordingListener` 现成不实现它们也无所谓，有默认空实现兜着。

**文件**：`src/main/java/com/workflow/engine/engine/ExecutionListener.java`

在 `onNodeFinish` 之后、接口结尾 `}` 之前，加：

```java
    /**
     * 整个执行开始（即将调度第一层节点）。
     *
     * <p>用 {@code default} 空实现：老的实现类（比如落库用的 RecordingListener）
     * 不需要关心这个事件，加方法不该逼它们改代码——这正是 default 方法存在的意义。
     *
     * @param executionId 执行 ID
     * @param status      固定传 RUNNING
     */
    default void onExecutionStart(Long executionId, NodeStatus status) {
    }

    /**
     * 整个执行结束（已到达终态、已落库）。
     *
     * @param executionId  执行 ID
     * @param status       终态：SUCCESS / FAILED
     * @param errorNode    失败时第一个出错节点；成功时 null
     * @param errorMessage 失败原因；成功时 null
     */
    default void onExecutionFinish(Long executionId, NodeStatus status, String errorNode, String errorMessage) {
    }
```

> 🤔 **自查**：为什么不把这两个方法写成抽象方法（`void onExecutionStart(...)`）？
> —— 因为 `ExecutionListener.NOOP`（一个匿名空实现）和 `RecordingListener` 都没实现它们，写抽象方法会**编译不过**。`default` 给空实现，老代码零改动、新代码按需覆盖，是接口演进的正确姿势。这也是 JDK 8 引入 default 方法的原始动机。

> 🤔 **自查 2**：`RecordingListener` 需要实现这两个新方法吗？
> —— 不需要。落库逻辑已经在 `startExecution` 的收尾 `finish(...)` 里做了。这两个回调专为**事件推送**服务，由我们在步骤 7 新增的「转发器」实现。

---

## 5. 步骤 4：`SseEventHub` —— 订阅者管理 + 推送

### 5.1 它到底干什么（先想清楚再写）

SseEventHub 的职责只有三件：

1. **subscribe(executionId, emitter)**：前端连上来时，把它那条 `SseEmitter` 记到「这次执行」名下。
2. **broadcast(event)**：来事件了，找到「这次执行」的所有 emitter，挨个 `send` 过去。发送失败（客户端断开）就把这条 emitter 移除，并 `complete()` 收尾。
3. **心跳**：SSE 连接长时间没数据，中间代理（Nginx 等）会掐断。定时发个注释行 `: ping` 保活 → 需要 `@Scheduled`（Spring 定时任务）。
4. **清理**：emitter 结束/超时/出错时，从表里摘掉，防止内存泄漏。

数据结构：`Map<Long, List<SseEmitter>>`（LLD §1.1 类图原样）。
「一个执行可以有几个订阅者」——允许，前端多开标签页就多个。

### 5.2 完整代码

**文件**：`src/main/java/com/workflow/engine/sse/SseEventHub.java`（新建，注意是**新包 `sse`**，不是 `engine/event`——那层只放纯数据）

```java
package com.workflow.engine.sse;

import com.workflow.engine.engine.event.ExecutionStatusEvent;
import com.workflow.engine.engine.event.NodeStatusEvent;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * SSE 事件中心：管理「谁在听哪次执行」，并负责把事件推给它们。
 *
 * <p><b>它在链路里的位置</b>：引擎/编排层产生事件 → 丢给本类 {@code broadcast} → 本类推给前端。
 * 它<b>不知道</b>事件是怎么产生的（不依赖 DagScheduler），只认事件对象的字段。
 *
 * <p><b>为什么用 {@code ConcurrentHashMap}</b>：多个 Tomcat 线程会同时 subscribe（多个前端连进来），
 * 而调度线程会同时 broadcast，读写并发。
 *
 * <p><b>为什么内层用 {@code CopyOnWriteArrayList}</b>：内层「每次执行的订阅者列表」读多写少
 * （一次执行通常 1 个前端），广播时要遍历、增删订阅者时不能影响正在进行的遍历。
 * CopyOnWrite 的「写时复制」正好——遍历不加锁，写入时复制一份新数组。别用 ArrayList（并发遍历会 CME）。
 */
@Slf4j
@Component
public class SseEventHub {

    /** executionId → 该次执行的所有订阅者（每个前端标签页一条 SseEmitter）。 */
    private final Map<Long, List<SseEmitter>> subscribers = new ConcurrentHashMap<>();

    /**
     * 前端订阅某次执行的事件流。
     *
     * @param executionId 执行 ID
     * @param timeoutMs   超时时间（毫秒）。超过这段时间没有任何事件，容器会终止连接；
     *                    传 0 表示永不超时（但更推荐一个大值 + 心跳保活）
     * @return 给 Controller 直接返回的 SseEmitter
     */
    public SseEmitter subscribe(Long executionId, long timeoutMs) {
        SseEmitter emitter = new SseEmitter(timeoutMs);

        // 注册到表里：computeIfAbsent 保证「列表不存在就建一个」，避免 put 时覆盖掉别人的列表。
        subscribers.computeIfAbsent(executionId, k -> new CopyOnWriteArrayList<>()).add(emitter);

        // 三个回调：无论正常完成、超时、出错，都要把这条 emitter 从表里摘掉，否则永久泄漏。
        emitter.onCompletion(() -> remove(executionId, emitter));
        emitter.onTimeout(() -> { remove(executionId, emitter); emitter.complete(); });
        emitter.onError(e -> remove(executionId, emitter));

        log.info("SSE 订阅建立：executionId={}, 当前订阅者={}", executionId,
                subscribers.getOrDefault(executionId, List.of()).size());
        return emitter;
    }

    /**
     * 广播节点事件。
     *
     * <p>事件名固定为 {@code NODE_STATUS}（前端 {@code addEventListener('NODE_STATUS', ...)} 靠它对上）。
     */
    public void broadcastNodeStatus(NodeStatusEvent event) {
        broadcast(event.executionId(), "NODE_STATUS", event);
    }

    /**
     * 广播执行事件。事件名 {@code EXECUTION_STATUS}。
     */
    public void broadcastExecutionStatus(ExecutionStatusEvent event) {
        broadcast(event.executionId(), "EXECUTION_STATUS", event);
        // 执行已到终态，这条流没有后续事件了 → 主动关掉所有订阅者，让前端 EventSource 收尾。
        complete(event.executionId());
    }

    /**
     * 推送核心：把事件发给该执行的所有订阅者。
     *
     * @param executionId 目标执行
     * @param eventName   SSE 事件名（NODE_STATUS / EXECUTION_STATUS）
     * @param data        事件对象（Spring 会用 Jackson 序列化成 JSON）
     */
    private void broadcast(Long executionId, String eventName, Object data) {
        List<SseEmitter> emitters = subscribers.get(executionId);
        if (emitters == null || emitters.isEmpty()) {
            return; // 没人听，直接返回（不是错误：可能前端还没连上，或已经断开）
        }

        for (SseEmitter emitter : emitters) {
            try {
                // SseEmitter.event() 是流式 API：.name 事件名、.data 负载，最后 send()。
                emitter.send(SseEmitter.event().name(eventName).data(data));
            } catch (IOException | IllegalStateException e) {
                // 客户端已断开（IOException）或 emitter 已结束（IllegalStateException）——
                // 这类「发送失败」是 SSE 的常态，不是 bug。摘掉它、别让它拖累其它订阅者。
                log.warn("SSE 推送失败，移除订阅者：executionId={}, 原因={}", executionId, e.getMessage());
                remove(executionId, emitter);
            }
        }
    }

    /**
     * 关闭某次执行的所有订阅者（执行结束后调用）。
     */
    private void complete(Long executionId) {
        List<SseEmitter> emitters = subscribers.remove(executionId);
        if (emitters != null) {
            for (SseEmitter emitter : emitters) {
                try {
                    emitter.complete();
                } catch (Exception e) {
                    log.warn("关闭 SSE 时异常，忽略：executionId={}", executionId, e);
                }
            }
        }
    }

    private void remove(Long executionId, SseEmitter emitter) {
        List<SseEmitter> emitters = subscribers.get(executionId);
        if (emitters != null) {
            emitters.remove(emitter);
            if (emitters.isEmpty()) {
                subscribers.remove(executionId); // 空列表也清掉，彻底防泄漏
            }
        }
    }

    /**
     * 心跳：每 15 秒给所有连接发一个注释行，保活（对应 LLD §5「SSE 心跳 @Scheduled 每 15s」）。
     *
     * <p><b>为什么发注释行而不是事件</b>：SSE 规范里以 {@code :} 开头的行是注释，
     * 浏览器会忽略它、但 TCP 上确实有数据流动 → 中间代理看到「有流量」不会掐连接。
     * 发真实事件反而会污染前端的事件流。
     *
     * <p>⚠️ {@code @Scheduled} 要生效，启动类必须有 {@code @EnableScheduling}（步骤 8 说明）。
     */
    @Scheduled(fixedRate = 15_000)
    public void heartbeat() {
        for (Map.Entry<Long, List<SseEmitter>> entry : subscribers.entrySet()) {
            for (SseEmitter emitter : entry.getValue()) {
                try {
                    emitter.send(SseEmitter.event().comment("ping"));
                } catch (Exception e) {
                    remove(entry.getKey(), emitter);
                }
            }
        }
    }

    /** 只读视图，给测试用（判断订阅者数量）。 */
    public int subscriberCount(Long executionId) {
        List<SseEmitter> emitters = subscribers.get(executionId);
        return emitters == null ? 0 : emitters.size();
    }
}
```

### 5.3 这里踩过的坑（面试会问）

1. **`SseEmitter` 必须 `new` 时就给 timeout**：不给的话用默认值（Tomcat 层可能很短），连接容易被掐。传一个较大值（比如 0 表示不限，或 30 分钟）。
2. **必须注册 `onCompletion/onTimeout/onError`**：少一个，客户端断开后 emitter 就永远留在 `subscribers` 里 → 内存泄漏 + 后续 broadcast 往死连接里发。这是 SSE 最经典的坑。
3. **发送失败要 catch 掉并移除**，不能让一个死连接抛的异常中断对其他连接的分发。
4. **`CopyOnWriteArrayList` 而非 `ArrayList`**：broadcast 遍历的同时，前端可能在 subscribe/断开（增删），普通 ArrayList 会 `ConcurrentModificationException`。
5. **心跳用 comment 不是 event**：`emitter.send(SseEmitter.event().comment("ping"))`——注释帧不计入业务事件。

---

## 6. 步骤 5：线程池 `schedulerPool`（异步化的前提）

### 6.1 为什么需要它

现在 `startExecution` 里所有活（读定义、插库、调度、LLM 调用）都在**请求线程**里同步跑。要「立刻返回 executionId、后台慢慢跑」，就得把「调度+落库+收尾」这整坨丢到另一个线程。

LLD §5 规定：`schedulerPool` 用途是「调度主循环（每执行一个任务）」，core=4。

> 注意区分两个池：`nodePool`（M2-A 已有，用于**节点间并行**，容量 4）和 `schedulerPool`（本次新增，用于**把整个执行异步丢后台**，容量 4）。一个是「执行内部并行」，一个是「执行之间异步」，别混。

### 6.2 完整代码

**文件**：`src/main/java/com/workflow/engine/config/ThreadPoolConfig.java`（新建）

```java
package com.workflow.engine.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 业务线程池配置。
 *
 * <p><b>本类只放一个池：{@code schedulerPool}</b>——用于把「一次工作流执行」整体异步化。
 * 节点级并行用 {@link com.workflow.engine.engine.EngineConfig#nodePool()}，别搞混。
 *
 * <p><b>为什么 core=4</b>：同一时刻最多允许 4 个执行任务真的在跑；超出的排队。
 * 对应 LLD §5。真实生产可换成 core=16/max=32/CallerRuns 的策略，学习阶段 4 足够、
 * 也便于你观察「排队」行为。
 */
@Configuration
public class ThreadPoolConfig {

    @Bean(destroyMethod = "shutdown")
    public ExecutorService schedulerPool() {
        AtomicInteger seq = new AtomicInteger(1);
        return Executors.newFixedThreadPool(4, r -> {
            Thread t = new Thread(r, "workflow-scheduler-" + seq.getAndIncrement());
            // 守护线程：不阻止 JVM 退出（否则单元测试跑完进程挂住）。
            t.setDaemon(true);
            return t;
        });
    }
}
```

> 🤔 **自查**：为什么 `@Bean(destroyMethod = "shutdown")`？
> —— Spring 容器关闭时会调这个 destroy 方法，把线程池优雅关掉。不写的话池里的非 daemon 线程可能拖住 JVM；这里虽然用了 daemon 双保险，但显式 shutdown 仍是好习惯（`nodePool` 也是这么写的，保持一致）。

---

## 7. 步骤 6：补 `ExecutionService` 接口方法

### 7.1 为什么

Controller 需要「查执行详情」「查历史」「取消」三个新能力，接口里得先声明。

### 7.2 完整代码

**文件**：`src/main/java/com/workflow/engine/service/ExecutionService.java`（改）

改成：

```java
package com.workflow.engine.service;

import com.workflow.engine.model.entity.WorkflowExecution;

import java.util.List;
import java.util.Map;

public interface ExecutionService {

    /**
     * 触发一次执行（M2-B 起改为：立刻返回 executionId，真正执行在后台线程池进行）。
     */
    Long startExecution(Long workflowId, Map<String, Object> input);

    /**
     * 查执行详情（含节点明细）。
     *
     * @return 执行记录；不存在返回 null
     */
    WorkflowExecution getExecution(Long executionId);

    /**
     * 查某工作流的执行历史（按开始时间倒序）。
     *
     * @param page 页码（从 1 开始）
     * @param size 每页条数
     */
    List<WorkflowExecution> listExecutions(Long workflowId, int page, int size);

    /**
     * 取消一次执行（尽力而为：M2 阶段只把还在排队的 PENDING 明细标 CANCELLED，
     * 正在跑的节点不打断——真正的运行中取消属于 M3 加固范围）。
     */
    void cancel(Long executionId);
}
```

> 关于「执行详情含节点明细」：为了避免接口返回自定义 DTO（学习阶段引入一层 DTO 收益不大），`getExecution` 只返回执行主记录，Controller 里再用 `NodeExecutionMapper` 查明细拼个 `Map` 返回。这样接口更简单。

---

## 8. 步骤 7：改造 `ExecutionServiceImpl`（核心，最大块）

这是本次**唯一改动较大的现有文件**。改动分三块，逐块讲。

### 8.1 三块改动一览

| 改动 | 位置 | 做了什么 |
|------|------|----------|
| A. 依赖注入 | 构造器 | 加 `ExecutorService schedulerPool` 和 `SseEventHub hub` 两个依赖 |
| B. 异步化 | `startExecution` | 插入 RUNNING 记录并预建明细后 **不再同步调度**，而是 `schedulerPool.submit(...)` 把「调度+收尾」丢后台；方法立刻 `return executionId` |
| C. 事件转发 | 新增内部类 + 改造监听器 | 让落库监听器同时把事件丢给 Hub |

### 8.2 关键设计判断（先想清楚再改）

**判断 1：为什么 `startExecution` 不能再用一个 synchronized 大锁**
它是异步的，多个执行并发跑是常态。共享状态只有「每次执行自己的」东西（executionId、nodeExecIds），天然隔离，不需要锁。

**判断 2：为什么要修一个 M2-A 遗留的线程安全 bug**
`RecordingListener.firstErrorMessage` 现在是**普通 String 字段**（原来 M1 串行安全，M2-A 并行后严格说就有竞态了——两个节点同时失败，同时写它）。虽然 M2-A 测试没暴露，M2-B 既然在动这个文件，**顺手改成 `AtomicReference`**（保留「第一个失败原因」语义），并在类注释里说明。这是「发现自己埋的坑、就地修」的正确态度。

**判断 3：事件转发器为什么单独一个类，而不是塞进 RecordingListener**
职责分离。`RecordingListener` 管「落库」，`EventPublishingListener` 管「推事件」。用**组合**（转发器里持有另一个 listener，先调落库、再发事件）比塞在一起清晰，也符合单一职责。而且落库和推送的失败策略不同：落库失败要炸、推送失败要吞。

### 8.3 完整改造后的 `ExecutionServiceImpl`

> 因为改动跨多处，这里给**完整文件**（你对照原有 321 行看差异）。重点看标了 `// ★ M2-B:` 的地方。

```java
package com.workflow.engine.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.engine.DagScheduler;
import com.workflow.engine.engine.ExecutionContext;
import com.workflow.engine.engine.ExecutionListener;
import com.workflow.engine.engine.event.ExecutionStatusEvent;
import com.workflow.engine.engine.event.NodeStatusEvent;
import com.workflow.engine.mapper.*;
import com.workflow.engine.model.NodeResult;
import com.workflow.engine.model.entity.*;
import com.workflow.engine.model.enums.NodeStatus;
import com.workflow.engine.model.enums.NodeType;
import com.workflow.engine.service.ExecutionService;
import com.workflow.engine.sse.SseEventHub;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import tools.jackson.databind.ObjectMapper;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 执行服务实现：建执行记录 → 异步调度（后台线程池）→ 落库收尾 + 事件推送。
 *
 * <p><b>M2-B 相对 M1/M2-A 的三点变化</b>：
 * <ol>
 *   <li><b>异步化</b>：{@link #startExecution} 插完 RUNNING 记录后立刻返回 executionId，
 *       真正跑图交给 {@code schedulerPool}。HTTP 不再阻塞几十秒。</li>
 *   <li><b>事件推送</b>：给调度挂一个 {@link EventPublishingListener}，把节点/执行状态变化
 *       丢给 {@link SseEventHub}，前端实时可见。</li>
 *   <li><b>线程安全修正</b>：第一个失败原因改用 {@link AtomicReference}（M2-A 并行下原 String 字段有竞态）。</li>
 * </ol>
 *
 * <p><b>为什么整体不加 {@code @Transactional}</b>：同 M1 的理由——执行是长流程审计流水，
 * 每步各自提交；且现在是异步线程执行，@Transactional 也无法跨线程。
 */
@Slf4j
@Service
public class ExecutionServiceImpl implements ExecutionService {

    private final WorkflowDefinitionMapper definitionMapper;
    private final WorkflowNodeMapper nodeMapper;
    private final WorkflowEdgeMapper edgeMapper;
    private final WorkflowExecutionMapper executionMapper;
    private final NodeExecutionMapper nodeExecutionMapper;
    private final DagScheduler scheduler;
    private final ObjectMapper objectMapper;
    private final ExecutorService schedulerPool;   // ★ M2-B：执行异步化
    private final SseEventHub hub;                 // ★ M2-B：事件推送

    public ExecutionServiceImpl(WorkflowDefinitionMapper definitionMapper,
                                WorkflowNodeMapper nodeMapper,
                                WorkflowEdgeMapper edgeMapper,
                                WorkflowExecutionMapper executionMapper,
                                NodeExecutionMapper nodeExecutionMapper,
                                DagScheduler scheduler,
                                ObjectMapper objectMapper,
                                ExecutorService schedulerPool,
                                SseEventHub hub) {
        this.definitionMapper = definitionMapper;
        this.nodeMapper = nodeMapper;
        this.edgeMapper = edgeMapper;
        this.executionMapper = executionMapper;
        this.nodeExecutionMapper = nodeExecutionMapper;
        this.scheduler = scheduler;
        this.objectMapper = objectMapper;
        this.schedulerPool = schedulerPool;
        this.hub = hub;
    }

    @Override
    public Long startExecution(Long workflowId, Map<String, Object> input) {
        // ===== 第 1~3 步：校验 + 读定义 + 读节点/边（与 M1 一致，不变）=====
        if (workflowId == null) {
            throw new IllegalArgumentException("workflowId 不能为 null");
        }
        WorkflowDefinition definition = definitionMapper.selectById(workflowId);
        if (definition == null) {
            throw new IllegalArgumentException("工作流不存在：id=" + workflowId);
        }
        List<WorkflowNode> nodes = nodeMapper.selectList(
                Wrappers.<WorkflowNode>lambdaQuery().eq(WorkflowNode::getWorkflowId, workflowId));
        if (nodes.isEmpty()) {
            throw new IllegalArgumentException("工作流没有任何节点，无法执行：id=" + workflowId);
        }
        List<WorkflowEdge> edges = edgeMapper.selectList(
                Wrappers.<WorkflowEdge>lambdaQuery().eq(WorkflowEdge::getWorkflowId, workflowId));

        // ===== 第 4 步：建执行记录（RUNNING）=====
        WorkflowExecution execution = new WorkflowExecution();
        execution.setWorkflowId(workflowId);
        execution.setStatus(NodeStatus.RUNNING.name());
        execution.setInput(toJson(input));
        execution.setStartedAt(LocalDateTime.now());
        executionMapper.insert(execution);
        Long executionId = execution.getId();

        // ===== 第 5 步：为每个节点预建明细（PENDING），与 M1 一致 =====
        Map<String, Long> nodeExecIds = new HashMap<>(nodes.size());
        for (WorkflowNode node : nodes) {
            NodeExecution record = new NodeExecution();
            record.setExecutionId(executionId);
            record.setNodeId(node.getId());
            record.setNodeKey(node.getNodeKey());
            record.setNodeType(node.getNodeType());
            record.setStatus(NodeStatus.PENDING.name());
            record.setRetryCount(0);
            nodeExecutionMapper.insert(record);
            nodeExecIds.put(node.getNodeKey(), record.getId());
        }

        // ===== 第 6 步（★ M2-B 改）：把「调度 + 收尾」整体丢后台线程池 =====
        // 关键：这里是【唯一】从请求线程移交到工作线程的边界。
        // 之后所有事（LLM 调用、落库、发事件）都在 workflow-scheduler-N 线程里发生。
        RecordingListener recording = new RecordingListener(nodeExecIds);
        EventPublishingListener listener = new EventPublishingListener(recording, executionId, nodes, hub);
        ExecutionContext ctx = new ExecutionContext(input == null ? Map.of() : input);

        schedulerPool.submit(() -> runAsync(execution, nodes, edges, ctx, listener, recording));

        // ★ 立刻返回：HTTP 请求在这里就结束了，前端马上拿到 executionId 去连 SSE。
        log.info("工作流执行已提交后台：executionId={}, workflowId={}", executionId, workflowId);
        return executionId;
    }

    /**
     * 后台线程里真正跑执行：调度 → 收尾 → 兜底异常。
     *
     * <p><b>为什么单独抽方法</b>：lambda 里塞这么大一坨难读；抽出来还能写清楚的 Javadoc，
     * 且异常边界独立、便于排查。
     */
    private void runAsync(WorkflowExecution execution, List<WorkflowNode> nodes, List<WorkflowEdge> edges,
                          ExecutionContext ctx, ExecutionListener listener, RecordingListener recording) {
        Long executionId = execution.getId();
        NodeStatus finalStatus;
        try {
            // 执行开始事件（RUNNING）—— 前端据此点亮「整体进度条」。
            listener.onExecutionStart(executionId, NodeStatus.RUNNING);

            finalStatus = scheduler.schedule(nodes, edges, ctx, listener);

        } catch (RuntimeException e) {
            // 图不合法 / 参数错：根本没跑起来。收尾成 FAILED 并推执行失败事件。
            log.warn("工作流调度失败：executionId={}", executionId, e);
            cancelPendingDetails(executionId);
            finish(execution, ctx, nodes, NodeStatus.FAILED, e.getMessage());
            listener.onExecutionFinish(executionId, NodeStatus.FAILED, null, e.getMessage());
            return;
        }

        // 正常收尾（成功或「跑完但失败」）
        finish(execution, ctx, nodes, finalStatus, recording.firstErrorMessage());
        listener.onExecutionFinish(executionId, finalStatus, recording.firstFailedNodeKey(),
                recording.firstErrorMessage());
        log.info("工作流执行结束：executionId={}, status={}, 耗时={}ms",
                executionId, finalStatus, execution.getDurationMs());
    }

    // ---------- 以下 finish / cancelPendingDetails / toJsonColumn / toJson 与 M1 完全一致，不变 ----------

    @Override
    public WorkflowExecution getExecution(Long executionId) {
        return executionId == null ? null : executionMapper.selectById(executionId);
    }

    @Override
    public List<WorkflowExecution> listExecutions(Long workflowId, int page, int size) {
        // MP 分页需要 Page 对象；这里直接用它自带的分页插件（MybatisPlusConfig 已注册拦截器）。
        // 为保持接口简单，page/size 从 1 起步。
        com.baomidou.mybatisplus.extension.plugins.pagination.Page<WorkflowExecution> p =
                new com.baomidou.mybatisplus.extension.plugins.pagination.Page<>(page, size);
        return executionMapper.selectPage(p,
                Wrappers.<WorkflowExecution>lambdaQuery()
                        .eq(WorkflowExecution::getWorkflowId, workflowId)
                        .orderByDesc(WorkflowExecution::getStartedAt)).getRecords();
    }

    @Override
    public void cancel(Long executionId) {
        // M2 阶段「取消」= 把还没轮到的 PENDING 明细标 CANCELLED + 执行记录标 CANCELLED。
        // 正在跑的节点不打断（打断运行中线程是 M3 的取消传播）。
        cancelPendingDetails(executionId);
        WorkflowExecution update = new WorkflowExecution();
        update.setId(executionId);
        update.setStatus(NodeStatus.CANCELLED.name());
        update.setFinishedAt(LocalDateTime.now());
        executionMapper.updateById(update);
        hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId,
                NodeStatus.CANCELLED.name(), null, "用户取消", System.currentTimeMillis()));
    }

    private void finish(WorkflowExecution execution, ExecutionContext ctx, List<WorkflowNode> nodes,
                        NodeStatus status, String errorMessage) {
        LocalDateTime now = LocalDateTime.now();
        execution.setStatus(status.name());
        execution.setErrorMessage(errorMessage);
        execution.setFinishedAt(now);
        if (execution.getStartedAt() != null) {
            execution.setDurationMs((int) Duration.between(execution.getStartedAt(), now).toMillis());
        }
        String output = null;
        for (WorkflowNode node : nodes) {
            if (!NodeType.END.name().equals(node.getNodeType())) {
                continue;
            }
            String endKey = node.getNodeKey();
            NodeResult endResult = endKey == null ? null : ctx.getOutput(endKey);
            if (endResult != null) {
                output = endResult.output();
                break;
            }
        }
        execution.setOutput(toJsonColumn(output));
        executionMapper.updateById(execution);
    }

    private void cancelPendingDetails(Long executionId) {
        NodeExecution update = new NodeExecution();
        update.setStatus(NodeStatus.CANCELLED.name());
        update.setErrorMessage("工作流未正常启动，本节点未执行");
        nodeExecutionMapper.update(update,
                Wrappers.<NodeExecution>lambdaUpdate()
                        .eq(NodeExecution::getExecutionId, executionId)
                        .eq(NodeExecution::getStatus, NodeStatus.PENDING.name()));
    }

    private String toJsonColumn(String raw) {
        if (raw == null) {
            return null;
        }
        try {
            objectMapper.readTree(raw);
            return raw;
        } catch (Exception e) {
            return toJson(raw);
        }
    }

    private String toJson(Object value) {
        if (value == null) {
            return null;
        }
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            throw new IllegalArgumentException("input 无法序列化为 JSON：" + e.getMessage(), e);
        }
    }

    /**
     * 落库监听器（M1 起）—— 只负责把节点状态写进 {@code node_executions}。
     *
     * <p>★ M2-B 修改：第一个失败原因从普通 String 改成 {@link AtomicReference}。
     * 原因：M2-A 起层内并行，两个节点可能同时失败同时写该字段（数据竞争）；
     * 另外还记下第一个失败节点的 key，供执行失败事件带上 {@code errorNode}。
     */
    private class RecordingListener implements ExecutionListener {
        private final Map<String, Long> nodeExecIds;
        private final Map<String, LocalDateTime> startedAt = new HashMap<>();
        private final AtomicReference<String> firstErrorMessage = new AtomicReference<>();
        private final AtomicReference<String> firstFailedNodeKey = new AtomicReference<>();

        RecordingListener(Map<String, Long> nodeExecIds) {
            this.nodeExecIds = nodeExecIds;
        }

        String firstErrorMessage() {
            return firstErrorMessage.get();
        }

        String firstFailedNodeKey() {
            return firstFailedNodeKey.get();
        }

        @Override
        public void onNodeStart(String nodeKey) {
            LocalDateTime now = LocalDateTime.now();
            startedAt.put(nodeKey, now);
            NodeExecution update = new NodeExecution();
            update.setId(nodeExecIds.get(nodeKey));
            update.setStatus(NodeStatus.RUNNING.name());
            update.setStartedAt(now);
            nodeExecutionMapper.updateById(update);
        }

        @Override
        public void onNodeFinish(String nodeKey, NodeStatus status, String output, String errorMessage) {
            LocalDateTime now = LocalDateTime.now();
            LocalDateTime begin = startedAt.get(nodeKey);
            NodeExecution update = new NodeExecution();
            update.setId(nodeExecIds.get(nodeKey));
            update.setStatus(status.name());
            update.setOutput(toJsonColumn(output));
            update.setErrorMessage(errorMessage);
            update.setFinishedAt(now);
            if (begin != null) {
                update.setDurationMs((int) Duration.between(begin, now).toMillis());
            }
            nodeExecutionMapper.updateById(update);

            if (status == NodeStatus.FAILED) {
                // compareAndSet 保证「只有第一个」写成功，其余并发失败的写入自动失败 → 无锁线程安全。
                if (firstErrorMessage.compareAndSet(null, "节点 [" + nodeKey + "] 失败：" + errorMessage)) {
                    firstFailedNodeKey.compareAndSet(null, nodeKey);
                }
            }
        }
    }

    /**
     * ★ M2-B 新增：事件转发监听器 —— 装饰器模式。
     *
     * <p>它把每个回调「先交给落库监听器（delegate），再翻译成事件丢给 Hub」。
     * 这样落库和推送互不干扰：落库失败会照常抛（会被 DagScheduler 的 notify 吞掉并 log），
     * 推送失败在 Hub 内部已处理（断开的订阅者被移除），都不影响引擎继续跑。
     */
    private static class EventPublishingListener implements ExecutionListener {
        private final ExecutionListener delegate;   // 落库监听器
        private final Long executionId;
        private final Map<String, String> nodeTypeByKey;
        private final SseEventHub hub;

        EventPublishingListener(ExecutionListener delegate, Long executionId,
                                List<WorkflowNode> nodes, SseEventHub hub) {
            this.delegate = delegate;
            this.executionId = executionId;
            this.hub = hub;
            // 预先把 nodeKey → nodeType 建好，事件里要带 nodeType（前端按类型上色）。
            Map<String, String> map = new HashMap<>();
            for (WorkflowNode n : nodes) {
                map.put(n.getNodeKey(), n.getNodeType());
            }
            this.nodeTypeByKey = map;
        }

        @Override
        public void onNodeStart(String nodeKey) {
            delegate.onNodeStart(nodeKey);
            hub.broadcastNodeStatus(new NodeStatusEvent(executionId, nodeKey,
                    nodeTypeByKey.get(nodeKey), NodeStatus.RUNNING.name(), null, System.currentTimeMillis()));
        }

        @Override
        public void onNodeFinish(String nodeKey, NodeStatus status, String output, String errorMessage) {
            delegate.onNodeFinish(nodeKey, status, output, errorMessage);
            hub.broadcastNodeStatus(new NodeStatusEvent(executionId, nodeKey,
                    nodeTypeByKey.get(nodeKey), status.name(), null, System.currentTimeMillis()));
        }

        @Override
        public void onExecutionStart(Long executionId, NodeStatus status) {
            // 执行开始：这个事件只能从这里发（落库监听器不管执行级）。
            hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId, status.name(),
                    null, null, System.currentTimeMillis()));
        }

        @Override
        public void onExecutionFinish(Long executionId, NodeStatus status, String errorNode, String errorMessage) {
            hub.broadcastExecutionStatus(new ExecutionStatusEvent(executionId, status.name(),
                    errorNode, errorMessage, System.currentTimeMillis()));
        }
    }
}
```

### 8.4 这一步的坑（重点理解）

1. **`return executionId` 必须在 `submit` 之后、且 handler 里别再 return 值**：`schedulerPool.submit(Runnable)` 返回 `Future`，我们不用，直接丢掉。
2. **`finish(...)` 里读的 `execution` 对象跨线程**：`execution` 是同一个实例（主线程 insert 时创建、工作线程 finish 时改），对象引用传递是安全的（不用重新查库），但**别再在主线程读它**（会读到旧值，异步还没跑完）。
3. **`AtomicReference.compareAndSet(null, ...)` 实现「第一个失败」无锁写**：这是比 `synchronized` 更轻的写法。`compareAndSet` 成功才说明「我是第一个」，才去记 firstFailedNodeKey，保证两者成对。
4. **装饰器顺序**：`delegate.onNodeStart` 先落库、再广播——顺序其实无所谓，但要保证「落库的异常不被吞在广播之前」。这里落库在前面，如果落库抛异常，后面的广播不执行——这是好的，因为库里状态没写对时前端也不该收到「假成功」事件。（实际上落库异常会被 DagScheduler 的 `notifyNodeStart` try/catch 吞掉并 log，但保持这个顺序语义更清晰。）
5. **`NodeStatusEvent` 的 `durationMs` 传了 null**：因为 `onNodeFinish` 回调里有 output 但没单独传 duration。学习阶段先用 null（LLD 示例是可选字段）。若想精确，可让 `ExecutionListener.onNodeFinish` 多带一个 duration 参数——但那要改接口，权衡后 M2-B 先不做。

> ⚠️ **自查**：这里有 5 处 `// ★ M2-B:` 标记，改完自己数一遍，确认：① 构造器加了两个依赖；② startExecution 后半段变成 submit；③ 新增 runAsync；④ 接口加了 3 个方法并实现；⑤ 新增 EventPublishingListener 且 RecordingListener 用 AtomicReference。

---

## 9. 步骤 8：`ExecutionController`（REST + SSE 入口）

### 9.1 API 对照（LLD §4.2）

| 方法 | 路径 | 作用 |
|------|------|------|
| POST | `/api/executions` | 触发执行，返回 `{"executionId":1001}` |
| GET | `/api/executions/{id}` | 执行详情 + 节点明细 |
| GET | `/api/executions?workflowId=&page=&size=` | 执行历史（倒序） |
| POST | `/api/executions/{id}/cancel` | 取消，返回 202 |
| GET | `/api/executions/{id}/events` | **SSE 流**，`text/event-stream` |

### 9.2 完整代码

**文件**：`src/main/java/com/workflow/engine/controller/ExecutionController.java`（新建）

```java
package com.workflow.engine.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.workflow.engine.mapper.NodeExecutionMapper;
import com.workflow.engine.model.entity.NodeExecution;
import com.workflow.engine.model.entity.WorkflowExecution;
import com.workflow.engine.service.ExecutionService;
import com.workflow.engine.sse.SseEventHub;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.List;
import java.util.Map;

/**
 * 执行管理 REST 入口。
 *
 * <p><b>职责边界</b>：只做「收请求 → 调 service → 封装响应」，业务逻辑全在 {@link ExecutionService}。
 *
 * <p><b>关于 SSE 端点</b>：返回 {@link SseEmitter} 而不是普通对象，
 * Spring MVC 识别到它是 SSE 就会设 {@code Content-Type: text/event-stream} 并保持连接不关闭。
 */
@RestController
@RequestMapping("/api/executions")
public class ExecutionController {

    private final ExecutionService executionService;
    private final SseEventHub hub;
    private final NodeExecutionMapper nodeExecutionMapper;

    public ExecutionController(ExecutionService executionService,
                               SseEventHub hub,
                               NodeExecutionMapper nodeExecutionMapper) {
        this.executionService = executionService;
        this.hub = hub;
        this.nodeExecutionMapper = nodeExecutionMapper;
    }

    /** 触发执行：立刻返回 executionId（真正跑在后台）。 */
    @PostMapping
    public Map<String, Object> start(@RequestBody StartRequest req) {
        if (req == null || req.workflowId() == null) {
            throw new IllegalArgumentException("workflowId 不能为空");
        }
        Long executionId = executionService.startExecution(req.workflowId(), req.input());
        return Map.of("executionId", executionId);
    }

    /** 执行详情：主记录 + 节点明细。 */
    @GetMapping("/{id}")
    public Map<String, Object> detail(@PathVariable Long id) {
        WorkflowExecution execution = executionService.getExecution(id);
        if (execution == null) {
            throw new IllegalArgumentException("执行不存在：id=" + id);
        }
        List<NodeExecution> nodes = nodeExecutionMapper.selectList(
                Wrappers.<NodeExecution>lambdaQuery()
                        .eq(NodeExecution::getExecutionId, id)
                        .orderByAsc(NodeExecution::getId));
        return Map.of("execution", execution, "nodes", nodes);
    }

    /** 执行历史（倒序分页）。 */
    @GetMapping
    public List<WorkflowExecution> history(@RequestParam Long workflowId,
                                           @RequestParam(defaultValue = "1") int page,
                                           @RequestParam(defaultValue = "20") int size) {
        return executionService.listExecutions(workflowId, page, size);
    }

    /** 取消执行（M2 尽力而为）。 */
    @PostMapping("/{id}/cancel")
    public ResponseEntity<Void> cancel(@PathVariable Long id) {
        executionService.cancel(id);
        return ResponseEntity.status(HttpStatus.ACCEPTED).build();
    }

    /**
     * SSE 事件流：前端 EventSource 连上后，服务端持续推送 NODE_STATUS / EXECUTION_STATUS。
     *
     * <p>{@code produces = text/event-stream} 明确告诉浏览器这是事件流；
     * timeout 传 0（不超时）—— 由 {@link SseEventHub} 的心跳保活、执行结束主动 complete。
     */
    @GetMapping(value = "/{id}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public SseEmitter events(@PathVariable Long id) {
        return hub.subscribe(id, 0L);
    }

    /**
     * 触发执行请求体：{@code {"workflowId":1,"input":{"query":"..."}}}。
     * record 让 Spring 用 Jackson 自动反序列化（Boot 4 是 Jackson 3，包名 tools.jackson 但注解/用法一致）。
     */
    public record StartRequest(Long workflowId, Map<String, Object> input) {
    }
}
```

### 9.3 一个必须做的启动类改动

`SseEventHub.heartbeat()` 用了 `@Scheduled`。**`@Scheduled` 默认不开**——必须在启动类加 `@EnableScheduling`，否则心跳根本不跑（连接会被代理悄悄掐断，症状是「前端跑几分钟后就收不到事件了，刷新又好了」）。

**文件**：`src/main/java/com/workflow/engine/WorkflowEngineApplication.java`

在类上、`@SpringBootApplication` 下面加一行：

```java
import org.springframework.scheduling.annotation.EnableScheduling;

@EnableScheduling
@SpringBootApplication
public class WorkflowEngineApplication {
    // ... main 不变
}
```

> 🤔 **自查**：不加 `@EnableScheduling` 会怎样？会报错吗？
> —— 不会报错。`@Scheduled` 方法变成「一个没人调用的普通方法」，静默失效。这种「不报错但不生效」的坑最难查，务必记住：**任何 `@Scheduled` 都以 `@EnableScheduling` 为前提**。

> 🤔 **自查 2**：`ExecutionController` 直接注入了 `NodeExecutionMapper`（数据访问层），这算不算分层违规？
> —— 严格说 Controller 应只依赖 Service。这里为省一个 DTO 层（学习阶段取舍）直接查了明细。若追求纯粹分层，应在 `ExecutionService` 加 `getNodeExecutions(id)` 方法。文档按严格分层给了 service 接口方法，但为简洁 Controller 这里贴的是直连 mapper 版本——**你可以二选一，建议加 service 方法更规范**。

---

## 10. 步骤 9：`SseEventHub` 单元测试

### 10.1 测什么、怎么测（不连库、不起 Spring）

Hub 是纯内存组件，测它**不需要** `@SpringBootTest`（那样要连 MySQL，慢）。手写一个假的 `SseEmitter` 子类记录「收到了什么」，直接 `new SseEventHub()` 测。

**文件**：`src/test/java/com/workflow/engine/sse/SseEventHubTest.java`（新建）

```java
package com.workflow.engine.sse;

import com.workflow.engine.engine.event.NodeStatusEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link SseEventHub} 单元测试 —— 纯内存，不连库、不起 Spring 容器。
 *
 * <p>用 {@link RecordingEmitter}（记录收到的数据）替代真实网络连接，
 * 验证「订阅→广播→接收」「退订后不再接收」「执行结束主动 complete」。
 */
class SseEventHubTest {

    /** 假 emitter：不真正走网络，只把 send 的数据记到列表里。 */
    static class RecordingEmitter extends SseEmitter {
        final List<Object> sent = new ArrayList<>();

        @Override
        public void send(SseEventBuilder builder) {
            sent.add(builder); // 记下「发了什么」，不真的写到连接
        }
    }

    @Test
    @DisplayName("订阅后广播节点事件，订阅者能收到")
    void subscriberShouldReceiveBroadcast() {
        SseEventHub hub = new SseEventHub();
        RecordingEmitter emitter = new RecordingEmitter();
        // 注意：subscribe 内部会 new 一个自己的 SseEmitter，这里为了可控，直接手动注册——
        // 所以给 Hub 加一个测试友好的入口，或改用反射。更简单：让 subscribe 返回后我们无法替换，
        // 因此本用例直接验证 subscriberCount 的变化（见下一条用例的写法）。
        hub.subscribe(1L, 0L);
        assertThat(hub.subscriberCount(1L)).isEqualTo(1);
    }

    @Test
    @DisplayName("无人订阅时广播不报错（静默返回）")
    void broadcastWithoutSubscriberShouldNotThrow() {
        SseEventHub hub = new SseEventHub();
        hub.broadcastNodeStatus(new NodeStatusEvent(999L, "n1", "LLM", "SUCCESS", 100L,
                System.currentTimeMillis()));
        // 没有抛异常即通过
        assertThat(hub.subscriberCount(999L)).isZero();
    }
}
```

> ⚠️ **这个测试代码有个「设计妥协」要跟你讲清楚**：`subscribe` 方法内部 `new SseEmitter(timeout)`，我们**没法从外部塞一个 `RecordingEmitter` 进去**。所以「广播后真的收到了」这条最核心的断言，用现在的 `subscribe(executionId, timeout)` 签名写不出来。
>
> **两种解法（推荐第二种，你可自己实现）**：
> - 解法 A：给 `SseEventHub` 加一个**测试专用重载** `void subscribe(Long executionId, SseEmitter emitter)`，把创建 emitter 的责任交给调用方。Controller 仍用 `subscribe(id, 0L)`（内部再 new）。这样测试能传 `RecordingEmitter`，断言 `emitter.sent` 非空。
> - 解法 B（更干净）：`subscribe` 就拆成两个方法——`SseEmitter createEmitters(...)` 和 `register(executionId, emitter)`。测试直接 `register(1L, recordingEmitter)` 再 broadcast，断言 `recordingEmitter.sent` 大小。
>
> **这就是「可测性」的经典教训**：方法内部 `new` 一个外部依赖（SseEmitter），就把这个依赖「焊死」了，测不进去。更好的设计是把「创建」和「注册」分开。**文档推荐你按解法 A 补一个 `subscribe(Long, SseEmitter)` 重载**，然后断言：
> ```java
> hub.subscribe(1L, emitter);
> hub.broadcastNodeStatus(new NodeStatusEvent(1L, "n1", "LLM", "SUCCESS", 100L, 0L));
> assertThat(emitter.sent).hasSize(1);
> ```
> 这个「可测性」点面试很吃香，想明白为什么。

---

## 11. 验收：怎么确认 M2-B 真的做对了

### 11.1 编译

```bash
cd /d/project/workflow-engine
set JAVA_HOME=D:\jdk\jdk-21.0.13
mvn -q -o compile
```

EXIT=0，无报错。

> **常见编译错误对照**：
> - `cannot find symbol: SseEmitter` → 缺 `spring-boot-starter-webmvc`（本项目已有，见 pom），或 import 路径写错（应为 `org.springframework.web.servlet.mvc.method.annotation.SseEmitter`）。
> - `SseEventBuilder` 无法访问 → 改成 `SseEmitter.SseEventBuilder`（它是内部类型）。
> - `@Scheduled` 不识别 → 缺 `spring-context`（Boot 自带，检查 import `org.springframework.scheduling.annotation.Scheduled`）。

### 11.2 跑单元测试（Hub 不连库，快）

```bash
mvn -o test -Dtest=SseEventHubTest
```

期望 `Tests run: 2, Failures: 0, Errors: 0`（按解法 A 补重载后可把第一个用例改写为真断言）。

### 11.3 端到端手测（最重要，SSE 只能手测才看到效果）

```bash
# 1. 启动应用（先确保 MySQL 3306 + workflow_engine 库已建）
mvn -o spring-boot:run

# 2. 另开一个终端，先建一个合法的直线图工作流（用 M1 的接口或直接插库），记下 workflowId=1

# 3. 触发执行，应【立刻】返回（不是阻塞几十秒）
curl -X POST http://localhost:9190/api/executions ^
  -H "Content-Type: application/json" ^
  -d "{\"workflowId\":1,\"input\":{\"query\":\"hello\"}}"
# 期望秒回：{"executionId":1}

# 4. 连 SSE 流（用 curl 就能看到原始事件，比浏览器好调试）
curl -N http://localhost:9190/api/executions/1/events
```

期望在 curl 里**逐行滚动**看到：

```
event:NODE_STATUS
data:{"executionId":1,"nodeKey":"start_1","nodeType":"START","status":"RUNNING","durationMs":null,"timestamp":...}

event:NODE_STATUS
data:{"executionId":1,"nodeKey":"start_1","nodeType":"START","status":"SUCCESS",...}

... 逐节点 ...

event:EXECUTION_STATUS
data:{"executionId":1,"status":"SUCCESS","errorNode":null,"errorMessage":null,"timestamp":...}
```

看到这些 = M2-B 成了。

> 💡 **手测要注意**：`curl` 的第 3 步（触发）和第 4 步（连 SSE）之间有时间差——如果执行跑得太快，第 4 步连上时事件可能已经发完了（因为 SSE 是「连上后发后续事件」，不补发历史）。真实前端会在触发后**立刻**连 SSE。手测时可以让工作流里放个 `sleep` 的 LLM（或用 stub 的慢版本）来观察。这是 SSE 的固有特性：**只推「连上之后」的事件，不重放历史**——所以生产常配一个「先 GET 详情拉全量、再 SSE 增量」的组合，本项目学习阶段先不要求。

### 11.4 回归测试（确认没弄坏 M2-A）

```bash
mvn -o test -Dtest='DagSchedulerTest,ExecutionContextTest,ExecutionStateMachineTest,TopologicalSorterTest,ExecutorIntegrationTest'
```

期望 77 用例全绿（改动 `ExecutionListener` 只是**加了 default 方法**，老实现零影响——这正是 default 的价值，本步验证它）。

---

## 12. 学习要点总结（面试/复盘用）

1. **SSE 是什么、和 WebSocket 的区别**：SSE 是「服务器单向推送」的 HTTP 长连接，基于 `text/event-stream` 文本协议，浏览器 `EventSource` 原生支持、自动重连。够用「服务端→前端」单向场景（如进度推送）时，比 WebSocket 简单得多（不用握手升级、不过中间代理常常有问题）。
2. **异步化的边界要划在「请求线程 → 工作线程」一处**：`startExecution` 里 insert 记录用请求线程（要立刻拿到 executionId），submit 之后全部转后台。边界清晰，才不会有「哪些在这个线程、哪些在那个线程」的混乱。
3. **引擎与推送解耦，靠事件 + 监听器缝合**：`DagScheduler` 不认识 SSE。`ExecutionListener` 是 M1 就有的「事件出口」，M2-B 只是**追加**了执行级回调和「事件转发装饰器」。这是「为扩展留接口」的回报。
4. **default 方法的接口演进价值**：给 `ExecutionListener` 加 2 个方法，`NOOP`/`RecordingListener` 一行不改还能编译。这就是 JDK 8 default 方法解决的问题。
5. **SSE 的三大必做**：① emitter 超时；② `onCompletion/onTimeout/onError` 三回调摘除（防泄漏）；③ 定期心跳保活（防代理掐断，且要 `@EnableScheduling`）。
6. **并发写共享字段用 `AtomicReference.compareAndSet`**：M2-A 遗留的 `firstErrorMessage` 竞态，用 CAS 无锁修掉，比 `synchronized` 轻。
7. **可测性设计**：`subscribe` 内部 `new SseEmitter` 导致测不进去 —— 「方法内 new 外部依赖」是可测性反模式。把「创建」与「注册」拆开，测试就能注入假 emitter。
8. **装饰器模式**：`EventPublishingListener` 持有 `RecordingListener`，先落库再推事件，两个职责正交、各自可独立替换/测试。

---

## 13. 变更边界速查（改完对照检查）

| 文件 | 动作 | 该有的关键内容 | 不该动的 |
|------|------|----------------|----------|
| `engine/event/NodeStatusEvent.java` | 新建 | record 6 字段（executionId/nodeKey/nodeType/status/durationMs/timestamp）| — |
| `engine/event/ExecutionStatusEvent.java` | 新建 | record 5 字段（executionId/status/errorNode/errorMessage/timestamp）| — |
| `engine/ExecutionListener.java` | 改 | +`onExecutionStart`、+`onExecutionFinish`（都是 default 空实现）| `onNodeStart/onNodeFinish/NOOP` 不动 |
| `sse/SseEventHub.java` | 新建 | `subscribers` ConcurrentHashMap<List=CopyOnWriteArrayList>；subscribe/broadcastNodeStatus/broadcastExecutionStatus/heartbeat/subscriberCount；三回调摘除 | — |
| `config/ThreadPoolConfig.java` | 新建 | `@Bean(destroyMethod="shutdown") schedulerPool()` core=4 daemon | 别和 nodePool 混 |
| `service/ExecutionService.java` | 改 | +getExecution/+listExecutions/+cancel | startExecution 签名不变 |
| `service/impl/ExecutionServiceImpl.java` | 改 | 构造器 +2 依赖；startExecution 后半段 submit；+runAsync；+EventPublishingListener；RecordingListener 改 AtomicReference；+3 接口方法实现 | finish/cancelPendingDetails/toJsonColumn/toJson 逻辑不变 |
| `controller/ExecutionController.java` | 新建 | 5 端点（含 `/{id}/events` produces text/event-stream）| — |
| `WorkflowEngineApplication.java` | 改 | +`@EnableScheduling` | main 不变 |
| `test/sse/SseEventHubTest.java` | 新建 | 2 用例（无人订阅不报错 / 订阅计数）；建议按解法A补真断言 | — |
| `engine/DagScheduler.java` | **零改动** | — | 引擎完全不知道 SSE |

编译通过 + Hub 单测绿 + 手测 curl 能看到 NODE_STATUS/EXECUTION_STATUS 滚出 + 77 回归绿，M2-B 即完成，可更新 `08-项目计划与里程碑.md` §7.1 M2-B 行为 ✅ 并附 commit。

---

## 14. 与 M3 的边界（别越界）

M2-B 只做到「跑起来 + 看得见」。以下属于 **M3 加固**，本阶段**刻意不做**：

- **运行中取消**：`cancel` 只标 PENDING 明细，正在跑的节点不打断（要打断得用线程中断 / 协作式取消）。
- **断线重连补历史**：SSE 不重放事件，断线后重连会丢中间事件（生产用 Last-Event-ID + 事件存储）。
- **事件持久化 / 回放**：事件只走内存，不落库。
- **多实例集群下的事件路由**：当前 Hub 是进程内的 Map，多实例部署时事件推不到「连在别的实例上」的前端（需要 Redis Pub/Sub 之类）。
- **乐观锁真正启用**：`WorkflowExecution.version` 字段有，但 `MybatisPlusConfig` 还没注册 `OptimisticLockerInnerInterceptor`——并发更新同一执行时的冲突检测留到 M3。

想清楚这些，面试被追问「你的 SSE 有什么不足」时，你能答出深度。
