<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useEscapeKey } from '@/composables/useEscapeKey';
import { formatApiErrorMessage } from '@/services/api';
import { createRadar, deleteRadar, updateRadar } from '@/services/radars';
import { useChannelsStore } from '@/stores/channels';
import type { RadarItem } from '@/types/radars';
import { RADAR_SCORE_PRESETS, resolveMatchStrategyLabel } from '@/utils/radarStrategy';

const props = withDefaults(
  defineProps<{
    open: boolean;
    radar?: RadarItem | null;
    allowDelete?: boolean;
    titleCreate?: string;
    titleEdit?: string;
    idPrefix?: string;
  }>(),
  {
    radar: null,
    allowDelete: false,
    titleCreate: '新建主题雷达',
    titleEdit: '编辑雷达规则',
    idPrefix: 'radar-drawer',
  },
);

const emit = defineEmits<{
  close: [];
  saved: [payload: { radar: RadarItem; isNew: boolean }];
  deleted: [radar: RadarItem];
}>();

const channelsStore = useChannelsStore();
const channels = computed(() => channelsStore.channels);

const saving = ref(false);
const deleting = ref(false);
const confirmDelete = ref(false);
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

const isEditing = computed(() => Boolean(props.radar));

function syncFromProps(): void {
  const r = props.radar;
  if (r) {
    form.name = r.name;
    form.semantic_query = r.semantic_query || '';
    form.keywords = [...r.keywords];
    form.entities = [...r.entities];
    form.channel_keys = [...r.channel_keys];
    form.min_match_score = r.min_match_score;
    form.enabled = r.enabled;
  } else {
    form.name = '';
    form.semantic_query = '';
    form.keywords = [];
    form.entities = [];
    form.channel_keys = [];
    form.min_match_score = 0.62;
    form.enabled = true;
  }
  keywordInput.value = '';
  entityInput.value = '';
  formError.value = null;
  confirmDelete.value = false;
}

watch(
  () => [props.open, props.radar?.radar_id] as const,
  ([isOpen]) => {
    if (isOpen) {
      syncFromProps();
    }
  },
  { immediate: true },
);

function closeDrawer(): void {
  if (saving.value || deleting.value) return;
  emit('close');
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

async function handleSave(): Promise<void> {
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

    if (props.radar) {
      const updated = await updateRadar(props.radar.radar_id, payload);
      emit('saved', { radar: updated, isNew: false });
    } else {
      const created = await createRadar(payload);
      emit('saved', { radar: created, isNew: true });
    }
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '保存雷达失败，请稍后重试');
  } finally {
    saving.value = false;
  }
}

async function handleDelete(): Promise<void> {
  if (!props.radar || deleting.value) return;
  deleting.value = true;
  try {
    await deleteRadar(props.radar.radar_id);
    emit('deleted', props.radar);
  } catch (err) {
    formError.value = formatApiErrorMessage(err, '删除雷达失败，请稍后重试');
  } finally {
    deleting.value = false;
  }
}

useEscapeKey(closeDrawer, () => props.open);
</script>

