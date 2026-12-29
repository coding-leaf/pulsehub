// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import ReportCreateDialog from '@/components/reports/ReportCreateDialog.vue';
import type { LibraryGroupsPayload, SavedEventItem } from '@/types/library';
import type { RadarItem } from '@/types/radars';

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_rpt_dlg',
      timestamp: '2026-12-30T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const SAVED_FIXTURE: SavedEventItem[] = [
  {
    saved_id: 'sav_1',
    event_id: 'evt_1',
    cluster_id: 'cls_1',
    folder: '芯片追踪',
    tags: ['半导体'],
    note: null,
    pinned: false,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-22T00:00:00Z',
    event: {
      event_id: 'evt_1',
      cluster_id: 'cls_1',
      title: '晶圆厂扩产计划披露',
      summary_lead: '扩产聚焦先进封装。',
      channel_key: 'ai_tech',
      heat_score: 90,
      source_count: 5,
      source_names: ['财新网'],
      updated_at: '2026-12-22T00:00:00Z',
      summary_status: 'ready',
    },
  },
  {
    saved_id: 'sav_2',
    event_id: 'evt_2',
    cluster_id: 'cls_2',
    folder: '芯片追踪',
    tags: ['封装'],
    note: null,
    pinned: false,
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-22T00:00:00Z',
    event: {
      event_id: 'evt_2',
      cluster_id: 'cls_2',
      title: '封测龙头上调资本开支',
      summary_lead: '订单饱满。',
      channel_key: 'ai_tech',
      heat_score: 82,
      source_count: 4,
      source_names: ['36氪'],
      updated_at: '2026-12-22T00:00:00Z',
      summary_status: 'ready',
    },
  },
  {
    saved_id: 'sav_3',
    event_id: 'evt_3',
    cluster_id: 'cls_3',
    folder: '默认收藏',
    tags: ['宏观'],
    note: null,
    pinned: false,
    created_at: '2026-12-21T00:00:00Z',
    updated_at: '2026-12-21T00:00:00Z',
    event: {
      event_id: 'evt_3',
      cluster_id: 'cls_3',
      title: '央行发布四季度流动性观察报告',
      summary_lead: '流动性合理充裕。',
      channel_key: 'policy_macro',
      heat_score: 78,
      source_count: 3,
      source_names: ['新华社'],
      updated_at: '2026-12-21T00:00:00Z',
      summary_status: 'ready',
    },
  },
];

const GROUPS_FIXTURE: LibraryGroupsPayload = {
  groups: [
    {
      group_id: 'grp_chip',
      suggested_label: '半导体扩产专题',
      shared_keywords: ['芯片', '扩产'],
      avg_similarity: 0.84,
      items: [
        {
          saved_id: 'sav_1',
          event_id: 'evt_1',
          cluster_id: 'cls_1',
          title: '晶圆厂扩产计划披露',
          summary_lead: '扩产聚焦先进封装。',
          channel_key: 'ai_tech',
          folder: '芯片追踪',
          tags: ['半导体'],
          suggested_tags: [],
          source_count: 5,
          heat_score: 90,
          updated_at: '2026-12-22T00:00:00Z',
        },
        {
          saved_id: 'sav_2',
          event_id: 'evt_2',
          cluster_id: 'cls_2',
          title: '封测龙头上调资本开支',
          summary_lead: '订单饱满。',
          channel_key: 'ai_tech',
          folder: '芯片追踪',
          tags: ['封装'],
          suggested_tags: [],
          source_count: 4,
          heat_score: 82,
          updated_at: '2026-12-22T00:00:00Z',
        },
      ],
    },
  ],
  outliers: [
    {
      saved_id: 'sav_3',
      event_id: 'evt_3',
      cluster_id: 'cls_3',
      title: '央行发布四季度流动性观察报告',
      summary_lead: '流动性合理充裕。',
      channel_key: 'policy_macro',
      folder: '默认收藏',
      tags: ['宏观'],
      suggested_tags: [],
      source_count: 3,
      heat_score: 78,
      updated_at: '2026-12-21T00:00:00Z',
    },
  ],
  summary: {
    total_events: 3,
    grouped_events: 2,
    group_count: 1,
    outlier_count: 1,
  },
};

const RADARS_FIXTURE: RadarItem[] = [
  {
    radar_id: 'rad_empty',
    name: '冷门追踪',
    keywords: ['稀土'],
    entities: [],
    exclude_keywords: [],
    semantic_query: '',
    channel_keys: ['policy_macro'],
    min_match_score: 0.5,
    enabled: true,
    unread_count: 0,
    last_matched_at: null,
    sync_status: 'synced',
    origin_cluster_id: null,
    digest_schedule_enabled: false,
    digest_schedule_time: '08:00',
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-20T00:00:00Z',
  },
  {
    radar_id: 'rad_active',
    name: '算力追踪',
    keywords: ['算力'],
    entities: [],
    exclude_keywords: [],
    semantic_query: '',
    channel_keys: ['ai_tech'],
    min_match_score: 0.45,
    enabled: true,
    unread_count: 2,
    last_matched_at: '2026-12-29T00:00:00Z',
    sync_status: 'synced',
    origin_cluster_id: null,
    digest_schedule_enabled: false,
    digest_schedule_time: '08:00',
    created_at: '2026-12-20T00:00:00Z',
    updated_at: '2026-12-29T00:00:00Z',
  },
];

