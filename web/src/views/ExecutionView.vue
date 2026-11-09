<script setup lang="ts">
/**
 * 执行看板：触发执行 → SSE 实时点亮节点 → 历史列表 → 详情 → 取消。
 *
 * <p>三块内容：
 *  1) 顶部：填 input JSON 触发执行
 *  2) 左侧：该工作流的历史执行列表（可点选查看）
 *  3) 右侧：当前选中的执行详情（节点时间轴 + 顶部实时状态徽章）
 *
 * <p>SSE 生命周期：触发执行拿到 executionId 后立即订阅；收到 EXECUTION_STATUS 终态时
 * 关闭连接并重拉一次详情（保证输出/耗时落库数据完整，因为终态事件可能不带全部字段）。
 * 组件卸载时务必关闭，避免连接泄漏。
 */
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { executionApi, subscribeExecutionEvents } from '@/api/executions'
import { workflowApi } from '@/api/workflows'
import { ApiError } from '@/api/client'
import type {
  AgentStepEvent,
  ExecutionReplay,
  ExecutionStatus,
  NodeExecution,
  WorkflowExecution,
  WorkflowDefinition,
} from '@/types/models'
import ExecutionTimeline from '@/components/ExecutionTimeline.vue'
import ExecutionReplayView from '@/components/ExecutionReplay.vue'
import AgentChatView from '@/components/AgentChatView.vue'
import { STATUS_COLOR, STATUS_LABEL, formatDuration, formatTime, isTerminalStatus } from '@/utils/display'

const route = useRoute()
const router = useRouter()
const workflowId = computed(() => Number(route.params.id))

const workflow = ref<WorkflowDefinition | null>(null)
const history = ref<WorkflowExecution[]>([])
const current = ref<WorkflowExecution | null>(null)
const currentNodeExecs = ref<NodeExecution[]>([])

/** 当前查看的视图：'detail' 明细列表 / 'replay' 甘特回放 / 'agent' Agent 过程。 */
const viewMode = ref<'detail' | 'replay' | 'agent'>('detail')
/** 回放数据（选中执行后按需拉取；切到 replay 才请求，省一次往返）。 */
const replay = ref<ExecutionReplay | null>(null)
const replayLoading = ref(false)
/** Agent 单步事件流（按 nodeKey 归集，SSE AGENT_STEP 到达时累积）。 */
const agentSteps = ref<Record<string, AgentStepEvent[]>>({})

const inputText = ref('{\n  "query": "用一句话介绍自己"\n}')
const inputError = ref<string | null>(null)
const starting = ref(false)
const toast = ref<{ type: 'ok' | 'err'; msg: string } | null>(null)

let sse: { close: () => void } | null = null

function flash(type: 'ok' | 'err', msg: string) {
  toast.value = { type, msg }
  setTimeout(() => (toast.value = null), 2800)
}

