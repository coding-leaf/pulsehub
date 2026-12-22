<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { useEscapeKey } from '@/composables/useEscapeKey';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import {
  createAdminSource,
  deleteAdminSource,
  fetchAdminChannels,
  fetchAdminSources,
  resetAdminSourceCircuit,
  testAdminSource,
  triggerAdminCrawl,
  updateAdminSource,
} from '@/services/admin';
import { FALLBACK_CHANNELS } from '@/stores/channels';
import type {
  AdminChannelItem,
  AdminSourceItem,
  AdminSourceTestPayload,
  SourceConnectorType,
  SourceRegion,
} from '@/types/admin';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

type SourceFilter = 'all' | 'domestic' | 'overseas' | 'abnormal';

interface StatusBadgeMeta {
  label: string;
  badgeClass: string;
}

const props = defineProps<{
  adminChannels: AdminChannelItem[];
}>();

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
  updated: [];
  channelsLoaded: [channels: AdminChannelItem[]];
}>();

const SOURCE_ID_PATTERN = /^[a-z][a-z0-9_-]{1,47}$/;
const CONNECTOR_OPTIONS: Array<{ value: SourceConnectorType; label: string }> = [
  { value: 'rss', label: 'RSS / Atom 订阅 (rss)' },
  { value: 'eastmoney_json', label: '东方财富 JSON (eastmoney_json)' },
  { value: 'qstheory_html', label: '求是网 HTML (qstheory_html)' },
];

const sources = ref<AdminSourceItem[]>([]);
const sourcesLoaded = ref(false);
const sourcesLoading = ref(false);
const sourcesError = ref<string | null>(null);
const sourceFilter = ref<SourceFilter>('all');
const busySourceAction = ref<Record<string, string>>({});
const sourceTestResults = ref<Record<string, AdminSourceTestPayload>>({});

const sourceModalOpen = ref(false);
const sourceModalMode = ref<'create' | 'edit'>('create');
const sourceModalSubmitting = ref(false);
const sourceModalError = ref<string | null>(null);
const sourceForm = reactive({
  source_id: '',
  name: '',
  region: 'domestic' as SourceRegion,
  connector_type: 'rss' as SourceConnectorType,
  base_url: '',
  default_channel_key: 'general_hot',
  max_items_per_run: 20,
  use_proxy: false,
  enabled: true,
});
const confirmDeleteSource = ref<AdminSourceItem | null>(null);
const deletingSource = ref(false);

const sourceChannelOptions = computed(() => {
  if (props.adminChannels.length > 0) {
    return props.adminChannels
      .slice()
      .sort((a, b) => a.sort_order - b.sort_order)
      .map((ch) => ({
        channel_key: ch.channel_key,
        display_name: ch.enabled ? ch.display_name : `${ch.display_name}（已停用）`,
      }));
  }
  return FALLBACK_CHANNELS;
});

const sourceCounts = computed(() => {
  const list = sources.value;
  return {
    all: list.length,
    domestic: list.filter((s) => s.region === 'domestic').length,
    overseas: list.filter((s) => s.region === 'overseas').length,
    abnormal: list.filter((s) => s.circuit_state === 'open' || s.failure_count > 0).length,
  };
});

const filteredSources = computed(() => {
  const list = sources.value;
  switch (sourceFilter.value) {
    case 'domestic':
      return list.filter((s) => s.region === 'domestic');
    case 'overseas':
      return list.filter((s) => s.region === 'overseas');
    case 'abnormal':
      return list.filter((s) => s.circuit_state === 'open' || s.failure_count > 0);
    default:
      return list;
  }
});

function resolveSourceStatusMeta(source: AdminSourceItem): StatusBadgeMeta {
  if (!source.enabled) {
    return {
      label: '已停用',
      badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
    };
  }
  if (source.circuit_state === 'open') {
    return {
      label: '已熔断',
      badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
    };
  }
  return {
    label: '正常',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  };
}

function extractHostname(rawUrl: string | null | undefined): string {
  const trimmed = rawUrl?.trim();
  if (!trimmed) return '';
  try {
    return new URL(trimmed).hostname;
  } catch {
    return trimmed;
  }
}

