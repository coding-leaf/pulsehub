// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, h, nextTick, type App } from 'vue';
import { createMemoryHistory, createRouter } from 'vue-router';
import PublicShareView from '@/views/PublicShareView.vue';
import type { PublicShareResponse } from '@/types/reports';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_pub_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const UNLOCKED_FIXTURE: PublicShareResponse = {
  locked: false,
  passcode_required: true,
  expires_at: '2026-12-30T12:00:00Z',
  shared_at: '2026-12-23T12:00:00Z',
  view_count: 12,
  report: {
    report_id: 'rpt_abc123',
    title: '2026 年底 AI 芯片供应链观察周报',
    template_type: 'weekly_brief',
    executive_summary: '多家晶圆厂披露扩产节奏 [A1-S1]，先进封装需求保持高位。',
    sections: [
      {
        heading: '产能与资本开支',
        content: '海外与本土厂商均调整了年度资本开支计划 [A1-S1]。',
        bullet_points: [
          { text: '先进封装产线利用率维持高位', cite_id: 'A1-S1', event_id: 'evt_1' },
        ],
      },
    ],
    key_takeaways: [
      { text: '建议持续追踪一季度设备交付进展', cite_id: 'A1-S1', event_id: 'evt_1' },
    ],
    citations: [
      {
        cite_id: 'A1-S1',
        article_id: 'art_1',
        event_id: 'evt_1',
        url: 'https://example.com/news/1',
        source_name: '财新网',
        title: '晶圆厂披露四季度扩产指引',
        verbatim_quote: '公司计划将更多资本开支投向先进封装环节。',
      },
    ],
    redacted_event_count: 1,
    redacted_notice: '有 1 起关联事件已按合规要求脱敏，对应引用已移除。',
  },
};

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('PublicShareView', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  async function mountAt(path: string): Promise<HTMLDivElement> {
    const router = createRouter({
      history: createMemoryHistory(),
      routes: [
        { path: '/', component: defineComponent({ render: () => h('div', 'home') }) },
        { path: '/events/:id', component: defineComponent({ render: () => h('div', 'event') }) },
        { path: '/share/:token', name: 'public-share', component: PublicShareView },
      ],
    });
    await router.push(path);
    await router.isReady();

    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(PublicShareView);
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
    container?.remove();
    vi.unstubAllGlobals();
  });

  it('handles passcode lock, shows inline error on wrong passcode, and unlocks report cleanly', async () => {
    const printSpy = vi.spyOn(window, 'print').mockImplementation(() => {});

    fetchMock
      .mockResolvedValueOnce(
        jsonEnvelope({
          locked: true,
          passcode_required: true,
          title: null,
          expires_at: '2026-12-30T12:00:00Z',
          report: null,
        }),
      )
      .mockResolvedValueOnce(jsonEnvelope(null, 400, 40001, '访问口令不正确'))
      .mockResolvedValueOnce(jsonEnvelope(UNLOCKED_FIXTURE));

    const el = await mountAt('/share/token-locked-1');
    await flushPromises();

    // Locked screen shown, no report content leaked
    expect(el.querySelector('[data-testid="public-share-lock-card"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="public-share-report"]')).toBeNull();

    const input = el.querySelector<HTMLInputElement>('#public-share-passcode')!;
    input.value = 'wrong-pass';
    input.dispatchEvent(new Event('input'));
    await nextTick();
    el.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushPromises();

    expect(el.querySelector('[data-testid="public-share-unlock-error"]')?.textContent).toContain(
      '访问口令不正确',
    );

    // Retry with correct passcode
    input.value = 'correct-123';
    input.dispatchEvent(new Event('input'));
    await nextTick();
    el.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushPromises();

    expect(el.querySelector('[data-testid="public-share-report"]')).not.toBeNull();
    expect(el.textContent).toContain('2026 年底 AI 芯片供应链观察周报');
    expect(el.textContent).toContain('行业周报');
    // Raw [A1-S1] machine code must NOT appear in rendered body
    expect(el.textContent).not.toContain('[A1-S1]');
    expect(el.textContent).toContain('[1]');
    // Redaction banner rendered
    expect(el.querySelector('[data-testid="public-share-redacted-banner"]')?.textContent).toContain(
      '已按合规要求脱敏',
    );

    // Print button calls window.print
    el.querySelector<HTMLButtonElement>('[data-testid="public-share-print-btn"]')?.click();
    expect(printSpy).toHaveBeenCalledTimes(1);
    printSpy.mockRestore();
  });

  it('renders PhStateCard on 404 expired/revoked/all-blocked shares', async () => {
    fetchMock.mockResolvedValueOnce(jsonEnvelope(null, 404, 40401, 'Share not found'));

    const el = await mountAt('/share/expired-token');
    await flushPromises();

    const card = el.querySelector('[data-testid="public-share-not-found"]');
    expect(card).not.toBeNull();
    expect(card?.getAttribute('data-variant')).toBe('blocked');
    expect(card?.textContent).toContain('该分享链接已失效或无法访问');
  });

  it('displays custom template_name on public shared reports when provided', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonEnvelope({
        ...UNLOCKED_FIXTURE,
        report: {
          ...UNLOCKED_FIXTURE.report!,
          template_type: 'custom',
          custom_template_id: 'tpl_ext_1',
          template_name: '专属行业策略',
        },
      }),
    );

    const el = await mountAt('/share/custom-tpl-token');
    await flushPromises();

    expect(el.querySelector('[data-testid="public-share-report"]')?.textContent).toContain(
      '专属行业策略',
    );
  });
});
