// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import AdminComplianceTab from '@/components/admin/AdminComplianceTab.vue';
import {
  createComplianceRule,
  deleteComplianceRule,
  fetchComplianceLexiconSummary,
  fetchComplianceRules,
  testComplianceText,
  updateComplianceRule,
  type ComplianceLexiconSummary,
  type ComplianceRuleListResponse,
  type ComplianceTestResult,
  type SensitiveWordRule,
} from '@/services/adminCompliance';
import { ApiError } from '@/services/api';

const SUMMARY_FIXTURE: ComplianceLexiconSummary = {
  version: '2.0.0',
  builtin_tier1_count: 468,
  builtin_category_counts: {
    political_redline: 60,
    separatism_sovereignty: 42,
    telecom_scam_gray: 48,
    privacy_doxxing: 28,
    illegal_medical_trafficking: 26,
    hate_illegal_ads: 24,
  },
  builtin_leader_count: 35,
  builtin_finance_rule_count: 40,
  dynamic_counts: {
    block: 2,
    allow_context: 1,
    finance_advice: 1,
    total: 4,
  },
};

const RULES_FIXTURE: SensitiveWordRule[] = [
  {
    rule_id: 'swr_001',
    term: '私下带单群',
    rule_type: 'block',
    category: 'telecom_scam_gray',
    enabled: true,
    note: '运营巡检补充',
    created_by: 'admin@pulsehub.cn',
    created_at: '2026-12-20T10:00:00Z',
    updated_at: '2026-12-20T10:00:00Z',
  },
  {
    rule_id: 'swr_002',
    term: '目标价位模型',
    rule_type: 'allow_context',
    category: 'finance_advice',
    enabled: false,
    note: '学术模型语境',
    created_by: 'admin@pulsehub.cn',
    created_at: '2026-12-21T08:30:00Z',
    updated_at: '2026-12-21T09:00:00Z',
  },
];

function jsonResponse(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    {
      status,
      headers: { 'Content-Type': 'application/json' },
    },
  );
}

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('adminCompliance service contract', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('calls exact snake_case endpoints and query parameters', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonResponse(SUMMARY_FIXTURE))
      .mockResolvedValueOnce(jsonResponse({ items: RULES_FIXTURE, total: 2 }))
      .mockResolvedValueOnce(jsonResponse(RULES_FIXTURE[0]))
      .mockResolvedValueOnce(jsonResponse({ ...RULES_FIXTURE[0], enabled: false }))
      .mockResolvedValueOnce(jsonResponse({ deleted: true }))
      .mockResolvedValueOnce(
        jsonResponse({
          blocked: false,
          action: 'pass',
          hard_block_matches: [],
          finance_advice_matches: [],
          leader_mentions: [],
          sanitized_text: '正常新闻',
        }),
      );

    await fetchComplianceLexiconSummary();
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/admin/compliance/lexicon/summary');

    await fetchComplianceRules({ rule_type: 'block', q: '带单', enabled: true });
    expect(fetchMock.mock.calls[1]?.[0]).toBe(
      '/api/v1/admin/compliance/rules?rule_type=block&q=%E5%B8%A6%E5%8D%95&enabled=true',
    );

    await createComplianceRule({
      term: '测试词条',
      rule_type: 'block',
      category: 'custom',
      enabled: true,
      note: '测试',
    });
    expect(fetchMock.mock.calls[2]?.[0]).toBe('/api/v1/admin/compliance/rules');
    expect(fetchMock.mock.calls[2]?.[1]?.method).toBe('POST');
    expect(JSON.parse(String(fetchMock.mock.calls[2]?.[1]?.body))).toEqual({
      term: '测试词条',
      rule_type: 'block',
      category: 'custom',
      enabled: true,
      note: '测试',
    });

    await updateComplianceRule('swr_001', { enabled: false });
    expect(fetchMock.mock.calls[3]?.[0]).toBe('/api/v1/admin/compliance/rules/swr_001');
    expect(fetchMock.mock.calls[3]?.[1]?.method).toBe('PATCH');

    await deleteComplianceRule('swr_001');
    expect(fetchMock.mock.calls[4]?.[0]).toBe('/api/v1/admin/compliance/rules/swr_001');
    expect(fetchMock.mock.calls[4]?.[1]?.method).toBe('DELETE');

    await testComplianceText('正常新闻');
    expect(fetchMock.mock.calls[5]?.[0]).toBe('/api/v1/admin/compliance/test');
    expect(fetchMock.mock.calls[5]?.[1]?.method).toBe('POST');
    expect(JSON.parse(String(fetchMock.mock.calls[5]?.[1]?.body))).toEqual({ text: '正常新闻' });
  });
});