<template>
  <div
    v-if="open"
    class="fixed inset-0 z-50 flex justify-end bg-black/35"
    role="dialog"
    aria-modal="true"
    :aria-labelledby="`${idPrefix}-title`"
    @click.self="closeDrawer"
  >
    <div
      class="ph-scroll flex h-full w-full max-w-[480px] flex-col overflow-y-auto border-l border-[var(--ph-border)] bg-[var(--ph-surface)] p-6"
    >
      <div class="flex items-center justify-between border-b border-[var(--ph-border)] pb-4">
        <h2 :id="`${idPrefix}-title`" class="text-base font-semibold text-[var(--ph-text)]">
          {{ isEditing ? titleEdit : titleCreate }}
        </h2>
        <button
          type="button"
          aria-label="关闭面板"
          class="rounded-lg p-1.5 text-[var(--ph-text-muted)] transition-colors hover:bg-[var(--ph-surface-subtle)] hover:text-[var(--ph-text)]"
          @click="closeDrawer"
        >
          <svg
            class="h-4 w-4"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            aria-hidden="true"
          >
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

      <form class="mt-5 flex flex-1 flex-col gap-5" @submit.prevent="handleSave">
        <div>
          <label
            :for="`${idPrefix}-name`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            雷达名称 <span class="text-[var(--ph-danger)]">*</span>
          </label>
          <input
            :id="`${idPrefix}-name`"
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
            <label
              :for="`${idPrefix}-semantic`"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              关注方向
            </label>
            <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
              {{ form.semantic_query.length }} / 300
            </span>
          </div>
          <textarea
            :id="`${idPrefix}-semantic`"
            v-model="form.semantic_query"
            rows="3"
            maxlength="300"
            placeholder="用一句话描述你想追踪的话题，支持中英文智能匹配"
            class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2 text-sm text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
          />
        </div>

        <!-- Keywords -->
        <div>
          <label
            :for="`${idPrefix}-keywords`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            关键词 <span class="font-normal text-[var(--ph-text-muted)]">(按回车或逗号添加)</span>
          </label>
          <div class="mt-1.5 flex gap-2">
            <input
              :id="`${idPrefix}-keywords`"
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
          <label
            :for="`${idPrefix}-entities`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            关注对象
            <span class="font-normal text-[var(--ph-text-muted)]">(公司、机构或产品名)</span>
          </label>
          <div class="mt-1.5 flex gap-2">
            <input
              :id="`${idPrefix}-entities`"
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
            关注频道
            <span class="font-normal text-[var(--ph-text-muted)]">(不选则默认覆盖全频道)</span>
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
              {{ resolveMatchStrategyLabel(form.min_match_score) }}
              <span class="ml-1 font-normal text-[var(--ph-text-muted)]">
                (阈值 {{ form.min_match_score.toFixed(2) }})
              </span>
            </span>
          </div>

          <div class="mt-2 grid grid-cols-3 gap-2">
            <button
              v-for="preset in RADAR_SCORE_PRESETS"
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
        <label
          class="flex cursor-pointer items-center justify-between rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5"
        >
          <div>
            <div class="text-xs font-medium text-[var(--ph-text)]">
              {{ isEditing ? '启用该雷达' : '保存后立即启用' }}
            </div>
            <div class="text-[11px] text-[var(--ph-text-muted)]">
              {{
                isEditing
                  ? '启用后会持续匹配新事件并写入进展流'
                  : '启用后会立即参与新事件匹配与通知推送'
              }}
            </div>
          </div>
          <input v-model="form.enabled" type="checkbox" class="h-4 w-4 accent-[var(--ph-accent)]" />
        </label>

        <!-- Optional Delete Radar Zone -->
        <div
          v-if="allowDelete && isEditing"
          class="rounded-xl border border-[var(--ph-danger)]/25 bg-[var(--ph-danger-soft)]/50 p-3.5"
        >
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-danger)]">删除此追踪雷达</span>
            <div v-if="confirmDelete" class="flex items-center gap-2">
              <button
                type="button"
                :disabled="deleting"
                class="rounded-lg bg-[var(--ph-danger)] px-3 py-1 text-xs font-semibold text-white hover:opacity-90 disabled:opacity-50"
                @click="handleDelete"
              >
                {{ deleting ? '删除中…' : '确认删除' }}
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

        <!-- Footer Actions -->
        <div
          class="mt-auto flex items-center justify-end gap-2 border-t border-[var(--ph-border)] pt-4"
        >
          <button
            type="button"
            :disabled="saving || deleting"
            class="rounded-xl border border-[var(--ph-border-strong)] px-4 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
            @click="closeDrawer"
          >
            取消
          </button>
          <button
            type="submit"
            :disabled="saving || deleting"
            class="rounded-xl bg-[var(--ph-accent)] px-5 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-60 dark:text-[#0f1414]"
          >
            {{ saving ? '正在保存...' : isEditing ? '保存修改' : '创建雷达' }}
          </button>
        </div>
      </form>
    </div>
  </div>
</template>
