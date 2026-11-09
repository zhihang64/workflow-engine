<script setup lang="ts">
/**
 * 执行回放时间轴（V1.1 · D2）。
 *
 * <p><b>和 ExecutionTimeline 的区别</b>：ExecutionTimeline 是「明细列表」，一行一个节点，只看状态/输出；
 * 本组件是「甘特式时间轴」—— 每个节点是一根横条，横向位置由 offsetMs 决定、长度由 durationMs 决定，
 * 一眼看出谁先跑、谁跑了多久、哪些是并行重叠的，并标出依赖上游（dependsOn）。这正是 Dify 那种
 * 黑盒执行最缺的可观测视角。
 *
 * <p>数据来自 GET /api/executions/{id}/replay（ExecutionReplay），节点已按真实开始时间排好并带派生字段。
 */
import { computed, ref } from 'vue'
import type { ExecutionReplay, ReplayNode } from '@/types/models'
import {
  NODE_TYPE_COLOR,
  NODE_TYPE_LABEL,
  STATUS_COLOR,
  STATUS_LABEL,
  formatDuration,
  formatTime,
} from '@/utils/display'

const props = defineProps<{ replay: ExecutionReplay }>()

const expanded = ref<Set<string>>(new Set())
function toggle(key: string) {
  if (expanded.value.has(key)) expanded.value.delete(key)
  else expanded.value.add(key)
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

/** 时间轴总跨度：取所有节点 offsetMs+durationMs 的最大值，做横条比例尺的分母。 */
const span = computed(() => {
  let max = 1
  for (const n of props.replay.nodes) {
    const end = (n.offsetMs ?? 0) + (n.durationMs ?? 0)
    if (end > max) max = end
  }
  return max
})

/** 每根横条的 left%（起点）与 width%（长度）；无偏移的（被跳过）退回 0；最小时宽 1.5% 保证可见。 */
function barStyle(n: ReplayNode) {
  const left = ((n.offsetMs ?? 0) / span.value) * 100
  const width = Math.max(((n.durationMs ?? 0) / span.value) * 100, 1.5)
  return {
    left: `${left}%`,
    width: `${width}%`,
    background: STATUS_COLOR[n.status],
  }
}

/** 横轴上画 0/25/50/75/100% 五条刻度对应的毫秒值。 */
const ticks = computed(() => [0, 0.25, 0.5, 0.75, 1].map((p) => Math.round(span.value * p)))
</script>

<template>
  <div class="replay">
    <!-- 顶部执行摘要 -->
    <div class="rp-summary">
      <span class="badge" :style="{ color: STATUS_COLOR[replay.status], background: STATUS_COLOR[replay.status] + '22' }">
        {{ STATUS_LABEL[replay.status] ?? replay.status }}
      </span>
      <span class="text-muted">总耗时 {{ formatDuration(replay.durationMs) }}</span>
      <span class="text-muted">节点数 {{ replay.nodes.length }}</span>
      <span v-if="replay.traceId" class="text-muted mono">trace {{ replay.traceId }}</span>
    </div>

    <div v-if="replay.nodes.length === 0" class="empty">该次执行没有节点明细</div>

    <template v-else>
      <!-- 时间刻度 -->
      <div class="rp-axis">
        <span class="rp-axis-label" />
        <div class="rp-axis-track">
          <span v-for="(t, i) in ticks" :key="i" class="rp-tick" :style="{ left: i * 25 + '%' }">
            {{ t }}ms
          </span>
        </div>
      </div>

      <!-- 每个节点一行：左侧文字 + 右侧甘特条 -->
      <div v-for="n in replay.nodes" :key="n.nodeKey" class="rp-item" :class="{ open: expanded.has(n.nodeKey) }">
        <div class="rp-row" @click="toggle(n.nodeKey)">
          <div class="rp-label">
            <span class="tl-dot" :style="{ background: STATUS_COLOR[n.status] }" />
            <span class="rp-type" :style="{ color: NODE_TYPE_COLOR[n.nodeType] }">
              {{ NODE_TYPE_LABEL[n.nodeType] ?? n.nodeType }}
            </span>
            <span class="rp-key mono">{{ n.nodeKey }}</span>
            <span class="rp-deps text-muted" v-if="n.dependsOn.length">
              ← {{ n.dependsOn.join(', ') }}
            </span>
          </div>
          <div class="rp-track">
            <div class="rp-bar" :style="barStyle(n)" :title="`${n.nodeKey} · ${formatDuration(n.durationMs)} @+${n.offsetMs ?? 0}ms`">
              <span class="rp-bar-text">{{ formatDuration(n.durationMs) }}</span>
            </div>
          </div>
          <span class="rp-caret">{{ expanded.has(n.nodeKey) ? '▾' : '▸' }}</span>
        </div>

        <div v-if="expanded.has(n.nodeKey)" class="rp-detail">
          <div class="rp-meta">
            <span>开始：{{ formatTime(n.startedAt) }}</span>
            <span>结束：{{ formatTime(n.finishedAt) }}</span>
            <span>偏移：+{{ n.offsetMs ?? 0 }}ms</span>
            <span>重试：{{ n.retryCount }}</span>
          </div>
          <div v-if="n.errorMessage" class="rp-error">✕ {{ n.errorMessage }}</div>
          <div class="rp-block">
            <div class="rp-block-title">input</div>
            <pre class="rp-pre">{{ pretty(n.input) }}</pre>
          </div>
          <div class="rp-block">
            <div class="rp-block-title">output</div>
            <pre class="rp-pre">{{ pretty(n.output) }}</pre>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.replay {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.rp-summary {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  flex-wrap: wrap;
  font-size: var(--fs-xs);
  margin-bottom: var(--sp-1);
}
.badge {
  padding: 2px 8px;
  border-radius: var(--radius-sm);
  font-size: var(--fs-xs);
  font-weight: 600;
}
.rp-axis {
  display: flex;
  align-items: flex-end;
  font-size: 10px;
  color: var(--text-muted);
  padding-bottom: 2px;
  border-bottom: 1px dashed var(--border);
}
.rp-axis-label {
  width: 220px;
  flex-shrink: 0;
}
.rp-axis-track {
  position: relative;
  flex: 1;
  height: 14px;
}
.rp-tick {
  position: absolute;
  transform: translateX(-50%);
  white-space: nowrap;
}
.rp-item {
  border: 1px solid var(--border);
  border-radius: var(--radius);
  background: var(--bg-elevated);
  overflow: hidden;
}
.rp-item.open {
  border-color: var(--border-strong);
}
.rp-row {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  cursor: pointer;
  user-select: none;
}
.rp-row:hover {
  background: var(--bg-hover);
}
.rp-label {
  width: 220px;
  flex-shrink: 0;
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  overflow: hidden;
}
.tl-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
}
.rp-type {
  font-size: var(--fs-xs);
  font-weight: 700;
  min-width: 36px;
}
.rp-key {
  font-size: var(--fs-sm);
  color: var(--text-primary);
  white-space: nowrap;
}
.rp-deps {
  font-size: 10px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.rp-track {
  position: relative;
  flex: 1;
  height: 20px;
  background: var(--bg-base);
  border-radius: var(--radius-sm);
}
.rp-bar {
  position: absolute;
  top: 3px;
  height: 14px;
  border-radius: var(--radius-sm);
  opacity: 0.85;
  min-width: 2px;
  display: flex;
  align-items: center;
  overflow: hidden;
  transition: opacity 0.12s;
}
.rp-bar:hover {
  opacity: 1;
}
.rp-bar-text {
  font-size: 9px;
  color: #04120a;
  font-family: var(--font-mono);
  padding: 0 4px;
  white-space: nowrap;
  font-weight: 600;
}
.rp-caret {
  color: var(--text-muted);
  font-size: 10px;
  width: 12px;
  flex-shrink: 0;
}
.rp-detail {
  padding: var(--sp-3);
  border-top: 1px solid var(--border);
  background: var(--bg-panel);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.rp-meta {
  display: flex;
  gap: var(--sp-4);
  flex-wrap: wrap;
  font-size: var(--fs-xs);
  color: var(--text-muted);
}
.rp-error {
  padding: var(--sp-2);
  background: rgba(248, 81, 73, 0.1);
  border-left: 2px solid var(--status-failed);
  color: var(--status-failed);
  font-size: var(--fs-sm);
  border-radius: var(--radius-sm);
}
.rp-block-title {
  font-size: var(--fs-xs);
  color: var(--text-muted);
  text-transform: uppercase;
  letter-spacing: 0.05em;
  margin-bottom: 4px;
}
.rp-pre {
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
  max-height: 220px;
  overflow: auto;
}
</style>
