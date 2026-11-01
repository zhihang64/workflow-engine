# 04 · 详细设计说明书（LLD）

> **文档编号**：WFE-LLD-2026-001
> **版本**：v1.2
> **日期**：2026-10-22
> **上游依据**：03-HLD v1.0

---

## 1. 类与协作设计

### 1.1 核心类图

```mermaid
classDiagram
    class WorkflowEngine {
        <<interface>>
        +startExecution(workflowId, input) Long
        +cancelExecution(executionId) void
    }
    class DagScheduler {
        -nodeExecutorRegistry: Map~NodeType, NodeExecutor~
        -stateMachine: ExecutionStateMachine
        -publisher: ExecutionEventPublisher
        +schedule(DagGraph, input) ExecutionResult
        -executeLevel(nodes, ctx) List~CompletableFuture~
    }
    class NodeExecutor {
        <<interface>>
        +type() NodeType
        +execute(NodeContext) NodeResult
    }
    class LlmExecutor
    class HttpExecutor
    class ConditionExecutor
    class ExecutionStateMachine {
        +transfer(current, target) void
        +canTransfer(current, target) boolean
    }
    class ExecutionContext {
        -globalInput: Map
        -nodeOutputs: Map~nodeKey, NodeResult~
        +render(template) String
    }
    class ParallelOrchestrator {
        -executorPool: ExecutorService
        +runAllConcurrently(tasks) List~NodeResult~
    }
    class SseEventHub {
        -subscribers: Map~Long, List~SseEmitter~~
        +subscribe(executionId, emitter) void
        +broadcast(event) void
    }

    WorkflowEngine <|.. DagScheduler
    NodeExecutor <|.. LlmExecutor
    NodeExecutor <|.. HttpExecutor
    NodeExecutor <|.. ConditionExecutor
    DagScheduler o-- NodeExecutor : 注册表
    DagScheduler --> ExecutionStateMachine
    DagScheduler --> ParallelOrchestrator
    DagScheduler --> SseEventHub : 仅发事件
    LlmExecutor ..> SseEventHub : 不依赖
```

### 1.2 状态机设计

```mermaid
stateDiagram-v2
    [*] --> PENDING: 触发执行
    PENDING --> RUNNING: 引擎取走调度
    RUNNING --> SUCCESS: 全部节点成功
    RUNNING --> FAILED: 任一节点失败/超时/重试耗尽
    RUNNING --> CANCELLED: 用户取消
    PENDING --> CANCELLED: 用户取消
    SUCCESS --> [*]
    FAILED --> [*]
    CANCELLED --> [*]
```

**节点级状态**：`PENDING → RUNNING → SUCCESS | FAILED | SKIPPED | CANCELLED`

| 跃迁                            | 合法性规则                                                         |
|---------------------------------|--------------------------------------------------------------------|
| SUCCESS/FAILED/CANCELLED → 任意 | ❌ 终态不可变（stateMachine 抛 `IllegalStateTransitionException`） |
| PENDING → SKIPPED               | ✅ 条件分支未走的路径                                              |
| RUNNING → RUNNING               | ❌ 幂等防重（乐观锁版本号，见 §2.6）                               |

### 1.3 调度主循环（伪代码）

```
schedule(graph, input):
    levels = topologicalLevels(graph)     // Kahn 分层
    ctx = new ExecutionContext(input)
    for level in levels:
        futures = level.map(node -> supplyAsync(() -> runNode(node, ctx), pool))
        results = allOf(futures).join()
        if anyFailed(results):
            cancelRemaining(); return FAILED    // 快速失败
    return SUCCESS

runNode(node, ctx):
    stateMachine.transfer(node, RUNNING)
    publishEvent(NodeStatusEvent)
    try:
        input  = ctx.render(node.config.template)   // 变量插值
        output = registry[node.type].execute(...)
        stateMachine.transfer(node, SUCCESS)
    catch e:
        retry 按 backoff 策略（FR-EXE-09）
        最终失败 → transfer(FAILED), throw NodeExecutionException
```

**拓扑分层算法**（现有 TopologicalSort 的升级版）：Kahn 每轮取 **全部**入度为 0 的节点作为一层，输出 `List<List<String>>`
；层与层之间串行、层内并行。

