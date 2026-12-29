// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, h, nextTick, type App } from 'vue';
import RadarRuleDrawer from '@/components/radars/RadarRuleDrawer.vue';
import type { SourceDirectoryPayload } from '@/types/discovery';
import type { NotificationChannelItem } from '@/types/notifications';
import type { RadarItem, RadarPreviewPayload, RadarTemplate } from '@/types/radars';

const SOURCES_FIXTURE: SourceDirectoryPayload = {
  items: [
    {
      source_id: 'src_caixin',
      name: '财新网',
      channel_key: 'business_industry',
      region: 'domestic',
      connector_type: 'rss',
      status: 'healthy',
      last_fetched_at: '2026-12-23T00:00:00Z',
      recent_event_count_7d: 18,
    },
    {
      source_id: 'src_reuters',
      name: 'Reuters',
      channel_key: 'global_pulse',
      region: 'overseas',
      connector_type: 'rss',
      status: 'healthy',
      last_fetched_at: '2026-12-23T00:00:00Z',
      recent_event_count_7d: 12,
    },
    {
      source_id: 'src_tabloid',
      name: '示例自媒体',
      channel_key: 'ai_tech',
      region: 'domestic',
      connector_type: 'rss',
      status: 'healthy',
      last_fetched_at: '2026-12-23T00:00:00Z',
      recent_event_count_7d: 5,
    },
  ],
  total: 3,
};

const TEMPLATES_FIXTURE: RadarTemplate[] = [
  {
    template_id: 'tpl_ai_models',
    name: 'AI 大模型与算力前沿',
    description: '追踪头部模型发布、开源动态与 GPU 算力变化',
    category: 'AI 科技',
    semantic_query: '关注大模型发布、开源权重与算力基础设施动态',
    keywords: ['开源模型', '算力', '美国'],
    entities: ['DeepSeek', '英伟达'],
    channel_keys: ['ai_tech'],
    min_match_score: 0.62,
    digest_schedule_enabled: true,
    digest_schedule_time: '08:30',
  },
];

const CHANNELS_FIXTURE: NotificationChannelItem[] = [
  {
    channel_config_id: 'nch_in_app',
    channel_type: 'in_app',
    label: '站内消息',
    target_masked: 'inbox',
    enabled: true,
    verified: true,
    created_at: '2026-12-01T00:00:00Z',
  },
  {
    channel_config_id: 'nch_feishu_1',
    channel_type: 'feishu',
    label: '研发群飞书',
    target_masked: 'https://open.feishu.cn/***',
    enabled: true,
    verified: true,
    created_at: '2026-12-02T00:00:00Z',
  },
  {
    channel_config_id: 'nch_email_2',
    channel_type: 'email',
    label: '工作邮箱',
    target_masked: 'a***@example.com',
    enabled: true,
    verified: true,
    created_at: '2026-12-03T00:00:00Z',
  },
];

