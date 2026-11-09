# Workflow Engine · 可配置的 DAG 任务编排引擎

> 一个用 Java 实现的任务编排引擎：把业务流程拆成**可配置节点**，用 DAG 描述依赖关系，由引擎按拓扑序可靠调度执行。
> **内核是任务调度**（与 Airflow / Temporal / Argo 同类），AI 调用只是**可插拔的节点类型之一**。

<p>
  <img alt="Java" src="https://img.shields.io/badge/Java-21-orange?logo=openjdk&logoColor=white">
  <img alt="Spring Boot" src="https://img.shields.io/badge/Spring%20Boot-4.0.8-6DB33F?logo=springboot&logoColor=white">
  <img alt="MyBatis-Plus" src="https://img.shields.io/badge/MyBatis--Plus-3.5.17-red">
  <img alt="MySQL" src="https://img.shields.io/badge/MySQL-9.x-4479A1?logo=mysql&logoColor=white">
  <img alt="Tests" src="https://img.shields.io/badge/tests-76%20passing-brightgreen">
  <img alt="Status" src="https://img.shields.io/badge/status-M1--B%20in%20progress-yellow">
</p>

---

## 这个项目解决什么问题

业务里的多步骤流程，通常被**硬编码**在代码里。想加一步、改个顺序、换个分支，就得改代码重新发版。

本项目把它变成**可配置的 DAG**：

```
用户输入 ──▶ [START] ──▶ [LLM 节点] ──▶ [END]
                            │
                            └─ 也可以是 HTTP / 条件分支 / 自定义节点
```

每个步骤是一个**节点**，节点之间的依赖构成**有向无环图（DAG）**，引擎负责：

- 解析 DAG 依赖，按**拓扑序**调度
- 节点类型**插件化**扩展（新增节点类型不改动内核）
- 执行状态机校验 + 执行过程**持久化**
- （规划中）同层并行、实时进度推送、超时/重试/取消

---

## 架构设计

### 分层与依赖方向

采用**端口 / 适配器（六边形）架构**，依赖方向严格向内：

```
        ┌─────────────── executor（适配器）───────────────┐
        │  StartExecutor   EndExecutor   LlmExecutor      │
        └───────────────────────┬─────────────────────────┘
                                │ 实现
        ┌───────────────────────▼─────────────────────────┐
        │              engine（内核，不依赖外层）            │
        │  TopologicalSorter   执行上下文 + 变量插值         │
        │  DagScheduler        状态机 + 跃迁校验            │
        │  NodeExecutor(端口)  ExecutionListener(端口)     │
        └───────────────────────┬─────────────────────────┘
                                │ 由
        ┌───────────────────────▼─────────────────────────┐
        │      service / mapper / infra  （外层实现）       │
        └─────────────────────────────────────────────────┘
```

> **关键约束**：`engine` 包不依赖 `service` / `mapper` / `infra`。
> 持久化通过**回调端口**（`ExecutionListener`）由外层实现，内核不认识数据库。

### 数据库模型（5 张表）

| 表 | 作用 |
|---|---|
| `workflow_definitions` | 工作流定义 |
| `workflow_nodes` | 节点定义（类型、配置、位置） |
| `workflow_edges` | 节点依赖边 |
| `workflow_executions` | 一次执行的总体状态 |
| `node_executions` | 每个节点的执行明细与产出 |

---

## 已实现的能力

| 能力 | 说明 |
|---|---|
| **DAG 拓扑排序** | 基于 **Kahn 算法**分层；环检测；非法边穷举测试 |
| **执行上下文与变量插值** | 节点产出注入上下文，支持 `{{nodeKey.field}}` 占位符渲染（含中文占位符） |
| **节点状态机** | `PENDING → RUNNING → SUCCESS/FAILED/SKIPPED`，**表驱动 + 无状态纯函数**校验非法跃迁 |
| **调度主循环** | 按层序串行执行；节点失败返回 `FAILED` 而非抛出；异常路径清理残留状态 |
| **插件化节点执行器** | `NodeExecutor` 端口 + 注册表；`START` / `END` / `LLM` 三种实现 |
| **LLM 客户端端口隔离** | `LlmClient` 接口 + Stub 实现（开关控制），便于测试与替换真实模型 |
| **执行落库** | 通过 `ExecutionListener` 回调把执行与节点明细写入数据库，内核零感知 |

### 代码规模

| | 文件数 | 行数 |
|---|---|---|
| 主代码 | 42 | ~2,300 |
| 测试 | 6 | ~1,300 |

---

## 快速开始

### 前置要求

- **JDK 21+**
- **MySQL 8.0+**（9.x 亦可）
- Maven（项目自带 `mvnw`，无需预装）

### 步骤

**1. 建库建表**

```sql
CREATE DATABASE workflow_engine DEFAULT CHARSET utf8mb4;
```

```bash
mysql -u root -p workflow_engine < src/main/resources/schema.sql
```

建表后用 `db/verify-schema.sql` 校验结构。

**2. 配置数据源**

`src/main/resources/application.yml` 中已用「环境变量占位符 + 默认值」写法：

```yaml
password: ${DB_PASSWORD:1234}
```

- 本机开发：口令为 `1234` 时**零配置可直接跑**
- 其他环境：注入环境变量 `DB_PASSWORD` 覆盖，**无需改代码、口令不进版本库**

**3. 启动**

```bash
./mvnw spring-boot:run        # Linux / macOS
mvnw.cmd spring-boot:run      # Windows
```

服务端口：**9190**

**4. 跑测试**

```bash
./mvnw test
```

