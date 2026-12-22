<script setup lang="ts">
defineProps<{
  dismissed: boolean;
}>();

const emit = defineEmits<{
  updateDismissed: [dismissed: boolean];
}>();
</script>

<template>
  <section v-if="!dismissed" aria-label="快速上手 PulseHub" class="ph-card rounded-2xl p-4 sm:p-5">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div class="min-w-0">
        <div class="flex items-center gap-2">
          <span
            class="rounded-md bg-[var(--ph-accent-soft)] px-2 py-0.5 text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            新手指引
          </span>
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">快速上手 PulseHub</h2>
        </div>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          三步建立你的多源资讯追踪与每日定时简报工作流
        </p>
      </div>

      <button
        type="button"
        class="shrink-0 rounded-lg border border-[var(--ph-border)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
        @click="emit('updateDismissed', true)"
      >
        收起指引
      </button>
    </div>

    <div class="mt-3.5 grid gap-3 sm:grid-cols-3">
      <div
        class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5"
      >
        <div class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)]">
          <span
            class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            1
          </span>
          <span>浏览热点与 AI 问答</span>
        </div>
        <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
          在下方广场检索多源聚合事件、查看时间线与原文出处，或切换至「AI
          问答」针对感兴趣的话题直接提问。
        </p>
      </div>

      <RouterLink
        to="/radars"
        class="group rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5 transition-colors hover:border-[var(--ph-accent)]/50"
      >
        <div
          class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]"
        >
          <span
            class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            2
          </span>
          <span>创建个人关注雷达 →</span>
        </div>
        <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
          点击任意事件卡片的「追踪此话题」，或在「我的雷达」中自定义语义方向与关键词，持续追踪后续进展。
        </p>
      </RouterLink>

      <RouterLink
        to="/notifications"
        class="group rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)]/55 p-3.5 transition-colors hover:border-[var(--ph-accent)]/50"
      >
        <div
          class="flex items-center gap-2 text-xs font-semibold text-[var(--ph-text)] group-hover:text-[var(--ph-accent)]"
        >
          <span
            class="inline-flex h-5 w-5 shrink-0 items-center justify-center rounded-full bg-[var(--ph-accent-soft)] text-[11px] font-semibold text-[var(--ph-accent)]"
          >
            3
          </span>
          <span>配置推送与定时简报 →</span>
        </div>
        <p class="mt-1.5 text-[11px] leading-relaxed text-[var(--ph-text-secondary)]">
          在消息中心绑定飞书、钉钉、企微或邮箱，并在雷达工作台开启每日定时简报，重要变化自动送达。
        </p>
      </RouterLink>
    </div>
  </section>

  <div v-else class="flex justify-end">
    <button
      type="button"
      class="inline-flex items-center gap-1.5 rounded-full border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-[11px] font-medium text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-accent)]/50 hover:text-[var(--ph-accent)]"
      @click="emit('updateDismissed', false)"
    >
      <span>使用指引</span>
    </button>
  </div>
</template>