describe('AdminComplianceTab component', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  function mountTab(): HTMLDivElement {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(AdminComplianceTab);
    app.mount(container);
    return container;
  }

  function mockDefaultInitialLoad(
    summary: ComplianceLexiconSummary = SUMMARY_FIXTURE,
    rulesPayload: ComplianceRuleListResponse = { items: RULES_FIXTURE, total: RULES_FIXTURE.length },
  ): void {
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/lexicon/summary')) {
        return jsonResponse(summary);
      }
      if (url.includes('/rules')) {
        return jsonResponse(rulesPayload);
      }
      throw new Error(`Unexpected fetch URL: ${url}`);
    });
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

  it('renders lexicon summary metrics and localized category pills', async () => {
    mockDefaultInitialLoad();
    const el = mountTab();
    await flushPromises();

    expect(el.querySelector('[data-testid="summary-version"]')?.textContent?.trim()).toBe('v2.0.0');
    expect(el.querySelector('[data-testid="summary-tier1-count"]')?.textContent?.trim()).toBe(
      '468',
    );
    expect(el.querySelector('[data-testid="summary-leader-count"]')?.textContent?.trim()).toBe(
      '35',
    );
    expect(el.querySelector('[data-testid="summary-finance-count"]')?.textContent?.trim()).toBe(
      '40',
    );
    expect(el.querySelector('[data-testid="summary-dynamic-total"]')?.textContent?.trim()).toBe(
      '4',
    );

    const pills = el.querySelector('[data-testid="category-pills"]')?.textContent ?? '';
    expect(pills).toContain('涉政红线');
    expect(pills).toContain('电诈灰产');
    expect(pills).toContain('隐私网暴');
    expect(pills).toContain('违禁医疗');
    expect(pills).toContain('仇恨黑产');
  });

  it('runs live compliance test and renders block, sanitize, and pass verdicts', async () => {
    const responses: ComplianceTestResult[] = [
      {
        blocked: true,
        action: 'block',
        hard_block_matches: [
          { term: '刷单兼职', category: 'telecom_scam_gray', source: 'builtin' },
          { term: '私下带单群', category: 'custom', source: 'dynamic' },
        ],
        finance_advice_matches: ['买入评级'],
        leader_mentions: [],
        sanitized_text: '',
      },
      {
        blocked: false,
        action: 'sanitize',
        hard_block_matches: [],
        finance_advice_matches: [],
        leader_mentions: ['某领导人'],
        sanitized_text: '相关报道指出会议顺利召开',
      },
      {
        blocked: false,
        action: 'pass',
        hard_block_matches: [],
        finance_advice_matches: [],
        leader_mentions: [],
        sanitized_text: '科技企业发布季度研发报告',
      },
    ];

    let testIdx = 0;
    fetchMock.mockImplementation(async (input) => {
      const url = String(input);
      if (url.includes('/lexicon/summary')) return jsonResponse(SUMMARY_FIXTURE);
      if (url.includes('/rules')) {
        return jsonResponse({ items: RULES_FIXTURE, total: RULES_FIXTURE.length });
      }
      if (url.includes('/test')) {
        const result = responses[testIdx++];
        return jsonResponse(result);
      }
      throw new Error(`Unexpected fetch URL: ${url}`);
    });

    const el = mountTab();
    await flushPromises();

    const textarea = el.querySelector<HTMLTextAreaElement>('#compliance-test-input')!;
    const submitBtn = el.querySelector<HTMLButtonElement>(
      '[data-testid="run-compliance-test-btn"]',
    )!;

    // 1. block
    textarea.value = '高薪刷单兼职私下带单群买入评级';
    textarea.dispatchEvent(new Event('input'));
    submitBtn.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="test-verdict-badge"]')?.textContent?.trim()).toBe(
      '硬拦截',
    );
    const blockText = el.querySelector('[data-testid="compliance-test-result"]')?.textContent ?? '';
    expect(blockText).toContain('刷单兼职');
    expect(blockText).toContain('电诈灰产');
    expect(blockText).toContain('内置');
    expect(blockText).toContain('私下带单群');
    expect(blockText).toContain('动态');
    expect(blockText).toContain('买入评级');

    // 2. sanitize
    textarea.value = '某领导人出席会议顺利召开';
    textarea.dispatchEvent(new Event('input'));
    submitBtn.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="test-verdict-badge"]')?.textContent?.trim()).toBe(
      '脱敏放行',
    );
    expect(el.querySelector('[data-testid="sanitized-preview"]')?.textContent?.trim()).toBe(
      '相关报道指出会议顺利召开',
    );

    // 3. pass
    textarea.value = '科技企业发布季度研发报告';
    textarea.dispatchEvent(new Event('input'));
    submitBtn.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="test-verdict-badge"]')?.textContent?.trim()).toBe(
      '合规通过',
    );
    expect(el.querySelector('[data-testid="sanitized-preview"]')).toBeNull();
  });

  it('adds, toggles, filters, and deletes dynamic rules', async () => {
    let currentRules = [...RULES_FIXTURE];
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();

      if (url.includes('/lexicon/summary')) {
        return jsonResponse({
          ...SUMMARY_FIXTURE,
          dynamic_counts: {
            ...SUMMARY_FIXTURE.dynamic_counts,
            total: currentRules.length,
          },
        });
      }

      if (url.includes('/api/v1/admin/compliance/rules') && method === 'GET') {
        const parsed = new URL(url, 'http://localhost');
        const rt = parsed.searchParams.get('rule_type');
        const q = parsed.searchParams.get('q');
        const filtered = currentRules.filter((r) => {
          if (rt && r.rule_type !== rt) return false;
          if (q && !r.term.includes(q)) return false;
          return true;
        });
        return jsonResponse({ items: filtered, total: filtered.length });
      }

      if (url === '/api/v1/admin/compliance/rules' && method === 'POST') {
        const body = JSON.parse(String(init?.body)) as {
          term: string;
          rule_type: SensitiveWordRule['rule_type'];
          category: string;
          enabled: boolean;
          note: string;
        };
        const created: SensitiveWordRule = {
          rule_id: 'swr_003',
          ...body,
          created_by: 'admin@pulsehub.cn',
          created_at: '2026-12-23T01:00:00Z',
          updated_at: '2026-12-23T01:00:00Z',
        };
        currentRules = [created, ...currentRules];
        return jsonResponse(created);
      }

      if (url.endsWith('/rules/swr_001') && method === 'PATCH') {
        const body = JSON.parse(String(init?.body)) as { enabled?: boolean };
        currentRules = currentRules.map((r) =>
          r.rule_id === 'swr_001' ? { ...r, enabled: body.enabled ?? r.enabled } : r,
        );
        return jsonResponse(currentRules.find((r) => r.rule_id === 'swr_001'));
      }

      if (url.endsWith('/rules/swr_002') && method === 'DELETE') {
        currentRules = currentRules.filter((r) => r.rule_id !== 'swr_002');
        return jsonResponse({ deleted: true });
      }

      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const el = mountTab();
    await flushPromises();

    // Create rule via inline form
    el.querySelector<HTMLButtonElement>('[data-testid="toggle-create-rule-btn"]')?.click();
    await flushPromises();

    const termInput = el.querySelector<HTMLInputElement>('#compliance-rule-term')!;
    termInput.value = '代抢门票灰产';
    termInput.dispatchEvent(new Event('input'));

    const noteInput = el.querySelector<HTMLInputElement>('#compliance-rule-note')!;
    noteInput.value = '临时风控';
    noteInput.dispatchEvent(new Event('input'));

    el.querySelector<HTMLButtonElement>('[data-testid="submit-create-rule-btn"]')?.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="rule-row-swr_003"]')?.textContent).toContain(
      '代抢门票灰产',
    );

    // Toggle swr_001 enabled -> disabled
    const toggleBtn = el.querySelector<HTMLButtonElement>('[data-testid="toggle-rule-swr_001"]')!;
    expect(toggleBtn.textContent?.trim()).toBe('停用');
    toggleBtn.click();
    await flushPromises();

    expect(
      el.querySelector<HTMLButtonElement>('[data-testid="toggle-rule-swr_001"]')?.textContent?.trim(),
    ).toBe('启用');

    // Filter by allow_context
    el.querySelector<HTMLButtonElement>('[data-testid="filter-type-allow_context"]')?.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="rule-row-swr_002"]')).not.toBeNull();
    expect(el.querySelector('[data-testid="rule-row-swr_001"]')).toBeNull();

    // Delete swr_002 with inline confirmation
    el.querySelector<HTMLButtonElement>('[data-testid="delete-rule-swr_002"]')?.click();
    await flushPromises();
    el.querySelector<HTMLButtonElement>('[data-testid="confirm-delete-rule-swr_002"]')?.click();
    await flushPromises();

    expect(el.querySelector('[data-testid="rule-row-swr_002"]')).toBeNull();
    expect(el.textContent).toContain('暂无匹配的动态词条');
  });

  it('surfaces errors cleanly on summary, test, and rule mutation failures', async () => {
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url.includes('/lexicon/summary')) {
        return jsonResponse(null, 500, 50001, '词库概览服务异常');
      }
      if (url.includes('/rules') && method === 'GET') {
        return jsonResponse({ items: RULES_FIXTURE, total: RULES_FIXTURE.length });
      }
      if (url.includes('/test')) {
        throw new ApiError('合规检测服务暂不可用', 503, 50301);
      }
      if (url.endsWith('/rules/swr_001') && method === 'PATCH') {
        return jsonResponse(null, 400, 40001, '词条状态更新被拒绝');
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const el = mountTab();
    await flushPromises();

    expect(el.textContent).toContain('词库概览服务异常');

    // Empty live test validation
    el.querySelector<HTMLButtonElement>('[data-testid="run-compliance-test-btn"]')?.click();
    await flushPromises();
    expect(el.textContent).toContain('请输入待检测文本');

    // Failing live test API call
    const textarea = el.querySelector<HTMLTextAreaElement>('#compliance-test-input')!;
    textarea.value = '待检测内容';
    textarea.dispatchEvent(new Event('input'));
    el.querySelector<HTMLButtonElement>('[data-testid="run-compliance-test-btn"]')?.click();
    await flushPromises();
    expect(el.textContent).toContain('服务当前繁忙，请稍后再试');

    // Failing rule toggle API call
    el.querySelector<HTMLButtonElement>('[data-testid="toggle-rule-swr_001"]')?.click();
    await flushPromises();
    expect(el.textContent).toContain('词条状态更新被拒绝');
  });
});
