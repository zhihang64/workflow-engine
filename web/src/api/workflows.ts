import { http } from './client'
import type {
  CreateWorkflowRequest,
  WorkflowDefinition,
  WorkflowDetailVO,
  WorkflowStatus,
} from '@/types/models'

/**
 * 工作流定义管理接口（对应后端 WorkflowDefinitionController，@RequestMapping("/api/workflows")）。
 * 六个端点一一对应，路径/方法必须与后端保持一致。
 */
export const workflowApi = {
  /** 创建：POST /api/workflows → 201 { id } */
  create: (req: CreateWorkflowRequest) =>
    http.post<{ id: number }>('/api/workflows', req),

  /** 列表：GET /api/workflows */
  list: () => http.get<WorkflowDefinition[]>('/api/workflows'),

  /** 详情：GET /api/workflows/{id} → { definition, nodes, edges } */
  detail: (id: number) => http.get<WorkflowDetailVO>(`/api/workflows/${id}`),

  /** 改状态（发布/归档）：PUT /api/workflows/{id}/status?status=PUBLISHED */
  updateStatus: (id: number, status: WorkflowStatus) =>
    http.put<void>(`/api/workflows/${id}/status?status=${encodeURIComponent(status)}`),

  /** 改名：PUT /api/workflows/{id}/name?name=xxx */
  updateName: (id: number, name: string) =>
    http.put<void>(`/api/workflows/${id}/name?name=${encodeURIComponent(name)}`),

  /** 删除：DELETE /api/workflows/{id} → 204；有执行记录时后端返回 409 */
  remove: (id: number) => http.delete<void>(`/api/workflows/${id}`),
}
