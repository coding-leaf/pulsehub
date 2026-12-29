// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter, type Router } from 'vue-router';
import LibraryView from '@/views/LibraryView.vue';
import { useAuthStore } from '@/stores/auth';
import type { SavedEventItem } from '@/types/library';

const ITEMS_FIXTURE: SavedEventItem[] = [
  {
    saved_id: 'sav_001',
    event_id: 'evt_1',
    cluster_id: 'cls_1',
    folder: '芯片追踪',
    tags: ['半导体', '供给'],
    note: '重点关注三季度产能爬坡',
    pinned: true,
    created_at: '2026-12-20T08:00:00Z',
    updated_at: '2026-12-22T08:00:00Z',
    event: {
      event_id: 'evt_1',
      cluster_id: 'cls_1',
      title: '晶圆厂披露先进制程扩产计划',
      summary_lead: '资本开支向先进封装倾斜。',
      channel_key: 'ai_tech',
      heat_score: 91,
      source_count: 5,
      source_names: ['财新网', '36氪'],
      updated_at: '2026-12-22T07:00:00Z',
      summary_status: 'ready',
    },
  },
  {
    saved_id: 'sav_002',
    event_id: 'evt_2',
    cluster_id: 'cls_2',
    folder: '默认收藏',
    tags: ['宏观'],
    note: null,
    pinned: false,
    created_at: '2026-12-21T08:00:00Z',
    updated_at: '2026-12-21T09:00:00Z',
    event: {
      event_id: 'evt_2',
      cluster_id: 'cls_2',
      title: '央行发布四季度流动性观察报告',
      summary_lead: '保持流动性合理充裕。',
      channel_key: 'policy_macro',
      heat_score: 79,
      source_count: 4,
      source_names: ['新华社'],
      updated_at: '2026-12-21T08:30:00Z',
      summary_status: 'ready',
    },
  },
];

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_lib_test',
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

