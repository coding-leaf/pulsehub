<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminOverview } from '@/services/auth';
import type { AdminOverviewPayload } from '@/types/auth';

const overview = ref<AdminOverviewPayload | null>(null);
const loading = ref(true);
const errorMessage = ref<string | null>(null);

const metricCards = computed(() => {
  if (!overview.value) return [];
  return [
    {
      key: 'users_total',
      label: '注册用户',
      value: overview.value.users_total,
      hint: '当前平台注册账号总数',
    },
    {
      key: 'active_radars_total',
      label: '启用雷达',
      value: overview.value.active_radars_total,
      hint: '处于运行中的主题雷达规则',
    },
    {
      key: 'deliveries_24h',
      label: '24 小时投递',
      value: overview.value.deliveries_24h,
      hint: '近 24 小时雷达匹配投递次数',
    },
    {
      key: 'passed_events_total',
      label: '已放行事件',
      value: overview.value.passed_events_total,
      hint: '通过安全校验的公开事件簇',
    },
    {
      key: 'blocked_clusters_total',
      label: '安全拦截',
      value: overview.value.blocked_clusters_total,
      hint: '未通过合规门控的事件簇计数',
    },
  ];
});

async function loadOverview(): Promise<void> {
  loading.value = true;
  errorMessage.value = null;
  try {
    overview.value = await fetchAdminOverview();
  } catch (err) {
    errorMessage.value = formatApiErrorMessage(err, '加载运营概览数据失败');
  } finally {
    loading.value = false;
  }
}

onMounted(() => {
  void loadOverview();
});
</script>

<template>
  <div class="mx-auto max-w-[920px] space-y-6">
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          管理概览
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          仅管理员可见的平台运行与安全放行基础统计
        </p>
      </div>

      <button
        type="button"
        :disabled="loading"
        class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
        @click="loadOverview"
      >
        {{ loading ? '刷新中...' : '刷新数据' }}
      </button>
    </header>

    <div v-if="loading" class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3" aria-busy="true">
      <div v-for="idx in 5" :key="idx" class="ph-card h-28 animate-pulse rounded-xl p-5">
        <div class="h-3.5 w-20 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-4 h-7 w-16 rounded bg-[var(--ph-surface-subtle)]" />
      </div>
    </div>

    <section v-else-if="errorMessage" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">{{ errorMessage }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadOverview"
      >
        重试
      </button>
    </section>

    <section v-else class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
      <article
        v-for="card in metricCards"
        :key="card.key"
        class="ph-card rounded-xl p-5"
      >
        <p class="text-xs font-medium text-[var(--ph-text-secondary)]">
          {{ card.label }}
        </p>
        <p class="ph-tabular mt-2 text-3xl font-semibold tracking-tight text-[var(--ph-text)]">
          {{ card.value }}
        </p>
        <p class="mt-1.5 text-[11px] text-[var(--ph-text-muted)]">
          {{ card.hint }}
        </p>
      </article>
    </section>
  </div>
</template>
