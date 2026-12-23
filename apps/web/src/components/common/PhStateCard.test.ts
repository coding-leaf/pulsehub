// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createApp, h, type App } from 'vue';
import PhStateCard from '@/components/common/PhStateCard.vue';

describe('PhStateCard', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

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

  it('renders empty variant by default with ph-card and no alert role', () => {
    app = createApp({
      render: () =>
        h(
          PhStateCard,
          {
            title: '暂无数据',
            description: '换个关键词试试',
            code: 'EMPTY',
          },
          {
            default: () => h('div', { id: 'extra-body' }, '补充说明'),
            actions: () => h('button', { type: 'button', id: 'retry-btn' }, '重置筛选'),
          },
        ),
    });
    app.mount(container);

    const card = container.querySelector<HTMLElement>('[data-ph-state-card]')!;
    expect(card).not.toBeNull();
    expect(card.getAttribute('role')).toBeNull();
    expect(card.getAttribute('data-variant')).toBe('empty');
    expect(card.classList.contains('ph-card')).toBe(true);
    expect(card.classList.contains('px-6')).toBe(true);
    expect(card.textContent).toContain('EMPTY');
    expect(card.textContent).toContain('暂无数据');
    expect(card.textContent).toContain('换个关键词试试');
    expect(card.querySelector('#extra-body')?.textContent).toBe('补充说明');
    expect(card.querySelector('#retry-btn')?.textContent).toBe('重置筛选');
  });

  it('renders error variant with role="alert" and danger-soft styling', () => {
    app = createApp({
      render: () =>
        h(PhStateCard, {
          variant: 'error',
          compact: true,
          code: '503',
          title: '加载失败',
          description: '请稍后重试',
        }),
    });
    app.mount(container);

    const card = container.querySelector<HTMLElement>('[data-ph-state-card]')!;
    expect(card.getAttribute('role')).toBe('alert');
    expect(card.getAttribute('data-variant')).toBe('error');
    expect(card.classList.contains('bg-[var(--ph-danger-soft)]')).toBe(true);
    expect(card.classList.contains('border-[var(--ph-danger)]/30')).toBe(true);
    expect(card.classList.contains('px-4')).toBe(true);
  });

  it('renders blocked variant with danger border and surface background without role="alert"', () => {
    app = createApp({
      render: () =>
        h(PhStateCard, {
          variant: 'blocked',
          code: '451',
          title: '内容暂不可见',
        }),
    });
    app.mount(container);

    const card = container.querySelector<HTMLElement>('[data-ph-state-card]')!;
    expect(card.getAttribute('role')).toBeNull();
    expect(card.getAttribute('data-variant')).toBe('blocked');
    expect(card.classList.contains('border-[var(--ph-danger)]/35')).toBe(true);
    expect(card.classList.contains('bg-[var(--ph-surface)]')).toBe(true);
    expect(card.textContent).toContain('451');
  });
});
