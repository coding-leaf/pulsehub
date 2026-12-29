// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import { useAuthStore } from '@/stores/auth';
import { useRadarsStore } from '@/stores/radars';
import PlazaView from '@/views/PlazaView.vue';
import type { EventPagePayload } from '@/types/events';
import type { RadarItem } from '@/types/radars';

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_plaza_loop_test',
      timestamp: '2026-12-29T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const CHANNELS_FIXTURE = [
  {
    channel_key: 'ai_tech',
    display_name: 'AI 科技',
    description: 'AI 与科技动态',
    enabled: true,
    sort_order: 1,
  },
  {
    channel_key: 'policy_macro',
    display_name: '政策宏观',
    description: '政策与宏观经济',
    enabled: true,
    sort_order: 2,
  },
];

const EVENTS_FIXTURE: EventPagePayload = {
  items: [
    {
      event_id: 'evt_ai_1',
      cluster_id: 'cls_ai_1',
      title: '多模态模型迎来新一轮开源发布',
      summary_lead: '多家机构发布开源多模态模型。',
      channel_key: 'ai_tech',
      source_names: ['新华网', 'Reuters'],
      article_count: 4,
      distinct_sources: 2,
      heat_score: 88,
      summary_status: 'ready',
      published_at: '2026-12-29T08:00:00Z',
      updated_at: '2026-12-29T09:00:00Z',
    },
  ],
  total: 1,
  page: 1,
  page_size: 12,
  search_meta: {
    mode: 'hybrid_vector',
    query_blocked: false,
  },
};

