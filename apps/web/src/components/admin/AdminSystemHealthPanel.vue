<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import AdminOpsAlertConfigPanel from '@/components/admin/AdminOpsAlertConfigPanel.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  fetchAdminSystemHealth,
  sendAdminTestAlert,
  triggerAdminHydrateShortArticles,
  triggerAdminRefreshTrends,
} from '@/services/admin';
import type {
  AdminDependencyStatus,
  AdminSystemHealthPayload,
  DependencyHealthStatus,
} from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const health = ref<AdminSystemHealthPayload | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);

const sendingAlert = ref(false);
const refreshingTrends = ref(false);
const hydratingArticles = ref(false);
const panelFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const testAlertFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const alertConfigPanelRef = ref<InstanceType<typeof AdminOpsAlertConfigPanel> | null>(null);

const WORKER_ROLE_LABELS: Record<string, string> = {
  consumer: '异步消费进程 (consumer)',
  scheduler: '定时调度进程 (scheduler)',
};

const dependencyEntries = computed<
  Array<{ key: string; label: string; info: AdminDependencyStatus }>
>(() => {
  if (!health.value) return [];
  return [
    { key: 'mongo', label: 'MongoDB 文档存储', info: health.value.dependencies.mongo },
    { key: 'redis', label: 'Redis 缓存与消息流', info: health.value.dependencies.redis },
  ];
});

function resolveDepBadge(status: DependencyHealthStatus): { label: string; cls: string } {
  if (status === 'UP') {
    return {
      label: '正常 (UP)',
      cls: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
    };
  }
  if (status === 'DOWN') {
    return {
      label: '异常 (DOWN)',
      cls: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
    };
  }
  return {
    label: '未知 (UNKNOWN)',
    cls: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
  };
}

function resolveWorkerLabel(role: string): string {
  return WORKER_ROLE_LABELS[role] ?? role;
}

function formatAgeSeconds(age: number | null | undefined): string {
  if (age === null || age === undefined || Number.isNaN(age) || age < 0) return '未上报';
  if (age < 60) return `${Math.round(age)} 秒前`;
  const min = Math.floor(age / 60);
  const rem = Math.round(age % 60);
  if (min < 60) return `${min} 分 ${rem} 秒前`;
  const hr = Math.floor(min / 60);
  return `${hr} 小时 ${min % 60} 分前`;
}

function formatCooldown(seconds: number): string {
  if (!Number.isFinite(seconds) || seconds <= 0) return '—';
  if (seconds % 60 === 0) return `${seconds / 60} 分钟`;
  return `${seconds} 秒`;
}

function formatLatency(ms: number | null | undefined): string {
  if (ms === null || ms === undefined || Number.isNaN(ms)) return '—';
  return `${ms} ms`;
}

async function loadHealth(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    health.value = await fetchAdminSystemHealth();
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载系统健康状态失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  const tasks: Promise<void>[] = [loadHealth()];
  if (alertConfigPanelRef.value) {
    tasks.push(alertConfigPanelRef.value.reload());
  }
  await Promise.allSettled(tasks);
}

async function handleSendTestAlert(origin: 'top' | 'config' = 'top'): Promise<void> {
  if (sendingAlert.value) return;
  sendingAlert.value = true;
  panelFeedback.value = null;
  testAlertFeedback.value = null;
  try {
    const res = await sendAdminTestAlert();
    const feedback = {
      type: (res.sent ? 'success' : 'error') as 'success' | 'error',
      text: res.sent
        ? `测试告警已发送（成功 ${res.channels_succeeded}/${res.channels_attempted} 个渠道）：${res.detail}`
        : `测试告警未发送（成功 ${res.channels_succeeded}/${res.channels_attempted} 个渠道）：${res.detail}`,
    };
    if (origin === 'config') {
      testAlertFeedback.value = feedback;
    } else {
      panelFeedback.value = feedback;
    }
  } catch (err) {
    const feedback = {
      type: 'error' as const,
      text: formatApiErrorMessage(err, '发送测试告警失败，请检查告警渠道配置'),
    };
    if (origin === 'config') {
      testAlertFeedback.value = feedback;
    } else {
      panelFeedback.value = feedback;
    }
  } finally {
    sendingAlert.value = false;
  }
}