function resolveAdminChannelLabel(channelKey: string): string {
  const matched = props.adminChannels.find((ch) => ch.channel_key === channelKey);
  if (matched) return matched.display_name;
  return resolveChannelLabel(channelKey);
}

function normalizeConnectorType(raw: string): SourceConnectorType {
  if (raw === 'eastmoney_json' || raw === 'qstheory_html' || raw === 'rss') {
    return raw;
  }
  return 'rss';
}

function mapSourceError(err: unknown, fallback: string): string {
  if (err instanceof ApiError) {
    const lower = err.message.toLowerCase();
    if (
      lower.includes('ssrf') ||
      lower.includes('private') ||
      lower.includes('loopback') ||
      lower.includes('metadata') ||
      lower.includes('localhost') ||
      lower.includes('userinfo') ||
      lower.includes('invalid url') ||
      lower.includes('base_url') ||
      lower.includes('scheme')
    ) {
      return '采集地址不合法或被安全策略拦截（仅允许公开可访问的 http/https 地址）';
    }
    if (lower.includes('already') || lower.includes('exist') || lower.includes('duplicate')) {
      return '该信源 ID 已存在，请更换后重试';
    }
    if (lower.includes('channel')) {
      return '所选默认频道不存在，请刷新后重选';
    }
    if (err.isNotFound) {
      return '未找到目标信源，可能已被删除';
    }
  }
  return formatApiErrorMessage(err, fallback);
}

async function loadSources(): Promise<void> {
  sourcesLoading.value = true;
  sourcesError.value = null;
  try {
    const [sourceList, channelList] = await Promise.all([
      fetchAdminSources(),
      fetchAdminChannels().catch(() => props.adminChannels),
    ]);
    sources.value = sourceList;
    emit('channelsLoaded', channelList);
    sourcesLoaded.value = true;
  } catch (err) {
    sourcesError.value = formatApiErrorMessage(err, '加载信源健康矩阵失败');
  } finally {
    sourcesLoading.value = false;
  }
}

async function handleToggleSource(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'toggle' };
  try {
    const updated = await updateAdminSource(source.source_id, { enabled: !source.enabled });
    sources.value = sources.value.map((item) =>
      item.source_id === updated.source_id ? updated : item,
    );
    emit('feedback', {
      type: 'success',
      text: updated.enabled ? `已启用信源「${updated.name}」` : `已停用信源「${updated.name}」`,
    });
    emit('updated');
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: formatApiErrorMessage(err, `更新信源「${source.name}」状态失败`),
    });
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

async function handleResetSourceCircuit(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'reset' };
  try {
    const res = await resetAdminSourceCircuit(source.source_id);
    emit('feedback', {
      type: 'success',
      text: `已复位信源「${source.name}」熔断状态（指令 ID：${res.command_id}）`,
    });
    await loadSources();
    emit('updated');
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: formatApiErrorMessage(err, `复位信源「${source.name}」熔断失败`),
    });
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

function openCreateSourceModal(): void {
  sourceModalMode.value = 'create';
  sourceForm.source_id = '';
  sourceForm.name = '';
  sourceForm.region = 'domestic';
  sourceForm.connector_type = 'rss';
  sourceForm.base_url = '';
  sourceForm.default_channel_key = sourceChannelOptions.value[0]?.channel_key ?? 'general_hot';
  sourceForm.max_items_per_run = 20;
  sourceForm.use_proxy = false;
  sourceForm.enabled = true;
  sourceModalError.value = null;
  sourceModalOpen.value = true;
}

function openEditSourceModal(source: AdminSourceItem): void {
  sourceModalMode.value = 'edit';
  sourceForm.source_id = source.source_id;
  sourceForm.name = source.name;
  sourceForm.region = source.region;
  sourceForm.connector_type = normalizeConnectorType(source.connector_type);
  sourceForm.base_url = source.base_url ?? '';
  sourceForm.default_channel_key = source.default_channel_key;
  sourceForm.max_items_per_run = source.max_items_per_run;
  sourceForm.use_proxy = source.use_proxy;
  sourceForm.enabled = source.enabled;
  sourceModalError.value = null;
  sourceModalOpen.value = true;
}