const EXISTING_RADARS: RadarItem[] = [
  {
    radar_id: 'rdr_1',
    name: 'AI 芯片动态',
    semantic_query: '关注算力芯片动态',
    keywords: ['算力'],
    entities: [],
    channel_keys: ['ai_tech'],
    min_match_score: 0.62,
    enabled: true,
    unread_count: 3,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-28T00:00:00Z',
  },
  {
    radar_id: 'rdr_2',
    name: '新能源汽车政策',
    semantic_query: '关注新能源政策',
    keywords: ['新能源'],
    entities: [],
    channel_keys: ['policy_macro'],
    min_match_score: 0.62,
    enabled: true,
    unread_count: 2,
    created_at: '2026-12-21T00:00:00Z',
    updated_at: '2026-12-28T00:00:00Z',
  },
];

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('PlazaView Research Loop & Search-to-Radar Flow', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountPlaza(options: { authenticated: boolean; queryBlocked?: boolean }) {
    const pinia = createPinia();
    setActivePinia(pinia);

    const authStore = useAuthStore();
    if (options.authenticated) {
      authStore.token = 'tok_plaza_test';
      authStore.user = {
        user_id: 'u_1',
        email: 'researcher@example.com',
        display_name: 'Researcher',
        role: 'user',
        plan_tier: 'beta_free',
        preferred_channels: ['ai_tech'],
        email_verified: true,
        created_at: '2026-12-01T00:00:00Z',
      };
      authStore.radarCount = 2;
      authStore.hydrated = true;
    }

    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: PlazaView },
        { path: '/login', component: { template: '<div data-testid="login-page">login</div>' } },
        { path: '/radars', component: { template: '<div>radars</div>' } },
        { path: '/radars/:id', component: { template: '<div>radar-detail</div>' } },
        { path: '/library', component: { template: '<div>library</div>' } },
        { path: '/reports', component: { template: '<div>reports</div>' } },
        { path: '/notifications', component: { template: '<div>notifications</div>' } },
        { path: '/events/:id', component: { template: '<div>event-detail</div>' } },
        { path: '/topics/:keyword', component: { template: '<div>topic</div>' } },
      ],
    });
    await router.push('/');
    await router.isReady();

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/trends/overview')) {
        return jsonResponse({ series: [], hot_keywords: [], window_days: 7 });
      }
      if (url.includes('/api/v1/events/saved-status')) return jsonResponse({ saved_event_ids: [] });
      if (url.includes('/api/v1/events')) {
        const isQuery = url.includes('q=');
        return jsonResponse({
          ...EVENTS_FIXTURE,
          search_meta: isQuery
            ? { mode: 'hybrid_vector', query_blocked: Boolean(options.queryBlocked) }
            : undefined,
        });
      }
      if (url === '/api/v1/radars/templates') return jsonResponse({ items: [] });
      if (url === '/api/v1/radars' && method === 'GET') return jsonResponse(EXISTING_RADARS);
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse({
          radar_id: 'rdr_from_search',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          channel_keys: body.channel_keys,
          notification_channel_ids: [],
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          unread_count: 0,
          created_at: '2026-12-29T10:00:00Z',
          updated_at: '2026-12-29T10:00:00Z',
        });
      }
      if (url.includes('/api/v1/notification-channels')) return jsonResponse([]);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse({ items: [], total: 0 });
      if (url === '/api/v1/reports/templates') return jsonResponse({ items: [] });
      if (url === '/api/v1/auth/me') {
        return jsonResponse({
          user: authStore.user,
          quotas: [],
          unread_count: 0,
          radar_count: 3,
          radar_limit: 10,
          rss_url: '',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(PlazaView);
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushPromises();

    return { el: container, router, radarsStore: useRadarsStore() };
  }

  beforeEach(() => {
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

  it('renders ResearchLoopBar with live radar counts and unread badge when authenticated', async () => {
    const { el } = await mountPlaza({ authenticated: true });

    const bar = el.querySelector('[data-testid="research-loop-bar"]');
    expect(bar).not.toBeNull();
    expect(bar?.textContent).toContain('2 个雷达');
    expect(
      el.querySelector('[data-testid="research-loop-unread-badge"]')?.textContent?.trim(),
    ).toBe('新增 5');
    expect(el.querySelector('[data-testid="track-query-btn"]')).toBeNull();
  });

  it('opens RadarRuleDrawer prefilled with activeQuery and selectedChannel, then upserts and shows link', async () => {
    const { el, radarsStore } = await mountPlaza({ authenticated: true });

    // Select channel "AI 科技"
    const aiChannelBtn = Array.from(el.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'AI 科技',
    );
    expect(aiChannelBtn).toBeDefined();
    aiChannelBtn?.click();
    await flushPromises();

    // Submit search query
    const input = el.querySelector<HTMLInputElement>('#plaza-search')!;
    input.value = '大模型';
    input.dispatchEvent(new Event('input'));
    el.querySelector('form')?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    const trackBtn = el.querySelector<HTMLButtonElement>('[data-testid="track-query-btn"]');
    expect(trackBtn).not.toBeNull();
    expect(trackBtn?.textContent).toContain('+ 追踪「大模型」');

    // Open drawer
    trackBtn?.click();
    await flushPromises();

    expect(
      document.body.querySelector<HTMLInputElement>('#plaza-radar-drawer-name')?.value,
    ).toBe('大模型');

    // Save drawer and verify channel_keys payload + upsert + banner link
    const dialogForm = document.body.querySelector<HTMLFormElement>('[role="dialog"] form');
    expect(dialogForm).not.toBeNull();
    dialogForm?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    const postCall = fetchMock.mock.calls.find(
      ([url, init]) => String(url) === '/api/v1/radars' && init?.method === 'POST',
    );
    expect(postCall).toBeDefined();
    const posted = JSON.parse(String(postCall?.[1]?.body)) as Record<string, unknown>;
    expect(posted.name).toBe('大模型');
    expect(posted.keywords).toEqual(['大模型']);
    expect(posted.channel_keys).toEqual(['ai_tech']);

    expect(radarsStore.radars.some((r) => r.radar_id === 'rdr_from_search')).toBe(true);
    const link = el.querySelector<HTMLAnchorElement>('a[href="/radars/rdr_from_search"]');
    expect(link).not.toBeNull();
  });

  it('redirects unauthenticated users to /login when clicking track query button', async () => {
    const { el, router } = await mountPlaza({ authenticated: false });

    const input = el.querySelector<HTMLInputElement>('#plaza-search')!;
    input.value = '量子计算';
    input.dispatchEvent(new Event('input'));
    el.querySelector('form')?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    const trackBtn = el.querySelector<HTMLButtonElement>('[data-testid="track-query-btn"]');
    expect(trackBtn).not.toBeNull();
    trackBtn?.click();
    await flushPromises();

    expect(router.currentRoute.value.path).toBe('/login');
    expect(router.currentRoute.value.query.redirect).toBe('/');
  });

  it('hides track query button when search query is blocked', async () => {
    const { el } = await mountPlaza({ authenticated: true, queryBlocked: true });

    const input = el.querySelector<HTMLInputElement>('#plaza-search')!;
    input.value = '敏感词';
    input.dispatchEvent(new Event('input'));
    el.querySelector('form')?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(el.querySelector('[data-testid="track-query-btn"]')).toBeNull();
  });

  it('updates QaAskPanel starter questions dynamically when switching channels', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/events?')) return jsonResponse(EVENTS_FIXTURE);
      if (url.includes('/api/v1/trends/overview')) {
        return jsonResponse({
          channel_key: 'all',
          days: 7,
          series: [],
          hot_keywords: [],
          active_sources_count: 10,
          total_passed_events: 1,
          updated_at: '2026-12-29T09:00:00Z',
        });
      }
      if (url.includes('/api/v1/library/status')) return jsonResponse({ saved_event_ids: [] });
      if (url.includes('/api/v1/radars')) return jsonResponse(EXISTING_RADARS);
      if (url.includes('/api/v1/qa/history')) return jsonResponse({ items: [] });
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const { el } = await mountPlaza({ authenticated: true });
    await flushPromises();

    // Switch hero tab to AI 问答
    const qaTabBtn = Array.from(el.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === 'AI 问答',
    );
    expect(qaTabBtn).toBeDefined();
    qaTabBtn!.click();
    await flushPromises();

    // Global neutral starter questions
    expect(el.textContent).toContain('近期全站热度较高的重点事件有哪些？');

    // Click '政策宏观' channel tab
    const policyBtn = Array.from(el.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === '政策宏观',
    );
    expect(policyBtn).toBeDefined();
    policyBtn!.click();
    await flushPromises();

    expect(el.textContent).toContain('近期「政策宏观」有哪些值得关注的实质性新进展？');
    expect(el.textContent).not.toContain('近期全站热度较高的重点事件有哪些？');
  });
});
