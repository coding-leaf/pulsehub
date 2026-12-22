<script setup lang="ts">
import { computed, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import SafeCoverImage from '@/components/common/SafeCoverImage.vue';
import CitationSourceList from '@/components/event/CitationSourceList.vue';
import CiteChip from '@/components/event/CiteChip.vue';
import CitedText from '@/components/event/CitedText.vue';
import SourceChipStrip from '@/components/event/SourceChipStrip.vue';
import PushChannelsSummaryBanner from '@/components/notifications/PushChannelsSummaryBanner.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import { fetchChannels } from '@/services/events';
import { fetchNotificationChannels } from '@/services/notifications';
import {
  deleteRadar,
  deliverRadarDigest,
  generateRadarDigest,
  getRadarWorkspace,
  markRadarViewed,
  updateRadar,
} from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import type { ChannelItem } from '@/types/events';
import type { NotificationChannelItem } from '@/types/notifications';
import type { RadarWorkspacePayload } from '@/types/radars';
import {
  buildCitationIndex,
  extractCitedIds,
  lookupCitation,
  stripInlineCiteTags,
} from '@/utils/citations';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();

const radarId = computed(() => String(route.params.id ?? '').trim());

const workspace = ref<RadarWorkspacePayload | null>(null);
const channels = ref<ChannelItem[]>([]);
const deliveryChannels = ref<NotificationChannelItem[]>([]);
const deliveryChannelsLoading = ref(true);
const deliveryChannelsError = ref<string | null>(null);
const loading = ref(true);
const notFound = ref(false);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const markingViewed = ref(false);
const digestLoading = ref(false);
const deliveringDigest = ref(false);
const savingSchedule = ref(false);
const digestError = ref<string | null>(null);
const digestCitationsOpen = ref(true);
const activeDigestCiteId = ref<string | null>(null);
const digestScheduleEnabled = ref(false);
const digestScheduleTime = ref('08:00');

const drawerOpen = ref(false);
const savingRule = ref(false);
const ruleError = ref<string | null>(null);
const confirmDelete = ref(false);
const deletingRule = ref(false);

const keywordInput = ref('');
const entityInput = ref('');

const form = reactive({
  name: '',
  semantic_query: '',
  keywords: [] as string[],
  entities: [] as string[],
  channel_keys: [] as string[],
  min_match_score: 0.62,
  enabled: true,
});

const PRESET_SCORES = [
  { label: '宽泛发现', value: 0.52, hint: '覆盖更广' },
  { label: '均衡覆盖', value: 0.62, hint: '推荐默认' },
  { label: '精准匹配', value: 0.74, hint: '严格聚焦' },
] as const;

let highlightTimer: number | null = null;

const maxActivityCount = computed(() => {
  const pts = workspace.value?.activity_7d ?? [];
  return Math.max(1, ...pts.map((pt) => pt.count));
});

const digestCitationIndex = computed(() =>
  buildCitationIndex(workspace.value?.latest_digest?.citations),
);

function resolveKeyChangeCite(fact: string, citeId?: string | null) {
  const entry = lookupCitation(digestCitationIndex.value, citeId);
  if (!entry) return null;
  if (extractCitedIds(fact).has(entry.item.cite_id.toUpperCase())) {
    return null;
  }
  return entry;
}

function formatMatchStrategyLabel(score: number): string {
  if (score >= 0.7) return '精准匹配';
  if (score <= 0.55) return '宽泛发现';
  return '均衡覆盖';
}

function formatShortDay(dateStr: string): string {
  if (dateStr.length >= 10) return dateStr.slice(5, 10);
  return dateStr;
}

function activityBarHeightPercent(count: number): number {
  if (count <= 0) return 6;
  return Math.max(14, Math.round((count / maxActivityCount.value) * 100));
}

function showFeedback(type: 'success' | 'error', text: string): void {
  feedback.value = { type, text };
}

function syncFormFromWorkspace(payload: RadarWorkspacePayload): void {
  const r = payload.radar;
  form.name = r.name;
  form.semantic_query = r.semantic_query || '';
  form.keywords = [...r.keywords];
  form.entities = [...r.entities];
  form.channel_keys = [...r.channel_keys];
  form.min_match_score = r.min_match_score;
  form.enabled = r.enabled;
  digestScheduleEnabled.value = Boolean(r.digest_schedule_enabled);
  digestScheduleTime.value = r.digest_schedule_time || '08:00';
  keywordInput.value = '';
  entityInput.value = '';
  ruleError.value = null;
  confirmDelete.value = false;
}

async function loadWorkspace(): Promise<void> {
  const targetId = radarId.value;
  if (!targetId) {
    loading.value = false;
    notFound.value = true;
    workspace.value = null;
    return;
  }

  loading.value = true;
  notFound.value = false;
  loadError.value = null;
  digestError.value = null;
  activeDigestCiteId.value = null;

  try {
    const [ws, channelList] = await Promise.all([
      getRadarWorkspace(targetId, 30),
      fetchChannels().catch(() => [] as ChannelItem[]),
    ]);
    if (radarId.value !== targetId) return;
    workspace.value = ws;
    channels.value = channelList;
    digestCitationsOpen.value = (ws.latest_digest?.citations.length ?? 0) > 0;
    syncFormFromWorkspace(ws);
  } catch (err) {
    if (radarId.value !== targetId) return;
    workspace.value = null;
    if (err instanceof ApiError && err.isNotFound) {
      notFound.value = true;
    } else {
      loadError.value = formatApiErrorMessage(err, '加载雷达追踪台失败，请稍后重试');
    }
  } finally {
    if (radarId.value === targetId) {
      loading.value = false;
    }
  }
}

async function handleMarkViewed(): Promise<void> {
  if (!workspace.value || markingViewed.value || workspace.value.unread_count <= 0) return;
  markingViewed.value = true;
  try {
    await markRadarViewed(workspace.value.radar.radar_id);
    workspace.value = {
      ...workspace.value,
      unread_count: 0,
      items: workspace.value.items.map((item) => ({ ...item, is_new: false })),
    };
    showFeedback('success', '已将该雷达当前进展标记为已阅');
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '标记已阅失败，请稍后重试'));
  } finally {
    markingViewed.value = false;
  }
}

