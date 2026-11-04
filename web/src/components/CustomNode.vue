<script setup lang="ts">
/**
 * 自定义节点外观（画布用）。
 *
 * <p>Vue Flow 通过 #node-<type> 插槽接管节点渲染，这里统一做一个带：
 *  - 类型色左边条
 *  - 节点名 + nodeKey
 *  - 运行态状态灯（执行看板模式下由父级传入 status 覆盖）
 *  - 左右连接手柄（Handle），CONDITION 节点额外渲染 true/false 两个源手柄
 *
 * <p>为什么要区分 CONDITION：条件节点要分出两条端口（true/false），
 * 后端 EdgeDTO.sourcePort 就是靠这个来路由 SKIPPED 分支，画布上必须让用户能分别连。
 */
import { Handle, Position, type NodeProps } from '@vue-flow/core'
import { computed } from 'vue'
import { NODE_TYPE_COLOR, NODE_TYPE_LABEL, STATUS_COLOR, STATUS_LABEL } from '@/utils/display'

interface NodeData {
  nodeKey: string
  name: string
  nodeType: string
  config?: string
  // 执行态覆盖（执行看板复用同一组件时注入）
  runtimeStatus?: string
}

const props = defineProps<NodeProps<NodeData>>()

const typeColor = computed(() => NODE_TYPE_COLOR[props.data.nodeType] ?? 'var(--accent)')
const typeLabel = computed(() => NODE_TYPE_LABEL[props.data.nodeType] ?? props.data.nodeType)
const isCondition = computed(() => props.data.nodeType === 'CONDITION')
const isStart = computed(() => props.data.nodeType === 'START')
const isEnd = computed(() => props.data.nodeType === 'END')
const status = computed(() => props.data.runtimeStatus)
const statusColor = computed(() => (status.value ? STATUS_COLOR[status.value] : ''))
</script>

<template>
  <div
    class="wf-node"
    :class="{ running: status === 'RUNNING' }"
    :style="{ borderColor: statusColor || typeColor }"
  >
    <!-- 目标手柄：非 START 节点都有入边 -->
    <Handle v-if="!isStart" type="target" :position="Position.Left" class="handle" />

    <div class="node-bar" :style="{ background: typeColor }" />
    <div class="node-body">
      <div class="node-head">
        <span class="node-type" :style="{ color: typeColor }">{{ typeLabel }}</span>
        <span v-if="status" class="node-status" :style="{ color: statusColor }">
          {{ STATUS_LABEL[status] }}
        </span>
      </div>
      <div class="node-name">{{ data.name || data.nodeKey }}</div>
      <div class="node-key mono">{{ data.nodeKey }}</div>
    </div>

    <!-- CONDITION：两个源手柄，区分 true / false 端口 -->
    <template v-if="isCondition">
      <div class="port-label port-true">true</div>
      <Handle
        id="true"
        type="source"
        :position="Position.Right"
        class="handle handle-true"
        :style="{ top: '30%' }"
      />
      <div class="port-label port-false">false</div>
      <Handle
        id="false"
        type="source"
        :position="Position.Right"
        class="handle handle-false"
        :style="{ top: '70%' }"
      />
    </template>

    <!-- 普通源手柄：非 END 节点都有出边 -->
    <Handle v-else-if="!isEnd" type="source" :position="Position.Right" class="handle" />
  </div>
</template>

<style scoped>
.wf-node {
  position: relative;
  min-width: 168px;
  background: var(--bg-elevated);
  border: 1.5px solid var(--border-strong);
  border-radius: var(--radius);
  box-shadow: var(--shadow-sm);
  overflow: hidden;
  transition: box-shadow 0.15s, border-color 0.15s;
}
.wf-node:hover {
  box-shadow: var(--shadow);
}
.wf-node.running {
  animation: pulse 1.4s ease-in-out infinite;
}
.node-bar {
  height: 4px;
  width: 100%;
}
.node-body {
  padding: var(--sp-2) var(--sp-3) var(--sp-3);
}
.node-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--sp-2);
}
.node-type {
  font-size: var(--fs-xs);
  font-weight: 700;
  letter-spacing: 0.04em;
}
.node-status {
  font-size: var(--fs-xs);
  font-weight: 600;
}
.node-name {
  margin-top: 2px;
  font-size: var(--fs-base);
  font-weight: 600;
  color: var(--text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  max-width: 160px;
}
.node-key {
  font-size: var(--fs-xs);
  color: var(--text-muted);
}
.handle {
  width: 9px;
  height: 9px;
  background: var(--accent);
  border: 2px solid var(--bg-base);
}
.handle-true {
  background: var(--status-success);
}
.handle-false {
  background: var(--status-failed);
}
.port-label {
  position: absolute;
  right: 10px;
  font-size: 9px;
  font-family: var(--font-mono);
  color: var(--text-muted);
  pointer-events: none;
}
.port-true {
  top: 24%;
}
.port-false {
  top: 64%;
}
</style>
