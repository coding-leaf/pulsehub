// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, h, nextTick, type App } from 'vue';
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

describe('LibraryView', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  function mountView(): HTMLDivElement {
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

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(LibraryView);
    app.use(pinia);
    app.component('RouterLink', RouterLinkStub);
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

    const el = mountView();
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

    const el = mountView();
    await flushPromises();

    // 1. Folder filter
    el.querySelector<HTMLButtonElement>('[data-testid="folder-pill-芯片追踪"]')?.click();
    await flushPromises();
    expect(el.querySelector('[data-testid="library-item-sav_001"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="library-item-sav_002"]')).toBeNull();

    // 2. Edit note via modal
    el.querySelector<HTMLButtonElement>('[data-testid="edit-item-sav_001"]')?.click();
    await flushPromises();
    const noteTextarea = document.body.querySelector<HTMLTextAreaElement>('#library-edit-note')!;
    noteTextarea.value = '更新后的研判备注';
    noteTextarea.dispatchEvent(new Event('input'));
    document.body.querySelector<HTMLButtonElement>('[data-testid="library-edit-submit"]')?.click();
    await flushPromises();

    expect(captured.patchBody?.note).toBe('更新后的研判备注');
    expect(el.querySelector('[data-testid="library-item-note"]')?.textContent?.trim()).toBe(
      '更新后的研判备注',
    );

    // 3. Multi-select export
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
});
