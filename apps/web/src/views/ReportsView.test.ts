// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import ReportCreateDialog from '@/components/reports/ReportCreateDialog.vue';
import ReportsView from '@/views/ReportsView.vue';
import type { ReportDetailResponse, ReportSummaryItem } from '@/types/reports';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_rpt_view',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

function makeSummary(overrides: Partial<ReportSummaryItem> = {}): ReportSummaryItem {
  return {
    report_id: 'rpt_1',
    title: '半导体产业周报',
    template_type: 'weekly_brief',
    source_mode: 'events',
    source_radar_id: null,
    source_event_count: 3,
    executive_summary: '摘要内容',
    model: 'deepseek-chat',
    total_tokens: 1200,
    cost_usd: 0.01,
    cost_cny: 0.07,
    active_share_count: 0,
    created_at: '2026-12-23T09:00:00Z',
    updated_at: '2026-12-23T09:00:00Z',
    ...overrides,
  };
}

function makeDetail(overrides: Partial<ReportDetailResponse> = {}): ReportDetailResponse {
  return {
    report_id: 'rpt_1',
    title: '半导体产业周报',
    template_type: 'weekly_brief',
    source_mode: 'events',
    source_radar_id: null,
    source_event_ids: ['evt_1', 'evt_2', 'evt_3'],
    focus_note: null,
    executive_summary: '核心摘要内容',
    sections: [],
    key_takeaways: [],
    citations: [],
    user_notes: null,
    model: 'deepseek-chat',
    prompt_tokens: 800,
    completion_tokens: 400,
    total_tokens: 1200,
    cost_usd: 0.01,
    cost_cny: 0.07,
    redacted_event_count: 0,
    redacted_notice: null,
    created_at: '2026-12-23T09:00:00Z',
    updated_at: '2026-12-23T09:00:00Z',
    ...overrides,
  };
}

