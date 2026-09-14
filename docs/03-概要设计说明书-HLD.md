# 03 · 概要设计说明书（HLD）

> **文档编号**：WFE-HLD-2026-001
> **版本**：v1.0
> **日期**：2026-09-14
> **上游依据**：02-SRS v1.0

---

## 1. 设计目标与原则

| 原则                | 在本项目中的落地方式                                                                                                       |
|---------------------|----------------------------------------------------------------------------------------------------------------------------|
| **高内聚**          | 每个包只做一个事：`controller` 只做协议转换，`engine` 只做调度，`executor` 只做单节点执行                                  |
| **低耦合**          | 依赖方向单一向下（Controller → Service → Engine → Executor）；引擎不 import 任何具体节点实现类，只依赖 `NodeExecutor` 接口 |
| **开闭原则（OCP）** | 新增节点类型 = 新增一个 `NodeExecutor` 实现类，Spring 自动装配进注册表，**引擎零改动**                                     |
| **单一职责（SRP）** | 调度（谁先执行）与执行（怎么执行）分离：`DagScheduler` 不关心 LLM 细节，`LlmExecutor` 不关心图结构                         |
| **依赖倒置（DIP）** | 高层模块（引擎）依赖抽象（接口），低层模块（LLM/HTTP 实现）依赖同一抽象                                                    |

### 1.1 分层总则

```
协议层（Controller） → 业务层（Service） → 领域层（Engine 调度/状态机） → 基础设施层（Executor/Mapper/Redis）
```

**禁止**：跨层调用（Controller 直接调 Mapper）、反向依赖（Engine 依赖 Controller）、层内横向乱调（LlmExecutor 依赖
HttpExecutor）。

---

## 2. 系统架构

### 2.1 总体架构图

```mermaid
flowchart TB
    subgraph Client["客户端层"]
        API[REST 客户端]
        SSE[SSE 订阅者]
    end

    subgraph Presentation["表现层 com.workflow.engine.controller"]
        WC[WorkflowController<br/>定义 CRUD]
        EC[ExecutionController<br/>触发/查询/取消]
        SC[WorkflowSseController<br/>进度订阅]
    end

    subgraph Business["业务层 com.workflow.engine.service"]
        WDS[WorkflowDefinitionService<br/>定义管理/发布校验]
        WES[WorkflowExecutionService<br/>执行入口/观测查询]
    end

    subgraph Domain["引擎领域层 com.workflow.engine.engine"]
        SCH[DagScheduler<br/>拓扑分层调度]
        SM[ExecutionStateMachine<br/>状态机]
        CTX[ExecutionContext<br/>共享上下文]
        ORCH[ParallelOrchestrator<br/>并行编排]
    end

    subgraph Infra["基础设施层"]
        subgraph Executor["节点执行器 com.workflow.engine.executor"]
            NE[NodeExecutor 接口]
            LLME[LlmExecutor]
            HTTPE[HttpExecutor]
            CONDE[ConditionExecutor]
        end
        MAPPER[Mapper 持久化]
        SSEHUB[SseEventHub<br/>事件广播]
        REDIS[(Redis)]
        DB[(MySQL)]
    end

    API --> WC & EC
    SSE --> SC
    WC --> WDS
    EC --> WES
    WES --> SCH
    SCH --> ORCH
    SCH <--> SM
    SCH --> CTX
    ORCH --> NE
    NE -.实现.-> LLME & HTTPE & CONDE
    SCH --> MAPPER
    SCH --> SSEHUB
    SSEHUB --> SC
    MAPPER --> DB
    SSEHUB -.可选.-> REDIS
```

### 2.2 模块职责矩阵

| 模块                | 职责                                      | 明确不做的事                |
|---------------------|-------------------------------------------|-----------------------------|
| controller          | 协议转换、参数校验、统一响应              | 不写业务逻辑、不直接访问 DB |
| service             | 用例编排（创建工作流 = 校验+落库+发事件） | 不做图算法、不发 HTTP       |
| engine.scheduler    | 拓扑分层、就绪队列推进、并行编排          | 不知道 LLM/HTTP 的存在      |
| engine.statemachine | 状态合法性校验与跃迁                      | 不触发副作用                |
| executor.*          | 单节点类型的执行细节                      | 不知道自己在图中的位置      |
| mapper              | 数据访问                                  | 无业务逻辑                  |

---

## 3. 核心设计决策（ADR 摘要）

### ADR-01：调度模型 —— 分层就绪队列 vs 递归 DFS

**选择：分层就绪队列（Kahn 变体）。**