onMounted(async () => {
  try {
    const detail = await workflowApi.detail(workflowId.value)
    workflow.value = detail.definition
    await loadHistory()
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
})

onBeforeUnmount(() => closeSse())

function closeSse() {
  if (sse) {
    sse.close()
    sse = null
  }
}

async function loadHistory() {
  try {
    history.value = await executionApi.history(workflowId.value, 1, 30)
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
}

/* ---------- 触发执行 ---------- */
async function startExecution() {
  inputError.value = null
  let input: Record<string, unknown> = {}
  const raw = inputText.value.trim()
  if (raw) {
    try {
      const parsed = JSON.parse(raw)
      if (typeof parsed !== 'object' || parsed === null || Array.isArray(parsed)) {
        inputError.value = 'input 必须是一个 JSON 对象，如 {"query":"..."}'
        return
      }
      input = parsed as Record<string, unknown>
    } catch (e) {
      inputError.value = `input 不是合法 JSON：${(e as Error).message}`
      return
    }
  }

  starting.value = true
  try {
    const { executionId } = await executionApi.start({ workflowId: workflowId.value, input })
    flash('ok', `已触发执行 #${executionId}`)
    await loadHistory()
    await selectExecution(executionId, true)
  } catch (e) {
    flash('err', (e as ApiError).message)
  } finally {
    starting.value = false
  }
}

/* ---------- 选中并订阅某个执行 ---------- */
async function selectExecution(id: number, subscribeIfRunning = false) {
  closeSse()
  replay.value = null
  agentSteps.value = {}
  try {
    const detail = await executionApi.detail(id)
    current.value = detail.execution
    currentNodeExecs.value = detail.nodes

    // 若当前正停在回放视图，选中新执行后立即补拉它的回放
    if (viewMode.value === 'replay') {
      await loadReplay(id)
    }

    const running = detail.execution.status === 'RUNNING' || detail.execution.status === 'PENDING'
    if (running || subscribeIfRunning) {
      subscribe(id)
    }
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
}

/* ---------- 回放 ---------- */
async function loadReplay(id: number) {
  replayLoading.value = true
  try {
    replay.value = await executionApi.replay(id)
  } catch (e) {
    flash('err', (e as ApiError).message)
  } finally {
    replayLoading.value = false
  }
}

/** 切换 明细 / 回放 / Agent：首次进对应视图且还没数据时拉一次。 */
async function switchMode(mode: 'detail' | 'replay' | 'agent') {
  viewMode.value = mode
  if (mode === 'replay' && current.value && !replay.value) {
    await loadReplay(current.value.id)
  }
}

function subscribe(id: number) {
  closeSse()
  sse = subscribeExecutionEvents(id, {
    onNodeStatus: (ev) => {
      // 就地更新对应节点明细；若还没有该节点（首次事件早于详情拉取），补一条占位
      const idx = currentNodeExecs.value.findIndex((n) => n.nodeKey === ev.nodeKey)
      if (idx >= 0) {
        const n = currentNodeExecs.value[idx]
        n.status = ev.status
        if (ev.durationMs != null) n.durationMs = ev.durationMs
      } else {
        currentNodeExecs.value.push({
          id: Date.now(),
          executionId: id,
          nodeId: null,
          nodeKey: ev.nodeKey,
          nodeType: ev.nodeType,
          status: ev.status,
          input: null,
          output: null,
          errorMessage: null,
          retryCount: 0,
          startedAt: null,
          finishedAt: null,
          durationMs: ev.durationMs,
          createdAt: null,
        })
      }
      // 顶层执行徽章跟随：任一节点 RUNNING 即显示执行中
      if (current.value && current.value.status === 'PENDING') {
        current.value.status = 'RUNNING'
      }
    },
    onExecutionStatus: async (ev) => {
      if (current.value) {
        current.value.status = ev.status as ExecutionStatus
        if (ev.errorMessage) current.value.errorMessage = ev.errorMessage
      }
      if (isTerminalStatus(ev.status)) {
        // 终态：关闭 SSE，重拉一次详情拿全字段（output / finishedAt / durationMs）
        closeSse()
        try {
          const detail = await executionApi.detail(id)
          current.value = detail.execution
          currentNodeExecs.value = detail.nodes
        } catch {
          /* 忽略：至少已有终态事件的信息 */
        }
        await loadHistory()
        // 已是终态，回放数据完整了；若正停在回放视图就重拉一次
        if (viewMode.value === 'replay') {
          await loadReplay(id)
        }
      }
    },
    onError: () => {
      // EventSource 会自带重连；若执行已终态，onExecutionStatus 已关闭，无需处理
    },
    onAgentStep: (ev) => {
      // Agent 单步过程：按 nodeKey 归集，累积成该节点的思考/行动/观察流
      const bucket = agentSteps.value[ev.nodeKey] ?? (agentSteps.value[ev.nodeKey] = [])
      bucket.push(ev)
    },
  })
}

/* ---------- 取消 ---------- */
async function cancelCurrent() {
  if (!current.value) return
  try {
    await executionApi.cancel(current.value.id)
    flash('ok', '已请求取消（进行中节点会在边界处收敛为 CANCELLED）')
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
}

const statusColor = computed(() =>
  current.value ? STATUS_COLOR[current.value.status] : 'var(--text-muted)',
)
const isRunnable = computed(() => current.value?.status === 'RUNNING' || current.value?.status === 'PENDING')

function statusLabel(s: string) {
  return STATUS_LABEL[s] ?? s
}
function pretty(raw: string | null): string {
  if (!raw) return '—'
  try {
    return JSON.stringify(JSON.parse(raw), null, 2)
  } catch {
    return raw
  }
}
</script>

<template>
  <div class="page">
    <header class="page-head">
      <div class="flex items-center gap-3">
        <button class="btn btn-ghost btn-sm" @click="router.push('/')">← 返回</button>
        <div>
          <h1 class="page-title">{{ workflow?.name ?? '执行看板' }}</h1>
          <p class="page-sub text-secondary mono">workflowId #{{ workflowId }}</p>
        </div>
      </div>
      <button class="btn btn-sm" @click="loadHistory">刷新历史</button>
    </header>

    <Transition name="fade">
      <div v-if="toast" class="toast" :class="toast.type">{{ toast.msg }}</div>
    </Transition>

    <!-- 触发区 -->
    <section class="card trigger">
      <div class="trigger-input">
        <label class="field-label">执行输入 input（JSON 对象，作为全局变量注入）</label>
        <textarea v-model="inputText" class="textarea" spellcheck="false" />
        <span v-if="inputError" class="config-error">{{ inputError }}</span>
      </div>
      <div class="trigger-side">
        <button class="btn btn-primary" :disabled="starting" @click="startExecution">
          {{ starting ? '触发中…' : '▶ 触发执行' }}
        </button>
        <p class="hint text-muted">
          触发后自动订阅 SSE，节点状态实时点亮。LLM 节点在 stub 模式下返回占位文本。
        </p>
      </div>
    </section>

    <div class="layout">
      <!-- 历史列表 -->
      <aside class="history card">
        <div class="panel-title">执行历史</div>
        <div v-if="history.length === 0" class="empty" style="padding: 24px">
          暂无执行记录
        </div>
        <div v-else class="history-list">
          <button
            v-for="h in history"
            :key="h.id"
            class="history-item"
            :class="{ active: current?.id === h.id }"
            @click="selectExecution(h.id)"
          >
            <span class="h-dot" :style="{ background: STATUS_COLOR[h.status] }" />
            <span class="h-id mono">#{{ h.id }}</span>
            <span class="h-status" :style="{ color: STATUS_COLOR[h.status] }">
              {{ statusLabel(h.status) }}
            </span>
            <span class="h-time text-muted">{{ formatTime(h.startedAt) }}</span>
          </button>
        </div>
      </aside>

      <!-- 详情 -->
      <section class="detail">
        <div v-if="!current" class="empty card" style="padding: 48px">
          <div style="font-size: 32px">📡</div>
          <div>触发一次执行，或从左侧选一条历史查看</div>
        </div>

        <template v-else>
          <div class="detail-head card">
            <div class="flex items-center gap-3">
              <span class="exec-id mono">执行 #{{ current.id }}</span>
              <span
                class="badge"
                :style="{ color: statusColor, background: statusColor + '22' }"
              >
                <span class="pulse-dot" :class="{ pulsing: isRunnable }" :style="{ background: statusColor }" />
                {{ statusLabel(current.status) }}
              </span>
              <span class="text-muted">耗时 {{ formatDuration(current.durationMs) }}</span>
              <span class="text-muted">{{ formatTime(current.startedAt) }} → {{ formatTime(current.finishedAt) }}</span>
            </div>
            <button
              v-if="isRunnable"
              class="btn btn-sm btn-danger"
              @click="cancelCurrent"
            >
              取消执行
            </button>
          </div>

          <div v-if="current.errorMessage" class="banner-error">
            ✕ {{ current.errorMessage }}
          </div>

          <div class="detail-grid">
            <div class="card block">
              <div class="block-head">
                <div class="panel-title" style="margin-bottom: 0">节点执行</div>
                <div class="segmented">
                  <button :class="{ on: viewMode === 'detail' }" @click="switchMode('detail')">明细</button>
                  <button :class="{ on: viewMode === 'replay' }" @click="switchMode('replay')">回放</button>
                  <button :class="{ on: viewMode === 'agent' }" @click="switchMode('agent')">Agent</button>
                </div>
              </div>
              <div v-if="viewMode === 'detail'">
                <ExecutionTimeline :nodes="currentNodeExecs" />
              </div>
              <div v-else-if="viewMode === 'replay'">
                <div v-if="replayLoading" class="empty">回放加载中…</div>
                <ExecutionReplayView v-else-if="replay" :replay="replay" />
                <div v-else class="empty">暂无回放数据</div>
              </div>
              <div v-else>
                <template v-if="Object.keys(agentSteps).length > 0">
                  <div
                    v-for="(steps, nodeKey) in agentSteps"
                    :key="nodeKey"
                    class="agent-block"
                  >
                    <div class="agent-block-title">节点 {{ nodeKey }}</div>
                    <AgentChatView :steps="steps" />
                  </div>
                </template>
                <div v-else class="empty">暂无 Agent 步骤（该执行没有 Agent 节点，或事件未记录）</div>
              </div>
            </div>

            <div class="card block">
              <div class="panel-title">输入 / 输出</div>
              <div class="io">
                <div class="io-label">input</div>
                <pre class="io-pre">{{ pretty(current.input) }}</pre>
                <div class="io-label">output</div>
                <pre class="io-pre">{{ pretty(current.output) }}</pre>
              </div>
            </div>
          </div>
        </template>
      </section>
    </div>
  </div>
</template>

<style scoped>
.page {
  padding: var(--sp-5) var(--sp-6);
  max-width: 1440px;
  margin: 0 auto;
}
.page-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: var(--sp-4);
}
.page-title {
  font-size: var(--fs-xl);
  font-weight: 700;
}
.page-sub {
  font-size: var(--fs-xs);
}
.trigger {
  display: flex;
  gap: var(--sp-4);
  padding: var(--sp-4);
  margin-bottom: var(--sp-4);
}
.trigger-input {
  flex: 1;
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.trigger-side {
  width: 240px;
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
}
.field-label {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-secondary);
}
.config-error {
  font-size: var(--fs-xs);
  color: var(--status-failed);
  font-family: var(--font-mono);
}
.hint {
  font-size: var(--fs-xs);
  line-height: 1.6;
}
.layout {
  display: grid;
  grid-template-columns: 280px 1fr;
  gap: var(--sp-4);
  align-items: start;
}
.history {
  padding: var(--sp-3);
}
.panel-title {
  font-size: var(--fs-sm);
  font-weight: 600;
  color: var(--text-secondary);
  text-transform: uppercase;
  letter-spacing: 0.05em;
  margin-bottom: var(--sp-3);
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: var(--sp-1);
  max-height: 70vh;
  overflow: auto;
}
.history-item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius);
  cursor: pointer;
  font-family: inherit;
  text-align: left;
  transition: background 0.12s, border-color 0.12s;
}
.history-item:hover {
  background: var(--bg-hover);
}
.history-item.active {
  background: var(--accent-dim);
  border-color: var(--accent);
}
.h-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.h-id {
  font-size: var(--fs-sm);
  color: var(--text-primary);
}
.h-status {
  font-size: var(--fs-xs);
  font-weight: 600;
}
.h-time {
  margin-left: auto;
  font-size: var(--fs-xs);
}
.detail {
  display: flex;
  flex-direction: column;
  gap: var(--sp-3);
  min-width: 0;
}
.detail-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: var(--sp-3) var(--sp-4);
}
.exec-id {
  font-size: var(--fs-lg);
  font-weight: 600;
}
.pulse-dot {
  width: 7px;
  height: 7px;
  border-radius: 50%;
}
.pulse-dot.pulsing {
  animation: pulse 1.2s ease-in-out infinite;
}
.detail-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--sp-3);
}
@media (max-width: 1100px) {
  .detail-grid {
    grid-template-columns: 1fr;
  }
}
.block {
  padding: var(--sp-4);
}
.block-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: var(--sp-3);
}
.segmented {  display: inline-flex;
  border: 1px solid var(--border);
  border-radius: var(--radius);
  overflow: hidden;
}
.agent-block {
  margin-bottom: var(--sp-4);
}
.agent-block:last-child {
  margin-bottom: 0;
}
.agent-block-title {
  font-size: var(--fs-xs);
  font-weight: 600;
  color: var(--text-secondary);
  margin-bottom: var(--sp-2);
  font-family: var(--font-mono);
}
.segmented button {
  font-family: inherit;
  font-size: var(--fs-xs);
  padding: 4px 12px;
  background: transparent;
  color: var(--text-secondary);
  border: none;
  cursor: pointer;
  transition: background 0.12s, color 0.12s;
}
.segmented button + button {
  border-left: 1px solid var(--border);
}
.segmented button.on {
  background: var(--accent-dim);
  color: var(--accent);
  font-weight: 600;
}
.io {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.io-label {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  text-transform: uppercase;
  letter-spacing: 0.05em;
}
.io-pre {
  margin: 0;
  padding: var(--sp-2);
  background: var(--bg-base);
  border: 1px solid var(--border);
  border-radius: var(--radius-sm);
  font-family: var(--font-mono);
  font-size: var(--fs-xs);
  color: var(--text-secondary);
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 200px;
  overflow: auto;
}
.banner-error {
  padding: var(--sp-3);
  background: rgba(248, 81, 73, 0.12);
  border: 1px solid var(--status-failed);
  border-radius: var(--radius);
  color: var(--status-failed);
  font-size: var(--fs-sm);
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
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.2s;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>