async function flushMicrotasks(): Promise<void> {
  for (let i = 0; i < 16; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
  for (let i = 0; i < 8; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
}

describe('ReportsView async lifecycle', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  let router: Router | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountReports(initialPath = '/reports'): Promise<HTMLDivElement> {
    const pinia = createPinia();
    setActivePinia(pinia);
    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/reports', name: 'reports', component: ReportsView },
        { path: '/events/:id', component: defineComponent({ template: '<div>event</div>' }) },
      ],
    });
    await router.push(initialPath);
    await router.isReady();

    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    await flushMicrotasks();
    return container;
  }

  beforeEach(() => {
    vi.useFakeTimers();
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
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('renders status pills for queued/generating/failed and treats missing status as completed', async () => {
    const queuedItem = makeSummary({ report_id: 'rpt_q', title: '排队研报', status: 'queued', executive_summary: '' });
    const genItem = makeSummary({ report_id: 'rpt_g', title: '撰写研报', status: 'generating', executive_summary: '' });
    const failedItem = makeSummary({
      report_id: 'rpt_f',
      title: '失败研报',
      status: 'failed',
      executive_summary: '',
      error_message: '研报内容较长导致结构解析未完成，请减少所选事件后点击重试。',
    });
    const legacyItem = makeSummary({ report_id: 'rpt_legacy', title: '历史研报' });

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [queuedItem, genItem, failedItem, legacyItem], page: 1, size: 20, total: 4 });
      }
      if (url === '/api/v1/reports/rpt_q') {
        return jsonEnvelope(makeDetail({ ...queuedItem, status: 'queued', executive_summary: '' }));
      }
      if (url === '/api/v1/reports/rpt_f') {
        return jsonEnvelope(
          makeDetail({
            ...failedItem,
            status: 'failed',
            executive_summary: '',
            error_message: failedItem.error_message,
          }),
        );
      }
      if (url === '/api/v1/reports/rpt_legacy') {
        return jsonEnvelope(makeDetail({ ...legacyItem }));
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountReports();

    expect(el.querySelector('[data-testid="report-item-rpt_q"]')?.textContent).toContain('排队中');
    expect(el.querySelector('[data-testid="report-item-rpt_g"]')?.textContent).toContain('AI 撰写中…');
    expect(el.querySelector('[data-testid="report-item-rpt_f"]')?.textContent).toContain('生成失败');
    expect(el.querySelector('[data-testid="report-item-rpt_legacy"] [data-testid="report-list-status"]')).toBeNull();
    expect(el.querySelector('[data-testid="report-item-rpt_legacy"]')?.textContent).toContain('¥0.07');

    // Queued reader hides completed actions
    expect(el.querySelector('[data-testid="report-progress-card"]')?.textContent).toContain(
      '后台正在生成专题研报，您可以自由切换页面，完成后将通过站内消息通知您',
    );
    expect(el.querySelector('[data-testid="export-report-md-btn"]')).toBeNull();
    expect(el.querySelector('[data-testid="open-share-dialog-btn"]')).toBeNull();

    // Switch to failed report
    el.querySelector<HTMLButtonElement>('[data-testid="report-item-rpt_f"]')?.click();
    await flushMicrotasks();
    const errorCard = el.querySelector('[data-testid="report-error-card"]');
    expect(errorCard?.textContent).toContain('研报内容较长导致结构解析未完成');
    expect(errorCard?.textContent).toContain('本次失败未消耗您的每日额度');
    expect(el.querySelector('[data-testid="retry-report-btn"]')?.textContent).toContain('重新生成');
    expect(el.querySelector('[data-testid="delete-report-btn"]')?.textContent).toContain('删除');
    expect(el.querySelector('[data-testid="export-report-md-btn"]')).toBeNull();

    // Switch to legacy completed report (no status field)
    el.querySelector<HTMLButtonElement>('[data-testid="report-item-rpt_legacy"]')?.click();
    await flushMicrotasks();
    expect(el.querySelector('[data-testid="export-report-md-btn"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="open-share-dialog-btn"]')).not.toBeNull();
  });

  it('polls queued -> generating -> completed and stops polling once complete', async () => {
    let phase: 'queued' | 'generating' | 'completed' = 'queued';
    let listCalls = 0;

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        listCalls += 1;
        return jsonEnvelope({
          items: [makeSummary({ report_id: 'rpt_live', status: phase })],
          page: 1,
          size: 20,
          total: 1,
        });
      }
      if (url === '/api/v1/reports/rpt_live') {
        return jsonEnvelope(
          makeDetail({
            report_id: 'rpt_live',
            status: phase,
            title: phase === 'completed' ? '已完成研报' : '生成中研报',
          }),
        );
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountReports();
    expect(listCalls).toBe(1);
    expect(el.querySelector('[data-testid="report-progress-card"]')).not.toBeNull();

    phase = 'generating';
    await vi.advanceTimersByTimeAsync(3000);
    await flushMicrotasks();
    expect(listCalls).toBe(2);
    expect(el.querySelector('[data-testid="report-status-pill"]')?.textContent).toContain('AI 撰写中…');

    phase = 'completed';
    await vi.advanceTimersByTimeAsync(3000);
    await flushMicrotasks();
    expect(listCalls).toBe(3);
    expect(el.querySelector('[data-testid="report-progress-card"]')).toBeNull();
    expect(el.querySelector('[data-testid="export-report-md-btn"]')).not.toBeNull();
    expect(el.textContent).toContain('已完成研报');

    // Polling must stop automatically after completion
    await vi.advanceTimersByTimeAsync(15000);
    await flushMicrotasks();
    expect(listCalls).toBe(3);
  });

  it('caps polling at 60 attempts and cleans up timer on unmount', async () => {
    let listCalls = 0;
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        listCalls += 1;
        return jsonEnvelope({
          items: [makeSummary({ report_id: 'rpt_stuck', status: 'generating' })],
          page: 1,
          size: 20,
          total: 1,
        });
      }
      if (url === '/api/v1/reports/rpt_stuck') {
        return jsonEnvelope(makeDetail({ report_id: 'rpt_stuck', status: 'generating' }));
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    await mountReports();
    expect(listCalls).toBe(1);

    // Advance past 60 poll intervals
    await vi.advanceTimersByTimeAsync(3000 * 65);
    await flushMicrotasks();
    // 1 initial load + 60 bounded polls = 61
    expect(listCalls).toBe(61);

    // Unmount cleanup check on a fresh mount
    function unmountCurrent(): void {
      if (app) {
        app.unmount();
        app = null;
      }
    }
    unmountCurrent();
    listCalls = 0;
    await mountReports();
    expect(listCalls).toBe(1);
    unmountCurrent();
    await vi.advanceTimersByTimeAsync(12000);
    await flushMicrotasks();
    expect(listCalls).toBe(1);
  });

  it('retries a failed report, transitions to queued, and restarts polling', async () => {
    let status: 'failed' | 'queued' = 'failed';
    let retryCalled = 0;
    let listCalls = 0;

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.startsWith('/api/v1/reports?')) {
        listCalls += 1;
        return jsonEnvelope({
          items: [makeSummary({ report_id: 'rpt_retry', status, error_message: status === 'failed' ? '解析未完成' : null })],
          page: 1,
          size: 20,
          total: 1,
        });
      }
      if (url === '/api/v1/reports/rpt_retry' && method === 'GET') {
        return jsonEnvelope(
          makeDetail({
            report_id: 'rpt_retry',
            status,
            error_message: status === 'failed' ? '解析未完成' : null,
          }),
        );
      }
      if (url === '/api/v1/reports/rpt_retry/retry' && method === 'POST') {
        retryCalled += 1;
        status = 'queued';
        return jsonEnvelope(makeDetail({ report_id: 'rpt_retry', status: 'queued' }), 202);
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const el = await mountReports();
    const retryBtn = el.querySelector<HTMLButtonElement>('[data-testid="retry-report-btn"]')!;
    retryBtn.click();
    await flushMicrotasks();

    expect(retryCalled).toBe(1);
    expect(el.querySelector('[data-testid="report-progress-card"]')).not.toBeNull();

    const beforeTick = listCalls;
    await vi.advanceTimersByTimeAsync(3000);
    await flushMicrotasks();
    expect(listCalls).toBeGreaterThan(beforeTick);
  });

  it('shows 提交中… in ReportCreateDialog and immediately emits created on HTTP 202', async () => {
    let resolveGenerate: ((resp: Response) => void) | undefined;
    const onCreated = vi.fn();

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url === '/api/v1/channels') {
        return jsonEnvelope({ items: [{ key: 'ai_tech', label: 'AI 科技' }] });
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '模型发布', channel_key: 'ai_tech', source_count: 5 },
            },
          ],
          total: 1,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') {
        return jsonEnvelope([]);
      }
      if (url === '/api/v1/reports/generate' && init?.method === 'POST') {
        return new Promise<Response>((resolve) => {
          resolveGenerate = resolve;
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);

    const Wrapper = defineComponent({
      components: { ReportCreateDialog },
      data() {
        return { open: false };
      },
      mounted() {
        this.open = true;
      },
      methods: {
        handleCreated(report: ReportDetailResponse) {
          onCreated(report);
          this.open = false;
        },
      },
      template: '<ReportCreateDialog :open="open" @close="open = false" @created="handleCreated" />',
    });

    app = createApp(Wrapper);
    app.use(pinia);
    app.mount(container);
    await flushMicrotasks();
    await flushMicrotasks();

    const checkbox = document.body.querySelector<HTMLInputElement>('input[type="checkbox"]')!;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event('change'));
    await nextTick();

    const form = document.body.querySelector('form')!;
    form.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushMicrotasks();

    const submitBtn = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="submit-generate-report-btn"]',
    );
    expect(submitBtn?.textContent?.trim()).toBe('提交中…');

    expect(resolveGenerate).toBeDefined();
    resolveGenerate!(jsonEnvelope(makeDetail({ report_id: 'rpt_new', status: 'queued' }), 202));
    await flushMicrotasks();

    expect(onCreated).toHaveBeenCalledTimes(1);
    expect(onCreated.mock.calls[0]?.[0]?.status).toBe('queued');
  });

  it('opens ReportCreateDialog preselected from /reports?create=1&eventIds=... and cleans URL query', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [], page: 1, size: 20, total: 0 });
      }
      if (url === '/api/v1/channels') {
        return jsonEnvelope([{ key: 'ai_tech', label: 'AI 科技' }]);
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '事件一', channel_key: 'ai_tech', source_count: 5 },
            },
            {
              saved_id: 'sav_2',
              event_id: 'evt_2',
              event: { title: '事件二', channel_key: 'ai_tech', source_count: 3 },
            },
            {
              saved_id: 'sav_3',
              event_id: 'evt_3',
              event: { title: '事件三', channel_key: 'ai_tech', source_count: 2 },
            },
          ],
          total: 3,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') {
        return jsonEnvelope([]);
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    await mountReports('/reports?create=1&eventIds=evt_1,evt_missing,evt_2,evt_1');
    // Vue Router 4 replace() settles asynchronously across >30 microtasks.
    await flushMicrotasks();

    // URL query cleaned so refresh won't re-open dialog
    expect(router?.currentRoute.value.query.create).toBeUndefined();
    expect(router?.currentRoute.value.query.eventIds).toBeUndefined();

    // Dialog opened with matching saved events preselected (duplicates deduped, missing ignored)
    const cb1 = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-source-event-evt_1"]',
    );
    const cb2 = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-source-event-evt_2"]',
    );
    const cb3 = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-source-event-evt_3"]',
    );
    expect(cb1?.checked).toBe(true);
    expect(cb2?.checked).toBe(true);
    expect(cb3?.checked).toBe(false);
    expect(document.body.textContent).toContain('已选 2 / 12');

    // Close dialog and manually reopen -> selection cleared
    const closeBtn = Array.from(document.body.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === '取消',
    );
    closeBtn?.click();
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="open-create-report-btn"]')?.click();
    await flushMicrotasks();
    expect(
      document.body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_1"]')
        ?.checked,
    ).toBe(false);
    expect(document.body.textContent).toContain('已选 0 / 12');
  });

  it('displays custom template_name and scheduled trigger badge, and opens template manager', async () => {
    const scheduledCustomItem = makeSummary({
      report_id: 'rpt_sched',
      title: '自动化周度简报',
      template_type: 'custom',
      custom_template_id: 'tpl_custom_1',
      template_name: '季度战略模板',
      trigger_type: 'scheduled',
    });

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [scheduledCustomItem], page: 1, size: 20, total: 1 });
      }
      if (url === '/api/v1/reports/rpt_sched') {
        return jsonEnvelope(
          makeDetail({
            ...scheduledCustomItem,
            template_type: 'custom',
            custom_template_id: 'tpl_custom_1',
            template_name: '季度战略模板',
            trigger_type: 'scheduled',
          }),
        );
      }
      if (url === '/api/v1/reports/templates') {
        return jsonEnvelope({ items: [] });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountReports();

    const listCard = el.querySelector('[data-testid="report-item-rpt_sched"]');
    expect(listCard?.textContent).toContain('季度战略模板');
    expect(listCard?.querySelector('[data-testid="report-list-trigger-badge"]')?.textContent).toContain(
      '定时生成',
    );
    expect(el.textContent).toContain('季度战略模板');
    expect(el.querySelector('[data-testid="report-trigger-badge"]')?.textContent).toContain('定时生成');

    // Open template manager dialog from header button
    el.querySelector<HTMLButtonElement>('[data-testid="open-template-manager-btn"]')?.click();
    await flushMicrotasks();
    expect(document.body.querySelector('[data-testid="template-manager-dialog"]')).not.toBeNull();
  });

  it('sends template_type=custom and custom_template_id from ReportCreateDialog with default focus placeholder', async () => {
    let capturedPayload: Record<string, unknown> | undefined;
    const onCreated = vi.fn();

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url === '/api/v1/channels') {
        return jsonEnvelope({ items: [{ key: 'ai_tech', label: 'AI 科技' }] });
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '算力新进展', channel_key: 'ai_tech', source_count: 4 },
            },
          ],
          total: 1,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') {
        return jsonEnvelope([]);
      }
      if (url === '/api/v1/reports/templates') {
        return jsonEnvelope({
          items: [
            {
              template_id: 'tpl_strategy',
              name: '产业策略框架',
              description: '含供给与监管章节',
              sections: ['供给变化', '监管节奏'],
              tone_guide: '客观',
              default_focus_note: '重点追踪供应链国产替代进度',
              created_at: '2026-12-24T00:00:00Z',
              updated_at: '2026-12-24T00:00:00Z',
            },
          ],
        });
      }
      if (url === '/api/v1/reports/generate' && init?.method === 'POST') {
        capturedPayload = JSON.parse(String(init.body)) as Record<string, unknown>;
        return jsonEnvelope(
          makeDetail({
            report_id: 'rpt_custom',
            template_type: 'custom',
            custom_template_id: 'tpl_strategy',
            template_name: '产业策略框架',
            status: 'queued',
          }),
          202,
        );
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    app = createApp(
      defineComponent({
        components: { ReportCreateDialog },
        data() {
          return { open: true };
        },
        methods: { onCreated },
        template: '<ReportCreateDialog :open="open" @close="open = false" @created="onCreated" />',
      }),
    );
    app.use(pinia);
    app.mount(container);
    await flushMicrotasks();

    const checkbox = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-source-event-evt_1"]',
    )!;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event('change'));
    await nextTick();

    const customBtn = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="report-custom-template-option-tpl_strategy"]',
    )!;
    customBtn.click();
    await nextTick();

    const focusTextarea = document.body.querySelector<HTMLTextAreaElement>('#report-focus-note')!;
    expect(focusTextarea.placeholder).toBe('重点追踪供应链国产替代进度');

    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushMicrotasks();

    expect(capturedPayload?.template_type).toBe('custom');
    expect(capturedPayload?.custom_template_id).toBe('tpl_strategy');
    expect(onCreated).toHaveBeenCalledTimes(1);
  });

  it('submits personalization fields and enforces 400/200 limits in ReportCreateDialog with clean reopen reset', async () => {
    const capturedPayloads: Array<Record<string, unknown>> = [];

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url === '/api/v1/channels') {
        return jsonEnvelope({ items: [{ key: 'ai_tech', label: 'AI 科技' }] });
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '架构演进', channel_key: 'ai_tech', source_count: 3 },
            },
          ],
          total: 1,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') return jsonEnvelope([]);
      if (url === '/api/v1/reports/templates') return jsonEnvelope({ items: [] });
      if (url === '/api/v1/reports/generate' && init?.method === 'POST') {
        capturedPayloads.push(JSON.parse(String(init.body)) as Record<string, unknown>);
        return jsonEnvelope(makeDetail({ report_id: 'rpt_p', status: 'queued' }), 202);
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const pinia = createPinia();
    setActivePinia(pinia);
    let setOpen: ((val: boolean) => void) | null = null;
    app = createApp(
      defineComponent({
        components: { ReportCreateDialog },
        data() {
          return { open: true };
        },
        mounted() {
          setOpen = (val: boolean) => {
            this.open = val;
          };
        },
        template: '<ReportCreateDialog :open="open" @close="open = false" @created="open = false" />',
      }),
    );
    app.use(pinia);
    app.mount(container);
    await flushMicrotasks();

    const focusInput = document.body.querySelector<HTMLTextAreaElement>('#report-focus-note')!;
    expect(focusInput.getAttribute('maxlength')).toBe('400');
    const customStyleInput = document.body.querySelector<HTMLTextAreaElement>(
      '[data-testid="report-custom-style-note"]',
    )!;
    expect(customStyleInput.getAttribute('maxlength')).toBe('200');

    // Default active states
    expect(
      document.body
        .querySelector('[data-testid="report-writing-style-executive"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(
      document.body
        .querySelector('[data-testid="report-length-tier-standard"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');

    // Select event, fill 320-char focus note, choose analyst + deep + custom style note
    const cb = document.body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_1"]')!;
    cb.checked = true;
    cb.dispatchEvent(new Event('change'));

    const longFocus = '重'.repeat(320);
    focusInput.value = longFocus;
    focusInput.dispatchEvent(new Event('input'));

    document.body
      .querySelector<HTMLButtonElement>('[data-testid="report-writing-style-analyst"]')
      ?.click();
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="report-length-tier-deep"]')
      ?.click();

    customStyleInput.value = '  面向技术负责人，多谈架构取舍与落地成本  ';
    customStyleInput.dispatchEvent(new Event('input'));
    await nextTick();

    expect(document.body.querySelector('[data-testid="report-focus-note-count"]')?.textContent?.trim()).toBe(
      '320 / 400',
    );
    expect(
      document.body.querySelector('[data-testid="report-custom-style-note-count"]')?.textContent?.trim(),
    ).toBe('23 / 200');

    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushMicrotasks();

    expect(capturedPayloads[0]).toMatchObject({
      focus_note: longFocus,
      writing_style: 'analyst',
      length_tier: 'deep',
      custom_style_note: '面向技术负责人，多谈架构取舍与落地成本',
    });

    // Reopen dialog -> personalization state resets cleanly
    setOpen!(true);
    await flushMicrotasks();
    expect(document.body.querySelector<HTMLTextAreaElement>('#report-focus-note')?.value).toBe('');
    expect(
      document.body.querySelector<HTMLTextAreaElement>('[data-testid="report-custom-style-note"]')?.value,
    ).toBe('');
    expect(
      document.body
        .querySelector('[data-testid="report-writing-style-executive"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(
      document.body
        .querySelector('[data-testid="report-length-tier-standard"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');
  });

  it('displays writing style and length tier badges in ReportReaderPane only when present', async () => {
    const styledReport = makeSummary({
      report_id: 'rpt_styled',
      title: '深度研报示例',
      writing_style: 'analyst',
      length_tier: 'deep',
    });
    const plainLegacyReport = makeSummary({
      report_id: 'rpt_plain_legacy',
      title: '旧版研报示例',
      writing_style: null,
      length_tier: null,
    });

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [styledReport, plainLegacyReport], page: 1, size: 20, total: 2 });
      }
      if (url === '/api/v1/reports/rpt_styled') {
        return jsonEnvelope(
          makeDetail({
            ...styledReport,
            writing_style: 'analyst',
            length_tier: 'deep',
          }),
        );
      }
      if (url === '/api/v1/reports/rpt_plain_legacy') {
        return jsonEnvelope(
          makeDetail({
            ...plainLegacyReport,
            writing_style: null,
            length_tier: null,
          }),
        );
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountReports();
    expect(el.querySelector('[data-testid="report-writing-style-badge"]')?.textContent?.trim()).toBe(
      '深度研究版',
    );
    expect(el.querySelector('[data-testid="report-length-tier-badge"]')?.textContent?.trim()).toBe(
      '深度长文',
    );

    el.querySelector<HTMLButtonElement>('[data-testid="report-item-rpt_plain_legacy"]')?.click();
    await flushMicrotasks();
    expect(el.querySelector('[data-testid="report-writing-style-badge"]')).toBeNull();
    expect(el.querySelector('[data-testid="report-length-tier-badge"]')).toBeNull();
  });

  it('opens ReportCreateDialog in radar mode preselected from /reports?create=1&radarId=rad_123 and cleans URL query', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [], page: 1, size: 20, total: 0 });
      }
      if (url === '/api/v1/channels') {
        return jsonEnvelope([{ key: 'ai_tech', label: 'AI 科技' }]);
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '已收藏事件', channel_key: 'ai_tech', source_count: 5 },
            },
          ],
          total: 1,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') {
        return jsonEnvelope([
          {
            radar_id: 'rad_first',
            name: '第一个雷达',
            keywords: ['芯片'],
            semantic_query: '',
          },
          {
            radar_id: 'rad_123',
            name: '目标专题雷达',
            keywords: ['大模型', '推理'],
            semantic_query: '关注推理成本优化',
          },
        ]);
      }
      if (url === '/api/v1/reports/templates') {
        return jsonEnvelope({ items: [] });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    await mountReports('/reports?create=1&radarId=rad_123');
    await flushMicrotasks();

    expect(router?.currentRoute.value.query.create).toBeUndefined();
    expect(router?.currentRoute.value.query.radarId).toBeUndefined();

    const radarTab = document.body.querySelector<HTMLButtonElement>('#report-source-tab-radar');
    expect(radarTab?.getAttribute('aria-selected')).toBe('true');

    const selectedRadio = document.body.querySelector<HTMLInputElement>(
      'input[name="report-radar-id"][value="rad_123"]',
    );
    const otherRadio = document.body.querySelector<HTMLInputElement>(
      'input[name="report-radar-id"][value="rad_first"]',
    );
    expect(selectedRadio?.checked).toBe(true);
    expect(otherRadio?.checked).toBe(false);

    // Close and manually reopen -> resets to events mode without stale radar preselection
    const closeBtn = Array.from(document.body.querySelectorAll('button')).find(
      (btn) => btn.textContent?.trim() === '取消',
    );
    closeBtn?.click();
    await flushMicrotasks();

    container.querySelector<HTMLButtonElement>('[data-testid="open-create-report-btn"]')?.click();
    await flushMicrotasks();

    expect(document.body.querySelector('#report-source-tab-events')?.getAttribute('aria-selected')).toBe(
      'true',
    );
    expect(
      document.body.querySelector<HTMLInputElement>('input[name="report-radar-id"][value="rad_123"]'),
    ).toBeNull();
  });

  it('gives eventIds precedence over radarId when both are provided in query', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.startsWith('/api/v1/reports?')) {
        return jsonEnvelope({ items: [], page: 1, size: 20, total: 0 });
      }
      if (url === '/api/v1/channels') {
        return jsonEnvelope([{ key: 'ai_tech', label: 'AI 科技' }]);
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonEnvelope({
          items: [
            {
              saved_id: 'sav_1',
              event_id: 'evt_1',
              event: { title: '事件一', channel_key: 'ai_tech', source_count: 5 },
            },
          ],
          total: 1,
          page: 1,
          page_size: 50,
        });
      }
      if (url === '/api/v1/radars') {
        return jsonEnvelope([
          { radar_id: 'rad_123', name: '目标专题雷达', keywords: ['AI'], semantic_query: '' },
        ]);
      }
      if (url === '/api/v1/reports/templates') {
        return jsonEnvelope({ items: [] });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    await mountReports('/reports?create=1&eventIds=evt_1&radarId=rad_123');
    await flushMicrotasks();

    expect(document.body.querySelector('#report-source-tab-events')?.getAttribute('aria-selected')).toBe(
      'true',
    );
    expect(
      document.body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_1"]')
        ?.checked,
    ).toBe(true);
  });
});
