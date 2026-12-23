// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import RadarsView from '@/views/RadarsView.vue';
import { useAuthStore } from '@/stores/auth';
import type { RadarItem, RadarPreviewPayload, RadarTemplate } from '@/types/radars';

const TEMPLATES_FIXTURE: RadarTemplate[] = [
  {
    template_id: 'tpl_chips',
    name: '半导体与芯片产业链',
    description: '追踪光刻机、先进制程、存储芯片与供应链动向',
    category: '科技产业',
    semantic_query: '关注半导体设备、晶圆代工与芯片出口管制动态',
    keywords: ['先进制程', '光刻机'],
    entities: ['台积电', 'ASML'],
    channel_keys: ['ai_tech'],
    min_match_score: 0.62,
    digest_schedule_enabled: true,
    digest_schedule_time: '08:00',
  },
];

const RADARS_FIXTURE: RadarItem[] = [
  {
    radar_id: 'rdr_1',
    name: '大模型动态',
    semantic_query: '追踪国内外头部模型发布与价格变化',
    keywords: ['开源模型'],
    entities: ['DeepSeek'],
    channel_keys: ['ai_tech'],
    notification_channel_ids: ['nch_1', 'nch_2'],
    min_match_score: 0.62,
    enabled: true,
    sync_status: 'synced',
    digest_schedule_enabled: true,
    digest_schedule_time: '08:30',
    report_schedule_enabled: true,
    report_schedule_frequency: 'weekly_monday',
    report_schedule_time: '09:00',
    unread_count: 2,
    total_matched_count: 5,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-22T00:00:00Z',
  },
  {
    radar_id: 'rdr_2',
    name: '新能源车跟踪',
    semantic_query: '追踪智能驾驶与电池降本进展',
    keywords: ['智驾'],
    entities: ['比亚迪'],
    channel_keys: [],
    notification_channel_ids: [],
    min_match_score: 0.72,
    enabled: true,
    sync_status: 'lexical_only',
    digest_schedule_enabled: false,
    unread_count: 0,
    total_matched_count: 1,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-21T00:00:00Z',
  },
];

const PREVIEW_FIXTURE: RadarPreviewPayload = {
  evaluated_event_count: 50,
  matched_count: 1,
  effective_terms: ['台积电', 'ASML', '先进制程', '光刻机'],
  ignored_terms: [],
  warnings: [],
  matches: [
    {
      event_id: 'evt_201',
      cluster_id: 'cls_201',
      title: '台积电披露新一代先进制程量产进度',
      summary_lead: '产能利用率稳步提升。',
      channel_key: 'ai_tech',
      heat_score: 88,
      updated_at: '2026-12-22T10:00:00Z',
      match_score: 0.82,
      lexical_score: 0.82,
      semantic_score: null,
      matched_terms: ['台积电', '先进制程'],
      match_reason: '命中关注对象 台积电 及关键词 先进制程',
    },
  ],
};

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_radars_view',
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

