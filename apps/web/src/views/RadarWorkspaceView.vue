<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import QaAskPanel from '@/components/QaAskPanel.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import RadarActivityStrip from '@/components/radars/RadarActivityStrip.vue';
import RadarDigestCard from '@/components/radars/RadarDigestCard.vue';
import RadarFeedList from '@/components/radars/RadarFeedList.vue';
import RadarRuleDrawer from '@/components/radars/RadarRuleDrawer.vue';
import { ApiError, formatApiErrorMessage } from '@/services/api';
import {
  deliverRadarDigest,
  fetchRadarWorkspace,
  generateRadarDigest,
  markRadarViewed,
  updateRadar,
} from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useLibraryStore } from '@/stores/library';
import { useRadarsStore } from '@/stores/radars';
import type { RadarFeedItem, RadarItem, RadarWorkspacePayload } from '@/types/radars';
import { formatDateTime } from '@/utils/format';
import { resolveRadarSyncMeta } from '@/utils/radarStrategy';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const channelsStore = useChannelsStore();
const libraryStore = useLibraryStore();
const radarsStore = useRadarsStore();

const radarId = computed(() => String(route.params.id ?? '').trim());

const workspace = ref<RadarWorkspacePayload | null>(null);
const loading = ref(true);
const notFound = ref(false);
const loadError = ref<string | null>(null);
const feedback = ref<{
  type: 'success' | 'error';
  text: string;
  linkTo?: string;
  linkLabel?: string;
} | null>(null);

const markingViewed = ref(false);
const bookmarkingEventId = ref<string | null>(null);
const digestLoading = ref(false);
const deliveringDigest = ref(false);
const savingSchedule = ref(false);
const digestError = ref<string | null>(null);
const drawerOpen = ref(false);

function showFeedback(
  type: 'success' | 'error',
  text: string,
  link?: { to: string; label: string },
): void {
  feedback.value = { type, text, linkTo: link?.to, linkLabel: link?.label };
}

function isEventSaved(eventId: string): boolean {
  return libraryStore.isSaved(eventId);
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

  try {
    const [ws] = await Promise.all([
      fetchRadarWorkspace(targetId, 30),
      channelsStore.ensureLoaded(),
    ]);
    if (radarId.value !== targetId) return;
    workspace.value = ws;
    void libraryStore.syncStatus(ws.items.map((item) => item.event_id));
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

async function handleToggleSaveEvent(item: RadarFeedItem): Promise<void> {
  if (bookmarkingEventId.value) return;
  bookmarkingEventId.value = item.event_id;
  try {
    const isAlreadySaved = libraryStore.isSaved(item.event_id);
    const folder = workspace.value?.radar.name?.trim().slice(0, 32) || undefined;
    const tags = item.matched_terms
      .map((term) => term.trim())
      .filter((term) => term.length > 0 && term.length <= 24)
      .slice(0, 5);
    const res = isAlreadySaved
      ? await libraryStore.toggleSave(item.event_id)
      : await libraryStore.toggleSave(item.event_id, {
          ...(folder ? { folder } : {}),
          ...(tags.length > 0 ? { tags } : {}),
        });
    if (res.saved) {
      showFeedback('success', `已将「${item.title}」收入情报库`, {
        to: '/library',
        label: '查看情报库 →',
      });
    } else {
      showFeedback('success', `已从情报库移出「${item.title}」`);
    }
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '更新情报库状态失败，请稍后重试'));
  } finally {
    bookmarkingEventId.value = null;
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

  try {
    const digest = await generateRadarDigest(workspace.value.radar.radar_id, force);
    if (!workspace.value) return;
    workspace.value = {
      ...workspace.value,
      latest_digest: digest,
    };
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    digestError.value = formatApiErrorMessage(err, '生成主题简报失败，请稍后重试', {
      quotaExceeded: '今日主题简报次数已用完，请明天再试。',
      rateLimited: '主题简报生成过于频繁，请稍后再试。',
      unavailable: 'AI 服务暂时繁忙，请稍后再试。',
      timeout: '主题简报生成耗时较长，请稍后重试。',
    });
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
    if (res.delivered_channels > 0) {
      showFeedback('success', `已将主题简报推送至 ${res.delivered_channels} 个通知渠道`);
    } else if (res.skipped_channels > 0) {
      showFeedback(
        'error',
        `本次简报未送达外部渠道（已跳过 ${res.skipped_channels} 个渠道，请检查渠道状态或配置）`,
      );
    } else {
      showFeedback('error', '暂未配置启用的外部通知渠道，请先在消息中绑定飞书、钉钉、企微或邮箱');
    }
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    digestError.value = formatApiErrorMessage(err, '推送主题简报失败，请稍后重试');
  } finally {
    deliveringDigest.value = false;
  }
}

async function handleSaveDigestSchedule(payload: {
  enabled: boolean;
  time: string;
}): Promise<void> {
  if (!workspace.value || savingSchedule.value) return;
  const trimmedTime = payload.time.trim() || '08:00';
  if (!/^([01]\d|2[0-3]):[0-5]\d$/.test(trimmedTime)) {
    showFeedback('error', '请输入有效的时间格式（HH:mm，例如 08:00）');
    return;
  }

  savingSchedule.value = true;
  try {
    const updated = await updateRadar(workspace.value.radar.radar_id, {
      digest_schedule_enabled: payload.enabled,
      digest_schedule_time: trimmedTime,
    });
    if (!workspace.value) return;
    workspace.value = {
      ...workspace.value,
      radar: updated,
    };
    showFeedback(
      'success',
      updated.digest_schedule_enabled
        ? `已开启每日 ${updated.digest_schedule_time || trimmedTime}（北京时间）定时简报推送`
        : '已关闭每日定时简报推送',
    );
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '保存定时推送设置失败，请稍后重试'));
  } finally {
    savingSchedule.value = false;
  }
}

