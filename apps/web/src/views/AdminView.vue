<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import AdminAiBillingPanel from '@/components/admin/AdminAiBillingPanel.vue';
import AdminAuditLogPanel from '@/components/admin/AdminAuditLogPanel.vue';
import AdminChannelsPanel from '@/components/admin/AdminChannelsPanel.vue';
import AdminComplianceTab from '@/components/admin/AdminComplianceTab.vue';
import AdminDlqPanel from '@/components/admin/AdminDlqPanel.vue';
import AdminModerationPanel from '@/components/admin/AdminModerationPanel.vue';
import AdminOverviewPanel from '@/components/admin/AdminOverviewPanel.vue';
import AdminPipelineRunsPanel from '@/components/admin/AdminPipelineRunsPanel.vue';
import AdminRedemptionsPanel from '@/components/admin/AdminRedemptionsPanel.vue';
import AdminSourcesPanel from '@/components/admin/AdminSourcesPanel.vue';
import AdminSystemHealthPanel from '@/components/admin/AdminSystemHealthPanel.vue';
import AdminUsersPanel from '@/components/admin/AdminUsersPanel.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminOverview, triggerAdminCrawl } from '@/services/admin';
import { useChannelsStore } from '@/stores/channels';
import type { AdminChannelItem, AdminOverviewPayload } from '@/types/admin';

type AdminTab =
  | 'overview'
  | 'system'
  | 'billing'
  | 'redemptions'
  | 'moderation'
  | 'compliance'
  | 'users'
  | 'audit'
  | 'sources'
  | 'channels'
  | 'runs'
  | 'dlq';

interface AdminTabMeta {
  key: AdminTab;
  label: string;
}

interface AdminTabGroup {
  key: string;
  label: string;
  items: ReadonlyArray<AdminTabMeta>;
}

const tabGroups: ReadonlyArray<AdminTabGroup> = [
  {
    key: 'monitoring',
    label: '运行监控',
    items: [
      { key: 'overview', label: '总览与安全' },
      { key: 'system', label: '系统健康' },
      { key: 'runs', label: '流水线审计' },
      { key: 'dlq', label: '死信队列' },
    ],
  },
  {
    key: 'governance',
    label: '内容与治理',
    items: [
      { key: 'sources', label: '信源矩阵' },
      { key: 'channels', label: '频道管理' },
      { key: 'moderation', label: '内容管控' },
      { key: 'compliance', label: '合规词库' },
    ],
  },
  {
    key: 'accounts',
    label: '配额与账户',
    items: [
      { key: 'billing', label: 'AI 计费与上限' },
      { key: 'redemptions', label: '兑换码与订阅' },
      { key: 'users', label: '用户管理' },
      { key: 'audit', label: '审计日志' },
    ],
  },
];

const flatTabs: ReadonlyArray<AdminTabMeta> = tabGroups.flatMap((group) => group.items);
const VALID_ADMIN_TABS = new Set<string>(flatTabs.map((t) => t.key));

function resolveAdminTab(raw: unknown): AdminTab {
  const candidate = Array.isArray(raw) ? raw[0] : raw;
  if (typeof candidate === 'string' && VALID_ADMIN_TABS.has(candidate)) {
    return candidate as AdminTab;
  }
  return 'overview';
}

const route = useRoute();
const router = useRouter();
const channelsStore = useChannelsStore();

const overview = ref<AdminOverviewPayload | null>(null);
const overviewLoading = ref(true);
const overviewError = ref<string | null>(null);
const adminChannels = ref<AdminChannelItem[]>([]);

const activeTab = ref<AdminTab>(resolveAdminTab(route.query.tab));
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const globalCrawling = ref(false);
const crawlConfirmOpen = ref(false);
const tabButtonRefs = new Map<AdminTab, HTMLButtonElement>();