const PREVIEW_FIXTURE: RadarPreviewPayload = {
  evaluated_event_count: 86,
  matched_count: 2,
  effective_terms: ['DeepSeek', '英伟达', '开源模型', '算力'],
  ignored_terms: [
    {
      term: '美国',
      reason: 'stopword',
      message: '过于宽泛的停用词，已自动忽略',
    },
  ],
  warnings: [],
  matches: [
    {
      event_id: 'evt_101',
      cluster_id: 'cls_101',
      title: 'DeepSeek 发布新一代开源推理模型',
      summary_lead: '模型推理成本显著降低。',
      channel_key: 'ai_tech',
      heat_score: 92,
      updated_at: '2026-12-22T12:00:00Z',
      match_score: 0.88,
      lexical_score: 0.88,
      semantic_score: null,
      matched_terms: ['DeepSeek', '开源模型'],
      match_reason: '命中关注对象 DeepSeek 及关键词 开源模型',
    },
    {
      event_id: 'evt_102',
      cluster_id: 'cls_102',
      title: '英伟达扩大新一代数据中心算力供给',
      summary_lead: '供应链交付周期缩短。',
      channel_key: 'ai_tech',
      heat_score: 80,
      updated_at: '2026-12-21T08:00:00Z',
      match_score: 0.78,
      lexical_score: 0.78,
      semantic_score: null,
      matched_terms: ['英伟达', '算力'],
      match_reason: '命中关注对象 英伟达 及关键词 算力',
    },
  ],
};

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_radar_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const RouterLinkStub = defineComponent({
  name: 'RouterLink',
  props: { to: { type: [String, Object], required: true } },
  setup(props, { slots }) {
    return () =>
      h('a', { href: typeof props.to === 'string' ? props.to : '#' }, slots.default?.());
  },
});

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('RadarRuleDrawer', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  function mountDrawer(props: Record<string, unknown> = {}) {
    const savedEvents: Array<{ radar: RadarItem; isNew: boolean }> = [];
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp({
      render: () =>
        h(RadarRuleDrawer, {
          open: true,
          idPrefix: 'test-radar',
          onSaved: (payload: { radar: RadarItem; isNew: boolean }) => savedEvents.push(payload),
          ...props,
        }),
    });
    app.use(createPinia());
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    return { el: container, savedEvents };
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

  it('enforces empty-rule validation guard until a rule signal is provided', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const { el } = mountDrawer();
    await flushPromises();
    expect(el.querySelector('[role="dialog"]')).toBeNull();

    expect(document.body.querySelector('[data-testid="empty-rule-warning"]')).not.toBeNull();
    const saveBtn = document.body.querySelector<HTMLButtonElement>('[data-testid="save-radar-btn"]')!;
    expect(saveBtn.disabled).toBe(true);
    const previewBtn = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="run-radar-preview-btn"]',
    )!;
    expect(previewBtn.disabled).toBe(true);

    // Fill semantic query -> guard clears
    const semantic = document.body.querySelector<HTMLTextAreaElement>('#test-radar-semantic')!;
    semantic.value = '关注国产大飞机适航进展';
    semantic.dispatchEvent(new Event('input'));
    await nextTick();

    expect(document.body.querySelector('[data-testid="empty-rule-warning"]')).toBeNull();
    expect(saveBtn.disabled).toBe(false);
    expect(previewBtn.disabled).toBe(false);
  });

  it('auto-fills from template, triggers live preview, renders ignored_terms and matches', async () => {
    const captured: { preview?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url.includes('/api/v1/radars/preview')) {
        captured.preview = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse(PREVIEW_FIXTURE);
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    mountDrawer();
    await flushPromises();

    // Click starter template chip
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="drawer-template-tpl_ai_models"]')
      ?.click();
    await flushPromises();

    expect(document.body.querySelector<HTMLInputElement>('#test-radar-name')?.value).toBe(
      'AI 大模型与算力前沿',
    );
    expect(captured.preview).toBeDefined();
    expect(captured.preview?.entities).toEqual(['DeepSeek', '英伟达']);
    expect(captured.preview?.keywords).toEqual(['开源模型', '算力', '美国']);
    expect(captured.preview?.hours).toBe(168);

    expect(
      document.body.querySelector('[data-testid="preview-summary-counts"]')?.textContent,
    ).toContain('评估 86 起 · 命中 2 起');
    const ignoredPill =
      document.body.querySelector('[data-testid="ignored-term-pill"]')?.textContent ?? '';
    expect(ignoredPill).toContain('美国');
    expect(ignoredPill).toContain('过于宽泛的停用词');

    const matchListText =
      document.body.querySelector('[data-testid="preview-match-list"]')?.textContent ?? '';
    expect(matchListText).toContain('DeepSeek 发布新一代开源推理模型');
    expect(matchListText).toContain('88%');
    expect(matchListText).toContain('命中关注对象 DeepSeek');
  });

  it('saves notification_channel_ids and digest schedule fields in snake_case', async () => {
    const captured: { posted?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url.includes('/api/v1/radars/preview')) return jsonResponse(PREVIEW_FIXTURE);
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.posted = body;
        return jsonResponse({
          radar_id: 'rdr_new',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          channel_keys: body.channel_keys,
          notification_channel_ids: body.notification_channel_ids,
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          digest_schedule_enabled: body.digest_schedule_enabled,
          digest_schedule_time: body.digest_schedule_time,
          created_at: '2026-12-23T00:00:00Z',
          updated_at: '2026-12-23T00:00:00Z',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { savedEvents } = mountDrawer({ initialTemplate: TEMPLATES_FIXTURE[0] });
    await flushPromises();

    // Select specific external channel (in_app should not be rendered as external option)
    expect(document.body.querySelector('[data-testid="notify-channel-nch_in_app"]')).toBeNull();
    const feishuCheckbox = document.body.querySelector<HTMLInputElement>(
      '[data-testid="notify-channel-nch_feishu_1"]',
    )!;
    feishuCheckbox.checked = true;
    feishuCheckbox.dispatchEvent(new Event('change'));

    // Set digest schedule time to 09:15
    const timeInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="digest-schedule-time"]',
    )!;
    timeInput.value = '09:15';
    timeInput.dispatchEvent(new Event('input'));
    await nextTick();

    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.posted).toBeDefined();
    expect(captured.posted?.notification_channel_ids).toEqual(['nch_feishu_1']);
    expect(captured.posted?.digest_schedule_enabled).toBe(true);
    expect(captured.posted?.digest_schedule_time).toBe('09:15');
    expect(savedEvents).toHaveLength(1);
    expect(savedEvents[0]?.isNew).toBe(true);
  });

  it('prefills name, keyword chip, and semantic query from initialTopic in create mode', async () => {
    const captured: { posted?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.posted = body;
        return jsonResponse({
          radar_id: 'rdr_topic',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          channel_keys: body.channel_keys,
          notification_channel_ids: body.notification_channel_ids,
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          digest_schedule_enabled: false,
          digest_schedule_time: '08:00',
          created_at: '2026-12-23T00:00:00Z',
          updated_at: '2026-12-23T00:00:00Z',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    mountDrawer({ initialTopic: '  人工智能  ' });
    await flushPromises();

    expect(document.body.querySelector<HTMLInputElement>('#test-radar-name')?.value).toBe('人工智能');
    expect(document.body.querySelector<HTMLTextAreaElement>('#test-radar-semantic')?.value).toBe(
      '持续追踪「人工智能」相关的最新进展与多源报道',
    );
    expect(document.body.querySelector('[data-testid="empty-rule-warning"]')).toBeNull();
    expect(document.body.textContent).toContain('# 人工智能');

    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.posted?.name).toBe('人工智能');
    expect(captured.posted?.keywords).toEqual(['人工智能']);
    expect(captured.posted?.semantic_query).toBe('持续追踪「人工智能」相关的最新进展与多源报道');
  });

  it('prefills initialChannelKeys alongside initialTopic in create mode', async () => {
    const captured: { posted?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.posted = body;
        return jsonResponse({
          radar_id: 'rdr_topic_ch',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          channel_keys: body.channel_keys,
          notification_channel_ids: body.notification_channel_ids,
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          digest_schedule_enabled: false,
          digest_schedule_time: '08:00',
          created_at: '2026-12-23T00:00:00Z',
          updated_at: '2026-12-23T00:00:00Z',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { savedEvents } = mountDrawer({
      initialTopic: '具身智能',
      initialChannelKeys: ['ai_tech'],
    });
    await flushPromises();

    expect(document.body.querySelector<HTMLInputElement>('#test-radar-name')?.value).toBe('具身智能');
    expect(document.body.textContent).toContain('# 具身智能');

    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.posted?.name).toBe('具身智能');
    expect(captured.posted?.keywords).toEqual(['具身智能']);
    expect(captured.posted?.channel_keys).toEqual(['ai_tech']);
    expect(savedEvents).toHaveLength(1);
    expect(savedEvents[0]?.radar.radar_id).toBe('rdr_topic_ch');
  });

  it('sends exclude_keywords, include_sources, and exclude_sources in both preview and save payloads', async () => {
    const captured: { preview?: Record<string, unknown>; posted?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url.includes('/api/v1/radars/preview')) {
        captured.preview = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse(PREVIEW_FIXTURE);
      }
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.posted = body;
        return jsonResponse({
          radar_id: 'rdr_noise',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          exclude_keywords: body.exclude_keywords,
          channel_keys: body.channel_keys,
          include_sources: body.include_sources,
          exclude_sources: body.exclude_sources,
          notification_channel_ids: body.notification_channel_ids,
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          digest_schedule_enabled: false,
          digest_schedule_time: '08:00',
          created_at: '2026-12-23T00:00:00Z',
          updated_at: '2026-12-23T00:00:00Z',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    mountDrawer({ initialTopic: '算力' });
    await flushPromises();

    // Add exclude keywords via Enter
    const excludeInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="test-radar-exclude-keyword-input"]',
    )!;
    excludeInput.value = '广告,促销';
    excludeInput.dispatchEvent(new Event('input'));
    excludeInput.dispatchEvent(new KeyboardEvent('keydown', { key: 'Enter', cancelable: true }));
    await nextTick();

    // Select include_sources: src_caixin, and exclude_sources: src_tabloid
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="test-radar-include-source-src_caixin"]')
      ?.click();
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="test-radar-exclude-source-src_tabloid"]')
      ?.click();
    await nextTick();

    // Verify mutual exclusion when moving src_tabloid to include_sources
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="test-radar-include-source-src_tabloid"]')
      ?.click();
    await nextTick();
    expect(
      document.body
        .querySelector('[data-testid="test-radar-exclude-source-src_tabloid"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('false');
    // Move src_tabloid back to exclude_sources for payload verification
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="test-radar-exclude-source-src_tabloid"]')
      ?.click();
    await nextTick();

    // Run preview
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="run-radar-preview-btn"]')
      ?.click();
    await flushPromises();

    expect(captured.preview?.exclude_keywords).toEqual(['广告', '促销']);
    expect(captured.preview?.include_sources).toEqual(['src_caixin']);
    expect(captured.preview?.exclude_sources).toEqual(['src_tabloid']);

    // Save
    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.posted?.exclude_keywords).toEqual(['广告', '促销']);
    expect(captured.posted?.include_sources).toEqual(['src_caixin']);
    expect(captured.posted?.exclude_sources).toEqual(['src_tabloid']);
  });

  it('saves scheduled AI report fields including custom template and external notify option', async () => {
    const captured: { posted?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/radars/templates')) return jsonResponse({ items: TEMPLATES_FIXTURE });
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url === '/api/v1/reports/templates') {
        return jsonResponse({
          items: [
            {
              template_id: 'tpl_rpt_custom',
              name: '周度竞品跟踪',
              description: '自定义竞品骨架',
              sections: ['核心动作', '影响评估'],
              tone_guide: '克制',
              default_focus_note: '聚焦价格变动',
              created_at: '2026-12-24T00:00:00Z',
              updated_at: '2026-12-24T00:00:00Z',
            },
          ],
        });
      }
      if (url === '/api/v1/radars' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.posted = body;
        return jsonResponse({
          radar_id: 'rdr_sched',
          name: body.name,
          semantic_query: body.semantic_query,
          keywords: body.keywords,
          entities: body.entities,
          channel_keys: body.channel_keys,
          notification_channel_ids: body.notification_channel_ids,
          min_match_score: body.min_match_score,
          enabled: true,
          sync_status: 'synced',
          report_schedule_enabled: body.report_schedule_enabled,
          report_schedule_frequency: body.report_schedule_frequency,
          report_schedule_time: body.report_schedule_time,
          report_schedule_template_type: body.report_schedule_template_type,
          report_schedule_custom_template_id: body.report_schedule_custom_template_id,
          report_schedule_writing_style: body.report_schedule_writing_style,
          report_schedule_length_tier: body.report_schedule_length_tier,
          report_schedule_custom_style_note: body.report_schedule_custom_style_note,
          report_schedule_notify_external: body.report_schedule_notify_external,
          created_at: '2026-12-24T00:00:00Z',
          updated_at: '2026-12-24T00:00:00Z',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    mountDrawer({ initialTopic: '大模型' });
    await flushPromises();

    // Toggle scheduled AI report on
    const toggle = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-schedule-toggle"]',
    )!;
    toggle.checked = true;
    toggle.dispatchEvent(new Event('change'));
    await nextTick();

    // Change frequency to daily, time to 10:30, template to custom:tpl_rpt_custom, notify external on
    const freqSelect = document.body.querySelector<HTMLSelectElement>(
      '[data-testid="report-schedule-frequency"]',
    )!;
    freqSelect.value = 'daily';
    freqSelect.dispatchEvent(new Event('change'));

    const timeInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-schedule-time"]',
    )!;
    timeInput.value = '10:30';
    timeInput.dispatchEvent(new Event('input'));

    const tplSelect = document.body.querySelector<HTMLSelectElement>(
      '[data-testid="report-schedule-template"]',
    )!;
    tplSelect.value = 'custom:tpl_rpt_custom';
    tplSelect.dispatchEvent(new Event('change'));

    document.body
      .querySelector<HTMLButtonElement>('[data-testid="report-schedule-writing-style-newsletter"]')
      ?.click();
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="report-schedule-length-tier-concise"]')
      ?.click();

    const styleNoteInput = document.body.querySelector<HTMLTextAreaElement>(
      '[data-testid="report-schedule-custom-style-note"]',
    )!;
    styleNoteInput.value = '  面向产品团队，直给要点  ';
    styleNoteInput.dispatchEvent(new Event('input'));

    const notifyCheckbox = document.body.querySelector<HTMLInputElement>(
      '[data-testid="report-schedule-notify-external"]',
    )!;
    notifyCheckbox.checked = true;
    notifyCheckbox.dispatchEvent(new Event('change'));
    await nextTick();

    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.posted?.report_schedule_enabled).toBe(true);
    expect(captured.posted?.report_schedule_frequency).toBe('daily');
    expect(captured.posted?.report_schedule_time).toBe('10:30');
    expect(captured.posted?.report_schedule_template_type).toBe('custom');
    expect(captured.posted?.report_schedule_custom_template_id).toBe('tpl_rpt_custom');
    expect(captured.posted?.report_schedule_writing_style).toBe('newsletter');
    expect(captured.posted?.report_schedule_length_tier).toBe('concise');
    expect(captured.posted?.report_schedule_custom_style_note).toBe('面向产品团队，直给要点');
    expect(captured.posted?.report_schedule_notify_external).toBe(true);
  });

  it('loads and preserves existing scheduled report personalization when editing a radar', async () => {
    const captured: { patched?: Record<string, unknown> } = {};
    const existingRadar: RadarItem = {
      radar_id: 'rdr_edit_1',
      name: '芯片动态追踪',
      semantic_query: '关注先进制程与晶圆厂动态',
      keywords: ['芯片'],
      entities: [],
      channel_keys: [],
      min_match_score: 0.62,
      enabled: true,
      report_schedule_enabled: true,
      report_schedule_frequency: 'weekly_monday',
      report_schedule_time: '08:30',
      report_schedule_template_type: 'weekly_brief',
      report_schedule_custom_template_id: null,
      report_schedule_writing_style: 'plain',
      report_schedule_length_tier: 'deep',
      report_schedule_custom_style_note: '多做行业术语解释',
      report_schedule_notify_external: false,
      created_at: '2026-12-20T00:00:00Z',
      updated_at: '2026-12-20T00:00:00Z',
    };

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/api/v1/notification-channels')) return jsonResponse(CHANNELS_FIXTURE);
      if (url.includes('/api/v1/sources/directory')) return jsonResponse(SOURCES_FIXTURE);
      if (url === '/api/v1/reports/templates') return jsonResponse({ items: [] });
      if (url === '/api/v1/radars/rdr_edit_1' && method === 'PATCH') {
        captured.patched = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse({ ...existingRadar, ...captured.patched });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    mountDrawer({ radar: existingRadar });
    await flushPromises();

    expect(
      document.body
        .querySelector('[data-testid="report-schedule-writing-style-plain"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(
      document.body
        .querySelector('[data-testid="report-schedule-length-tier-deep"]')
        ?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(
      document.body.querySelector<HTMLTextAreaElement>(
        '[data-testid="report-schedule-custom-style-note"]',
      )?.value,
    ).toBe('多做行业术语解释');

    document.body
      .querySelector<HTMLFormElement>('form')
      ?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(captured.patched?.report_schedule_writing_style).toBe('plain');
    expect(captured.patched?.report_schedule_length_tier).toBe('deep');
    expect(captured.patched?.report_schedule_custom_style_note).toBe('多做行业术语解释');
  });
});