- 递归 DFS 实现简单，但天然串行且栈深不可控；
- Kahn 分层后， **同层节点天然可并行**，直接把每一批丢给 `CompletableFuture.allOf`，与 FR-EXE-03 对齐；
- 环检测是 Kahn 的免费副产品（结果数 < 节点数 ⇒ 有环），FR-DEF-06 直接受益。

### ADR-02：节点扩展机制 —— 策略模式 + Spring 自动注册

```java
public interface NodeExecutor {
    NodeType type();                                    // 身份声明
    NodeResult execute(NodeContext ctx) throws Exception; // 执行
}
```

- 引擎启动时，Spring 注入 `List<NodeExecutor>`，按 `type()` 构建 `Map<NodeType, NodeExecutor>` 注册表；
- **新增节点 = 新增实现类**，满足 NFR-MAINT-01；
- 拒绝了 if-else 分发（每加节点都要改引擎，违反 OCP）。

### ADR-03：并行模型 —— CompletableFuture + 独立线程池

- 引擎专用线程池（核心 16，与 Tomcat 工作线程隔离），避免 LLM 慢调用拖垮 Web 线程；
- `allOf(...).join()` 汇聚同层结果，任一失败短路取消；
- 不用 ParallelStream（无法控制池、无法超时）。

### ADR-04：进度推送 —— SseEventHub 广播

- `SseEventHub` 维护 `Map<executionId, List<SseEmitter>>`；
- 引擎节点状态变更 → 发布 `NodeStatusEvent` → Hub 广播到该执行的全部订阅者；
- **引擎与 SSE 解耦**：引擎只发事件，不感知 HTTP 连接的存在（订阅/心跳/断连清理全在 Hub）。

### ADR-05：上下文传递 —— 单一 ExecutionContext + 变量插值

- `ExecutionContext`（内存对象）持有 `Map<nodeKey, NodeResult>` 全量产出 + 全局输入；
- 下游节点的模板 `{{node_a}}` 由统一的 `TemplateRenderer` 渲染，节点不自己解析变量；
- 避免了"节点间直接传引用"导致的隐式耦合。

### ADR-06：状态持久化时机 —— 每次跃迁即落库

- 节点/执行的每次状态变更同步写库（append 语义），牺牲少量吞吐换取 **崩溃后可回溯**（NFR-RELI-01）；
- v1 不做断点续跑，重启后 RUNNING 语义收敛为 FAILED（启动时扫表补偿）。

---

## 4. 技术选型

| 维度        | 选型         | 版本  | 理由                                  | 备选与否决原因              |
|-------------|--------------|-------|---------------------------------------|-----------------------------|
| 语言/运行时 | Java         | 21    | LTS + 虚拟线程/新语法储备             | —                           |
| 框架        | Spring Boot  | 4.0.8 | 生态成熟、内嵌 SSE 支持               | Quarkus（生态弱）           |
| ORM         | MyBatis-Plus | 3.5.16 | 少写样板 CRUD；复杂查询仍可落 XML    | JPA（DAG 复杂查询笨重）     |
| 数据库      | MySQL        | 8.4   | JSON 列原生支持                       | PG 更优但本地环境统一 MySQL |
| 缓存        | Redis        | 7     | v1 仅用于 SSE 跨实例预留 + 执行幂等锁 | v2 消息总线演进             |
| 文档        | springdoc    | 3.1.1 | OpenAPI 3 自动生成                    | —                           |
| LLM         | DeepSeek     | —     | 便宜、OpenAI 协议兼容                 | —                           |
| 构建        | Maven        | 3.9.x | wrapper 已就位                        | —                           |

### 4.1 版本升级记录（v1.2 / 2026-09-14）

M0 开工时发现 start.spring.io 已下架 Spring Boot 3.4.x（2025-11 已 OSS EOL，IDEA 向导里只剩 4.x），
故整体上移到 **Spring Boot 4.0.8**（Spring Framework 7，Java 17+ baseline）。

| 变更项               | 原                                         | 新                                          | 说明                                                                                                     |
|----------------------|--------------------------------------------|---------------------------------------------|----------------------------------------------------------------------------------------------------------|
| Spring Boot          | 3.4.4                                      | **4.0.8**                                   | 3.4 已 EOL；4.0.x 有 springdoc 官方兼容矩阵背书                                                          |
| MyBatis-Plus         | `mybatis-plus-spring-boot3-starter` 3.5.9  | `mybatis-plus-spring-boot4-starter` 3.5.16  | Boot 4 必须换 starter：Framework 7 把 `factoryBeanObjectType` 从 String 改为 Class，旧 starter 直接抛 `BeanDefinitionStoreException` |
| springdoc-openapi    | 2.8.6                                      | **3.1.1**                                   | 只有 3.x 支持 Boot 4                                                                                     |

