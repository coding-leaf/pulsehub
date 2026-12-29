<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import ReportCreateDialog from '@/components/reports/ReportCreateDialog.vue';
import ReportReaderPane from '@/components/reports/ReportReaderPane.vue';
import ReportShareDialog from '@/components/reports/ReportShareDialog.vue';
import ReportTemplateManagerDialog from '@/components/reports/ReportTemplateManagerDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchReportDetail, fetchReports, retryReport } from '@/services/reports';
import {
  resolveReportStatus,
  resolveReportTemplateLabel,
  type ReportDetailResponse,
  type ReportStatus,
  type ReportSummaryItem,
} from '@/types/reports';
import { formatDateTime } from '@/utils/format';

const PAGE_SIZE = 20;
const POLL_INTERVAL_MS = 3000;
const MAX_POLL_ATTEMPTS = 60;
const MAX_PREFILL_EVENTS = 12;

const route = useRoute();
const router = useRouter();

const items = ref<ReportSummaryItem[]>([]);
const total = ref(0);
const page = ref(1);
const listLoading = ref(true);
const listError = ref<string | null>(null);

const selectedReportId = ref<string | null>(null);
const selectedReport = ref<ReportDetailResponse | null>(null);
const detailLoading = ref(false);
const detailError = ref<string | null>(null);
const mobileShowReader = ref(false);

const createDialogOpen = ref(false);
const templateManagerOpen = ref(false);
const initialEventIds = ref<string[]>([]);
const initialRadarId = ref<string | null>(null);
const shareDialogOpen = ref(false);
const retryingReportId = ref<string | null>(null);
const retryError = ref<string | null>(null);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let pollAttempts = 0;
let pollInFlight = false;
let isUnmounted = false;

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

function isActiveStatus(status?: ReportStatus | null): boolean {
  const resolved = resolveReportStatus(status);
  return resolved === 'queued' || resolved === 'generating';
}

const hasActiveReports = computed(
  () =>
    items.value.some((item) => isActiveStatus(item.status)) ||
    (selectedReport.value !== null && isActiveStatus(selectedReport.value.status)),
);

