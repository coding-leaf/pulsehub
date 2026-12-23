<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { useAuthStore } from '@/stores/auth';

const props = withDefaults(
  defineProps<{
    inputId?: string;
    layout?: 'stacked' | 'inline';
    description?: string;
  }>(),
  {
    inputId: 'personal-rss-url',
    layout: 'stacked',
    description:
      '使用专属私密链接在任意 RSS 阅读器中订阅你的主题雷达命中更新。请勿公开分享该链接。',
  },
);

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
}>();

const authStore = useAuthStore();

const copiedRss = ref(false);
const confirmRotateRss = ref(false);
const rotatingRss = ref(false);
const localFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
let copyResetTimer: number | null = null;

const resolvedRssUrl = computed(() => {
  const raw = authStore.rssUrl?.trim();
  if (!raw) return '';
  if (raw.startsWith('http://') || raw.startsWith('https://')) return raw;
  if (typeof window !== 'undefined' && raw.startsWith('/')) {
    return `${window.location.origin}${raw}`;
  }
  return raw;
});

function clearCopyTimer(): void {
  if (copyResetTimer !== null) {
    window.clearTimeout(copyResetTimer);
    copyResetTimer = null;
  }
}

function reportFeedback(type: 'success' | 'error', text: string): void {
  localFeedback.value = { type, text };
  emit('feedback', { type, text });
}

async function handleCopyRss(): Promise<void> {
  const url = resolvedRssUrl.value;
  if (!url) return;
  localFeedback.value = null;
  try {
    await navigator.clipboard.writeText(url);
    copiedRss.value = true;
    clearCopyTimer();
    copyResetTimer = window.setTimeout(() => {
      copiedRss.value = false;
      copyResetTimer = null;
    }, 2000);
  } catch {
    reportFeedback('error', '无法访问剪贴板，请手动选中链接复制');
  }
}

async function handleRotateRss(): Promise<void> {
  if (rotatingRss.value) return;
  rotatingRss.value = true;
  localFeedback.value = null;
  try {
    await authStore.rotateRssToken();
    confirmRotateRss.value = false;
    reportFeedback('success', '个人 RSS 订阅链接已重置，旧链接已立即失效');
  } catch (err) {
    reportFeedback('error', formatApiErrorMessage(err, '重置订阅链接失败，请稍后重试'));
  } finally {
    rotatingRss.value = false;
  }
}

onUnmounted(() => {
  clearCopyTimer();
});
</script>

<template>
  <section
    :class="['ph-card min-w-0', props.layout === 'stacked' ? 'rounded-2xl p-6' : 'rounded-xl p-5']"
  >
    <h2 class="text-base font-semibold text-[var(--ph-text)]">个人 RSS 订阅</h2>
    <p
      :class="[
        'text-xs leading-relaxed',
        props.layout === 'stacked'
          ? 'mt-0.5 text-[var(--ph-text-muted)]'
          : 'mt-1 text-[var(--ph-text-secondary)]',
      ]"
    >
      {{ props.description }}
    </p>

    <div
      :class="[
        'mt-4',
        props.layout === 'inline' ? 'flex flex-col gap-2 sm:flex-row sm:items-center' : '',
      ]"
    >
      <label :for="props.inputId" class="sr-only">个人 RSS 订阅地址</label>
      <input
        :id="props.inputId"
        :value="resolvedRssUrl || '暂未生成个人 RSS 链接'"
        type="text"
        readonly
        :class="[
          'rounded-xl border font-mono text-xs text-[var(--ph-text-secondary)] outline-2 outline-transparent outline-offset-2 focus:border-[var(--ph-accent)] focus:ring-[3px] focus:ring-[var(--ph-accent-ring)]',
          props.layout === 'inline'
            ? 'flex-1 border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-3.5 py-2'
            : 'w-full border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3.5 py-2',
        ]"
      />

      <div
        :class="[
          'flex items-center gap-2',
          props.layout === 'stacked' ? 'mt-3 flex-wrap gap-2.5' : 'shrink-0',
        ]"
      >
        <button
          type="button"
          :disabled="!resolvedRssUrl"
          :class="[
            'rounded-xl px-3.5 py-2 text-xs font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-50',
            props.layout === 'inline'
              ? 'bg-[var(--ph-accent)] font-semibold text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)]'
              : 'flex-1 border border-[var(--ph-border-strong)] bg-[var(--ph-surface-subtle)] text-[var(--ph-text)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]',
          ]"
          @click="handleCopyRss"
        >
          {{ copiedRss ? '已复制链接' : '复制链接' }}
        </button>

        <button
          type="button"
          :disabled="rotatingRss"
          :class="[
            'rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-warning)] hover:text-[var(--ph-warning)] disabled:cursor-not-allowed disabled:opacity-50',
            props.layout === 'stacked' ? 'flex-1' : '',
          ]"
          @click="confirmRotateRss = true"
        >
          重置订阅链接
        </button>
      </div>
    </div>

    <div
      v-if="confirmRotateRss"
      role="region"
      aria-label="确认重置订阅链接"
      class="mt-3 rounded-xl border border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] p-3.5"
    >
      <p class="text-xs leading-relaxed text-[var(--ph-warning)]">
        重置后将生成新的专属订阅链接，旧地址会立即失效，需要在阅读器中更新。
      </p>
      <div class="mt-3 flex items-center justify-end gap-2">
        <button
          type="button"
          :disabled="rotatingRss"
          class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="confirmRotateRss = false"
        >
          取消
        </button>
        <button
          type="button"
          :disabled="rotatingRss"
          class="rounded-lg bg-[var(--ph-warning)] px-3 py-1.5 text-xs font-semibold text-[var(--ph-on-warning)] transition-opacity hover:opacity-90 disabled:opacity-60"
          @click="handleRotateRss"
        >
          {{ rotatingRss ? '重置中…' : '确认重置' }}
        </button>
      </div>
    </div>

    <p
      v-if="localFeedback && props.layout === 'stacked'"
      :role="localFeedback.type === 'error' ? 'alert' : 'status'"
      aria-live="polite"
      :class="[
        'mt-3 text-xs',
        localFeedback.type === 'error' ? 'text-[var(--ph-danger)]' : 'text-[var(--ph-success)]',
      ]"
    >
      {{ localFeedback.text }}
    </p>
  </section>
</template>
