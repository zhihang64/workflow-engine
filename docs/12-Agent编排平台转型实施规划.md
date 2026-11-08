# 12-Agent 编排平台转型实施规划（A 主线 + B 补丁）

> **决策**：以「AI Agent 编排平台」为第一优先，保留现有 workflow-engine 为确定性底座；RAG 知识库作为「补丁模块」在 Agent 之上挂载。
> **目标**：把简历叙事从「我写了个工作流引擎（历史产物）」升级为「我做了个 AI 应用编排平台：DAG 管确定性流程，Agent 管自主决策，底座支持多模型路由 / 工具生态 / 实时推送 / 持久化」。
> **定位**：学习向规划文档 —— 讲清为什么这么设计、每步改哪个文件、验收标准。代码按你节奏自己敲（工程脚手架我可代写，见文末分工）。

---

## 一、为什么是「Agent + DAG 混合编排」而不是纯 Agent

2026 年主流 AI 应用架构已收敛到一个共识：**确定性用编排，不确定性用 Agent**。

| 场景 | 该用谁 | 原因 |
|---|---|---|
| 查库 / 调 API / 审批流 / 扣库存 | **DAG 编排** | 顺序、依赖、重试必须确定，不能有随机性 |
| 「帮我分析这份报表并给建议」 | **Agent（ReAct）** | 需要模型自主决定调哪个工具、调几次、何时停 |
| 「先查数据，再让 Agent 判断异常，最后走审批」 | **两者混合** | DAG 骨架里嵌一个 Agent 节点，Agent 的输出回流给后续确定性节点 |

**你现有的引擎恰好就是这个「确定性骨架」**。所以转型不是推倒，是**在 NodeType 里加一个 AGENT 节点**——一句话概括技术方案：**"Agent 只是 DAG 里的一种节点"**。这句话本身就是很好的面试答案，因为它同时证明你懂架构分层。

> 面试可讲：*"我没有重写引擎，而是把 Agent 执行器作为 NodeType 的一种扩展插进去——DAG 负责编排和容错，Agent 节点内部跑 ReAct 循环负责自主决策。这样确定性和灵活性各归其位。"*

---

## 二、目标架构总览

```
                         ┌─────────────────────────────────────┐
                         │        前端 Vue3 + Vue Flow          │
                         │  工作流编排 / Agent 对话 / 设置页     │
                         └───────────────┬─────────────────────┘
                                         │ REST + SSE
        ┌────────────────────────────────┼────────────────────────────────┐
        │  Controller 层（已有 + 新增 Agent 对话端点）                     │
        │  ExecutionController / WorkflowDefinitionController             │
        │  SettingsController / [新] AgentController                       │
        ├─────────────────────────────────────────────────────────────────┤
        │  Service 层                                                     │
        │  ExecutionService（已有，异步+SSE+落库）                          │
        │  [新] AgentRunService（跑一次 Agent 会话，逐步推 SSE）            │
        ├─────────────────────────────────────────────────────────────────┤
        │  Engine 层（确定性编排）                                          │
        │  DagScheduler → NodeExecutor 策略注册表                          │
        │    ├ StartExecutor / EndExecutor（已有）                         │
        │    ├ LlmExecutor / HttpExecutor / ConditionExecutor（已有）       │
        │    └ [新] AgentExecutor  ← AGENT 节点入口，调 AgentRuntime        │
        ├─────────────────────────────────────────────────────────────────┤
        │  [新] Agent 运行层（agent 包）                                    │
        │    AgentRuntime（ReAct 循环：Thought→Action→Observation）        │
        │    ToolRegistry（工具注册表：@Tool 注解扫描 + JSON Schema 生成）   │
        │    Tool 接口 / ToolCall / ToolResult 模型                         │
        │    ConversationMemory（多轮记忆 + 摘要压缩）                      │
        │    [补丁 B] RagTool（知识库检索做成一个工具）                     │
        ├─────────────────────────────────────────────────────────────────┤
        │  Infra 层（模型调用）                                            │
        │  LlmClient（已有）← RoutingLlmClient 多模型热切换                 │
        │  OpenAiCompatibleLlmClient / StubLlmClient（已有）               │
        └─────────────────────────────────────────────────────────────────┘
                         │
                    MySQL 5 表（+ [新] agent_conversations / agent_messages）
```

