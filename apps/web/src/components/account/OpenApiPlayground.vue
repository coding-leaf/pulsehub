<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue';
import CopyButton from '@/components/common/CopyButton.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PasswordInput from '@/components/common/PasswordInput.vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';
import { buildOpenApiCurlCommand, executeOpenApiSandboxRequest } from '@/services/openapi';
import type { ApiKeyScope, OpenApiSandboxResult } from '@/types/openapi';

type PresetEndpointId = 'channels' | 'events' | 'event_detail' | 'radars';
type ResultTabKey = 'body' | 'headers' | 'curl';

interface EndpointPreset {
  id: PresetEndpointId;
  label: string;
  path: string;
  scope: ApiKeyScope;
  description: string;
}

const ENDPOINT_PRESETS: ReadonlyArray<EndpointPreset> = [
  {
    id: 'channels',
    label: '/api/v1/open/channels',
    path: '/api/v1/open/channels',
    scope: 'channels:read',
    description: '获取开放频道字典与显示名称',
  },
  {
    id: 'events',
    label: '/api/v1/open/events',
    path: '/api/v1/open/events',
    scope: 'events:read',
    description: '关键词检索已过审事件列表（单页上限 50）',
  },
  {
    id: 'event_detail',
    label: '/api/v1/open/events/{event_id}',
    path: '/api/v1/open/events/{event_id}',
    scope: 'events:read',
    description: '获取单条已过审事件摘要与来源引用',
  },
  {
    id: 'radars',
    label: '/api/v1/open/radars',
    path: '/api/v1/open/radars',
    scope: 'radars:read',
    description: '读取当前 API Key 所属用户的追踪雷达列表',
  },
];

const RESULT_TABS: PhTabItem[] = [
  { key: 'body', label: '响应 JSON' },
  { key: 'headers', label: '响应头' },
  { key: 'curl', label: 'cURL 示例' },
];

const props = withDefaults(
  defineProps<{
    prefilledKey?: string;
  }>(),
  {
    prefilledKey: '',
  },
);

const emit = defineEmits<{
  executed: [];
}>();

const rootRef = ref<HTMLElement | null>(null);
const selectedPresetId = ref<PresetEndpointId>('channels');
const apiKeyInput = ref(props.prefilledKey);
const channelInput = ref('');
const keywordInput = ref('');
const sizeInput = ref<string | number>('10');
const eventIdInput = ref('');

const running = ref(false);
const errorText = ref<string | null>(null);
const result = ref<OpenApiSandboxResult | null>(null);
const activeResultTab = ref<ResultTabKey>('body');

watch(
  () => props.prefilledKey,
  (nextKey) => {
    if (nextKey) {
      apiKeyInput.value = nextKey;
      errorText.value = null;
    }
  },
);

const selectedPreset = computed(
  () => ENDPOINT_PRESETS.find((item) => item.id === selectedPresetId.value) ?? ENDPOINT_PRESETS[0]!,
);

const resolvedPath = computed(() => {
  if (selectedPresetId.value === 'channels') {
    return '/api/v1/open/channels';
  }
  if (selectedPresetId.value === 'radars') {
    return '/api/v1/open/radars';
  }
  if (selectedPresetId.value === 'event_detail') {
    const cleanId = eventIdInput.value.trim();
    return `/api/v1/open/events/${cleanId ? encodeURIComponent(cleanId) : '{event_id}'}`;
  }
  const params = new URLSearchParams();
  if (channelInput.value.trim()) {
    params.set('channel', channelInput.value.trim());
  }
  if (keywordInput.value.trim()) {
    params.set('q', keywordInput.value.trim());
  }
  const rawSize = String(sizeInput.value ?? '').trim();
  if (rawSize) {
    const parsedSize = Number.parseInt(rawSize, 10);
    if (Number.isFinite(parsedSize) && parsedSize >= 1) {
      params.set('size', String(Math.min(50, parsedSize)));
    }
  }
  const qs = params.toString();
  return qs ? `/api/v1/open/events?${qs}` : '/api/v1/open/events';
});

const liveCurlCommand = computed(() => buildOpenApiCurlCommand(resolvedPath.value, apiKeyInput.value));

