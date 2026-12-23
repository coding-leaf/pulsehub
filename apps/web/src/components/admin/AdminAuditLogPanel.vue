<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminAuditLogs } from '@/services/admin';
import type { AdminAuditLogItem } from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const PAGE_SIZE = 20;

interface ActionBadgeMeta {
  label: string;
  badgeClass: string;
}

const ACTION_META: Record<string, ActionBadgeMeta> = {
  'event.block': {
    label: '应急下架',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  'user.update': {
    label: '用户变更',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  'user.revoke_sessions': {
    label: '强制踢下线',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  'source.create': {
    label: '新建信源',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  'source.update': {
    label: '编辑信源',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'source.toggle': {
    label: '信源启停',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'source.delete': {
    label: '删除信源',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  'source.test': {
    label: '测试信源连通',
    badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
  },
  'source.reset_circuit': {
    label: '复位信源熔断',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'channel.create': {
    label: '新建频道',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  'channel.update': {
    label: '编辑频道',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'ops.crawl': {
    label: '手动抓取',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'ops.trends_refresh': {
    label: '刷新趋势缓存',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'ops.hydrate_short_articles': {
    label: '触发短正文补全',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'ops.alert_test': {
    label: '测试运维告警',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  'dlq.replay': {
    label: '死信重放',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'dlq.delete': {
    label: '删除死信',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  'dlq.batch_replay': {
    label: '批量重放死信',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  'dlq.batch_delete': {
    label: '批量删除死信',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  'ai_budget.config': {
    label: 'AI 预算配置',
    badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
  },
  'ai_budget.emergency_stop': {
    label: 'AI 急停开关',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  'ai_budget.reset_circuit': {
    label: '解除 AI 熔断',
    badgeClass: 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
  },
  'redemption.batch_create': {
    label: '签发兑换码',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  'redemption.revoke': {
    label: '作废兑换码',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
};

const TARGET_TYPE_LABELS: Record<string, string> = {
  event: '事件',
  user: '用户',
  source: '信源',
  channel: '频道',
  ops: '采集运维',
  dlq: '死信队列',
  ai_budget: 'AI 预算',
  redemption_batch: '兑换码批次',
  redemption_code: '兑换码',
};

const ACTION_OPTIONS = Object.entries(ACTION_META).map(([value, meta]) => ({
  value,
  label: `${meta.label} (${value})`,
}));

const TARGET_TYPE_OPTIONS = Object.entries(TARGET_TYPE_LABELS).map(([value, label]) => ({
  value,
  label: `${label} (${value})`,
}));

const actionFilter = ref('');
const targetTypeFilter = ref('');
const page = ref(1);
const total = ref(0);
const items = ref<AdminAuditLogItem[]>([]);
const loading = ref(false);
const loaded = ref(false);
const loadError = ref<string | null>(null);
const expandedIds = ref<Record<string, boolean>>({});

const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

function resolveActionMeta(action: string): ActionBadgeMeta {
  return (
    ACTION_META[action] ?? {
      label: action,
      badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
    }
  );
}

function resolveTargetTypeLabel(targetType: string): string {
  return TARGET_TYPE_LABELS[targetType] ?? targetType;
}

function hasSnapshot(item: AdminAuditLogItem): boolean {
  const hasBefore = Boolean(item.before && Object.keys(item.before).length > 0);
  const hasAfter = Boolean(item.after && Object.keys(item.after).length > 0);
  return hasBefore || hasAfter;
}

function formatCompactSummary(item: AdminAuditLogItem): string {
  const parts: string[] = [];
  if (item.before && Object.keys(item.before).length > 0) {
    parts.push(
      Object.entries(item.before)
        .slice(0, 2)
        .map(([k, v]) => `${k}=${String(v)}`)
        .join(', '),
    );
  }
  if (item.after && Object.keys(item.after).length > 0) {
    parts.push(
      '→ ' +
        Object.entries(item.after)
          .slice(0, 3)
          .map(([k, v]) => `${k}=${String(v)}`)
          .join(', '),
    );
  }
  return parts.join(' ') || '—';
}

function formatJsonBlock(obj: Record<string, unknown> | null | undefined): string {
  if (!obj || Object.keys(obj).length === 0) return '{}';
  try {
    return JSON.stringify(obj, null, 2);
  } catch {
    return String(obj);
  }
}

function toggleExpand(auditId: string): void {
  expandedIds.value = {
    ...expandedIds.value,
    [auditId]: !expandedIds.value[auditId],
  };
}

async function loadLogs(targetPage = page.value): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchAdminAuditLogs({
      action: actionFilter.value || undefined,
      target_type: targetTypeFilter.value || undefined,
      page: targetPage,
      page_size: PAGE_SIZE,
    });
    page.value = res.page;
    total.value = res.total;
    items.value = res.items;
    loaded.value = true;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载管理员审计日志失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  await loadLogs(page.value);
}

function handleFilterChange(): void {
  page.value = 1;
  void loadLogs(1);
}

function handleResetFilters(): void {
  actionFilter.value = '';
  targetTypeFilter.value = '';
  page.value = 1;
  void loadLogs(1);
}

function goToPage(nextPage: number): void {
  if (loading.value || nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) {
    return;
  }
  void loadLogs(nextPage);
}

onMounted(() => {
  void loadLogs(1);
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <!-- Non-empty Refresh Error Banner -->
    <div
      v-if="loadError && loaded"
      role="alert"
      class="flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-2.5 text-xs text-[var(--ph-danger)]"
    >
      <span class="min-w-0 break-words">{{ loadError }}</span>
      <button
        type="button"
        class="shrink-0 font-medium underline hover:opacity-80"
        @click="loadLogs(page)"
      >
        重试
      </button>
    </div>

    <section class="ph-card rounded-xl p-5 space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">管理员操作审计日志</h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            只读追踪全量后台变更记录（保留 180 天，已脱敏且不包含被拦截事件原文标题）
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <label for="audit-action-filter" class="sr-only">按操作类型筛选</label>
          <select
            id="audit-action-filter"
            v-model="actionFilter"
            class="ph-input rounded-xl px-3 py-1.5 text-xs"
            @change="handleFilterChange"
          >
            <option value="">全部操作</option>
            <option v-for="opt in ACTION_OPTIONS" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </option>
          </select>

          <label for="audit-target-filter" class="sr-only">按目标对象类型筛选</label>
          <select
            id="audit-target-filter"
            v-model="targetTypeFilter"
            class="ph-input rounded-xl px-3 py-1.5 text-xs"
            @change="handleFilterChange"
          >
            <option value="">全部对象</option>
            <option v-for="opt in TARGET_TYPE_OPTIONS" :key="opt.value" :value="opt.value">
              {{ opt.label }}
            </option>
          </select>

          <button
            v-if="actionFilter || targetTypeFilter"
            type="button"
            :disabled="loading"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
            @click="handleResetFilters"
          >
            重置
          </button>
        </div>
      </div>

      <!-- Loading Skeleton -->
      <div v-if="loading && !loaded" class="space-y-2" aria-busy="true">
        <div
          v-for="idx in 6"
          :key="idx"
          class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <!-- Initial Error -->
      <div
        v-else-if="loadError && !loaded"
        class="rounded-xl border border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm text-[var(--ph-text)]">{{ loadError }}</p>
        <button
          type="button"
          class="mt-3 rounded-xl border border-[var(--ph-border-strong)] px-4 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadLogs(1)"
        >
          重试
        </button>
      </div>

      <!-- Empty State -->
      <div
        v-else-if="items.length === 0"
        class="rounded-xl border border-dashed border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm font-medium text-[var(--ph-text)]">暂无审计日志记录</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          执行应急下架、用户变更、信源或 AI 预算调整后，系统将自动生成不可篡改的审计记录
        </p>
      </div>

      <!-- Audit Log Table -->
      <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[840px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-3 whitespace-nowrap">时间</th>
                <th class="px-3 py-3">操作人</th>
                <th class="px-3 py-3">操作类型</th>
                <th class="px-3 py-3">目标对象</th>
                <th class="px-3 py-3">原因</th>
                <th class="px-4 py-3">变更摘要 (before → after)</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <template v-for="item in items" :key="item.audit_id">
                <tr class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50">
                  <td
                    class="ph-tabular px-4 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]"
                  >
                    {{ formatDateTime(item.created_at) }}
                  </td>
                  <td class="max-w-[180px] px-3 py-3">
                    <div
                      class="truncate font-medium text-[var(--ph-text)]"
                      :title="item.actor_email"
                    >
                      {{ item.actor_email || item.actor_user_id }}
                    </div>
                    <div class="mt-0.5 font-mono text-[10px] text-[var(--ph-text-muted)]">
                      {{ item.actor_ip || '—' }}
                    </div>
                  </td>
                  <td class="px-3 py-3 whitespace-nowrap">
                    <span
                      :title="item.action"
                      :class="[
                        'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                        resolveActionMeta(item.action).badgeClass,
                      ]"
                    >
                      {{ resolveActionMeta(item.action).label }}
                    </span>
                  </td>
                  <td class="max-w-[180px] px-3 py-3">
                    <span class="text-[11px] text-[var(--ph-text-muted)]">
                      {{ resolveTargetTypeLabel(item.target_type) }}
                    </span>
                    <div
                      class="mt-0.5 truncate font-mono text-[11px] text-[var(--ph-text-secondary)]"
                      :title="item.target_id"
                    >
                      {{ item.target_id }}
                    </div>
                  </td>
                  <td class="max-w-[180px] px-3 py-3">
                    <span
                      v-if="item.reason"
                      class="block truncate text-[var(--ph-text-secondary)]"
                      :title="item.reason"
                    >
                      {{ item.reason }}
                    </span>
                    <span v-else class="text-[var(--ph-text-muted)]">—</span>
                  </td>
                  <td class="max-w-[260px] px-4 py-3">
                    <div v-if="hasSnapshot(item)" class="flex items-center justify-between gap-2">
                      <span
                        class="truncate font-mono text-[11px] text-[var(--ph-text-secondary)]"
                        :title="formatCompactSummary(item)"
                      >
                        {{ formatCompactSummary(item) }}
                      </span>
                      <button
                        type="button"
                        class="shrink-0 rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-0.5 text-[11px] text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                        @click="toggleExpand(item.audit_id)"
                      >
                        {{ expandedIds[item.audit_id] ? '收起' : '明细' }}
                      </button>
                    </div>
                    <span v-else class="text-[var(--ph-text-muted)]">—</span>
                  </td>
                </tr>

                <tr v-if="expandedIds[item.audit_id]" class="bg-[var(--ph-bg)]">
                  <td colspan="6" class="px-5 py-3.5">
                    <div
                      class="mb-2 flex flex-wrap items-center gap-3 font-mono text-[11px] text-[var(--ph-text-muted)]"
                    >
                      <span>audit_id: {{ item.audit_id }}</span>
                      <span>actor_user_id: {{ item.actor_user_id }}</span>
                      <span>action: {{ item.action }}</span>
                    </div>
                    <div class="grid gap-3 sm:grid-cols-2">
                      <div
                        class="min-w-0 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] p-3"
                      >
                        <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">
                          变更前 (before)
                        </p>
                        <pre
                          class="mt-1.5 overflow-x-auto font-mono text-[11px] leading-relaxed text-[var(--ph-text-secondary)]"
                          >{{ formatJsonBlock(item.before) }}</pre>
                      </div>
                      <div
                        class="min-w-0 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] p-3"
                      >
                        <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">
                          变更后 (after)
                        </p>
                        <pre
                          class="mt-1.5 overflow-x-auto font-mono text-[11px] leading-relaxed text-[var(--ph-text)]"
                          >{{ formatJsonBlock(item.after) }}</pre>
                      </div>
                    </div>
                  </td>
                </tr>
              </template>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Pagination -->
      <div
        v-if="loaded && total > 0"
        class="flex flex-wrap items-center justify-between gap-3 pt-1 text-xs text-[var(--ph-text-muted)]"
      >
        <span class="ph-tabular">第 {{ page }} / {{ totalPages }} 页（共 {{ total }} 条）</span>
        <div class="flex items-center gap-2">
          <button
            type="button"
            :disabled="loading || page <= 1"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-45"
            @click="goToPage(page - 1)"
          >
            上一页
          </button>
          <button
            type="button"
            :disabled="loading || page >= totalPages"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-45"
            @click="goToPage(page + 1)"
          >
            下一页
          </button>
        </div>
      </div>
    </section>
  </div>
</template>
