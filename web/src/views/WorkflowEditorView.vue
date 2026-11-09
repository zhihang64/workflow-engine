<script setup lang="ts">
/**
 * 画布编辑器：拖拽编排节点 + 连线，保存为 nodes/edges。
 *
 * <p>Vue Flow 概念映射到后端模型：
 *  - 画布 node.id      = 后端 nodeKey（业务键，如 node_1）
 *  - 画布 node.type    = 'custom'（统一用一种自定义渲染，真实类型放 data.nodeType）
 *  - 画布 edge          = 后端 EdgeDTO；edge.sourceHandle 存 sourcePort（条件节点的 true/false）
 *  - 位置 node.position.{x,y} → NodeDTO.positionX/Y
 *
 * <p>保存分两种：新建（POST）与更新（本项目后端未提供「更新节点/连线」端点，
 * 仅支持改名与状态变更，故更新时只允许改名——节点结构改动在 V1.0 不支持就地保存，
 * 会在保存时提示。这是当前后端能力的边界，前端如实反映，不假装能存。）
 */
import { computed, nextTick, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { VueFlow, useVueFlow, type Connection, type Edge, type Node } from '@vue-flow/core'
import { Background } from '@vue-flow/background'
import { Controls } from '@vue-flow/controls'
import { MiniMap } from '@vue-flow/minimap'
import CustomNode from '@/components/CustomNode.vue'
import NodePalette from '@/components/NodePalette.vue'
import NodeConfigDrawer from '@/components/NodeConfigDrawer.vue'
import { workflowApi } from '@/api/workflows'
import { ApiError } from '@/api/client'
import type { EdgeDTO, NodeDTO, NodeType, WorkflowStatus } from '@/types/models'

const route = useRoute()
const router = useRouter()
const { project, addEdges, removeEdges, removeNodes, getSelectedNodes } = useVueFlow()

const isNew = computed(() => route.params.id === 'new')
const workflowId = computed(() => (isNew.value ? null : Number(route.params.id)))

const nodes = ref<Node[]>([])
const edges = ref<Edge[]>([])
const workflowName = ref('未命名工作流')
const workflowStatus = ref<WorkflowStatus>('DRAFT')
const originalName = ref('')
const saving = ref(false)
const toast = ref<{ type: 'ok' | 'err'; msg: string } | null>(null)

// 抽屉状态
const drawerVisible = ref(false)
const editingNodeId = ref<string | null>(null)
const editingNode = computed<{ nodeKey: string; name: string; nodeType: NodeType; config: string } | null>(() => {
  const list: Node[] = nodes.value
  const n = list.find((x) => x.id === editingNodeId.value)
  if (!n) return null
  return {
    nodeKey: n.id,
    name: (n.data?.name as string) ?? '',
    nodeType: (n.data?.nodeType as NodeType) ?? 'LLM',
    config: (n.data?.config as string) ?? '',
  }
})

// nodeKey 自增序号
let seq = 0
function nextNodeKey(type: NodeType): string {
  seq += 1
  return `node_${seq}_${type.toLowerCase()}`
}

function flash(type: 'ok' | 'err', msg: string) {
  toast.value = { type, msg }
  setTimeout(() => (toast.value = null), 3000)
}

/* ---------- 加载已有工作流 ---------- */
onMounted(async () => {
  if (isNew.value) {
    // 新建默认给一个 START
    addNodeAt('START', { x: 120, y: 160 })
    return
  }
  try {
    const detail = await workflowApi.detail(workflowId.value!)
    workflowName.value = detail.definition.name
    originalName.value = detail.definition.name
    workflowStatus.value = detail.definition.status
    // 后端 nodes/edges → 画布节点/边
    nodes.value = detail.nodes.map((n) => ({
      id: n.nodeKey,
      type: 'custom',
      position: { x: n.positionX ?? 0, y: n.positionY ?? 0 },
      data: { nodeKey: n.nodeKey, name: n.name, nodeType: n.nodeType, config: n.config },
    }))
    edges.value = detail.edges.map((e) => ({
      id: `e_${e.sourceNodeKey}_${e.sourcePort ?? 'p'}_${e.targetNodeKey}`,
      source: e.sourceNodeKey,
      target: e.targetNodeKey,
      sourceHandle: e.sourcePort ?? undefined,
    }))
    // 恢复 seq 避免新节点 key 冲突
    seq = detail.nodes.length
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
})

/* ---------- 拖拽创建节点 ---------- */
function onDragOver(e: DragEvent) {
  e.preventDefault()
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move'
}

function onDrop(e: DragEvent) {
  const type = e.dataTransfer?.getData('application/vueflow-node-type') as NodeType
  if (!type) return
  const pos = project({ x: e.clientX, y: e.clientY })
  addNodeAt(type, pos)
}

function addNodeAt(type: NodeType, position: { x: number; y: number }) {
  const key = nextNodeKey(type)
  nodes.value.push({
    id: key,
    type: 'custom',
    position,
    data: {
      nodeKey: key,
      name: defaultName(type),
      nodeType: type,
      config: defaultConfig(type),
    },
  })
}

function defaultName(type: NodeType): string {
  return { START: '开始', END: '结束', LLM: '大模型调用', HTTP: 'HTTP 请求', CONDITION: '条件判断', AGENT: 'Agent 智能体' }[type]
}
function defaultConfig(type: NodeType): string {
  if (type === 'LLM')
    return JSON.stringify({ model: 'deepseek-chat', promptTemplate: '{{query}}' }, null, 2)
  if (type === 'HTTP') return JSON.stringify({ method: 'GET', url: '' }, null, 2)
  if (type === 'CONDITION') return '"true"'
  if (type === 'AGENT')
    return JSON.stringify(
      { goal: '{{query}}', model: 'deepseek-chat', temperature: 0.3, allowedTools: ['calculator', 'current_time', 'http_fetch'] },
      null,
      2,
    )
  return ''
}

/* ---------- 连线 ---------- */
function onConnect(conn: Connection) {
  // sourceHandle 为 'true'/'false' 时即条件端口；否则普通边
  const port = conn.sourceHandle && conn.sourceHandle !== 'default' ? conn.sourceHandle : null
  edges.value.push({
    id: `e_${conn.source}_${port ?? 'p'}_${conn.target}`,
    source: conn.source,
    target: conn.target,
    sourceHandle: conn.sourceHandle ?? undefined,
  })
}

function onNodesDelete(deleted: Node[]) {
  // Vue Flow 会自己删节点，但悬空边需手动清（这里兜底，正常 onConnect 不会产生）
  const ids = new Set(deleted.map((d) => d.id))
  const kept: Edge[] = []
  for (const e of edges.value as Edge[]) {
    if (!ids.has(e.source) && !ids.has(e.target)) kept.push(e)
  }
  edges.value = kept
}

/* ---------- 节点编辑 ---------- */
function openNodeConfig(node: Node) {
  editingNodeId.value = node.id
  drawerVisible.value = true
}

/** Vue Flow 的 node-double-click 事件签名是单参 NodeMouseEvent（内含 node）。 */
function onNodeDoubleClick(evt: unknown) {
  const target = (evt as { node?: Node }).node
  if (target) openNodeConfig(target)
}

function onNodeSaved(payload: { nodeKey: string; name: string; nodeType: NodeType; config: string }) {
  const list = nodes.value as unknown as Node[]
  const n = list.find((x) => x.id === payload.nodeKey)
  if (!n) return
  n.data = { ...n.data, name: payload.name, nodeType: payload.nodeType, config: payload.config }
  // 触发更新（数组元素 data 替换后 Vue Flow 能感知）
  nodes.value = [...list]
}

/* ---------- 删除选中 ---------- */
function deleteSelected() {
  const selected = getSelectedNodes.value as unknown as Node[]
  if (selected.length === 0) {
    flash('err', '请先在画布上选中要删除的节点')
    return
  }
  const ids = selected.map((n) => n.id)
  const curNodes = nodes.value as unknown as Node[]
  const curEdges = edges.value as unknown as Edge[]
  const keptNodes: Node[] = []
  for (const n of curNodes) if (!ids.includes(n.id)) keptNodes.push(n)
  const keptEdges: Edge[] = []
  for (const e of curEdges) if (!ids.includes(e.source) && !ids.includes(e.target)) keptEdges.push(e)
  nodes.value = keptNodes
  edges.value = keptEdges
  void removeNodes(ids)
  void removeEdges(curEdges)
}

/* ---------- 序列化为后端 DTO ---------- */
function toNodeDTO(n: Node): NodeDTO {
  return {
    nodeKey: n.id,
    name: (n.data?.name as string) ?? '',
    nodeType: (n.data?.nodeType as NodeType) ?? 'LLM',
    config: (n.data?.config as string) ?? '',
    positionX: Math.round(n.position.x),
    positionY: Math.round(n.position.y),
  }
}
function toEdgeDTO(e: Edge): EdgeDTO {
  return {
    sourceNodeKey: e.source,
    targetNodeKey: e.target,
    sourcePort: e.sourceHandle && e.sourceHandle !== 'default' ? e.sourceHandle : null,
  }
}

/* ---------- 保存 ---------- */
async function save() {
  if (!workflowName.value.trim()) {
    flash('err', '工作流名称不能为空')
    return
  }
  saving.value = true
  try {
    if (isNew.value) {
      const curNodes = nodes.value as unknown as Node[]
      const curEdges = edges.value as unknown as Edge[]
      const nodeDtos: NodeDTO[] = []
      for (const n of curNodes) nodeDtos.push(toNodeDTO(n))
      const edgeDtos: EdgeDTO[] = []
      for (const e of curEdges) edgeDtos.push(toEdgeDTO(e))
      const { id } = await workflowApi.create({
        name: workflowName.value.trim(),
        description: '',
        nodes: nodeDtos,
        edges: edgeDtos,
      })
      flash('ok', '创建成功，正在跳转…')
      await nextTick()
      setTimeout(() => router.replace({ name: 'workflow-editor', params: { id: String(id) } }), 600)
    } else {
      // 后端 V1.0 只支持改名与改状态，节点结构不可就地更新
      if (workflowName.value.trim() !== originalName.value) {
        await workflowApi.updateName(workflowId.value!, workflowName.value.trim())
        originalName.value = workflowName.value.trim()
        flash('ok', '名称已更新')
      } else {
        flash(
          'err',
          '后端 V1.0 暂不支持就地保存节点/连线的改动（无更新结构端点）；可改名或新建工作流',
        )
      }
    }
  } catch (e) {
    flash('err', (e as ApiError).message)
  } finally {
    saving.value = false
  }
}

async function publish() {
  if (isNew.value || !workflowId.value) {
    flash('err', '请先保存工作流再发布')
    return
  }
  try {
    await workflowApi.updateStatus(workflowId.value, 'PUBLISHED')
    workflowStatus.value = 'PUBLISHED'
    flash('ok', '已发布（后端已校验 DAG 无环）')
  } catch (e) {
    flash('err', (e as ApiError).message)
  }
}

function goExec() {
  if (!workflowId.value) return
  router.push({ name: 'execution', params: { id: String(workflowId.value) } })
}
</script>

<template>
  <div class="editor">
    <!-- 顶栏 -->
    <header class="editor-head">
      <div class="flex items-center gap-3">
        <button class="btn btn-ghost btn-sm" @click="router.push('/')">← 返回</button>
        <input v-model="workflowName" class="name-input" placeholder="工作流名称" />
        <span class="badge" :style="{ color: 'var(--text-secondary)', background: 'var(--bg-elevated)' }">
          {{ workflowStatus }}
        </span>
      </div>
      <div class="flex gap-2">
        <button class="btn btn-sm" @click="deleteSelected">删除选中</button>
        <button class="btn btn-sm btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : isNew ? '创建' : '保存' }}
        </button>
        <button v-if="!isNew" class="btn btn-sm" @click="publish">发布</button>
        <button v-if="workflowStatus === 'PUBLISHED'" class="btn btn-sm" @click="goExec">
          去执行 →
        </button>
      </div>
    </header>

    <Transition name="fade">
      <div v-if="toast" class="toast" :class="toast.type">{{ toast.msg }}</div>
    </Transition>

    <div class="editor-body">
      <!-- 左：节点面板 -->
      <aside class="palette-side">
        <NodePalette />
      </aside>

      <!-- 中：画布 -->
      <div class="canvas" @drop="onDrop" @dragover="onDragOver">
        <VueFlow
          v-model:nodes="nodes"
          v-model:edges="edges"
          :default-viewport="{ zoom: 0.9 }"
          :min-zoom="0.2"
          :max-zoom="2"
          fit-view-on-init
          @connect="onConnect"
          @node-double-click="onNodeDoubleClick"
          @nodes-delete="onNodesDelete"
        >
          <template #node-custom="nodeProps">
            <CustomNode v-bind="nodeProps" />
          </template>
          <Background pattern-color="#2a3446" :gap="18" />
          <Controls />
          <MiniMap />
        </VueFlow>
        <div class="canvas-hint text-muted">
          拖左侧节点入画布 · 双击节点改配置 · 拖动手柄连线 · 选中后按「删除选中」
        </div>
      </div>
    </div>

    <!-- 配置抽屉 -->
    <NodeConfigDrawer v-model:visible="drawerVisible" :node="editingNode" @save="onNodeSaved" />
  </div>
</template>

<style scoped>
.editor {
  display: flex;
  flex-direction: column;
  height: 100%;
}
.editor-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: var(--sp-2) var(--sp-4);
  border-bottom: 1px solid var(--border);
  background: var(--bg-panel);
  gap: var(--sp-3);
}
.name-input {
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--radius-sm);
  color: var(--text-primary);
  font-size: var(--fs-lg);
  font-weight: 600;
  padding: var(--sp-1) var(--sp-2);
  font-family: inherit;
  min-width: 220px;
}
.name-input:hover,
.name-input:focus {
  border-color: var(--border-strong);
  outline: none;
  background: var(--bg-input);
}
.editor-body {
  flex: 1;
  display: flex;
  min-height: 0;
}
.palette-side {
  width: 200px;
  flex-shrink: 0;
  background: var(--bg-panel);
  border-right: 1px solid var(--border);
  overflow: auto;
}
.canvas {
  flex: 1;
  position: relative;
  background: var(--bg-base);
}
.canvas-hint {
  position: absolute;
  bottom: var(--sp-3);
  left: 50%;
  transform: translateX(-50%);
  font-size: var(--fs-xs);
  pointer-events: none;
  background: rgba(13, 17, 23, 0.7);
  padding: 2px var(--sp-3);
  border-radius: 999px;
}
.toast {
  position: fixed;
  top: 60px;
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

<style>
/* Vue Flow 深色主题覆盖（全局，因 Vue Flow 内部节点/连线由它自己的 DOM 渲染，scoped 无法命中） */
.vue-flow__edge-path {
  stroke: var(--border-strong);
  stroke-width: 2;
}
.vue-flow__edge.selected .vue-flow__edge-path,
.vue-flow__edge:hover .vue-flow__edge-path {
  stroke: var(--accent);
}
.vue-flow__controls {
  background: var(--bg-elevated);
  border: 1px solid var(--border);
  border-radius: var(--radius);
  overflow: hidden;
}
.vue-flow__controls-button {
  background: var(--bg-elevated);
  border-bottom: 1px solid var(--border);
  fill: var(--text-secondary);
}
.vue-flow__controls-button:hover {
  background: var(--bg-hover);
}
.vue-flow__minimap {
  background: var(--bg-panel);
  border: 1px solid var(--border);
  border-radius: var(--radius);
}
.vue-flow__node.selected .wf-node {
  box-shadow: 0 0 0 2px var(--accent);
}
</style>