const overviewPanelRef = ref<InstanceType<typeof AdminOverviewPanel> | null>(null);
const systemHealthPanelRef = ref<InstanceType<typeof AdminSystemHealthPanel> | null>(null);
const billingPanelRef = ref<InstanceType<typeof AdminAiBillingPanel> | null>(null);
const redemptionsPanelRef = ref<InstanceType<typeof AdminRedemptionsPanel> | null>(null);
const moderationPanelRef = ref<InstanceType<typeof AdminModerationPanel> | null>(null);
const complianceTabRef = ref<InstanceType<typeof AdminComplianceTab> | null>(null);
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
    redemptions: redemptionsPanelRef.value,
    moderation: moderationPanelRef.value,
    compliance: complianceTabRef.value,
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

function setTabButtonRef(key: AdminTab, el: unknown): void {
  if (el instanceof HTMLButtonElement) {
    tabButtonRefs.set(key, el);
  } else {
    tabButtonRefs.delete(key);
  }
}

function selectTab(nextTab: AdminTab, focusButton = false): void {
  activeTab.value = nextTab;
  const currentQueryTab = Array.isArray(route.query.tab) ? route.query.tab[0] : route.query.tab;
  const desiredQueryTab = nextTab === 'overview' ? undefined : nextTab;
  if (currentQueryTab !== desiredQueryTab) {
    void router.replace({
      query: {
        ...route.query,
        tab: desiredQueryTab,
      },
    });
  }
  if (focusButton) {
    tabButtonRefs.get(nextTab)?.focus();
  }
}

function handleTabKeydown(ev: KeyboardEvent, currentKey: AdminTab): void {
  const idx = flatTabs.findIndex((t) => t.key === currentKey);
  if (idx < 0) return;

  let nextIdx = -1;
  if (ev.key === 'ArrowRight') {
    nextIdx = (idx + 1) % flatTabs.length;
  } else if (ev.key === 'ArrowLeft') {
    nextIdx = (idx - 1 + flatTabs.length) % flatTabs.length;
  } else if (ev.key === 'Home') {
    nextIdx = 0;
  } else if (ev.key === 'End') {
    nextIdx = flatTabs.length - 1;
  } else {
    return;
  }

  ev.preventDefault();
  const target = flatTabs[nextIdx];
  if (target) {
    selectTab(target.key, true);
  }
}

watch(
  () => route.query.tab,
  (raw) => {
    const resolved = resolveAdminTab(raw);
    activeTab.value = resolved;
    const rawStr = Array.isArray(raw) ? raw[0] : raw;
    if (typeof rawStr === 'string' && rawStr.length > 0 && !VALID_ADMIN_TABS.has(rawStr)) {
      void router.replace({
        query: {
          ...route.query,
          tab: undefined,
        },
      });
    }
  },
  { immediate: true },
);

async function handleGlobalCrawl(): Promise<void> {
  if (globalCrawling.value) return;
  globalCrawling.value = true;
  try {
    const res = await triggerAdminCrawl();
    crawlConfirmOpen.value = false;
    showFeedback({
      type: 'success',
      text: `全量抓取指令已受理（指令 ID：${res.command_id}），后台采集服务将按队列顺序执行`,
    });
  } catch (err) {
    crawlConfirmOpen.value = false;
    showFeedback({
      type: 'error',
      text: formatApiErrorMessage(err, '派发全量抓取指令失败'),
    });
  } finally {
    globalCrawling.value = false;
  }
}

function closeCrawlConfirm(): void {
  if (globalCrawling.value) return;
  crawlConfirmOpen.value = false;
}

onMounted(() => {
  void loadOverview();
});
</script>

