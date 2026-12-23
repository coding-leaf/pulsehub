// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import NotificationInboxTab from '@/components/notifications/NotificationInboxTab.vue';
import { useAuthStore } from '@/stores/auth';
import type { NotificationItem } from '@/types/notifications';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_notif_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const NOTIFICATIONS_FIXTURE: NotificationItem[] = [
  {
    delivery_id: 'del_ready',
    radar_id: '',
    radar_name: 'AI 专题研报',
    event_id: 'rpt_ready_1',
    event_title: '半导体产业周报',
    event_summary_lead: '本周产业链关键动态已整理完毕。',
    channel_key: '',
    channel_type: 'in_app',
    match_score: 1,
    matched_terms: [],
    alert_type: 'report_ready',
    status: 'sent',
    is_read: false,
    created_at: '2026-12-23T10:00:00Z',
  },
  {
    delivery_id: 'del_failed',
    radar_id: '',
    radar_name: 'AI 专题研报',
    event_id: 'rpt_fail_2',
    event_title: '竞品监测研报（生成中…）',
    event_summary_lead: '研报内容较长导致结构解析未完成，请减少所选事件后点击重试。',
    channel_key: '',
    channel_type: 'in_app',
    match_score: 1,
    matched_terms: [],
    alert_type: 'report_failed',
    status: 'sent',
    is_read: false,
    created_at: '2026-12-23T10:05:00Z',
  },
  {
    delivery_id: 'del_event',
    radar_id: 'rdr_1',
    radar_name: '大模型动态',
    event_id: 'evt_99',
    event_title: '某机构发布新一代开源模型',
    event_summary_lead: '支持更长上下文窗口。',
    channel_key: 'ai_tech',
    channel_type: 'in_app',
    match_score: 0.88,
    matched_terms: ['开源模型'],
    alert_type: 'new_match',
    status: 'sent',
    is_read: true,
    created_at: '2026-12-23T09:00:00Z',
  },
];

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('NotificationInboxTab report notifications', () => {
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

  it('shows 研报就绪 / 研报失败 badges, marks read, and routes report notifications to /reports?reportId=...', async () => {
    const readIds: string[] = [];
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.startsWith('/api/v1/notifications?')) {
        return jsonEnvelope({
          items: NOTIFICATIONS_FIXTURE.map((item) => ({ ...item })),
          total: NOTIFICATIONS_FIXTURE.length,
          page: 1,
          page_size: 15,
          unread_count: 2,
        });
      }
      if (url.endsWith('/read') && init?.method === 'POST') {
        const match = url.match(/\/notifications\/([^/]+)\/read$/);
        if (match) readIds.push(match[1]!);
        return jsonEnvelope({ ok: true });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    const authStore = useAuthStore();
    authStore.setUnreadCount(2);

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/notifications', component: NotificationInboxTab },
        { path: '/reports', component: defineComponent({ template: '<div>reports</div>' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div>event</div>' }) },
      ],
    });
    await router.push('/notifications');
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushPromises();

    const articles = Array.from(container.querySelectorAll('article'));
    expect(articles).toHaveLength(3);

    expect(articles[0]?.textContent).toContain('研报就绪');
    expect(articles[0]?.textContent).not.toContain('匹配度');
    expect(articles[0]?.textContent).toContain('查看研报 →');

    expect(articles[1]?.textContent).toContain('研报失败');
    expect(articles[1]?.textContent).not.toContain('匹配度');
    expect(articles[1]?.textContent).toContain('查看研报 →');

    expect(articles[2]?.textContent).toContain('匹配度 88%');
    expect(articles[2]?.textContent).toContain('查看详情 →');

    // Click report_ready
    articles[0]?.click();
    await flushPromises();
    expect(readIds).toContain('del_ready');
    expect(router.currentRoute.value.fullPath).toBe('/reports?reportId=rpt_ready_1');

    // Navigate back and click report_failed
    await router.push('/notifications');
    await flushPromises();
    container.querySelectorAll('article')[1]?.click();
    await flushPromises();
    expect(readIds).toContain('del_failed');
    expect(router.currentRoute.value.fullPath).toBe('/reports?reportId=rpt_fail_2');

    // Navigate back and click normal event notification
    await router.push('/notifications');
    await flushPromises();
    container.querySelectorAll('article')[2]?.click();
    await flushPromises();
    expect(router.currentRoute.value.fullPath).toBe('/events/evt_99');
  });
});