---

## 2. 数据库设计

### 2.1 ER 图

```mermaid
erDiagram
    workflow_definitions ||--|{ workflow_nodes : "1:N"
    workflow_definitions ||--|{ workflow_edges : "1:N"
    workflow_definitions ||--o{ workflow_executions : "1:N"
    workflow_executions ||--|{ node_executions : "1:N"
    workflow_nodes ||--o{ node_executions : "1:N"
```

### 2.2 表清单（已落地，与 schema.sql 一致）

| 表                   | 职责                               | 关键约束                                                     |
|----------------------|------------------------------------|--------------------------------------------------------------|
| workflow_definitions | 工作流元数据 + 状态机              | `idx_status` 支撑列表过滤                                    |
| workflow_nodes       | 节点定义 + config(JSON) + 画布坐标 | `uk_workflow_node_key(workflow_id, node_key)` 保证节点键唯一 |
| workflow_edges       | 连线 + 条件端口                    | 外键级联删除                                                 |
| workflow_executions  | 执行实例                           | `idx_workflow_id`, `idx_status`                              |
| node_executions      | 节点执行明细（追加型）             | `idx_execution_id`                                           |

### 2.3 已有字段补充建议（v1.0 开发中落地）

```sql
-- workflow_executions 增加幂等与版本控制
ALTER TABLE workflow_executions
    ADD COLUMN version INT NOT NULL DEFAULT 0 COMMENT '乐观锁版本号';

-- node_executions 增加重试信息
ALTER TABLE node_executions
    ADD COLUMN retry_count INT NOT NULL DEFAULT 0 COMMENT '已重试次数';

-- 节点超时/重试配置位于 workflow_nodes.config JSON 内：
-- {"timeoutMs":30000, "maxRetry":0, "backoffBase":500, ...类型专属字段}
```

### 2.4 config JSON Schema（按节点类型）

```jsonc
// LLM 节点
{ "model": "deepseek-chat", "promptTemplate": "总结以下内容：{{node_1}}", "temperature": 0.7 }

// HTTP 节点
{ "method": "POST", "url": "https://api.example.com/v1/x",
  "headers": {"Authorization": "Bearer ${env:EXAMPLE_KEY}"},
  "bodyTemplate": "{\"text\":\"{{node_1}}\"}" }

// CONDITION 节点
{ "expression": "{{node_2}}.length() > 100" }   // truePort/falsePort 走 edge.source_port
```

### 2.5 索引与查询路径对照

| 高频查询                             | 命中索引                                          |
|--------------------------------------|---------------------------------------------------|
| 执行详情页按 execution_id 查节点记录 | `idx_execution_id`                                |
| 列表页按 workflow_id 查执行历史      | `idx_workflow_id`                                 |
| 发布校验读全图                       | `uk_workflow_node_key` + `idx_workflow_id` 各一次 |

### 2.6 并发一致性

- **执行状态更新**：乐观锁 `UPDATE ... SET status=?, version=version+1 WHERE id=? AND version=?`，失败重试 3 次
- **取消与执行的竞态**：CANCELLED 写入前先抢版本号；引擎侧每次状态跃迁都带版本检查，落后者放弃写入

---

## 3. 算法详细设计

### 3.1 Kahn 分层拓扑排序

```
输入：nodes[N], edges[M]
输出：List<List<NodeKey>> levels

1. adj: Map<node, List<target>>；inDegree: Map<node, int>
2. level = [所有 inDegree==0 的节点]
3. while level 非空:
      levels.add(level)
      next = []
      for node in level:
          for t in adj[node]:
              if --inDegree[t] == 0: next.add(t)
      level = next
4. if 汇总节点数 < N: 抛 CyclicGraphException（FR-DEF-06）
```

复杂度 O (V+E)。 **条件分支处理**：CONDITION 求值后，只对被选中端口（source_port ∈ {true,false}）的出边递减入度；另一侧分支及其后裔若始终无法归零，统一标
SKIPPED（扫描剩余节点）。

### 3.2 变量插值（TemplateRenderer）

