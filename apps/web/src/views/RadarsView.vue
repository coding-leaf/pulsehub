<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import PushChannelsSummaryBanner from '@/components/notifications/PushChannelsSummaryBanner.vue';
import RadarRuleDrawer from '@/components/radars/RadarRuleDrawer.vue';
import { formatApiErrorMessage } from '@/services/api';
import { deleteRadar, fetchRadarTemplates, updateRadar } from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import { useChannelsStore } from '@/stores/channels';
import { useRadarsStore } from '@/stores/radars';
import type { RadarItem, RadarTemplate } from '@/types/radars';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime } from '@/utils/format';
import {
  formatRadarChannelSummary,
  resolveMatchStrategyLabel,
  resolveRadarSyncMeta,
} from '@/utils/radarStrategy';

const route = useRoute();
const router = useRouter();
const authStore = useAuthStore();
const channelsStore = useChannelsStore();
const radarsStore = useRadarsStore();

const radars = computed(() => radarsStore.radars);
const loading = ref(true);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const togglingId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);
const deletingId = ref<string | null>(null);

const drawerOpen = ref(false);
const editingRadar = ref<RadarItem | null>(null);
const selectedTemplate = ref<RadarTemplate | null>(null);
const prefillTopic = ref<string | null>(null);
const pendingTopic = ref<string | null>(null);
const templates = ref<RadarTemplate[]>([]);

const enabledCount = computed(() => radars.value.filter((item) => item.enabled).length);

const todayMatchQuota = computed(() => {
  return authStore.quotas.find((item) => item.metric === 'radar_matches') ?? null;
});

const radarCountDisplay = computed(() => Math.max(radars.value.length, authStore.radarCount));
const radarLimitDisplay = computed(() => authStore.radarLimit || 10);
const atRadarLimit = computed(() => radarCountDisplay.value >= radarLimitDisplay.value);

function formatReportScheduleBadge(radar: RadarItem): string {
  const freqLabel = radar.report_schedule_frequency === 'daily' ? '每日' : '每周一';
  const timeLabel = radar.report_schedule_time || '09:00';
  return `${freqLabel} ${timeLabel} 自动研报`;
}

function showFeedback(type: 'success' | 'error', text: string): void {
  feedback.value = { type, text };
}

async function loadInitialData(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    await Promise.all([
      radarsStore.refresh({ throwOnError: true }),
      channelsStore.ensureLoaded(),
      fetchRadarTemplates()
        .then((res) => {
          templates.value = res.items;
        })
        .catch(() => {
          templates.value = [];
        }),
    ]);
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载雷达列表失败，请稍后重试');
  } finally {
    loading.value = false;
    applyPendingTopic();
  }
}

function extractTopicQuery(raw: unknown): string | null {
  const value = Array.isArray(raw) ? raw[0] : raw;
  if (typeof value !== 'string') return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

function applyPendingTopic(): void {
  const topic = pendingTopic.value;
  if (!topic) return;
  pendingTopic.value = null;
  if (atRadarLimit.value) {
    showFeedback('error', '已达到当前套餐雷达数量上限，暂无法为该主题新建雷达');
    return;
  }
  editingRadar.value = null;
  selectedTemplate.value = null;
  prefillTopic.value = topic;
  drawerOpen.value = true;
}

function consumeTopicQuery(raw: unknown): void {
  const topic = extractTopicQuery(raw);
  if (!topic) return;
  pendingTopic.value = topic;
  const nextQuery = { ...route.query };
  delete nextQuery.topic;
  void router.replace({ query: nextQuery });
  if (!loading.value) {
    applyPendingTopic();
  }
}

function openCreateDrawer(): void {
  editingRadar.value = null;
  selectedTemplate.value = null;
  prefillTopic.value = null;
  drawerOpen.value = true;
}

function openCreateFromTemplate(tpl: RadarTemplate): void {
  editingRadar.value = null;
  selectedTemplate.value = tpl;
  prefillTopic.value = null;
  drawerOpen.value = true;
}

function openEditDrawer(radar: RadarItem): void {
  editingRadar.value = radar;
  selectedTemplate.value = null;
  prefillTopic.value = null;
  drawerOpen.value = true;
}

function handleDrawerClose(): void {
  drawerOpen.value = false;
  selectedTemplate.value = null;
  prefillTopic.value = null;
}

function handleRadarSaved(payload: { radar: RadarItem; isNew: boolean }): void {
  radarsStore.upsertRadar(payload.radar);
  drawerOpen.value = false;
  selectedTemplate.value = null;
  prefillTopic.value = null;
  showFeedback(
    'success',
    payload.isNew
      ? `已创建雷达「${payload.radar.name}」，新事件汇总后将自动匹配通知`
      : `已更新雷达「${payload.radar.name}」，规则正在同步匹配`,
  );
  void authStore.refreshMe().catch(() => {});
}

async function handleToggleRadar(radar: RadarItem): Promise<void> {
  if (togglingId.value) return;
  togglingId.value = radar.radar_id;
  try {
    const updated = await updateRadar(radar.radar_id, { enabled: !radar.enabled });
    radarsStore.upsertRadar(updated);
    showFeedback(
      'success',
      updated.enabled ? `已启用「${updated.name}」` : `已暂停「${updated.name}」`,
    );
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '切换雷达状态失败'));
  } finally {
    togglingId.value = null;
  }
}