function closeSourceModal(): void {
  if (sourceModalSubmitting.value) return;
  sourceModalOpen.value = false;
  sourceModalError.value = null;
}

async function handleSubmitSource(): Promise<void> {
  if (sourceModalSubmitting.value) return;
  sourceModalError.value = null;

  const sourceId = sourceForm.source_id.trim();
  const name = sourceForm.name.trim();
  const baseUrl = sourceForm.base_url.trim();
  const maxItems = Number(sourceForm.max_items_per_run);

  if (sourceModalMode.value === 'create' && !SOURCE_ID_PATTERN.test(sourceId)) {
    sourceModalError.value =
      '信源 ID 需以小写字母开头，仅含小写字母、数字、下划线或连字符（2–48 位）';
    return;
  }
  if (!name || name.length > 80) {
    sourceModalError.value = '信源名称长度需在 1–80 个字符之间';
    return;
  }
  if (!/^https?:\/\//i.test(baseUrl)) {
    sourceModalError.value = '采集地址必须以 http:// 或 https:// 开头';
    return;
  }
  if (!sourceForm.default_channel_key) {
    sourceModalError.value = '请选择默认频道';
    return;
  }
  if (!Number.isInteger(maxItems) || maxItems < 1 || maxItems > 50) {
    sourceModalError.value = '单轮采集上限需为 1–50 之间的整数';
    return;
  }

  sourceModalSubmitting.value = true;
  try {
    if (sourceModalMode.value === 'create') {
      const created = await createAdminSource({
        source_id: sourceId,
        name,
        region: sourceForm.region,
        connector_type: sourceForm.connector_type,
        base_url: baseUrl,
        use_proxy: sourceForm.use_proxy,
        default_channel_key: sourceForm.default_channel_key,
        max_items_per_run: maxItems,
        enabled: sourceForm.enabled,
      });
      sources.value = [...sources.value, created];
      sourceModalOpen.value = false;
      emit('feedback', {
        type: 'success',
        text: `已新建信源「${created.name}」(${created.source_id})`,
      });
      emit('updated');
    } else {
      const updated = await updateAdminSource(sourceForm.source_id, {
        name,
        region: sourceForm.region,
        connector_type: sourceForm.connector_type,
        base_url: baseUrl,
        use_proxy: sourceForm.use_proxy,
        default_channel_key: sourceForm.default_channel_key,
        max_items_per_run: maxItems,
        enabled: sourceForm.enabled,
      });
      sources.value = sources.value.map((item) =>
        item.source_id === updated.source_id ? updated : item,
      );
      sourceModalOpen.value = false;
      emit('feedback', {
        type: 'success',
        text: `已更新信源「${updated.name}」(${updated.source_id})`,
      });
      emit('updated');
    }
  } catch (err) {
    sourceModalError.value = mapSourceError(
      err,
      sourceModalMode.value === 'create' ? '新建信源失败，请稍后重试' : '更新信源失败，请稍后重试',
    );
  } finally {
    sourceModalSubmitting.value = false;
  }
}

async function handleTestSource(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'test' };
  try {
    const result = await testAdminSource(source.source_id);
    sourceTestResults.value = {
      ...sourceTestResults.value,
      [source.source_id]: result,
    };
    if (result.proxy_skipped) {
      emit('feedback', {
        type: 'success',
        text: `「${source.name}」已跳过直连测试：${result.detail}`,
      });
    } else if (result.ok) {
      emit('feedback', {
        type: 'success',
        text: `「${source.name}」连通性正常（HTTP ${result.status_code ?? '—'} · ${result.latency_ms} ms · 预估 ${result.preview_count} 条）`,
      });
    } else {
      emit('feedback', {
        type: 'error',
        text: `「${source.name}」测试未通过（${result.latency_ms} ms）：${result.detail}`,
      });
    }
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: mapSourceError(err, `测试信源「${source.name}」连通性失败`),
    });
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