- 语法：`{{nodeKey}}` 或 `{{nodeKey.jsonpath}}`（如 `{{node_2.title}}`）
- 实现：正则 `\{\{([\w.]+)\}\}` → 查 `ExecutionContext.nodeOutputs`；
- 未命中引用：启动时校验（引用的节点必须是上游），运行期命中失败抛 `MissingReferenceException`

### 3.3 重试与退避

```
attempt = 0; maxRetry = config.maxRetry
do:
    try: return executor.execute(ctx)
    catch e:
        if attempt >= maxRetry: throw
        sleep(backoffBase * 2^attempt)   // 500ms → 1s → 2s
        attempt++
```

超时通过 `CompletableFuture.orTimeout(config.timeoutMs)` 实现，超时与异常统一进重试计数。

---

## 4. REST API 契约

统一响应体：`{ "code": 200, "message": "ok", "data": {...} }`。完整 schema 由 springdoc 生成（`/v3/api-docs` + Swagger UI）。

### 4.1 定义管理（实现待重写）

> ⚠️ **状态（2026-10-22 核实）**：本节的 URI 是**目标态契约**。M0「从零重写」已移除旧骨架的
> `WorkflowController` / `WorkflowService`，当前 `controller/` 与 `service/impl/` 下**只有
> `package-info.java`，业务代码 0%**——现在直接调这些接口会返回 404。REST 层排在 TODO 20 之后。

| 方法   | 路径                                 | 说明                     |
|--------|--------------------------------------|--------------------------|
| POST   | `/api/workflows`                     | 创建（事务）             |
| GET    | `/api/workflows`                     | 列表                     |
| GET    | `/api/workflows/{id}`                | 详情（含节点+连线）      |
| PUT    | `/api/workflows/{id}/status?status=` | 发布/归档（带 DAG 校验） |
| PUT    | `/api/workflows/{id}/name`           | 改名                     |
| DELETE | `/api/workflows/{id}`                | 删除（有执行记录时 409） |

### 4.2 执行管理（待开发）

| 方法 | 路径                                      | 请求体                                     | 响应                   |
|------|-------------------------------------------|--------------------------------------------|------------------------|
| POST | `/api/executions`                         | `{"workflowId":1,"input":{"query":"..."}}` | `{"executionId":1001}` |
| GET  | `/api/executions/{id}`                    | —                                          | 执行详情+节点明细      |
| GET  | `/api/executions?workflowId=&page=&size=` | —                                          | 执行历史（倒序）       |
| POST | `/api/executions/{id}/cancel`             | —                                          | 202                    |
| GET  | `/api/executions/{id}/events`（SSE）      | —                                          | `text/event-stream`    |

### 4.3 SSE 事件负载

```jsonc
// event: NODE_STATUS
{ "executionId": 1001, "nodeKey": "node_3", "nodeType": "LLM",
  "status": "SUCCESS", "durationMs": 2310, "timestamp": 1760000000000 }

// event: EXECUTION_STATUS
{ "executionId": 1001, "status": "FAILED",
  "errorNode": "node_3", "errorMessage": "LLM timeout" }
```

### 4.4 错误码表（节选）

| code | HTTP | 场景                               |
|------|------|------------------------------------|
| 1001 | 400  | 参数校验失败                       |
| 1002 | 400  | DAG 校验失败（有环/多入口/不连通） |
| 1003 | 404  | 工作流/执行不存在                  |
| 1004 | 409  | 非法状态跃迁 / 有执行记录的删除    |
| 2001 | 500  | 引擎内部错误                       |
| 2002 | 504  | 节点超时（信息在执行详情中）       |

### 4.5 实现状态对照（2026-10-22 实测）

| 层 | 目标类 | 当前状态 |
|----|--------|----------|
| Controller | `WorkflowController` / `ExecutionController` | ⬜ 未实现（仅 `controller/package-info.java`） |
| Service | `WorkflowService` / `ExecutionService` | 🟡 部分实现：`ExecutionService`（`ExecutionServiceImpl`）✅ 已实现；`WorkflowService` ⬜ 未实现 |
| 引擎 | `DagScheduler` / `TopologicalSorter` / `ExecutionContext` / `ExecutionStateMachine` | ✅ 已实现 |
| 执行器 | `StartExecutor` / `EndExecutor` / `LlmExecutor` | ✅ 已实现 |
| 外部端口 | `LlmClient` / `StubLlmClient` | ✅ 已实现（stub 由 `llm.stub-enabled: true` 启用） |
| 持久化 | 5 实体 + 4 Mapper + `schema.sql` | ✅ 已实现；**落库调用（TODO 20）尚未接** |
| SSE | `SseEventHub` | ⬜ 未实现（M2-B） |

