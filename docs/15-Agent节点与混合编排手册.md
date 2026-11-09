# 15 · Agent 节点与混合编排手册（V1.1-D5-6）

> **一句话**：在 DAG 里新增一种 `AGENT` 节点——它是一个 ReAct 循环（能自己思考、调工具、看观察、给结论），但它**只是图里的一个节点**：上游喂它数据、下游拿它的结论、失败/回放/断点续跑规则和 LLM 节点一模一样。这就是「把 Agent 关进 DAG 的笼子里」。

本篇是 D5-6 的实施手册，记录**为什么做、怎么做的、怎么验证、面试怎么讲**四件事。

---

## 一、为什么做（差异化卖点）

Dify / n8n 这类产品把「Agent」和「Workflow」做成两套割裂的东西：要么纯编排（节点都是确定性执行器，不会自主决策），要么纯 Agent（从头到尾自由发挥，不可控、不可复现）。二者中间那条缝没人填。

本引擎的取舍是：**Agent 不是并列的第二种范式，而是编排图里的一种节点**。

- 好处 1：**确定性在前、自主性在中、确定性在后**。`[START] → [HTTP 拿数据] → [LLM 汇总] → [AGENT 自主决策，可调工具] → [END]`——Agent 只能在被划定的那个节点里自主，它的输入是上游渲染好的、它的输出要落库给下游用。可控、可复现、可回放。
- 好处 2：**零改动继承整条基础设施**。因为 `AGENT` 只是又一个 `NodeExecutor`，落库、SSE 推送、乐观锁、条件路由、断点续跑、回放甘特——全部**免费**继承，`DagScheduler` 主循环一行没改。
- 话术（面试用）：*"Dify 让 Agent 从头自由发挥到头；我把 Agent 关进 DAG 的笼子里——它只能在我划定的节点上自主，前后都是确定性的。"*

**明确不做**（划清边界，避免过度设计）：完整 RAG、Agent 插件市场/多租户平台、前端动画美化、Agent 内部自动续跑。只做最小可用闭环：`AgentExecutor + ReAct + 3 个内置工具 + 过程可视化`。

---

## 二、整体结构

```
                          ┌─────────────────── AgentExecutor（NodeExecutor 实现，type=AGENT）──────────────┐
  DagScheduler.runNode ──▶│  execute(configJson)                                                          │
   （引擎无改动）          │    ├─ 解析 config: {goal, model, temperature, allowedTools, _executionId, _nodeKey}│
                          │    ├─ 构造 AgentStepListener（有 executionId 则走 SSE，否则 NOOP）            │
                          │    └─ agentRuntime.run(model, goal, temperature, allowedTools, listener)      │
                          │           ┌─────────────────────── ReAct 循环（最多 MAX_STEPS=8）──────────────┐ │
                          │           │  for step in 1..8:                                                        │ │
                          │           │    ① buildStepPrompt(系统约定 + 目标 + 历史步骤)                          │ │
                          │           │    ② llmClient.chat(...)  →  一步原始文本                                 │ │
                          │           │    ③ AgentOutputParser.parse(raw) → ParsedStep(ACTION | FINAL)            │ │
                          │           │    ④ ACTION：ToolRegistry.find → 白名单校验 → tool.execute → Observation  │ │
                          │           │       FINAL ：结束，返回 final_answer                                     │ │
                          │           │    ⑤ 每步回调 listener → 推 SSE `AGENT_STEP`                              │ │
                          │           │  跑满 8 步仍无结论 → 强制收尾（标记 hitLimit，节点仍算 SUCCESS）           │ │
                          │           └───────────────────────────────────────────────────────────────────────────┘ │
                          │  返回 NodeResult.success(finalAnswer) 或 failure(llmError)                    │
                          └───────────────────────────────────────────────────────────────────────────────┘
```

**分层职责**：

| 层 | 类 | 职责 |
| --- | --- | --- |
| 工具协议 | `agent/tool/Tool.java`、`ToolResult`、`ToolCall` | 一个工具 = 名字 + 描述 + 参数 schema + `execute(argsJson)`。失败返回 `ToolResult.failure` **不抛异常**（Agent 要把失败当观察喂回模型） |
| 工具注册 | `agent/tool/ToolRegistry.java` | `@Component` 注入 `List<Tool>`，按名建索引；`find/contains/names/describe`。`describe()` 供 AgentRuntime 拼进系统提示词 |
| 内置工具 | `agent/tool/builtin/{CalculatorTool,CurrentTimeTool,HttpFetchTool}.java` | `calculator`（递归下降解析四则运算）、`current_time`（按 IANA 时区取当前时间）、`http_fetch`（GET 取网页，截断 2000 字） |
| ReAct 灵魂 | `agent/runtime/AgentRuntime.java` | 循环主控：拼提示词 → 调 LLM → 解析 → 调工具 → 记历史；`MAX_STEPS=8` 防死循环 |
| 解析容错灵魂 | `agent/runtime/AgentOutputParser.java` | 把 LLM 每步输出解析成 `ParsedStep`；**永不为 null、永不抛异常** |
| 事件 | `agent/runtime/AgentStepListener.java`、`engine/event/AgentStepEvent.java` | 四个回调（thought/action/observation/final）→ 转成 SSE 事件 record |
| 节点包装 | `executor/AgentExecutor.java` | 把上面的 ReAct 循环包装成 `NodeExecutor`，`type()=AGENT`，从 config 读参数、把 listener 接到 SSE hub |