function stopPolling(): void {
  if (pollTimer !== null) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

async function pollOnce(): Promise<void> {
  if (isUnmounted || pollInFlight) return;
  if (pollAttempts >= MAX_POLL_ATTEMPTS) {
    stopPolling();
    return;
  }
  pollAttempts += 1;
  pollInFlight = true;
  const activeId = selectedReportId.value;
  const wasSelectedActive =
    selectedReport.value !== null &&
    selectedReport.value.report_id === activeId &&
    isActiveStatus(selectedReport.value.status);

  try {
    const res = await fetchReports(page.value, PAGE_SIZE);
    if (isUnmounted) return;
    items.value = res.items;
    total.value = res.total;
    page.value = res.page || page.value;

    const nextSelectedItem = activeId
      ? res.items.find((item) => item.report_id === activeId)
      : undefined;
    const shouldRefreshDetail =
      Boolean(activeId) &&
      (wasSelectedActive || (nextSelectedItem ? isActiveStatus(nextSelectedItem.status) : false));

    if (activeId && shouldRefreshDetail) {
      const refreshedDetail = await fetchReportDetail(activeId);
      if (!isUnmounted && selectedReportId.value === activeId) {
        selectedReport.value = refreshedDetail;
      }
    }

    if (!hasActiveReports.value) {
      stopPolling();
      pollAttempts = 0;
    }
  } catch {
    // Keep current UI state on transient poll error until attempt cap is reached.
  } finally {
    pollInFlight = false;
    if (pollAttempts >= MAX_POLL_ATTEMPTS) {
      stopPolling();
    }
  }
}

function startPolling(resetAttempts = false): void {
  if (isUnmounted) return;
  if (resetAttempts) {
    pollAttempts = 0;
  }
  if (pollTimer !== null || pollAttempts >= MAX_POLL_ATTEMPTS) return;
  pollTimer = setInterval(() => {
    void pollOnce();
  }, POLL_INTERVAL_MS);
}

watch(hasActiveReports, (active) => {
  if (active) {
    startPolling(false);
  } else {
    stopPolling();
    pollAttempts = 0;
  }
});

function formatSummaryCostCny(value: number): string {
  if (value > 0 && value < 0.01) return `¥${value.toFixed(4)}`;
  return `¥${value.toFixed(2)}`;
}

async function loadDetail(reportId: string): Promise<void> {
  selectedReportId.value = reportId;
  detailLoading.value = true;
  detailError.value = null;
  try {
    selectedReport.value = await fetchReportDetail(reportId);
  } catch (err) {
    selectedReport.value = null;
    detailError.value = formatApiErrorMessage(err, '加载研报详情失败，请稍后重试', {
      notFound: '该研报不存在或已被删除',
    });
  } finally {
    detailLoading.value = false;
  }
}

async function loadList(targetPage = page.value, preferredId?: string | null): Promise<void> {
  listLoading.value = true;
  listError.value = null;
  try {
    const res = await fetchReports(targetPage, PAGE_SIZE);
    items.value = res.items;
    total.value = res.total;
    page.value = res.page || targetPage;

    const targetId = preferredId ?? selectedReportId.value;
    if (targetId && res.items.some((i) => i.report_id === targetId)) {
      if (!selectedReport.value || selectedReport.value.report_id !== targetId) {
        await loadDetail(targetId);
      }
    } else if (res.items.length > 0) {
      if (preferredId && preferredId !== res.items[0]!.report_id) {
        await loadDetail(preferredId);
      } else if (!selectedReportId.value || !res.items.some((i) => i.report_id === selectedReportId.value)) {
        await loadDetail(res.items[0]!.report_id);
      }
    } else {
      selectedReportId.value = null;
      selectedReport.value = null;
    }
  } catch (err) {
    listError.value = formatApiErrorMessage(err, '加载研报列表失败，请稍后重试');
  } finally {
    listLoading.value = false;
  }
}

function handleSelectReport(reportId: string): void {
  mobileShowReader.value = true;
  retryError.value = null;
  if (selectedReportId.value === reportId && selectedReport.value) return;
  void router.replace({ query: { ...route.query, reportId } });
  void loadDetail(reportId);
}

function parseQueryEventIds(raw: unknown): string[] {
  const values = Array.isArray(raw) ? raw : raw !== undefined ? [raw] : [];
  const seen = new Set<string>();
  const result: string[] = [];
  for (const entry of values) {
    if (typeof entry !== 'string') continue;
    for (const part of entry.split(',')) {
      const trimmed = part.trim();
      if (!trimmed || seen.has(trimmed)) continue;
      seen.add(trimmed);
      result.push(trimmed);
      if (result.length >= MAX_PREFILL_EVENTS) return result;
    }
  }
  return result;
}

function parseQueryRadarId(raw: unknown): string | null {
  const candidate = Array.isArray(raw) ? raw[0] : raw;
  if (typeof candidate !== 'string') return null;
  const trimmed = candidate.trim();
  return trimmed || null;
}

function consumeCreateQuery(): void {
  if (route.query.create !== '1') return;
  initialEventIds.value = parseQueryEventIds(route.query.eventIds);
  initialRadarId.value = parseQueryRadarId(route.query.radarId);
  createDialogOpen.value = true;
  const nextQuery = { ...route.query };
  delete nextQuery.create;
  delete nextQuery.eventIds;
  delete nextQuery.radarId;
  void router.replace({ query: nextQuery });
}

function handleCloseCreateDialog(): void {
  createDialogOpen.value = false;
  initialEventIds.value = [];
  initialRadarId.value = null;
}

function handleReportCreated(report: ReportDetailResponse): void {
  createDialogOpen.value = false;
  initialEventIds.value = [];
  initialRadarId.value = null;
  retryError.value = null;
  selectedReport.value = report;
  selectedReportId.value = report.report_id;
  mobileShowReader.value = true;
  void router.replace({ query: { ...route.query, reportId: report.report_id } });
  if (isActiveStatus(report.status)) {
    startPolling(true);
  }
  void loadList(1, report.report_id);
}

async function handleRetryReport(reportId: string): Promise<void> {
  if (retryingReportId.value) return;
  retryingReportId.value = reportId;
  retryError.value = null;
  try {
    const updated = await retryReport(reportId);
    if (selectedReportId.value === reportId) {
      selectedReport.value = updated;
    }
    items.value = items.value.map((item) =>
      item.report_id === reportId
        ? {
            ...item,
            title: updated.title,
            status: updated.status ?? 'queued',
            error_code: null,
            error_message: null,
            updated_at: updated.updated_at,
          }
        : item,
    );
    if (isActiveStatus(updated.status ?? 'queued')) {
      startPolling(true);
    }
    void handleSharesChanged();
  } catch (err) {
    retryError.value = formatApiErrorMessage(err, '重新生成研报失败，请稍后再试', {
      quotaExceeded: '今日研报/简报生成次数已达上限，请明天再试',
      rateLimited: '操作过于频繁，请稍后再试',
      unavailable: 'AI 研报任务队列暂时不可用，请稍后再试',
    });
  } finally {
    retryingReportId.value = null;
  }
}

function handleReportUpdated(updated: ReportDetailResponse): void {
  selectedReport.value = updated;
  items.value = items.value.map((item) =>
    item.report_id === updated.report_id
      ? {
          ...item,
          title: updated.title,
          updated_at: updated.updated_at,
        }
      : item,
  );
}

function handleReportDeleted(reportId: string): void {
  shareDialogOpen.value = false;
  mobileShowReader.value = false;
  if (selectedReportId.value === reportId) {
    selectedReportId.value = null;
    selectedReport.value = null;
  }
  const nextQuery = { ...route.query };
  delete nextQuery.reportId;
  void router.replace({ query: nextQuery });
  void loadList(page.value);
}

async function handleSharesChanged(): Promise<void> {
  try {
    const res = await fetchReports(page.value, PAGE_SIZE);
    items.value = res.items;
    total.value = res.total;
  } catch {
    // Keep current list on silent refresh failure.
  }
}

watch(
  () => route.query.reportId,
  (nextQueryId) => {
    const normalized = typeof nextQueryId === 'string' ? nextQueryId.trim() : null;
    if (!normalized || normalized === selectedReportId.value) return;
    mobileShowReader.value = true;
    retryError.value = null;
    void loadDetail(normalized);
  },
);

watch(
  () => route.query.create,
  (nextCreate) => {
    if (nextCreate === '1') {
      consumeCreateQuery();
    }
  },
);

onMounted(() => {
  const queryId = typeof route.query.reportId === 'string' ? route.query.reportId.trim() : null;
  if (queryId) {
    mobileShowReader.value = true;
  }
  consumeCreateQuery();
  void loadList(1, queryId);
});

onUnmounted(() => {
  isUnmounted = true;
  stopPolling();
});
</script>

<template>
  <div class="space-y-6">
    <!-- Top Header -->
    <header class="ph-no-print flex flex-wrap items-center justify-between gap-4">
      <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">研报工坊</h1>

      <div class="flex flex-wrap items-center gap-2">
        <button
          type="button"
          data-testid="open-template-manager-btn"
          class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
          @click="templateManagerOpen = true"
        >
          管理模板
        </button>
        <button
          type="button"
          data-testid="open-create-report-btn"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
          @click="createDialogOpen = true"
        >
          + 新建研报
        </button>
      </div>
    </header>

    <!-- Initial Loading -->
    <div v-if="listLoading && items.length === 0" class="grid gap-6 lg:grid-cols-[320px_1fr]" aria-busy="true">
      <div class="space-y-3">
        <div v-for="idx in 3" :key="idx" class="ph-card h-24 animate-pulse rounded-xl" />
      </div>
      <div class="ph-card hidden h-96 animate-pulse rounded-2xl lg:block" />
    </div>

    <!-- List Load Error -->
    <PhStateCard
      v-else-if="listError && items.length === 0"
      variant="error"
      :title="listError"
    >
      <template #actions>
        <button type="button" class="ph-btn ph-btn-secondary" @click="loadList(page)">
          重新加载
        </button>
      </template>
    </PhStateCard>

    <!-- Empty Workspace -->
    <PhStateCard
      v-else-if="items.length === 0"
      data-testid="reports-empty-state"
      variant="empty"
      title="还没有生成过专题研报"
      description="从情报库勾选事件或基于主题雷达，一键生成带逐句溯源与实测算力账单的结构化研报"
    >
      <template #actions>
        <button
          type="button"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
          @click="createDialogOpen = true"
        >
          新建首份研报
        </button>
      </template>
    </PhStateCard>

    <!-- Split Workspace -->
    <div v-else class="flex flex-col gap-6 lg:flex-row lg:items-start">
      <!-- Left Archive List -->
      <aside
        :class="[
          'ph-no-print w-full shrink-0 space-y-3 lg:w-[320px] xl:w-[340px]',
          mobileShowReader ? 'hidden lg:block' : 'block',
        ]"
      >
        <ul class="space-y-2.5" aria-label="研报归档列表">
          <li v-for="item in items" :key="item.report_id">
            <button
              type="button"
              :data-testid="`report-item-${item.report_id}`"
              :aria-current="selectedReportId === item.report_id ? 'true' : undefined"
              :class="[
                'w-full rounded-xl border p-4 text-left transition-colors',
                selectedReportId === item.report_id
                  ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)]'
                  : 'border-[var(--ph-border)] bg-[var(--ph-surface)] hover:border-[var(--ph-border-strong)]',
              ]"
              @click="handleSelectReport(item.report_id)"
            >
              <div class="flex flex-wrap items-center justify-between gap-2 text-[11px]">
                <div class="flex flex-wrap items-center gap-1.5">
                  <span class="rounded-md bg-[var(--ph-surface)] px-1.5 py-0.5 font-medium text-[var(--ph-accent)]">
                    {{ resolveReportTemplateLabel(item.template_type, item.template_name) }}
                  </span>
                  <span
                    v-if="item.trigger_type === 'scheduled'"
                    data-testid="report-list-trigger-badge"
                    class="rounded-md bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 font-medium text-[var(--ph-text-secondary)]"
                  >
                    定时生成
                  </span>
                  <span
                    v-if="resolveReportStatus(item.status) === 'queued'"
                    data-testid="report-list-status"
                    class="rounded-md bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 font-medium text-[var(--ph-text-secondary)]"
                  >
                    排队中
                  </span>
                  <span
                    v-else-if="resolveReportStatus(item.status) === 'generating'"
                    data-testid="report-list-status"
                    class="inline-flex items-center gap-1 rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 font-medium text-[var(--ph-accent)]"
                  >
                    <span class="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
                    AI 撰写中…
                  </span>
                  <span
                    v-else-if="resolveReportStatus(item.status) === 'failed'"
                    data-testid="report-list-status"
                    class="rounded-md bg-[var(--ph-danger-soft)] px-1.5 py-0.5 font-medium text-[var(--ph-danger)]"
                  >
                    生成失败
                  </span>
                </div>
                <time class="ph-tabular font-mono text-[var(--ph-text-muted)]">
                  {{ formatDateTime(item.updated_at) }}
                </time>
              </div>

              <p class="mt-2 line-clamp-2 text-sm font-semibold leading-snug text-[var(--ph-text)]">
                {{ item.title }}
              </p>

              <p
                v-if="resolveReportStatus(item.status) === 'failed'"
                class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-danger)]"
              >
                {{ item.error_message || '研报生成未能完成，请重试' }}
              </p>
              <p
                v-else-if="isActiveStatus(item.status)"
                class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-muted)]"
              >
                {{ item.executive_summary || '后台生成中，完成后可阅读正文' }}
              </p>
              <p
                v-else
                class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
              >
                {{ item.executive_summary }}
              </p>

              <div class="ph-tabular mt-2.5 flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
                <span v-if="resolveReportStatus(item.status) === 'completed'">
                  {{ item.source_event_count }} 起事件 · {{ formatSummaryCostCny(item.cost_cny) }}
                </span>
                <span v-else>{{ item.source_event_count }} 起事件</span>
                <span
                  v-if="resolveReportStatus(item.status) === 'completed' && item.active_share_count > 0"
                  class="rounded bg-[var(--ph-success-soft)] px-1.5 py-0.5 font-medium text-[var(--ph-success)]"
                >
                  {{ item.active_share_count }} 个有效外链
                </span>
              </div>
            </button>
          </li>
        </ul>

        <PaginationBar
          v-if="totalPages > 1"
          :page="page"
          :total-pages="totalPages"
          :total="total"
          :loading="listLoading"
          @change="(nextPage) => loadList(nextPage)"
        />
      </aside>

      <!-- Right Reader Pane -->
      <section
        :class="[
          'min-w-0 flex-1',
          mobileShowReader ? 'block' : 'hidden lg:block',
        ]"
      >
        <div v-if="detailLoading" class="ph-card h-96 animate-pulse rounded-2xl p-6" aria-busy="true" />

        <PhStateCard
          v-else-if="detailError"
          variant="error"
          :title="detailError"
        >
          <template #actions>
            <button
              v-if="selectedReportId"
              type="button"
              class="ph-btn ph-btn-secondary"
              @click="loadDetail(selectedReportId)"
            >
              重试
            </button>
          </template>
        </PhStateCard>

        <div v-else-if="selectedReport" class="space-y-3">
          <FeedbackBanner
            v-if="retryError"
            type="error"
            :text="retryError"
            @dismiss="retryError = null"
          />
          <ReportReaderPane
            :report="selectedReport"
            :retrying="retryingReportId === selectedReport.report_id"
            @updated="handleReportUpdated"
            @deleted="handleReportDeleted"
            @retry="handleRetryReport"
            @open-share="shareDialogOpen = true"
            @back="mobileShowReader = false"
          />
        </div>

        <PhStateCard
          v-else
          variant="empty"
          title="选择一份研报查看正文"
          compact
        />
      </section>
    </div>

    <ReportCreateDialog
      :open="createDialogOpen"
      :initial-event-ids="initialEventIds"
      :initial-radar-id="initialRadarId"
      @close="handleCloseCreateDialog"
      @created="handleReportCreated"
    />

    <ReportTemplateManagerDialog
      :open="templateManagerOpen"
      @close="templateManagerOpen = false"
    />

    <ReportShareDialog
      v-if="selectedReport"
      :open="shareDialogOpen"
      :report-id="selectedReport.report_id"
      :report-title="selectedReport.title"
      @close="shareDialogOpen = false"
      @changed="handleSharesChanged"
    />
  </div>
</template>
