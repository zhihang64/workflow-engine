import { defineStore } from 'pinia'
import { ref } from 'vue'
import { workflowApi } from '@/api/workflows'
import type { WorkflowDefinition } from '@/types/models'

/**
 * 工作流列表状态仓库。
 *
 * <p>为什么用 Pinia 而不是把状态放在各自视图里：工作流列表要在「列表页 ↔ 编辑器」之间共享，
 * 编辑保存后需要让列表失效刷新；集中到 store 便于跨页面同步与统一管理 loading/error。
 */
export const useWorkflowStore = defineStore('workflow', () => {
  const list = ref<WorkflowDefinition[]>([])
  const loading = ref(false)
  const error = ref<string | null>(null)

  /** 拉取列表；force=true 时不复用缓存（保存/删除后调用） */
  async function fetchList() {
    loading.value = true
    error.value = null
    try {
      list.value = await workflowApi.list()
    } catch (e) {
      error.value = (e as Error).message
      throw e
    } finally {
      loading.value = false
    }
  }

  /** 删除后本地先行剔除，避免整表重拉（乐观更新，失败由调用方回滚提示） */
  function removeLocal(id: number) {
    list.value = list.value.filter((w) => w.id !== id)
  }

  return { list, loading, error, fetchList, removeLocal }
})