> 因此**当前可验证的能力是「DAG 调度 + 三执行器 + 执行落库（M1-D 已完成）」**，尚不含 HTTP 入口。
> 单元/集成测试 81 例全绿（`mvn test`，JDK 21.0.13）。

---

## 5. 线程模型

| 池                   | 用途                         | 参数（初值）                                                      |
|----------------------|------------------------------|-------------------------------------------------------------------|
| Tomcat 工作线程池    | HTTP 请求                    | 默认 200                                                          |
| `engineExecutorPool` | 节点并行执行                 | core=16, max=32, queue=0（SynchronousQueue），拒绝策略 CallerRuns |
| `schedulerPool`      | 调度主循环（每执行一个任务） | core=4                                                            |
| SSE 心跳             | 保活探测                     | Spring `@Scheduled` 每 15s                                        |

**隔离原则**：LLM 慢调用只占用 `engineExecutorPool`，Web 请求响应永不排队在节点之后。

---

## 6. 时序图（核心链路：触发执行 → 并行 → SSE）

```mermaid
sequenceDiagram
    actor U as 用户
    participant C as ExecutionController
    participant S as ExecutionService
    participant D as DagScheduler
    participant O as ParallelOrchestrator
    participant E as LlmExecutor
    participant H as HttpExecutor
    participant DB as MySQL
    participant Hub as SseEventHub

    U->>C: POST /api/executions
    C->>S: startExecution(workflowId, input)
    S->>DB: INSERT workflow_executions (PENDING)
    S->>D: schedule(graph, input)  (异步提交 schedulerPool)
    S-->>U: 返回 executionId
    D->>DB: 状态 → RUNNING（乐观锁）
    D->>O: executeLevel([llm, http])   // 第 2 层并行
    par 分支 A
        O->>E: execute()
        E->>DB: node_executions 记录 (RUNNING→SUCCESS)
        E->>Hub: publish(NODE_STATUS)
    and 分支 B
        O->>H: execute()
        H->>DB: node_executions 记录
        H->>Hub: publish(NODE_STATUS)
    end
    O-->>D: 层结果汇聚
    D->>D: 下一层调度（END）
    D->>DB: 状态 → SUCCESS + output
    D->>Hub: publish(EXECUTION_STATUS)
    Hub-->>U: SSE 推送（浏览器端实时收到）
```

---

## 7. 日志与可观测性

- **traceId**：每次执行生成 `exec-{executionId}`，MDC 注入，所有相关日志携带
- **节点耗时**：`node_executions.duration_ms` + INFO 日志 `node finished: key={}, type={}, cost={}ms`
- **脱敏**：`LogSanitizer` 过滤 config 中的 `Authorization/apiKey` 字段

---

## 变更记录

| 版本 | 日期       | 变更内容 | 作者 |
|------|------------|----------|------|
| v1.0 | 2026-09-14 | 初版     | 周   |
| v1.1 | 2026-09-15 | 状态标注更正：§4.1「定义管理（已实现）」改为「实现待重写」——M0 从零重写已移除旧骨架代码（备份 tag `backup/skeleton-v0.1`），避免"看着文档以为接口能用"；§2.3 标题由「补充建议」改为「已并入 schema.sql 初始 DDL」（字段已直接落在建表语句里，无需再执行 ALTER） | 周   |
| v1.2 | 2026-10-22 | **补正 v1.1 的实际遗漏**：v1.1 变更记录声称已把 §4.1 改为「实现待重写」，但标题一直没改，本次真正落到标题并加状态说明；新增 **§4.5 实现状态对照**，逐层标注 Controller / Service / 引擎 / 执行器 / 持久化 / SSE 的真实进度 | 周   |
