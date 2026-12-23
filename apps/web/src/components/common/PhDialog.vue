<script lang="ts">
let bodyLockCount = 0;
let savedBodyOverflow = '';
const openDialogStack: symbol[] = [];

function acquireBodyLock(): void {
  if (typeof document === 'undefined') return;
  if (bodyLockCount === 0) {
    savedBodyOverflow = document.body.style.overflow;
    document.body.style.overflow = 'hidden';
  }
  bodyLockCount += 1;
}

function releaseBodyLock(): void {
  if (typeof document === 'undefined' || bodyLockCount <= 0) return;
  bodyLockCount -= 1;
  if (bodyLockCount === 0) {
    document.body.style.overflow = savedBodyOverflow;
    savedBodyOverflow = '';
  }
}

const FOCUSABLE_SELECTOR = [
  'a[href]',
  'button:not([disabled])',
  'input:not([disabled]):not([type="hidden"])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
].join(', ');

function isElementFocusable(el: HTMLElement): boolean {
  if (el.hasAttribute('disabled') || el.getAttribute('aria-hidden') === 'true') {
    return false;
  }
  if (el.tabIndex < 0 || el.closest('[inert], [hidden]')) {
    return false;
  }
  const style = window.getComputedStyle(el);
  return style.display !== 'none' && style.visibility !== 'hidden';
}

function getFocusableElements(container: HTMLElement): HTMLElement[] {
  return Array.from(container.querySelectorAll<HTMLElement>(FOCUSABLE_SELECTOR)).filter(
    isElementFocusable,
  );
}
</script>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue';
import { useEscapeKey } from '@/composables/useEscapeKey';

const props = withDefaults(
  defineProps<{
    open: boolean;
    mode?: 'modal' | 'drawer';
    labelledBy?: string;
    ariaLabel?: string;
    panelClass?: string;
    closeOnBackdrop?: boolean;
    closeOnEscape?: boolean;
    disabledClose?: boolean;
  }>(),
  {
    mode: 'modal',
    labelledBy: undefined,
    ariaLabel: undefined,
    panelClass: '',
    closeOnBackdrop: true,
    closeOnEscape: true,
    disabledClose: false,
  },
);

const emit = defineEmits<{
  close: [];
}>();

const instanceId = Symbol('ph-dialog');
const panelRef = ref<HTMLElement | null>(null);
let isLocked = false;
let previouslyFocused: HTMLElement | null = null;

function pushToStack(): void {
  if (!openDialogStack.includes(instanceId)) {
    openDialogStack.push(instanceId);
  }
}

function popFromStack(): void {
  const idx = openDialogStack.indexOf(instanceId);
  if (idx >= 0) {
    openDialogStack.splice(idx, 1);
  }
}

function isTopmostDialog(): boolean {
  return openDialogStack[openDialogStack.length - 1] === instanceId;
}

function focusInitialElement(): void {
  const panel = panelRef.value;
  if (!props.open || !panel) return;
  if (panel.contains(document.activeElement)) return;
  const focusables = getFocusableElements(panel);
  const target = focusables[0] ?? panel;
  target.focus({ preventScroll: true });
}

function activateDialog(): void {
  if (typeof document !== 'undefined') {
    previouslyFocused =
      document.activeElement instanceof HTMLElement ? document.activeElement : null;
  }
  if (!isLocked) {
    acquireBodyLock();
    isLocked = true;
  }
  pushToStack();
  void nextTick().then(() => {
    focusInitialElement();
  });
}

function deactivateDialog(restoreFocus: boolean): void {
  if (isLocked) {
    releaseBodyLock();
    isLocked = false;
  }
  popFromStack();
  const target = previouslyFocused;
  previouslyFocused = null;
  if (restoreFocus && target && target.isConnected && typeof target.focus === 'function') {
    target.focus({ preventScroll: true });
  }
}

function handleBackdropClick(): void {
  if (!props.closeOnBackdrop || props.disabledClose) return;
  emit('close');
}

function handlePanelKeydown(ev: KeyboardEvent): void {
  if (ev.key !== 'Tab' || !props.open) return;
  const panel = panelRef.value;
  if (!panel) return;

  const focusables = getFocusableElements(panel);
  if (focusables.length === 0) {
    ev.preventDefault();
    ev.stopPropagation();
    panel.focus({ preventScroll: true });
    return;
  }

  const first = focusables[0]!;
  const last = focusables[focusables.length - 1]!;
  const active = document.activeElement as HTMLElement | null;

  if (ev.shiftKey) {
    if (active === first || active === panel || !panel.contains(active)) {
      ev.preventDefault();
      ev.stopPropagation();
      last.focus({ preventScroll: true });
    }
  } else if (active === last || !panel.contains(active)) {
    ev.preventDefault();
    ev.stopPropagation();
    first.focus({ preventScroll: true });
  }
}

watch(
  () => props.open,
  (isOpen, wasOpen) => {
    if (isOpen && !wasOpen) {
      activateDialog();
    } else if (!isOpen && wasOpen) {
      deactivateDialog(true);
    }
  },
  { immediate: true },
);

onBeforeUnmount(() => {
  if (isLocked || openDialogStack.includes(instanceId)) {
    deactivateDialog(true);
  }
});

useEscapeKey(
  () => emit('close'),
  () => props.open && props.closeOnEscape && !props.disabledClose && isTopmostDialog(),
);
</script>

<template>
  <Teleport to="body">
    <div
      v-if="open"
      :class="[
        'fixed inset-0 z-50 flex bg-black/45',
        mode === 'drawer' ? 'justify-end' : 'items-center justify-center p-4',
      ]"
      data-ph-dialog-backdrop
      @click.self="handleBackdropClick"
    >
      <div
        ref="panelRef"
        role="dialog"
        aria-modal="true"
        :aria-labelledby="labelledBy || undefined"
        :aria-label="ariaLabel || undefined"
        tabindex="-1"
        :class="['ph-focus-safe', panelClass]"
        @keydown="handlePanelKeydown"
      >
        <slot />
      </div>
    </div>
  </Teleport>
</template>
