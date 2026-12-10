<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import AdminAiBillingPanel from '@/components/admin/AdminAiBillingPanel.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  fetchAdminDlq,
  fetchAdminOverview,
  fetchAdminPipelineRuns,
  fetchAdminSafetyStats,
  fetchAdminSources,
  patchAdminSource,
  replayAdminDlqEntry,
  resetAdminAiBudgetCircuit,
  resetAdminSourceCircuit,
  triggerAdminCrawl,
} from '@/services/admin';
import type {
  AdminDlqItem,
  AdminDlqListPayload,
  AdminPipelineRunItem,
  AdminSafetyStatsPayload,
  AdminSourceItem,
  AdminSourceRunStat,
} from '@/types/admin';
import type { AdminOverviewPayload } from '@/types/auth';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

type AdminTab = 'overview' | 'billing' | 'sources' | 'runs' | 'dlq';
type SourceFilter = 'all' | 'domestic' | 'overseas' | 'abnormal';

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
const billingPanelRef = ref<InstanceType<typeof AdminAiBillingPanel> | null>(null);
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
const sourcesLoaded = ref(false);
const sourcesLoading = ref(false);
const sourcesError = ref<string | null>(null);
const sourceFilter = ref<SourceFilter>('all');
const busySourceAction = ref<Record<string, string>>({});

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

async function loadSources(): Promise<void> {
  sourcesLoading.value = true;
  sourcesError.value = null;
  try {
    sources.value = await fetchAdminSources();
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
  } else if (activeTab.value === 'billing') {
    if (billingPanelRef.value) {
      tasks.push(billingPanelRef.value.reload());
    }
  } else if (activeTab.value === 'sources') {
    tasks.push(loadSources());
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
      `全量抓取指令已受理（指令 ID：${res.command_id}），后台 Worker 将按队列顺序执行`,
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

async function handleReplayDlq(item: AdminDlqItem): Promise<void> {
  if (replayingEntryId.value) return;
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

onMounted(() => {
  void Promise.allSettled([loadOverview(), loadSafetyStats()]);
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
          监测平台运行状态、白名单信源健康度、安全门控统计与死信队列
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

    <!-- 5 Segmented Tabs -->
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

    <!-- Tab 2: AI Billing & Caps -->
    <section v-else-if="activeTab === 'billing'" role="tabpanel" class="min-w-0">
      <AdminAiBillingPanel ref="billingPanelRef" @updated="loadOverview" />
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

        <button
          type="button"
          :disabled="sourcesLoading"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadSources"
        >
          {{ sourcesLoading ? '刷新中...' : '刷新信源' }}
        </button>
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
                <td class="px-4 py-3">
                  <div class="font-medium text-[var(--ph-text)]">{{ source.name }}</div>
                  <div class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
                    {{ source.source_id }} · {{ source.connector_type }}
                    <span v-if="source.use_proxy"> · 代理</span>
                  </div>
                </td>
                <td class="px-3 py-3 text-[var(--ph-text-secondary)]">
                  {{ resolveChannelLabel(source.default_channel_key) }}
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
                      :disabled="Boolean(busySourceAction[source.source_id]) || !source.enabled"
                      class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-40"
                      @click="handleSingleSourceCrawl(source)"
                    >
                      {{ busySourceAction[source.source_id] === 'crawl' ? '派发中' : '单源抓取' }}
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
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
        <div class="flex items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
          <span>Redis 死信队列（<code class="text-[var(--ph-text)]">pulse:dlq</code>）</span>
          <span class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text)]">
            当前滞留 {{ dlqData?.total_count ?? dlqCount }} 条
          </span>
        </div>

        <button
          type="button"
          :disabled="dlqLoading"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
          @click="loadDlq"
        >
          {{ dlqLoading ? '刷新中...' : '刷新队列' }}
        </button>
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
          当异步任务超出最大重试次数时将自动进入死信队列，可在此安全重放回原业务流
        </p>
      </div>

      <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[720px] border-collapse text-left text-xs">
            <thead>
              <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]">
                <th class="px-4 py-3">原业务流</th>
                <th class="px-3 py-3">条目 / Trace</th>
                <th class="px-3 py-3 text-right">重试次数</th>
                <th class="px-3 py-3">错误原因</th>
                <th class="px-3 py-3 whitespace-nowrap">发生时间</th>
                <th class="px-4 py-3 text-right">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr v-for="item in dlqData.items" :key="item.entry_id">
                <td class="px-4 py-3 font-medium text-[var(--ph-text)]">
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
                <td class="max-w-[260px] px-3 py-3">
                  <span class="block truncate text-[var(--ph-danger)]" :title="item.error">
                    {{ item.error }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.occurred_at) }}
                </td>
                <td class="px-4 py-3 text-right">
                  <button
                    type="button"
                    :disabled="Boolean(replayingEntryId)"
                    class="rounded-lg border border-[var(--ph-accent)]/50 bg-[var(--ph-accent-soft)] px-3 py-1 text-[11px] font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-50"
                    @click="handleReplayDlq(item)"
                  >
                    {{ replayingEntryId === item.entry_id ? '重放中...' : '重放' }}
                  </button>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </section>
  </div>
</template>
