<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue';
import PushChannelsSummaryBanner from '@/components/notifications/PushChannelsSummaryBanner.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchChannels } from '@/services/events';
import { fetchNotificationChannels } from '@/services/notifications';
import { createRadar, deleteRadar, fetchRadars, updateRadar } from '@/services/radars';
import { useAuthStore } from '@/stores/auth';
import type { ChannelItem } from '@/types/events';
import type { NotificationChannelItem } from '@/types/notifications';
import type { RadarItem } from '@/types/radars';
import { stripInlineCiteTags } from '@/utils/citations';
import { formatDateTime, resolveChannelLabel } from '@/utils/format';

const authStore = useAuthStore();

const radars = ref<RadarItem[]>([]);
const channels = ref<ChannelItem[]>([]);
const deliveryChannels = ref<NotificationChannelItem[]>([]);
const deliveryChannelsLoading = ref(true);
const deliveryChannelsError = ref<string | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const togglingId = ref<string | null>(null);
const confirmDeleteId = ref<string | null>(null);
const deletingId = ref<string | null>(null);

const drawerOpen = ref(false);
const editingRadarId = ref<string | null>(null);
const saving = ref(false);
const formError = ref<string | null>(null);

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

const enabledCount = computed(() => radars.value.filter((item) => item.enabled).length);

const todayMatchQuota = computed(() => {
  return authStore.quotas.find((item) => item.metric === 'radar_matches') ?? null;
});

const radarCountDisplay = computed(() => Math.max(radars.value.length, authStore.radarCount));
const radarLimitDisplay = computed(() => authStore.radarLimit || 10);
const atRadarLimit = computed(() => radarCountDisplay.value >= radarLimitDisplay.value);

function matchStrategyLabel(score: number): string {
  if (score <= 0.55) return '宽泛发现';
  if (score <= 0.68) return '均衡覆盖';
  return '精准匹配';
}

function showFeedback(type: 'success' | 'error', text: string): void {
  feedback.value = { type, text };
}

async function loadInitialData(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const [radarList, channelList] = await Promise.all([
      fetchRadars(),
      fetchChannels().catch(() => [] as ChannelItem[]),
    ]);
    radars.value = radarList;
    channels.value = channelList;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载雷达列表失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

function resetForm(): void {
  form.name = '';
  form.semantic_query = '';
  form.keywords = [];
  form.entities = [];
  form.channel_keys = [];
  form.min_match_score = 0.62;
  form.enabled = true;
  keywordInput.value = '';
  entityInput.value = '';
  formError.value = null;
}

function openCreateDrawer(): void {
  editingRadarId.value = null;
  resetForm();
  drawerOpen.value = true;
}

function openEditDrawer(radar: RadarItem): void {
  editingRadarId.value = radar.radar_id;
  form.name = radar.name;
  form.semantic_query = radar.semantic_query || '';
  form.keywords = [...radar.keywords];
  form.entities = [...radar.entities];
  form.channel_keys = [...radar.channel_keys];
  form.min_match_score = radar.min_match_score;
  form.enabled = radar.enabled;
  keywordInput.value = '';
  entityInput.value = '';
  formError.value = null;
  drawerOpen.value = true;
}

function closeDrawer(): void {
  if (saving.value) return;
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
    if (kind === 'keywords') {
      commitKeywordInput();
    } else {
      commitEntityInput();
    }
  }
}

function removeToken(list: string[], index: number): void {
  list.splice(index, 1);
}

function toggleChannelKey(channelKey: string): void {
  const idx = form.channel_keys.indexOf(channelKey);
  if (idx >= 0) {
    form.channel_keys.splice(idx, 1);
  } else {
    form.channel_keys.push(channelKey);
  }
}