describe('LibraryView', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  let router: Router | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountView(): Promise<HTMLDivElement> {
    const pinia = createPinia();
    setActivePinia(pinia);
    const authStore = useAuthStore();
    authStore.token = 'tok_lib';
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

    router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/library', component: LibraryView },
        { path: '/reports', component: defineComponent({ template: '<div>reports</div>' }) },
        { path: '/events/:id', component: defineComponent({ template: '<div>event</div>' }) },
        { path: '/login', component: defineComponent({ template: '<div>login</div>' }) },
        { path: '/', component: defineComponent({ template: '<div>home</div>' }) },
      ],
    });
    await router.push('/library');
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(defineComponent({ template: '<RouterView />' }));
    app.use(pinia);
    app.use(router);
    app.mount(container);
    return container;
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

  it('renders empty state when library has no saved items', async () => {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.includes('/api/v1/library')) {
        return jsonResponse({ items: [], total: 0, folders: [], all_tags: [] });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountView();
    await flushPromises();

    expect(el.querySelector('[data-testid="library-empty-state"]')?.textContent).toContain(
      '情报库还是空的',
    );
    expect(el.querySelector<HTMLButtonElement>('[data-testid="export-library-btn"]')?.disabled).toBe(
      true,
    );
  });

  it('filters by folder, edits note via modal, and triggers multi-select Markdown export', async () => {
    let items = [...ITEMS_FIXTURE];
    const captured: { exportBody?: Record<string, unknown>; patchBody?: Record<string, unknown> } =
      {};

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();

      if (url.includes('/api/v1/channels')) return jsonResponse([]);

      if (url.startsWith('/api/v1/library/suggestions')) {
        return jsonResponse({
          event_id: 'evt_1',
          suggested_folder: '半导体跟踪',
          suggested_folder_reason: '与你已收藏的半导体事件高度相关',
          suggested_tags: ['晶圆', '半导体'],
        });
      }

      if (url.startsWith('/api/v1/library') && !url.includes('/items/') && !url.includes('export.md')) {
        const parsed = new URL(url, 'http://localhost');
        const folder = parsed.searchParams.get('folder');
        const filtered = folder ? items.filter((i) => i.folder === folder) : items;
        return jsonResponse({
          items: filtered,
          total: filtered.length,
          folders: [
            { name: '芯片追踪', count: 1 },
            { name: '默认收藏', count: 1 },
          ],
          all_tags: ['半导体', '供给', '宏观'],
        });
      }

      if (url.endsWith('/api/v1/library/items/sav_001') && method === 'PATCH') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        captured.patchBody = body;
        items = items.map((i) =>
          i.saved_id === 'sav_001'
            ? {
                ...i,
                folder: String(body.folder ?? i.folder),
                note: String(body.note ?? i.note ?? ''),
                tags: Array.isArray(body.tags) ? (body.tags as string[]) : i.tags,
                pinned: Boolean(body.pinned),
              }
            : i,
        );
        return jsonResponse(items.find((i) => i.saved_id === 'sav_001'));
      }

      if (url.endsWith('/api/v1/library/export.md') && method === 'POST') {
        captured.exportBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return new Response('# 专题情报简报\n\n仅供参考，不构成投资建议。', {
          status: 200,
          headers: { 'Content-Type': 'text/markdown; charset=utf-8' },
        });
      }

      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const el = await mountView();
    await flushPromises();

    // 1. Honest default export label & full-library anthology export omits title/folder
    expect(el.querySelector('[data-testid="export-library-btn"]')?.textContent?.trim()).toBe(
      '导出情报汇编 (.md)',
    );
    el.querySelector<HTMLButtonElement>('[data-testid="export-library-btn"]')?.click();
    await flushPromises();
    expect(captured.exportBody).toBeDefined();
    expect('title' in (captured.exportBody ?? {})).toBe(false);
    expect(captured.exportBody?.folder).toBeUndefined();
    expect(captured.exportBody?.saved_ids).toBeUndefined();
    expect(el.textContent).toContain('已导出「个人情报库汇编」');

    // 2. Folder filter -> export label becomes 导出专题简报 (.md)
    el.querySelector<HTMLButtonElement>('[data-testid="folder-pill-芯片追踪"]')?.click();
    await flushPromises();
    expect(el.querySelector('[data-testid="export-library-btn"]')?.textContent?.trim()).toBe(
      '导出专题简报 (.md)',
    );
    expect(el.querySelector('[data-testid="library-item-sav_001"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="library-item-sav_002"]')).toBeNull();

    // 3. Edit note via modal & verify suggestions banner/chips work
    el.querySelector<HTMLButtonElement>('[data-testid="edit-item-sav_001"]')?.click();
    await flushPromises();
    const suggestedFolderBtn = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="apply-suggested-folder-btn"]',
    );
    expect(suggestedFolderBtn?.textContent).toContain('半导体跟踪');
    suggestedFolderBtn?.click();
    await nextTick();
    expect(document.body.querySelector<HTMLInputElement>('#library-edit-folder')?.value).toBe(
      '半导体跟踪',
    );
    // Already-added tag '半导体' should not be suggested again
    expect(document.body.querySelector('[data-testid="suggested-tag-半导体"]')).toBeNull();
    const suggestedTagBtn = document.body.querySelector<HTMLButtonElement>(
      '[data-testid="suggested-tag-晶圆"]',
    );
    expect(suggestedTagBtn).not.toBeNull();
    suggestedTagBtn?.click();
    await nextTick();

    const noteTextarea = document.body.querySelector<HTMLTextAreaElement>('#library-edit-note')!;
    noteTextarea.value = '更新后的研判备注';
    noteTextarea.dispatchEvent(new Event('input'));
    document.body.querySelector<HTMLButtonElement>('[data-testid="library-edit-submit"]')?.click();
    await flushPromises();

    expect(captured.patchBody?.note).toBe('更新后的研判备注');
    expect(captured.patchBody?.folder).toBe('半导体跟踪');
    expect(captured.patchBody?.tags).toEqual(['半导体', '供给', '晶圆']);

    // Item moved out of 芯片追踪 filter; switch back to 全部 to confirm updated note renders
    expect(el.querySelector('[data-testid="library-item-sav_001"]')).toBeNull();
    el.querySelector<HTMLButtonElement>('[data-testid="folder-pill-all"]')?.click();
    await flushPromises();
    expect(el.querySelector('[data-testid="library-item-note"]')?.textContent?.trim()).toBe(
      '更新后的研判备注',
    );

    // 4. Multi-select export
    const checkbox = el.querySelector<HTMLInputElement>('[data-testid="select-item-sav_001"]')!;
    checkbox.checked = true;
    checkbox.dispatchEvent(new Event('change'));
    await nextTick();

    expect(el.querySelector('[data-testid="library-batch-bar"]')?.textContent).toContain(
      '已选择 1 条情报',
    );
    el.querySelector<HTMLButtonElement>('[data-testid="export-library-btn"]')?.click();
    await flushPromises();

    expect(captured.exportBody?.saved_ids).toEqual(['sav_001']);
    expect(el.textContent).toContain('已导出所选 1 条情报简报');
  });

  it('navigates to /reports?create=1&eventIds=... from batch bar and disables when >12 selected', async () => {
    const manyItems: SavedEventItem[] = Array.from({ length: 13 }, (_, idx) => ({
      ...ITEMS_FIXTURE[0]!,
      saved_id: `sav_${idx + 1}`,
      event_id: `evt_${idx + 1}`,
      event: {
        ...ITEMS_FIXTURE[0]!.event,
        event_id: `evt_${idx + 1}`,
        title: `事件 ${idx + 1}`,
      },
    }));

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.startsWith('/api/v1/library')) {
        return jsonResponse({
          items: manyItems,
          total: manyItems.length,
          folders: [{ name: '芯片追踪', count: manyItems.length }],
          all_tags: [],
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountView();
    await flushPromises();

    // Select 2 items -> enabled and navigates with comma-separated eventIds
    for (const id of ['sav_1', 'sav_2']) {
      const cb = el.querySelector<HTMLInputElement>(`[data-testid="select-item-${id}"]`)!;
      cb.checked = true;
      cb.dispatchEvent(new Event('change'));
    }
    await nextTick();

    const genBtn = el.querySelector<HTMLButtonElement>('[data-testid="library-generate-report-btn"]')!;
    expect(genBtn.disabled).toBe(false);
    expect(genBtn.textContent).toContain('生成专题研报');

    // Select 11 more (total 13 > 12) -> disabled with limit hint
    for (let idx = 3; idx <= 13; idx += 1) {
      const cb = el.querySelector<HTMLInputElement>(`[data-testid="select-item-sav_${idx}"]`)!;
      cb.checked = true;
      cb.dispatchEvent(new Event('change'));
    }
    await nextTick();
    expect(genBtn.disabled).toBe(true);
    expect(genBtn.title).toContain('12');
    expect(el.querySelector('[data-testid="library-batch-bar"]')?.textContent).toContain(
      '单份研报最多选择 12 起事件',
    );

    // Unselect back to 2 and click navigate
    for (let idx = 3; idx <= 13; idx += 1) {
      const cb = el.querySelector<HTMLInputElement>(`[data-testid="select-item-sav_${idx}"]`)!;
      cb.checked = false;
      cb.dispatchEvent(new Event('change'));
    }
    await nextTick();
    expect(genBtn.disabled).toBe(false);

    genBtn.click();
    await flushPromises();
    expect(router?.currentRoute.value.path).toBe('/reports');
    expect(router?.currentRoute.value.query).toEqual({
      create: '1',
      eventIds: 'evt_1,evt_2',
    });
  });

  it('toggles Library AI Q&A panel and updates scopeId when switching folders', async () => {
    const historyUrls: string[] = [];

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/api/v1/channels')) return jsonResponse([]);
      if (url.startsWith('/api/v1/library')) {
        const parsed = new URL(url, 'http://localhost');
        const folder = parsed.searchParams.get('folder');
        const filtered = folder ? ITEMS_FIXTURE.filter((i) => i.folder === folder) : ITEMS_FIXTURE;
        return jsonResponse({
          items: filtered,
          total: filtered.length,
          folders: [
            { name: '芯片追踪', count: 1 },
            { name: '默认收藏', count: 1 },
          ],
          all_tags: [],
        });
      }
      if (url.startsWith('/api/v1/qa/history')) {
        historyUrls.push(url);
        return jsonResponse({ items: [] });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountView();
    await flushPromises();

    // Closed by default
    expect(el.querySelector('[data-testid="library-qa-panel"]')).toBeNull();

    // Open Q&A panel -> scopeId='all'
    el.querySelector<HTMLButtonElement>('[data-testid="library-qa-toggle-btn"]')?.click();
    await flushPromises();

    const panel = el.querySelector('[data-testid="library-qa-panel"]');
    expect(panel).not.toBeNull();
    expect(panel?.textContent).toContain('范围：全部收藏');
    expect(panel?.textContent).not.toContain('共性进展');
    expect(panel?.textContent).toContain('帮我梳理收藏夹里有哪些主要主题？');
    expect(historyUrls.some((u) => u.includes('scope_type=library') && u.includes('scope_id=all'))).toBe(true);

    // Switch folder -> scopeId='芯片追踪'
    el.querySelector<HTMLButtonElement>('[data-testid="folder-pill-芯片追踪"]')?.click();
    await flushPromises();

    expect(panel?.textContent).toContain('范围：文件夹「芯片追踪」');
    expect(panel?.textContent).toContain('共性进展');
    const lastHistoryUrl = historyUrls[historyUrls.length - 1] ?? '';
    const parsedHistory = new URL(lastHistoryUrl, 'http://localhost');
    expect(parsedHistory.searchParams.get('scope_type')).toBe('library');
    expect(parsedHistory.searchParams.get('scope_id')).toBe('芯片追踪');
  });

  it('switches to 关联聚组 view, renders groups and outliers, and lazily loads related events for outliers', async () => {
    const requestedUrls: string[] = [];

    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      requestedUrls.push(url);
      if (url.includes('/api/v1/channels')) {
        return jsonResponse([
          { key: 'ai_tech', label: 'AI 科技', sort_order: 1, enabled: true },
          { key: 'policy_macro', label: '宏观政策', sort_order: 2, enabled: true },
        ]);
      }
      if (url.startsWith('/api/v1/library/groups')) {
        return jsonResponse({
          groups: [
            {
              group_id: 'grp_1',
              suggested_label: '晶圆扩产与封装',
              shared_keywords: ['半导体', '扩产'],
              avg_similarity: 0.82,
              items: [
                {
                  saved_id: 'sav_001',
                  event_id: 'evt_1',
                  cluster_id: 'cls_1',
                  title: '晶圆厂披露先进制程扩产计划',
                  summary_lead: '资本开支向先进封装倾斜。',
                  channel_key: 'ai_tech',
                  folder: '芯片追踪',
                  tags: ['半导体'],
                  suggested_tags: ['半导体', '先进封装'],
                  source_count: 5,
                  heat_score: 91,
                  updated_at: '2026-12-22T07:00:00Z',
                },
                {
                  saved_id: 'sav_003',
                  event_id: 'evt_3',
                  cluster_id: 'cls_3',
                  title: '封装测试龙头上调产能预期',
                  summary_lead: '订单能见度延伸至下半年。',
                  channel_key: 'ai_tech',
                  folder: '芯片追踪',
                  tags: [],
                  suggested_tags: ['封装'],
                  source_count: 3,
                  heat_score: 76,
                  updated_at: '2026-12-22T06:00:00Z',
                },
              ],
            },
          ],
          outliers: [
            {
              saved_id: 'sav_002',
              event_id: 'evt_2',
              cluster_id: 'cls_2',
              title: '央行发布四季度流动性观察报告',
              summary_lead: '保持流动性合理充裕。',
              channel_key: 'policy_macro',
              folder: '默认收藏',
              tags: ['宏观'],
              suggested_tags: ['货币政策'],
              source_count: 4,
              heat_score: 79,
              updated_at: '2026-12-21T08:30:00Z',
            },
          ],
          summary: {
            total_events: 3,
            grouped_events: 2,
            group_count: 1,
            outlier_count: 1,
          },
        });
      }
      if (url.startsWith('/api/v1/events/evt_2/related')) {
        return jsonResponse({
          items: [
            {
              event_id: 'evt_rel_1',
              cluster_id: 'cls_rel_1',
              title: '公开市场操作规模创阶段新高',
              summary_lead: '呵护跨年流动性平稳。',
              channel_key: 'policy_macro',
              heat_score: 74,
              source_count: 4,
              updated_at: '2026-12-22T05:00:00Z',
              similarity_score: 0.78,
              relation_reason: '同属流动性政策议题',
            },
          ],
        });
      }
      if (url.startsWith('/api/v1/library')) {
        return jsonResponse({
          items: ITEMS_FIXTURE,
          total: ITEMS_FIXTURE.length,
          folders: [
            { name: '芯片追踪', count: 1 },
            { name: '默认收藏', count: 1 },
          ],
          all_tags: ['半导体', '宏观'],
        });
      }
      throw new Error(`Unexpected fetch: ${url}`);
    });

    const el = await mountView();
    await flushPromises();

    // Batch hint appears when >=2 items selected in list view
    const cb1 = el.querySelector<HTMLInputElement>('[data-testid="select-item-sav_001"]')!;
    const cb2 = el.querySelector<HTMLInputElement>('[data-testid="select-item-sav_002"]')!;
    cb1.checked = true;
    cb1.dispatchEvent(new Event('change'));
    cb2.checked = true;
    cb2.dispatchEvent(new Event('change'));
    await nextTick();
    expect(el.querySelector('[data-testid="library-batch-cohesion-hint"]')?.textContent).toContain(
      '关联聚组',
    );

    // Switch to 关联聚组 view
    el.querySelector<HTMLButtonElement>('[data-testid="library-view-groups"]')?.click();
    await flushPromises();

    const groupCard = el.querySelector('[data-testid="library-topic-group-grp_1"]');
    expect(groupCard).not.toBeNull();
    expect(groupCard?.textContent).toContain('晶圆扩产与封装');
    expect(groupCard?.textContent).toContain('半导体');
    expect(groupCard?.textContent).toContain('扩产');
    expect(groupCard?.textContent).toContain('82%');

    const outliersSection = el.querySelector('[data-testid="library-outliers-section"]');
    expect(outliersSection?.textContent).toContain('暂无明显共性');
    expect(outliersSection?.textContent).toContain('央行发布四季度流动性观察报告');

    // Lazily fetch related events on outlier
    el.querySelector<HTMLButtonElement>('[data-testid="outlier-related-btn-evt_2"]')?.click();
    await flushPromises();

    expect(requestedUrls.some((u) => u.includes('/api/v1/events/evt_2/related'))).toBe(true);
    const relPanel = el.querySelector('[data-testid="outlier-related-panel-evt_2"]');
    expect(relPanel?.textContent).toContain('公开市场操作规模创阶段新高');
    expect(relPanel?.textContent).toContain('78%');
    expect(relPanel?.textContent).toContain('同属流动性政策议题');
  });
});
