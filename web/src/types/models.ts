/**
 * 领域类型定义 —— 严格对齐后端 Java record / 实体字段。
 *
 * <p>为什么手写而不是自动生成：后端就 5 张表 + 4 个 DTO，手写可控且能加注释。
 * 字段名必须与后端一字不差（Jackson 默认按字段名序列化），否则解析不到。
 */

/** 节点类型（与后端 NodeType 枚举一致） */
export type NodeType = 'START' | 'END' | 'LLM' | 'HTTP' | 'CONDITION' | 'AGENT'

/** 节点状态（与后端 NodeStatus 枚举一致） */
export type NodeStatus =
  | 'PENDING'
  | 'RUNNING'
  | 'SUCCESS'
  | 'FAILED'
  | 'SKIPPED'
  | 'CANCELLED'

/** 执行状态 = NodeStatus 的子集（执行记录只用这几种终态/运行态） */
export type ExecutionStatus = 'PENDING' | 'RUNNING' | 'SUCCESS' | 'FAILED' | 'CANCELLED'

/** 工作流定义状态 */
export type WorkflowStatus = 'DRAFT' | 'PUBLISHED' | 'ARCHIVED'

/** 节点传输对象（请求入参 / 详情出参共用，对应后端 NodeDTO） */
export interface NodeDTO {
  nodeKey: string
  name: string
  nodeType: NodeType
  config: string // JSON 字符串
  positionX: number | null
  positionY: number | null
}

/** 连线传输对象（对应后端 EdgeDTO） */
export interface EdgeDTO {
  sourceNodeKey: string
  targetNodeKey: string
  sourcePort: string | null // CONDITION 节点为 'true'/'false'，普通连线为 null
}

/** 创建工作流请求体（对应后端 CreateWorkflowRequest） */
export interface CreateWorkflowRequest {
  name: string
  description?: string | null
  nodes: NodeDTO[]
  edges: EdgeDTO[]
}

/** 工作流定义实体（对应后端 WorkflowDefinition） */
export interface WorkflowDefinition {
  id: number
  name: string
  description: string | null
  status: WorkflowStatus
  version: number
  createdAt: string | null
  updatedAt: string | null
}

/** 工作流详情（对应后端 WorkflowDetailVO） */
export interface WorkflowDetailVO {
  definition: WorkflowDefinition
  nodes: NodeDTO[]
  edges: EdgeDTO[]
}

/** 执行记录实体（对应后端 WorkflowExecution） */
export interface WorkflowExecution {
  id: number
  workflowId: number
  status: ExecutionStatus
  input: string | null // JSON 字符串
  output: string | null // JSON 字符串
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
  durationMs: number | null
  version: number
  createdAt: string | null
}

/** 节点执行明细实体（对应后端 NodeExecution） */
export interface NodeExecution {
  id: number
  executionId: number
  nodeId: number | null
  nodeKey: string
  nodeType: NodeType
  status: NodeStatus
  input: string | null
  output: string | null
  errorMessage: string | null
  retryCount: number
  startedAt: string | null
  finishedAt: string | null
  durationMs: number | null
  createdAt: string | null
}

/** 执行详情响应（GET /api/executions/{id}） */
export interface ExecutionDetail {
  execution: WorkflowExecution
  nodes: NodeExecution[]
}

/* ---------- 回放视图（对应后端 ExecutionReplayVO / ReplayNodeVO，V1.1 · D2） ---------- */

/** 回放中的单个节点：按时序 + 依赖重组后的一张卡（比 NodeExecution 多 offsetMs / dependsOn）。 */
export interface ReplayNode {
  nodeKey: string
  nodeType: NodeType
  status: NodeStatus
  input: string | null
  output: string | null
  errorMessage: string | null
  retryCount: number
  startedAt: string | null
  finishedAt: string | null
  durationMs: number | null
  /** 相对整次执行起点的毫秒偏移，前端时间轴横向定位用 */
  offsetMs: number | null
  /** 上游依赖的节点 key 列表（来自 workflow_edges） */
  dependsOn: string[]
}

/** 回放响应（GET /api/executions/{id}/replay） */
export interface ExecutionReplay {
  executionId: number
  workflowId: number
  status: ExecutionStatus
  input: string | null
  output: string | null
  errorMessage: string | null
  startedAt: string | null
  finishedAt: string | null
  durationMs: number | null
  traceId: string | null
  nodes: ReplayNode[]
}

/** 触发执行的请求体（POST /api/executions） */
export interface StartExecutionRequest {
  workflowId: number
  input: Record<string, unknown>
}

/** 触发执行响应 */
export interface StartExecutionResponse {
  executionId: number
}

/* ---------- SSE 事件负载（对应后端 NodeStatusEvent / ExecutionStatusEvent） ---------- */

export interface NodeStatusEvent {
  executionId: number
  nodeKey: string
  nodeType: NodeType
  status: NodeStatus
  durationMs: number | null
  timestamp: number
}

export interface ExecutionStatusEvent {
  executionId: number
  status: ExecutionStatus
  errorNode: string | null
  errorMessage: string | null
  timestamp: number
}

/**
 * Agent 单步事件负载（对应后端 AgentStepEvent，SSE 事件名 AGENT_STEP）。
 * phase 标识这一步是思考/行动/观察/最终答案中的哪一种，前端据此渲染不同气泡。
 */
export interface AgentStepEvent {
  executionId: number
  nodeKey: string
  step: number
  phase: 'THOUGHT' | 'ACTION' | 'OBSERVATION' | 'FINAL'
  thought: string | null
  action: string | null
  actionArgs: string | null
  observation: string | null
  finalAnswer: string | null
  timestamp: number
}