async function handleSaveRadar(): Promise<void> {
  if (saving.value) return;
  formError.value = null;
  commitKeywordInput();
  commitEntityInput();

  const name = form.name.trim();
  const semanticQuery = form.semantic_query.trim();

  if (!name) {
    formError.value = '请填写雷达名称';
    return;
  }
  if (name.length > 60) {
    formError.value = '雷达名称不能超过 60 个字符';
    return;
  }
  if (semanticQuery.length > 300) {
    formError.value = '关注方向描述不能超过 300 个字符';
    return;
  }
  if (!semanticQuery && form.keywords.length === 0 && form.entities.length === 0) {
    formError.value = '请至少填写关注方向、关键词或关注对象之一';
    return;
  }

  saving.value = true;
  try {
    const payload = {
      name,
      semantic_query: semanticQuery,
      keywords: [...form.keywords],
      entities: [...form.entities],
      channel_keys: [...form.channel_keys],
      min_match_score: Number(form.min_match_score.toFixed(2)),
      enabled: form.enabled,
    };

    if (editingRadarId.value) {
      const updated = await updateRadar(editingRadarId.value, payload);
      const idx = radars.value.findIndex((item) => item.radar_id === updated.radar_id);
      if (idx >= 0) {
        radars.value[idx] = updated;
      }
      showFeedback('success', `已更新雷达「${updated.name}」，规则正在同步匹配`);
    } else {
      const created = await createRadar(payload);
      radars.value.unshift(created);
      showFeedback('success', `已创建雷达「${created.name}」，新事件汇总后将自动匹配通知`);
    }

    drawerOpen.value = false;
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '保存雷达失败，请稍后重试');
  } finally {
    saving.value = false;
  }
}

async function handleToggleRadar(radar: RadarItem): Promise<void> {
  if (togglingId.value) return;
  togglingId.value = radar.radar_id;
  try {
    const updated = await updateRadar(radar.radar_id, { enabled: !radar.enabled });
    const idx = radars.value.findIndex((item) => item.radar_id === updated.radar_id);
    if (idx >= 0) {
      radars.value[idx] = updated;
    }
    showFeedback('success', updated.enabled ? `已启用「${updated.name}」` : `已暂停「${updated.name}」`);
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
    radars.value = radars.value.filter((item) => item.radar_id !== radar.radar_id);
    confirmDeleteId.value = null;
    showFeedback('success', `已删除雷达「${radar.name}」`);
    void authStore.refreshMe().catch(() => {});
  } catch (err) {
    showFeedback('error', formatApiErrorMessage(err, '删除雷达失败'));
  } finally {
    deletingId.value = null;
  }
}

function handleEscapeKey(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && drawerOpen.value) {
    closeDrawer();
  }
}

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
  void loadInitialData();
  void loadDeliveryChannels();
  window.addEventListener('keydown', handleEscapeKey);
});

onUnmounted(() => {
  window.removeEventListener('keydown', handleEscapeKey);
});
</script>