---

## 项目文档

本项目按**企业研发流程**产出了 9 份文档，编码前先定接口与契约：

| # | 文档 | 内容 |
|---|---|---|
| 00 | [文档索引](docs/00-文档索引.md) | 全流程导航 |
| 01 | [项目立项报告](docs/01-项目立项报告.md) | 目标 / 可行性 / 备选方案对比 |
| 02 | [需求规格说明书 SRS](docs/02-需求规格说明书-SRS.md) | 功能与非功能需求 + 验收准则 |
| 03 | [概要设计说明书 HLD](docs/03-概要设计说明书-HLD.md) | 架构图 + 关键设计决策（ADR） |
| 04 | [详细设计说明书 LLD](docs/04-详细设计说明书-LLD.md) | 类图 / 算法 / API 契约 / 线程模型 |
| 05 | [开发规范](docs/05-开发规范.md) | 分层约定、命名、无硬编码密钥 |
| 06 | [测试计划](docs/06-测试计划.md) | 测试策略与出口准则 |
| 07 | [部署运维手册](docs/07-部署运维手册.md) | 部署与排障 |
| 08 | [项目计划与里程碑](docs/08-项目计划与里程碑.md) | 甘特图 / DoD / 风险登记册 |
| 14 | [可观测与断点续跑手册](docs/14-可观测与断点续跑手册.md) | **V1.1-D2 执行链路可回放 + D3-4 断点续跑/节点重试**：`GET /{id}/replay` 甘特时间轴 + `rerun`/`retryNode` 复用已成功节点 + 集成测试 + 面试话术 |
| 15 | [Agent 节点与混合编排手册](docs/15-Agent节点与混合编排手册.md) | **V1.1-D5-6 Agent 节点**：Agent 作为 DAG 里的一种节点（ReAct ≤8 步 + 3 内置工具 + 解析三招容错），引擎零改动继承全套基础设施；`AGENT_STEP` SSE + 前端四色气泡 + 面试话术 |
| 16 | [面试 15 问实战预演](docs/16-面试15问实战预演.md) | **一分钟一题的开口训练**：15 道最可能被问的题，每题【参考答案】【可能追问】【评分点】三段，覆盖项目定位/调度/Agent/续跑回放/状态机并发/SSE traceId/测试成长，附能力地图 |

---

## 目录结构

```
workflow-engine/
├── docs/                          # 企业文档 9 份（唯一设计依据）
├── db/verify-schema.sql           # 建表结果校验
└── src/
    ├── main/java/com/workflow/engine/
    │   ├── engine/                # ⭐ 内核：拓扑排序 / 上下文 / 状态机 / 调度器 / 端口
    │   ├── executor/              # 节点执行器实现（START / END / LLM）
    │   ├── infra/                 # 外部依赖适配（LlmClient + Stub）
    │   ├── service/               # 业务服务（含执行落库监听器）
    │   ├── mapper/                # MyBatis-Plus Mapper
    │   ├── model/                 # 实体 / 枚举 / DTO
    │   └── config/                # 配置类
    └── main/resources/
        ├── application.yml
        └── schema.sql
```

---

## 开发状态与路线图

**当前版本：`v0.1.0`（M1 执行引擎核心，进行中）**

| 里程碑 | 内容 | 状态 |
|---|---|---|
| **M0** | 项目骨架、分层结构、数据源配置 | ✅ |
| **M1-A** | 数据层：5 张表实体 + Mapper + 时间自动填充 | ✅ |
| **M1-B** | 引擎核心：拓扑排序、状态机、上下文、调度主循环、节点执行器 | 🚧 收尾中 |
| **M1-C** | 端到端跑通直线图（START → LLM → END） | ⬜ |
| **M2-A** | 同层并行编排（`CompletableFuture` + 有界线程池） | ⬜ |
| **M2-B** | 执行进度实时推送（SSE） | ⬜ |
| **M3** | 超时 / 重试 / 取消 + 压测报告 | ⬜ |
| **v1.1** | 分布式执行（Redis 队列 + 多 worker） | ⬜ 规划中 |

> ⚠️ **本项目处于活跃开发中**：M1-B 尚未收尾，部分能力（并行、SSE、重试）仍在路线图上。
> 接口与表结构在 v1.0 前可能调整。

### 测试

```bash
./mvnw test
# 6 个测试类 / 76 个用例，全部通过
```

覆盖重点：拓扑排序（含非法边穷举）、状态机跃迁（合法 6 + 非法 24 穷举）、
执行上下文插值、调度主循环、节点执行器集成、Spring 容器启动。

---

## 设计取舍（有意为之）

| 决策 | 理由 |
|---|---|
| **内核不持有状态** | 状态机 `transfer(from, to)` 设计为纯函数，便于测试与并发安全 |
| **执行器端口放 `engine` 包** | 保证依赖方向为 `executor → engine`，避免双向依赖 |
| **持久化走回调而非直接注入 Mapper** | 内核不认识数据库，可替换存储实现 |
| **M1 只做层间串行** | 该阶段 DoD 是直线图（每层单节点），**并行无从验证**；写无法验证的代码等于埋坑 |
| **节点失败返回 `FAILED` 而非抛异常** | 调用方按返回值判断；只有「用错了」才抛异常 |

---

## License

本项目尚未添加开源许可证。

---

## 关于

个人学习与工程实践项目，重点在于**把一套调度内核从设计到实现完整走一遍**，
并配以企业级的文档体系与测试。

> 项目文档（`docs/`）记录了完整的设计推导过程，欢迎对照阅读。
