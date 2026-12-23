<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import PaginationBar from '@/components/common/PaginationBar.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import ReportCreateDialog from '@/components/reports/ReportCreateDialog.vue';
import ReportReaderPane from '@/components/reports/ReportReaderPane.vue';
import ReportShareDialog from '@/components/reports/ReportShareDialog.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchReportDetail, fetchReports } from '@/services/reports';
import {
  resolveReportTemplateLabel,
  type ReportDetailResponse,
  type ReportSummaryItem,
} from '@/types/reports';
import { formatDateTime } from '@/utils/format';

const PAGE_SIZE = 20;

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
const shareDialogOpen = ref(false);

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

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
  if (selectedReportId.value === reportId && selectedReport.value) return;
  void router.replace({ query: { ...route.query, reportId } });
  void loadDetail(reportId);
}

function handleReportCreated(report: ReportDetailResponse): void {
  createDialogOpen.value = false;
  selectedReport.value = report;
  selectedReportId.value = report.report_id;
  mobileShowReader.value = true;
  void router.replace({ query: { ...route.query, reportId: report.report_id } });
  void loadList(1, report.report_id);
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

onMounted(() => {
  const queryId = typeof route.query.reportId === 'string' ? route.query.reportId.trim() : null;
  if (queryId) {
    mobileShowReader.value = true;
  }
  void loadList(1, queryId);
});
</script>

<template>
  <div class="space-y-6">
    <!-- Top Header -->
    <header class="ph-no-print flex flex-wrap items-center justify-between gap-4">
      <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">研报工坊</h1>

      <button
        type="button"
        data-testid="open-create-report-btn"
        class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
        @click="createDialogOpen = true"
      >
        + 新建研报
      </button>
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
                <span class="rounded-md bg-[var(--ph-surface)] px-1.5 py-0.5 font-medium text-[var(--ph-accent)]">
                  {{ resolveReportTemplateLabel(item.template_type) }}
                </span>
                <time class="ph-tabular font-mono text-[var(--ph-text-muted)]">
                  {{ formatDateTime(item.updated_at) }}
                </time>
              </div>

              <p class="mt-2 line-clamp-2 text-sm font-semibold leading-snug text-[var(--ph-text)]">
                {{ item.title }}
              </p>

              <p class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
                {{ item.executive_summary }}
              </p>

              <div class="ph-tabular mt-2.5 flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
                <span>{{ item.source_event_count }} 起事件 · {{ formatSummaryCostCny(item.cost_cny) }}</span>
                <span
                  v-if="item.active_share_count > 0"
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

        <ReportReaderPane
          v-else-if="selectedReport"
          :report="selectedReport"
          @updated="handleReportUpdated"
          @deleted="handleReportDeleted"
          @open-share="shareDialogOpen = true"
          @back="mobileShowReader = false"
        />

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
      @close="createDialogOpen = false"
      @created="handleReportCreated"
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