async function handleDeleteRadar(radar: RadarItem): Promise<void> {
  if (deletingId.value) return;
  deletingId.value = radar.radar_id;
  try {
    await deleteRadar(radar.radar_id);
    radarsStore.removeRadar(radar.radar_id);
    confirmDeleteId.value = null;
    showFeedback('success', `已删除雷达「${radar.name}」`);
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '删除雷达失败'));
  } finally {
    deletingId.value = null;
  }
}

watch(
  () => route.query.topic,
  (raw) => {
    consumeTopicQuery(raw);
  },
  { immediate: true },
);

onMounted(() => {
  void loadInitialData();
});
</script>

<template>
  <div class="mx-auto max-w-[920px] space-y-6">
    <!-- Header -->
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">我的雷达</h1>
      </div>

      <button
        type="button"
        :disabled="atRadarLimit"
        class="inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-50"
        @click="openCreateDrawer"
      >
        <svg
          class="h-3.5 w-3.5"
          viewBox="0 0 24 24"
          fill="none"
          stroke="currentColor"
          stroke-width="2.4"
          aria-hidden="true"
        >
          <path d="M12 5v14M5 12h14" />
        </svg>
        <span>新建雷达</span>
      </button>
    </header>

    <!-- Usage Summary Bar -->
    <section
      class="ph-card flex flex-wrap items-center justify-between gap-3 rounded-xl px-4 py-3 text-xs text-[var(--ph-text-secondary)]"
    >
      <div class="flex flex-wrap items-center gap-x-5 gap-y-1.5">
        <span>
          已创建
          <strong class="ph-tabular font-semibold text-[var(--ph-text)]"
            >{{ radarCountDisplay }} / {{ radarLimitDisplay }}</strong
          >
          条雷达
        </span>
        <span class="text-[var(--ph-border-strong)]" aria-hidden="true">·</span>
        <span>
          运行中
          <strong class="ph-tabular font-semibold text-[var(--ph-text)]">{{ enabledCount }}</strong>
          条
        </span>
        <span class="text-[var(--ph-border-strong)]" aria-hidden="true">·</span>
        <span>
          今日匹配
          <strong class="ph-tabular font-semibold text-[var(--ph-text)]">
            {{ todayMatchQuota ? `${todayMatchQuota.used} / ${todayMatchQuota.limit}` : '0 / 100' }}
          </strong>
        </span>
      </div>
      <span v-if="atRadarLimit" class="text-[11px] font-medium text-[var(--ph-warning)]">
        已达到当前套餐雷达数量上限
      </span>
    </section>

    <!-- Push Channels Entry Banner -->
    <PushChannelsSummaryBanner />

    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <!-- Loading Skeleton -->
    <div v-if="loading" class="space-y-3" aria-busy="true">
      <div v-for="idx in 3" :key="idx" class="ph-card h-36 animate-pulse rounded-xl p-5">
        <div class="h-4 w-44 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-3 h-3 w-3/4 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-5 flex gap-2">
          <div class="h-6 w-16 rounded-full bg-[var(--ph-surface-subtle)]" />
          <div class="h-6 w-20 rounded-full bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>
    </div>

    <!-- Load Error -->
    <PhStateCard v-else-if="loadError" variant="error" :title="loadError">
      <template #actions>
        <button type="button" class="ph-btn ph-btn-secondary" @click="loadInitialData">
          重新加载
        </button>
      </template>
    </PhStateCard>

    <!-- Empty State -->
    <PhStateCard
      v-else-if="radars.length === 0"
      variant="empty"
      title="还没有设置追踪雷达"
      description="从下方推荐模板快速创建，或自定义关注对象与关键词。"
    >
      <template #actions>
        <button
          type="button"
          class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
          @click="openCreateDrawer"
        >
          新建第一条雷达
        </button>
        <RouterLink
          to="/notifications?tab=channels"
          class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
        >
          先去绑定飞书 / 企微 / 邮件
        </RouterLink>
      </template>

      <div
        v-if="templates.length > 0"
        data-testid="empty-template-grid"
        class="mt-6 grid gap-3 border-t border-[var(--ph-border)] pt-6 text-left sm:grid-cols-2 lg:grid-cols-3"
      >
        <button
          v-for="tpl in templates"
          :key="tpl.template_id"
          type="button"
          :data-testid="`empty-template-${tpl.template_id}`"
          class="ph-card-interactive flex flex-col items-start rounded-xl p-4 text-left"
          @click="openCreateFromTemplate(tpl)"
        >
          <span
            class="rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            {{ tpl.category }}
          </span>
          <span class="mt-2 text-sm font-semibold text-[var(--ph-text)]">{{ tpl.name }}</span>
          <span class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-muted)]">
            {{ tpl.description }}
          </span>
        </button>
      </div>
    </PhStateCard>

    <!-- Radar Cards -->
    <div v-else class="space-y-3">
      <div
        v-if="templates.length > 0 && !atRadarLimit"
        class="flex flex-wrap items-center gap-1.5 text-xs"
      >
        <span class="mr-1 text-[11px] text-[var(--ph-text-muted)]">从模板新建：</span>
        <button
          v-for="tpl in templates"
          :key="tpl.template_id"
          type="button"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
          @click="openCreateFromTemplate(tpl)"
        >
          + {{ tpl.name }}
        </button>
      </div>

      <article
        v-for="radar in radars"
        :key="radar.radar_id"
        class="ph-card-interactive rounded-xl p-5 transition-colors"
      >
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div class="min-w-0 flex-1">
            <div class="flex flex-wrap items-center gap-2">
              <RouterLink
                :to="`/radars/${encodeURIComponent(radar.radar_id)}`"
                class="text-base font-semibold text-[var(--ph-text)] transition-colors hover:text-[var(--ph-accent)]"
              >
                {{ radar.name }}
              </RouterLink>
              <span
                :class="[
                  'inline-flex items-center rounded-md px-2 py-0.5 text-[11px] font-medium',
                  radar.enabled
                    ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                    : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
                ]"
              >
                {{ radar.enabled ? '运行中' : '已暂停' }}
              </span>
              <span
                :data-testid="`radar-sync-badge-${radar.radar_id}`"
                :class="[
                  'inline-flex items-center rounded-md px-2 py-0.5 text-[11px] font-medium',
                  resolveRadarSyncMeta(radar.sync_status).badgeClass,
                ]"
              >
                {{ resolveRadarSyncMeta(radar.sync_status).label }}
              </span>
              <span
                v-if="radar.digest_schedule_enabled"
                :data-testid="`radar-schedule-badge-${radar.radar_id}`"
                class="ph-tabular inline-flex items-center rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
              >
                每日 {{ radar.digest_schedule_time || '08:00' }} 简报
              </span>
              <span
                v-if="radar.report_schedule_enabled"
                :data-testid="`radar-report-schedule-badge-${radar.radar_id}`"
                class="ph-tabular inline-flex items-center rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
              >
                {{ formatReportScheduleBadge(radar) }}
              </span>
              <span
                v-if="(radar.unread_count ?? 0) > 0"
                class="ph-tabular inline-flex items-center rounded-full bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
              >
                {{ radar.unread_count }} 条新进展
              </span>
              <span
                v-if="radar.origin_cluster_id"
                class="inline-flex items-center rounded-md border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-1.5 py-0.5 text-[10px] font-medium text-[var(--ph-text-secondary)]"
              >
                事件追踪
              </span>
            </div>

            <RouterLink
              :to="`/radars/${encodeURIComponent(radar.radar_id)}`"
              class="mt-2 block space-y-2"
            >
              <p
                v-if="radar.semantic_query"
                class="text-sm leading-relaxed text-[var(--ph-text-secondary)]"
              >
                {{ radar.semantic_query }}
              </p>

              <div
                v-if="radar.latest_digest_summary"
                class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/65 px-3.5 py-2.5"
              >
                <div
                  class="flex items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]"
                >
                  <span class="font-medium text-[var(--ph-accent)]">最新主题简报</span>
                  <span v-if="radar.latest_digest_at" class="ph-tabular font-mono">
                    {{ formatDateTime(radar.latest_digest_at) }}
                  </span>
                </div>
                <p
                  class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]"
                >
                  {{ stripInlineCiteTags(radar.latest_digest_summary) }}
                </p>
              </div>
            </RouterLink>
          </div>

          <!-- Controls -->
          <div class="flex shrink-0 flex-wrap items-center gap-2">
            <RouterLink
              :to="`/radars/${encodeURIComponent(radar.radar_id)}`"
              class="rounded-lg border border-[var(--ph-accent)]/40 bg-[var(--ph-accent-soft)] px-2.5 py-1 text-xs font-semibold text-[var(--ph-accent)] transition-colors hover:border-[var(--ph-accent)]"
            >
              进入追踪台
            </RouterLink>

            <button
              type="button"
              role="switch"
              :aria-checked="radar.enabled"
              :aria-label="`${radar.enabled ? '暂停' : '启用'}雷达 ${radar.name}`"
              :disabled="togglingId === radar.radar_id"
              :class="[
                'relative inline-flex h-5 w-9 shrink-0 cursor-pointer items-center rounded-full border border-transparent transition-colors disabled:opacity-50',
                radar.enabled ? 'bg-[var(--ph-accent)]' : 'bg-[var(--ph-border-strong)]',
              ]"
              @click="handleToggleRadar(radar)"
            >
              <span
                :class="[
                  'inline-block h-3.5 w-3.5 rounded-full bg-white transition-transform',
                  radar.enabled ? 'translate-x-4' : 'translate-x-0.5',
                ]"
              />
            </button>

            <button
              type="button"
              class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
              @click="openEditDrawer(radar)"
            >
              编辑
            </button>

            <template v-if="confirmDeleteId === radar.radar_id">
              <button
                type="button"
                :disabled="deletingId === radar.radar_id"
                class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-xs font-medium text-[var(--ph-on-danger)] hover:opacity-90 disabled:opacity-50"
                @click="handleDeleteRadar(radar)"
              >
                {{ deletingId === radar.radar_id ? '删除中' : '确认删除' }}
              </button>
              <button
                type="button"
                class="rounded-lg border border-[var(--ph-border)] px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)]"
                @click="confirmDeleteId = null"
              >
                取消
              </button>
            </template>
            <button
              v-else
              type="button"
              class="rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-danger)]/40 hover:text-[var(--ph-danger)]"
              @click="confirmDeleteId = radar.radar_id"
            >
              删除
            </button>
          </div>
        </div>

        <!-- Keywords & Entities -->
        <div
          v-if="radar.keywords.length > 0 || radar.entities.length > 0"
          class="mt-3 flex flex-wrap items-center gap-1.5"
        >
          <span
            v-for="kw in radar.keywords"
            :key="`kw-${kw}`"
            class="inline-flex items-center rounded-lg bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
          >
            # {{ kw }}
          </span>
          <span
            v-for="entity in radar.entities"
            :key="`ent-${entity}`"
            class="inline-flex items-center rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] text-[var(--ph-text-secondary)]"
          >
            @ {{ entity }}
          </span>
        </div>

        <!-- Metadata Footer -->
        <div
          class="mt-4 flex flex-wrap items-center gap-x-4 gap-y-1 border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]"
        >
          <span>
            频道范围：
            <template v-if="radar.channel_keys.length === 0">全部频道</template>
            <template v-else>
              {{ radar.channel_keys.map((key) => channelsStore.resolveLabel(key)).join(' · ') }}
            </template>
          </span>
          <span class="ph-tabular" :data-testid="`radar-channel-summary-${radar.radar_id}`">
            推送：{{ formatRadarChannelSummary(radar.notification_channel_ids) }}
          </span>
          <span class="ph-tabular">累计命中：{{ radar.total_matched_count ?? 0 }} 起</span>
          <span class="ph-tabular" :title="`匹配阈值 ${radar.min_match_score.toFixed(2)}`">
            匹配策略：{{ resolveMatchStrategyLabel(radar.min_match_score) }}
          </span>
          <span class="ph-tabular">
            最后命中：{{
              radar.last_matched_at ? formatDateTime(radar.last_matched_at) : '暂未命中'
            }}
          </span>
        </div>
      </article>
    </div>

    <RadarRuleDrawer
      :open="drawerOpen"
      :radar="editingRadar"
      :initial-template="selectedTemplate"
      :initial-topic="prefillTopic"
      id-prefix="radar-drawer"
      @close="handleDrawerClose"
      @saved="handleRadarSaved"
    />
  </div>
</template>