---

## 三、ReAct 循环的约定（提示词契约）

AgentRuntime 用系统提示词把「一步只输出一个 JSON」这件事**约定死**，模型每次只回二选一的结构：

```json
// 还要调工具：
{"thought": "我需要先算 3*7+1", "action": "calculator", "args": {"expression": "3*7+1"}}

// 已经能给出结论：
{"thought": "算出来了是 22", "final_answer": "22"}
```

`buildStepPrompt` 每次把「目标 + 到目前为止所有 (Action, Observation) 历史」拼进去，让模型据观察决定下一步。

---

## 四、解析容错三招（AgentOutputParser）

LLM 不会老实只回 JSON。解析器做三件事兜底，保证**任何输入都能得到一个 ParsedStep**：

1. **剥代码块围栏**：` ```json ... ``` ` 是模型最爱加的东西，先剥掉围栏再取第一个 `{` 到最后一个 `}`。
2. **JSON 夹带文字**：回复里 JSON 前后有别的话（"好的，我的决定是：{...} 如上"），截取最外层花括号之间的部分解析。
3. **非 JSON 一律当 final_answer**：如果压根解析不出 JSON，就把整段原文当作最终答案返回（`rawTextFinalAnswer`）。宁可"答了但格式不标准"，也不要"格式失败导致节点报错"。空输出给一个温和占位答案。

`ParsedStep` 只有两种 `Kind`：`ACTION`（带 `ToolCall`）和 `FINAL`（带 `finalAnswer`）。

---

## 五、工具执行的两个保护

- **未知工具**：模型调了一个不存在的工具 → 不抛异常，把观察设成 `"错误：不存在名为 X 的工具。可用工具：..."` 喂回模型，让它自己纠正。
- **白名单**：config 里给了 `allowedTools`（非空）时，只有名单内的工具能调；越界的调用同样喂回 `"错误：工具 X 不在本次允许范围内"`。`allowedTools` 为空/缺省 = 不限制。
  > 语义细节：`allowedTools` 为 `null` 或空集合 = **不限制**（不是"全禁"）。这个决定刻意和直觉相反——默认放开，需要收紧时显式给名单。

---

## 六、节点如何拿到 SSE 定位（一个必要的"小脏活"）

问题：`NodeExecutor.execute(String input)` 只收到一个字符串（渲染后的 config），**拿不到 `executionId`**——而推 SSE 需要 `executionId` 才能定位到"该广播给哪个执行的事件流"。

解法：`DagScheduler.runNode` 在把 config 渲染好、交给执行器之前，**如果是 AGENT 节点且上下文有 executionId**，就往 config JSON 里注入两个字段：

```java
if (type == NodeType.AGENT && ctx.getExecutionId() != null) {
    input = injectAgentLocator(input, ctx.getExecutionId(), nodeKey);  // 塞进 _executionId / _nodeKey
}
```

`AgentExecutor` 解析 config 时读 `_executionId` / `_nodeKey`：有，就构造走 SSE 的 listener；没有（比如单测里手工装配、没绑执行），就退化成 `AgentStepListener.NOOP`——**Agent 照常算、照常出结论，只是不推过程事件**。

> **设计原则**：「可观测是增强，不是前提」。Agent 的正确执行不依赖 SSE；SSE 只是让过程在浏览器里可见。这条让单元测试可以脱离 SSE 基础设施，也让 Agent 在无执行上下文的场景（工具调试、脚本化）里照样能跑。

为什么注入用字符串拼接而不是 Jackson？因为 `DagScheduler` 是引擎核心，刻意不引入 `ObjectMapper` 依赖（它只知道 `String` input）。注入逻辑（`injectAgentLocator` + `escapeJsonString`）是自己写的几十行，够用且零依赖。

---

## 七、SSE 事件与前端渲染

`SseEventHub.broadcastAgentStep(event)` 用事件名 `AGENT_STEP` 广播，**不关闭流**（只有执行到终态 `broadcastExecutionStatus` 才 `complete`）。

`AgentStepEvent` 字段：`executionId / nodeKey / step / phase / thought / action / actionArgs / observation / finalAnswer / timestamp`。`phase ∈ {THOUGHT, ACTION, OBSERVATION, FINAL}`。

前端：

- `web/src/api/executions.ts` 的 SSE 订阅新增 `AGENT_STEP` 监听，回调 `onAgentStep`。
- `web/src/components/AgentChatView.vue`：把一组 `AgentStepEvent` 按 `step` 分组、组内按 `THOUGHT→ACTION→OBSERVATION→FINAL` 排序，渲染成四种彩色气泡（💭 思考 / 🔧 行动 / 👀 观察 / ✅ 最终答案）。
- `web/src/views/ExecutionView.vue`：执行明细页的视图切换器加了第三个「Agent」页签，切到它时按 nodeKey 分块展示每个 Agent 节点的完整对话过程。

