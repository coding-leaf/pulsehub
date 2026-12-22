<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue';
import AdminAiBillingPanel from '@/components/admin/AdminAiBillingPanel.vue';
import AdminAuditLogPanel from '@/components/admin/AdminAuditLogPanel.vue';
import AdminChannelsPanel from '@/components/admin/AdminChannelsPanel.vue';
import AdminModerationPanel from '@/components/admin/AdminModerationPanel.vue';
import AdminSystemHealthPanel from '@/components/admin/AdminSystemHealthPanel.vue';
import AdminUsersPanel from '@/components/admin/AdminUsersPanel.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import {
  batchDeleteAdminDlq,
  batchReplayAdminDlq,
  createAdminSource,
  deleteAdminDlqEntry,
  deleteAdminSource,
  fetchAdminChannels,
  fetchAdminDlq,
  fetchAdminOverview,
  fetchAdminPipelineRuns,
  fetchAdminSafetyStats,
  fetchAdminSources,
  patchAdminSource,
  replayAdminDlqEntry,
  resetAdminAiBudgetCircuit,
  resetAdminSourceCircuit,
  testAdminSource,
  triggerAdminCrawl,
} from '@/services/admin';
import type {
  AdminChannelItem,
  AdminDlqItem,
  AdminDlqListPayload,
  AdminPipelineRunItem,
  AdminSafetyStatsPayload,
  AdminSourceItem,
  AdminSourceRunStat,
  AdminSourceTestPayload,
  SourceConnectorType,
  SourceRegion,
} from '@/types/admin';
import type { AdminOverviewPayload } from '@/types/auth';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

type AdminTab =
  | 'overview'
  | 'system'
  | 'billing'
  | 'moderation'
  | 'users'
  | 'audit'
  | 'sources'
  | 'channels'
  | 'runs'
  | 'dlq';
type SourceFilter = 'all' | 'domestic' | 'overseas' | 'abnormal';

const SOURCE_ID_PATTERN = /^[a-z][a-z0-9_-]{1,47}$/;
const FALLBACK_CHANNELS: Array<{ channel_key: string; display_name: string }> = [
  { channel_key: 'ai_tech', display_name: 'AI 与科技' },
  { channel_key: 'business_industry', display_name: '商业与产业' },
  { channel_key: 'policy_macro', display_name: '政策与宏观' },
  { channel_key: 'global_pulse', display_name: '全球动态' },
  { channel_key: 'general_hot', display_name: '综合热点' },
];
const CONNECTOR_OPTIONS: Array<{ value: SourceConnectorType; label: string }> = [
  { value: 'rss', label: 'RSS / Atom 订阅 (rss)' },
  { value: 'eastmoney_json', label: '东方财富 JSON (eastmoney_json)' },
  { value: 'qstheory_html', label: '求是网 HTML (qstheory_html)' },
];

interface StatusBadgeMeta {
  label: string;
  badgeClass: string;
}

const TRIGGER_LABELS: Record<string, string> = {
  scheduled: '定时调度',
  scheduler: '定时调度',
  manual: '手动触发',
  cli: 'CLI 执行',
  ops: '运维指令',
};

const RUN_STATUS_META: Record<string, StatusBadgeMeta> = {
  succeeded: {
    label: '已完成',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  success: {
    label: '已完成',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  completed: {
    label: '已完成',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  partial: {
    label: '部分异常',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  failed: {
    label: '运行失败',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  running: {
    label: '运行中',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
};

const SAFETY_REASON_LABELS: Record<string, string> = {
  keyword_blocklist: '敏感词规则命中',
  keyword_hit: '敏感词规则命中',
  sensitive_topic: '高敏话题拦截',
  financial_advice: '证券投顾合规拦截',
  stock_recommendation: '个股推荐合规拦截',
  policy_restricted: '内容规范受限',
  llm_safety_block: '语义安全门控拦截',
  llm_blocked: '语义安全门控拦截',
  manual_block: '人工复核拦截',
  unknown: '其他合规原因',
};

const overview = ref<AdminOverviewPayload | null>(null);
const overviewLoading = ref(true);
const overviewError = ref<string | null>(null);

const activeTab = ref<AdminTab>('overview');
const systemHealthPanelRef = ref<InstanceType<typeof AdminSystemHealthPanel> | null>(null);
const billingPanelRef = ref<InstanceType<typeof AdminAiBillingPanel> | null>(null);
const moderationPanelRef = ref<InstanceType<typeof AdminModerationPanel> | null>(null);
const usersPanelRef = ref<InstanceType<typeof AdminUsersPanel> | null>(null);
const auditPanelRef = ref<InstanceType<typeof AdminAuditLogPanel> | null>(null);
const channelsPanelRef = ref<InstanceType<typeof AdminChannelsPanel> | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const globalCrawling = ref(false);
const resettingAiCircuit = ref(false);
const aiBudgetDay = ref<string | null>(null);

// Tab 1: Safety Stats
const safetyStats = ref<AdminSafetyStatsPayload | null>(null);
const safetyLoading = ref(false);
const safetyError = ref<string | null>(null);

// Tab 2: Sources Matrix
const sources = ref<AdminSourceItem[]>([]);
const adminChannels = ref<AdminChannelItem[]>([]);
const sourcesLoaded = ref(false);
const sourcesLoading = ref(false);
const sourcesError = ref<string | null>(null);
const sourceFilter = ref<SourceFilter>('all');
const busySourceAction = ref<Record<string, string>>({});
const sourceTestResults = ref<Record<string, AdminSourceTestPayload>>({});

// Source CRUD modals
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
  if (adminChannels.value.length > 0) {
    return adminChannels.value
      .slice()
      .sort((a, b) => a.sort_order - b.sort_order)
      .map((ch) => ({
        channel_key: ch.channel_key,
        display_name: ch.enabled ? ch.display_name : `${ch.display_name}（已停用）`,
      }));
  }
  return FALLBACK_CHANNELS;
});

// Tab 3: Pipeline Runs
const pipelineRuns = ref<AdminPipelineRunItem[]>([]);
const runsLoaded = ref(false);
const runsLoading = ref(false);
const runsError = ref<string | null>(null);
const expandedRunId = ref<string | null>(null);
const showAllRunSources = ref<Record<string, boolean>>({});

// Tab 4: DLQ
const dlqData = ref<AdminDlqListPayload | null>(null);
const dlqLoaded = ref(false);
const dlqLoading = ref(false);
const dlqError = ref<string | null>(null);
const replayingEntryId = ref<string | null>(null);
const deletingEntryId = ref<string | null>(null);
const selectedDlqIds = ref<string[]>([]);
const expandedDlqIds = ref<Record<string, boolean>>({});
const batchReplayingDlq = ref(false);
const batchDeletingDlq = ref(false);
const confirmDeleteDlqIds = ref<string[] | null>(null);

const dlqBusy = computed(() =>
  Boolean(
    replayingEntryId.value ||
      deletingEntryId.value ||
      batchReplayingDlq.value ||
      batchDeletingDlq.value,
  ),
);

const allDlqSelected = computed(() => {
  const list = dlqData.value?.items ?? [];
  return list.length > 0 && list.every((item) => selectedDlqIds.value.includes(item.entry_id));
});

const isRefreshing = computed(() => {
  return (
    overviewLoading.value ||
    safetyLoading.value ||
    sourcesLoading.value ||
    runsLoading.value ||
    dlqLoading.value
  );
});

const aiBudgetUsed = computed(() => overview.value?.ai_budget_used_usd ?? null);
const aiBudgetLimit = computed(() => overview.value?.ai_budget_limit_usd ?? null);
const aiCircuitOpen = computed(() => Boolean(overview.value?.ai_circuit_open));
const aiEmergencyStop = computed(() => Boolean(overview.value?.ai_emergency_stop));
const aiTokensUsed = computed(() => overview.value?.ai_tokens_used_today ?? null);
const aiTokenLimit = computed(() => overview.value?.ai_token_limit_today ?? null);

const aiBudgetPercent = computed(() => {
  if (aiBudgetUsed.value === null || aiBudgetLimit.value === null || aiBudgetLimit.value <= 0) {
    return 0;
  }
  return Math.min(100, Math.round((aiBudgetUsed.value / aiBudgetLimit.value) * 100));
});

const aiTokenPercent = computed(() => {
  if (aiTokensUsed.value === null || aiTokenLimit.value === null || aiTokenLimit.value <= 0) {
    return 0;
  }
  return Math.min(100, Math.round((aiTokensUsed.value / aiTokenLimit.value) * 100));
});

const sourcesEnabledTotal = computed(() => overview.value?.sources_enabled_total ?? null);
const sourcesOpenCircuitTotal = computed(() => overview.value?.sources_open_circuit_total ?? 0);
const dlqCount = computed(() => dlqData.value?.total_count ?? overview.value?.dlq_count ?? 0);
const failedRuns24h = computed(() => overview.value?.recent_runs_failed_24h ?? 0);

const safetyReasonMax = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.reduce((max, item) => Math.max(max, item.count), 0);
});

const safetyReasonTotal = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.reduce((sum, item) => sum + item.count, 0);
});

