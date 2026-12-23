// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest';
import { createApp, type App } from 'vue';
import AdminUnitEconomicsCard from '@/components/admin/AdminUnitEconomicsCard.vue';
import type { AdminAiUnitEconomicsDto } from '@/types/admin';

const OBSERVED_FIXTURE: AdminAiUnitEconomicsDto = {
  period_days: 7,
  pro_monthly_price_cny: 29.0,
  active_pro_users: 3,
  total_reference_revenue_cny: 87.0,
  total_ai_cost_cny: 1.25,
  net_margin_cny: 85.75,
  cost_basis: 'observed',
  operation_unit_costs: [
    {
      operation: 'ai_qa',
      label: 'AI 追问',
      calls: 10,
      avg_tokens_per_call: 1800,
      avg_cost_usd_per_call: 0.0008,
      avg_cost_cny_per_call: 0.0058,
    },
    {
      operation: 'radar_digest',
      label: '主题简报',
      calls: 5,
      avg_tokens_per_call: 2600,
      avg_cost_usd_per_call: 0.0013,
      avg_cost_cny_per_call: 0.0092,
    },
    {
      operation: 'intel_report',
      label: '专题研报',
      calls: 2,
      avg_tokens_per_call: 5200,
      avg_cost_usd_per_call: 0.0026,
      avg_cost_cny_per_call: 0.0185,
    },
  ],
  pro_stress_test: {
    pro_monthly_price_cny: 29.0,
    daily_ai_qa_limit: 200,
    daily_radar_digest_limit: 100,
    qa_unit_cost_cny: 0.0058,
    digest_unit_cost_cny: 0.0092,
    report_unit_cost_cny: 0.0185,
    typical_monthly_cost_cny: 1.294,
    typical_gross_margin_pct: 95.54,
    full_load_monthly_cost_cny: 62.4,
    full_load_gross_margin_pct: -115.17,
  },
};

const BASELINE_FIXTURE: AdminAiUnitEconomicsDto = {
  period_days: 30,
  pro_monthly_price_cny: 29.0,
  active_pro_users: 0,
  total_reference_revenue_cny: 0,
  total_ai_cost_cny: 0.85,
  net_margin_cny: -0.85,
  cost_basis: 'theoretical_baseline',
  operation_unit_costs: [],
  pro_stress_test: {
    pro_monthly_price_cny: 29.0,
    daily_ai_qa_limit: 200,
    daily_radar_digest_limit: 100,
    qa_unit_cost_cny: 0.0045,
    digest_unit_cost_cny: 0.008,
    report_unit_cost_cny: 0.016,
    typical_monthly_cost_cny: 1.043,
    typical_gross_margin_pct: 96.4,
    full_load_monthly_cost_cny: 51.0,
    full_load_gross_margin_pct: -75.86,
  },
};

describe('AdminUnitEconomicsCard', () => {
  let container: HTMLDivElement | null = null;
  let app: App<Element> | null = null;

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
    container = null;
  });

  function mountCard(unitEconomics: AdminAiUnitEconomicsDto): HTMLDivElement {
    container = document.createElement('div');
    document.body.appendChild(container);
    app = createApp(AdminUnitEconomicsCard, { unitEconomics });
    app.mount(container);
    return container;
  }

  it('renders observed basis KPIs, unit cost table, and Pro stress tests', () => {
    const el = mountCard(OBSERVED_FIXTURE);

    expect(el.querySelector('[data-testid="unit-economics-basis-badge"]')?.textContent?.trim()).toBe(
      '实测样本',
    );
    expect(el.textContent).not.toContain('当前周期暂无实测调用样本');

    expect(el.querySelector('[data-testid="ue-kpi-active-pro"]')?.textContent?.trim()).toBe('3');
    expect(el.querySelector('[data-testid="ue-kpi-revenue"]')?.textContent?.trim()).toBe('¥87.00');
    expect(el.querySelector('[data-testid="ue-kpi-ai-cost"]')?.textContent?.trim()).toBe('¥1.25');
    expect(el.querySelector('[data-testid="ue-kpi-net-margin"]')?.textContent?.trim()).toBe(
      '¥85.75',
    );

    const qaRow = el.querySelector('[data-testid="ue-op-row-ai_qa"]');
    expect(qaRow?.textContent).toContain('AI 追问');
    expect(qaRow?.textContent).toContain('10');
    expect(qaRow?.textContent).toContain('1,800');
    expect(qaRow?.textContent).toContain('¥0.0058');
    expect(qaRow?.textContent).toContain('$0.0008');

    const typicalCard = el.querySelector('[data-testid="stress-test-typical"]');
    expect(typicalCard?.textContent).toContain('典型重度 Pro 用户（月 150 追问 + 30 简报 + 8 研报）');
    expect(typicalCard?.textContent).toContain('¥1.29');
    expect(typicalCard?.textContent).toContain('95.54%');
    expect(typicalCard?.textContent).toContain('正向毛利');

    const fullLoadCard = el.querySelector('[data-testid="stress-test-full-load"]');
    expect(fullLoadCard?.textContent).toContain('极端 100% 满载压力测试（30天打满配额）');
    expect(fullLoadCard?.textContent).toContain('¥62.40');
    expect(fullLoadCard?.textContent).toContain('-115.17%');
    expect(fullLoadCard?.textContent).toContain('成本倒挂');
  });

  it('renders theoretical_baseline notice, signed negative margin, and empty table state', () => {
    const el = mountCard(BASELINE_FIXTURE);

    expect(el.querySelector('[data-testid="unit-economics-basis-badge"]')?.textContent?.trim()).toBe(
      '理论基线',
    );
    expect(el.textContent).toContain('当前周期暂无实测调用样本');
    expect(el.querySelector('[data-testid="ue-kpi-active-pro"]')?.textContent?.trim()).toBe('0');
    expect(el.querySelector('[data-testid="ue-kpi-revenue"]')?.textContent?.trim()).toBe('¥0.00');
    expect(el.querySelector('[data-testid="ue-kpi-net-margin"]')?.textContent?.trim()).toBe(
      '-¥0.85',
    );
    expect(el.textContent).toContain('暂无操作级单位成本记录');
    expect(el.querySelector('[data-testid="stress-test-full-load"]')?.textContent).toContain(
      '-75.86%',
    );
  });
});