**核心复用点（不用重写）**：
| 能力 | 已有实现 | Agent 怎么用 |
|---|---|---|
| 多模型路由 + 热切换 | `RoutingLlmClient` + `LlmSettingsHolder` | ReAct 每步调 `llmClient.chat(...)` 自动继承 |
| 实时推送 | `SseEventHub` | Agent 中间步骤（每次工具调用）推 `AGENT_STEP` 事件 |
| 持久化 | 5 表 + MyBatis-Plus | Agent 对话/消息落 2 张新表 |
| 统一响应体 | `ApiResponse` + Advice | Agent 接口自动同构 |
| 乐观锁/状态机 | `@Version` + `ExecutionStateMachine` | Agent 运行状态复用状态机思路 |
| Docker 部署 | 三容器 compose | 加个 volume 就能跑，零改动 |

---

## 三、分步实施（按 7 天节奏，每天可独立验收）

### D1-2：工具调用基础设施（ToolRegistry + Tool）

**为什么先做这个**：Agent 的本质是"模型决定调哪个工具"，没有工具就没有 Agent。这是全部功能的地基。

#### D1：工具接口与模型

**新建 `src/main/java/com/workflow/engine/agent/tool/Tool.java`**（接口）：
```java
public interface Tool {
    String name();                 // 工具名，模型调用时用
    String description();          // 给模型看的自然语言说明（决定模型会不会调对）
    String parametersSchema();     // JSON Schema 字符串，描述入参
    ToolResult execute(ToolCall call);   // 实际执行
}
```

**新建 `agent/tool/ToolCall.java`**（record）：`String toolName, Map<String,Object> arguments`
**新建 `agent/tool/ToolResult.java`**（record）：`boolean success, String content, long durationMs` + 静态 `ok/fail`

**新建 `agent/tool/ToolRegistry.java`**（`@Component`）：
- 构造器注 `List<Tool>`（Spring 自动收集所有 Tool 实现）
- `Map<String, Tool> tools`，`register()`/`get(name)`/`list()`/`describeAll()`（把所有工具的 name+description+schema 拼成一段给模型看的清单）

**新建 `agent/tool/annotation/ToolParam.java`** + 用 `@Tool`/`@ToolParam` 注解方式注册（可选进阶，课程量够用就用手写实现类）。

**本步验证**：写一个 `calculator` 工具（**新建 `agent/tool/builtin/CalculatorTool.java`**：支持 `a+b`、`a*b` 这种简单表达式），启动后日志打印 "registered tools: [calculator]"，`ToolRegistry.list()` 能返回它。

#### D2：JSON Schema 生成 + 两个内置工具

- 手写 `parametersSchema()` 返回 JSON Schema 字符串（不用第三方库，手写够用）：
  ```json
  {"type":"object","properties":{"expression":{"type":"string","description":"要计算的表达式，如 12*3+5"}},"required":["expression"]}
  ```
- 再加两个内置工具，让 Agent 有料可玩：
  - **新建 `agent/tool/builtin/CurrentTimeTool.java`**：返回当前时间（零参数）
  - **新建 `agent/tool/builtin/HttpFetchTool.java`**：给定 URL 返回内容摘要（复用已有 `HttpExecutor` 的思路，JDK HttpClient）
- **新建 `agent/tool/ToolExecutionException.java`**（工具执行失败，供 AgentRuntime 捕获后回填 Observation 而不是崩掉）

**本步验证**：`toolRegistry.describeAll()` 输出 3 个工具清单，格式像 OpenAI function-calling 的 tools 描述。

---

### D3-4：ReAct 执行循环（AgentRuntime）

**为什么是 ReAct**：ReAct（Reasoning + Acting）是 2023 以来 Agent 最经典范式——每次让模型输出「思考 + 要调的工具」，执行工具拿结果，把结果喂回模型继续，直到模型说"完成"。这是面试必讲的核心。

#### D3：核心循环

