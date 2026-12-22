<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import AdminAiBillingPanel from '@/components/admin/AdminAiBillingPanel.vue';
import AdminAuditLogPanel from '@/components/admin/AdminAuditLogPanel.vue';
import AdminChannelsPanel from '@/components/admin/AdminChannelsPanel.vue';
import AdminDlqPanel from '@/components/admin/AdminDlqPanel.vue';
import AdminModerationPanel from '@/components/admin/AdminModerationPanel.vue';
import AdminOverviewPanel from '@/components/admin/AdminOverviewPanel.vue';
import AdminPipelineRunsPanel from '@/components/admin/AdminPipelineRunsPanel.vue';
import AdminSourcesPanel from '@/components/admin/AdminSourcesPanel.vue';
import AdminSystemHealthPanel from '@/components/admin/AdminSystemHealthPanel.vue';
import AdminUsersPanel from '@/components/admin/AdminUsersPanel.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminOverview, triggerAdminCrawl } from '@/services/admin';
import { useChannelsStore } from '@/stores/channels';
import type { AdminChannelItem, AdminOverviewPayload } from '@/types/admin';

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

const channelsStore = useChannelsStore();

const overview = ref<AdminOverviewPayload | null>(null);
const overviewLoading = ref(true);
const overviewError = ref<string | null>(null);
const adminChannels = ref<AdminChannelItem[]>([]);

const activeTab = ref<AdminTab>('overview');
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const globalCrawling = ref(false);

const overviewPanelRef = ref<InstanceType<typeof AdminOverviewPanel> | null>(null);
const systemHealthPanelRef = ref<InstanceType<typeof AdminSystemHealthPanel> | null>(null);
const billingPanelRef = ref<InstanceType<typeof AdminAiBillingPanel> | null>(null);
const moderationPanelRef = ref<InstanceType<typeof AdminModerationPanel> | null>(null);
const usersPanelRef = ref<InstanceType<typeof AdminUsersPanel> | null>(null);
const auditPanelRef = ref<InstanceType<typeof AdminAuditLogPanel> | null>(null);
const sourcesPanelRef = ref<InstanceType<typeof AdminSourcesPanel> | null>(null);
const channelsPanelRef = ref<InstanceType<typeof AdminChannelsPanel> | null>(null);
const runsPanelRef = ref<InstanceType<typeof AdminPipelineRunsPanel> | null>(null);
const dlqPanelRef = ref<InstanceType<typeof AdminDlqPanel> | null>(null);

const aiCircuitOpen = computed(() => Boolean(overview.value?.ai_circuit_open));
const aiEmergencyStop = computed(() => Boolean(overview.value?.ai_emergency_stop));
const sourcesEnabledTotal = computed(() => overview.value?.sources_enabled_total ?? null);
const sourcesOpenCircuitTotal = computed(() => overview.value?.sources_open_circuit_total ?? 0);
const dlqCount = computed(() => overview.value?.dlq_count ?? 0);
const failedRuns24h = computed(() => overview.value?.recent_runs_failed_24h ?? 0);

function showFeedback(payload: { type: 'success' | 'error'; text: string }): void {
  feedback.value = payload;
}

function handleOverviewPatch(patch: Partial<AdminOverviewPayload>): void {
  if (overview.value) {
    overview.value = { ...overview.value, ...patch };
  }
}

function handleAdminChannelsUpdated(nextChannels: AdminChannelItem[]): void {
  adminChannels.value = nextChannels;
  channelsStore.syncFromAdmin(nextChannels);
}