async function handleGenerateDigest(force = false): Promise<void> {
  if (!workspace.value || digestLoading.value) return;
  digestLoading.value = true;
  digestError.value = null;
  activeDigestCiteId.value = null;

  try {
    const digest = await generateRadarDigest(workspace.value.radar.radar_id, force);
    if (!workspace.value) return;
    workspace.value = {
      ...workspace.value,
      latest_digest: digest,
    };
    digestCitationsOpen.value = digest.citations.length > 0;
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    if (err instanceof ApiError) {
      if (err.isQuotaExceeded) {
        digestError.value = '今日主题简报次数已用完，请明天再试。';
      } else if (err.isRateLimited) {
        digestError.value = '主题简报生成过于频繁，请稍后再试。';
      } else if (err.isAiBudgetOrUnavailable) {
        digestError.value = 'AI 服务暂时繁忙，请稍后再试。';
      } else if (err.isTimeout) {
        digestError.value = '主题简报生成耗时较长，请稍后重试。';
      } else {
        digestError.value = formatApiErrorMessage(err, '生成主题简报失败，请稍后重试');
      }
    } else {
      digestError.value = formatApiErrorMessage(err, '生成主题简报失败，请稍后重试');
    }
  } finally {
    digestLoading.value = false;
  }
}

async function handleDeliverDigest(): Promise<void> {
  if (!workspace.value || deliveringDigest.value) return;
  deliveringDigest.value = true;
  digestError.value = null;

  try {
    const res = await deliverRadarDigest(workspace.value.radar.radar_id);
    if (!workspace.value) return;
    workspace.value = {
      ...workspace.value,
      latest_digest: res.digest,
    };
    digestCitationsOpen.value = res.digest.citations.length > 0;
    if (res.delivered_channels > 0) {
      showFeedback('success', `已将主题简报推送至 ${res.delivered_channels} 个通知渠道`);
    } else if (res.skipped_channels > 0) {
      showFeedback(
        'error',
        `本次简报未送达外部渠道（已跳过 ${res.skipped_channels} 个渠道，请检查渠道状态或配置）`,
      );
    } else {
      showFeedback('error', '暂未配置启用的外部通知渠道，请先在消息中心绑定飞书、钉钉、企微或邮箱');
    }
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    digestError.value = formatApiErrorMessage(err, '推送主题简报失败，请稍后重试');
  } finally {
    deliveringDigest.value = false;
  }
}

async function handleSaveDigestSchedule(): Promise<void> {
  if (!workspace.value || savingSchedule.value) return;
  const trimmedTime = digestScheduleTime.value.trim() || '08:00';
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(trimmedTime)) {
    showFeedback('error', '请输入有效的时间格式（HH:mm，例如 08:00）');
    return;
  }

  savingSchedule.value = true;
  try {
    const updated = await updateRadar(workspace.value.radar.radar_id, {
      digest_schedule_enabled: digestScheduleEnabled.value,
      digest_schedule_time: trimmedTime,
    });
    if (!workspace.value) return;
    workspace.value = {
      ...workspace.value,
      radar: updated,
    };
    digestScheduleEnabled.value = Boolean(updated.digest_schedule_enabled);
    digestScheduleTime.value = updated.digest_schedule_time || trimmedTime;
    showFeedback(
      'success',
      digestScheduleEnabled.value
        ? `已开启每日 ${digestScheduleTime.value}（北京时间）定时简报推送`
        : '已关闭每日定时简报推送',
    );
  } catch (err) {
    digestScheduleEnabled.value = Boolean(workspace.value.radar.digest_schedule_enabled);
    digestScheduleTime.value = workspace.value.radar.digest_schedule_time || '08:00';
    showFeedback('error', formatApiErrorMessage(err, '保存定时推送设置失败，请稍后重试'));
  } finally {
    savingSchedule.value = false;
  }
}

async function handleSelectDigestCite(citeId: string): Promise<void> {
  activeDigestCiteId.value = citeId;
  digestCitationsOpen.value = true;
  await nextTick();
  const targetEl = document.getElementById(`digest-cite-${citeId}`);
  if (targetEl) {
    const prefersReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
    targetEl.scrollIntoView({
      behavior: prefersReduced ? 'auto' : 'smooth',
      block: 'nearest',
    });
  }
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
  }
  highlightTimer = window.setTimeout(() => {
    if (activeDigestCiteId.value === citeId) {
      activeDigestCiteId.value = null;
    }
  }, 5500);
}

function openRuleDrawer(): void {
  if (workspace.value) {
    syncFormFromWorkspace(workspace.value);
  }
  drawerOpen.value = true;
}