const sortedSafetyReasons = computed(() => {
  const list = safetyStats.value?.reason_counts ?? [];
  return list.slice().sort((a, b) => b.count - a.count);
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

function showFeedback(type: 'success' | 'error', text: string): void {
  feedback.value = { type, text };
}

function formatUsd(amount: number | null): string {
  if (amount === null) return '—';
  if (amount > 0 && amount < 0.01) return `$${amount.toFixed(4)}`;
  return `$${amount.toFixed(2)}`;
}

function formatTokens(amount: number | null): string {
  if (amount === null) return '—';
  return amount.toLocaleString('zh-CN');
}

function formatDurationMs(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms) || ms < 0) return '—';
  if (ms < 1000) return `${ms} ms`;
  const sec = ms / 1000;
  if (sec < 60) return `${sec.toFixed(1)} s`;
  const min = Math.floor(sec / 60);
  const remSec = Math.round(sec % 60);
  return `${min}m ${remSec}s`;
}

function formatRunDuration(run: AdminPipelineRunItem): string {
  if (!run.finished_at) return run.status === 'running' ? '执行中' : '—';
  const start = new Date(run.started_at).getTime();
  const end = new Date(run.finished_at).getTime();
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return '—';
  return formatDurationMs(end - start);
}

function resolveTriggerLabel(trigger: string): string {
  return TRIGGER_LABELS[trigger] ?? trigger;
}

function resolveRunStatusMeta(status: string): StatusBadgeMeta {
  return (
    RUN_STATUS_META[status] ?? {
      label: status,
      badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
    }
  );
}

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

function resolveSafetyReasonLabel(reason: string): string {
  return SAFETY_REASON_LABELS[reason] ?? reason;
}

function isSourceStatAbnormal(stat: AdminSourceRunStat): boolean {
  return (
    Boolean(stat.error) ||
    (stat.status !== 'succeeded' &&
      stat.status !== 'success' &&
      stat.status !== 'ok' &&
      stat.status !== 'skipped')
  );
}

function getVisibleRunSources(run: AdminPipelineRunItem): AdminSourceRunStat[] {
  const stats = run.sources_stats ?? [];
  if (showAllRunSources.value[run.run_id]) return stats;
  const abnormal = stats.filter(isSourceStatAbnormal);
  return abnormal.length > 0 ? abnormal : stats;
}

function getAbnormalCount(run: AdminPipelineRunItem): number {
  return (run.sources_stats ?? []).filter(isSourceStatAbnormal).length;
}

function toggleRunExpand(runId: string): void {
  expandedRunId.value = expandedRunId.value === runId ? null : runId;
}

function toggleRunSourcesScope(runId: string): void {
  showAllRunSources.value = {
    ...showAllRunSources.value,
    [runId]: !showAllRunSources.value[runId],
  };
}

async function loadOverview(): Promise<void> {
  overviewLoading.value = true;
  overviewError.value = null;
  try {
    overview.value = await fetchAdminOverview();
  } catch (err) {
    overviewError.value = formatApiErrorMessage(err, '加载运营总览失败');
  } finally {
    overviewLoading.value = false;
  }
}

