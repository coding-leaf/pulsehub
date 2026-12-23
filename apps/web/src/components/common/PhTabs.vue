<script lang="ts">
export interface PhTabItem {
  key: string;
  label: string;
  badge?: string | number;
  badgeTone?: 'neutral' | 'warning' | 'danger';
}
</script>

<script setup lang="ts">
import { computed, nextTick, ref } from 'vue';

const props = withDefaults(
  defineProps<{
    modelValue: string;
    tabs: PhTabItem[];
    ariaLabel: string;
    idPrefix: string;
    variant?: 'segmented' | 'underline';
    size?: 'sm' | 'md';
  }>(),
  {
    variant: 'segmented',
    size: 'md',
  },
);

const emit = defineEmits<{
  'update:modelValue': [key: string];
}>();

const tabRefs = ref<(HTMLButtonElement | null)[]>([]);

function setTabRef(el: unknown, index: number): void {
  tabRefs.value[index] = el instanceof HTMLButtonElement ? el : null;
}

const activeIndex = computed(() => {
  const idx = props.tabs.findIndex((tab) => tab.key === props.modelValue);
  return idx >= 0 ? idx : 0;
});

const listClasses = computed(() => {
  if (props.variant === 'underline') {
    return 'flex items-center gap-5 border-b border-[var(--ph-border)]';
  }
  return 'inline-flex items-center gap-0.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-recessed)] p-0.5';
});

function tabClasses(tab: PhTabItem): string {
  const isActive = props.modelValue === tab.key;
  const base =
    'inline-flex shrink-0 items-center justify-center gap-1.5 whitespace-nowrap cursor-pointer transition-colors ph-focus-safe focus-visible:ring-2 focus-visible:ring-[var(--ph-accent)] focus-visible:ring-offset-1';

  if (props.variant === 'underline') {
    const pad = props.size === 'sm' ? 'pb-2 pt-1 text-xs' : 'pb-2.5 pt-1 text-sm';
    const state = isActive
      ? 'border-b-2 border-[var(--ph-accent)] font-medium text-[var(--ph-text)]'
      : 'border-b-2 border-transparent text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]';
    return `${base} -mb-px ${pad} ${state}`;
  }

  const pad = props.size === 'sm' ? 'px-2.5 py-1 text-xs' : 'px-3.5 py-1.5 text-sm';
  const state = isActive
    ? 'rounded-md bg-[var(--ph-surface-elevated)] font-medium text-[var(--ph-text)] shadow-xs'
    : 'rounded-md text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]';
  return `${base} ${pad} ${state}`;
}

function badgeClasses(tone?: 'neutral' | 'warning' | 'danger'): string {
  const base =
    'inline-flex min-w-[1.125rem] items-center justify-center rounded-full px-1.5 py-0.5 text-[10px] font-semibold leading-none ph-tabular';
  if (tone === 'danger') {
    return `${base} bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]`;
  }
  if (tone === 'warning') {
    return `${base} bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]`;
  }
  return `${base} bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]`;
}

function selectTab(index: number, moveFocus = false): void {
  const target = props.tabs[index];
  if (!target) return;
  if (target.key !== props.modelValue) {
    emit('update:modelValue', target.key);
  }
  if (moveFocus) {
    void nextTick(() => {
      tabRefs.value[index]?.focus();
    });
  }
}

function handleKeydown(ev: KeyboardEvent, index: number): void {
  const total = props.tabs.length;
  if (total === 0) return;

  if (ev.key === 'ArrowRight') {
    ev.preventDefault();
    selectTab((index + 1) % total, true);
  } else if (ev.key === 'ArrowLeft') {
    ev.preventDefault();
    selectTab((index - 1 + total) % total, true);
  } else if (ev.key === 'Home') {
    ev.preventDefault();
    selectTab(0, true);
  } else if (ev.key === 'End') {
    ev.preventDefault();
    selectTab(total - 1, true);
  }
}
</script>

<template>
  <div role="tablist" :aria-label="ariaLabel" :class="listClasses">
    <button
      v-for="(tab, index) in tabs"
      :id="`${idPrefix}-tab-${tab.key}`"
      :key="tab.key"
      :ref="(el) => setTabRef(el, index)"
      type="button"
      role="tab"
      :aria-selected="modelValue === tab.key"
      :aria-controls="`${idPrefix}-panel-${tab.key}`"
      :tabindex="index === activeIndex ? 0 : -1"
      :class="tabClasses(tab)"
      @click="selectTab(index)"
      @keydown="handleKeydown($event, index)"
    >
      <span>{{ tab.label }}</span>
      <span
        v-if="tab.badge !== undefined && tab.badge !== ''"
        :class="badgeClasses(tab.badgeTone)"
      >
        {{ tab.badge }}
      </span>
    </button>
  </div>
</template>
