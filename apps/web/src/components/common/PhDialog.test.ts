// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, h, nextTick, ref, type App } from 'vue';
import PhDialog from '@/components/common/PhDialog.vue';

function dispatchTab(target: HTMLElement, shiftKey = false): KeyboardEvent {
  const ev = new KeyboardEvent('keydown', {
    key: 'Tab',
    shiftKey,
    bubbles: true,
    cancelable: true,
  });
  target.dispatchEvent(ev);
  return ev;
}

describe('PhDialog', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
    document.body.style.overflow = '';
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container.remove();
    document.body.style.overflow = '';
  });

  it('teleports dialog panel to document.body with modal and drawer layouts', async () => {
    const mode = ref<'modal' | 'drawer'>('modal');
    app = createApp({
      render: () =>
        h(
          PhDialog,
          {
            open: true,
            mode: mode.value,
            ariaLabel: '测试弹窗',
            panelClass: 'custom-panel',
          },
          () => h('p', '内容'),
        ),
    });
    app.mount(container);
    await nextTick();

    expect(container.querySelector('[role="dialog"]')).toBeNull();
    const dialog = document.body.querySelector<HTMLElement>('[role="dialog"]');
    expect(dialog).not.toBeNull();
    expect(dialog?.getAttribute('aria-modal')).toBe('true');
    expect(dialog?.getAttribute('aria-label')).toBe('测试弹窗');
    expect(dialog?.getAttribute('tabindex')).toBe('-1');
    expect(dialog?.classList.contains('custom-panel')).toBe(true);

    const backdrop = document.body.querySelector<HTMLElement>('[data-ph-dialog-backdrop]');
    expect(backdrop?.classList.contains('items-center')).toBe(true);
    expect(backdrop?.classList.contains('p-4')).toBe(true);

    mode.value = 'drawer';
    await nextTick();
    expect(backdrop?.classList.contains('justify-end')).toBe(true);
  });

  it('closes on Escape and backdrop click unless disabled or opted out', async () => {
    const open = ref(true);
    const disabledClose = ref(false);
    const closeOnBackdrop = ref(true);
    const closeOnEscape = ref(true);
    const onClose = vi.fn();

    app = createApp({
      render: () =>
        h(
          PhDialog,
          {
            open: open.value,
            disabledClose: disabledClose.value,
            closeOnBackdrop: closeOnBackdrop.value,
            closeOnEscape: closeOnEscape.value,
            ariaLabel: '关闭测试',
            onClose,
          },
          () => h('button', { type: 'button', id: 'inside-btn' }, '内部按钮'),
        ),
    });
    app.mount(container);
    await nextTick();

    const backdrop = document.body.querySelector<HTMLElement>('[data-ph-dialog-backdrop]')!;
    const insideBtn = document.body.querySelector<HTMLButtonElement>('#inside-btn')!;

    // Click inside content should not close
    insideBtn.click();
    expect(onClose).not.toHaveBeenCalled();

    // Backdrop click closes
    backdrop.dispatchEvent(new MouseEvent('click', { bubbles: false }));
    expect(onClose).toHaveBeenCalledTimes(1);

    // Escape closes
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    expect(onClose).toHaveBeenCalledTimes(2);

    // disabledClose blocks both
    disabledClose.value = true;
    await nextTick();
    backdrop.dispatchEvent(new MouseEvent('click', { bubbles: false }));
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    expect(onClose).toHaveBeenCalledTimes(2);

    // closeOnBackdrop=false and closeOnEscape=false block respective actions
    disabledClose.value = false;
    closeOnBackdrop.value = false;
    closeOnEscape.value = false;
    await nextTick();
    backdrop.dispatchEvent(new MouseEvent('click', { bubbles: false }));
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    expect(onClose).toHaveBeenCalledTimes(2);
  });

  it('traps Tab and Shift+Tab inside the panel and restores focus on close', async () => {
    const trigger = document.createElement('button');
    trigger.id = 'trigger-btn';
    document.body.appendChild(trigger);
    trigger.focus();
    expect(document.activeElement).toBe(trigger);

    try {
      const open = ref(false);
      app = createApp({
        render: () =>
          h(
            PhDialog,
            {
              open: open.value,
              ariaLabel: '焦点测试',
            },
            () => [
              h('button', { type: 'button', id: 'first-btn' }, '第一个'),
              h('input', { type: 'text', id: 'middle-input' }),
              h('button', { type: 'button', id: 'last-btn' }, '最后一个'),
            ],
          ),
      });
      app.mount(container);
      await nextTick();

      open.value = true;
      await nextTick();
      await nextTick();

      const first = document.body.querySelector<HTMLButtonElement>('#first-btn')!;
      const last = document.body.querySelector<HTMLButtonElement>('#last-btn')!;
      expect(document.activeElement).toBe(first);

      // Shift+Tab from first wraps to last
      const backEv = dispatchTab(first, true);
      expect(backEv.defaultPrevented).toBe(true);
      expect(document.activeElement).toBe(last);

      // Tab from last wraps to first
      const fwdEv = dispatchTab(last, false);
      expect(fwdEv.defaultPrevented).toBe(true);
      expect(document.activeElement).toBe(first);

      // Close restores focus to trigger
      open.value = false;
      await nextTick();
      expect(document.activeElement).toBe(trigger);
    } finally {
      trigger.remove();
    }
  });

  it('focuses the dialog panel itself when no focusable descendants exist', async () => {
    app = createApp({
      render: () =>
        h(PhDialog, { open: true, ariaLabel: '纯文本弹窗' }, () => h('p', '无交互元素')),
    });
    app.mount(container);
    await nextTick();
    await nextTick();

    const dialog = document.body.querySelector<HTMLElement>('[role="dialog"]')!;
    expect(document.activeElement).toBe(dialog);

    const tabEv = dispatchTab(dialog, false);
    expect(tabEv.defaultPrevented).toBe(true);
    expect(document.activeElement).toBe(dialog);
  });

  it('reference-counts body overflow lock for nested dialogs and restores on unmount', async () => {
    document.body.style.overflow = 'auto';
    const outerOpen = ref(false);
    const innerOpen = ref(false);
    const onOuterClose = vi.fn(() => {
      outerOpen.value = false;
    });
    const onInnerClose = vi.fn(() => {
      innerOpen.value = false;
    });

    app = createApp({
      render: () => [
        h(
          PhDialog,
          { open: outerOpen.value, ariaLabel: '外层弹窗', onClose: onOuterClose },
          () => h('button', { type: 'button', id: 'outer-btn' }, '外层按钮'),
        ),
        h(
          PhDialog,
          { open: innerOpen.value, ariaLabel: '内层弹窗', onClose: onInnerClose },
          () => h('button', { type: 'button', id: 'inner-btn' }, '内层按钮'),
        ),
      ],
    });
    app.mount(container);
    await nextTick();
    expect(document.body.style.overflow).toBe('auto');

    outerOpen.value = true;
    await nextTick();
    expect(document.body.style.overflow).toBe('hidden');

    innerOpen.value = true;
    await nextTick();
    expect(document.body.style.overflow).toBe('hidden');

    // Escape closes only topmost (inner) dialog
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }));
    await nextTick();
    expect(onInnerClose).toHaveBeenCalledTimes(1);
    expect(onOuterClose).not.toHaveBeenCalled();
    // Still locked by outer dialog
    expect(document.body.style.overflow).toBe('hidden');

    // Unmounting while outer is still open must restore body overflow
    app.unmount();
    app = null;
    expect(document.body.style.overflow).toBe('auto');
  });
});
