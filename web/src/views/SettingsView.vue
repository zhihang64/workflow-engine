<script setup lang="ts">
/**
 * 「大模型接入设置」页。
 *
 * <p>作用：让用户不碰 application.yml，直接在界面上切换模型服务商（DeepSeek / OpenAI /
 * 通义 / Kimi / 本地 Ollama / 自定义 OpenAI 兼容端点），填 base-url、api-key、模型名，
 * 保存后立即热生效（后端用 LlmSettingsHolder 持有可变配置，每次 LLM 调用现取）。
 *
 * <p>三个关键交互：
 * <ul>
 *   <li>apiKey 显示为掩码；输入框留空表示「不修改原 key」，避免误清空；</li>
 *   <li>「保存」写配置；「测试连通」用已保存配置打一次真实请求（会消耗极少 token）。</li>
 *   <li>「启用真实模型」开关关闭时，引擎走内置占位（stub），不联网。</li>
 * </ul>
 */
import { onMounted, reactive, ref } from 'vue';
import { settingsApi, type LlmSettings } from '../api/settings';
import { ApiError } from '../api/errors';

/** 服务商预设：选中后自动填 base-url 与默认模型，减少手填出错。 */
const PRESETS: Record<string, { baseUrl: string; model: string; label: string }> = {
  deepseek: { label: 'DeepSeek', baseUrl: 'https://api.deepseek.com', model: 'deepseek-chat' },
  openai: { label: 'OpenAI', baseUrl: 'https://api.openai.com', model: 'gpt-4o-mini' },
  qwen: { label: '通义千问', baseUrl: 'https://dashscope.aliyuncs.com/compatible-mode', model: 'qwen-plus' },
  kimi: { label: 'Kimi(月之暗面)', baseUrl: 'https://api.moonshot.cn', model: 'moonshot-v1-8k' },
  siliconflow: { label: '硅基流动', baseUrl: 'https://api.siliconflow.cn', model: 'deepseek-ai/DeepSeek-V3' },
  ollama: { label: '本地 Ollama', baseUrl: 'http://127.0.0.1:11434', model: 'llama3' },
  custom: { label: '自定义', baseUrl: '', model: '' },
};

const form = reactive<LlmSettings>({
  provider: 'deepseek',
  baseUrl: 'https://api.deepseek.com',
  apiKey: '',
  path: '/v1/chat/completions',
  defaultModel: 'deepseek-chat',
  timeoutSeconds: 60,
  enabled: false,
});
const hasExistingKey = ref(false);
const loading = ref(false);
const saving = ref(false);
const testing = ref(false);
const error = ref('');
const toast = ref('');
const testResult = ref<{ success: boolean; message: string } | null>(null);

function notify(msg: string) {
  toast.value = msg;
  window.setTimeout(() => (toast.value = ''), 2600);
}

/** 从后端拉当前配置，填入表单。apiKey 只拿到掩码，故输入框留空。 */
async function load() {
  loading.value = true;
  error.value = '';
  try {
    const s = await settingsApi.getLlm();
    form.provider = s.provider || 'custom';
    form.baseUrl = s.baseUrl || '';
    form.path = s.path || '/v1/chat/completions';
    form.defaultModel = s.defaultModel || '';
    form.timeoutSeconds = s.timeoutSeconds || 60;
    form.enabled = !!s.enabled;
    form.apiKey = '';
    hasExistingKey.value = !!s.hasApiKey;
  } catch (e) {
    error.value = e instanceof ApiError ? `加载失败（HTTP ${e.status}）` : '加载失败';
  } finally {
    loading.value = false;
  }
}

/** 选服务商 → 自动带出 base-url 与默认模型（自定义除外，保留用户手填）。 */
function applyPreset() {
  const p = PRESETS[form.provider];
  if (p && form.provider !== 'custom') {
    form.baseUrl = p.baseUrl;
    form.defaultModel = p.model;
  }
}

async function save() {
  error.value = '';
  if (form.enabled && !form.baseUrl.trim()) {
    error.value = '启用真实模型时必须填写 base-url';
    return;
  }
  saving.value = true;
  try {
    const body: Partial<LlmSettings> = {
      provider: form.provider,
      baseUrl: form.baseUrl.trim(),
      path: form.path.trim() || '/v1/chat/completions',
      defaultModel: form.defaultModel.trim(),
      timeoutSeconds: form.timeoutSeconds,
      enabled: form.enabled,
      // apiKey 为空则不发送覆盖（后端看到空即保持原 key）
      apiKey: form.apiKey.trim(),
    };
    await settingsApi.saveLlm(body);
    notify('配置已保存（即时生效）');
    form.apiKey = '';
    await load();
  } catch (e) {
    error.value = e instanceof ApiError ? `保存失败（HTTP ${e.status}）` : '保存失败';
  } finally {
    saving.value = false;
  }
}

async function test() {
  error.value = '';
  testResult.value = null;
  if (!form.apiKey.trim() && !hasExistingKey.value) {
    error.value = '请先填写 api-key 并保存，再进行连通性测试';
    return;
  }
  testing.value = true;
  try {
    // 用「已保存」的配置测试：若用户改了表单未保存，提示先保存更稳妥。
    const r = await settingsApi.testLlm();
    testResult.value = { success: r.success, message: r.message + (r.elapsedMs != null ? `（${r.elapsedMs}ms）` : '') };
  } catch (e) {
    testResult.value = { success: false, message: e instanceof ApiError ? `测试失败（HTTP ${e.status}）` : '测试失败' };
  } finally {
    testing.value = false;
  }
}

