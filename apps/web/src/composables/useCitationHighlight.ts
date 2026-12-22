import { nextTick, onUnmounted, ref } from 'vue';

export interface UseCitationHighlightOptions {
  idPrefix?: string;
  durationMs?: number;
  onBeforeScroll?: () => void;
}

export function useCitationHighlight(options: UseCitationHighlightOptions = {}) {
  const idPrefix = options.idPrefix ?? 'cite';
  const durationMs = options.durationMs ?? 5500;

  const activeCiteId = ref<string | null>(null);
  let highlightTimer: number | null = null;

  function clearHighlightTimer(): void {
    if (highlightTimer !== null) {
      window.clearTimeout(highlightTimer);
      highlightTimer = null;
    }
  }

  function clearHighlight(): void {
    clearHighlightTimer();
    activeCiteId.value = null;
  }

  async function selectCite(citeId: string): Promise<void> {
    activeCiteId.value = citeId;
    options.onBeforeScroll?.();
    await nextTick();
    const targetEl = document.getElementById(`${idPrefix}-${citeId}`);
    if (targetEl) {
      const prefersReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
      targetEl.scrollIntoView({
        behavior: prefersReduced ? 'auto' : 'smooth',
        block: 'nearest',
      });
    }
    clearHighlightTimer();
    highlightTimer = window.setTimeout(() => {
      if (activeCiteId.value === citeId) {
        activeCiteId.value = null;
      }
      highlightTimer = null;
    }, durationMs);
  }

  onUnmounted(() => {
    clearHighlightTimer();
  });

  return {
    activeCiteId,
    selectCite,
    clearHighlight,
  };
}