async function loadSafetyStats(): Promise<void> {
  safetyLoading.value = true;
  safetyError.value = null;
  try {
    safetyStats.value = await fetchAdminSafetyStats(7);
  } catch (err) {
    safetyError.value = formatApiErrorMessage(err, '加载安全门控统计失败');
  } finally {
    safetyLoading.value = false;
  }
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

function handleAdminChannelsUpdated(nextChannels: AdminChannelItem[]): void {
  adminChannels.value = nextChannels;
}

function resolveAdminChannelLabel(channelKey: string): string {
  const matched = adminChannels.value.find((ch) => ch.channel_key === channelKey);
  if (matched) return matched.display_name;
  return resolveChannelLabel(channelKey);
}

async function loadSources(): Promise<void> {
  sourcesLoading.value = true;
  sourcesError.value = null;
  try {
    const [sourceList, channelList] = await Promise.all([
      fetchAdminSources(),
      fetchAdminChannels().catch(() => adminChannels.value),
    ]);
    sources.value = sourceList;
    adminChannels.value = channelList;
    sourcesLoaded.value = true;
  } catch (err) {
    sourcesError.value = formatApiErrorMessage(err, '加载信源健康矩阵失败');
  } finally {
    sourcesLoading.value = false;
  }
}

async function loadPipelineRuns(): Promise<void> {
  runsLoading.value = true;
  runsError.value = null;
  try {
    pipelineRuns.value = await fetchAdminPipelineRuns(20);
    runsLoaded.value = true;
  } catch (err) {
    runsError.value = formatApiErrorMessage(err, '加载流水线审计日志失败');
  } finally {
    runsLoading.value = false;
  }
}

async function loadDlq(): Promise<void> {
  dlqLoading.value = true;
  dlqError.value = null;
  try {
    dlqData.value = await fetchAdminDlq(30);
    dlqLoaded.value = true;
    const validIds = new Set(dlqData.value.items.map((item) => item.entry_id));
    selectedDlqIds.value = selectedDlqIds.value.filter((id) => validIds.has(id));
    if (overview.value) {
      overview.value = {
        ...overview.value,
        dlq_count: dlqData.value.total_count,
      };
    }
  } catch (err) {
    dlqError.value = formatApiErrorMessage(err, '加载死信队列失败');
  } finally {
    dlqLoading.value = false;
  }
}

function switchTab(tab: AdminTab): void {
  activeTab.value = tab;
  if (tab === 'sources' && !sourcesLoaded.value && !sourcesLoading.value) {
    void loadSources();
  } else if (tab === 'runs' && !runsLoaded.value && !runsLoading.value) {
    void loadPipelineRuns();
  } else if (tab === 'dlq' && !dlqLoaded.value && !dlqLoading.value) {
    void loadDlq();
  }
}

async function refreshActive(): Promise<void> {
  const tasks: Promise<void>[] = [loadOverview()];
  if (activeTab.value === 'overview') {
    tasks.push(loadSafetyStats());
  } else if (activeTab.value === 'system') {
    if (systemHealthPanelRef.value) {
      tasks.push(systemHealthPanelRef.value.reload());
    }
  } else if (activeTab.value === 'billing') {
    if (billingPanelRef.value) {
      tasks.push(billingPanelRef.value.reload());
    }
  } else if (activeTab.value === 'moderation') {
    if (moderationPanelRef.value) {
      tasks.push(moderationPanelRef.value.reload());
    }
  } else if (activeTab.value === 'users') {
    if (usersPanelRef.value) {
      tasks.push(usersPanelRef.value.reload());
    }
  } else if (activeTab.value === 'audit') {
    if (auditPanelRef.value) {
      tasks.push(auditPanelRef.value.reload());
    }
  } else if (activeTab.value === 'sources') {
    tasks.push(loadSources());
  } else if (activeTab.value === 'channels') {
    if (channelsPanelRef.value) {
      tasks.push(channelsPanelRef.value.reload());
    }
  } else if (activeTab.value === 'runs') {
    tasks.push(loadPipelineRuns());
  } else if (activeTab.value === 'dlq') {
    tasks.push(loadDlq());
  }
  await Promise.allSettled(tasks);
}

async function handleGlobalCrawl(): Promise<void> {
  if (globalCrawling.value) return;
  globalCrawling.value = true;
  try {
    const res = await triggerAdminCrawl();
    showFeedback(
      'success',
      `全量抓取指令已受理（指令 ID：${res.command_id}），后台采集服务将按队列顺序执行`,
    );
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '派发全量抓取指令失败'));
  } finally {
    globalCrawling.value = false;
  }
}

async function handleResetAiBudgetCircuit(): Promise<void> {
  if (resettingAiCircuit.value) return;
  resettingAiCircuit.value = true;
  try {
    const res = await resetAdminAiBudgetCircuit();
    aiBudgetDay.value = res.day;
    if (overview.value) {
      overview.value = {
        ...overview.value,
        ai_circuit_open: res.circuit_open,
        ai_budget_used_usd: res.total_cost_usd,
        ai_budget_limit_usd: res.budget_limit_usd,
        ai_emergency_stop: res.emergency_stop ?? overview.value.ai_emergency_stop,
      };
    }
    showFeedback('success', `已解除 ${res.day} 的 AI 预算熔断开关，综述生成能力已恢复`);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '解除 AI 预算熔断失败'));
  } finally {
    resettingAiCircuit.value = false;
  }
}

async function handleToggleSource(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'toggle' };
  try {
    const updated = await patchAdminSource(source.source_id, { enabled: !source.enabled });
    sources.value = sources.value.map((item) =>
      item.source_id === updated.source_id ? updated : item,
    );
    showFeedback(
      'success',
      updated.enabled ? `已启用信源「${updated.name}」` : `已停用信源「${updated.name}」`,
    );
    void loadOverview();
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, `更新信源「${source.name}」状态失败`));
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
    showFeedback(
      'success',
      `已复位信源「${source.name}」熔断状态（指令 ID：${res.command_id}）`,
    );
    await Promise.allSettled([loadSources(), loadOverview()]);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, `复位信源「${source.name}」熔断失败`));
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

function normalizeConnectorType(raw: string): SourceConnectorType {
  if (raw === 'eastmoney_json' || raw === 'qstheory_html' || raw === 'rss') {
    return raw;
  }
  return 'rss';
}

function openCreateSourceModal(): void {
  sourceModalMode.value = 'create';
  sourceForm.source_id = '';
  sourceForm.name = '';
  sourceForm.region = 'domestic';
  sourceForm.connector_type = 'rss';
  sourceForm.base_url = '';
  sourceForm.default_channel_key =
    sourceChannelOptions.value[0]?.channel_key ?? 'general_hot';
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

async function handleSubmitSource(): Promise<void> {
  if (sourceModalSubmitting.value) return;
  sourceModalError.value = null;

  const sourceId = sourceForm.source_id.trim();
  const name = sourceForm.name.trim();
  const baseUrl = sourceForm.base_url.trim();
  const maxItems = Number(sourceForm.max_items_per_run);

  if (sourceModalMode.value === 'create' && !SOURCE_ID_PATTERN.test(sourceId)) {
    sourceModalError.value = '信源 ID 需以小写字母开头，仅含小写字母、数字、下划线或连字符（2–48 位）';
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
      showFeedback('success', `已新建信源「${created.name}」(${created.source_id})`);
      void loadOverview();
    } else {
      const updated = await patchAdminSource(sourceForm.source_id, {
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
      showFeedback('success', `已更新信源「${updated.name}」(${updated.source_id})`);
      void loadOverview();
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
      showFeedback('success', `「${source.name}」已跳过直连测试：${result.detail}`);
    } else if (result.ok) {
      showFeedback(
        'success',
        `「${source.name}」连通性正常（HTTP ${result.status_code ?? '—'} · ${result.latency_ms} ms · 预估 ${result.preview_count} 条）`,
      );
    } else {
      showFeedback(
        'error',
        `「${source.name}」测试未通过（${result.latency_ms} ms）：${result.detail}`,
      );
    }
  } catch (err) {
    showFeedback('error', mapSourceError(err, `测试信源「${source.name}」连通性失败`));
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
    showFeedback('success', `已删除信源配置「${target.name}」(${target.source_id})，已入库历史文章不受影响`);
    void loadOverview();
  } catch (err) {
    showFeedback('error', mapSourceError(err, `删除信源「${target.name}」失败`));
  } finally {
    deletingSource.value = false;
  }
}

async function handleSingleSourceCrawl(source: AdminSourceItem): Promise<void> {
  if (busySourceAction.value[source.source_id]) return;
  busySourceAction.value = { ...busySourceAction.value, [source.source_id]: 'crawl' };
  try {
    const res = await triggerAdminCrawl({ source_id: source.source_id });
    showFeedback(
      'success',
      `已派发单源「${source.name}」抓取指令（指令 ID：${res.command_id}）`,
    );
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, `触发「${source.name}」抓取失败`));
  } finally {
    const next = { ...busySourceAction.value };
    delete next[source.source_id];
    busySourceAction.value = next;
  }
}

function toggleSelectAllDlq(): void {
  const list = dlqData.value?.items ?? [];
  if (list.length === 0) return;
  if (allDlqSelected.value) {
    selectedDlqIds.value = [];
  } else {
    selectedDlqIds.value = list.map((item) => item.entry_id);
  }
}