**新建 `agent/runtime/AgentRuntime.java`**（`@Component`）：
```
构造器注 LlmClient / ToolRegistry / ObjectMapper

public AgentRunResult run(AgentRequest req, AgentStepListener listener) {
    List<AgentMessage> history = new ArrayList<>();
    history.add(systemPrompt)  // 系统提示词：告诉模型可用工具清单 + 输出格式
    history.add(userMessage)
    for (int step = 0; step < MAX_STEPS(=8); step++) {
        String llmOutput = llmClient.chat(model, buildPrompt(history), temperature);
        AgentStep parsed = parse(llmOutput);   // 解析出 thought / action / finalAnswer
        listener.onStep(step, parsed);          // ★ 每一步推 SSE
        if (parsed.isFinal()) return AgentRunResult.success(parsed.finalAnswer());
        ToolResult tr = toolRegistry.get(parsed.toolName()).execute(...);
        history.add(observation(tr));           // 工具结果回填，继续循环
    }
    return AgentRunResult.fail("超过最大步数 " + MAX_STEPS);
}
```

**关键设计点（都要写进注释解释）**：
- **`MAX_STEPS=8` 防死循环**：模型可能反复调同一工具，硬上限是安全阀（面试问"怎么防止 Agent 无限循环"就答这个）。
- **输出格式约定**：系统提示词里明确规定模型输出 JSON：`{"thought":"...","action":"tool_name","args":{...}}` 或 `{"thought":"...","final_answer":"..."}`。解析失败要容错（当 final_answer 处理或重试一次）。
- **`AgentStepListener` 回调接口**（新建 `agent/runtime/AgentStepListener.java`）：`onStep(int step, AgentStep step)` / `onFinish(AgentRunResult)` / `onError(Throwable)`。**用回调而不是直接依赖 SSE**——解耦，单测时传假 listener 就能测。

**本步模型适配坑**：`StubLlmClient` 只会回固定文案，测不了 ReAct。要用**真模型**（设置页配 DeepSeek key）或写一个 `FakeLlmClient`（测试用，按调用次数返回预置 JSON 序列，模拟"先调工具再给答案"）。

#### D4：解析器 + 结果模型