function closeRuleDrawer(): void {
  if (savingRule.value || deletingRule.value) return;
  drawerOpen.value = false;
}

function appendTokens(target: string[], rawInput: string): void {
  const parts = rawInput
    .split(/[,，\n]/)
    .map((item) => item.trim())
    .filter((item) => item.length > 0 && item.length <= 32);

  for (const token of parts) {
    if (!target.includes(token) && target.length < 20) {
      target.push(token);
    }
  }
}

function commitKeywordInput(): void {
  if (!keywordInput.value.trim()) return;
  appendTokens(form.keywords, keywordInput.value);
  keywordInput.value = '';
}

function commitEntityInput(): void {
  if (!entityInput.value.trim()) return;
  appendTokens(form.entities, entityInput.value);
  entityInput.value = '';
}

function handleTagKeydown(ev: KeyboardEvent, kind: 'keywords' | 'entities'): void {
  if (ev.key === 'Enter' || ev.key === ',' || ev.key === '，') {
    ev.preventDefault();
    if (kind === 'keywords') commitKeywordInput();
    else commitEntityInput();
  }
}

function removeToken(list: string[], index: number): void {
  list.splice(index, 1);
}

function toggleChannelKey(channelKey: string): void {
  const idx = form.channel_keys.indexOf(channelKey);
  if (idx >= 0) form.channel_keys.splice(idx, 1);
  else form.channel_keys.push(channelKey);
}

async function handleSaveRule(): Promise<void> {
  if (!workspace.value || savingRule.value) return;
  ruleError.value = null;
  commitKeywordInput();
  commitEntityInput();

  const name = form.name.trim();
  const semanticQuery = form.semantic_query.trim();

  if (!name) {
    ruleError.value = '请填写雷达名称';
    return;
  }
  if (name.length > 60) {
    ruleError.value = '雷达名称不能超过 60 个字符';
    return;
  }
  if (semanticQuery.length > 300) {
    ruleError.value = '关注方向描述不能超过 300 个字符';
    return;
  }
  if (!semanticQuery && form.keywords.length === 0 && form.entities.length === 0) {
    ruleError.value = '请至少填写关注方向、关键词或关注对象之一';
    return;
  }

  savingRule.value = true;
  try {
    const updated = await updateRadar(workspace.value.radar.radar_id, {
      name,
      semantic_query: semanticQuery,
      keywords: [...form.keywords],
      entities: [...form.entities],
      channel_keys: [...form.channel_keys],
      min_match_score: Number(form.min_match_score.toFixed(2)),
      enabled: form.enabled,
    });
    workspace.value = {
      ...workspace.value,
      radar: updated,
    };
    drawerOpen.value = false;
    showFeedback('success', `已保存「${updated.name}」的追踪规则，后台正在同步匹配`);
  } catch (err) {
    ruleError.value = formatApiErrorMessage(err, '保存规则失败，请稍后重试');
  } finally {
    savingRule.value = false;
  }
}

async function handleDeleteRadar(): Promise<void> {
  if (!workspace.value || deletingRule.value) return;
  deletingRule.value = true;
  try {
    await deleteRadar(workspace.value.radar.radar_id);
    void authStore.refreshMe().catch(() => {});
    await router.push('/radars');
  } catch (err) {
    ruleError.value = formatApiErrorMessage(err, '删除雷达失败，请稍后重试');
    deletingRule.value = false;
  }
}

function handleEscapeKey(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && drawerOpen.value) {
    closeRuleDrawer();
  }
}

watch(
  radarId,
  () => {
    drawerOpen.value = false;
    void loadWorkspace();
  },
  { immediate: true },
);

async function loadDeliveryChannels(): Promise<void> {
  deliveryChannelsLoading.value = true;
  deliveryChannelsError.value = null;
  try {
    deliveryChannels.value = await fetchNotificationChannels();
  } catch (err) {
    deliveryChannelsError.value = formatApiErrorMessage(err, '推送渠道状态加载失败');
  } finally {
    deliveryChannelsLoading.value = false;
  }
}

onMounted(() => {
  void loadDeliveryChannels();
  window.addEventListener('keydown', handleEscapeKey);
});

onUnmounted(() => {
  window.removeEventListener('keydown', handleEscapeKey);
  if (highlightTimer !== null) {
    window.clearTimeout(highlightTimer);
    highlightTimer = null;
  }
});
</script>

