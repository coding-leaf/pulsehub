// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import SourcesDirectoryView from '@/views/SourcesDirectoryView.vue';
import TopicHubView from '@/views/TopicHubView.vue';
import type { SourceDirectoryPayload, TopicHubPayload } from '@/types/discovery';

const SOURCES_FIXTURE: SourceDirectoryPayload = {
  items: [
    {
      source_id: 'src_caixin',
      name: '财新网',
      channel_key: 'business_industry',
      region: 'domestic',
      connector_type: 'rss',
      status: 'healthy',
      last_fetched_at: '2026-12-23T01:00:00Z',
      recent_event_count_7d: 18,
    },
    {
      source_id: 'src_reuters',
      name: 'Reuters',
      channel_key: 'global_pulse',
      region: 'overseas',
      connector_type: 'rss',
      status: 'degraded',
      last_fetched_at: '2026-12-22T23:00:00Z',
      recent_event_count_7d: 12,
    },
  ],
  total: 2,
};

const TOPIC_FIXTURE: TopicHubPayload = {
  topic: '国产算力',
  blocked: false,
  total_events: 3,
  channels: [{ channel_key: 'ai_tech', count: 3 }],
  daily_trend: [
    { date: '2026-12-21', count: 1, avg_heat: 72 },
    { date: '2026-12-22', count: 2, avg_heat: 84 },
  ],
  items: [
    {
      event_id: 'evt_t1',
      cluster_id: 'cls_t1',
      channel_key: 'ai_tech',
      title: '国产算力集群完成大规模组网验证',
      summary_lead: '实测吞吐指标达标。',
      summary_status: 'ready',
      article_count: 5,
      distinct_sources: 3,
      source_names: ['财新网'],
      heat_score: 86,
      updated_at: '2026-12-22T15:00:00Z',
    },
  ],
};

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_disc',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('Discovery views (SourcesDirectoryView & TopicHubView)', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    setActivePinia(createPinia());
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
    vi.unstubAllGlobals();
  });

  it('filters SourcesDirectoryView by region and links to Plaza with ?source=', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/sources/directory')) {
        const parsed = new URL(url, 'http://localhost');
        const region = parsed.searchParams.get('region');
        const filtered = region
          ? SOURCES_FIXTURE.items.filter((s) => s.region === region)
          : SOURCES_FIXTURE.items;
        return jsonResponse({ items: filtered, total: filtered.length });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/sources', component: SourcesDirectoryView },
      ],
    });
    await router.push('/sources');
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(SourcesDirectoryView);
    app.use(createPinia());
    app.use(router);
    app.mount(container);
    await flushPromises();

    expect(container.querySelector('[data-testid="source-card-src_caixin"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="source-card-src_reuters"]')).not.toBeNull();

    // Filter overseas only
    container.querySelector<HTMLButtonElement>('[data-testid="source-region-overseas"]')?.click();
    await flushPromises();

    expect(container.querySelector('[data-testid="source-card-src_caixin"]')).toBeNull();
    const reutersCard = container.querySelector<HTMLAnchorElement>(
      '[data-testid="source-card-src_reuters"]',
    );
    expect(reutersCard).not.toBeNull();
    expect(reutersCard?.getAttribute('href')).toBe('/?source=Reuters');
    expect(reutersCard?.textContent).toContain('波动');
  });

  it('renders TopicHubView normal topic and blocked topic states', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/topics/')) {
        if (url.includes(encodeURIComponent('受限词'))) {
          return jsonResponse({
            topic: '受限词',
            blocked: true,
            total_events: 0,
            channels: [],
            daily_trend: [],
            items: [],
          });
        }
        return jsonResponse(TOPIC_FIXTURE);
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/radars', component: defineComponent({ template: '<div />' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div />' }) },
        { path: '/topics/:topic', component: TopicHubView },
      ],
    });
    await router.push('/topics/国产算力');
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(TopicHubView);
    app.use(createPinia());
    app.use(router);
    app.mount(container);
    await flushPromises();

    expect(container.querySelector('[data-testid="topic-trend-bars"]')).not.toBeNull();
    expect(container.querySelector('[data-testid="topic-events-list"]')?.textContent).toContain(
      '国产算力集群完成大规模组网验证',
    );
    expect(container.querySelector('[data-testid="track-topic-btn"]')).not.toBeNull();

    // Switch to blocked topic
    await router.push('/topics/受限词');
    await flushPromises();

    expect(container.querySelector('[data-testid="topic-blocked-state"]')?.textContent).toContain(
      '该主题暂不支持聚合展示',
    );
    expect(container.querySelector('[data-testid="track-topic-btn"]')).toBeNull();
  });

  it('displays 7d fetch/cluster quality rates with — fallback and sorts nulls to bottom', async () => {
    const metricsFixture: SourceDirectoryPayload = {
      items: [
        {
          source_id: 'src_null',
          name: '新接入源',
          channel_key: 'general_hot',
          region: 'domestic',
          connector_type: 'rss',
          status: 'healthy',
          last_fetched_at: null,
          recent_event_count_7d: 2,
          run_count_7d: 0,
          fetch_success_rate_7d: null,
          effective_cluster_rate_7d: null,
          inserted_articles_7d: 0,
        },
        {
          source_id: 'src_low_fetch',
          name: '波动源',
          channel_key: 'global_pulse',
          region: 'overseas',
          connector_type: 'rss',
          status: 'degraded',
          last_fetched_at: '2026-12-22T20:00:00Z',
          recent_event_count_7d: 25,
          run_count_7d: 10,
          fetch_success_rate_7d: 60.0,
          effective_cluster_rate_7d: 88.5,
          inserted_articles_7d: 35,
        },
        {
          source_id: 'src_high_fetch',
          name: '稳定源',
          channel_key: 'business_industry',
          region: 'domestic',
          connector_type: 'rss',
          status: 'healthy',
          last_fetched_at: '2026-12-23T01:00:00Z',
          recent_event_count_7d: 14,
          run_count_7d: 20,
          fetch_success_rate_7d: 95.24,
          effective_cluster_rate_7d: 42.1,
          inserted_articles_7d: 48,
        },
      ],
      total: 3,
    };

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(metricsFixture);
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/sources', component: SourcesDirectoryView },
      ],
    });
    await router.push('/sources');
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(SourcesDirectoryView);
    app.use(createPinia());
    app.use(router);
    app.mount(container);
    await flushPromises();

    // Check rate formatting & null fallback
    expect(
      container.querySelector('[data-testid="source-fetch-rate-src_high_fetch"]')?.textContent?.trim(),
    ).toBe('95.2%');
    expect(
      container.querySelector('[data-testid="source-cluster-rate-src_low_fetch"]')?.textContent?.trim(),
    ).toBe('88.5%');
    expect(
      container.querySelector('[data-testid="source-fetch-rate-src_null"]')?.textContent?.trim(),
    ).toBe('—');
    expect(
      container.querySelector('[data-testid="source-cluster-rate-src_null"]')?.textContent?.trim(),
    ).toBe('—');
    expect(
      container.querySelector('[data-testid="source-card-src_high_fetch"]')?.textContent,
    ).toContain('运行 20 次 · 新增 48 篇');

    const getCardOrder = () =>
      Array.from(container.querySelectorAll('[data-testid^="source-card-"]')).map((el) =>
        el.getAttribute('data-testid'),
      );

    // Default order preserved
    expect(getCardOrder()).toEqual([
      'source-card-src_null',
      'source-card-src_low_fetch',
      'source-card-src_high_fetch',
    ]);

    const select = container.querySelector<HTMLSelectElement>('[data-testid="source-sort-select"]');
    expect(select).not.toBeNull();

    // Sort by fetch_success_rate_7d (null at bottom)
    select!.value = 'fetch_success_rate_7d';
    select!.dispatchEvent(new Event('change'));
    await nextTick();
    expect(getCardOrder()).toEqual([
      'source-card-src_high_fetch',
      'source-card-src_low_fetch',
      'source-card-src_null',
    ]);

    // Sort by effective_cluster_rate_7d (null at bottom)
    select!.value = 'effective_cluster_rate_7d';
    select!.dispatchEvent(new Event('change'));
    await nextTick();
    expect(getCardOrder()).toEqual([
      'source-card-src_low_fetch',
      'source-card-src_high_fetch',
      'source-card-src_null',
    ]);

    // Sort by recent_event_count_7d
    select!.value = 'recent_event_count_7d';
    select!.dispatchEvent(new Event('change'));
    await nextTick();
    expect(getCardOrder()).toEqual([
      'source-card-src_low_fetch',
      'source-card-src_high_fetch',
      'source-card-src_null',
    ]);
  });
});