function toggleDlqSelection(entryId: string): void {
  if (selectedDlqIds.value.includes(entryId)) {
    selectedDlqIds.value = selectedDlqIds.value.filter((id) => id !== entryId);
  } else {
    selectedDlqIds.value = [...selectedDlqIds.value, entryId];
  }
}

function toggleDlqPayload(entryId: string): void {
  expandedDlqIds.value = {
    ...expandedDlqIds.value,
    [entryId]: !expandedDlqIds.value[entryId],
  };
}

function formatDlqRawPayload(raw: string | null | undefined): string {
  const text = raw?.trim();
  if (!text) return '（该死信条目未附带原始载荷）';
  try {
    return JSON.stringify(JSON.parse(text), null, 2);
  } catch {
    return text;
  }
}

async function handleReplayDlq(item: AdminDlqItem): Promise<void> {
  if (dlqBusy.value) return;
  replayingEntryId.value = item.entry_id;
  try {
    const res = await replayAdminDlqEntry(item.entry_id);
    if (res.replayed) {
      showFeedback(
        'success',
        `已重放死信 ${res.entry_id} 至 ${res.origin_stream}${res.replayed_entry_id ? `（新消息 ID：${res.replayed_entry_id}）` : ''}`,
      );
    } else {
      showFeedback('error', `死信 ${res.entry_id} 未能完成重放`);
    }
    await Promise.allSettled([loadDlq(), loadOverview()]);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '重放死信条目失败'));
  } finally {
    replayingEntryId.value = null;
  }
}

async function handleBatchReplayDlq(): Promise<void> {
  if (dlqBusy.value || selectedDlqIds.value.length === 0) return;
  const targets = selectedDlqIds.value.slice(0, 50);
  batchReplayingDlq.value = true;
  try {
    const res = await batchReplayAdminDlq({ entry_ids: targets });
    if (res.failed === 0) {
      showFeedback('success', `已批量重放 ${res.succeeded} / ${res.requested} 条死信`);
    } else {
      const firstErr = res.errors[0] ? `（首个错误 ${res.errors[0].entry_id}：${res.errors[0].error}）` : '';
      showFeedback(
        'error',
        `批量重放完成：成功 ${res.succeeded} 条，失败 ${res.failed} 条${firstErr}`,
      );
    }
    selectedDlqIds.value = [];
    await Promise.allSettled([loadDlq(), loadOverview()]);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '批量重放死信失败'));
  } finally {
    batchReplayingDlq.value = false;
  }
}

function requestDeleteDlq(entryIds: string[]): void {
  if (dlqBusy.value || entryIds.length === 0) return;
  confirmDeleteDlqIds.value = entryIds.slice(0, 50);
}

async function executeConfirmedDlqDelete(): Promise<void> {
  const targets = confirmDeleteDlqIds.value;
  if (!targets || targets.length === 0 || dlqBusy.value) return;

  if (targets.length === 1) {
    const entryId = targets[0];
    deletingEntryId.value = entryId;
    try {
      const res = await deleteAdminDlqEntry(entryId);
      confirmDeleteDlqIds.value = null;
      selectedDlqIds.value = selectedDlqIds.value.filter((id) => id !== entryId);
      showFeedback(
        res.deleted ? 'success' : 'error',
        res.deleted ? `已删除死信条目 ${res.entry_id}` : `死信条目 ${res.entry_id} 未能删除`,
      );
      await Promise.allSettled([loadDlq(), loadOverview()]);
    } catch (err) {
      showFeedback('error', formatApiErrorMessage(err, '删除死信条目失败'));
    } finally {
      deletingEntryId.value = null;
    }
    return;
  }

  batchDeletingDlq.value = true;
  try {
    const res = await batchDeleteAdminDlq({ entry_ids: targets });
    confirmDeleteDlqIds.value = null;
    selectedDlqIds.value = [];
    showFeedback('success', `已批量删除 ${res.deleted} / ${res.requested} 条死信`);
    await Promise.allSettled([loadDlq(), loadOverview()]);
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '批量删除死信失败'));
  } finally {
    batchDeletingDlq.value = false;
  }
}

function handleGlobalKeydown(ev: KeyboardEvent): void {
  if (ev.key !== 'Escape') return;
  if (sourceModalOpen.value && !sourceModalSubmitting.value) {
    closeSourceModal();
  } else if (confirmDeleteSource.value && !deletingSource.value) {
    confirmDeleteSource.value = null;
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleGlobalKeydown);
  void Promise.allSettled([loadOverview(), loadSafetyStats()]);
});

onUnmounted(() => {
  window.removeEventListener('keydown', handleGlobalKeydown);
});
</script>