<template>
  <div class="mx-auto min-w-0 max-w-[1140px] space-y-6">
    <!-- Loading Skeleton -->
    <div v-if="loading" class="space-y-5" aria-busy="true" aria-label="正在加载雷达追踪台">
      <div class="ph-card animate-pulse rounded-2xl p-6">
        <div class="h-4 w-24 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-3 h-7 w-1/2 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-4 flex gap-2">
          <div class="h-8 w-24 rounded-lg bg-[var(--ph-surface-subtle)]" />
          <div class="h-8 w-28 rounded-lg bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>
      <div class="ph-card h-44 animate-pulse rounded-2xl p-6" />
      <div class="ph-card h-56 animate-pulse rounded-2xl p-6" />
    </div>

    <!-- 404 Not Found -->
    <section
      v-else-if="notFound"
      class="mx-auto max-w-lg rounded-2xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-10 text-center"
    >
      <p class="font-mono text-xs font-semibold tracking-widest text-[var(--ph-text-muted)] uppercase">404</p>
      <h1 class="mt-2 text-lg font-semibold text-[var(--ph-text)]">雷达不存在或暂无权访问</h1>
      <p class="mt-1.5 text-sm text-[var(--ph-text-secondary)]">
        该追踪雷达可能已被删除，请返回我的雷达列表查看其他主题。
      </p>
      <RouterLink
        to="/radars"
        class="mt-6 inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
      >
        ← 返回我的雷达
      </RouterLink>
    </section>

    <!-- Load Error -->
    <section
      v-else-if="loadError"
      role="alert"
      class="mx-auto max-w-lg rounded-2xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] p-8 text-center"
    >
      <p class="text-sm font-medium text-[var(--ph-danger)]">{{ loadError }}</p>
      <div class="mt-4 flex items-center justify-center gap-3">
        <button
          type="button"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-4 py-1.5 text-xs font-medium text-[var(--ph-text)] hover:border-[var(--ph-accent)]"
          @click="loadWorkspace()"
        >
          重试加载
        </button>
        <RouterLink
          to="/radars"
          class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-4 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
        >
          返回我的雷达
        </RouterLink>
      </div>
    </section>

    <!-- Workspace Main -->
    <template v-else-if="workspace">
      <!-- Header Bar -->
      <header class="ph-card min-w-0 rounded-2xl p-5 sm:p-6">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <RouterLink
            to="/radars"
            class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-text)]"
          >
            <span aria-hidden="true">←</span>
            <span>我的雷达</span>
          </RouterLink>

          <div class="flex flex-wrap items-center gap-2">
            <button
              v-if="workspace.unread_count > 0"
              type="button"
              :disabled="markingViewed"
              class="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-3 py-1.5 text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-60"
              @click="handleMarkViewed"
            >
              {{ markingViewed ? '标记中…' : '标记已阅' }}
            </button>

            <button
              type="button"
              :disabled="digestLoading"
              class="inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
              @click="handleGenerateDigest(false)"
            >
              {{ digestLoading ? '简报整理中…' : '更新主题简报' }}
            </button>

            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text)] transition-colors hover:bg-[var(--ph-surface-subtle)]"
              @click="openRuleDrawer"
            >
              配置规则
            </button>
          </div>
        </div>

        <div class="mt-4 flex flex-wrap items-center gap-2.5">
          <h1 class="min-w-0 break-words text-xl font-semibold tracking-tight text-[var(--ph-text)] sm:text-2xl">
            {{ workspace.radar.name }}
          </h1>
          <span
            :class="[
              'inline-flex shrink-0 items-center rounded-md px-2 py-0.5 text-[11px] font-medium',
              workspace.radar.enabled
                ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
            ]"
          >
            {{ workspace.radar.enabled ? '运行中' : '已暂停' }}
          </span>
          <span
            v-if="workspace.unread_count > 0"
            class="ph-tabular inline-flex shrink-0 items-center rounded-full bg-[var(--ph-accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            新增 {{ workspace.unread_count }} 条进展
          </span>
        </div>

        <p v-if="workspace.radar.semantic_query" class="mt-2 text-sm leading-relaxed text-[var(--ph-text-secondary)]">
          {{ workspace.radar.semantic_query }}
        </p>

        <div class="mt-3 flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-[var(--ph-text-muted)]">
          <span class="ph-tabular">累计命中 {{ workspace.total_matched_count }} 起事件</span>
          <span class="ph-tabular">
            最近匹配：{{ workspace.radar.last_matched_at ? formatDateTime(workspace.radar.last_matched_at) : '暂未命中' }}
          </span>
          <RouterLink
            v-if="workspace.origin_event"
            :to="`/events/${encodeURIComponent(workspace.origin_event.event_id)}`"
            class="inline-flex items-center gap-1 font-medium text-[var(--ph-accent)] hover:underline"
          >
            <span>源事件：{{ workspace.origin_event.title }}</span>
            <span aria-hidden="true">→</span>
          </RouterLink>
          <RouterLink
            v-else-if="workspace.radar.origin_cluster_id"
            :to="`/events/${encodeURIComponent(workspace.radar.origin_cluster_id)}`"
            class="inline-flex items-center gap-1 font-medium text-[var(--ph-accent)] hover:underline"
          >
            <span>查看追踪源事件</span>
            <span aria-hidden="true">→</span>
          </RouterLink>
        </div>
      </header>

      <!-- Feedback Toast -->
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
        <span>{{ feedback.text }}</span>
        <button type="button" class="shrink-0 font-medium opacity-80 hover:opacity-100" @click="feedback = null">
          关闭
        </button>
      </div>

      <!-- AI Topic Digest Card -->
      <section class="ph-card min-w-0 rounded-2xl p-5 sm:p-6" aria-labelledby="digest-heading">
        <div class="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ph-border)] pb-3.5">
          <div>
            <h2 id="digest-heading" class="text-sm font-semibold text-[var(--ph-text)]">
              主题简报
            </h2>
            <p class="mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
              汇总近期相关事件的核心变化，每条要点均附原文出处
            </p>
          </div>

          <div class="flex flex-wrap items-center gap-2 text-[11px]">
            <span v-if="workspace.latest_digest" class="ph-tabular text-[var(--ph-text-muted)]">
              覆盖 {{ workspace.latest_digest.covered_event_count }} 起事件 · 更新于 {{ formatDateTime(workspace.latest_digest.generated_at) }}
            </span>
            <button
              v-if="workspace.latest_digest"
              type="button"
              :disabled="digestLoading"
              class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
              @click="handleGenerateDigest(true)"
            >
              重新生成
            </button>
            <button
              type="button"
              :disabled="deliveringDigest || digestLoading"
              class="rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-2.5 py-1 font-medium text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)] disabled:opacity-50"
              @click="handleDeliverDigest"
            >
              {{ deliveringDigest ? '推送中…' : '推送简报到通知渠道' }}
            </button>
          </div>
        </div>

        <!-- Daily Scheduled Digest Settings Bar -->
        <div class="mt-3.5 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/60 px-3.5 py-2.5 text-xs">
          <div class="flex flex-wrap items-center gap-3">
            <label class="inline-flex cursor-pointer items-center gap-2 font-medium text-[var(--ph-text)]">
              <input
                v-model="digestScheduleEnabled"
                type="checkbox"
                :disabled="savingSchedule"
                class="h-3.5 w-3.5 rounded accent-[var(--ph-accent)]"
                @change="handleSaveDigestSchedule"
              />
              <span>每日定时推送简报</span>
            </label>

            <div class="flex items-center gap-2">
              <label for="digest-schedule-time" class="sr-only">每日推送时间（北京时间）</label>
              <input
                id="digest-schedule-time"
                v-model="digestScheduleTime"
                type="time"
                :disabled="savingSchedule || !digestScheduleEnabled"
                class="ph-tabular rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2 py-1 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none disabled:opacity-50"
              />
              <span class="text-[11px] text-[var(--ph-text-muted)]">北京时间（默认 08:00）</span>
              <button
                v-if="digestScheduleEnabled"
                type="button"
                :disabled="savingSchedule"
                class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                @click="handleSaveDigestSchedule"
              >
                {{ savingSchedule ? '保存中…' : '保存时间' }}
              </button>
            </div>
          </div>

          <span
            v-if="workspace.radar.last_scheduled_digest_day"
            class="ph-tabular text-[11px] text-[var(--ph-text-muted)]"
          >
            最近定时推送：{{ workspace.radar.last_scheduled_digest_day }}
          </span>
        </div>

        <!-- Bound External Push Channels & Trigger Info -->
        <PushChannelsSummaryBanner
          class="mt-3"
          variant="inline"
          show-trigger-hint
          :channels="deliveryChannels"
          :loading="deliveryChannelsLoading"
          :error="deliveryChannelsError"
        />

        <div
          v-if="digestError"
          role="alert"
          class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-3 text-xs text-[var(--ph-danger)]"
        >
          {{ digestError }}
        </div>

        <div
          v-if="digestLoading"
          aria-live="polite"
          class="mt-4 space-y-2.5 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/60 p-4"
        >
          <div class="flex items-center gap-2 text-xs font-medium text-[var(--ph-text-secondary)]">
            <span class="h-2 w-2 animate-pulse rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
            <span>正在汇总近期相关报道并核对原文出处…</span>
          </div>
          <div class="animate-pulse space-y-2">
            <div class="h-3.5 w-full rounded bg-[var(--ph-border)]" />
            <div class="h-3.5 w-4/5 rounded bg-[var(--ph-border)]" />
          </div>
        </div>

        <div v-else-if="workspace.latest_digest" class="mt-4 space-y-4">
          <!-- Perplexity-Style Top Source Strip -->
          <SourceChipStrip
            v-if="workspace.latest_digest.citations.length > 0"
            :citations="workspace.latest_digest.citations"
            :active-cite-id="activeDigestCiteId"
            @select-cite="handleSelectDigestCite"
          />

          <div class="border-l-2 border-[var(--ph-accent)] pl-4 text-sm text-[var(--ph-text)]">
            <CitedText
              :text="workspace.latest_digest.summary"
              :citations="workspace.latest_digest.citations"
              :active-cite-id="activeDigestCiteId"
              @select-cite="handleSelectDigestCite"
            />
          </div>

          <ul
            v-if="workspace.latest_digest.key_changes.length > 0"
            class="space-y-2.5 rounded-xl bg-[var(--ph-surface-subtle)]/55 p-4"
          >
            <li
              v-for="(kc, idx) in workspace.latest_digest.key_changes"
              :key="`${idx}-${kc.cite_id ?? 'kc'}`"
              class="flex flex-wrap items-start justify-between gap-2 text-xs leading-relaxed"
            >
              <div class="flex min-w-0 flex-1 items-start gap-2">
                <span class="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-[var(--ph-accent)]" aria-hidden="true" />
                <span class="min-w-0 flex-1 text-[var(--ph-text)]">
                  <CitedText
                    :text="kc.fact"
                    :citations="workspace.latest_digest.citations"
                    :active-cite-id="activeDigestCiteId"
                    inline
                    @select-cite="handleSelectDigestCite"
                  />
                </span>
              </div>
              <div class="flex shrink-0 items-center gap-2">
                <RouterLink
                  v-if="kc.event_id"
                  :to="`/events/${encodeURIComponent(kc.event_id)}`"
                  class="text-[11px] font-medium text-[var(--ph-accent)] hover:underline"
                >
                  关联事件 →
                </RouterLink>
                <CiteChip
                  v-if="resolveKeyChangeCite(kc.fact, kc.cite_id)"
                  :cite-id="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.cite_id"
                  :display-number="resolveKeyChangeCite(kc.fact, kc.cite_id)!.index"
                  :source-name="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.source_name"
                  :source-title="resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.title"
                  :active="activeDigestCiteId === resolveKeyChangeCite(kc.fact, kc.cite_id)!.item.cite_id"
                  @select="handleSelectDigestCite"
                />
              </div>
            </li>
          </ul>

          <div v-if="workspace.latest_digest.citations.length > 0" class="border-t border-[var(--ph-border)] pt-3">
            <button
              type="button"
              :aria-expanded="digestCitationsOpen"
              class="inline-flex items-center gap-1.5 text-xs font-medium text-[var(--ph-accent)] hover:underline"
              @click="digestCitationsOpen = !digestCitationsOpen"
            >
              <span>{{ digestCitationsOpen ? '收起参考来源' : '展开参考来源' }}</span>
              <span class="ph-tabular font-mono">({{ workspace.latest_digest.citations.length }})</span>
            </button>
            <div v-show="digestCitationsOpen" class="mt-3">
              <CitationSourceList
                :citations="workspace.latest_digest.citations"
                :active-cite-id="activeDigestCiteId"
                id-prefix="digest-cite"
              />
            </div>
          </div>
        </div>

        <div v-else class="mt-4 flex flex-wrap items-center justify-between gap-4 rounded-xl bg-[var(--ph-surface-subtle)]/60 px-4 py-4">
          <p class="text-xs leading-relaxed text-[var(--ph-text-secondary)]">
            还没有生成该雷达的主题简报。点击右侧按钮，即可快速梳理近期最新变化与关键依据。
          </p>
          <button
            type="button"
            :disabled="digestLoading"
            class="shrink-0 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
            @click="handleGenerateDigest(false)"
          >
            生成主题简报
          </button>
        </div>
      </section>

      <!-- Main Workspace Grid: Progress Feed + 7d Activity & QA -->
      <div class="grid min-w-0 gap-6 lg:grid-cols-12 lg:items-start">
        <!-- Left 7 Cols: 7-Day Activity Strip + Progress Timeline -->
        <div class="min-w-0 space-y-5 lg:col-span-7">
          <!-- Lightweight 7-Day Activity Strip -->
          <section class="ph-card min-w-0 rounded-2xl p-5" aria-labelledby="activity-7d-heading">
            <div class="flex items-center justify-between gap-2">
              <h2 id="activity-7d-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
                近 7 日追踪活跃度
              </h2>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                累计 {{ workspace.total_matched_count }} 条命中
              </span>
            </div>

            <div
              v-if="workspace.activity_7d.length > 0"
              class="mt-4 grid grid-cols-7 items-end gap-2 pt-2"
            >
              <div
                v-for="pt in workspace.activity_7d"
                :key="pt.date"
                :title="`${pt.date}：命中 ${pt.count} 条`"
                class="flex min-w-0 flex-col items-center gap-1.5"
              >
                <span class="ph-tabular font-mono text-[10px] text-[var(--ph-text-muted)]">
                  {{ pt.count }}
                </span>
                <div class="flex h-16 w-full max-w-[32px] items-end rounded-md bg-[var(--ph-surface-subtle)] p-1">
                  <div
                    :style="{ height: `${activityBarHeightPercent(pt.count)}%` }"
                    :class="[
                      'w-full rounded-sm transition-all',
                      pt.count > 0 ? 'bg-[var(--ph-accent)]' : 'bg-[var(--ph-border-strong)]/40',
                    ]"
                  />
                </div>
                <span class="ph-tabular font-mono text-[10px] text-[var(--ph-text-muted)]">
                  {{ formatShortDay(pt.date) }}
                </span>
              </div>
            </div>
            <p v-else class="mt-3 text-xs text-[var(--ph-text-muted)]">暂无近 7 日追踪统计。</p>
          </section>

          <!-- Progress Event Feed -->
          <section class="min-w-0 space-y-3.5" aria-labelledby="radar-feed-heading">
            <div class="flex items-center justify-between gap-2">
              <h2 id="radar-feed-heading" class="text-xs font-semibold tracking-wider text-[var(--ph-text-muted)] uppercase">
                进展事件时间流
              </h2>
              <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
                {{ workspace.items.length }} 条记录
              </span>
            </div>

            <div
              v-if="workspace.items.length === 0"
              class="ph-card rounded-2xl p-8 text-center"
            >
              <p class="text-sm font-medium text-[var(--ph-text)]">暂未匹配到新的相关动态</p>
              <p class="mt-1.5 text-xs text-[var(--ph-text-muted)]">
                当有匹配该主题的新事件更新时，会按时间倒序自动汇总到这里。
              </p>
            </div>

            <article
              v-for="item in workspace.items"
              :key="item.delivery_id"
              class="ph-card-interactive min-w-0 rounded-2xl p-5"
            >
              <div class="flex items-start justify-between gap-4">
                <div class="min-w-0 flex-1">
                  <div class="flex flex-wrap items-center gap-2 text-xs">
                    <span
                      v-if="item.is_new"
                      class="rounded-md bg-[var(--ph-accent)] px-1.5 py-0.5 text-[10px] font-semibold text-white dark:text-[#0f1414]"
                    >
                      新进展
                    </span>
                    <span class="font-medium text-[var(--ph-accent)]">
                      {{ resolveChannelLabel(item.channel_key, channels) }}
                    </span>
                    <span class="ph-tabular font-mono text-[11px] text-[var(--ph-text-muted)]">
                      匹配度 {{ Math.round(item.match_score * 100) }}%
                    </span>
                    <time :datetime="item.matched_at" class="ph-tabular ml-auto font-mono text-[11px] text-[var(--ph-text-muted)]">
                      {{ formatDateTime(item.matched_at) }}
                    </time>
                  </div>

                  <RouterLink
                    :to="`/events/${encodeURIComponent(item.event_id)}`"
                    class="mt-2 block text-base font-semibold leading-snug text-[var(--ph-text)] transition-colors hover:text-[var(--ph-accent)]"
                  >
                    {{ item.title }}
                  </RouterLink>

                  <p
                    v-if="item.summary_lead"
                    class="mt-2 line-clamp-2 text-[13.5px] leading-[1.68] text-[var(--ph-text-secondary)]"
                  >
                    {{ stripInlineCiteTags(item.summary_lead) }}
                  </p>
                </div>

                <SafeCoverImage
                  v-if="item.cover_image_url"
                  :src="item.cover_image_url"
                  :alt="item.title"
                  aspect-class="w-24 h-18 sm:w-32 sm:h-22 rounded-lg shrink-0"
                />
              </div>

              <div class="mt-3.5 flex flex-wrap items-center justify-between gap-2 border-t border-[var(--ph-border)] pt-3">
                <div class="flex flex-wrap items-center gap-1.5">
                  <span
                    v-for="src in (item.source_names ?? []).slice(0, 3)"
                    :key="src"
                    class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                  >
                    {{ src }}
                  </span>
                  <span
                    v-for="term in item.matched_terms.slice(0, 3)"
                    :key="`term-${term}`"
                    class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
                  >
                    # {{ term }}
                  </span>
                </div>

                <RouterLink
                  :to="`/events/${encodeURIComponent(item.event_id)}`"
                  class="shrink-0 text-xs font-medium text-[var(--ph-accent)] hover:underline"
                >
                  查看详情 →
                </RouterLink>
              </div>
            </article>
          </section>
        </div>

        <!-- Right 5 Cols: Radar-Scoped In-Corpus AI Q&A -->
        <aside class="min-w-0 lg:sticky lg:top-6 lg:col-span-5">
          <QaAskPanel
            scope-type="radar"
            :scope-id="radarId"
            title="AI 问答"
            placeholder="针对该雷达持续追踪的事件进展提问…"
            :starter-questions="[
              '这个专题最近有哪些新变化？',
              '目前披露了哪些关键数据或时间节点？',
              '不同媒体对这一专题的关注重点有何差异？',
            ]"
            compact
          />
        </aside>
      </div>
    </template>

    <!-- Rule Config Slide-Over Drawer -->
    <div
      v-if="drawerOpen"
      class="fixed inset-0 z-50 flex justify-end bg-black/35"
      role="dialog"
      aria-modal="true"
      aria-labelledby="workspace-rule-drawer-title"
      @click.self="closeRuleDrawer"
    >
      <div class="ph-scroll flex h-full w-full max-w-[480px] flex-col overflow-y-auto border-l border-[var(--ph-border)] bg-[var(--ph-surface)] p-6">
        <div class="flex items-center justify-between border-b border-[var(--ph-border)] pb-4">
          <h2 id="workspace-rule-drawer-title" class="text-base font-semibold text-[var(--ph-text)]">
            配置雷达规则
          </h2>
          <button
            type="button"
            aria-label="关闭规则配置面板"
            class="rounded-lg p-1.5 text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
            @click="closeRuleDrawer"
          >
            <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </div>

        <div
          v-if="ruleError"
          role="alert"
          class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs text-[var(--ph-danger)]"
        >
          {{ ruleError }}
        </div>

        <form class="mt-5 flex flex-1 flex-col gap-5" @submit.prevent="handleSaveRule">
          <div>
            <label for="ws-radar-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              雷达名称 <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="ws-radar-name"
              v-model="form.name"
              type="text"
              maxlength="60"
              required
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <div>
            <div class="flex items-center justify-between">
              <label for="ws-radar-semantic" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                关注方向
              </label>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ form.semantic_query.length }} / 300
              </span>
            </div>
            <textarea
              id="ws-radar-semantic"
              v-model="form.semantic_query"
              rows="3"
              maxlength="300"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <div>
            <label for="ws-radar-keywords" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              关键词 <span class="font-normal text-[var(--ph-text-muted)]">(回车或逗号添加)</span>
            </label>
            <div class="mt-1.5 flex gap-2">
              <input
                id="ws-radar-keywords"
                v-model="keywordInput"
                type="text"
                maxlength="32"
                placeholder="输入关键词后按 Enter"
                class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-sm text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
                @keydown="handleTagKeydown($event, 'keywords')"
                @blur="commitKeywordInput"
              />
              <button
                type="button"
                class="rounded-xl border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                @click="commitKeywordInput"
              >
                添加
              </button>
            </div>
            <div v-if="form.keywords.length > 0" class="mt-2 flex flex-wrap gap-1.5">
              <span
                v-for="(kw, idx) in form.keywords"
                :key="kw"
                class="inline-flex items-center gap-1 rounded-lg bg-[var(--ph-accent-soft)] px-2.5 py-1 text-xs font-medium text-[var(--ph-accent)]"
              >
                <span>{{ kw }}</span>
                <button
                  type="button"
                  :aria-label="`移除关键词 ${kw}`"
                  class="opacity-70 hover:opacity-100"
                  @click="removeToken(form.keywords, idx)"
                >
                  ×
                </button>
              </span>
            </div>
          </div>

          <div>
            <label for="ws-radar-entities" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              关注对象 <span class="font-normal text-[var(--ph-text-muted)]">(公司、机构或产品名)</span>
            </label>
            <div class="mt-1.5 flex gap-2">
              <input
                id="ws-radar-entities"
                v-model="entityInput"
                type="text"
                maxlength="32"
                placeholder="输入公司、机构或产品名后按 Enter"
                class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-sm text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
                @keydown="handleTagKeydown($event, 'entities')"
                @blur="commitEntityInput"
              />
              <button
                type="button"
                class="rounded-xl border border-[var(--ph-border-strong)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                @click="commitEntityInput"
              >
                添加
              </button>
            </div>
            <div v-if="form.entities.length > 0" class="mt-2 flex flex-wrap gap-1.5">
              <span
                v-for="(entity, idx) in form.entities"
                :key="entity"
                class="inline-flex items-center gap-1 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)]"
              >
                <span>{{ entity }}</span>
                <button
                  type="button"
                  :aria-label="`移除实体 ${entity}`"
                  class="opacity-70 hover:opacity-100"
                  @click="removeToken(form.entities, idx)"
                >
                  ×
                </button>
              </span>
            </div>
          </div>

          <div>
            <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              关注频道 <span class="font-normal text-[var(--ph-text-muted)]">(不选则默认覆盖全频道)</span>
            </span>
            <div class="mt-2 flex flex-wrap gap-1.5">
              <button
                type="button"
                :class="[
                  'rounded-lg border px-2.5 py-1 text-xs transition-colors',
                  form.channel_keys.length === 0
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
                @click="form.channel_keys = []"
              >
                全部频道
              </button>
              <button
                v-for="ch in channels"
                :key="ch.channel_key"
                type="button"
                :class="[
                  'rounded-lg border px-2.5 py-1 text-xs transition-colors',
                  form.channel_keys.includes(ch.channel_key)
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] font-semibold text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
                @click="toggleChannelKey(ch.channel_key)"
              >
                {{ ch.display_name }}
              </button>
            </div>
          </div>

          <div>
            <div class="flex items-center justify-between">
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">匹配策略</span>
              <span class="ph-tabular text-xs font-semibold text-[var(--ph-accent)]">
                {{ formatMatchStrategyLabel(form.min_match_score) }}
                <span class="ml-1 font-normal text-[var(--ph-text-muted)]">
                  (阈值 {{ form.min_match_score.toFixed(2) }})
                </span>
              </span>
            </div>
            <div class="mt-2 grid grid-cols-3 gap-2">
              <button
                v-for="preset in PRESET_SCORES"
                :key="preset.value"
                type="button"
                :class="[
                  'rounded-xl border px-2.5 py-2 text-left transition-colors',
                  Math.abs(form.min_match_score - preset.value) < 0.02
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
                @click="form.min_match_score = preset.value"
              >
                <div class="text-xs font-semibold">{{ preset.label }}</div>
                <div class="mt-0.5 text-[10px] opacity-80">{{ preset.hint }}</div>
              </button>
            </div>
            <input
              v-model.number="form.min_match_score"
              type="range"
              min="0.4"
              max="0.95"
              step="0.01"
              aria-label="微调匹配阈值"
              class="mt-3 w-full accent-[var(--ph-accent)]"
            />
            <p class="mt-1 text-[10px] text-[var(--ph-text-muted)]">
              阈值越高匹配越严格，推荐默认「均衡覆盖」。
            </p>
          </div>

          <label class="flex cursor-pointer items-center justify-between rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5">
            <div>
              <div class="text-xs font-medium text-[var(--ph-text)]">启用该雷达</div>
              <div class="text-[11px] text-[var(--ph-text-muted)]">启用后会持续匹配新事件并写入进展流</div>
            </div>
            <input v-model="form.enabled" type="checkbox" class="h-4 w-4 accent-[var(--ph-accent)]" />
          </label>

          <!-- Delete Radar Zone -->
          <div class="rounded-xl border border-[var(--ph-danger)]/25 bg-[var(--ph-danger-soft)]/50 p-3.5">
            <div class="flex flex-wrap items-center justify-between gap-2">
              <span class="text-xs font-medium text-[var(--ph-danger)]">删除此追踪雷达</span>
              <div v-if="confirmDelete" class="flex items-center gap-2">
                <button
                  type="button"
                  :disabled="deletingRule"
                  class="rounded-lg bg-[var(--ph-danger)] px-3 py-1 text-xs font-semibold text-white hover:opacity-90 disabled:opacity-50"
                  @click="handleDeleteRadar"
                >
                  {{ deletingRule ? '删除中…' : '确认删除' }}
                </button>
                <button
                  type="button"
                  class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)]"
                  @click="confirmDelete = false"
                >
                  取消
                </button>
              </div>
              <button
                v-else
                type="button"
                class="rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-surface)] px-3 py-1 text-xs font-medium text-[var(--ph-danger)] hover:bg-[var(--ph-danger-soft)]"
                @click="confirmDelete = true"
              >
                删除雷达
              </button>
            </div>
          </div>

          <div class="mt-auto flex items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4">
            <button
              type="button"
              :disabled="savingRule"
              class="rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
              @click="closeRuleDrawer"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="savingRule"
              class="rounded-xl bg-[var(--ph-accent)] px-5 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
            >
              {{ savingRule ? '保存中…' : '保存修改' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>
