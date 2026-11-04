import { createRouter, createWebHistory, type RouteRecordRaw } from 'vue-router'

/**
 * 路由：三页。
 *  - /                    工作流列表
 *  - /workflows/:id/edit  画布编辑器（id = 'new' 表示新建）
 *  - /workflows/:id/exec  执行看板
 * 采用 history 模式，URL 干净；Vite dev 与生产静态托管都需 fallback 到 index.html。
 */
const routes: RouteRecordRaw[] = [
  {
    path: '/',
    name: 'workflow-list',
    component: () => import('@/views/WorkflowListView.vue'),
  },
  {
    path: '/workflows/:id/edit',
    name: 'workflow-editor',
    component: () => import('@/views/WorkflowEditorView.vue'),
    props: true,
  },
  {
    path: '/workflows/:id/exec',
    name: 'execution',
    component: () => import('@/views/ExecutionView.vue'),
    props: true,
  },
  {
    path: '/settings',
    name: 'settings',
    component: () => import('@/views/SettingsView.vue'),
  },
  { path: '/:pathMatch(.*)*', redirect: '/' },
]

export const router = createRouter({
  history: createWebHistory(),
  routes,
})