<template>
  <div class="mx-auto max-w-[920px] space-y-6">
    <!-- Header -->
    <header class="flex flex-wrap items-start justify-between gap-4">
      <div>
        <h1 class="text-2xl font-semibold tracking-tight text-[var(--ph-text)]">
          我的雷达
        </h1>
        <p class="mt-1 text-sm text-[var(--ph-text-secondary)]">
          用关键词或一句话描述关注方向，新事件汇总后自动通知
        </p>
      </div>

      <button
        type="button"
        :disabled="atRadarLimit"
        class="inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:cursor-not-allowed disabled:opacity-50 dark:text-[#0f1414]"
        @click="openCreateDrawer"
      >
        <svg class="h-3.5 w-3.5" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" aria-hidden="true">
          <path d="M12 5v14M5 12h14" />
        </svg>
        <span>新建雷达</span>
      </button>
    </header>

    <!-- Usage Summary Bar -->
    <section class="ph-card flex flex-wrap items-center justify-between gap-3 rounded-xl px-4 py-3 text-xs text-[var(--ph-text-secondary)]">
      <div class="flex flex-wrap items-center gap-x-5 gap-y-1.5">
        <span>
          已创建
          <strong class="ph-tabular font-semibold text-[var(--ph-text)]">{{ radarCountDisplay }} / {{ radarLimitDisplay }}</strong>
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
    <PushChannelsSummaryBanner
      :channels="deliveryChannels"
      :loading="deliveryChannelsLoading"
      :error="deliveryChannelsError"
    />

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
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="feedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Loading Skeleton -->
    <div v-if="loading" class="space-y-3" aria-busy="true">
      <div
        v-for="idx in 3"
        :key="idx"
        class="ph-card h-36 animate-pulse rounded-xl p-5"
      >
        <div class="h-4 w-44 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-3 h-3 w-3/4 rounded bg-[var(--ph-surface-subtle)]" />
        <div class="mt-5 flex gap-2">
          <div class="h-6 w-16 rounded-full bg-[var(--ph-surface-subtle)]" />
          <div class="h-6 w-20 rounded-full bg-[var(--ph-surface-subtle)]" />
        </div>
      </div>
    </div>

    <!-- Load Error -->
    <section v-else-if="loadError" class="ph-card rounded-xl p-8 text-center">
      <p class="text-sm font-medium text-[var(--ph-text)]">{{ loadError }}</p>
      <button
        type="button"
        class="mt-4 rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadInitialData"
      >
        重新加载
      </button>
    </section>

    <!-- Empty State -->
    <section v-else-if="radars.length === 0" class="ph-card rounded-2xl p-10 text-center">
      <h2 class="text-base font-semibold text-[var(--ph-text)]">还没有设置追踪雷达</h2>
      <p class="mx-auto mt-2 max-w-lg text-xs leading-relaxed text-[var(--ph-text-secondary)]">
        添加你关注的行业方向、公司机构或关键词后，支持「每 5 分钟实时自动匹配推送 + 每日定时简报」双触发方式，自动投递到站内消息及已绑定的外部渠道。
      </p>
      <div class="mt-5 flex flex-wrap items-center justify-center gap-2.5">
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
          @click="openCreateDrawer"
        >
          新建第一条雷达
        </button>
        <RouterLink
          to="/notifications?tab=channels"
          class="inline-flex items-center gap-1.5 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        >
          先去绑定飞书 / 企微 / 邮件
        </RouterLink>
      </div>
    </section>

    <!-- Radar Cards -->
    <div v-else class="space-y-3">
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
              <p v-if="radar.semantic_query" class="text-sm leading-relaxed text-[var(--ph-text-secondary)]">
                {{ radar.semantic_query }}
              </p>

              <div
                v-if="radar.latest_digest_summary"
                class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/65 px-3.5 py-2.5"
              >
                <div class="flex items-center justify-between gap-2 text-[11px] text-[var(--ph-text-muted)]">
                  <span class="font-medium text-[var(--ph-accent)]">最新主题简报</span>
                  <span v-if="radar.latest_digest_at" class="ph-tabular font-mono">
                    {{ formatDateTime(radar.latest_digest_at) }}
                  </span>
                </div>
                <p class="mt-1 line-clamp-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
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
                class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-xs font-medium text-white hover:opacity-90 disabled:opacity-50"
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
        <div class="mt-4 flex flex-wrap items-center gap-x-4 gap-y-1 border-t border-[var(--ph-border)] pt-3 text-[11px] text-[var(--ph-text-muted)]">
          <span>
            频道范围：
            <template v-if="radar.channel_keys.length === 0">全部频道</template>
            <template v-else>
              {{ radar.channel_keys.map((key) => resolveChannelLabel(key, channels)).join(' · ') }}
            </template>
          </span>
          <span class="ph-tabular">累计命中：{{ radar.total_matched_count ?? 0 }} 起</span>
          <span class="ph-tabular" :title="`匹配阈值 ${radar.min_match_score.toFixed(2)}`">
            匹配策略：{{ matchStrategyLabel(radar.min_match_score) }}
          </span>
          <span class="ph-tabular">
            最后命中：{{ radar.last_matched_at ? formatDateTime(radar.last_matched_at) : '暂未命中' }}
          </span>
        </div>
      </article>
    </div>

    <!-- Create / Edit Slide-over Drawer -->
    <div
      v-if="drawerOpen"
      class="fixed inset-0 z-50 flex justify-end bg-black/35"
      role="dialog"
      aria-modal="true"
      :aria-labelledby="editingRadarId ? 'radar-drawer-title-edit' : 'radar-drawer-title-create'"
      @click.self="closeDrawer"
    >
      <div class="ph-scroll flex h-full w-full max-w-[480px] flex-col overflow-y-auto border-l border-[var(--ph-border)] bg-[var(--ph-surface)] p-6">
        <div class="flex items-center justify-between border-b border-[var(--ph-border)] pb-4">
          <h2
            :id="editingRadarId ? 'radar-drawer-title-edit' : 'radar-drawer-title-create'"
            class="text-base font-semibold text-[var(--ph-text)]"
          >
            {{ editingRadarId ? '编辑雷达规则' : '新建主题雷达' }}
          </h2>
          <button
            type="button"
            aria-label="关闭面板"
            class="rounded-lg p-1.5 text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
            @click="closeDrawer"
          >
            <svg class="h-4 w-4" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
              <path d="M18 6L6 18M6 6l12 12" />
            </svg>
          </button>
        </div>

        <div
          v-if="formError"
          role="alert"
          class="mt-4 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3.5 py-2.5 text-xs text-[var(--ph-danger)]"
        >
          {{ formError }}
        </div>

        <form class="mt-5 flex flex-1 flex-col gap-5" @submit.prevent="handleSaveRadar">
          <div>
            <label for="radar-name" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              雷达名称 <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="radar-name"
              v-model="form.name"
              type="text"
              maxlength="60"
              required
              placeholder="例如：国产大飞机与核电进展"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <div>
            <div class="flex items-center justify-between">
              <label for="radar-semantic" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                关注方向
              </label>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ form.semantic_query.length }} / 300
              </span>
            </div>
            <textarea
              id="radar-semantic"
              v-model="form.semantic_query"
              rows="3"
              maxlength="300"
              placeholder="用一句话描述你想追踪的话题，支持中英文智能匹配"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <!-- Keywords -->
          <div>
            <label for="radar-keywords" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              关键词 <span class="font-normal text-[var(--ph-text-muted)]">(按回车或逗号添加)</span>
            </label>
            <div class="mt-1.5 flex gap-2">
              <input
                id="radar-keywords"
                v-model="keywordInput"
                type="text"
                maxlength="32"
                placeholder="输入关键词后按 Enter"
                class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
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

          <!-- Entities -->
          <div>
            <label for="radar-entities" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
              关注对象 <span class="font-normal text-[var(--ph-text-muted)]">(公司、机构或产品名)</span>
            </label>
            <div class="mt-1.5 flex gap-2">
              <input
                id="radar-entities"
                v-model="entityInput"
                type="text"
                maxlength="32"
                placeholder="输入公司、机构或产品名后按 Enter"
                class="flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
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

          <!-- Channel Multi-select -->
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

          <!-- Match Strategy -->
          <div>
            <div class="flex items-center justify-between">
              <span class="text-xs font-medium text-[var(--ph-text-secondary)]">匹配策略</span>
              <span class="ph-tabular text-xs font-semibold text-[var(--ph-accent)]">
                {{ matchStrategyLabel(form.min_match_score) }}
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

          <!-- Enable Toggle -->
          <label class="flex cursor-pointer items-center justify-between rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5">
            <div>
              <div class="text-xs font-medium text-[var(--ph-text)]">保存后立即启用</div>
              <div class="text-[11px] text-[var(--ph-text-muted)]">启用后会立即参与新事件匹配与通知推送</div>
            </div>
            <input
              v-model="form.enabled"
              type="checkbox"
              class="h-4 w-4 accent-[var(--ph-accent)]"
            />
          </label>

          <!-- Footer Actions -->
          <div class="mt-auto flex items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4">
            <button
              type="button"
              :disabled="saving"
              class="rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
              @click="closeDrawer"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="saving"
              class="rounded-xl bg-[var(--ph-accent)] px-5 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
            >
              {{ saving ? '正在保存...' : editingRadarId ? '保存修改' : '创建雷达' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>
