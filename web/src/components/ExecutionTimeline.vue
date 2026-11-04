<script setup lang="ts">
/**
 * 节点执行时间轴：展示一次执行中各节点的状态/耗时/输出。
 *
 * <p>用于执行看板详情与 SSE 实时更新：父级传入 nodes 数组，SSE 收到 NODE_STATUS 时
 * 直接改对应元素的 status/durationMs，本组件被动重渲染。展开行可看 output / errorMessage。
 */
import { ref } from 'vue'
import type { NodeExecution } from '@/types/models'
import {
  NODE_TYPE_COLOR,
  NODE_TYPE_LABEL,
  STATUS_COLOR,
  STATUS_LABEL,
  formatDuration,
  formatTime,
} from '@/utils/display'

defineProps<{ nodes: NodeExecution[] }>()

const expanded = ref<Set<number>>(new Set())
function toggle(id: number) {
  if (expanded.value.has(id)) expanded.value.delete(id)
  else expanded.value.add(id)
  // 触发响应式（Set 的增删 Vue3 能追踪，这里 reassign 更稳）
  expanded.value = new Set(expanded.value)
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
  <div class="timeline">
    <div v-if="nodes.length === 0" class="empty">暂无节点执行明细</div>
    <div
      v-for="n in nodes"
      :key="n.id"
      class="tl-item"
      :class="{ open: expanded.has(n.id) }"
    >
      <div class="tl-row" @click="toggle(n.id)">
        <span class="tl-caret">{{ expanded.has(n.id) ? '▾' : '▸' }}</span>
        <span class="tl-dot" :style="{ background: STATUS_COLOR[n.status] }" />
        <span class="tl-type" :style="{ color: NODE_TYPE_COLOR[n.nodeType] }">
          {{ NODE_TYPE_LABEL[n.nodeType] ?? n.nodeType }}
        </span>
        <span class="tl-key mono">{{ n.nodeKey }}</span>
        <span class="tl-spacer" />
        <span class="tl-dur mono text-secondary">{{ formatDuration(n.durationMs) }}</span>
        <span class="badge" :style="{ color: STATUS_COLOR[n.status], background: STATUS_COLOR[n.status] + '22' }">
          {{ STATUS_LABEL[n.status] ?? n.status }}
        </span>
      </div>

      <div v-if="expanded.has(n.id)" class="tl-detail">
        <div class="tl-meta">
          <span>开始：{{ formatTime(n.startedAt) }}</span>
          <span>结束：{{ formatTime(n.finishedAt) }}</span>
          <span>重试：{{ n.retryCount }}</span>
        </div>
        <div v-if="n.errorMessage" class="tl-error">✕ {{ n.errorMessage }}</div>
        <div class="tl-block">
          <div class="tl-block-title">input</div>
          <pre class="tl-pre">{{ pretty(n.input) }}</pre>
        </div>
        <div class="tl-block">
          <div class="tl-block-title">output</div>
          <pre class="tl-pre">{{ pretty(n.output) }}</pre>
        </div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.timeline {
  display: flex;
  flex-direction: column;
  gap: var(--sp-1);
}
.tl-item {
  border: 1px solid var(--border);
  border-radius: var(--radius);
  background: var(--bg-elevated);
  overflow: hidden;
}
.tl-item.open {
  border-color: var(--border-strong);
}
.tl-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  cursor: pointer;
  user-select: none;
}
.tl-row:hover {
  background: var(--bg-hover);
}
.tl-caret {
  color: var(--text-muted);
  font-size: 10px;
  width: 12px;
}
.tl-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.tl-type {
  font-size: var(--fs-xs);
  font-weight: 700;
  min-width: 38px;
}
.tl-key {
  font-size: var(--fs-sm);
  color: var(--text-primary);
}
.tl-spacer {
  flex: 1;
}
.tl-dur {
  font-size: var(--fs-xs);
}
.tl-detail {
  padding: var(--sp-3);
  border-top: 1px solid var(--border);
  background: var(--bg-panel);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.tl-meta {
  display: flex;
  gap: var(--sp-4);
  font-size: var(--fs-xs);
  color: var(--text-muted);
}
.tl-error {
  padding: var(--sp-2);
  background: rgba(248, 81, 73, 0.1);
  border-left: 2px solid var(--status-failed);
  color: var(--status-failed);
  font-size: var(--fs-sm);
  border-radius: var(--radius-sm);
}
.tl-block-title {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  text-transform: uppercase;
  letter-spacing: 0.05em;
  margin-bottom: 4px;
}
.tl-pre {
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
  max-height: 240px;
  overflow: auto;
}
</style>
