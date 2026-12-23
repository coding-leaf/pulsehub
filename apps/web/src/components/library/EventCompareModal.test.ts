// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import EventCompareModal from '@/components/library/EventCompareModal.vue';
import type { EventComparePayload } from '@/types/qa';

const COMPARE_FIXTURE: EventComparePayload = {
  status: 'ok',
  safety_status: 'passed',
  title: '两地算力基础设施政策对比',
  executive_summary: '两者均聚焦绿色数据中心建设，但在补贴方式与落地节奏上各有侧重。',
  common_threads: ['均强调降低 PUE 指标', '均鼓励国产芯片适配'],
  key_differences: [
    {
      dimension: '资金支持路径',
      summary: '甲地采用设备补贴，乙地采用电价优惠。',
      cite_ids: ['C1-S1'],
    },
  ],
  event_matrix: [
    {
      event_id: 'evt_1',
      title: '甲地发布算力券实施细则',
      channel_key: 'policy_macro',
      heat_score: 88,
      core_takeaway: '按年发放定向算力补贴。',
    },
    {
      event_id: 'evt_2',
      title: '乙地出台数据中心能耗管理意见',
      channel_key: 'ai_tech',
      heat_score: 79,
      core_takeaway: '引入阶梯电价与绿电比例考核。',
    },
  ],
  citations: [
    {
      cite_id: 'C1-S1',
      article_id: 'art_1',
      url: 'https://example.com/1',
      source_name: '新华社',
      title: '两地算力政策报道',
      verbatim_quote: '明确设备补贴与电价优惠机制。',
      event_id: 'evt_1',
    },
  ],
  model: 'deepseek-chat',
};

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_cmp',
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

describe('EventCompareModal', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountModal() {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ template: '<div />' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div />' }) },
      ],
    });
    await router.push('/');
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(EventCompareModal, {
      open: true,
      eventIds: ['evt_1', 'evt_2'],
      eventTitles: ['甲地发布算力券实施细则', '乙地出台数据中心能耗管理意见'],
    });
    app.use(createPinia());
    app.use(router);
    app.mount(container);
    return container;
  }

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

  it('calls /api/v1/qa/compare and renders summary, differences, and matrix', async () => {
    const captured: { body?: Record<string, unknown> } = {};
    fetchMock.mockImplementationOnce(async (_url, init) => {
      captured.body = JSON.parse(String(init?.body)) as Record<string, unknown>;
      return jsonResponse(COMPARE_FIXTURE);
    });

    const el = await mountModal();
    await nextTick();
    expect(el.querySelector('[role="dialog"]')).toBeNull();

    const focusInput = document.body.querySelector<HTMLInputElement>('#event-compare-focus')!;
    focusInput.value = '补贴机制差异';
    focusInput.dispatchEvent(new Event('input'));
    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.body).toEqual({
      event_ids: ['evt_1', 'evt_2'],
      focus: '补贴机制差异',
    });
    expect(
      document.body.querySelector('[data-testid="compare-executive-summary"]')?.textContent,
    ).toContain('两者均聚焦绿色数据中心建设');
    expect(document.body.querySelector('[data-testid="compare-differences"]')?.textContent).toContain(
      '资金支持路径',
    );
    expect(
      document.body.querySelector('[data-testid="compare-matrix-table"]')?.textContent,
    ).toContain('甲地发布算力券实施细则');
  });

  it('renders error banner when comparison API fails', async () => {
    fetchMock.mockResolvedValueOnce(jsonResponse(null, 503, 50301, '对比服务繁忙'));

    await mountModal();
    await nextTick();
    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(document.body.querySelector('[data-testid="event-compare-error"]')?.textContent).toContain(
      'AI 对比服务当前繁忙，请稍后再试。',
    );
  });
});