onMounted(load);
</script>

<template>
  <div class="settings-page">
    <header class="page-head">
      <div>
        <h1>大模型接入设置</h1>
        <p class="sub">在这里切换模型服务商并填写凭据，保存后即时生效，无需重启服务、无需改配置文件。</p>
      </div>
    </header>

    <div v-if="loading" class="empty">加载中…</div>

    <div v-else class="card form-card">
      <div class="field">
        <label>模型服务商</label>
        <select v-model="form.provider" class="select" @change="applyPreset">
          <option v-for="(p, key) in PRESETS" :key="key" :value="key">{{ p.label }}</option>
        </select>
        <p class="hint">选中预设会自动填入 base-url 与默认模型；「自定义」可接任意 OpenAI 兼容端点。</p>
      </div>

      <div class="field">
        <label>Base URL</label>
        <input v-model="form.baseUrl" class="input" placeholder="https://api.deepseek.com" />
        <p class="hint">只需到域名根（或带 /compatible-mode 之类前缀），末尾不用写 /v1/chat/completions。</p>
      </div>

      <div class="field">
        <label>API Key</label>
        <input
          v-model="form.apiKey"
          class="input"
          type="password"
          :placeholder="hasExistingKey ? '已配置（留空表示不修改）' : 'sk-...'"
          autocomplete="off"
        />
        <p class="hint">
          <template v-if="hasExistingKey">当前已保存过一个 key，留空则保持不变，填写新值则覆盖。</template>
          <template v-else>尚未配置 key。</template>
        </p>
      </div>

      <div class="field-row">
        <div class="field">
          <label>默认模型</label>
          <input v-model="form.defaultModel" class="input" placeholder="deepseek-chat" />
          <p class="hint">LLM 节点 config 里没写 model 时用它。</p>
        </div>
        <div class="field">
          <label>超时（秒）</label>
          <input v-model.number="form.timeoutSeconds" class="input" type="number" min="1" />
        </div>
      </div>

      <div class="field">
        <label>请求路径</label>
        <input v-model="form.path" class="input" placeholder="/v1/chat/completions" />
        <p class="hint">少数厂商路径不同时才需改，默认 /v1/chat/completions。</p>
      </div>

      <label class="switch-line">
        <input v-model="form.enabled" type="checkbox" />
        <span>启用真实模型（关闭则使用内置占位模型，不联网、不消耗 token）</span>
      </label>

      <p v-if="error" class="err">{{ error }}</p>
      <p v-if="testResult" :class="['test-result', testResult.success ? 'ok' : 'bad']">
        {{ testResult.success ? '✅ ' : '❌ ' }}{{ testResult.message }}
      </p>

      <div class="actions">
        <button class="btn btn-primary" :disabled="saving" @click="save">
          {{ saving ? '保存中…' : '保存配置' }}
        </button>
        <button class="btn" :disabled="testing" @click="test">
          {{ testing ? '测试中…' : '测试连通性' }}
        </button>
      </div>
    </div>

    <transition name="fade">
      <div v-if="toast" class="toast">{{ toast }}</div>
    </transition>
  </div>
</template>

<style scoped>
.settings-page {
  padding: var(--sp-5) var(--sp-6);
  max-width: 760px;
}
.page-head h1 {
  font-size: var(--fs-xl);
  margin: 0 0 4px;
}
.page-head .sub {
  color: var(--text-dim);
  font-size: var(--fs-sm);
  margin: 0 0 var(--sp-4);
}
.form-card {
  padding: var(--sp-5);
  display: flex;
  flex-direction: column;
  gap: var(--sp-4);
}
.field {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.field-row {
  display: grid;
  grid-template-columns: 2fr 1fr;
  gap: var(--sp-4);
}
.field label {
  font-size: var(--fs-sm);
  color: var(--text-dim);
}
.hint {
  font-size: 12px;
  color: var(--text-faint);
  margin: 2px 0 0;
}
.switch-line {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--fs-sm);
  color: var(--text-dim);
}
.err {
  color: var(--status-failed);
  font-size: var(--fs-sm);
  margin: 0;
}
.test-result {
  font-size: var(--fs-sm);
  margin: 0;
}
.test-result.ok {
  color: var(--status-success);
}
.test-result.bad {
  color: var(--status-failed);
}
.actions {
  display: flex;
  gap: var(--sp-3);
  padding-top: var(--sp-2);
}
.toast {
  position: fixed;
  bottom: 28px;
  left: 50%;
  transform: translateX(-50%);
  background: var(--bg-elevated);
  border: 1px solid var(--border-strong);
  color: var(--text-base);
  padding: 10px 18px;
  border-radius: var(--radius);
  box-shadow: var(--shadow);
  font-size: var(--fs-sm);
}
.fade-enter-active,
.fade-leave-active {
  transition: opacity 0.25s ease;
}
.fade-enter-from,
.fade-leave-to {
  opacity: 0;
}
</style>
