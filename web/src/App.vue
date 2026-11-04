<script setup lang="ts">
/**
 * 应用根组件：左侧固定导航 + 右侧路由内容区。
 * 结构简单，主要承担全局布局与品牌头部；具体功能都在各 route 视图里。
 */
import { useRoute } from 'vue-router'
import { computed } from 'vue'

const route = useRoute()

// 当前所在页签，用于高亮左侧导航
const active = computed(() => {
  if (route.name === 'workflow-list') return 'list'
  if (route.name === 'workflow-editor') return 'editor'
  if (route.name === 'execution') return 'exec'
  if (route.name === 'settings') return 'settings'
  return ''
})
</script>

<template>
  <div class="app-shell">
    <aside class="sidebar">
      <div class="brand">
        <span class="brand-mark">WF</span>
        <span class="brand-text">Workflow Engine</span>
      </div>
      <nav class="nav">
        <RouterLink to="/" class="nav-item" :class="{ active: active === 'list' }">
          <span class="dot" /> 工作流列表
        </RouterLink>
        <RouterLink to="/settings" class="nav-item" :class="{ active: active === 'settings' }">
          <span class="dot" /> 大模型设置
        </RouterLink>
      </nav>
      <div class="sidebar-footer text-muted">
        <div>v1.0 · 可视化编排</div>
        <div class="mono" style="font-size: 10px">backend :9190</div>
      </div>
    </aside>

    <main class="content">
      <RouterView />
    </main>
  </div>
</template>

<style scoped>
.app-shell {
  display: flex;
  height: 100%;
  overflow: hidden;
}
.sidebar {
  width: 220px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  background: var(--bg-panel);
  border-right: 1px solid var(--border);
}
.brand {
  display: flex;
  align-items: center;
  gap: var(--sp-3);
  padding: var(--sp-4) var(--sp-5);
  border-bottom: 1px solid var(--border);
}
.brand-mark {
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  border-radius: var(--radius);
  background: var(--accent);
  color: #fff;
  font-weight: 700;
  font-size: var(--fs-sm);
}
.brand-text {
  font-weight: 600;
  font-size: var(--fs-lg);
}
.nav {
  padding: var(--sp-3);
  display: flex;
  flex-direction: column;
  gap: var(--sp-1);
}
.nav-item {
  display: flex;
  align-items: center;
  gap: var(--sp-2);
  padding: var(--sp-2) var(--sp-3);
  border-radius: var(--radius);
  color: var(--text-secondary);
  font-size: var(--fs-base);
  transition: background 0.12s, color 0.12s;
}
.nav-item:hover {
  background: var(--bg-hover);
  color: var(--text-primary);
}
.nav-item.active {
  background: var(--accent-dim);
  color: var(--accent);
}
.dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.sidebar-footer {
  margin-top: auto;
  padding: var(--sp-4) var(--sp-5);
  font-size: var(--fs-xs);
  border-top: 1px solid var(--border);
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.content {
  flex: 1;
  overflow: auto;
  min-width: 0;
}
</style>