function requestDeleteSource(source: AdminSourceItem): void {
  if (deletingSource.value) return;
  confirmDeleteSource.value = source;
}

async function executeDeleteSource(): Promise<void> {
  const target = confirmDeleteSource.value;
  if (!target || deletingSource.value) return;
  deletingSource.value = true;
  try {
    await deleteAdminSource(target.source_id);
    sources.value = sources.value.filter((item) => item.source_id !== target.source_id);
    const nextResults = { ...sourceTestResults.value };
    delete nextResults[target.source_id];
    sourceTestResults.value = nextResults;
    confirmDeleteSource.value = null;
    emit('feedback', {
      type: 'success',
      text: `已删除信源配置「${target.name}」(${target.source_id})，已入库历史文章不受影响`,
    });
    emit('updated');
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: mapSourceError(err, `删除信源「${target.name}」失败`),
    });
  } finally {
    deletingSource.value = false;
  }
}

async function handleSingleSourceCrawl(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'crawl' };
  try {
    const res = await triggerAdminCrawl({ source_id: source.source_id });
    emit('feedback', {
      type: 'success',
      text: `已派发单源「${source.name}」抓取指令（指令 ID：${res.command_id}）`,
    });
  } catch (err) {
    emit('feedback', {
      type: 'error',
      text: formatApiErrorMessage(err, `触发「${source.name}」抓取失败`),
    });
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

useEscapeKey(() => {
  if (sourceModalOpen.value && !sourceModalSubmitting.value) {
    closeSourceModal();
  } else if (confirmDeleteSource.value && !deletingSource.value) {
    confirmDeleteSource.value = null;
  }
});

async function reload(): Promise<void> {
  await loadSources();
}

onMounted(() => {
  void loadSources();
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div class="flex flex-wrap items-center gap-1.5" role="group" aria-label="信源筛选">
        <button
          v-for="pill in [
            { key: 'all', label: '全部', count: sourceCounts.all },
            { key: 'domestic', label: '国内', count: sourceCounts.domestic },
            { key: 'overseas', label: '海外', count: sourceCounts.overseas },
            { key: 'abnormal', label: '异常熔断', count: sourceCounts.abnormal },
          ]"
          :key="pill.key"
          type="button"
          :class="[
            'ph-tabular rounded-full border px-3 py-1 text-xs font-medium transition-colors',
            sourceFilter === pill.key
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]',
          ]"
          @click="sourceFilter = pill.key as SourceFilter"
        >
          {{ pill.label }} ({{ pill.count }})
        </button>
      </div>

      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          :disabled="sourcesLoading"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadSources"
        >
          {{ sourcesLoading ? '刷新中...' : '刷新信源' }}
        </button>
        <button
          type="button"
          class="rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
          @click="openCreateSourceModal"
        >
          新建信源
        </button>
      </div>
    </div>

    <div
      v-if="sourcesLoading && !sourcesLoaded"
      class="ph-card space-y-2 rounded-xl p-5"
      aria-busy="true"
    >
      <div
        v-for="idx in 6"
        :key="idx"
        class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
      />
    </div>

    <div v-else-if="sourcesError && !sourcesLoaded" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm text-[var(--ph-text)]">{{ sourcesError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
        @click="loadSources"
      >
        重试
      </button>
    </div>

    <div v-else-if="filteredSources.length === 0" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">当前筛选条件下暂无信源</p>
      <p class="mt-1 text-xs text-[var(--ph-text-muted)]">可切换上方筛选胶囊查看全部白名单信源</p>
    </div>

    <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
      <div class="min-w-0 overflow-x-auto">
        <table class="w-full min-w-[780px] border-collapse text-left text-xs">
          <thead>
            <tr
              class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
            >
              <th class="px-4 py-3">信源名称</th>
              <th class="px-3 py-3">频道</th>
              <th class="px-3 py-3">区域</th>
              <th class="px-3 py-3">状态</th>
              <th class="px-3 py-3 text-right">失败计数</th>
              <th class="px-3 py-3">最近抓取</th>
              <th class="px-3 py-3">错误摘要</th>
              <th class="px-4 py-3 text-right">操作</th>
            </tr>
          </thead>
          <tbody class="divide-y divide-[var(--ph-border)]">
            <tr
              v-for="source in filteredSources"
              :key="source.source_id"
              class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
            >
              <td class="max-w-[240px] px-4 py-3">
                <div class="font-medium text-[var(--ph-text)]">{{ source.name }}</div>
                <div class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
                  {{ source.source_id }} · {{ source.connector_type }}
                  <span v-if="source.use_proxy"> · 代理</span>
                </div>
                <div
                  v-if="source.base_url"
                  class="mt-0.5 truncate font-mono text-[10px] text-[var(--ph-text-muted)]"
                  :title="source.base_url"
                >
                  {{ extractHostname(source.base_url) }}
                </div>
                <div
                  v-if="sourceTestResults[source.source_id]"
                  class="mt-1 inline-flex max-w-full flex-wrap items-center gap-1 rounded-md px-1.5 py-0.5 text-[10px] font-medium"
                  :class="
                    sourceTestResults[source.source_id].proxy_skipped
                      ? 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
                      : sourceTestResults[source.source_id].ok
                        ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                        : 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]'
                  "
                  :title="sourceTestResults[source.source_id].detail"
                >
                  <span v-if="sourceTestResults[source.source_id].proxy_skipped">代理跳过</span>
                  <span v-else-if="sourceTestResults[source.source_id].ok">
                    连通 {{ sourceTestResults[source.source_id].latency_ms }}ms
                    <template v-if="sourceTestResults[source.source_id].preview_count > 0">
                      · 预估 {{ sourceTestResults[source.source_id].preview_count }} 条
                    </template>
                  </span>
                  <span v-else> 异常 {{ sourceTestResults[source.source_id].latency_ms }}ms </span>
                </div>
              </td>
              <td class="px-3 py-3 text-[var(--ph-text-secondary)]">
                {{ resolveAdminChannelLabel(source.default_channel_key) }}
              </td>
              <td class="px-3 py-3 text-[var(--ph-text-secondary)]">
                {{ source.region === 'domestic' ? '国内' : '海外' }}
              </td>
              <td class="px-3 py-3">
                <span
                  :class="[
                    'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                    resolveSourceStatusMeta(source).badgeClass,
                  ]"
                >
                  {{ resolveSourceStatusMeta(source).label }}
                </span>
              </td>
              <td class="ph-tabular px-3 py-3 text-right">
                <span
                  :class="
                    source.failure_count > 0
                      ? 'font-semibold text-[var(--ph-warning)]'
                      : 'text-[var(--ph-text-muted)]'
                  "
                >
                  {{ source.failure_count }}
                </span>
              </td>
              <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                {{ formatDateTime(source.last_fetched_at) }}
              </td>
              <td class="max-w-[200px] px-3 py-3">
                <span
                  v-if="source.last_error"
                  class="block truncate text-[11px] text-[var(--ph-danger)]"
                  :title="source.last_error"
                >
                  {{ source.last_error }}
                </span>
                <span v-else class="text-[var(--ph-text-muted)]">—</span>
              </td>
              <td class="px-4 py-3">
                <div class="flex items-center justify-end gap-1.5 whitespace-nowrap">
                  <button
                    type="button"
                    role="switch"
                    :aria-checked="source.enabled"
                    :aria-label="`${source.enabled ? '停用' : '启用'} ${source.name}`"
                    :disabled="Boolean(busySourceAction[source.source_id])"
                    :class="[
                      'rounded-lg border px-2 py-1 text-[11px] font-medium transition-colors disabled:opacity-50',
                      source.enabled
                        ? 'border-[var(--ph-border-strong)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-danger)] hover:text-[var(--ph-danger)]'
                        : 'border-[var(--ph-success)]/40 bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
                    ]"
                    @click="handleToggleSource(source)"
                  >
                    {{
                      busySourceAction[source.source_id] === 'toggle'
                        ? '处理中'
                        : source.enabled
                          ? '停用'
                          : '启用'
                    }}
                  </button>

                  <button
                    type="button"
                    :disabled="Boolean(busySourceAction[source.source_id])"
                    :class="[
                      'rounded-lg border px-2 py-1 text-[11px] transition-colors disabled:opacity-50',
                      source.circuit_state === 'open' || source.failure_count > 0
                        ? 'border-[var(--ph-warning)]/50 bg-[var(--ph-warning-soft)] font-medium text-[var(--ph-warning)] hover:border-[var(--ph-warning)]'
                        : 'border-[var(--ph-border)] text-[var(--ph-text-muted)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text-secondary)]',
                    ]"
                    @click="handleResetSourceCircuit(source)"
                  >
                    {{ busySourceAction[source.source_id] === 'reset' ? '复位中' : '复位熔断' }}
                  </button>

                  <button
                    type="button"
                    :disabled="Boolean(busySourceAction[source.source_id])"
                    class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-40"
                    @click="handleTestSource(source)"
                  >
                    {{ busySourceAction[source.source_id] === 'test' ? '测试中' : '测试' }}
                  </button>

                  <button
                    type="button"
                    :disabled="Boolean(busySourceAction[source.source_id])"
                    class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-40"
                    @click="openEditSourceModal(source)"
                  >
                    编辑
                  </button>

                  <button
                    type="button"
                    :disabled="Boolean(busySourceAction[source.source_id]) || !source.enabled"
                    class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-40"
                    @click="handleSingleSourceCrawl(source)"
                  >
                    {{ busySourceAction[source.source_id] === 'crawl' ? '派发中' : '单源抓取' }}
                  </button>

                  <button
                    type="button"
                    :disabled="Boolean(busySourceAction[source.source_id])"
                    class="rounded-lg border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-2 py-1 text-[11px] text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-40"
                    @click="requestDeleteSource(source)"
                  >
                    删除
                  </button>
                </div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </div>

    <!-- Source Create / Edit Modal -->
    <div
      v-if="sourceModalOpen"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="admin-source-modal-title"
      @click.self="closeSourceModal"
    >
      <div class="ph-card w-full max-w-lg rounded-2xl p-6 shadow-xl">
        <div class="flex items-start justify-between gap-3">
          <div>
            <h3 id="admin-source-modal-title" class="text-base font-semibold text-[var(--ph-text)]">
              {{ sourceModalMode === 'create' ? '新建白名单信源' : '编辑信源配置' }}
            </h3>
            <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
              {{
                sourceModalMode === 'create'
                  ? '采集地址须通过严格 SSRF 校验，仅支持公开 http/https URL'
                  : `修改信源 ${sourceForm.source_id} 的抓取参数`
              }}
            </p>
          </div>
          <button
            type="button"
            :disabled="sourceModalSubmitting"
            class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="closeSourceModal"
          >
            关闭
          </button>
        </div>

        <form class="mt-4 space-y-3.5" novalidate @submit.prevent="handleSubmitSource">
          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label
                for="admin-source-id"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                信源 ID (source_id) <span class="text-[var(--ph-danger)]">*</span>
              </label>
              <input
                id="admin-source-id"
                v-model="sourceForm.source_id"
                type="text"
                spellcheck="false"
                :disabled="sourceModalMode === 'edit' || sourceModalSubmitting"
                placeholder="如 ithome_rss"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 font-mono text-xs text-[var(--ph-text)] placeholder:font-sans placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none disabled:cursor-not-allowed disabled:opacity-60"
              />
            </div>

            <div>
              <label
                for="admin-source-name"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                信源名称 <span class="text-[var(--ph-danger)]">*</span>
              </label>
              <input
                id="admin-source-name"
                v-model="sourceForm.name"
                type="text"
                maxlength="80"
                :disabled="sourceModalSubmitting"
                placeholder="如 IT 之家"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
              />
            </div>
          </div>

          <div>
            <label
              for="admin-source-url"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              采集地址 (base_url) <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="admin-source-url"
              v-model="sourceForm.base_url"
              type="url"
              spellcheck="false"
              :disabled="sourceModalSubmitting"
              placeholder="https://example.com/rss.xml"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 font-mono text-xs text-[var(--ph-text)] placeholder:font-sans placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label
                for="admin-source-region"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                区域
              </label>
              <select
                id="admin-source-region"
                v-model="sourceForm.region"
                :disabled="sourceModalSubmitting"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              >
                <option value="domestic">国内 (domestic)</option>
                <option value="overseas">海外 (overseas)</option>
              </select>
            </div>

            <div>
              <label
                for="admin-source-connector"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                连接器类型
              </label>
              <select
                id="admin-source-connector"
                v-model="sourceForm.connector_type"
                :disabled="sourceModalSubmitting"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              >
                <option v-for="opt in CONNECTOR_OPTIONS" :key="opt.value" :value="opt.value">
                  {{ opt.label }}
                </option>
              </select>
            </div>
          </div>

          <div class="grid grid-cols-1 gap-3 sm:grid-cols-2">
            <div>
              <label
                for="admin-source-channel"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                默认频道
              </label>
              <select
                id="admin-source-channel"
                v-model="sourceForm.default_channel_key"
                :disabled="sourceModalSubmitting"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              >
                <option
                  v-for="ch in sourceChannelOptions"
                  :key="ch.channel_key"
                  :value="ch.channel_key"
                >
                  {{ ch.display_name }} ({{ ch.channel_key }})
                </option>
              </select>
            </div>

            <div>
              <label
                for="admin-source-max"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                单轮上限 (1–50)
              </label>
              <input
                id="admin-source-max"
                v-model.number="sourceForm.max_items_per_run"
                type="number"
                step="1"
                min="1"
                max="50"
                :disabled="sourceModalSubmitting"
                class="ph-tabular mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              />
            </div>
          </div>

          <div class="flex flex-wrap items-center gap-5 pt-1">
            <label class="flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
              <input
                v-model="sourceForm.use_proxy"
                type="checkbox"
                :disabled="sourceModalSubmitting"
                class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
              />
              <span>启用出站代理（海外源）</span>
            </label>

            <label class="flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
              <input
                v-model="sourceForm.enabled"
                type="checkbox"
                :disabled="sourceModalSubmitting"
                class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
              />
              <span>启用该信源</span>
            </label>
          </div>

          <p
            v-if="sourceModalError"
            role="alert"
            class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
          >
            {{ sourceModalError }}
          </p>

          <div class="flex items-center justify-end gap-2 pt-1">
            <button
              type="button"
              :disabled="sourceModalSubmitting"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
              @click="closeSourceModal"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="sourceModalSubmitting"
              class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-55 dark:text-[#0f1414]"
            >
              {{
                sourceModalSubmitting
                  ? '保存中...'
                  : sourceModalMode === 'create'
                    ? '确认新建'
                    : '保存修改'
              }}
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Delete Source Confirmation Modal -->
    <div
      v-if="confirmDeleteSource"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="admin-source-delete-title"
      @click.self="!deletingSource && (confirmDeleteSource = null)"
    >
      <div class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl">
        <h3 id="admin-source-delete-title" class="text-base font-semibold text-[var(--ph-text)]">
          确认删除信源配置
        </h3>
        <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          将从白名单中移除信源
          <strong class="text-[var(--ph-text)]">{{ confirmDeleteSource.name }}</strong>
          （<code class="font-mono">{{ confirmDeleteSource.source_id }}</code
          >）。已入库的历史报道与事件不受影响，后续不再调度抓取。
        </p>
        <div class="mt-5 flex items-center justify-end gap-2">
          <button
            type="button"
            :disabled="deletingSource"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="confirmDeleteSource = null"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="deletingSource"
            class="rounded-xl bg-[var(--ph-danger)] px-4 py-2 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-55"
            @click="executeDeleteSource"
          >
            {{ deletingSource ? '删除中...' : '确认删除' }}
          </button>
        </div>
      </div>
    </div>
  </div>
</template>