async function flushMicrotasks(): Promise<void> {
  for (let i = 0; i < 30; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
  for (let i = 0; i < 20; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
}

describe('ReportCreateDialog smart source picker & cohesion checks', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountDialog(props: Record<string, unknown> = {}) {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(ReportCreateDialog, {
      open: true,
      ...props,
    });
    app.use(createPinia());
    app.mount(container);
    await flushMicrotasks();
    return document.body;
  }

  beforeEach(() => {
    vi.useFakeTimers();
    setActivePinia(createPinia());
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.useRealTimers();
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
    document.body.innerHTML = '';
    vi.unstubAllGlobals();
  });

  it('supports one-click group selection, shows outlier metadata, and surfaces cohesion warning', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) {
        return jsonResponse([
          { channel_key: 'ai_tech', display_name: 'AI 科技', sort_order: 1, enabled: true },
          { channel_key: 'policy_macro', display_name: '宏观政策', sort_order: 2, enabled: true },
        ]);
      }
      if (url.includes('/api/v1/library/groups')) return jsonResponse(GROUPS_FIXTURE);
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 3, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse(RADARS_FIXTURE);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      if (url.includes('/api/v1/events/cohesion-check')) {
        return jsonResponse({
          cohesion_level: 'partial',
          cohesion_score: 0.42,
          groups: [],
          outlier_event_ids: ['evt_3'],
          skipped_count: 0,
          warning: '所选事件存在跨主题条目，建议按专题拆分生成。',
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog();

    // Group & outlier metadata rendered
    const groupCard = body.querySelector('[data-testid="report-group-grp_chip"]');
    expect(groupCard?.textContent).toContain('半导体扩产专题');
    expect(groupCard?.textContent).toContain('84%');

    const outliers = body.querySelector('[data-testid="report-outliers-section"]');
    expect(outliers?.textContent).toContain('默认收藏');
    expect(outliers?.textContent).toContain('宏观政策');
    expect(outliers?.textContent).toContain('# 宏观');
    expect(outliers?.textContent).toContain('3 家媒体');

    // One-click select group
    const groupToggle = body.querySelector<HTMLButtonElement>(
      '[data-testid="report-group-toggle-grp_chip"]',
    )!;
    groupToggle.click();
    await nextTick();
    expect(groupToggle.textContent?.trim()).toBe('取消本组');

    // Select outlier too -> triggers debounced cohesion check
    const cb3 = body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_3"]')!;
    cb3.checked = true;
    cb3.dispatchEvent(new Event('change'));
    await nextTick();
    await vi.advanceTimersByTimeAsync(300);
    await flushMicrotasks();

    expect(body.querySelector('[data-testid="report-cohesion-warning"]')?.textContent).toContain(
      '所选事件存在跨主题条目，建议按专题拆分生成。',
    );
  });

  it('preserves preselected event IDs beyond first 50 loaded items and submits them', async () => {
    const captured: { submittedBody?: Record<string, unknown> } = {};
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/library/groups')) return jsonResponse(GROUPS_FIXTURE);
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 55, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse([]);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      if (url.includes('/api/v1/events/cohesion-check')) {
        return jsonResponse({
          cohesion_level: 'high',
          cohesion_score: 0.9,
          groups: [],
          outlier_event_ids: [],
          skipped_count: 0,
        });
      }
      if (url.includes('/api/v1/reports/generate')) {
        captured.submittedBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonResponse({ report_id: 'rpt_new', status: 'pending' });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog({ initialEventIds: ['evt_1', 'evt_overflow_99'] });

    const notice = body.querySelector('[data-testid="report-extra-preselected-notice"]');
    expect(notice?.textContent).toContain('已保留 1 条未在前 50 条显示的预选事件');
    expect(notice?.textContent).toContain('evt_overflow_99');

    body.querySelector<HTMLFormElement>('form')?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushMicrotasks();

    expect(captured.submittedBody?.event_ids).toEqual(['evt_1', 'evt_overflow_99']);
  });

  it('auto-selects event_retrospective for single event and respects manual template choice', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/library/groups')) return jsonResponse(GROUPS_FIXTURE);
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 3, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse([]);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog({ initialEventIds: ['evt_1'] });

    const retroBtn = body.querySelector<HTMLButtonElement>(
      '[data-testid="report-template-option-event_retrospective"]',
    )!;
    const weeklyBtn = body.querySelector<HTMLButtonElement>(
      '[data-testid="report-template-option-weekly_brief"]',
    )!;
    expect(retroBtn.getAttribute('aria-pressed')).toBe('true');

    // Manually pick weekly_brief -> subsequent single-event change must not override it
    weeklyBtn.click();
    await nextTick();
    expect(weeklyBtn.getAttribute('aria-pressed')).toBe('true');

    const cb1 = body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_1"]')!;
    cb1.checked = false;
    cb1.dispatchEvent(new Event('change'));
    await nextTick();

    const cb2 = body.querySelector<HTMLInputElement>('[data-testid="report-source-event-evt_2"]')!;
    cb2.checked = true;
    cb2.dispatchEvent(new Event('change'));
    await nextTick();

    expect(weeklyBtn.getAttribute('aria-pressed')).toBe('true');
    expect(retroBtn.getAttribute('aria-pressed')).toBe('false');
  });

  it('guards radar 0-match submissions and fails open when radar workspace fetch errors', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/library/groups')) return jsonResponse(GROUPS_FIXTURE);
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 3, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse(RADARS_FIXTURE);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      if (url.includes('/api/v1/radars/rad_empty/workspace')) {
        return jsonResponse({
          radar: RADARS_FIXTURE[0],
          origin_event: null,
          total_matched_count: 0,
          unread_count: 0,
          activity_7d: [],
          items: [],
          latest_digest: null,
        });
      }
      if (url.includes('/api/v1/radars/rad_active/workspace')) {
        return jsonResponse(null, 500, 50000, 'workspace error');
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog({ initialRadarId: 'rad_empty' });

    const submitBtn = body.querySelector<HTMLButtonElement>(
      '[data-testid="submit-generate-report-btn"]',
    )!;
    expect(body.querySelector('[data-testid="radar-zero-match-warning"]')?.textContent).toContain(
      '当前雷达暂无已放行命中事件',
    );
    expect(submitBtn.disabled).toBe(true);

    // Switch to rad_active whose workspace preview fails -> must fail open (enabled!)
    const activeRadio = body.querySelector<HTMLInputElement>('input[value="rad_active"]')!;
    activeRadio.checked = true;
    activeRadio.dispatchEvent(new Event('change'));
    await flushMicrotasks();

    expect(body.querySelector('[data-testid="radar-zero-match-warning"]')).toBeNull();
    expect(submitBtn.disabled).toBe(false);
  });

  it('displays 30+ when radar workspace returns 30 matched items', async () => {
    const thirtyItems = Array.from({ length: 30 }, (_, idx) => ({
      delivery_id: `del_${idx}`,
      event_id: `evt_r_${idx}`,
      title: `雷达事件 ${idx}`,
      channel_key: 'ai_tech',
      summary_lead: '摘要',
      source_names: ['财新网'],
      cover_image_url: null,
      match_score: 0.8,
      matched_terms: ['算力'],
      matched_at: '2026-12-29T09:00:00Z',
      is_new: false,
      alert_type: 'new_match',
      alert_reason: null,
    }));

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/library/groups')) return jsonResponse(GROUPS_FIXTURE);
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 3, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse(RADARS_FIXTURE);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      if (url.includes('/api/v1/radars/rad_active/workspace')) {
        return jsonResponse({
          radar: RADARS_FIXTURE[1],
          origin_event: null,
          total_matched_count: 42,
          unread_count: 0,
          activity_7d: [],
          items: thirtyItems,
          latest_digest: null,
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog({ initialRadarId: 'rad_active' });
    expect(body.querySelector('[data-testid="radar-match-preview"]')?.textContent?.trim()).toBe(
      '近期已放行命中 30+ 起事件',
    );
  });

  it('gracefully falls back to flat saved list with full metadata when library groups API fails', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) {
        return jsonResponse([
          { channel_key: 'ai_tech', display_name: 'AI 科技', sort_order: 1, enabled: true },
        ]);
      }
      if (url.includes('/api/v1/library/groups')) {
        return jsonResponse(null, 500, 50000, 'groups failed');
      }
      if (url.startsWith('/api/v1/library?')) {
        return jsonResponse({ items: SAVED_FIXTURE, total: 3, folders: [], all_tags: [] });
      }
      if (url === '/api/v1/radars') return jsonResponse([]);
      if (url.includes('/api/v1/reports/templates')) return jsonResponse({ items: [] });
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const body = await mountDialog();

    const fallback = body.querySelector('[data-testid="report-flat-fallback-list"]');
    expect(fallback).not.toBeNull();
    expect(fallback?.textContent).toContain('晶圆厂扩产计划披露');
    expect(fallback?.textContent).toContain('芯片追踪');
    expect(fallback?.textContent).toContain('AI 科技');
    expect(fallback?.textContent).toContain('# 半导体');
    expect(fallback?.textContent).toContain('5 家媒体');
  });
});
