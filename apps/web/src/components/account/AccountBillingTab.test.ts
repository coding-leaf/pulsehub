// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import AccountBillingTab from '@/components/account/AccountBillingTab.vue';
import { ApiError } from '@/services/api';
import { fetchBillingPlans, redeemPlanCode } from '@/services/billing';
import { useAuthStore } from '@/stores/auth';
import type { BillingPlansPayload, RedeemPlanCodeResponse } from '@/types/billing';

vi.mock('@/services/billing', () => ({
  fetchBillingPlans: vi.fn(),
  redeemPlanCode: vi.fn(),
}));

const PLANS_FIXTURE: BillingPlansPayload = {
  current_plan: {
    plan_tier: 'beta_free',
    plan_expires_at: null,
    is_permanent: false,
  },
  plans: [
    {
      plan_tier: 'beta_free',
      display_name: '公测免费版',
      monthly_price_cny: 0,
      radar_limit: 10,
      radar_matches_per_day: 100,
      webhook_pushes_per_day: 50,
      exports_per_day: 30,
      api_requests_per_day: 500,
      ai_qa_per_day: 20,
      radar_digests_per_day: 10,
    },
    {
      plan_tier: 'pro',
      display_name: '专业版 Pro',
      monthly_price_cny: 29,
      radar_limit: 100,
      radar_matches_per_day: 5000,
      webhook_pushes_per_day: 1000,
      exports_per_day: 500,
      api_requests_per_day: 10000,
      ai_qa_per_day: 200,
      radar_digests_per_day: 100,
    },
  ],
  orders: [],
};

const REDEEM_SUCCESS_FIXTURE: RedeemPlanCodeResponse = {
  plan_tier: 'pro',
  plan_expires_at: '2027-01-22T12:00:00Z',
  access_token: 'fresh-pro-jwt',
  order: {
    order_id: 'ord_abcdef123456',
    user_id: 'usr_001',
    user_email: 'user@pulsehub.cn',
    source: 'redemption_code',
    code_id: 'rcd_111122223333',
    batch_id: 'bat_aaaabbbbcccc',
    code_masked: 'PH-PRO-****-7A9F',
    from_plan_tier: 'beta_free',
    to_plan_tier: 'pro',
    duration_days: 30,
    effective_from: '2026-12-23T12:00:00Z',
    effective_until: '2027-01-22T12:00:00Z',
    reference_price_cny: 29.0,
    status: 'completed',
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

describe('AccountBillingTab', () => {
  let app: App | null = null;
  let container: HTMLDivElement;

  beforeEach(() => {
    vi.clearAllMocks();
    setActivePinia(createPinia());
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    app?.unmount();
    app = null;
    container.remove();
  });

  it('renders backend-driven entitlement matrix and empty order state', async () => {
    vi.mocked(fetchBillingPlans).mockResolvedValueOnce(PLANS_FIXTURE);

    app = createApp(AccountBillingTab);
    app.mount(container);
    await flushPromises();

    expect(fetchBillingPlans).toHaveBeenCalledTimes(1);
    const text = container.textContent ?? '';
    expect(text).toContain('公测免费版');
    expect(text).toContain('专业版 Pro');
    expect(text).toContain('¥29 / 月');
    expect(text).toContain('10000');
    expect(text).toContain('当前套餐');
    expect(text).toContain('暂无升级或兑换记录');
  });

  it('redeems a code, applies refreshed access token, and reloads billing plans', async () => {
    const authStore = useAuthStore();
    const applyTokenSpy = vi.spyOn(authStore, 'applyAccessToken').mockResolvedValueOnce(undefined);

    vi.mocked(fetchBillingPlans)
      .mockResolvedValueOnce(PLANS_FIXTURE)
      .mockResolvedValueOnce({
        ...PLANS_FIXTURE,
        current_plan: {
          plan_tier: 'pro',
          plan_expires_at: '2027-01-22T12:00:00Z',
          is_permanent: false,
        },
        orders: [REDEEM_SUCCESS_FIXTURE.order],
      });
    vi.mocked(redeemPlanCode).mockResolvedValueOnce(REDEEM_SUCCESS_FIXTURE);

    app = createApp(AccountBillingTab);
    app.mount(container);
    await flushPromises();

    const input = container.querySelector<HTMLInputElement>('#billing-redeem-code')!;
    input.value = '  PH-PRO-AAAA-BBBB-7A9F  ';
    input.dispatchEvent(new Event('input'));
    await nextTick();

    const form = container.querySelector('form')!;
    form.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(redeemPlanCode).toHaveBeenCalledWith('PH-PRO-AAAA-BBBB-7A9F');
    expect(applyTokenSpy).toHaveBeenCalledWith('fresh-pro-jwt');
    expect(fetchBillingPlans).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('兑换成功');
    expect(container.textContent).toContain('PH-PRO-****-7A9F');
  });

  it('surfaces backend error message when redemption fails', async () => {
    vi.mocked(fetchBillingPlans).mockResolvedValueOnce(PLANS_FIXTURE);
    vi.mocked(redeemPlanCode).mockRejectedValueOnce(
      new ApiError('永久专业版无需重复核销兑换码', 400, 40001),
    );

    app = createApp(AccountBillingTab);
    app.mount(container);
    await flushPromises();

    const input = container.querySelector<HTMLInputElement>('#billing-redeem-code')!;
    input.value = 'PH-PRO-XXXX-YYYY-ZZZZ';
    input.dispatchEvent(new Event('input'));
    await nextTick();

    container.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    const alert = container.querySelector('[role="alert"]');
    expect(alert?.textContent).toContain('永久专业版无需重复核销兑换码');
  });
});