function handleDlqCountUpdated(count: number): void {
  if (overview.value) {
    overview.value = { ...overview.value, dlq_count: count };
  }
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

async function refreshActive(): Promise<void> {
  const tasks: Promise<void>[] = [loadOverview()];
  const refMap: Record<AdminTab, { reload: () => Promise<void> } | null> = {
    overview: overviewPanelRef.value,
    system: systemHealthPanelRef.value,
    billing: billingPanelRef.value,
    moderation: moderationPanelRef.value,
    users: usersPanelRef.value,
    audit: auditPanelRef.value,
    sources: sourcesPanelRef.value,
    channels: channelsPanelRef.value,
    runs: runsPanelRef.value,
    dlq: dlqPanelRef.value,
  };
  const panel = refMap[activeTab.value];
  if (panel) {
    tasks.push(panel.reload());
  }
  await Promise.allSettled(tasks);
}

async function handleGlobalCrawl(): Promise<void> {
  if (globalCrawling.value) return;
  globalCrawling.value = true;
  try {
    const res = await triggerAdminCrawl();
    showFeedback({
      type: 'success',
      text: `全量抓取指令已受理（指令 ID：${res.command_id}），后台采集服务将按队列顺序执行`,
    });
  } catch (err) {
    showFeedback({
      type: 'error',
      text: formatApiErrorMessage(err, '派发全量抓取指令失败'),
    });
  } finally {
    globalCrawling.value = false;
  }
}

const tabs: ReadonlyArray<{ key: AdminTab; label: string }> = [
  { key: 'overview', label: '总览与安全' },
  { key: 'system', label: '系统健康' },
  { key: 'billing', label: 'AI 计费与上限' },
  { key: 'moderation', label: '内容管控' },
  { key: 'users', label: '用户管理' },
  { key: 'audit', label: '审计日志' },
  { key: 'sources', label: '信源矩阵' },
  { key: 'channels', label: '频道管理' },
  { key: 'runs', label: '流水线审计' },
  { key: 'dlq', label: '死信队列' },
];

onMounted(() => {
  void loadOverview();
});
</script>

<template>
  <div class="mx-auto w-full min-w-0 max-w-[1040px] space-y-6">
    <!-- Top Header -->
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div class="min-w-0">
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">运维控制台</h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          监测平台运行状态、内容合规管控、用户与审计治理、白名单信源健康度与死信队列
        </p>
      </div>

      <div class="flex flex-wrap items-center gap-2.5">
        <button
          type="button"
          :disabled="overviewLoading"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          @click="refreshActive"
        >
          {{ overviewLoading ? '刷新中...' : '刷新数据' }}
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

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <!-- Top 6 Core Status Cards -->
    <div
      v-if="overviewLoading && !overview"
      class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3"
      aria-busy="true"
    >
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
          <span
            class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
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
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">
          Redis 死信队列与近 24h 异常运行数
        </p>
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
          v-for="tab in tabs"
          :key="tab.key"
          type="button"
          role="tab"
          :aria-selected="activeTab === tab.key"
          :class="[
            'inline-flex items-center gap-1.5 rounded-lg px-3.5 py-1.5 text-xs font-medium transition-colors',
            activeTab === tab.key
              ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
              : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
          ]"
          @click="activeTab = tab.key"
        >
          <span>{{ tab.label }}</span>
          <span
            v-if="tab.key === 'billing' && aiEmergencyStop"
            class="rounded-full bg-[var(--ph-danger-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-danger)]"
          >
            急停
          </span>
          <span
            v-else-if="tab.key === 'billing' && aiCircuitOpen"
            class="rounded-full bg-[var(--ph-warning-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
          >
            熔断
          </span>
          <span
            v-else-if="tab.key === 'sources' && sourcesOpenCircuitTotal > 0"
            class="ph-tabular rounded-full bg-[var(--ph-warning-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
          >
            {{ sourcesOpenCircuitTotal }}
          </span>
          <span
            v-else-if="tab.key === 'dlq' && dlqCount > 0"
            class="ph-tabular rounded-full bg-[var(--ph-danger-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-danger)]"
          >
            {{ dlqCount }}
          </span>
        </button>
      </div>
    </div>

    <!-- Active Tab Panel -->
    <section v-if="activeTab === 'overview'" role="tabpanel" class="min-w-0">
      <AdminOverviewPanel
        ref="overviewPanelRef"
        :overview="overview"
        @feedback="showFeedback"
        @switch-tab="activeTab = $event"
        @overview-updated="handleOverviewPatch"
      />
    </section>

    <section v-else-if="activeTab === 'system'" role="tabpanel" class="min-w-0">
      <AdminSystemHealthPanel ref="systemHealthPanelRef" />
    </section>

    <section v-else-if="activeTab === 'billing'" role="tabpanel" class="min-w-0">
      <AdminAiBillingPanel ref="billingPanelRef" @updated="loadOverview" />
    </section>

    <section v-else-if="activeTab === 'moderation'" role="tabpanel" class="min-w-0">
      <AdminModerationPanel ref="moderationPanelRef" @updated="loadOverview" />
    </section>

    <section v-else-if="activeTab === 'users'" role="tabpanel" class="min-w-0">
      <AdminUsersPanel ref="usersPanelRef" @updated="loadOverview" />
    </section>

    <section v-else-if="activeTab === 'audit'" role="tabpanel" class="min-w-0">
      <AdminAuditLogPanel ref="auditPanelRef" />
    </section>

    <section v-else-if="activeTab === 'sources'" role="tabpanel" class="min-w-0">
      <AdminSourcesPanel
        ref="sourcesPanelRef"
        :admin-channels="adminChannels"
        @feedback="showFeedback"
        @updated="loadOverview"
        @channels-loaded="adminChannels = $event"
      />
    </section>

    <section v-else-if="activeTab === 'channels'" role="tabpanel" class="min-w-0">
      <AdminChannelsPanel ref="channelsPanelRef" @updated="handleAdminChannelsUpdated" />
    </section>

    <section v-else-if="activeTab === 'runs'" role="tabpanel" class="min-w-0">
      <AdminPipelineRunsPanel ref="runsPanelRef" />
    </section>

    <section v-else-if="activeTab === 'dlq'" role="tabpanel" class="min-w-0">
      <AdminDlqPanel
        ref="dlqPanelRef"
        :fallback-count="dlqCount"
        @feedback="showFeedback"
        @count-updated="handleDlqCountUpdated"
      />
    </section>
  </div>
</template>