<template>
  <div class="mx-auto w-full min-w-0 max-w-[1040px] space-y-6">
    <!-- Top Header -->
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div class="min-w-0">
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          运维控制台
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          监测平台运行状态、内容合规管控、用户与审计治理、白名单信源健康度与死信队列
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <button
          type="button"
          :disabled="isRefreshing"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="refreshActive"
        >
          {{ isRefreshing ? '刷新中...' : '刷新数据' }}
        </button>

        <button
          type="button"
          :disabled="globalCrawling"
          class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-medium text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
          @click="handleGlobalCrawl"
        >
          {{ globalCrawling ? '派发中...' : '立即全量抓取' }}
        </button>
      </div>
    </header>

    <!-- Operation Feedback Banner -->
    <div
      v-if="feedback"
      role="status"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
        feedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span class="min-w-0 break-words">{{ feedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="feedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Top 6 Core Status Cards -->
    <div v-if="overviewLoading && !overview" class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-busy="true">
      <div v-for="idx in 6" :key="idx" class="ph-card h-28 animate-pulse rounded-xl p-5">
        <div class="h-3.5 w-20 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-4 h-7 w-16 rounded bg-[var(--ph-surface-subtle)]" />
      </div>
    </div>

    <section v-else-if="overviewError && !overview" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">{{ overviewError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadOverview"
      >
        重试
      </button>
    </section>

    <section v-else-if="overview" class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <article class="ph-card rounded-xl p-5">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">注册用户</p>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ overview.users_total }}
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">平台已注册账号总数</p>
      </article>

      <article class="ph-card rounded-xl p-5">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">活跃雷达</p>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ overview.active_radars_total }}
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">处于运行中的主题雷达规则</p>
      </article>

      <article class="ph-card rounded-xl p-5">
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">24h 投递</p>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ overview.deliveries_24h }}
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">近 24 小时雷达匹配投递次数</p>
      </article>

      <article class="ph-card rounded-xl p-5">
        <div class="flex items-center justify-between gap-2">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">已放行事件</p>
          <span class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]">
            已拦截 {{ overview.blocked_clusters_total }}
          </span>
        </div>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ overview.passed_events_total }}
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">通过合规门控的公开事件簇</p>
      </article>

      <article class="ph-card rounded-xl p-5">
        <div class="flex items-center justify-between gap-2">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">信源状态</p>
          <span
            :class="[
              'rounded-md px-2 py-0.5 text-[11px] font-medium',
              sourcesOpenCircuitTotal > 0
                ? 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
                : 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
            ]"
          >
            {{ sourcesOpenCircuitTotal > 0 ? `${sourcesOpenCircuitTotal} 源熔断` : '全部正常' }}
          </span>
        </div>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ sourcesEnabledTotal !== null ? sourcesEnabledTotal : '—' }}
          <span class="text-base font-normal text-[var(--ph-text-muted)]">
            启用 / {{ sourcesOpenCircuitTotal }} 熔断
          </span>
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">白名单采集信源与故障熔断计数</p>
      </article>

      <article class="ph-card rounded-xl p-5">
        <div class="flex items-center justify-between gap-2">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">死信与失败运行</p>
          <span
            :class="[
              'rounded-md px-2 py-0.5 text-[11px] font-medium',
              dlqCount > 0 || failedRuns24h > 0
                ? 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]'
                : 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
            ]"
          >
            {{ dlqCount > 0 || failedRuns24h > 0 ? '需关注' : '运行平稳' }}
          </span>
        </div>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ dlqCount }}
          <span class="text-base font-normal text-[var(--ph-text-muted)]">
            死信 / {{ failedRuns24h }} 失败
          </span>
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">Redis 死信队列与近 24h 异常运行数</p>
      </article>
    </section>

    <!-- Segmented Tabs -->
    <div class="flex flex-wrap items-center justify-between gap-3">
      <div
        role="tablist"
        aria-label="运维控制台功能模块"
        class="inline-flex max-w-full flex-wrap rounded-xl bg-[var(--ph-surface-recessed)] p-1"
      >
        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'overview'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'overview'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('overview')"
        >
          总览与安全
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'system'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'system'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('system')"
        >
          系统健康
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'billing'"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'billing'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('billing')"
        >
          <span>AI 计费与上限</span>
          <span
            v-if="aiEmergencyStop"
            class="rounded-full bg-[var(--ph-danger-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-danger)]"
          >
            急停
          </span>
          <span
            v-else-if="aiCircuitOpen"
            class="rounded-full bg-[var(--ph-warning-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
          >
            熔断
          </span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'moderation'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'moderation'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('moderation')"
        >
          内容管控
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'users'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'users'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('users')"
        >
          用户管理
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'audit'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'audit'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('audit')"
        >
          审计日志
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'sources'"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'sources'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('sources')"
        >
          <span>信源矩阵</span>
          <span
            v-if="sourcesOpenCircuitTotal > 0"
            class="ph-tabular rounded-full bg-[var(--ph-warning-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
          >
            {{ sourcesOpenCircuitTotal }}
          </span>
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'channels'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'channels'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('channels')"
        >
          频道管理
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'runs'"
          :class="[
            'rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'runs'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('runs')"
        >
          流水线审计
        </button>

        <button
          type="button"
          role="tab"
          :aria-selected="activeTab === 'dlq'"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === 'dlq'
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="switchTab('dlq')"
        >
          <span>死信队列</span>
          <span
            v-if="dlqCount > 0"
            class="ph-tabular rounded-full bg-[var(--ph-danger-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-danger)]"
          >
            {{ dlqCount }}
          </span>
        </button>
      </div>
    </div>

    <!-- Tab 1: Overview & Safety -->
    <section v-if="activeTab === 'overview'" role="tabpanel" class="space-y-4">
      <!-- AI Daily Budget Card -->
      <article class="ph-card rounded-xl p-5">
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0">
            <div class="flex flex-wrap items-center gap-2.5">
              <h2 class="text-sm font-semibold text-[var(--ph-text)]">AI 今日预算</h2>
              <span
                :class="[
                  'rounded-md px-2 py-0.5 text-[11px] font-medium',
                  aiEmergencyStop
                    ? 'bg-rose-50 text-rose-700 dark:bg-rose-950/60 dark:text-rose-300'
                    : aiCircuitOpen
                      ? 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
                      : 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
                ]"
              >
                {{
                  aiEmergencyStop
                    ? '手动急停中'
                    : aiCircuitOpen
                      ? '已触发熔断'
                      : '额度正常'
                }}
              </span>
            </div>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              {{ aiBudgetDay ? `统计日期：${aiBudgetDay} · ` : '' }}当日大模型调用累计消耗与自动预算保护开关
            </p>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <button
              v-if="aiCircuitOpen && !aiEmergencyStop"
              type="button"
              :disabled="resettingAiCircuit"
              class="rounded-xl border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
              @click="handleResetAiBudgetCircuit"
            >
              {{ resettingAiCircuit ? '解除中...' : '解除当日熔断' }}
            </button>

            <button
              type="button"
              class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
              @click="switchTab('billing')"
            >
              管理计费与上限 →
            </button>
          </div>
        </div>

        <div class="mt-4 grid gap-4 sm:grid-cols-2">
          <div class="min-w-0">
            <div class="flex flex-wrap items-baseline justify-between gap-2">
              <p class="ph-tabular text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
                {{ formatUsd(aiBudgetUsed) }}
                <span class="text-sm font-normal text-[var(--ph-text-muted)]">
                  / {{ formatUsd(aiBudgetLimit) }}
                </span>
              </p>
              <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
                费用 {{ aiBudgetPercent }}%
              </span>
            </div>

            <div class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]">
              <div
                :class="[
                  'h-full rounded-full transition-all',
                  aiEmergencyStop || aiCircuitOpen ? 'bg-[var(--ph-danger)]' : 'bg-[var(--ph-accent)]',
                ]"
                :style="{ width: `${aiBudgetPercent}%` }"
              />
            </div>
          </div>

          <div class="min-w-0">
            <div class="flex flex-wrap items-baseline justify-between gap-2">
              <p class="ph-tabular text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
                {{ formatTokens(aiTokensUsed) }}
                <span class="text-sm font-normal text-[var(--ph-text-muted)]">
                  / {{ formatTokens(aiTokenLimit) }} Tokens
                </span>
              </p>
              <span class="ph-tabular text-xs font-medium text-[var(--ph-text-secondary)]">
                Token {{ aiTokenPercent }}%
              </span>
            </div>

            <div class="mt-2.5 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]">
              <div
                :class="[
                  'h-full rounded-full transition-all',
                  aiEmergencyStop || aiCircuitOpen ? 'bg-[var(--ph-danger)]' : 'bg-[var(--ph-accent)]',
                ]"
                :style="{ width: `${aiTokenPercent}%` }"
              />
            </div>
          </div>
        </div>
      </article>

      <!-- 7-Day Desensitized Safety Gate Stats Card -->
      <article class="ph-card rounded-xl p-5">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div>
            <h2 class="text-sm font-semibold text-[var(--ph-text)]">近 7 天安全门控统计</h2>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              Stage-1 合规门控拦截分布与逐日趋势
            </p>
          </div>
          <button
            type="button"
            :disabled="safetyLoading"
            class="rounded-lg border border-[var(--ph-border)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="loadSafetyStats"
          >
            {{ safetyLoading ? '加载中...' : '刷新统计' }}
          </button>
        </div>

        <div v-if="safetyLoading && !safetyStats" class="mt-4 space-y-3" aria-busy="true">
          <div class="grid gap-3 sm:grid-cols-3">
            <div v-for="idx in 3" :key="idx" class="h-16 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
          </div>
          <div class="h-28 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
        </div>

        <div v-else-if="safetyError && !safetyStats" class="mt-4 rounded-lg border border-[var(--ph-border)] p-6 text-center">
          <p class="text-xs text-[var(--ph-text-secondary)]">{{ safetyError }}</p>
          <button
            type="button"
            class="mt-3 rounded-lg border border-[var(--ph-border-strong)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
            @click="loadSafetyStats"
          >
            重试
          </button>
        </div>

        <div v-else-if="safetyStats" class="mt-4 space-y-5">
          <!-- 3 Summary Counters -->
          <div class="grid gap-3 sm:grid-cols-3">
            <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
              <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">已放行</p>
              <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-success)]">
                {{ safetyStats.total_passed }}
              </p>
            </div>
            <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
              <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">已拦截</p>
              <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-danger)]">
                {{ safetyStats.total_blocked }}
              </p>
            </div>
            <div class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
              <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">待审核</p>
              <p class="ph-tabular mt-1 text-xl font-semibold text-[var(--ph-text)]">
                {{ safetyStats.total_pending }}
              </p>
            </div>
          </div>

          <div class="grid gap-5 lg:grid-cols-2">
            <!-- Reason Distribution Bars -->
            <div class="min-w-0 space-y-3">
              <h3 class="text-xs font-medium text-[var(--ph-text-secondary)]">拦截原因分布</h3>
              <div
                v-if="sortedSafetyReasons.length === 0"
                class="rounded-lg border border-dashed border-[var(--ph-border)] px-4 py-6 text-center text-xs text-[var(--ph-text-muted)]"
              >
                近 {{ safetyStats.days }} 天暂无拦截记录
              </div>
              <ul v-else class="space-y-2.5">
                <li v-for="item in sortedSafetyReasons" :key="item.reason" class="space-y-1">
                  <div class="flex items-center justify-between gap-2 text-xs">
                    <span class="truncate text-[var(--ph-text)]" :title="item.reason">
                      {{ resolveSafetyReasonLabel(item.reason) }}
                    </span>
                    <span class="ph-tabular shrink-0 text-[var(--ph-text-secondary)]">
                      {{ item.count }}
                      <span v-if="safetyReasonTotal > 0" class="text-[var(--ph-text-muted)]">
                        ({{ Math.round((item.count / safetyReasonTotal) * 100) }}%)
                      </span>
                    </span>
                  </div>
                  <div class="h-1.5 w-full overflow-hidden rounded-full bg-[var(--ph-surface-subtle)]">
                    <div
                      class="h-full rounded-full bg-[var(--ph-accent)] transition-all"
                      :style="{
                        width: safetyReasonMax > 0 ? `${Math.max(4, Math.round((item.count / safetyReasonMax) * 100))}%` : '0%',
                      }"
                    />
                  </div>
                </li>
              </ul>
            </div>

            <!-- Daily Series Table -->
            <div class="min-w-0 space-y-3">
              <h3 class="text-xs font-medium text-[var(--ph-text-secondary)]">按日趋势简表</h3>
              <div
                v-if="safetyStats.daily_series.length === 0"
                class="rounded-lg border border-dashed border-[var(--ph-border)] px-4 py-6 text-center text-xs text-[var(--ph-text-muted)]"
              >
                暂无逐日汇总数据
              </div>
              <div v-else class="min-w-0 overflow-x-auto rounded-lg border border-[var(--ph-border)]">
                <table class="w-full border-collapse text-left text-xs">
                  <thead>
                    <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]">
                      <th class="px-3 py-2">日期</th>
                      <th class="px-3 py-2 text-right">放行</th>
                      <th class="px-3 py-2 text-right">拦截</th>
                      <th class="px-3 py-2 text-right">拦截占比</th>
                    </tr>
                  </thead>
                  <tbody class="divide-y divide-[var(--ph-border)]">
                    <tr v-for="row in safetyStats.daily_series" :key="row.day">
                      <td class="ph-tabular px-3 py-2 text-[var(--ph-text)]">{{ row.day }}</td>
                      <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-success)]">{{ row.passed }}</td>
                      <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-danger)]">{{ row.blocked }}</td>
                      <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text-muted)]">
                        {{
                          row.passed + row.blocked > 0
                            ? `${Math.round((row.blocked / (row.passed + row.blocked)) * 100)}%`
                            : '0%'
                        }}
                      </td>
                    </tr>
                  </tbody>
                </table>
              </div>
            </div>
          </div>

          <p class="border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]">
            仅汇总脱敏计数，不展示被拦截原文
          </p>
        </div>
      </article>
    </section>

    <!-- Tab: System Health & Ops Suite -->
    <section v-else-if="activeTab === 'system'" role="tabpanel" class="min-w-0">
      <AdminSystemHealthPanel ref="systemHealthPanelRef" />
    </section>

    <!-- Tab 2: AI Billing & Caps -->
    <section v-else-if="activeTab === 'billing'" role="tabpanel" class="min-w-0">
      <AdminAiBillingPanel ref="billingPanelRef" @updated="loadOverview" />
    </section>

    <!-- Tab: Content Moderation -->
    <section v-else-if="activeTab === 'moderation'" role="tabpanel" class="min-w-0">
      <AdminModerationPanel ref="moderationPanelRef" @updated="loadOverview" />
    </section>

    <!-- Tab: Users Governance -->
    <section v-else-if="activeTab === 'users'" role="tabpanel" class="min-w-0">
      <AdminUsersPanel ref="usersPanelRef" @updated="loadOverview" />
    </section>

    <!-- Tab: Admin Audit Logs -->
    <section v-else-if="activeTab === 'audit'" role="tabpanel" class="min-w-0">
      <AdminAuditLogPanel ref="auditPanelRef" />
    </section>

    <!-- Tab 3: Sources Matrix -->
    <section v-else-if="activeTab === 'sources'" role="tabpanel" class="space-y-4">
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

      <div v-if="sourcesLoading && !sourcesLoaded" class="ph-card space-y-2 rounded-xl p-5" aria-busy="true">
        <div v-for="idx in 6" :key="idx" class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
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
              <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]">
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
                    <span v-else>
                      异常 {{ sourceTestResults[source.source_id].latency_ms }}ms
                    </span>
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
                      {{ busySourceAction[source.source_id] === 'toggle' ? '处理中' : source.enabled ? '停用' : '启用' }}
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
    </section>

    <!-- Tab: Channels CRUD -->
    <section v-else-if="activeTab === 'channels'" role="tabpanel" class="min-w-0">
      <AdminChannelsPanel ref="channelsPanelRef" @updated="handleAdminChannelsUpdated" />
    </section>

    <!-- Tab 3: Pipeline Runs Audit -->
    <section v-else-if="activeTab === 'runs'" role="tabpanel" class="space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <p class="text-xs text-[var(--ph-text-secondary)]">
          展示最近 20 轮采集与综述流水线运行记录，点击行可展开信源执行明细
        </p>
        <button
          type="button"
          :disabled="runsLoading"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadPipelineRuns"
        >
          {{ runsLoading ? '刷新中...' : '刷新记录' }}
        </button>
      </div>

      <div v-if="runsLoading && !runsLoaded" class="ph-card space-y-2 rounded-xl p-5" aria-busy="true">
        <div v-for="idx in 6" :key="idx" class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>

      <div v-else-if="runsError && !runsLoaded" class="ph-card rounded-xl p-8 text-center">
        <p class="text-sm text-[var(--ph-text)]">{{ runsError }}</p>
        <button
          type="button"
          class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadPipelineRuns"
        >
          重试
        </button>
      </div>

      <div v-else-if="pipelineRuns.length === 0" class="ph-card rounded-xl p-8 text-center">
        <p class="text-sm font-medium text-[var(--ph-text)]">暂无流水线运行记录</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">可点击右上角「立即全量抓取」发起一次采集运行</p>
      </div>

      <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[760px] border-collapse text-left text-xs">
            <thead>
              <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]">
                <th class="px-4 py-3">运行 ID</th>
                <th class="px-3 py-3">触发方式</th>
                <th class="px-3 py-3">状态</th>
                <th class="px-3 py-3 text-right">拉取 / 新增</th>
                <th class="px-3 py-3 text-right">Stage-1 通过 / 拦截</th>
                <th class="px-3 py-3 text-right">Stage-2 综述</th>
                <th class="px-3 py-3 text-right">耗时</th>
                <th class="px-4 py-3 text-right">开始时间</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <template v-for="run in pipelineRuns" :key="run.run_id">
                <tr
                  class="cursor-pointer transition-colors hover:bg-[var(--ph-surface-subtle)]/60"
                  @click="toggleRunExpand(run.run_id)"
                >
                  <td class="px-4 py-3">
                    <div class="flex items-center gap-2">
                      <span class="text-[10px] text-[var(--ph-text-muted)]" aria-hidden="true">
                        {{ expandedRunId === run.run_id ? '▼' : '▶' }}
                      </span>
                      <span class="ph-tabular font-medium text-[var(--ph-text)]">{{ run.run_id }}</span>
                    </div>
                  </td>
                  <td class="px-3 py-3 text-[var(--ph-text-secondary)]">
                    {{ resolveTriggerLabel(run.trigger) }}
                  </td>
                  <td class="px-3 py-3">
                    <span
                      :class="[
                        'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                        resolveRunStatusMeta(run.status).badgeClass,
                      ]"
                    >
                      {{ resolveRunStatusMeta(run.status).label }}
                    </span>
                  </td>
                  <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text)]">
                    {{ run.articles_fetched }} / {{ run.articles_new }}
                  </td>
                  <td class="ph-tabular px-3 py-3 text-right">
                    <span class="text-[var(--ph-success)]">{{ run.stage1_passed }}</span>
                    <span class="text-[var(--ph-text-muted)]"> / </span>
                    <span :class="run.stage1_blocked > 0 ? 'text-[var(--ph-danger)]' : 'text-[var(--ph-text-muted)]'">
                      {{ run.stage1_blocked }}
                    </span>
                  </td>
                  <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text)]">
                    {{ run.stage2_ready }}
                  </td>
                  <td class="ph-tabular px-3 py-3 text-right whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatRunDuration(run) }}
                  </td>
                  <td class="ph-tabular px-4 py-3 text-right whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatDateTime(run.started_at) }}
                  </td>
                </tr>

                <tr v-if="expandedRunId === run.run_id" class="bg-[var(--ph-bg)]">
                  <td colspan="8" class="px-5 py-4">
                    <div class="space-y-3">
                      <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
                        <div class="flex flex-wrap items-center gap-3 text-[var(--ph-text-muted)]">
                          <span v-if="run.trace_id">Trace: {{ run.trace_id }}</span>
                          <span>更新事件簇：{{ run.clusters_updated }}</span>
                          <span v-if="run.error_summary" class="text-[var(--ph-danger)]">
                            错误摘要：{{ run.error_summary }}
                          </span>
                        </div>

                        <button
                          v-if="(run.sources_stats?.length ?? 0) > 0 && getAbnormalCount(run) > 0"
                          type="button"
                          class="rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
                          @click.stop="toggleRunSourcesScope(run.run_id)"
                        >
                          {{
                            showAllRunSources[run.run_id]
                              ? `仅看异常源 (${getAbnormalCount(run)})`
                              : `查看全部信源 (${run.sources_stats?.length ?? 0})`
                          }}
                        </button>
                      </div>

                      <div
                        v-if="!run.sources_stats || run.sources_stats.length === 0"
                        class="rounded-lg border border-dashed border-[var(--ph-border)] px-3 py-4 text-center text-xs text-[var(--ph-text-muted)]"
                      >
                        本轮运行未记录单源统计明细
                      </div>

                      <div v-else class="overflow-x-auto rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)]">
                        <table class="w-full border-collapse text-left text-[11px]">
                          <thead>
                            <tr class="border-b border-[var(--ph-border)] text-[var(--ph-text-muted)]">
                              <th class="px-3 py-2">信源 ID</th>
                              <th class="px-3 py-2">状态</th>
                              <th class="px-3 py-2 text-right">拉取</th>
                              <th class="px-3 py-2 text-right">新增</th>
                              <th class="px-3 py-2 text-right">耗时</th>
                              <th class="px-3 py-2">说明</th>
                            </tr>
                          </thead>
                          <tbody class="divide-y divide-[var(--ph-border)]">
                            <tr v-for="stat in getVisibleRunSources(run)" :key="stat.source_id">
                              <td class="px-3 py-2 font-medium text-[var(--ph-text)]">{{ stat.source_id }}</td>
                              <td class="px-3 py-2">
                                <span
                                  :class="
                                    isSourceStatAbnormal(stat)
                                      ? 'font-medium text-[var(--ph-danger)]'
                                      : 'text-[var(--ph-success)]'
                                  "
                                >
                                  {{ stat.status }}
                                </span>
                              </td>
                              <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text)]">{{ stat.fetched }}</td>
                              <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text)]">{{ stat.inserted }}</td>
                              <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text-muted)]">
                                {{ formatDurationMs(stat.duration_ms) }}
                              </td>
                              <td class="max-w-[260px] truncate px-3 py-2 text-[var(--ph-danger)]" :title="stat.error ?? ''">
                                {{ stat.error || '—' }}
                              </td>
                            </tr>
                          </tbody>
                        </table>
                      </div>
                    </div>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </div>
    </section>

    <!-- Tab 4: DLQ -->
    <section v-else-if="activeTab === 'dlq'" role="tabpanel" class="space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex flex-wrap items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
          <span>Redis 死信队列（<code class="text-[var(--ph-text)]">pulse:dlq</code>）</span>
          <span class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text)]">
            当前滞留 {{ dlqData?.total_count ?? dlqCount }} 条
          </span>
          <span
            v-if="selectedDlqIds.length > 0"
            class="ph-tabular rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
          >
            已选 {{ selectedDlqIds.length }} 条
          </span>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <button
            v-if="dlqData && dlqData.items.length > 0"
            type="button"
            :disabled="dlqBusy || selectedDlqIds.length === 0"
            class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-accent-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:cursor-not-allowed disabled:opacity-45"
            @click="handleBatchReplayDlq"
          >
            {{ batchReplayingDlq ? '批量重放中...' : `批量重放${selectedDlqIds.length > 0 ? ` (${selectedDlqIds.length})` : ''}` }}
          </button>

          <button
            v-if="dlqData && dlqData.items.length > 0"
            type="button"
            :disabled="dlqBusy || selectedDlqIds.length === 0"
            class="rounded-lg border border-[var(--ph-danger)]/45 bg-[var(--ph-danger-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:cursor-not-allowed disabled:opacity-45"
            @click="requestDeleteDlq(selectedDlqIds)"
          >
            {{ batchDeletingDlq ? '批量删除中...' : `批量删除${selectedDlqIds.length > 0 ? ` (${selectedDlqIds.length})` : ''}` }}
          </button>

          <button
            type="button"
            :disabled="dlqLoading"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="loadDlq"
          >
            {{ dlqLoading ? '刷新中...' : '刷新队列' }}
          </button>
        </div>
      </div>

      <!-- Non-empty DLQ Refresh Error -->
      <div
        v-if="dlqError && dlqLoaded"
        role="alert"
        class="flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-2.5 text-xs text-[var(--ph-danger)]"
      >
        <span class="min-w-0 break-words">{{ dlqError }}</span>
        <button
          type="button"
          class="shrink-0 font-medium underline hover:opacity-80"
          @click="loadDlq"
        >
          重试
        </button>
      </div>

      <!-- Inline Delete Confirmation Banner -->
      <div
        v-if="confirmDeleteDlqIds && confirmDeleteDlqIds.length > 0"
        role="region"
        aria-label="确认删除死信条目"
        class="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
      >
        <p class="min-w-0 leading-relaxed">
          确认从 <code class="font-mono font-semibold">pulse:dlq</code> 永久删除
          <strong v-if="confirmDeleteDlqIds.length === 1" class="font-mono">
            {{ confirmDeleteDlqIds[0] }}
          </strong>
          <strong v-else>{{ confirmDeleteDlqIds.length }} 条选中死信</strong>
          吗？删除后将写入审计日志且无法恢复。
        </p>
        <div class="flex shrink-0 items-center gap-2">
          <button
            type="button"
            :disabled="dlqBusy"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="confirmDeleteDlqIds = null"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="dlqBusy"
            class="rounded-lg bg-[var(--ph-danger)] px-3 py-1 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-55"
            @click="executeConfirmedDlqDelete"
          >
            {{ deletingEntryId || batchDeletingDlq ? '正在删除...' : '确认删除' }}
          </button>
        </div>
      </div>

      <div v-if="dlqLoading && !dlqLoaded" class="ph-card space-y-2 rounded-xl p-5" aria-busy="true">
        <div v-for="idx in 4" :key="idx" class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]" />
      </div>

      <div v-else-if="dlqError && !dlqLoaded" class="ph-card rounded-xl p-8 text-center">
        <p class="text-sm text-[var(--ph-text)]">{{ dlqError }}</p>
        <button
          type="button"
          class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadDlq"
        >
          重试
        </button>
      </div>

      <div v-else-if="!dlqData || dlqData.items.length === 0" class="ph-card rounded-xl p-10 text-center">
        <p class="text-sm font-medium text-[var(--ph-text)]">当前无积压死信</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          当异步任务超出最大重试次数时将自动进入死信队列，可在此查看载荷、重放或清理
        </p>
      </div>

      <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[820px] border-collapse text-left text-xs">
            <thead>
              <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]">
                <th class="w-10 px-4 py-3">
                  <input
                    type="checkbox"
                    aria-label="全选当前死信条目"
                    :checked="allDlqSelected"
                    class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
                    @change="toggleSelectAllDlq"
                  />
                </th>
                <th class="px-3 py-3">原业务流</th>
                <th class="px-3 py-3">条目 / Trace</th>
                <th class="px-3 py-3 text-right">重试次数</th>
                <th class="px-3 py-3">错误原因</th>
                <th class="px-3 py-3 whitespace-nowrap">发生时间</th>
                <th class="px-4 py-3 text-right">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <template v-for="item in dlqData.items" :key="item.entry_id">
                <tr class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50">
                  <td class="px-4 py-3">
                    <input
                      type="checkbox"
                      :aria-label="`选择死信 ${item.entry_id}`"
                      :checked="selectedDlqIds.includes(item.entry_id)"
                      class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
                      @change="toggleDlqSelection(item.entry_id)"
                    />
                  </td>
                  <td class="px-3 py-3 font-medium text-[var(--ph-text)]">
                    <code>{{ item.origin_stream }}</code>
                  </td>
                  <td class="px-3 py-3">
                    <div class="ph-tabular text-[var(--ph-text-secondary)]">{{ item.entry_id }}</div>
                    <div v-if="item.trace_id" class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
                      {{ item.trace_id }}
                    </div>
                  </td>
                  <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text)]">
                    {{ item.attempts }}
                  </td>
                  <td class="max-w-[240px] px-3 py-3">
                    <span class="block truncate text-[var(--ph-danger)]" :title="item.error">
                      {{ item.error }}
                    </span>
                  </td>
                  <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatDateTime(item.occurred_at) }}
                  </td>
                  <td class="px-4 py-3">
                    <div class="flex items-center justify-end gap-1.5 whitespace-nowrap">
                      <button
                        type="button"
                        class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
                        @click="toggleDlqPayload(item.entry_id)"
                      >
                        {{ expandedDlqIds[item.entry_id] ? '收起载荷' : '查看载荷' }}
                      </button>

                      <button
                        type="button"
                        :disabled="dlqBusy"
                        class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-accent-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-50"
                        @click="handleReplayDlq(item)"
                      >
                        {{ replayingEntryId === item.entry_id ? '重放中...' : '重放' }}
                      </button>

                      <button
                        type="button"
                        :disabled="dlqBusy"
                        class="rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
                        @click="requestDeleteDlq([item.entry_id])"
                      >
                        {{ deletingEntryId === item.entry_id ? '删除中...' : '删除' }}
                      </button>
                    </div>
                  </td>
                </tr>

                <tr v-if="expandedDlqIds[item.entry_id]" class="bg-[var(--ph-bg)]">
                  <td colspan="7" class="px-5 py-3.5">
                    <div class="mb-2 flex flex-wrap items-center gap-3 font-mono text-[11px] text-[var(--ph-text-muted)]">
                      <span>entry_id: {{ item.entry_id }}</span>
                      <span v-if="item.origin_entry_id">origin_entry_id: {{ item.origin_entry_id }}</span>
                      <span v-if="item.trace_id">trace_id: {{ item.trace_id }}</span>
                    </div>
                    <p class="mb-1.5 text-[11px] font-medium text-[var(--ph-text-muted)]">
                      脱敏原始载荷 (raw_payload)
                    </p>
                    <pre class="max-h-64 overflow-auto rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] p-3 font-mono text-[11px] leading-relaxed whitespace-pre-wrap break-all text-[var(--ph-text-secondary)]">{{ formatDlqRawPayload(item.raw_payload) }}</pre>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </div>
    </section>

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
              {{ sourceModalMode === 'create' ? '采集地址须通过严格 SSRF 校验，仅支持公开 http/https URL' : `修改信源 ${sourceForm.source_id} 的抓取参数` }}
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
              <label for="admin-source-id" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="admin-source-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
            <label for="admin-source-url" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="admin-source-region" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="admin-source-connector" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="admin-source-channel" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              <label for="admin-source-max" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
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
              {{ sourceModalSubmitting ? '保存中...' : sourceModalMode === 'create' ? '确认新建' : '保存修改' }}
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
          （<code class="font-mono">{{ confirmDeleteSource.source_id }}</code>）。已入库的历史报道与事件不受影响，后续不再调度抓取。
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