- **新建 `agent/runtime/AgentStep.java`**（record）：`int stepNo, String thought, String toolName, Map<String,Object> args, String finalAnswer, String raw`
- **新建 `agent/runtime/AgentRequest.java`**（record）：`String model, String systemPrompt, String userMessage, double temperature`
- **新建 `agent/runtime/AgentRunResult.java`**（record）：`boolean success, String finalAnswer, int steps, List<AgentStep> trace, String errorMessage, long durationMs`
- **新建 `agent/runtime/AgentOutputParser.java`**：把 LLM 文本解析成 AgentStep。**容错三招**：① 剥 ```json 代码块 ② 找不到 JSON 就当 final_answer ③ 解析异常记录 raw 后当 final_answer（不让一个格式错崩掉整个 run）

**本步验证**：单测 `AgentRuntimeTest`（用 FakeLlmClient）：
- 用例1：模型第一轮 `action=calculator`，执行结果回填，第二轮 `final_answer=15` → 断言 steps=2、answer="15"
- 用例2：模型连调 9 次工具 → 断言触达 MAX_STEPS 返回 fail
- 用例3：模型返回非 JSON 文本 → 当作 final_answer，不抛异常

---

### D5：会话记忆（ConversationMemory + 落库）

**为什么要**：单轮 Agent 没法和用户连续对话（"再来一次""换成表格"都不知道指什么）。多轮记忆是 Agent 平台的必需件。

**新建 `agent/memory/ConversationMemory.java`**（`@Component`）：
- `List<AgentMessage> messages`（内存）
- `appendUser/appendAssistant/appendObservation`
- **`buildContext(int maxChars)`**：超长时从最老的开始摘要压缩（调 LLM 总结成一句），保留最近 N 轮原文 —— 这是「上下文窗口管理」面试点
- **新建 `agent/memory/AgentMessage.java`**（record）：`String role(USER/ASSISTANT/TOOL/SYSTEM), String content, Instant ts`

**新建 2 张表**（改 `src/main/resources/schema.sql`）：
```sql
agent_conversations(id, title, model, created_at, updated_at, status)
agent_messages(id, conversation_id, role, content, tool_name, created_at)
```
+ 对应实体 `model/entity/AgentConversation.java`、`AgentMessageEntity.java` + Mapper。

**本步验证**：`ConversationMemoryTest` 断言超长上下文能压缩且保留最近消息。

---

### D6：接入 DAG（AgentExecutor）+ MCP

#### AgentExecutor 挂进引擎（这是"混合编排"的落地）

**改 `model/enums/NodeType.java`**：加 `AGENT`（`requiresConfig()` 返回 true）。
**新建 `executor/AgentExecutor.java`**（`@Component implements NodeExecutor`）：
- `type()` 返回 `NodeType.AGENT`
- `execute(String input)`：input 是渲染后的 config JSON（工具白名单 + 目标），组 `AgentRequest` 调 `AgentRuntime.run(...)`，把结果包 `NodeResult.success(finalAnswer)`。
- **注意**：此时 listener 怎么办？DAG 的 `ExecutionListener` 只能报节点级状态，Agent 内部步要另走 `SseEventHub` → `AGENT_STEP` 事件。在 AgentExecutor 里注入 SseEventHub 推中间步（或用一个把 AgentStepListener 桥接到 SseEventHub 的适配器）。

**本步验证**：画一个 DAG：`START→AGENT→LLM(总结Agent结果)→END`，跑通，SSE 能看到 Agent 内部每步 + 节点状态。

#### MCP 接入（加分项，做不完可跳过）

**为什么**：MCP（Model Context Protocol）是 2025 起 Agent 工具生态的标准协议，简历里写"接入 MCP"很有分量。
**做法**：新建 `agent/mcp/McpClient.java`（最小版：调 MCP Server 的 `tools/list` 拉工具清单，逐个包装成 `Tool` 注册进 ToolRegistry）。**只做 HTTP 版 client，不做 server**，一天够。
**风险**：MCP 生态不稳、协议版本变，做不完就留接口不实现，文档里说明"预留 MCP 扩展点"。

---

### D7：前端 Agent 对话界面 + 演示脚本

**新建 `web/src/views/AgentChatView.vue`**：
- 输入框 + 消息流（用户/助手气泡）
- **每步 SSE 可视化**：Thought（灰字）/ Action（工具调用卡片：工具名+参数）/ Observation（工具结果）/ Final Answer（高亮）—— 这个"Agent 思考过程可视化"是**演示时最抓眼球的点**
- **新建 `web/src/api/agent.ts`**：`agentApi.chat(conversationId, message)` + `subscribeAgentStream(conversationId, handlers)`
- **新建 `AgentController`**（后端）：`POST /api/agent/conversations`（建会话）、`POST /api/agent/conversations/{id}/messages`（发消息，SSE 流式返回每步）、`GET /api/agent/conversations/{id}`（历史）

**演示脚本**（面试当场可演）：
1. 打开 Agent 页 → 问"现在几点？顺便算一下 37 乘 89"
2. 屏幕实时显示：Thought「需要两个工具」→ Action current_time → Observation「2026-11-08 14:30」→ Action calculator(37*89) → Observation「3293」→ Final Answer「现在是…，37×89=3293」
3. 打开工作流页 → 展示一个 DAG 里嵌了 AGENT 节点
→ 一句话收尾：**"确定性流程用 DAG 编排，需要自主判断的地方用 Agent 节点，两者共存。"**

---

## 四、B 补丁模块：RAG 作为工具挂进来

**核心思路**：RAG 不用单独做平台，**做成一个 `Tool`**（`agent/tool/builtin/KnowledgeSearchTool.java`）——Agent 需要知识时就调它，这和真实企业里"RAG 是 Agent 的一个检索工具"完全一致。

- **P1（1-2天）最小闭环**：上传文档 → 分块 → 调 embedding API（或用简单 TF-IDF 兜底）→ 存 → 检索 topK → 返回片段。做成 `knowledge_search` 工具。
- **P2 升级**：混合检索（BM25 + 向量）+ 重排 + 引用溯源（返回带文档来源）。
- **P3**：前端知识库管理页（上传/列表/删除）。
- **简历价值**：Agent 工具体系里同时有「计算/时间/HTTP/知识检索」，证明你懂"工具生态"而不只是"能调模型"。

**为什么先 A 后 B**：Agent 是骨架，RAG 是往骨架上挂的一个器官。骨架立住了，RAG 就是 1-2 天的增量；反过来先做 RAG 平台，会和 Dify/各类开源 RAG 撞得更直接。

---

## 五、实施优先级与验收（按此顺序做，每步可停可展示）

| 顺序 | 里程碑 | 验收标准 | 可写进简历的硬点 |
|---|---|---|---|
| 1 | ToolRegistry + 3 内置工具 | 启动日志列 3 工具，describeAll 输出标准 schema | 自研工具注册表 + JSON Schema 协议 |
| 2 | AgentRuntime ReAct 循环 | 单测 3 用例绿（工具调用/超步数/容错） | 实现 ReAct 决策循环，含步数保护 |
| 3 | ConversationMemory + 2 表 | 单测压缩用例绿，会话落库可查 | 多轮记忆 + 上下文窗口摘要压缩 |
| 4 | AgentExecutor 挂进 DAG | START→AGENT→LLM→END 跑通，SSE 见内部步 | Agent 作为 NodeType 扩展，DAG/Agent 混合编排 |
| 5 | AgentController + 前端 Agent 页 | 网页对话，每步 Thought/Action/Observation 实时显示 | Agent 推理过程可视化 + SSE 流式 |
| 6 | （加分）MCP Client | 拉取外部工具清单并注册 | 接入 MCP 标准协议 |
| 7 | （B 补丁）KnowledgeSearchTool | 上传→检索→Agent 引用 | RAG 即 Agent 工具，含检索增强 |

**最低交付线 = 1~5**（约 7 天），到第 5 步就已经是一个**能演示、能讲、简历够硬**的 Agent 编排平台。

---

## 六、面试话术（这套架构能回答的难题）

| 面试问题 | 你的答案（基于本项目） |
|---|---|
| 大模型什么都能干，为什么还要编排层？ | 确定性（扣库存/审批不能随机）、成本（分步带最小上下文）、可运维（落库/重试/追踪）。Dify/n8n 都在扩张，市场证明。 |
| 你怎么实现 Agent？ | ReAct 循环：模型输出 thought+action → 调工具拿 observation → 回填继续，直到 final_answer；MAX_STEPS 防死循环；解析器容错。 |
| Agent 和 workflow 什么关系？ | 不是替代是对偶：DAG 管确定性骨架，AGENT 是我 NodeType 里的一种节点，混合编排。 |
| 工具怎么管理？ | Tool 接口 + ToolRegistry 自动收集 Spring Bean + JSON Schema 描述给模型；新增工具零侵入。 |
| 怎么防止 Agent 乱调工具/无限循环？ | 步数上限 + 工具白名单（节点 config 限定可用工具）+ 解析失败兜底 + 危险工具不注册。 |
| 多轮对话上下文怎么管？ | ConversationMemory，超长摘要压缩保留最近 N 轮。 |
| 你怎么接知识库？ | RAG 做成 `knowledge_search` 工具挂进 Agent，不是单独平台——符合企业"RAG 是 Agent 工具"的实践。 |

---

## 七、分工与边界

- **我（AI）可代写**：工程脚手架（Controller 骨架、DTO、Mapper、schema.sql、前端页面结构、Docker/配置）——机械性代码。
- **你自己敲（学习价值高）**：`AgentRuntime` 的 ReAct 循环、`AgentOutputParser` 容错逻辑、`ToolRegistry` 注册机制 —— 这三个是 Agent 的灵魂，面试深挖点全在这，必须自己写透。
- **不动的部分**：现有 DagScheduler/SSE/多模型/Docker 一行不改，纯增量扩展。

---

## 八、风险与止损

| 风险 | 应对 |
|---|---|
| 真模型 API 不稳/无 key | 先写 `FakeLlmClient` 跑通全部单测；演示时再用真 key |
| ReAct 输出格式模型不遵循 | 提示词强约束 + 解析器容错 + 温度调低（0.2） |
| 课程量大做不完 | 最低交付线是第 1~5 步；MCP 和 RAG 是可加的加分项，做不完就在文档留扩展点 |
| 项目变臃肿 | 全部新增在 `agent` 包内，与引擎物理隔离；引擎零改动 |

---

## 九、第一步该敲什么（今天就能开始）

1. 建包 `com.workflow.engine.agent.tool`，写 `Tool`/`ToolCall`/`ToolResult` 三个接口/record（10 分钟）
2. 写 `CalculatorTool` + `ToolRegistry`，启动看日志（30 分钟）
3. 写 `FakeLlmClient`（测试用，按序返回预置 JSON）+ `AgentRuntime` 最小循环（2 小时）
4. 写 `AgentRuntimeTest` 三个用例跑绿（1 小时）

做完这一步，你已经有了 Agent 的心脏——后面全是往上长。
