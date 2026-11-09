<script setup lang="ts">
/**
 * AgentChatView —— Agent 节点的 ReAct 过程可视化（V1.1 · D5-6）。
 *
 * <p><b>为什么单独做成一个组件</b>：Agent 节点的 SSE 事件是「过程流」（AGENT_STEP），
 * 和普通节点的「生命周期」（NODE_STATUS）语义不同，渲染也完全不同——后者是一条状态，
 * 前者是一串思考/行动/观察/答案的气泡。把过程渲染独立成组件，ExecutionView 只管收集事件。
 *
 * <p>气泡按 step 分组：同一 step 里依次是 Thought（灰）→ Action（蓝）→ Observation（绿）；
 * 最后一轮是 Thought → FinalAnswer（紫）。像看一个人「思考怎么做、做了什么、得到什么」。
 */
import { computed } from 'vue'
import type { AgentStepEvent } from '@/types/models'

const props = defineProps<{
  /** 该 Agent 节点的全部单步事件（按到达顺序） */
  steps: AgentStepEvent[]
}>()

/** 按 step 分组，组内按 phase 语义排序：THOUGHT → ACTION → OBSERVATION → FINAL。 */
const PHASE_ORDER: Record<string, number> = { THOUGHT: 0, ACTION: 1, OBSERVATION: 2, FINAL: 3 }

const grouped = computed(() => {
  const map = new Map<number, AgentStepEvent[]>()
  for (const s of props.steps) {
    if (!map.has(s.step)) map.set(s.step, [])
    map.get(s.step)!.push(s)
  }
  return [...map.entries()]
    .sort((a, b) => a[0] - b[0])
    .map(([step, list]) => ({
      step,
      items: list
        .slice()
        .sort((a, b) => (PHASE_ORDER[a.phase] ?? 9) - (PHASE_ORDER[b.phase] ?? 9)),
    }))
})

const PHASE_META: Record<string, { label: string; icon: string; cls: string }> = {
  THOUGHT: { label: '思考', icon: '💭', cls: 'thought' },
  ACTION: { label: '行动', icon: '🔧', cls: 'action' },
  OBSERVATION: { label: '观察', icon: '👀', cls: 'observation' },
  FINAL: { label: '最终答案', icon: '✅', cls: 'final' },
}

function meta(phase: string) {
  return PHASE_META[phase] ?? { label: phase, icon: '•', cls: 'thought' }
}

/** 取出该事件在本气泡里要显示的主文本。 */
function bodyText(e: AgentStepEvent): string {
  switch (e.phase) {
    case 'THOUGHT':
      return e.thought ?? ''
    case 'ACTION':
      return `${e.action ?? ''}(${e.actionArgs ?? ''})`
    case 'OBSERVATION':
      return e.observation ?? ''
    case 'FINAL':
      return e.finalAnswer ?? ''
    default:
      return ''
  }
}
</script>

<template>
  <div class="agent-chat">
    <div v-if="grouped.length === 0" class="agent-empty">
      暂无 Agent 步骤（该节点可能未执行、或未推送 AGENT_STEP 事件）
    </div>

    <div v-for="g in grouped" :key="g.step" class="agent-step">
      <div class="step-label">第 {{ g.step }} 步</div>
      <div
        v-for="(e, i) in g.items"
        :key="i"
        class="bubble"
        :class="meta(e.phase).cls"
      >
        <span class="bubble-icon">{{ meta(e.phase).icon }}</span>
        <span class="bubble-tag">{{ meta(e.phase).label }}</span>
        <span class="bubble-text">{{ bodyText(e) }}</span>
      </div>
    </div>
  </div>
</template>

<style scoped>
.agent-chat {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 4px;
}
.agent-empty {
  color: var(--muted, #888);
  font-size: 13px;
  padding: 16px 0;
  text-align: center;
}
.agent-step {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.step-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--muted, #888);
  letter-spacing: 0.02em;
}
.bubble {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  border-left: 3px solid transparent;
  font-size: 13px;
  line-height: 1.6;
  background: var(--surface-2, #f5f6f8);
  word-break: break-word;
}
.bubble-icon {
  flex-shrink: 0;
}
.bubble-tag {
  flex-shrink: 0;
  font-weight: 600;
  font-size: 12px;
}
.bubble-text {
  white-space: pre-wrap;
}
.bubble.thought {
  background: #f5f6f8;
  border-left-color: #9aa0a6;
}
.bubble.thought .bubble-tag {
  color: #5f6368;
}
.bubble.action {
  background: #eaf2ff;
  border-left-color: #3b82f6;
}
.bubble.action .bubble-tag {
  color: #2563eb;
}
.bubble.action .bubble-text {
  font-family: ui-monospace, 'Menlo', monospace;
  font-size: 12px;
}
.bubble.observation {
  background: #eafaf0;
  border-left-color: #22c55e;
}
.bubble.observation .bubble-tag {
  color: #16a34a;
}
.bubble.final {
  background: #f3ecff;
  border-left-color: #8b5cf6;
  font-weight: 500;
}
.bubble.final .bubble-tag {
  color: #7c3aed;
}
</style>
