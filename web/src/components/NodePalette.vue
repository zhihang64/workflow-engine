<script setup lang="ts">
/**
 * 左侧节点面板：可拖拽的五种节点类型。
 *
 * <p>拖拽用 HTML5 原生 draggable：dragstart 时把 nodeType 写入 dataTransfer，
 * 画布 onDrop 里读取并创建节点。比引入拖拽库轻，且完全够用。
 */
import { NODE_TYPE_COLOR, NODE_TYPE_LABEL } from '@/utils/display'

const palette = [
  { type: 'START', desc: '工作流入口' },
  { type: 'LLM', desc: '调用大模型' },
  { type: 'HTTP', desc: 'HTTP 请求' },
  { type: 'CONDITION', desc: '条件分支' },
  { type: 'END', desc: '工作流出口' },
] as const

function onDragStart(e: DragEvent, type: string) {
  if (!e.dataTransfer) return
  e.dataTransfer.setData('application/vueflow-node-type', type)
  e.dataTransfer.effectAllowed = 'move'
}
</script>

<template>
  <div class="palette">
    <div class="palette-title text-secondary">节点类型（拖到画布）</div>
    <div
      v-for="item in palette"
      :key="item.type"
      class="palette-item"
      draggable="true"
      @dragstart="onDragStart($event, item.type)"
    >
      <span class="type-dot" :style="{ background: NODE_TYPE_COLOR[item.type] }" />
      <div class="type-info">
        <div class="type-name" :style="{ color: NODE_TYPE_COLOR[item.type] }">
          {{ NODE_TYPE_LABEL[item.type] }}
        </div>
        <div class="type-desc text-muted">{{ item.desc }}</div>
      </div>
    </div>
  </div>
</template>

<style scoped>
.palette {
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
}
.palette-title {
  font-size: var(--fs-xs);
  font-weight: 600;
  text-transform: uppercase;
  letter-spacing: 0.05em;
  padding: 0 var(--sp-1) var(--sp-2);
}
.palette-item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  cursor: grab;
  transition: border-color 0.12s, transform 0.08s;
}
.palette-item:hover {
  border-color: var(--accent);
  transform: translateX(2px);
}
.palette-item:active {
  cursor: grabbing;
}
.type-dot {
  width: 10px;
  height: 10px;
  border-radius: 50%;
  flex-shrink: 0;
}
.type-name {
  font-size: var(--fs-sm);
  font-weight: 600;
}
.type-desc {
  font-size: var(--fs-xs);
}
</style>
