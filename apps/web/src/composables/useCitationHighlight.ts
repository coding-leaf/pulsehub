import { nextTick, onUnmounted, ref } from 'vue';
import { citeIdsMatch } from '@/utils/citations';

export interface UseCitationHighlightOptions {
  idPrefix?: string;
  durationMs?: number;
  onBeforeScroll?: () => void;
}

function findCitationElement(idPrefix: string, citeId: string): HTMLElement | null {
  const exact = document.getElementById(`${idPrefix}-${citeId}`);
  if (exact) return exact;

  const targetUpper = `${idPrefix}-${citeId}`.toUpperCase();
  const candidates = document.querySelectorAll<HTMLElement>(`[id^="${idPrefix}-"]`);
  for (const el of candidates) {
    if (el.id.toUpperCase() === targetUpper) {
      return el;
    }
  }
  return null;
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
    const targetEl = findCitationElement(idPrefix, citeId);
    if (targetEl && typeof targetEl.scrollIntoView === 'function') {
      const prefersReduced = window.matchMedia?.('(prefers-reduced-motion: reduce)').matches;
      targetEl.scrollIntoView({
        behavior: prefersReduced ? 'auto' : 'smooth',
        block: 'nearest',
      });
    }
    clearHighlightTimer();
    highlightTimer = window.setTimeout(() => {
      if (citeIdsMatch(activeCiteId.value, citeId)) {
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
