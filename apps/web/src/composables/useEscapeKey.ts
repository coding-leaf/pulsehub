import { onMounted, onUnmounted } from 'vue';

export function useEscapeKey(onEscape: () => void, isEnabled?: () => boolean): void {
  function handleKeydown(ev: KeyboardEvent): void {
    if (ev.key !== 'Escape') return;
    if (isEnabled && !isEnabled()) return;
    onEscape();
  }

  onMounted(() => {
    window.addEventListener('keydown', handleKeydown);
  });

  onUnmounted(() => {
    window.removeEventListener('keydown', handleKeydown);
  });
}
