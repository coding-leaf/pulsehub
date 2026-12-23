// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createApp, h, nextTick, ref, type App } from 'vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';

function dispatchKey(target: HTMLElement, key: string): KeyboardEvent {
  const ev = new KeyboardEvent('keydown', { key, bubbles: true, cancelable: true });
  target.dispatchEvent(ev);
  return ev;
}

describe('PhTabs', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  const sampleTabs: PhTabItem[] = [
    { key: 'inbox', label: '站内收件箱', badge: 3, badgeTone: 'danger' },
    { key: 'delivery', label: '推送异常', badge: '!', badgeTone: 'warning' },
    { key: 'channels', label: '通知渠道', badge: 0, badgeTone: 'neutral' },
  ];

  beforeEach(() => {
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container.remove();
  });

  it('renders WAI-ARIA tablist attributes, roving tabindex, and badges', async () => {
    const active = ref('delivery');
    app = createApp({
      render: () =>
        h(PhTabs, {
          modelValue: active.value,
          tabs: sampleTabs,
          ariaLabel: '消息视图',
          idPrefix: 'notif',
          'onUpdate:modelValue': (val: string) => {
            active.value = val;
          },
        }),
    });
    app.mount(container);
    await nextTick();

    const list = container.querySelector('[role="tablist"]')!;
    expect(list.getAttribute('aria-label')).toBe('消息视图');

    const tabs = Array.from(container.querySelectorAll<HTMLButtonElement>('[role="tab"]'));
    expect(tabs).toHaveLength(3);
    expect(tabs[0].id).toBe('notif-tab-inbox');
    expect(tabs[0].getAttribute('aria-controls')).toBe('notif-panel-inbox');
    expect(tabs[0].getAttribute('aria-selected')).toBe('false');
    expect(tabs[0].getAttribute('tabindex')).toBe('-1');

    expect(tabs[1].id).toBe('notif-tab-delivery');
    expect(tabs[1].getAttribute('aria-controls')).toBe('notif-panel-delivery');
    expect(tabs[1].getAttribute('aria-selected')).toBe('true');
    expect(tabs[1].getAttribute('tabindex')).toBe('0');

    expect(tabs[0].textContent).toContain('3');
    expect(tabs[1].textContent).toContain('!');
    expect(tabs[2].textContent).toContain('0');
  });

  it('supports click selection and ArrowRight/ArrowLeft/Home/End keyboard cycling', async () => {
    const active = ref('inbox');
    app = createApp({
      render: () =>
        h(PhTabs, {
          modelValue: active.value,
          tabs: sampleTabs,
          ariaLabel: '模式切换',
          idPrefix: 'hero',
          variant: 'underline',
          size: 'sm',
          'onUpdate:modelValue': (val: string) => {
            active.value = val;
          },
        }),
    });
    app.mount(container);
    await nextTick();

    const tabs = Array.from(container.querySelectorAll<HTMLButtonElement>('[role="tab"]'));
    tabs[0].focus();

    // ArrowRight wraps through all tabs
    const evRight = dispatchKey(tabs[0], 'ArrowRight');
    await nextTick();
    expect(evRight.defaultPrevented).toBe(true);
    expect(active.value).toBe('delivery');
    expect(document.activeElement).toBe(tabs[1]);

    // End jumps to last
    dispatchKey(tabs[1], 'End');
    await nextTick();
    expect(active.value).toBe('channels');
    expect(document.activeElement).toBe(tabs[2]);

    // ArrowRight wraps to first
    dispatchKey(tabs[2], 'ArrowRight');
    await nextTick();
    expect(active.value).toBe('inbox');
    expect(document.activeElement).toBe(tabs[0]);

    // ArrowLeft wraps to last
    dispatchKey(tabs[0], 'ArrowLeft');
    await nextTick();
    expect(active.value).toBe('channels');
    expect(document.activeElement).toBe(tabs[2]);

    // Home jumps to first
    dispatchKey(tabs[2], 'Home');
    await nextTick();
    expect(active.value).toBe('inbox');
    expect(document.activeElement).toBe(tabs[0]);

    // Click selects directly
    tabs[1].click();
    await nextTick();
    expect(active.value).toBe('delivery');
  });

  it('keeps first tab keyboard-focusable when modelValue does not match any tab', async () => {
    app = createApp({
      render: () =>
        h(PhTabs, {
          modelValue: 'missing',
          tabs: sampleTabs,
          ariaLabel: '兜底测试',
          idPrefix: 'fallback',
        }),
    });
    app.mount(container);
    await nextTick();

    const tabs = Array.from(container.querySelectorAll<HTMLButtonElement>('[role="tab"]'));
    expect(tabs[0].getAttribute('tabindex')).toBe('0');
    expect(tabs[1].getAttribute('tabindex')).toBe('-1');
    expect(tabs[2].getAttribute('tabindex')).toBe('-1');
  });
});