const displayedCurl = computed(() => result.value?.curlCommand ?? liveCurlCommand.value);

const formattedBody = computed(() => {
  if (!result.value) return '';
  if (result.value.parsedJson !== null) {
    return JSON.stringify(result.value.parsedJson, null, 2);
  }
  return result.value.rawText || '（空响应体）';
});

const statusBadgeClass = computed(() => {
  const status = result.value?.status ?? 0;
  if (status >= 200 && status < 300) {
    return 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]';
  }
  if (status === 429) {
    return 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]';
  }
  return 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]';
});

const responseHeaderRows = computed(() => {
  if (!result.value) return [];
  const h = result.value.headers;
  return [
    { name: 'X-RateLimit-Limit', value: h.rateLimitLimit },
    { name: 'X-RateLimit-Remaining', value: h.rateLimitRemaining },
    { name: 'X-RateLimit-Reset', value: h.rateLimitReset },
    { name: 'X-Quota-Limit', value: h.quotaLimit },
    { name: 'X-Quota-Remaining', value: h.quotaRemaining },
    { name: 'X-Quota-Reset', value: h.quotaReset },
    { name: 'Retry-After', value: h.retryAfter },
  ];
});

function formatPair(remaining: string | null, limit: string | null): string {
  if (remaining === null && limit === null) return '—';
  return `${remaining ?? '—'} / ${limit ?? '—'}`;
}

async function handleSendRequest(): Promise<void> {
  if (running.value) return;
  errorText.value = null;

  const trimmedKey = apiKeyInput.value.trim();
  if (!trimmedKey) {
    errorText.value = '请先粘贴 API Key，或在上方创建后点击「带入在线试跑器」';
    return;
  }

  if (selectedPresetId.value === 'event_detail' && !eventIdInput.value.trim()) {
    errorText.value = '请输入要查询的事件 ID（event_id）';
    return;
  }

  const rawSize = String(sizeInput.value ?? '').trim();
  if (selectedPresetId.value === 'events' && rawSize) {
    const parsed = Number(rawSize);
    if (!Number.isInteger(parsed) || parsed < 1 || parsed > 50) {
      errorText.value = '每页条数 size 需为 1–50 之间的整数';
      return;
    }
  }

  running.value = true;
  try {
    result.value = await executeOpenApiSandboxRequest({
      path: resolvedPath.value,
      apiKey: trimmedKey,
    });
    activeResultTab.value = 'body';
    emit('executed');
  } catch (err) {
    errorText.value =
      err instanceof Error && err.message ? err.message : '请求发送失败，请检查网络连接后重试';
  } finally {
    running.value = false;
  }
}

function focusKeyInput(): void {
  void nextTick(() => {
    const root = rootRef.value;
    if (root && typeof root.scrollIntoView === 'function') {
      root.scrollIntoView({ behavior: 'smooth', block: 'start' });
    }
    const input = document.getElementById('openapi-sandbox-key');
    if (input instanceof HTMLInputElement) {
      input.focus({ preventScroll: true });
    }
  });
}

defineExpose({ focusKeyInput });
</script>

