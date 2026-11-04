import { ApiError, type ApiErrorBody } from './errors'

/**
 * fetch 薄封装。
 *
 * <p>为什么要它：把「拼 URL、设头、解析 JSON、非 2xx 抛错」四件重复的事集中一处，
 * 上层 api 模块只关心「路径 + 方法 + body」，错误处理一致（都抛 ApiError）。
 *
 * <p>baseURL 置空并使用相对路径 /api：开发期由 Vite 代理转发到 9190，生产期同源部署，
 * 两种情形都不用改代码。
 */
const BASE = ''

async function request<T>(path: string, options: RequestInit = {}): Promise<T> {
  const res = await fetch(BASE + path, {
    headers: {
      'Content-Type': 'application/json',
      ...(options.headers || {}),
    },
    ...options,
  })

  // 204 无响应体（如 DELETE 成功），直接返回 undefined
  if (res.status === 204) {
    return undefined as T
  }

  const text = await res.text()
  const data = text ? safeParse(text) : null

  if (!res.ok) {
    // 后端 GlobalExceptionHandler 统一返回 { code, message }
    const body: ApiErrorBody =
      data && typeof data === 'object' ? (data as ApiErrorBody) : { message: text || res.statusText }
    throw new ApiError(res.status, body)
  }

  return data as T
}

function safeParse(text: string): unknown {
  try {
    return JSON.parse(text)
  } catch {
    // 后端正常都返回 JSON；极端情况返回纯文本时原样带回，交给上层判断
    return text
  }
}

export const http = {
  get: <T>(path: string) => request<T>(path, { method: 'GET' }),
  post: <T>(path: string, body?: unknown) =>
    request<T>(path, { method: 'POST', body: body != null ? JSON.stringify(body) : undefined }),
  put: <T>(path: string, body?: unknown) =>
    request<T>(path, { method: 'PUT', body: body != null ? JSON.stringify(body) : undefined }),
  delete: <T>(path: string) => request<T>(path, { method: 'DELETE' }),
}

export { ApiError }