<template>
  <div class="mx-auto w-full min-w-0 max-w-[1200px] space-y-6">
    <!-- Top Header -->
    <header class="flex flex-wrap items-center justify-between gap-4">
      <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">运维控制台</h1>

      <div class="flex flex-wrap items-center gap-2.5">
        <button
          type="button"
          :disabled="overviewLoading"
          class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
          @click="refreshActive"
        >
          {{ overviewLoading ? '刷新中…' : '刷新数据' }}
        </button>

        <button
          type="button"
          :disabled="globalCrawling"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-medium"
          @click="crawlConfirmOpen = true"
        >
          {{ globalCrawling ? '派发中…' : '立即全量抓取' }}
        </button>
      </div>
    </header>

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <!-- Grouped Tab Navigation -->
    <div
      role="tablist"
      aria-label="运维控制台功能模块"
      class="flex flex-wrap items-end gap-x-5 gap-y-3 border-b border-[var(--ph-border)] pb-4"
    >
      <div v-for="group in tabGroups" :key="group.key" role="presentation" class="space-y-1.5">
        <p
          aria-hidden="true"
          class="px-1 text-[11px] font-medium tracking-wide text-[var(--ph-text-muted)]"
        >
          {{ group.label }}
        </p>
        <div
          role="presentation"
          class="inline-flex max-w-full flex-wrap gap-0.5 rounded-xl bg-[var(--ph-surface-recessed)] p-1"
        >
          <button
            v-for="tab in group.items"
            :id="`admin-tab-${tab.key}`"
            :key="tab.key"
            :ref="(el) => setTabButtonRef(tab.key, el)"
            type="button"
            role="tab"
            :aria-selected="activeTab === tab.key"
            :aria-controls="`admin-panel-${tab.key}`"
            :tabindex="activeTab === tab.key ? 0 : -1"
            :class="[
              'inline-flex items-center gap-1.5 rounded-lg px-3 py-1.5 text-xs font-medium transition-colors',
              activeTab === tab.key
                ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
            ]"
            @click="selectTab(tab.key)"
            @keydown="handleTabKeydown($event, tab.key)"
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
    </div>

    <!-- Active Tab Panel -->
    <section
      v-if="activeTab === 'overview'"
      id="admin-panel-overview"
      role="tabpanel"
      aria-labelledby="admin-tab-overview"
      class="min-w-0 space-y-4"
    >
      <!-- 6 Core KPI Cards scoped inside Overview tab -->
      <div
        v-if="overviewLoading && !overview"
        class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3"
        aria-busy="true"
      >
        <div v-for="idx in 6" :key="idx" class="ph-card h-24 animate-pulse rounded-xl p-5">
          <div class="h-3.5 w-20 rounded bg-[var(--ph-surface-subtle)]" />
          <div class="mt-3 h-7 w-16 rounded bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>

      <PhStateCard
        v-else-if="overviewError && !overview"
        variant="error"
        :title="overviewError"
      >
        <template #actions>
          <button
            type="button"
            class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
            @click="loadOverview"
          >
            重试
          </button>
        </template>
      </PhStateCard>

      <section v-else-if="overview" class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        <article class="ph-card rounded-xl p-5">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">注册用户</p>
          <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
            {{ overview.users_total }}
          </p>
        </article>

        <article class="ph-card rounded-xl p-5">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">活跃雷达</p>
          <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
            {{ overview.active_radars_total }}
          </p>
        </article>

        <article class="ph-card rounded-xl p-5">
          <p class="text-xs font-medium text-[var(--ph-text-secondary)]">24h 投递</p>
          <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
            {{ overview.deliveries_24h }}
          </p>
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
        </article>
      </section>

      <AdminOverviewPanel
        ref="overviewPanelRef"
        :overview="overview"
        @feedback="showFeedback"
        @switch-tab="selectTab($event)"
        @overview-updated="handleOverviewPatch"
      />
    </section>

    <section
      v-else-if="activeTab === 'system'"
      id="admin-panel-system"
      role="tabpanel"
      aria-labelledby="admin-tab-system"
      class="min-w-0"
    >
      <AdminSystemHealthPanel ref="systemHealthPanelRef" />
    </section>

    <section
      v-else-if="activeTab === 'billing'"
      id="admin-panel-billing"
      role="tabpanel"
      aria-labelledby="admin-tab-billing"
      class="min-w-0"
    >
      <AdminAiBillingPanel ref="billingPanelRef" @updated="loadOverview" />
    </section>

    <section
      v-else-if="activeTab === 'redemptions'"
      id="admin-panel-redemptions"
      role="tabpanel"
      aria-labelledby="admin-tab-redemptions"
      class="min-w-0"
    >
      <AdminRedemptionsPanel ref="redemptionsPanelRef" @updated="loadOverview" />
    </section>

    <section
      v-else-if="activeTab === 'moderation'"
      id="admin-panel-moderation"
      role="tabpanel"
      aria-labelledby="admin-tab-moderation"
      class="min-w-0"
    >
      <AdminModerationPanel ref="moderationPanelRef" @updated="loadOverview" />
    </section>

    <section
      v-else-if="activeTab === 'compliance'"
      id="admin-panel-compliance"
      role="tabpanel"
      aria-labelledby="admin-tab-compliance"
      class="min-w-0"
    >
      <AdminComplianceTab ref="complianceTabRef" @feedback="showFeedback" />
    </section>

    <section
      v-else-if="activeTab === 'users'"
      id="admin-panel-users"
      role="tabpanel"
      aria-labelledby="admin-tab-users"
      class="min-w-0"
    >
      <AdminUsersPanel ref="usersPanelRef" @updated="loadOverview" />
    </section>

    <section
      v-else-if="activeTab === 'audit'"
      id="admin-panel-audit"
      role="tabpanel"
      aria-labelledby="admin-tab-audit"
      class="min-w-0"
    >
      <AdminAuditLogPanel ref="auditPanelRef" />
    </section>

    <section
      v-else-if="activeTab === 'sources'"
      id="admin-panel-sources"
      role="tabpanel"
      aria-labelledby="admin-tab-sources"
      class="min-w-0"
    >
      <AdminSourcesPanel
        ref="sourcesPanelRef"
        :admin-channels="adminChannels"
        @feedback="showFeedback"
        @updated="loadOverview"
        @channels-loaded="adminChannels = $event"
      />
    </section>

    <section
      v-else-if="activeTab === 'channels'"
      id="admin-panel-channels"
      role="tabpanel"
      aria-labelledby="admin-tab-channels"
      class="min-w-0"
    >
      <AdminChannelsPanel ref="channelsPanelRef" @updated="handleAdminChannelsUpdated" />
    </section>

    <section
      v-else-if="activeTab === 'runs'"
      id="admin-panel-runs"
      role="tabpanel"
      aria-labelledby="admin-tab-runs"
      class="min-w-0"
    >
      <AdminPipelineRunsPanel ref="runsPanelRef" />
    </section>

    <section
      v-else-if="activeTab === 'dlq'"
      id="admin-panel-dlq"
      role="tabpanel"
      aria-labelledby="admin-tab-dlq"
      class="min-w-0"
    >
      <AdminDlqPanel
        ref="dlqPanelRef"
        :fallback-count="dlqCount"
        @feedback="showFeedback"
        @count-updated="handleDlqCountUpdated"
      />
    </section>

    <PhDialog
      :open="crawlConfirmOpen"
      mode="modal"
      labelled-by="admin-global-crawl-title"
      :disabled-close="globalCrawling"
      panel-class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl"
      @close="closeCrawlConfirm"
    >
      <h2 id="admin-global-crawl-title" class="text-base font-semibold text-[var(--ph-text)]">
        确认派发全量抓取
      </h2>
      <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        将向后台采集队列派发全部已启用白名单信源的抓取任务，并按队列顺序执行。
      </p>
      <div class="mt-5 flex items-center justify-end gap-2">
        <button
          type="button"
          :disabled="globalCrawling"
          class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
          @click="closeCrawlConfirm"
        >
          取消
        </button>
        <button
          type="button"
          data-testid="confirm-global-crawl-btn"
          :disabled="globalCrawling"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
          @click="handleGlobalCrawl"
        >
          {{ globalCrawling ? '派发中…' : '确认派发' }}
        </button>
      </div>
    </PhDialog>
  </div>
</template>