<template>
  <section ref="rootRef" class="ph-card min-w-0 rounded-2xl p-6" aria-labelledby="openapi-sandbox-title">
    <div class="flex flex-wrap items-start justify-between gap-3 border-b border-[var(--ph-border)] pb-4">
      <div class="min-w-0">
        <h2 id="openapi-sandbox-title" class="text-base font-semibold text-[var(--ph-text)]">
          在线试跑器
        </h2>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          仅通过独立请求发送 <code class="font-mono text-[var(--ph-text-secondary)]">X-API-Key</code>，不附带当前登录令牌，401 不会退出账号，且密钥仅保留在当前页面内存中。
        </p>
      </div>
      <span
        class="inline-flex shrink-0 items-center rounded-full border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-0.5 font-mono text-[11px] font-medium text-[var(--ph-text-secondary)]"
      >
        scope: {{ selectedPreset.scope }}
      </span>
    </div>

    <form class="mt-5 space-y-4" novalidate @submit.prevent="handleSendRequest">
      <div class="grid grid-cols-1 gap-4 lg:grid-cols-12">
        <div class="min-w-0 lg:col-span-5">
          <label
            for="openapi-sandbox-endpoint"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            选择开放端点
          </label>
          <select
            id="openapi-sandbox-endpoint"
            v-model="selectedPresetId"
            class="ph-input mt-1.5 w-full rounded-xl px-3.5 py-2 font-mono text-xs"
          >
            <option v-for="preset in ENDPOINT_PRESETS" :key="preset.id" :value="preset.id">
              GET {{ preset.label }}
            </option>
          </select>
          <p class="mt-1 text-[11px] text-[var(--ph-text-muted)]">
            {{ selectedPreset.description }}
          </p>
        </div>

        <div class="min-w-0 lg:col-span-7">
          <label
            for="openapi-sandbox-key"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            X-API-Key（仅内存持有，刷新即清空）
          </label>
          <PasswordInput
            id="openapi-sandbox-key"
            v-model="apiKeyInput"
            name="openapi_sandbox_key"
            autocomplete="off"
            placeholder="粘贴 ph_live_… 密钥"
            toggle-label="API Key"
          />
        </div>
      </div>

      <!-- Contextual Query / Path Parameters -->
      <div
        v-if="selectedPresetId === 'events'"
        class="grid grid-cols-1 gap-3 rounded-xl bg-[var(--ph-surface-subtle)]/60 p-4 sm:grid-cols-3"
      >
        <div class="min-w-0">
          <label
            for="openapi-param-channel"
            class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            channel（可选）
          </label>
          <input
            id="openapi-param-channel"
            v-model="channelInput"
            type="text"
            placeholder="如 ai_tech"
            class="ph-input mt-1 w-full rounded-lg px-3 py-1.5 font-mono text-xs"
          />
        </div>
        <div class="min-w-0">
          <label
            for="openapi-param-q"
            class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            q 关键词（可选）
          </label>
          <input
            id="openapi-param-q"
            v-model="keywordInput"
            type="text"
            placeholder="输入检索关键词"
            class="ph-input mt-1 w-full rounded-lg px-3 py-1.5 text-xs"
          />
        </div>
        <div class="min-w-0">
          <label
            for="openapi-param-size"
            class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            size 条数（1–50）
          </label>
          <input
            id="openapi-param-size"
            v-model="sizeInput"
            type="number"
            min="1"
            max="50"
            step="1"
            placeholder="10"
            class="ph-input ph-tabular mt-1 w-full rounded-lg px-3 py-1.5 text-xs"
          />
        </div>
      </div>

      <div
        v-else-if="selectedPresetId === 'event_detail'"
        class="rounded-xl bg-[var(--ph-surface-subtle)]/60 p-4"
      >
        <label
          for="openapi-param-event-id"
          class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
        >
          event_id（必填）
        </label>
        <input
          id="openapi-param-event-id"
          v-model="eventIdInput"
          type="text"
          placeholder="如 evt_20261223_abcdef"
          class="ph-input mt-1 w-full max-w-md rounded-lg px-3 py-1.5 font-mono text-xs"
        />
      </div>

      <!-- Resolved Path + Send Button -->
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div
          class="min-w-0 flex-1 overflow-x-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2 font-mono text-xs text-[var(--ph-text-secondary)]"
        >
          <span class="mr-2 font-semibold text-[var(--ph-accent)]">GET</span>
          <span>{{ resolvedPath }}</span>
        </div>
        <button
          type="submit"
          :disabled="running"
          class="ph-btn ph-btn-primary shrink-0 rounded-xl px-5 py-2 text-xs font-semibold"
        >
          {{ running ? '请求中…' : '发送请求' }}
        </button>
      </div>

      <FeedbackBanner
        v-if="errorText"
        type="error"
        :text="errorText"
        compact
        @dismiss="errorText = null"
      />
    </form>

    <!-- Live Response Badges -->
    <div
      v-if="result"
      class="mt-5 flex flex-wrap items-center gap-2 border-t border-[var(--ph-border)] pt-4 text-xs"
    >
      <span
        :class="[
          'ph-tabular inline-flex items-center rounded-full px-2.5 py-1 font-semibold',
          statusBadgeClass,
        ]"
      >
        HTTP {{ result.status }}
      </span>
      <span
        class="ph-tabular inline-flex items-center rounded-full bg-[var(--ph-surface-subtle)] px-2.5 py-1 font-medium text-[var(--ph-text-secondary)]"
      >
        耗时 {{ result.durationMs }} ms
      </span>
      <span
        class="ph-tabular inline-flex items-center rounded-full bg-[var(--ph-surface-subtle)] px-2.5 py-1 font-medium text-[var(--ph-text-secondary)]"
      >
        限流余量 {{ formatPair(result.headers.rateLimitRemaining, result.headers.rateLimitLimit) }}
      </span>
      <span
        class="ph-tabular inline-flex items-center rounded-full bg-[var(--ph-surface-subtle)] px-2.5 py-1 font-medium text-[var(--ph-text-secondary)]"
      >
        日配额余量 {{ formatPair(result.headers.quotaRemaining, result.headers.quotaLimit) }}
      </span>
      <span
        v-if="result.headers.retryAfter"
        class="ph-tabular inline-flex items-center rounded-full bg-[var(--ph-warning-soft)] px-2.5 py-1 font-medium text-[var(--ph-warning)]"
      >
        Retry-After: {{ result.headers.retryAfter }}s
      </span>
    </div>

    <!-- Response & cURL Tabs -->
    <div class="mt-5 space-y-3">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <PhTabs
          :model-value="activeResultTab"
          :tabs="RESULT_TABS"
          ariaLabel="试跑结果视图"
          id-prefix="openapi-playground"
          variant="underline"
          size="sm"
          @update:model-value="(key) => (activeResultTab = key as ResultTabKey)"
        />
        <CopyButton
          v-if="activeResultTab === 'body' && result"
          :text="formattedBody"
          label="复制 JSON"
          copied-label="已复制"
        />
        <CopyButton
          v-else-if="activeResultTab === 'curl'"
          :text="displayedCurl"
          label="复制 cURL"
          copied-label="已复制"
        />
      </div>

      <div
        v-if="activeResultTab === 'body'"
        id="openapi-playground-panel-body"
        role="tabpanel"
        aria-labelledby="openapi-playground-tab-body"
      >
        <pre
          v-if="result"
          class="max-h-96 overflow-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4 font-mono text-xs leading-relaxed text-[var(--ph-text)]"
        >{{ formattedBody }}</pre>
        <div
          v-else
          class="rounded-xl border border-dashed border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-4 py-8 text-center text-xs text-[var(--ph-text-muted)]"
        >
          点击「发送请求」后，这里将展示格式化 JSON 响应体。
        </div>
      </div>

      <div
        v-else-if="activeResultTab === 'headers'"
        id="openapi-playground-panel-headers"
        role="tabpanel"
        aria-labelledby="openapi-playground-tab-headers"
      >
        <dl
          v-if="result"
          class="divide-y divide-[var(--ph-border)] rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] text-xs"
        >
          <div
            v-for="row in responseHeaderRows"
            :key="row.name"
            class="flex items-center justify-between gap-4 px-4 py-2.5"
          >
            <dt class="font-mono font-medium text-[var(--ph-text-secondary)]">{{ row.name }}</dt>
            <dd class="ph-tabular font-mono text-[var(--ph-text)]">
              {{ row.value ?? '—' }}
            </dd>
          </div>
        </dl>
        <div
          v-else
          class="rounded-xl border border-dashed border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-4 py-8 text-center text-xs text-[var(--ph-text-muted)]"
        >
          发送请求后可查看 <code class="font-mono">X-RateLimit-*</code> 与 <code class="font-mono">X-Quota-*</code> 响应头明细。
        </div>
      </div>

      <div
        v-else
        id="openapi-playground-panel-curl"
        role="tabpanel"
        aria-labelledby="openapi-playground-tab-curl"
      >
        <pre
          class="overflow-x-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4 font-mono text-xs leading-relaxed text-[var(--ph-text)]"
        >{{ displayedCurl }}</pre>
      </div>
    </div>
  </section>
</template>