describe('RadarsView', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  let router: Router | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountView(
    initialPath = '/radars',
    options?: { radarLimit?: number; radarCount?: number },
  ): Promise<{ el: HTMLDivElement; router: Router }> {
    const pinia = createPinia();
    setActivePinia(pinia);
    const authStore = useAuthStore();
    authStore.token = 'tok_test';
    authStore.user = {
      user_id: 'u1',
      email: 'dev@pulsehub.cn',
      display_name: 'Dev',
      role: 'user',
      plan_tier: 'beta_free',
      preferred_channels: ['ai_tech'],
      email_verified: true,
      created_at: '2026-01-01T00:00:00Z',
    };
    if (options?.radarLimit !== undefined) {
      authStore.radarLimit = options.radarLimit;
    }
    if (options?.radarCount !== undefined) {
      authStore.radarCount = options.radarCount;
    }

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/radars', name: 'radars', component: RadarsView },
        { path: '/radars/:id', name: 'radar-workspace', component: defineComponent({ template: '<div />' }) },
        { path: '/notifications', name: 'notifications', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push(initialPath);
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(RadarsView);
    app.use(pinia);
    app.use(router);
    app.mount(container);
    return { el: container, router };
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
    router = null;
    container?.remove();
    vi.unstubAllGlobals();
  });

  it('renders starter template cards in empty state and opens pre-filled drawer with preview', async () => {
    let previewTriggered = false;
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/radars') return jsonResponse([]);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/preview')) {
        previewTriggered = true;
        return jsonResponse(PREVIEW_FIXTURE);
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const { el } = await mountView();
    await flushPromises();

    const grid = el.querySelector('[data-testid="empty-template-grid"]');
    expect(grid).not.toBeNull();
    expect(grid?.textContent).toContain('半导体与芯片产业链');
    expect(grid?.textContent).toContain('光刻机');

    el.querySelector<HTMLButtonElement>('[data-testid="empty-template-tpl_chips"]')?.click();
    await flushPromises();

    expect(previewTriggered).toBe(true);
    expect(document.body.querySelector<HTMLInputElement>('#radar-drawer-name')?.value).toBe(
      '半导体与芯片产业链',
    );
    expect(document.body.querySelector('[data-testid="preview-match-list"]')?.textContent).toContain(
      '台积电披露新一代先进制程量产进度',
    );
  });

  it('renders sync status, digest schedule, and channel summary badges on radar cards', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/radars') return jsonResponse(RADARS_FIXTURE);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse([]);
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const { el } = await mountView();
    await flushPromises();

    expect(el.querySelector('[data-testid="radar-sync-badge-rdr_1"]')?.textContent?.trim()).toBe(
      '向量+词面',
    );
    expect(
      el.querySelector('[data-testid="radar-schedule-badge-rdr_1"]')?.textContent?.trim(),
    ).toBe('每日 08:30 简报');
    expect(
      el.querySelector('[data-testid="radar-report-schedule-badge-rdr_1"]')?.textContent?.trim(),
    ).toBe('每周一 09:00 自动研报');
    expect(el.querySelector('[data-testid="radar-channel-summary-rdr_1"]')?.textContent).toContain(
      '指定 2 个渠道',
    );

    expect(el.querySelector('[data-testid="radar-sync-badge-rdr_2"]')?.textContent?.trim()).toBe(
      '仅关键词',
    );
    expect(el.querySelector('[data-testid="radar-schedule-badge-rdr_2"]')).toBeNull();
    expect(el.querySelector('[data-testid="radar-report-schedule-badge-rdr_2"]')).toBeNull();
    expect(el.querySelector('[data-testid="radar-channel-summary-rdr_2"]')?.textContent).toContain(
      '全部外部渠道',
    );
  });

  it('auto-opens create drawer with initialTopic when entering with ?topic=人工智能 and clears query', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/radars') return jsonResponse([]);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/preview')) return jsonResponse(PREVIEW_FIXTURE);
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const mounted = await mountView('/radars?topic=人工智能');
    await flushPromises();

    expect(mounted.router.currentRoute.value.query.topic).toBeUndefined();
    const drawerDialog = document.body.querySelector('[role="dialog"]');
    expect(drawerDialog).not.toBeNull();
    expect(document.body.querySelector<HTMLInputElement>('#radar-drawer-name')?.value).toBe(
      '人工智能',
    );
  });

  it('shows feedback error instead of opening drawer when ?topic= is passed at radar limit', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url === '/api/v1/radars') return jsonResponse(RADARS_FIXTURE);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse([]);
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const mounted = await mountView('/radars?topic=人工智能', {
      radarCount: 2,
      radarLimit: 2,
    });
    await flushPromises();

    expect(mounted.router.currentRoute.value.query.topic).toBeUndefined();
    expect(document.body.querySelector('[role="dialog"]')).toBeNull();
    expect(mounted.el.textContent).toContain('已达到当前套餐雷达数量上限');
  });
});
