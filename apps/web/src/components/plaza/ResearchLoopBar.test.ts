// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { createApp, defineComponent, h, type App } from 'vue';
import ResearchLoopBar from '@/components/plaza/ResearchLoopBar.vue';

const RouterLinkStub = defineComponent({
  name: 'RouterLink',
  props: { to: { type: [String, Object], required: true } },
  setup(props, { slots, attrs }) {
    return () =>
      h(
        'a',
        { ...attrs, href: typeof props.to === 'string' ? props.to : '#' },
        slots.default?.(),
      );
  },
});

describe('ResearchLoopBar', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  function mountBar(props: Record<string, unknown>) {
    let discoverCount = 0;
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp({
      render: () =>
        h(ResearchLoopBar, {
          authenticated: false,
          radarCount: 0,
          radarUnreadCount: 0,
          ...props,
          onDiscover: () => {
            discoverCount += 1;
          },
        }),
    });
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    return { el: container, getDiscoverCount: () => discoverCount };
  }

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
  });

  it('renders all 4 steps with canonical links and concise unauthenticated copy', () => {
    const { el, getDiscoverCount } = mountBar({
      authenticated: false,
      radarCount: 3,
      radarUnreadCount: 5,
      activeStep: 'discover',
    });

    const stepLinks = Array.from(el.querySelectorAll('a'));
    expect(stepLinks).toHaveLength(4);
    expect(stepLinks.map((a) => a.getAttribute('href'))).toEqual([
      '/',
      '/radars',
      '/library',
      '/reports',
    ]);

    expect(el.textContent).toContain('01');
    expect(el.textContent).toContain('发现线索');
    expect(el.textContent).toContain('02');
    expect(el.textContent).toContain('持续盯盘');
    expect(el.textContent).toContain('新建追踪');
    expect(el.textContent).toContain('03');
    expect(el.textContent).toContain('沉淀入库');
    expect(el.textContent).toContain('收藏素材');
    expect(el.textContent).toContain('04');
    expect(el.textContent).toContain('输出研报');
    expect(el.textContent).toContain('生成简报');

    expect(el.textContent).not.toContain('3 个雷达');
    expect(el.querySelector('[data-testid="research-loop-unread-badge"]')).toBeNull();
    expect(stepLinks[0]?.getAttribute('aria-current')).toBe('step');

    stepLinks[0]?.dispatchEvent(new MouseEvent('click', { bubbles: true, cancelable: true }));
    expect(getDiscoverCount()).toBe(1);
  });

  it('shows real radar counts and unread badge when authenticated', () => {
    const { el } = mountBar({
      authenticated: true,
      radarCount: 4,
      radarUnreadCount: 7,
      activeStep: 'track',
    });

    const trackStep = el.querySelector('[data-testid="research-loop-step-track"]');
    expect(trackStep?.textContent).toContain('4 个雷达');
    expect(trackStep?.getAttribute('aria-current')).toBe('step');
    expect(
      el.querySelector('[data-testid="research-loop-unread-badge"]')?.textContent?.trim(),
    ).toBe('新增 7');
    expect(el.textContent).toContain('查看情报库');
    expect(el.textContent).toContain('一键成稿');
  });

  it('hides unread badge when radarUnreadCount is 0 and caps display at 99+', () => {
    const first = mountBar({
      authenticated: true,
      radarCount: 2,
      radarUnreadCount: 0,
    });
    expect(first.el.querySelector('[data-testid="research-loop-unread-badge"]')).toBeNull();
    expect(first.el.textContent).toContain('2 个雷达');

    app?.unmount();
    container.remove();

    const second = mountBar({
      authenticated: true,
      radarCount: 5,
      radarUnreadCount: 120,
    });
    expect(
      second.el.querySelector('[data-testid="research-loop-unread-badge"]')?.textContent?.trim(),
    ).toBe('新增 99+');
  });

  it('does not intercept discover click when activeStep is not discover', () => {
    const { el, getDiscoverCount } = mountBar({
      authenticated: true,
      radarCount: 1,
      radarUnreadCount: 0,
      activeStep: 'report',
    });
    const discoverLink = el.querySelector('[data-testid="research-loop-step-discover"]');
    const ev = new MouseEvent('click', { bubbles: true, cancelable: true });
    discoverLink?.dispatchEvent(ev);
    expect(getDiscoverCount()).toBe(0);
    expect(ev.defaultPrevented).toBe(false);
  });
});
