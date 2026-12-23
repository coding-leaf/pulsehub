// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import ReportShareDialog from '@/components/reports/ReportShareDialog.vue';
import type { CreateReportShareResponse, ReportShareItem } from '@/types/reports';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_shr_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const EXISTING_SHARE: ReportShareItem = {
  share_id: 'shr_existing',
  report_id: 'rpt_1',
  token_prefix: 'ab12cd34',
  passcode_required: false,
  status: 'active',
  expires_at: '2026-12-30T00:00:00Z',
  view_count: 5,
  last_viewed_at: '2026-12-23T09:00:00Z',
  revoked_at: null,
  created_at: '2026-12-22T09:00:00Z',
};

const CREATED_SHARE: CreateReportShareResponse = {
  share_token: 'tok_once_secret',
  share_path: '/share/tok_once_secret',
  item: {
    share_id: 'shr_new',
    report_id: 'rpt_1',
    token_prefix: 'tok_once',
    passcode_required: true,
    status: 'active',
    expires_at: '2026-12-30T12:00:00Z',
    view_count: 0,
    last_viewed_at: null,
    revoked_at: null,
    created_at: '2026-12-23T12:00:00Z',
  },
};

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('ReportShareDialog', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();
  const onChanged = vi.fn();

  beforeEach(() => {
    fetchMock.mockReset();
    onChanged.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
    document.body.innerHTML = '';
    vi.unstubAllGlobals();
  });

  it('loads shares, creates a passcode-protected link once, and revokes an active link', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/reports/rpt_1/shares' && method === 'GET') {
        return jsonEnvelope({ items: [EXISTING_SHARE] });
      }
      if (url === '/api/v1/reports/rpt_1/shares' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        expect(body.expires_in_days).toBe(30);
        expect(body.passcode).toBe('pass-2026');
        return jsonEnvelope(CREATED_SHARE);
      }
      if (url === '/api/v1/reports/rpt_1/shares/shr_existing' && method === 'DELETE') {
        return jsonEnvelope({ ...EXISTING_SHARE, status: 'revoked', revoked_at: '2026-12-23T12:05:00Z' });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    app = createApp(ReportShareDialog, {
      open: true,
      reportId: 'rpt_1',
      reportTitle: 'AI 产业周报',
      onChanged,
      onClose: () => {},
    });
    app.mount(container);
    await flushPromises();

    // Existing share rendered
    const existingRow = document.body.querySelector('[data-testid="share-row-shr_existing"]');
    expect(existingRow?.textContent).toContain('ab12cd34');
    expect(existingRow?.textContent).toContain('访问 5 次');

    // Select 30 days expiry
    const buttons = Array.from(document.body.querySelectorAll('button'));
    buttons.find((b) => b.textContent?.trim() === '30 天')?.click();

    // Enter passcode
    const passcodeInput = document.body.querySelector<HTMLInputElement>('#share-passcode-input')!;
    passcodeInput.value = 'pass-2026';
    passcodeInput.dispatchEvent(new Event('input'));
    await nextTick();

    // Submit create share
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { bubbles: true, cancelable: true }));
    await flushPromises();

    const createdUrlInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="created-share-url-input"]',
    );
    expect(createdUrlInput?.value).toBe(`${window.location.origin}/share/tok_once_secret`);
    expect(document.body.querySelector('[data-testid="created-share-banner"]')?.textContent).toContain(
      '仅展示一次',
    );
    expect(onChanged).toHaveBeenCalledTimes(1);

    // Revoke existing share
    document.body.querySelector<HTMLButtonElement>('[data-testid="revoke-share-shr_existing"]')?.click();
    await flushPromises();

    expect(
      document.body.querySelector('[data-testid="share-row-shr_existing"]')?.textContent,
    ).toContain('已撤销');
    expect(onChanged).toHaveBeenCalledTimes(2);
  });
});
