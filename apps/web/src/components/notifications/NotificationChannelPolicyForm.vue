<script setup lang="ts">
import { ref, watch } from 'vue';
import type { DigestFrequency, NotificationPushMode } from '@/types/notifications';
import {
  DEFAULT_DIGEST_TIME,
  DEFAULT_QUIET_END,
  DEFAULT_QUIET_START,
  DIGEST_FREQUENCY_OPTIONS,
} from '@/utils/notificationChannels';

export interface NotificationChannelPolicyValue {
  push_mode: NotificationPushMode;
  digest_frequency: DigestFrequency;
  digest_time: string;
  daily_push_limit: number | null;
  quiet_hours_enabled: boolean;
  quiet_start: string;
  quiet_end: string;
}

const props = withDefaults(
  defineProps<{
    modelValue: NotificationChannelPolicyValue;
    idPrefix: string;
    disabled?: boolean;
  }>(),
  {
    disabled: false,
  },
);

const emit = defineEmits<{
  'update:modelValue': [value: NotificationChannelPolicyValue];
}>();

const latestValue = ref<NotificationChannelPolicyValue>({ ...props.modelValue });

watch(
  () => props.modelValue,
  (next) => {
    latestValue.value = { ...next };
  },
  { deep: true },
);

function patchPolicy(partial: Partial<NotificationChannelPolicyValue>): void {
  const next: NotificationChannelPolicyValue = {
    ...latestValue.value,
    ...partial,
  };
  latestValue.value = next;
  emit('update:modelValue', next);
}

function handleDailyLimitInput(ev: Event): void {
  const raw = (ev.target as HTMLInputElement).value.trim();
  if (!raw) {
    patchPolicy({ daily_push_limit: null });
    return;
  }
  const parsed = Number(raw);
  if (Number.isFinite(parsed)) {
    patchPolicy({ daily_push_limit: Math.trunc(parsed) });
  }
}

function handleDigestTimeInput(ev: Event): void {
  const raw = (ev.target as HTMLInputElement).value;
  patchPolicy({ digest_time: raw || DEFAULT_DIGEST_TIME });
}

function handleQuietStartInput(ev: Event): void {
  const raw = (ev.target as HTMLInputElement).value;
  patchPolicy({ quiet_start: raw || DEFAULT_QUIET_START });
}

function handleQuietEndInput(ev: Event): void {
  const raw = (ev.target as HTMLInputElement).value;
  patchPolicy({ quiet_end: raw || DEFAULT_QUIET_END });
}
</script>

