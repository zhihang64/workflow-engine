<script setup lang="ts">
/**
 * 节点配置抽屉：编辑选中节点的 name / config（config 是 JSON 字符串，需前端校验）。
 *
 * <p>为什么单独抽组件：编辑器主视图已经很重（画布 + 事件），配置编辑属于「选中某个节点后
 * 的局部操作」，独立组件 + v-model 双向绑定能让主视图保持清爽。
 *
 * <p>config 校验规则：空串允许（部分节点如 START/END 无配置）；非空则必须是合法 JSON。
 * 这是硬性约束——后端 workflow_nodes.config 是 MySQL JSON 列，非法 JSON 会直接插入失败。
 */
import { computed, ref, watch } from 'vue'
import type { NodeType } from '@/types/models'
import { NODE_TYPE_COLOR, NODE_TYPE_LABEL } from '@/utils/display'

interface EditableNode {
  nodeKey: string
  name: string
  nodeType: NodeType
  config: string
}

const props = defineProps<{
  visible: boolean
  node: EditableNode | null
}>()

const emit = defineEmits<{
  (e: 'update:visible', v: boolean): void
  (e: 'save', payload: EditableNode): void
}>()

const form = ref<EditableNode>({ nodeKey: '', name: '', nodeType: 'LLM', config: '' })
const configError = ref<string | null>(null)

watch(
  () => props.node,
  (n) => {
    if (n) {
      form.value = { ...n }
      configError.value = null
    }
  },
  { immediate: true },
)

const typeColor = computed(() => NODE_TYPE_COLOR[form.value.nodeType] ?? 'var(--accent)')
const typeLabel = computed(() => NODE_TYPE_LABEL[form.value.nodeType] ?? form.value.nodeType)

// 该类型是否需要用户填 config（START/END 通常不需要，但要允许高级使用）
const configPlaceholder = computed(() => {
  switch (form.value.nodeType) {
    case 'LLM':
      return '{\n  "model": "deepseek-chat",\n  "promptTemplate": "请总结：{{query}}"\n}'
    case 'HTTP':
      return '{\n  "method": "GET",\n  "url": "https://httpbin.org/get",\n  "headers": {}\n}'
    case 'CONDITION':
      return '"true"  // 或写一个求值后被 ConditionExecutor 判真的表达式'
    default:
      return '{\n  // 该类型一般无需配置\n}'
  }
})

function validate(): boolean {
  configError.value = null
  const raw = form.value.config.trim()
  if (raw === '') return true // 允许空
  try {
    JSON.parse(raw)
    return true
  } catch (e) {
    configError.value = `config 不是合法 JSON：${(e as Error).message}`
    return false
  }
}

function onSave() {
  if (!validate()) return
  emit('save', { ...form.value })
  emit('update:visible', false)
}

function onClose() {
  emit('update:visible', false)
}
</script>

<template>
  <Transition name="drawer">
    <div v-if="visible" class="drawer-mask" @click.self="onClose">
      <div class="drawer">
        <header class="drawer-head">
          <div class="flex items-center gap-2">
            <span class="type-badge" :style="{ background: typeColor }">{{ typeLabel }}</span>
            <span class="mono text-muted">{{ form.nodeKey }}</span>
          </div>
          <button class="btn btn-ghost btn-sm" @click="onClose">✕</button>
        </header>

        <div class="drawer-body">
          <label class="field">
            <span class="field-label">节点名称</span>
            <input v-model="form.name" class="input" placeholder="例如：调用大模型总结" />
          </label>

          <label class="field">
            <span class="field-label">
              节点类型
              <span class="text-muted">（创建后可改，谨慎变更语义）</span>
            </span>
            <select v-model="form.nodeType" class="select">
              <option value="START">开始 START</option>
              <option value="LLM">LLM</option>
              <option value="HTTP">HTTP</option>
              <option value="CONDITION">条件 CONDITION</option>
              <option value="END">结束 END</option>
            </select>
          </label>

          <label class="field">
            <span class="field-label">
              配置 config（JSON）
              <span class="text-muted">— 存为 MySQL JSON 列，必须合法</span>
            </span>
            <textarea
              v-model="form.config"
              class="textarea"
              spellcheck="false"
              :placeholder="configPlaceholder"
            />
            <span v-if="configError" class="config-error">{{ configError }}</span>
          </label>
        </div>

        <footer class="drawer-foot">
          <button class="btn" @click="onClose">取消</button>
          <button class="btn btn-primary" @click="onSave">保存节点</button>
        </footer>
      </div>
    </div>
  </Transition>
</template>

<style scoped>
.drawer-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  justify-content: flex-end;
  z-index: 100;
}
.drawer {
  width: 420px;
  max-width: 92vw;
  height: 100%;
  background: var(--bg-panel);
  border-left: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  box-shadow: var(--shadow);
}
.drawer-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: var(--sp-4);
  border-bottom: 1px solid var(--border);
}
.type-badge {
  padding: 2px var(--sp-2);
  border-radius: var(--radius-sm);
  color: #fff;
  font-size: var(--fs-xs);
  font-weight: 700;
}
.drawer-body {
  flex: 1;
  overflow: auto;
  padding: var(--sp-4);
  display: flex;
  flex-direction: column;
  gap: var(--sp-4);
}
.field {
  display: flex;
  flex-direction: column;
  gap: var(--sp-2);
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
.drawer-foot {
  display: flex;
  justify-content: flex-end;
  gap: var(--sp-2);
  padding: var(--sp-3) var(--sp-4);
  border-top: 1px solid var(--border);
}
.drawer-enter-active,
.drawer-leave-active {
  transition: opacity 0.18s;
}
.drawer-enter-active .drawer,
.drawer-leave-active .drawer {
  transition: transform 0.2s;
}
.drawer-enter-from,
.drawer-leave-to {
  opacity: 0;
}
.drawer-enter-from .drawer,
.drawer-leave-to .drawer {
  transform: translateX(100%);
}
</style>
