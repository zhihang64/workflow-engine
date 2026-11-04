import { http } from './client';

/**
 * 大模型接入设置的类型与 API —— 与后端 `/api/settings/llm` 对应。
 *
 * 约定：读取时 apiKey 是掩码（如 sk-a****1234）；保存时 apiKey 传空串表示「保持原 key 不变」。
 */
export interface LlmSettings {
  provider: string;
  baseUrl: string;
  apiKey: string;
  path: string;
  defaultModel: string;
  timeoutSeconds: number;
  enabled: boolean;
  updatedAt?: string;
  hasApiKey?: boolean;
}

export interface LlmTestResult {
  success: boolean;
  message: string;
  elapsedMs?: number;
  replyPreview?: string;
}

export const settingsApi = {
  /** 读取当前 LLM 配置（apiKey 已掩码）。 */
  getLlm: () => http.get<LlmSettings>('/api/settings/llm'),

  /** 保存 LLM 配置。apiKey 传空表示不改动原 key。 */
  saveLlm: (body: Partial<LlmSettings>) => http.put<LlmSettings>('/api/settings/llm', body),

  /** 用当前已保存配置发一次连通性测试。 */
  testLlm: () => http.post<LlmTestResult>('/api/settings/llm/test'),
};
