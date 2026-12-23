// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, h, nextTick, type App } from 'vue';
import ReportTemplateManagerDialog from '@/components/reports/ReportTemplateManagerDialog.vue';
import type { ReportTemplateItem } from '@/types/reports';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_tpl_mgr',
      timestamp: '2026-12-24T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

const TEMPLATE_FIXTURE: ReportTemplateItem = {
  template_id: 'tpl_1',
  name: '季度战略复盘',
  description: '用于季度复盘会议',
  sections: ['核心背景', '关键动态', '后续观察'],
  tone_guide: '客观克制',
  default_focus_note: '聚焦供给侧变化',
  created_at: '2026-12-24T00:00:00Z',
  updated_at: '2026-12-24T00:00:00Z',
};

async function flushPromises(): Promise<void> {
  for (let i = 0; i < 12; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
  for (let i = 0; i < 6; i += 1) {
    await Promise.resolve();
  }
  await nextTick();
}

describe('ReportTemplateManagerDialog', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  function mountDialog(onChanged = vi.fn()) {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp({
      render: () =>
        h(ReportTemplateManagerDialog, {
          open: true,
          onClose: () => {},
          onChanged,
        }),
    });
    app.mount(container);
    return { onChanged };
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
    document.body.innerHTML = '';
    vi.unstubAllGlobals();
  });

  it('validates section count bounds (2..6) and supports create, edit, and delete', async () => {
    const capturedBodies: Array<{ method: string; url: string; body?: Record<string, unknown> }> = [];
    let currentItems: ReportTemplateItem[] = [];

    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/reports/templates' && method === 'GET') {
        return jsonEnvelope({ items: currentItems });
      }
      if (url === '/api/v1/reports/templates' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        capturedBodies.push({ method, url, body });
        const created: ReportTemplateItem = {
          template_id: 'tpl_new',
          name: String(body.name),
          description: (body.description as string | null) ?? null,
          sections: body.sections as string[],
          tone_guide: (body.tone_guide as string | null) ?? null,
          default_focus_note: (body.default_focus_note as string | null) ?? null,
          created_at: '2026-12-24T01:00:00Z',
          updated_at: '2026-12-24T01:00:00Z',
        };
        currentItems = [created];
        return jsonEnvelope(created, 201);
      }
      if (url === '/api/v1/reports/templates/tpl_new' && method === 'PATCH') {
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        capturedBodies.push({ method, url, body });
        const updated: ReportTemplateItem = {
          ...currentItems[0]!,
          name: String(body.name),
          sections: body.sections as string[],
          updated_at: '2026-12-24T02:00:00Z',
        };
        currentItems = [updated];
        return jsonEnvelope(updated);
      }
      if (url === '/api/v1/reports/templates/tpl_new' && method === 'DELETE') {
        capturedBodies.push({ method, url });
        currentItems = [];
        return jsonEnvelope({ deleted: true, template_id: 'tpl_new' });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { onChanged } = mountDialog();
    await flushPromises();

    // Empty state shown
    expect(document.body.querySelector('[data-testid="template-empty-state"]')).not.toBeNull();

    // Default 4 section rows -> remove down to 1 triggers validation warning
    const removeButtons = () =>
      Array.from(
        document.body.querySelectorAll<HTMLButtonElement>('[data-testid^="remove-template-section-btn-"]'),
      );
    expect(removeButtons()).toHaveLength(4);
    removeButtons()[3]!.click();
    removeButtons()[2]!.click();
    removeButtons()[1]!.click();
    await nextTick();
    expect(document.body.querySelector('[data-testid="template-form-error"]')?.textContent).toContain(
      '至少保留 2 个章节标题',
    );

    // Try submitting with <2 sections -> blocked client-side
    const nameInput = document.body.querySelector<HTMLInputElement>('[data-testid="template-name-input"]')!;
    nameInput.value = '行业快报';
    nameInput.dispatchEvent(new Event('input'));
    const sec0 = document.body.querySelector<HTMLInputElement>('[data-testid="template-section-input-0"]')!;
    sec0.value = '核心动态';
    sec0.dispatchEvent(new Event('input'));
    await nextTick();
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();
    expect(capturedBodies).toHaveLength(0);
    expect(document.body.querySelector('[data-testid="template-form-error"]')?.textContent).toContain(
      '至少填写 2 个',
    );

    // Add up to 6 rows -> add button becomes disabled at 6
    const addBtn = document.body.querySelector<HTMLButtonElement>('[data-testid="add-template-section-btn"]')!;
    for (let i = 0; i < 5; i += 1) {
      addBtn.click();
    }
    await nextTick();
    expect(removeButtons()).toHaveLength(6);
    expect(addBtn.disabled).toBe(true);

    // Remove down to 2 valid sections and fill fields
    removeButtons()[5]!.click();
    removeButtons()[4]!.click();
    removeButtons()[3]!.click();
    removeButtons()[2]!.click();
    await nextTick();

    const sec1 = document.body.querySelector<HTMLInputElement>('[data-testid="template-section-input-1"]')!;
    sec1.value = '后续跟踪';
    sec1.dispatchEvent(new Event('input'));

    const descInput = document.body.querySelector<HTMLInputElement>(
      '[data-testid="template-description-input"]',
    )!;
    descInput.value = '聚焦周度变化';
    descInput.dispatchEvent(new Event('input'));

    const toneInput = document.body.querySelector<HTMLTextAreaElement>('[data-testid="template-tone-input"]')!;
    toneInput.value = '结论前置、语言克制';
    toneInput.dispatchEvent(new Event('input'));

    const focusInput = document.body.querySelector<HTMLTextAreaElement>('[data-testid="template-focus-input"]')!;
    focusInput.value = '关注监管节奏';
    focusInput.dispatchEvent(new Event('input'));
    await nextTick();

    // Create template
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(capturedBodies[0]).toEqual({
      method: 'POST',
      url: '/api/v1/reports/templates',
      body: {
        name: '行业快报',
        description: '聚焦周度变化',
        sections: ['核心动态', '后续跟踪'],
        tone_guide: '结论前置、语言克制',
        default_focus_note: '关注监管节奏',
      },
    });
    expect(onChanged).toHaveBeenCalledTimes(1);
    expect(document.body.querySelector('[data-testid="template-item-tpl_new"]')?.textContent).toContain(
      '行业快报',
    );

    // Edit template
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="edit-template-btn-tpl_new"]')
      ?.click();
    await nextTick();
    nameInput.value = '行业深度快报';
    nameInput.dispatchEvent(new Event('input'));
    await nextTick();
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(capturedBodies[1]?.method).toBe('PATCH');
    expect(capturedBodies[1]?.body?.name).toBe('行业深度快报');
    expect(onChanged).toHaveBeenCalledTimes(2);
    expect(document.body.querySelector('[data-testid="template-item-tpl_new"]')?.textContent).toContain(
      '行业深度快报',
    );

    // Delete template (two-step inline confirmation)
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="delete-template-btn-tpl_new"]')
      ?.click();
    await nextTick();
    document.body
      .querySelector<HTMLButtonElement>('[data-testid="confirm-delete-template-btn-tpl_new"]')
      ?.click();
    await flushPromises();

    expect(capturedBodies[2]).toEqual({
      method: 'DELETE',
      url: '/api/v1/reports/templates/tpl_new',
    });
    expect(onChanged).toHaveBeenCalledTimes(3);
    expect(document.body.querySelector('[data-testid="template-empty-state"]')).not.toBeNull();
  });

  it('loads and displays existing custom templates on open', async () => {
    fetchMock.mockResolvedValueOnce(jsonEnvelope({ items: [TEMPLATE_FIXTURE] }));
    mountDialog();
    await flushPromises();

    const item = document.body.querySelector('[data-testid="template-item-tpl_1"]');
    expect(item).not.toBeNull();
    expect(item?.textContent).toContain('季度战略复盘');
    expect(item?.textContent).toContain('3 个章节');
  });

  it('enforces unified 400-char limit for default_focus_note', async () => {
    let capturedBody: Record<string, unknown> | undefined;
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/reports/templates' && method === 'GET') {
        return jsonEnvelope({ items: [] });
      }
      if (url === '/api/v1/reports/templates' && method === 'POST') {
        capturedBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonEnvelope(
          {
            ...TEMPLATE_FIXTURE,
            template_id: 'tpl_400',
            name: String(capturedBody.name),
            sections: capturedBody.sections as string[],
            default_focus_note: capturedBody.default_focus_note as string,
          },
          201,
        );
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    mountDialog();
    await flushPromises();

    const focusInput = document.body.querySelector<HTMLTextAreaElement>(
      '[data-testid="template-focus-input"]',
    )!;
    expect(focusInput.getAttribute('maxlength')).toBe('400');

    const nameInput = document.body.querySelector<HTMLInputElement>('[data-testid="template-name-input"]')!;
    nameInput.value = '长重点模板';
    nameInput.dispatchEvent(new Event('input'));
    const sec0 = document.body.querySelector<HTMLInputElement>('[data-testid="template-section-input-0"]')!;
    sec0.value = '核心动态';
    sec0.dispatchEvent(new Event('input'));
    const sec1 = document.body.querySelector<HTMLInputElement>('[data-testid="template-section-input-1"]')!;
    sec1.value = '后续观察';
    sec1.dispatchEvent(new Event('input'));

    // 401 chars blocked client-side
    focusInput.value = '要'.repeat(401);
    focusInput.dispatchEvent(new Event('input'));
    await nextTick();
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();
    expect(capturedBody).toBeUndefined();
    expect(document.body.querySelector('[data-testid="template-form-error"]')?.textContent).toContain(
      '400 个字符',
    );

    // Exactly 400 chars succeeds
    const validFocus = '要'.repeat(400);
    focusInput.value = validFocus;
    focusInput.dispatchEvent(new Event('input'));
    await nextTick();
    expect(document.body.querySelector('[data-testid="template-focus-count"]')?.textContent?.trim()).toBe(
      '400 / 400',
    );
    document.body.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();
    expect(capturedBody?.default_focus_note).toBe(validFocus);
  });
});
