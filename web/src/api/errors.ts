/**
 * 后端错误响应体（对应后端 GlobalExceptionHandler 的 body 结构）。
 * 后端统一返回 { code, message }，额外字段视场景而定（如 cancel 冲突带 executionId）。
 */
export interface ApiErrorBody {
  code?: number
  message?: string
  [key: string]: unknown
}

/**
 * 统一的 API 错误类型。
 *
 * <p>为什么自定义错误类：原生 fetch 在 HTTP 4xx/5xx 时不抛异常，需要手动判断 res.ok；
 * 把这些细节封在 client.ts 里，视图层只需 try/catch 一个 ApiError，读 message 展示即可。
 */
export class ApiError extends Error {
  status: number
  code?: number
  body: ApiErrorBody

  constructor(status: number, body: ApiErrorBody) {
    super(body.message || `请求失败（HTTP ${status}）`)
    this.name = 'ApiError'
    this.status = status
    this.code = body.code
    this.body = body
  }
}