> **Boot 4 依赖踩坑提示**：starter 命名已模块化拆分——
> `spring-boot-starter-web` → **`spring-boot-starter-webmvc`**，
> `spring-boot-starter-test` → **`spring-boot-starter-webmvc-test`** / `spring-boot-starter-validation-test`。
> 照 Boot 3 教程往 pom 里抄依赖会报 `'dependencies.dependency.version' ... is missing`（真实原因是该 artifact 不存在）。

---

## 5. 包结构规划（目标态）

```
com.workflow.engine
├── controller/          # REST API（协议层）
├── service/            # 用例编排（业务层）
│   └── impl/
├── engine/             # ★ 领域层：只关心图，不关心具体节点
│   ├── DagScheduler.java           # 拓扑分层调度主循环
│   ├── ExecutionStateMachine.java  # 状态机
│   ├── ExecutionContext.java       # 执行上下文
│   ├── ParallelOrchestrator.java  # 同层并行编排
│   └── event/                      # 领域事件（SseEventHub 发布）
├── executor/           # ★ 策略层：节点执行器
│   ├── NodeExecutor.java           # SPI 接口
│   ├── StartExecutor.java
│   ├── EndExecutor.java
│   ├── LlmExecutor.java
│   ├── HttpExecutor.java
│   └── ConditionExecutor.java
├── infra/              # 外部依赖适配（LLM 客户端、HTTP 客户端）
├── mapper/             # 数据访问
├── model/
│   ├── dto/  entity/  enums/  vo/
└── config/             # Spring 配置（线程池/MyBatis/全局异常）
```

> **对照现状**：`TopologicalSort` 后续将升级为 `engine.DagScheduler` 的内部组件；现有 `service` 包职责保持不变。

---

## 6. 关键接口契约（概要级）

详细字段见 LLD §4，此处定义模块间签名：

```java
// 业务层 → 引擎
public interface WorkflowEngine {
    Long startExecution(Long workflowId, Map<String, Object> input);
    void cancelExecution(Long executionId);
}

// 引擎 → 执行器（策略接口）
public interface NodeExecutor {
    NodeType type();
    NodeResult execute(NodeContext ctx) throws Exception;
}

// 引擎 → 事件（解耦 SSE）
public interface ExecutionEventPublisher {
    void publish(NodeStatusEvent event);
}
```

**契约要点**：

1. 引擎暴露给业务层的只有 `startExecution / cancelExecution` 两个动作 —— 接口最小化
2. `NodeResult` 是值对象（status/output/error/duration），执行器不得持有可变全局状态
3. `execute` 允许抛异常，由调度器统一捕获转 FAILED —— 错误处理集中在引擎

---

## 7. 错误处理架构

| 层         | 策略                                                                             |
|------------|----------------------------------------------------------------------------------|
| Controller | `@RestControllerAdvice` 全局异常 → 统一错误码（复用已有 GlobalExceptionHandler） |
| Service    | 业务校验失败抛 `BizException(code, msg)`                                         |
| Engine     | 节点异常捕获 → 状态机置 FAILED → 事件广播 → 终止同路径下游                       |
| Executor   | 只抛不捕（含超时：`orTimeout` 触发 TimeoutException）                            |
| 兜底       | 引擎主循环 try-catch，保证任何异常下执行记录都能落到终态                         |

---

## 8. 安全设计

1. **输入校验**：DTO 全量 JSR-303 注解
2. **密钥管理**：LLM API Key 仅存环境变量/`.env`，config 中用占位符引用，日志打印前脱敏
3. **HTTP 节点防 SSRF**：v1 限制允许的 URL 白名单（配置项），v2 内网地址段拦截

---

## 9. 演进路线（架构预留）

| 阶段 | 演进       | 当前架构的预留点                                                      |
|------|------------|-----------------------------------------------------------------------|
| v1.1 | 断点续跑   | 状态每次跃迁落库（ADR-06）已提供基础                                  |
| v2.0 | 分布式调度 | `ExecutionEventPublisher` 抽象可换 Redis Pub/Sub；节点执行可投递到 MQ |
| v2.0 | 前端画布   | nodes 表已存 position_x/y                                             |

---

## 变更记录

| 版本 | 日期       | 变更内容 | 作者 |
|------|------------|----------|------|
| v1.0 | 2026-09-14 | 初版     | 周   |
