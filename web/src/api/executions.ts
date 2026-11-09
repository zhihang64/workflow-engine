import { http } from './client'
import type {
  AgentStepEvent,
  ExecutionDetail,
  ExecutionReplay,
  ExecutionStatusEvent,
  NodeStatusEvent,
  StartExecutionRequest,
  StartExecutionResponse,
  WorkflowExecution,
} from '@/types/models'

/**
 * 执行管理接口（对应后端 ExecutionController，@RequestMapping("/api/executions")）。
 */
export const executionApi = {
  /** 触发执行：POST /api/executions → { executionId } */
  start: (req: StartExecutionRequest) =>
    http.post<StartExecutionResponse>('/api/executions', req),

  /** 详情：GET /api/executions/{id} → { execution, nodes } */
  detail: (id: number) => http.get<ExecutionDetail>(`/api/executions/${id}`),

  /**
   * 回放：GET /api/executions/{id}/replay → ExecutionReplay。
   * 与 detail 的区别：节点按真实开始时间排序，并带 offsetMs（相对偏移）+ dependsOn（上游依赖）。
   */
  replay: (id: number) => http.get<ExecutionReplay>(`/api/executions/${id}/replay`),

  /** 历史：GET /api/executions?workflowId=&page=&size= （按 startedAt 倒序） */
  history: (workflowId: number, page = 1, size = 20) =>
    http.get<WorkflowExecution[]>(
      `/api/executions?workflowId=${workflowId}&page=${page}&size=${size}`,
    ),

  /** 取消：POST /api/executions/{id}/cancel → 202（受理）/ 409（已结束，抛 ApiError） */
  cancel: (id: number) => http.post<unknown>(`/api/executions/${id}/cancel`),
}

/**
 * SSE 订阅器：把 EventSource 的两个具名事件（NODE_STATUS / EXECUTION_STATUS）
 * 转成回调，返回一个可关闭的句柄。
 *
 * <p>为什么不直接用 EventSource：原生 EventSource 只有 onmessage（不区分 event name），
 * 而后端用 {@code SseEmitter.event().name("NODE_STATUS")} 发了具名事件，
 * 必须用 addEventListener('NODE_STATUS', ...) 才能收到。这里封装掉该细节。
 *
 * <p>断线处理：EventSource 自身会自动重连（默认 3s）；执行结束后后端会 complete 连接，
 * 此时 onerror 会触发，需在完成回调里主动 close，避免无谓重连。
 */
export function subscribeExecutionEvents(
  executionId: number,
  handlers: {
    onNodeStatus: (e: NodeStatusEvent) => void
    onExecutionStatus: (e: ExecutionStatusEvent) => void
    onAgentStep?: (e: AgentStepEvent) => void
    onError?: (err: Event) => void
  },
): { close: () => void } {
  const es = new EventSource(`/api/executions/${executionId}/events`)

  const nodeListener = (ev: MessageEvent) => {
    try {
      handlers.onNodeStatus(JSON.parse(ev.data) as NodeStatusEvent)
    } catch {
      /* 忽略单条脏数据，不影响后续事件 */
    }
  }
  const execListener = (ev: MessageEvent) => {
    try {
      handlers.onExecutionStatus(JSON.parse(ev.data) as ExecutionStatusEvent)
    } catch {
      /* 同上 */
    }
  }
  const agentListener = (ev: MessageEvent) => {
    try {
      handlers.onAgentStep?.(JSON.parse(ev.data) as AgentStepEvent)
    } catch {
      /* 同上 */
    }
  }

  es.addEventListener('NODE_STATUS', nodeListener)
  es.addEventListener('EXECUTION_STATUS', execListener)
  es.addEventListener('AGENT_STEP', agentListener)
  es.onerror = (err) => {
    handlers.onError?.(err)
  }

  return {
    close: () => {
      es.removeEventListener('NODE_STATUS', nodeListener)
      es.removeEventListener('EXECUTION_STATUS', execListener)
      es.removeEventListener('AGENT_STEP', agentListener)
      es.close()
    },
  }
}