async function handleRefreshTrends(): Promise<void> {
  if (refreshingTrends.value) return;
  refreshingTrends.value = true;
  panelFeedback.value = null;
  try {
    const res = await triggerAdminRefreshTrends({ days: 7 });
    panelFeedback.value = {
      type: 'success',
      text: `已派发 7 天趋势缓存刷新指令（指令 ID：${res.command_id}）`,
    };
  } catch (err) {
    panelFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '派发趋势缓存刷新指令失败'),
    };
  } finally {
    refreshingTrends.value = false;
  }
}

async function handleHydrateShortArticles(): Promise<void> {
  if (hydratingArticles.value) return;
  hydratingArticles.value = true;
  panelFeedback.value = null;
  try {
    const res = await triggerAdminHydrateShortArticles({ limit: 50 });
    panelFeedback.value = {
      type: 'success',
      text: `已派发短正文补全指令（最多 50 条，指令 ID：${res.command_id}）`,
    };
  } catch (err) {
    panelFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '派发短正文补全指令失败'),
    };
  } finally {
    hydratingArticles.value = false;
  }
}

onMounted(() => {
  void loadHealth();
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <!-- Action Feedback Banner -->
    <div
      v-if="panelFeedback"
      :role="panelFeedback.type === 'error' ? 'alert' : 'status'"
      aria-live="polite"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
        panelFeedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span class="min-w-0 break-words">{{ panelFeedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="panelFeedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Non-empty Refresh Error Banner -->
    <div
      v-if="loadError && health"
      role="alert"
      class="flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-2.5 text-xs text-[var(--ph-danger)]"
    >
      <span class="min-w-0 break-words">{{ loadError }}</span>
      <button
        type="button"
        class="shrink-0 font-medium underline hover:opacity-80"
        @click="loadHealth"
      >
        重试
      </button>
    </div>

    <!-- Initial Loading Skeleton -->
    <div v-if="loading && !health" class="space-y-4" aria-busy="true">
      <div class="ph-card h-24 animate-pulse rounded-xl p-5" />
      <div class="grid gap-3 sm:grid-cols-2">
        <div class="ph-card h-28 animate-pulse rounded-xl p-5" />
        <div class="ph-card h-28 animate-pulse rounded-xl p-5" />
      </div>
      <div class="ph-card h-44 animate-pulse rounded-xl p-5" />
    </div>

    <!-- Initial Error -->
    <section v-else-if="loadError && !health" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">{{ loadError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadHealth"
      >
        重试
      </button>
    </section>

    <template v-else-if="health">
      <!-- Overall Status & Quick Ops Bar -->
      <section class="ph-card rounded-xl p-5">
        <div class="flex flex-wrap items-start justify-between gap-4">
          <div class="min-w-0">
            <div class="flex flex-wrap items-center gap-2.5">
              <h2 class="text-sm font-semibold text-[var(--ph-text)]">系统健康与运维指令</h2>
              <span
                :class="[
                  'rounded-md px-2 py-0.5 text-[11px] font-semibold',
                  health.overall_status === 'UP'
                    ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                    : 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
                ]"
              >
                {{ health.overall_status === 'UP' ? '整体正常 (UP)' : '存在降级 (DEGRADED)' }}
              </span>
            </div>
            <p class="ph-tabular mt-1 text-xs text-[var(--ph-text-muted)]">
              最近探测时间：{{ formatDateTime(health.checked_at) }}
            </p>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <button
              type="button"
              :disabled="sendingAlert"
              class="rounded-xl border border-[var(--ph-warning)]/45 bg-[var(--ph-warning-soft)] px-3 py-1.5 text-xs font-medium text-[var(--ph-warning)] transition-colors hover:border-[var(--ph-warning)] disabled:opacity-50"
              @click="handleSendTestAlert('top')"
            >
              {{ sendingAlert ? '发送中...' : '发送测试告警' }}
            </button>

            <button
              type="button"
              :disabled="refreshingTrends"
              class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
              @click="handleRefreshTrends"
            >
              {{ refreshingTrends ? '派发中...' : '刷新趋势缓存 (7d)' }}
            </button>

            <button
              type="button"
              :disabled="hydratingArticles"
              class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
              @click="handleHydrateShortArticles"
            >
              {{ hydratingArticles ? '派发中...' : '触发短正文补全 (50条)' }}
            </button>
          </div>
        </div>
      </section>

      <!-- Dependency Probe Cards -->
      <div class="grid gap-3 sm:grid-cols-2">
        <article v-for="dep in dependencyEntries" :key="dep.key" class="ph-card rounded-xl p-5">
          <div class="flex items-center justify-between gap-2">
            <h3 class="text-xs font-semibold text-[var(--ph-text)]">{{ dep.label }}</h3>
            <span
              :class="[
                'rounded-md px-2 py-0.5 text-[11px] font-medium',
                resolveDepBadge(dep.info.status).cls,
              ]"
            >
              {{ resolveDepBadge(dep.info.status).label }}
            </span>
          </div>
          <p class="ph-tabular mt-2.5 text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
            {{ formatLatency(dep.info.latency_ms) }}
          </p>
          <p
            class="mt-1 truncate text-[11px] text-[var(--ph-text-muted)]"
            :title="dep.info.detail ?? ''"
          >
            {{ dep.info.detail || '探活响应正常' }}
          </p>
        </article>
      </div>

      <!-- Worker Heartbeats + Active Warnings Grid -->
      <div class="grid gap-4 lg:grid-cols-2">
        <!-- Worker Heartbeats -->
        <section class="ph-card rounded-xl p-5 space-y-3">
          <div class="flex items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-[var(--ph-text)]">Worker 进程心跳</h3>
            <span class="text-[11px] text-[var(--ph-text-muted)]">TTL 90s</span>
          </div>

          <div
            v-if="health.workers.length === 0"
            class="rounded-lg border border-dashed border-[var(--ph-border)] p-5 text-center text-xs text-[var(--ph-text-muted)]"
          >
            暂未检测到 Worker 心跳记录
          </div>

          <ul v-else class="space-y-2.5">
            <li
              v-for="worker in health.workers"
              :key="worker.role"
              class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-3"
            >
              <div class="flex flex-wrap items-center justify-between gap-2">
                <span class="text-xs font-medium text-[var(--ph-text)]">
                  {{ resolveWorkerLabel(worker.role) }}
                </span>
                <span
                  :class="[
                    'rounded-md px-2 py-0.5 text-[11px] font-medium',
                    worker.online
                      ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                      : 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
                  ]"
                >
                  {{ worker.online ? '在线' : '离线' }}
                </span>
              </div>
              <div
                class="ph-tabular mt-1.5 flex flex-wrap items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]"
              >
                <span class="truncate font-mono" :title="worker.consumer ?? ''">
                  {{ worker.consumer || '—' }}
                </span>
                <span>
                  {{ formatAgeSeconds(worker.age_seconds) }}
                  <template v-if="worker.updated_at">
                    · {{ formatDateTime(worker.updated_at) }}
                  </template>
                </span>
              </div>
            </li>
          </ul>
        </section>

        <!-- Alert Channels & Active Warnings -->
        <section class="ph-card rounded-xl p-5 space-y-3">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <h3 class="text-sm font-semibold text-[var(--ph-text)]">主动运维告警状态</h3>
            <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
              冷却窗口：{{ formatCooldown(health.alerts.cooldown_seconds) }}
            </span>
          </div>

          <div class="flex flex-wrap items-center gap-2">
            <span
              :class="[
                'rounded-md px-2.5 py-1 text-[11px] font-medium',
                health.alerts.webhook_configured
                  ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
              ]"
            >
              Webhook 通道：{{ health.alerts.webhook_configured ? '已配置' : '未配置' }}
            </span>
            <span
              :class="[
                'rounded-md px-2.5 py-1 text-[11px] font-medium',
                health.alerts.email_configured
                  ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                  : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
              ]"
            >
              邮件通道：{{ health.alerts.email_configured ? '已配置' : '未配置' }}
            </span>
          </div>

          <div
            v-if="health.alerts.active_warnings.length === 0"
            class="rounded-lg border border-[var(--ph-success)]/25 bg-[var(--ph-success-soft)] px-3.5 py-3 text-xs text-[var(--ph-success)]"
          >
            当前无活跃运维告警，核心指标均在安全阈值内。
          </div>

          <ul v-else class="space-y-2">
            <li
              v-for="(warning, idx) in health.alerts.active_warnings"
              :key="idx"
              class="rounded-lg border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] px-3.5 py-2 text-xs leading-relaxed text-[var(--ph-warning)]"
            >
              {{ warning }}
            </li>
          </ul>
        </section>
      </div>

      <!-- Redis Streams Table -->
      <section class="ph-card rounded-xl p-5 space-y-3">
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div>
            <h3 class="text-sm font-semibold text-[var(--ph-text)]">核心 Redis Streams 队列观测</h3>
            <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
              实时监测 6 条跨语言异步事件流的长度（XLEN）与消费组待确认积压（Pending）
            </p>
          </div>
          <button
            type="button"
            :disabled="loading"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="loadHealth"
          >
            {{ loading ? '探测中...' : '重新探测' }}
          </button>
        </div>

        <div class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
          <div class="min-w-0 overflow-x-auto">
            <table class="w-full min-w-[540px] border-collapse text-left text-xs">
              <thead>
                <tr
                  class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
                >
                  <th class="px-4 py-2.5">Stream 名称</th>
                  <th class="px-3 py-2.5 text-right">总长度 (XLEN)</th>
                  <th class="px-3 py-2.5 text-right">待确认 (Pending)</th>
                  <th class="px-4 py-2.5 text-right">状态</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-[var(--ph-border)]">
                <tr
                  v-for="st in health.streams"
                  :key="st.stream"
                  class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
                >
                  <td class="px-4 py-2.5 font-mono font-medium text-[var(--ph-text)]">
                    {{ st.stream }}
                  </td>
                  <td class="ph-tabular px-3 py-2.5 text-right text-[var(--ph-text-secondary)]">
                    {{ st.length }}
                  </td>
                  <td class="ph-tabular px-3 py-2.5 text-right">
                    <span
                      :class="
                        st.pending > 0
                          ? 'font-semibold text-[var(--ph-warning)]'
                          : 'text-[var(--ph-text-muted)]'
                      "
                    >
                      {{ st.pending }}
                    </span>
                  </td>
                  <td class="px-4 py-2.5 text-right">
                    <span
                      :class="[
                        'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                        st.stream === 'pulse:dlq' && st.length > 0
                          ? 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]'
                          : st.pending > 0
                            ? 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]'
                            : 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
                      ]"
                    >
                      {{
                        st.stream === 'pulse:dlq' && st.length > 0
                          ? '有死信'
                          : st.pending > 0
                            ? '有积压'
                            : '正常'
                      }}
                    </span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </section>
    </template>

    <!-- Online Ops Alert Config Panel (always accessible even if system-health probe fails) -->
    <AdminOpsAlertConfigPanel
      ref="alertConfigPanelRef"
      :sending-test-alert="sendingAlert"
      :test-alert-feedback="testAlertFeedback"
      @updated="loadHealth"
      @send-test-alert="handleSendTestAlert('config')"
      @clear-test-feedback="testAlertFeedback = null"
    />
  </div>
</template>
