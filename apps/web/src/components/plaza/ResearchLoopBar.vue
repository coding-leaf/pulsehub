<script setup lang="ts">
import { computed } from 'vue';

export type ResearchLoopStepKey = 'discover' | 'track' | 'library' | 'report';

const props = withDefaults(
  defineProps<{
    authenticated: boolean;
    radarCount: number;
    radarUnreadCount: number;
    activeStep?: ResearchLoopStepKey;
  }>(),
  {
    activeStep: 'discover',
  },
);

const emit = defineEmits<{
  discover: [];
}>();

interface LoopStep {
  key: ResearchLoopStepKey;
  index: string;
  label: string;
  to: string;
  meta: string;
  unreadBadge?: string;
}

const safeRadarCount = computed(() => Math.max(0, props.radarCount));
const safeUnreadCount = computed(() => Math.max(0, props.radarUnreadCount));

const steps = computed<LoopStep[]>(() => [
  {
    key: 'discover',
    index: '01',
    label: '发现线索',
    to: '/',
    meta: '检索与筛选',
  },
  {
    key: 'track',
    index: '02',
    label: '持续盯盘',
    to: '/radars',
    meta: props.authenticated ? `${safeRadarCount.value} 个雷达` : '新建追踪',
    unreadBadge:
      props.authenticated && safeUnreadCount.value > 0
        ? `新增 ${safeUnreadCount.value > 99 ? '99+' : safeUnreadCount.value}`
        : undefined,
  },
  {
    key: 'library',
    index: '03',
    label: '沉淀入库',
    to: '/library',
    meta: props.authenticated ? '查看情报库' : '收藏素材',
  },
  {
    key: 'report',
    index: '04',
    label: '输出研报',
    to: '/reports',
    meta: props.authenticated ? '一键成稿' : '生成简报',
  },
]);

function cellBorderClass(idx: number): string {
  if (idx === 0) return 'border-b border-r border-[var(--ph-border)] md:border-b-0';
  if (idx === 1) return 'border-b border-[var(--ph-border)] md:border-b-0 md:border-r';
  if (idx === 2) return 'border-r border-[var(--ph-border)]';
  return '';
}

function handleStepClick(ev: MouseEvent, step: LoopStep): void {
  if (step.key === 'discover' && props.activeStep === 'discover') {
    ev.preventDefault();
    emit('discover');
  }
}
</script>

<template>
  <nav aria-label="调研闭环" data-testid="research-loop-bar" class="ph-card overflow-hidden rounded-2xl">
    <ol class="grid grid-cols-2 md:grid-cols-4">
      <li
        v-for="(step, idx) in steps"
        :key="step.key"
        :class="['relative min-w-0', cellBorderClass(idx)]"
      >
        <RouterLink
          :to="step.to"
          :data-testid="`research-loop-step-${step.key}`"
          :aria-current="activeStep === step.key ? 'step' : undefined"
          :class="[
            'group flex h-full min-w-0 items-center justify-between gap-2 px-4 py-3 text-left transition-colors',
            activeStep === step.key
              ? 'bg-[var(--ph-accent-soft)]/60 text-[var(--ph-accent)]'
              : 'text-[var(--ph-text)] hover:bg-[var(--ph-surface-subtle)]',
          ]"
          @click="handleStepClick($event, step)"
        >
          <span class="min-w-0 flex-1 space-y-0.5">
            <span class="flex items-center gap-1.5">
              <span
                :class="[
                  'ph-tabular font-mono text-[11px] font-semibold',
                  activeStep === step.key
                    ? 'text-[var(--ph-accent)]'
                    : 'text-[var(--ph-text-muted)]',
                ]"
              >
                {{ step.index }}
              </span>
              <span
                :class="[
                  'truncate text-xs font-semibold',
                  activeStep === step.key
                    ? 'text-[var(--ph-accent)]'
                    : 'text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]',
                ]"
              >
                {{ step.label }}
              </span>
            </span>

            <span class="flex flex-wrap items-center gap-1.5 pl-[22px]">
              <span class="ph-tabular truncate text-xs text-[var(--ph-text-secondary)]">
                {{ step.meta }}
              </span>
              <span
                v-if="step.unreadBadge"
                data-testid="research-loop-unread-badge"
                class="ph-tabular shrink-0 rounded-full bg-[var(--ph-accent)] px-1.5 py-0.5 text-[10px] font-semibold leading-none text-[var(--ph-on-accent)]"
              >
                {{ step.unreadBadge }}
              </span>
            </span>
          </span>

          <svg
            v-if="idx < steps.length - 1"
            class="hidden h-3.5 w-3.5 shrink-0 text-[var(--ph-text-muted)] transition-transform group-hover:translate-x-0.5 group-hover:text-[var(--ph-accent)] md:block"
            viewBox="0 0 24 24"
            fill="none"
            stroke="currentColor"
            stroke-width="2"
            aria-hidden="true"
          >
            <path d="m9 6 6 6-6 6" />
          </svg>
        </RouterLink>
      </li>
    </ol>
  </nav>
</template>
