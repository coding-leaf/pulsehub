// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import RadarFeedList from '@/components/radars/RadarFeedList.vue';
import { useAuthStore } from '@/stores/auth';
import EventDetailView from '@/views/EventDetailView.vue';
import RadarWorkspaceView from '@/views/RadarWorkspaceView.vue';
import type { EventDetail } from '@/types/events';
import type { RadarFeedItem, RadarWorkspacePayload } from '@/types/radars';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_loop_bridge',
      timestamp: '2026-12-29T10:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

async function flushMicrotasks(): Promise<void> {
  await new Promise((resolve) => setTimeout(resolve, 0));
  for (let i = 0; i < 20; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function makeFeedItem(overrides: Partial<RadarFeedItem> = {}): RadarFeedItem {
  return {
    delivery_id: 'del_1',
    event_id: 'evt_1',
    title: '算力集群扩建动态',
    channel_key: 'ai_tech',
    summary_lead: '多家机构披露新一批算力部署计划。',
    source_names: ['第一财经'],
    cover_image_url: null,
    match_score: 0.91,
    matched_terms: ['算力'],
    matched_at: '2026-12-29T09:00:00Z',
    is_new: true,
    alert_type: 'new_match',
    alert_reason: null,
    ...overrides,
  };
}

function makeWorkspacePayload(items: RadarFeedItem[]): RadarWorkspacePayload {
  return {
    radar: {
      radar_id: 'rad_123',
      name: 'AI 算力追踪',
      keywords: ['算力', '芯片'],
      entities: [],
      exclude_keywords: [],
      semantic_query: '关注算力基础设施与供应链动态',
      channel_keys: ['ai_tech'],
      min_match_score: 0.45,
      enabled: true,
      unread_count: 1,
      last_matched_at: '2026-12-29T09:00:00Z',
      sync_status: 'synced',
      origin_cluster_id: null,
      digest_schedule_enabled: false,
      digest_schedule_time: '08:00',
      created_at: '2026-12-20T00:00:00Z',
      updated_at: '2026-12-29T09:00:00Z',
    },
    origin_event: null,
    total_matched_count: items.length,
    unread_count: 1,
    activity_7d: [],
    items,
    latest_digest: null,
  };
}

function makeEventDetail(eventId = 'evt_99'): EventDetail {
  return {
    event_id: eventId,
    cluster_id: 'clu_99',
    title: '新能源储能行业标准更新',
    channel_key: 'industry',
    heat_score: 82.5,
    summary_status: 'ready',
    summary_lead: '有关部门发布新版储能系统技术规范。',
    key_metrics: [],
    source_mosaic: [],
    timeline: [],
    citations: [],
    source_names: ['经济日报'],
    distinct_sources: 3,
    article_count: 5,
    cover_image_url: null,
    updated_at: '2026-12-29T09:30:00Z',
  };
}

function seedAuthenticatedUser(pinia: ReturnType<typeof createPinia>): void {
  const authStore = useAuthStore(pinia);
  authStore.token = 'tok_test';
  authStore.user = {
    user_id: 'usr_1',
    email: 'analyst@pulsehub.local',
    display_name: '测试研究员',
    role: 'user',
    plan_tier: 'pro',
    preferred_channels: [],
    email_verified: true,
    created_at: '2026-12-01T00:00:00Z',
  };
  authStore.hydrated = true;
}

describe('Research loop bridges (Radar -> Library/Reports & Event -> Reports)', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  let router: Router | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    router = null;
    container?.remove();
    document.body.innerHTML = '';
    vi.unstubAllGlobals();
  });

  it('keeps RadarFeedList backwards compatible when isSaved prop is omitted', async () => {
    const pinia = createPinia();
    setActivePinia(pinia);
    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/');
    await router.isReady();

    app = createApp(RadarFeedList, { items: [makeFeedItem()] });
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    expect(container.querySelector('[data-testid="radar-feed-save-evt_1"]')).toBeNull();
    expect(container.textContent).toContain('查看详情 →');
  });

  it('RadarWorkspaceView syncs library status, toggles save on feed items, and navigates to /reports?create=1&radarId=...', async () => {
    const savedIds = new Set<string>(['evt_2']);
    let statusCalledWith = '';
    let saveCalls = 0;
    let savedPayload: Record<string, unknown> | null = null;

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/channels') {
        return jsonEnvelope([{ key: 'ai_tech', label: 'AI 科技' }]);
      }
      if (url.startsWith('/api/v1/radars/rad_123/workspace')) {
        return jsonEnvelope(
          makeWorkspacePayload([
            makeFeedItem({ delivery_id: 'd1', event_id: 'evt_1', title: '未入库动态' }),
            makeFeedItem({ delivery_id: 'd2', event_id: 'evt_2', title: '已入库动态' }),
          ]),
        );
      }
      if (url.startsWith('/api/v1/library/status?')) {
        statusCalledWith = url;
        return jsonEnvelope({ saved_event_ids: Array.from(savedIds) });
      }
      if (url === '/api/v1/library/items' && method === 'POST') {
        saveCalls += 1;
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        savedPayload = body;
        savedIds.add(String(body.event_id));
        return jsonEnvelope({
          saved_id: 'sav_new',
          event_id: String(body.event_id),
          folder: String(body.folder ?? '默认'),
          tags: Array.isArray(body.tags) ? body.tags : [],
          note: '',
          pinned: false,
          created_at: '2026-12-29T10:00:00Z',
          updated_at: '2026-12-29T10:00:00Z',
          event: { title: '未入库动态', channel_key: 'ai_tech', source_count: 3 },
        });
      }
      if (url.startsWith('/api/v1/qa/logs')) {
        return jsonEnvelope({ items: [] });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/radars/:id', component: RadarWorkspaceView },
        { path: '/reports', component: defineComponent({ template: '<div data-testid="reports-stub" />' }) },
        { path: '/library', component: defineComponent({ template: '<div />' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div />' }) },
        { path: '/notifications', component: defineComponent({ template: '<div />' }) },
        { path: '/radars', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/radars/rad_123');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    expect(statusCalledWith).toContain('evt_1');
    expect(statusCalledWith).toContain('evt_2');

    const saveBtn1 = container.querySelector<HTMLButtonElement>('[data-testid="radar-feed-save-evt_1"]')!;
    const saveBtn2 = container.querySelector<HTMLButtonElement>('[data-testid="radar-feed-save-evt_2"]')!;
    expect(saveBtn1.textContent?.trim()).toBe('收入情报库');
    expect(saveBtn2.textContent?.trim()).toBe('已入库');

    saveBtn1.click();
    await flushMicrotasks();

    expect(saveCalls).toBe(1);
    expect(savedPayload).toEqual({
      event_id: 'evt_1',
      folder: 'AI 算力追踪',
      tags: ['算力'],
    });
    expect(saveBtn1.textContent?.trim()).toBe('已入库');
    expect(container.textContent).toContain('查看情报库 →');

    const reportLink = container.querySelector<HTMLAnchorElement>(
      '[data-testid="radar-generate-report-link"]',
    )!;
    expect(reportLink.textContent?.trim()).toBe('生成专题研报');
    reportLink.click();
    await flushMicrotasks();

    expect(router.currentRoute.value.path).toBe('/reports');
    expect(router.currentRoute.value.query).toEqual({ create: '1', radarId: 'rad_123' });
  });

  it('EventDetailView saves an unsaved event before navigating to /reports?create=1&eventIds=...', async () => {
    let saveCalls = 0;

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/channels') return jsonEnvelope([{ key: 'industry', label: '产业' }]);
      if (url === '/api/v1/events/evt_99') return jsonEnvelope(makeEventDetail('evt_99'));
      if (url.startsWith('/api/v1/events/evt_99/trend')) return jsonEnvelope({ points: [] });
      if (url.startsWith('/api/v1/events/evt_99/related')) return jsonEnvelope({ items: [] });
      if (url === '/api/v1/radars') return jsonEnvelope([]);
      if (url.startsWith('/api/v1/library/status?')) return jsonEnvelope({ saved_event_ids: [] });
      if (url === '/api/v1/library/items' && method === 'POST') {
        saveCalls += 1;
        return jsonEnvelope({
          saved_id: 'sav_99',
          event_id: 'evt_99',
          folder: '默认',
          tags: [],
          note: '',
          pinned: false,
          created_at: '2026-12-29T10:00:00Z',
          updated_at: '2026-12-29T10:00:00Z',
          event: { title: '新能源储能行业标准更新', channel_key: 'industry', source_count: 3 },
        });
      }
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/events/:id', component: EventDetailView },
        { path: '/reports', component: defineComponent({ template: '<div data-testid="reports-stub" />' }) },
        { path: '/login', component: defineComponent({ template: '<div />' }) },
        { path: '/', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/events/evt_99');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    const btn = container.querySelector<HTMLButtonElement>('[data-testid="event-create-report-btn"]')!;
    expect(btn.textContent?.trim()).toBe('生成研报');
    btn.click();
    await flushMicrotasks();

    expect(saveCalls).toBe(1);
    expect(router.currentRoute.value.path).toBe('/reports');
    expect(router.currentRoute.value.query).toEqual({ create: '1', eventIds: 'evt_99' });
  });

  it('EventDetailView aborts navigation and surfaces actionError when auto-save fails', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/channels') return jsonEnvelope([{ key: 'industry', label: '产业' }]);
      if (url === '/api/v1/events/evt_fail') return jsonEnvelope(makeEventDetail('evt_fail'));
      if (url.startsWith('/api/v1/events/evt_fail/trend')) return jsonEnvelope({ points: [] });
      if (url.startsWith('/api/v1/events/evt_fail/related')) return jsonEnvelope({ items: [] });
      if (url === '/api/v1/radars') return jsonEnvelope([]);
      if (url.startsWith('/api/v1/library/status?')) return jsonEnvelope({ saved_event_ids: [] });
      if (url === '/api/v1/library/items' && method === 'POST') {
        return jsonEnvelope(null, 500, 50001, 'internal error');
      }
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/events/:id', component: EventDetailView },
        { path: '/reports', component: defineComponent({ template: '<div />' }) },
        { path: '/login', component: defineComponent({ template: '<div />' }) },
        { path: '/', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/events/evt_fail');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="event-create-report-btn"]')!.click();
    await flushMicrotasks();

    expect(router.currentRoute.value.path).toBe('/events/evt_fail');
    expect(container.querySelector('[role="alert"]')?.textContent).toBeTruthy();
  });

  it('EventDetailView redirects unauthenticated users to /login when clicking 生成研报', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/channels') return jsonEnvelope([{ key: 'industry', label: '产业' }]);
      if (url === '/api/v1/events/evt_guest') return jsonEnvelope(makeEventDetail('evt_guest'));
      if (url.startsWith('/api/v1/events/evt_guest/trend')) return jsonEnvelope({ points: [] });
      if (url.startsWith('/api/v1/events/evt_guest/related')) return jsonEnvelope({ items: [] });
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/events/:id', component: EventDetailView },
        { path: '/login', component: defineComponent({ template: '<div data-testid="login-stub" />' }) },
        { path: '/reports', component: defineComponent({ template: '<div />' }) },
        { path: '/', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/events/evt_guest');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="event-create-report-btn"]')!.click();
    await flushMicrotasks();

    expect(router.currentRoute.value.path).toBe('/login');
    expect(router.currentRoute.value.query.redirect).toBe('/events/evt_guest');
  });

  it('EventDetailView navigates straight to /reports?create=1&eventIds=... when already saved without re-posting', async () => {
    let saveCalls = 0;
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/channels') return jsonEnvelope([{ key: 'industry', label: '产业' }]);
      if (url === '/api/v1/events/evt_saved') return jsonEnvelope(makeEventDetail('evt_saved'));
      if (url.startsWith('/api/v1/events/evt_saved/trend')) return jsonEnvelope({ points: [] });
      if (url.startsWith('/api/v1/events/evt_saved/related')) return jsonEnvelope({ items: [] });
      if (url === '/api/v1/radars') return jsonEnvelope([]);
      if (url.startsWith('/api/v1/library/status?')) {
        return jsonEnvelope({ saved_event_ids: ['evt_saved'] });
      }
      if (url === '/api/v1/library/items' && method === 'POST') {
        saveCalls += 1;
        return jsonEnvelope({}, 500);
      }
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/events/:id', component: EventDetailView },
        { path: '/reports', component: defineComponent({ template: '<div />' }) },
        { path: '/login', component: defineComponent({ template: '<div />' }) },
        { path: '/', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/events/evt_saved');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="event-create-report-btn"]')!.click();
    await flushMicrotasks();

    expect(saveCalls).toBe(0);
    expect(router.currentRoute.value.path).toBe('/reports');
    expect(router.currentRoute.value.query).toEqual({ create: '1', eventIds: 'evt_saved' });
  });

  it('EventDetailView create-report-with-related saves primary + up to 4 related events and tolerates partial related save failure', async () => {
    const savedOrder: string[] = [];
    const relatedItems = Array.from({ length: 5 }, (_, idx) => ({
      event_id: `evt_rel_${idx + 1}`,
      cluster_id: `clu_rel_${idx + 1}`,
      title: `相关事件 ${idx + 1}`,
      summary_lead: '相关动态',
      channel_key: 'industry',
      heat_score: 70,
      source_count: 3,
      updated_at: '2026-12-29T09:00:00Z',
      similarity_score: 0.8 - idx * 0.05,
      relation_reason: '同属产业链动态',
    }));

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/channels') return jsonEnvelope([{ channel_key: 'industry', display_name: '产业', sort_order: 1, enabled: true }]);
      if (url === '/api/v1/events/evt_main') return jsonEnvelope(makeEventDetail('evt_main'));
      if (url.startsWith('/api/v1/events/evt_main/trend')) return jsonEnvelope({ points: [] });
      if (url.startsWith('/api/v1/events/evt_main/related')) return jsonEnvelope({ items: relatedItems });
      if (url === '/api/v1/radars') return jsonEnvelope([]);
      if (url.startsWith('/api/v1/library/status?')) {
        return jsonEnvelope({ saved_event_ids: [] });
      }
      if (url === '/api/v1/library/items' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as { event_id: string };
        savedOrder.push(body.event_id);
        // Simulate failure on evt_rel_2 -> must NOT abort other saved events
        if (body.event_id === 'evt_rel_2') {
          return jsonEnvelope(null, 500, 50000, 'temporary error');
        }
        return jsonEnvelope({
          saved_id: `sav_${body.event_id}`,
          event_id: body.event_id,
          folder: '默认收藏',
          tags: [],
          note: '',
          pinned: false,
          created_at: '2026-12-29T10:00:00Z',
          updated_at: '2026-12-29T10:00:00Z',
          event: { title: body.event_id, channel_key: 'industry', source_count: 3 },
        });
      }
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/events/:id', component: EventDetailView },
        { path: '/reports', component: defineComponent({ template: '<div />' }) },
        { path: '/login', component: defineComponent({ template: '<div />' }) },
        { path: '/', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/events/evt_main');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="create-report-with-related-btn"]')!.click();
    await flushMicrotasks();

    // Primary + max 4 related (evt_rel_5 excluded)
    expect(savedOrder).toEqual(['evt_main', 'evt_rel_1', 'evt_rel_2', 'evt_rel_3', 'evt_rel_4']);
    expect(router.currentRoute.value.path).toBe('/reports');
    expect(router.currentRoute.value.query).toEqual({
      create: '1',
      eventIds: 'evt_main,evt_rel_1,evt_rel_3,evt_rel_4',
    });
  });

  it('RadarWorkspaceView hides QA starter questions when radar has 0 matched items', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/channels') return jsonEnvelope([]);
      if (url.startsWith('/api/v1/radars/rad_zero/workspace')) {
        return jsonEnvelope({
          ...makeWorkspacePayload([]),
          radar: {
            ...makeWorkspacePayload([]).radar,
            radar_id: 'rad_zero',
          },
          total_matched_count: 0,
          unread_count: 0,
        });
      }
      if (url.startsWith('/api/v1/qa/logs')) return jsonEnvelope({ items: [] });
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    seedAuthenticatedUser(pinia);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/radars/:id', component: RadarWorkspaceView },
        { path: '/radars', component: defineComponent({ template: '<div />' }) },
        { path: '/reports', component: defineComponent({ template: '<div />' }) },
        { path: '/notifications', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/radars/rad_zero');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();

    expect(container.textContent).not.toContain('这个专题最近有哪些新变化？');
  });
});
