/**
 * 展示层小工具：状态/类型的配色与中文名映射。
 *
 * <p>为什么集中在这里：状态色在画布节点、执行时间轴、状态徽章三处都要用，
 * 集中映射保证色值/文案一致，改一处全变。色值与 tokens.css 里的 CSS 变量保持一致。
 */

export const NODE_TYPE_LABEL: Record<string, string> = {
  START: '开始',
  END: '结束',
  LLM: 'LLM',
  HTTP: 'HTTP',
  CONDITION: '条件',
}

export const NODE_TYPE_COLOR: Record<string, string> = {
  START: 'var(--type-start)',
  END: 'var(--type-end)',
  LLM: 'var(--type-llm)',
  HTTP: 'var(--type-http)',
  CONDITION: 'var(--type-condition)',
}

export const STATUS_LABEL: Record<string, string> = {
  PENDING: '待执行',
  RUNNING: '执行中',
  SUCCESS: '成功',
  FAILED: '失败',
  SKIPPED: '已跳过',
  CANCELLED: '已取消',
}

export const STATUS_COLOR: Record<string, string> = {
  PENDING: 'var(--status-pending)',
  RUNNING: 'var(--status-running)',
  SUCCESS: 'var(--status-success)',
  FAILED: 'var(--status-failed)',
  SKIPPED: 'var(--status-skipped)',
  CANCELLED: 'var(--status-cancelled)',
}

/** 执行/节点是否处于终态（用于决定是否停止轮询或关闭 SSE） */
export function isTerminalStatus(status: string): boolean {
  return ['SUCCESS', 'FAILED', 'SKIPPED', 'CANCELLED'].includes(status)
}

/** 美观格式化毫秒耗时 */
export function formatDuration(ms: number | null | undefined): string {
  if (ms == null) return '—'
  if (ms < 1000) return `${ms} ms`
  return `${(ms / 1000).toFixed(2)} s`
}

/** 格式化时间戳为本地可读（后端返回 ISO 或 MySQL datetime 字符串） */
export function formatTime(s: string | null | undefined): string {
  if (!s) return '—'
  // 后端可能返回 '2026-11-04T23:00:00' 或 '2026-11-04 23:00:00'
  const norm = s.includes('T') ? s : s.replace(' ', 'T')
  const d = new Date(norm)
  if (isNaN(d.getTime())) return s
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())} ${pad(
    d.getHours(),
  )}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}