---

## 八、验收与证明

**后端测试（全绿，共 173 用例；本篇新增 22 例）**：

| 测试类 | 用例数 | 证明了什么 |
| --- | --- | --- |
| `AgentOutputParserTest` | 7 | 三招容错：标准 action/final、```json 围栏、JSON 夹带文字、非 JSON 退化 final、空输出、无已知 key |
| `ToolRegistryTest` | 7 | 按名查找、names 保序、重名抛异常；Calculator 四则运算正确（3*7+1=22、(1+2)*3=9、10/4=2.5）、除零/缺参返回 failure |
| `AgentRuntimeTest` | 6 | ReAct 主路径 + 回调顺序（THOUGHT→ACTION→OBSERVATION→THOUGHT→FINAL）；未知工具喂错误观察；白名单拦截；LLM 异常→llmError；跑满 MAX_STEPS 强制收尾 hitLimit；自定义工具 |
| `AgentNodeIntegrationTest` | 3 | ① START→AGENT→END 直线图里 Agent 自主调工具、结论传给下游 `{{agent_1}}`；② 绑 executionId 时按四 phase 推 AGENT_STEP（executionId/nodeKey/action/observation/final 全对）；③ 不绑 executionId 时照常执行但**零事件** |

**手工验收（curl / 前端）**：建图 `start → Agent(算 3×7+1) → end`，Agent config 给 `{"goal":"请计算 3*7+1 等于多少","allowedTools":["calculator"]}`，启动执行后前端「Agent」页签应逐步看到：`💭 我需要算 → 🔧 calculator({"expression":"3*7+1"}) → 👀 22 → ✅ 22`。

---

## 九、面试预演（3 问）

**Q1：Agent 和 Workflow 你怎么融合的？为什么这么设计？**
A：我没有把 Agent 做成第二套引擎，而是把它做成 DAG 里的一种节点（`NodeType.AGENT`）。它内部是一个 ReAct 循环（思考→调工具→看观察→给结论，最多 8 步），对外就是一个 `NodeExecutor`——吃渲染好的 config、吐 `NodeResult`。这样落库、SSE、乐观锁、条件路由、断点续跑、回放全部免费继承，调度器主循环一行没改。设计动机是填 Dify/n8n 那道"纯编排 vs 纯 Agent"的缝：确定性在前，自主性只发生在被划定的节点里，可控可复现。

**Q2：Agent 会不会死循环、乱调工具、输出乱七八糟格式？你怎么防？**
A：三道防线。①死循环：`MAX_STEPS=8` 硬上限，跑满强制收尾（判 SUCCESS 并标注 hitLimit，不把"没算完"当节点失败）。②乱调工具：未知工具和白名单外的工具都不抛异常，而是把"错误：..."当观察喂回模型让它自我纠正。③格式乱：解析器三招容错——剥 ```json 围栏、截最外层花括号、非 JSON 直接当最终答案，保证任何输出都能得到一个 ParsedStep，永不抛异常把节点搞崩。

**Q3：Agent 的过程怎么让用户看到？没有执行上下文时怎么办？**
A：每走一步通过 `AgentStepListener` 推一条 `AGENT_STEP` SSE 事件，前端 `AgentChatView` 渲染成思考/行动/观察/答案四种气泡。难点是 `NodeExecutor.execute` 只收字符串、拿不到 executionId，所以在 `DagScheduler` 里给 AGENT 节点的 config 注入 `_executionId/_nodeKey`。但如果上下文里没有 executionId（比如单测手工装配），listener 退化成 NOOP，Agent 照常算、照常出结论只是不推事件——**可观测是增强，不是执行的前提**。

---

## 十、已知边界

- **`allowedTools` 空 = 不限制**（不是全禁），需要收紧时显式给白名单。
- **命中 MAX_STEPS 判 SUCCESS**：Agent"尽力了但没算完"不当作节点失败，避免把"探索到头"和"报错"混为一谈；如需严格可后续加"未收敛即失败"开关。
- **注入的 `_executionId/_nodeKey` 是约定字段名**：用户 config 若自己占用这两个下划线键会被覆盖（下划线前缀即为引擎保留位）。
- **http_fetch 只做 GET + 截断 2000 字**：够演示"Agent 自主取外部信息"，不做鉴权/分页/重试。
- Agent 内部的**中间观察不单独落库**（只落最终答案作为节点 output）；过程事件走 SSE 实时流，执行结束即散。要留存过程需另加事件表——当前版本明确不做。

---

## 十一、变更记录

| 版本 | 日期 | 变更 |
| --- | --- | --- |
| v1.0 | 2026-11-09 | 新建。V1.1-D5-6 Agent 节点：Tool/ToolRegistry/3 内置工具、AgentRuntime（ReAct，MAX_STEPS=8）、AgentOutputParser（三招容错）、AgentExecutor 节点包装、AGENT_STEP SSE + 前端 AgentChatView、DagScheduler 注入 executionId；测试 22 例，全量 173 绿 |