<template>
  <div class="space-y-3 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5">
    <div>
      <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">推送模式</span>
      <div class="mt-2 grid gap-2 sm:grid-cols-2">
        <button
          type="button"
          :disabled="disabled"
          :aria-pressed="modelValue.push_mode === 'digest_only'"
          :data-testid="`${idPrefix}-mode-digest_only`"
          :class="[
            'rounded-lg border px-3 py-2 text-left text-xs font-medium transition-colors disabled:opacity-50',
            modelValue.push_mode === 'digest_only'
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
          ]"
          @click="patchPolicy({ push_mode: 'digest_only' })"
        >
          定时合并汇总（推荐邮箱，零打扰）
        </button>
        <button
          type="button"
          :disabled="disabled"
          :aria-pressed="modelValue.push_mode === 'realtime'"
          :data-testid="`${idPrefix}-mode-realtime`"
          :class="[
            'rounded-lg border px-3 py-2 text-left text-xs font-medium transition-colors disabled:opacity-50',
            modelValue.push_mode === 'realtime'
              ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
          ]"
          @click="patchPolicy({ push_mode: 'realtime' })"
        >
          实时逐条推送
        </button>
      </div>
    </div>

    <div
      v-if="modelValue.push_mode === 'digest_only'"
      class="flex flex-wrap items-end gap-4 border-t border-[var(--ph-border)] pt-3"
    >
      <div>
        <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">汇总频率</span>
        <div class="mt-1.5 flex flex-wrap gap-1.5">
          <button
            v-for="opt in DIGEST_FREQUENCY_OPTIONS"
            :key="opt.value"
            type="button"
            :disabled="disabled"
            :aria-pressed="modelValue.digest_frequency === opt.value"
            :data-testid="`${idPrefix}-freq-${opt.value}`"
            :class="[
              'rounded-lg border px-2.5 py-1 text-xs font-medium transition-colors disabled:opacity-50',
              modelValue.digest_frequency === opt.value
                ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
            ]"
            @click="patchPolicy({ digest_frequency: opt.value })"
          >
            {{ opt.label }}
          </button>
        </div>
      </div>

      <div>
        <label
          :for="`${idPrefix}-digest-time`"
          class="block text-xs font-medium text-[var(--ph-text-secondary)]"
        >
          汇总时刻 <span class="font-normal text-[var(--ph-text-muted)]">（北京时间）</span>
        </label>
        <input
          :id="`${idPrefix}-digest-time`"
          :value="modelValue.digest_time"
          type="time"
          :disabled="disabled"
          :data-testid="`${idPrefix}-digest-time`"
          class="ph-input ph-tabular mt-1.5 rounded-lg bg-[var(--ph-surface)] px-2.5 py-1 text-xs disabled:opacity-50"
          @input="handleDigestTimeInput"
        />
      </div>
    </div>

    <div
      v-else
      class="space-y-3 border-t border-[var(--ph-border)] pt-3"
    >
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <label
            :for="`${idPrefix}-daily-limit`"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            每日推送上限
          </label>
          <input
            :id="`${idPrefix}-daily-limit`"
            :value="modelValue.daily_push_limit ?? ''"
            type="number"
            min="1"
            max="200"
            step="1"
            :disabled="disabled"
            placeholder="不限（留空）"
            :data-testid="`${idPrefix}-daily-limit`"
            class="ph-input ph-tabular mt-1.5 w-36 rounded-lg bg-[var(--ph-surface)] px-2.5 py-1 text-xs placeholder:text-[var(--ph-text-muted)] disabled:opacity-50"
            @input="handleDailyLimitInput"
          />
        </div>

        <div class="flex flex-wrap items-center gap-3">
          <label class="inline-flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
            <input
              :checked="modelValue.quiet_hours_enabled"
              type="checkbox"
              :disabled="disabled"
              :data-testid="`${idPrefix}-quiet-toggle`"
              class="h-3.5 w-3.5 accent-[var(--ph-accent)]"
              @change="
                patchPolicy({ quiet_hours_enabled: ($event.target as HTMLInputElement).checked })
              "
            />
            <span>免打扰时段</span>
          </label>

          <div
            v-if="modelValue.quiet_hours_enabled"
            class="flex items-center gap-1.5"
          >
            <label :for="`${idPrefix}-quiet-start`" class="sr-only">免打扰开始时间</label>
            <input
              :id="`${idPrefix}-quiet-start`"
              :value="modelValue.quiet_start"
              type="time"
              :disabled="disabled"
              :data-testid="`${idPrefix}-quiet-start`"
              class="ph-input ph-tabular rounded-lg bg-[var(--ph-surface)] px-2 py-1 text-xs disabled:opacity-50"
              @input="handleQuietStartInput"
            />
            <span class="text-xs text-[var(--ph-text-muted)]">至</span>
            <label :for="`${idPrefix}-quiet-end`" class="sr-only">免打扰结束时间</label>
            <input
              :id="`${idPrefix}-quiet-end`"
              :value="modelValue.quiet_end"
              type="time"
              :disabled="disabled"
              :data-testid="`${idPrefix}-quiet-end`"
              class="ph-input ph-tabular rounded-lg bg-[var(--ph-surface)] px-2 py-1 text-xs disabled:opacity-50"
              @input="handleQuietEndInput"
            />
            <span class="text-[11px] text-[var(--ph-text-muted)]">北京时间</span>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
