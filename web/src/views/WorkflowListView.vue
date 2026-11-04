<script setup lang="ts">
/**
 * 工作流列表页：卡片网格展示所有定义，支持新建/编辑/删除/发布归档/去执行。
 *
 * <p>状态徽章、按钮可用性都由 WorkflowStatus 决定：
 *  - DRAFT     可编辑/发布/删除
 *  - PUBLISHED 可去执行/归档（暂不允许改节点，编辑入口仍开放但不强拦）
 *  - ARCHIVED  只读，不出现执行入口
 */
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { useWorkflowStore } from '@/stores/workflowStore'
import { workflowApi } from '@/api/workflows'
import { ApiError } from '@/api/client'
import type { WorkflowDefinition, WorkflowStatus } from '@/types/models'
import { formatTime } from '@/utils/display'

const router = useRouter()
const store = useWorkflowStore()

const busyId = ref<number | null>(null)
const toast = ref<{ type: 'ok' | 'err'; msg: string } | null>(null)

const STATUS_META: Record<WorkflowStatus, { label: string; color: string }> = {
  DRAFT: { label: '草稿', color: 'var(--status-pending)' },
  PUBLISHED: { label: '已发布', color: 'var(--status-success)' },
  ARCHIVED: { label: '已归档', color: 'var(--text-muted)' },
}

onMounted(() => {
  store.fetchList().catch(() => {})
})

function flash(type: 'ok' | 'err', msg: string) {
  toast.value = { type, msg }
  setTimeout(() => (toast.value = null), 2600)
}

function createNew() {
  router.push({ name: 'workflow-editor', params: { id: 'new' } })
}

function edit(w: WorkflowDefinition) {
  router.push({ name: 'workflow-editor', params: { id: String(w.id) } })
}

function goExec(w: WorkflowDefinition) {
  router.push({ name: 'execution', params: { id: String(w.id) } })
}

async function changeStatus(w: WorkflowDefinition, status: WorkflowStatus) {
  busyId.value = w.id
  try {
    await workflowApi.updateStatus(w.id, status)
    flash('ok', `已${status === 'PUBLISHED' ? '发布' : '归档'}「${w.name}」`)
    await store.fetchList()
  } catch (e) {
    flash('err', (e as ApiError).message)
  } finally {
    busyId.value = null
  }
}

async function remove(w: WorkflowDefinition) {
  if (!confirm(`确认删除工作流「${w.name}」？此操作不可撤销。`)) return
  busyId.value = w.id
  try {
    await workflowApi.remove(w.id)
    store.removeLocal(w.id)
    flash('ok', `已删除「${w.name}」`)
  } catch (e) {
    // 后端有执行记录时返回 409，这里直接展示后端的 message
    flash('err', (e as ApiError).message)
  } finally {
    busyId.value = null
  }
}
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div>
        <h1 class="page-title">工作流</h1>
        <p class="page-sub text-secondary">
          编排 LLM / HTTP / 条件分支的 DAG，发布后触发执行并实时观察每个节点。
        </p>
      </div>
      <div class="flex gap-2">
        <button class="btn" :disabled="store.loading" @click="store.fetchList()">
          {{ store.loading ? '刷新中…' : '刷新' }}
        </button>
        <button class="btn btn-primary" @click="createNew">+ 新建工作流</button>
      </div>
    </header>

    <Transition name="fade">
      <div v-if="toast" class="toast" :class="toast.type">{{ toast.msg }}</div>
    </Transition>

    <div v-if="store.error" class="banner-error">{{ store.error }}</div>

    <div v-if="store.loading && store.list.length === 0" class="empty">
      <div class="spinner" />
      <div>加载中…</div>
    </div>

    <div v-else-if="store.list.length === 0" class="empty card" style="padding: 64px">
      <div style="font-size: 40px">🧩</div>
      <div>还没有工作流</div>
      <button class="btn btn-primary" @click="createNew">创建第一个工作流</button>
    </div>

    <div v-else class="grid">
      <article v-for="w in store.list" :key="w.id" class="wf-card card">
        <div class="wf-card-top">
          <span
            class="badge"
            :style="{ color: STATUS_META[w.status].color, background: STATUS_META[w.status].color + '22' }"
          >
            {{ STATUS_META[w.status].label }}
          </span>
          <span class="mono text-muted">#{{ w.id }}</span>
        </div>

        <h3 class="wf-name" :title="w.name">{{ w.name }}</h3>
        <p class="wf-desc text-secondary">{{ w.description || '（无描述）' }}</p>
        <div class="wf-meta text-muted">
          <span>更新：{{ formatTime(w.updatedAt) }}</span>
        </div>

        <div class="wf-actions">
          <button class="btn btn-sm" :disabled="busyId === w.id" @click="edit(w)">编辑</button>
          <button
            v-if="w.status === 'DRAFT'"
            class="btn btn-sm btn-primary"
            :disabled="busyId === w.id"
            @click="changeStatus(w, 'PUBLISHED')"
          >
            发布
          </button>
          <button
            v-if="w.status === 'PUBLISHED'"
            class="btn btn-sm btn-primary"
            :disabled="busyId === w.id"
            @click="goExec(w)"
          >
            执行
          </button>
          <button
            v-if="w.status === 'PUBLISHED'"
            class="btn btn-sm"
            :disabled="busyId === w.id"
            @click="changeStatus(w, 'ARCHIVED')"
          >
            归档
          </button>
          <button
            v-if="w.status === 'ARCHIVED'"
            class="btn btn-sm"
            :disabled="busyId === w.id"
            @click="changeStatus(w, 'PUBLISHED')"
          >
            重新发布
          </button>
          <button
            class="btn btn-sm btn-danger"
            :disabled="busyId === w.id"
            @click="remove(w)"
          >
            删除
          </button>
        </div>
      </article>
    </div>
  </div>
</template>

<style scoped>
.page {
  padding: var(--sp-5) var(--sp-6);
  max-width: 1280px;
  margin: 0 auto;
}
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--sp-4);
  margin-bottom: var(--sp-5);
}
.page-title {
  font-size: var(--fs-xl);
  font-weight: 700;
}
.page-sub {
  margin-top: var(--sp-1);
  font-size: var(--fs-sm);
}
.grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
  gap: var(--sp-4);
}
.wf-card {
  padding: var(--sp-4);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
  transition: border-color 0.15s, transform 0.1s;
}
.wf-card:hover {
  border-color: var(--border-strong);
  transform: translateY(-2px);
}
.wf-card-top {
  display: flex;
  justify-content: space-between;
  align-items: center;
}
.wf-name {
  font-size: var(--fs-lg);
  font-weight: 600;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.wf-desc {
  font-size: var(--fs-sm);
  min-height: 34px;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
}
.wf-meta {
  font-size: var(--fs-xs);
}
.wf-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--sp-2);
  margin-top: var(--sp-2);
  padding-top: var(--sp-3);
  border-top: 1px solid var(--border);
}
.toast {
  position: fixed;
  top: 20px;
  right: 24px;
  padding: var(--sp-2) var(--sp-4);
  border-radius: var(--radius);
  font-size: var(--fs-sm);
  z-index: 200;
  box-shadow: var(--shadow);
}
.toast.ok {
  background: var(--status-success);
  color: #04120a;
}
.toast.err {
  background: var(--status-failed);
  color: #fff;
}
.banner-error {
  padding: var(--sp-3);
  margin-bottom: var(--sp-4);
  background: rgba(248, 81, 73, 0.12);
  border: 1px solid var(--status-failed);
  border-radius: var(--radius);
  color: var(--status-failed);
  font-size: var(--fs-sm);
}
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>