function handleRuleSaved(payload: { radar: RadarItem }): void {
  if (workspace.value) {
    workspace.value = {
      ...workspace.value,
      radar: payload.radar,
    };
  }
  radarsStore.upsertRadar(payload.radar);
  drawerOpen.value = false;
  showFeedback('success', `已保存「${payload.radar.name}」的追踪规则，后台正在同步匹配`);
}

async function handleRuleDeleted(radar: RadarItem): Promise<void> {
  radarsStore.removeRadar(radar.radar_id);
  drawerOpen.value = false;
  void authStore.refreshMe().catch(() => {});
  await router.push('/radars');
}

watch(
  radarId,
  () => {
    drawerOpen.value = false;
    void loadWorkspace();
  },
  { immediate: true },
);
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
    <PhStateCard
      v-else-if="notFound"
      class="mx-auto max-w-lg"
      variant="empty"
      code="404"
      title="雷达不存在或暂无权访问"
      description="该追踪雷达可能已被删除，请返回我的雷达列表查看其他主题。"
    >
      <template #actions>
        <RouterLink
          to="/radars"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
        >
          ← 返回我的雷达
        </RouterLink>
      </template>
    </PhStateCard>

    <!-- Load Error -->
    <PhStateCard
      v-else-if="loadError"
      class="mx-auto max-w-lg"
      variant="error"
      :title="loadError"
    >
      <template #actions>
        <button type="button" class="ph-btn ph-btn-secondary" @click="loadWorkspace()">
          重试加载
        </button>
        <RouterLink to="/radars" class="ph-btn ph-btn-secondary">
          返回我的雷达
        </RouterLink>
      </template>
    </PhStateCard>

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
              :disabled="digestLoading || workspace.items.length === 0"
              :title="
                workspace.items.length === 0 ? '暂未命中已通过事件，无法生成简报' : undefined
              "
              class="inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-50"
              @click="handleGenerateDigest(false)"
            >
              {{ digestLoading ? '简报整理中…' : '更新主题简报' }}
            </button>

            <RouterLink
              :to="{ path: '/reports', query: { create: '1', radarId: workspace.radar.radar_id } }"
              data-testid="radar-generate-report-link"
              class="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
            >
              生成专题研报
            </RouterLink>

            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text)] transition-colors hover:bg-[var(--ph-surface-subtle)]"
              @click="drawerOpen = true"
            >
              配置规则
            </button>
          </div>
        </div>

        <div class="mt-4 flex flex-wrap items-center gap-2.5">
          <h1
            class="min-w-0 break-words text-xl font-semibold tracking-tight text-[var(--ph-text)] sm:text-2xl"
          >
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
            :class="[
              'inline-flex shrink-0 items-center rounded-md px-2 py-0.5 text-[11px] font-medium',
              resolveRadarSyncMeta(workspace.radar.sync_status).badgeClass,
            ]"
          >
            {{ resolveRadarSyncMeta(workspace.radar.sync_status).label }}
          </span>
          <span
            v-if="workspace.unread_count > 0"
            class="ph-tabular inline-flex shrink-0 items-center rounded-full bg-[var(--ph-accent-soft)] px-2.5 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            新增 {{ workspace.unread_count }} 条进展
          </span>
        </div>

        <p
          v-if="workspace.radar.semantic_query"
          class="mt-2 text-sm leading-relaxed text-[var(--ph-text-secondary)]"
        >
          {{ workspace.radar.semantic_query }}
        </p>

        <div
          class="mt-3 flex flex-wrap items-center gap-x-4 gap-y-2 text-xs text-[var(--ph-text-muted)]"
        >
          <span class="ph-tabular">累计命中 {{ workspace.total_matched_count }} 起事件</span>
          <span class="ph-tabular">
            最近匹配：{{
              workspace.radar.last_matched_at
                ? formatDateTime(workspace.radar.last_matched_at)
                : '暂未命中'
            }}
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

      <FeedbackBanner
        v-if="feedback"
        :type="feedback.type"
        :text="feedback.text"
        @dismiss="feedback = null"
      >
        <template v-if="feedback.linkTo && feedback.linkLabel" #actions>
          <RouterLink
            :to="feedback.linkTo"
            class="shrink-0 font-semibold underline underline-offset-2"
          >
            {{ feedback.linkLabel }}
          </RouterLink>
        </template>
      </FeedbackBanner>

      <RadarDigestCard
        :radar="workspace.radar"
        :digest="workspace.latest_digest ?? null"
        :has-matched-events="workspace.items.length > 0"
        :digest-loading="digestLoading"
        :delivering-digest="deliveringDigest"
        :saving-schedule="savingSchedule"
        :digest-error="digestError"
        @generate="handleGenerateDigest"
        @deliver="handleDeliverDigest"
        @save-schedule="handleSaveDigestSchedule"
      />

      <!-- Main Workspace Grid: Progress Feed + 7d Activity & QA -->
      <div class="grid min-w-0 gap-6 lg:grid-cols-12 lg:items-start">
        <div class="min-w-0 space-y-5 lg:col-span-7">
          <RadarActivityStrip
            :activity="workspace.activity_7d"
            :total-matched-count="workspace.total_matched_count"
          />
          <RadarFeedList
            :items="workspace.items"
            :is-saved="isEventSaved"
            :saving-event-id="bookmarkingEventId"
            @toggle-save="handleToggleSaveEvent"
          />
        </div>

        <aside class="min-w-0 lg:sticky lg:top-6 lg:col-span-5">
          <QaAskPanel
            scope-type="radar"
            :scope-id="radarId"
            title="AI 问答"
            placeholder="针对该雷达持续追踪的事件进展提问…"
            :starter-questions="
              workspace.items.length === 0
                ? []
                : [
                    '这个专题最近有哪些新变化？',
                    '目前披露了哪些关键数据或时间节点？',
                    '不同媒体对这一专题的关注重点有何差异？',
                  ]
            "
            compact
          />
        </aside>
      </div>
    </template>

    <RadarRuleDrawer
      v-if="workspace"
      :open="drawerOpen"
      :radar="workspace.radar"
      allow-delete
      title-edit="配置雷达规则"
      id-prefix="ws-radar"
      @close="drawerOpen = false"
      @saved="handleRuleSaved"
      @deleted="handleRuleDeleted"
    />
  </div>
</template>
