<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminPipelineRuns } from '@/services/admin';
import type { AdminPipelineRunItem, AdminSourceRunStat } from '@/types/admin';
import { formatDateTime } from '@/utils/format';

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
  success: { label: '已完成', badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]' },
  completed: {
    label: '已完成',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  partial: {
    label: '部分异常',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  failed: { label: '运行失败', badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]' },
  running: { label: '运行中', badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]' },
};

const pipelineRuns = ref<AdminPipelineRunItem[]>([]);
const runsLoaded = ref(false);
const runsLoading = ref(false);
const runsError = ref<string | null>(null);
const expandedRunId = ref<string | null>(null);
const showAllRunSources = ref<Record<string, boolean>>({});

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

async function reload(): Promise<void> {
  await loadPipelineRuns();
}

onMounted(() => {
  void loadPipelineRuns();
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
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

    <div
      v-if="runsLoading && !runsLoaded"
      class="ph-card space-y-2 rounded-xl p-5"
      aria-busy="true"
    >
      <div
        v-for="idx in 6"
        :key="idx"
        class="h-10 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
      />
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
      <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
        可点击右上角「立即全量抓取」发起一次采集运行
      </p>
    </div>

    <div v-else class="ph-card min-w-0 overflow-hidden rounded-xl">
      <div class="min-w-0 overflow-x-auto">
        <table class="w-full min-w-[760px] border-collapse text-left text-xs">
          <thead>
            <tr
              class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
            >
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
                    <span class="ph-tabular font-medium text-[var(--ph-text)]">{{
                      run.run_id
                    }}</span>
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
                  <span
                    :class="
                      run.stage1_blocked > 0
                        ? 'text-[var(--ph-danger)]'
                        : 'text-[var(--ph-text-muted)]'
                    "
                  >
                    {{ run.stage1_blocked }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text)]">
                  {{ run.stage2_ready }}
                </td>
                <td
                  class="ph-tabular px-3 py-3 text-right whitespace-nowrap text-[var(--ph-text-secondary)]"
                >
                  {{ formatRunDuration(run) }}
                </td>
                <td
                  class="ph-tabular px-4 py-3 text-right whitespace-nowrap text-[var(--ph-text-secondary)]"
                >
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

                    <div
                      v-else
                      class="overflow-x-auto rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)]"
                    >
                      <table class="w-full border-collapse text-left text-[11px]">
                        <thead>
                          <tr
                            class="border-b border-[var(--ph-border)] text-[var(--ph-text-muted)]"
                          >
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
                            <td class="px-3 py-2 font-medium text-[var(--ph-text)]">
                              {{ stat.source_id }}
                            </td>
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
                            <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text)]">
                              {{ stat.fetched }}
                            </td>
                            <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text)]">
                              {{ stat.inserted }}
                            </td>
                            <td class="ph-tabular px-3 py-2 text-right text-[var(--ph-text-muted)]">
                              {{ formatDurationMs(stat.duration_ms) }}
                            </td>
                            <td
                              class="max-w-[260px] truncate px-3 py-2 text-[var(--ph-danger)]"
                              :title="stat.error ?? ''"
                            >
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
  </div>
</template>
