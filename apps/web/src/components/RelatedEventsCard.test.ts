// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';
import { createApp, defineComponent, h, nextTick, type App } from 'vue';
import RelatedEventsCard from '@/components/RelatedEventsCard.vue';
import type { RelatedEventItem } from '@/types/events';

const RELATED_FIXTURE: RelatedEventItem[] = [
  {
    event_id: 'evt_r1',
    cluster_id: 'cls_r1',
    title: '算力中心液冷方案行业标准发布',
    summary_lead: '能耗指标进一步收紧。',
    channel_key: 'ai_tech',
    heat_score: 76,
    source_count: 4,
    updated_at: '2026-12-22T09:00:00Z',
    similarity_score: 0.84,
    relation_reason: '共同聚焦数据中心与算力基础设施',
  },
  {
    event_id: 'evt_r2',
    cluster_id: 'cls_r2',
    title: '头部云厂商上调明年资本开支预期',
    summary_lead: '重点投向 AI 服务器采购。',
    channel_key: 'business_industry',
    heat_score: 68,
    source_count: 3,
    updated_at: '2026-12-21T18:00:00Z',
    similarity_score: 0.71,
    relation_reason: '同属算力产业链上下游动态',
  },
];

const RouterLinkStub = defineComponent({
  name: 'RouterLink',
  props: { to: { type: [String, Object], required: true } },
  setup(props, { slots }) {
    return () =>
      h('a', { href: typeof props.to === 'string' ? props.to : '#' }, slots.default?.());
  },
});

describe('RelatedEventsCard', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;

  beforeEach(() => {
    setActivePinia(createPinia());
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
  });

  it('renders related event items with similarity percentage badges and reasons', async () => {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(RelatedEventsCard, { items: RELATED_FIXTURE, loading: false });
    app.use(createPinia());
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await nextTick();

    const list = container.querySelector('[data-testid="related-events-list"]');
    expect(list).not.toBeNull();
    expect(list?.textContent).toContain('算力中心液冷方案行业标准发布');
    expect(list?.textContent).toContain('共同聚焦数据中心与算力基础设施');
    expect(list?.textContent).toContain('头部云厂商上调明年资本开支预期');

    const badges = Array.from(
      container.querySelectorAll('[data-testid="related-similarity-badge"]'),
    ).map((el) => el.textContent?.trim());
    expect(badges).toEqual(['84%', '71%']);

    const links = Array.from(container.querySelectorAll('a')).map((a) => a.getAttribute('href'));
    expect(links).toEqual(['/events/evt_r1', '/events/evt_r2']);
  });

  it('renders clean empty state when no related events exist', async () => {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(RelatedEventsCard, { items: [], loading: false });
    app.use(createPinia());
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await nextTick();

    expect(container.querySelector('[data-testid="related-events-list"]')).toBeNull();
    expect(container.querySelector('[data-testid="related-events-empty"]')?.textContent).toContain(
      '暂无高相关度延伸事件',
    );
    expect(container.querySelector('[data-testid="create-report-with-related-btn"]')).toBeNull();
  });

  it('shows report action button when enabled with items and emits create-report-with-related', async () => {
    let emitted = 0;
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(RelatedEventsCard, {
      items: RELATED_FIXTURE,
      loading: false,
      showReportAction: true,
      onCreateReportWithRelated: () => {
        emitted += 1;
      },
    });
    app.use(createPinia());
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await nextTick();

    const btn = container.querySelector<HTMLButtonElement>(
      '[data-testid="create-report-with-related-btn"]',
    );
    expect(btn?.textContent?.trim()).toBe('连同相关事件写研报');
    btn?.click();
    expect(emitted).toBe(1);

    // Hidden when error is present
    app.unmount();
    app = createApp(RelatedEventsCard, {
      items: RELATED_FIXTURE,
      loading: false,
      error: '加载失败',
      showReportAction: true,
    });
    app.use(createPinia());
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await nextTick();
    expect(container.querySelector('[data-testid="create-report-with-related-btn"]')).toBeNull();
  });
});
