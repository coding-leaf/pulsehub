// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import AdminRedemptionsPanel from '@/components/admin/AdminRedemptionsPanel.vue';
import {
  createRedemptionBatch,
  fetchAdminPlanOrders,
  fetchAdminRedemptions,
  revokeRedemptionCode,
} from '@/services/adminRedemptions';
import type {
  AdminPlanOrderListResponse,
  AdminRedemptionListResponse,
  CreateRedemptionBatchResponse,
} from '@/types/billing';

vi.mock('@/services/adminRedemptions', () => ({
  createRedemptionBatch: vi.fn(),
  fetchAdminPlanOrders: vi.fn(),
  fetchAdminRedemptions: vi.fn(),
  revokeRedemptionCode: vi.fn(),
}));

const CODES_LIST_FIXTURE: AdminRedemptionListResponse = {
  items: [
    {
      code_id: 'rcd_active000001',
      batch_id: 'bat_batch0000001',
      code_masked: 'PH-PRO-****-11AA',
      target_plan_tier: 'pro',
      duration_days: 30,
      seat_note: '研究团队 A',
      status: 'active',
      expires_at: '2027-03-23T00:00:00Z',
      redeemed_by_user_id: null,
      redeemed_by_email: null,
      redeemed_at: null,
      revoked_by: null,
      revoked_at: null,
      revoke_reason: null,
      created_by: 'admin@pulsehub.cn',
      created_at: '2026-12-23T08:00:00Z',
    },
  ],
  page: 1,
  size: 20,
  total: 1,
  summary: { active: 1, redeemed: 0, revoked: 0, expired: 0 },
};

const BATCH_RESPONSE_FIXTURE: CreateRedemptionBatchResponse = {
  batch_id: 'bat_newbatch0002',
  target_plan_tier: 'pro',
  duration_days: 90,
  count: 2,
  expires_at: '2027-03-23T00:00:00Z',
  seat_note: '客户 B',
  reference_price_cny_each: 79.0,
  created_at: '2026-12-23T10:00:00Z',
  codes: [
    { code_id: 'rcd_001', code: 'PH-PRO-AAAA-BBBB-1111', code_masked: 'PH-PRO-****-1111' },
    { code_id: 'rcd_002', code: 'PH-PRO-CCCC-DDDD-2222', code_masked: 'PH-PRO-****-2222' },
  ],
};

const ORDERS_LIST_FIXTURE: AdminPlanOrderListResponse = {
  items: [
    {
      order_id: 'ord_000000000001',
      user_id: 'usr_001',
      user_email: 'buyer@pulsehub.cn',
      source: 'redemption_code',
      code_id: 'rcd_redeemed0001',
      batch_id: 'bat_batch0000001',
      code_masked: 'PH-PRO-****-99ZZ',
      from_plan_tier: 'beta_free',
      to_plan_tier: 'pro',
      duration_days: 30,
      effective_from: '2026-12-23T09:00:00Z',
      effective_until: '2027-01-22T09:00:00Z',
      reference_price_cny: 29.0,
      status: 'completed',
      created_at: '2026-12-23T09:00:00Z',
    },
  ],
  page: 1,
  size: 20,
  total: 1,
  summary: {
    total_orders: 1,
    redemption_orders: 1,
    admin_grant_orders: 0,
    total_reference_revenue_cny: 29.0,
    active_pro_users: 1,
  },
};

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('AdminRedemptionsPanel', () => {
  let app: App | null = null;
  let container: HTMLDivElement;

  beforeEach(() => {
    vi.clearAllMocks();
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    app?.unmount();
    app = null;
    container.remove();
    document.body.innerHTML = '';
  });

  it('loads redemptions, generates a batch, and displays plaintext codes once in modal', async () => {
    vi.mocked(fetchAdminRedemptions).mockResolvedValue(CODES_LIST_FIXTURE);
    vi.mocked(createRedemptionBatch).mockResolvedValueOnce(BATCH_RESPONSE_FIXTURE);

    app = createApp(AdminRedemptionsPanel);
    app.mount(container);
    await flushPromises();

    expect(container.textContent).toContain('PH-PRO-****-11AA');
    expect(container.textContent).toContain('研究团队 A');

    container.querySelector<HTMLButtonElement>('[data-testid="open-batch-modal-btn"]')?.click();
    await nextTick();

    const dialog = document.body.querySelector('[role="dialog"]')!;
    expect(dialog).toBeTruthy();

    const countInput = dialog.querySelector<HTMLInputElement>('#batch-count')!;
    countInput.value = '2';
    countInput.dispatchEvent(new Event('input'));

    const durationInput = dialog.querySelector<HTMLInputElement>('#batch-duration-days')!;
    durationInput.value = '90';
    durationInput.dispatchEvent(new Event('input'));

    const noteInput = dialog.querySelector<HTMLInputElement>('#batch-seat-note')!;
    noteInput.value = '客户 B';
    noteInput.dispatchEvent(new Event('input'));
    await nextTick();

    dialog.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(createRedemptionBatch).toHaveBeenCalledWith({
      count: 2,
      target_plan_tier: 'pro',
      duration_days: 90,
      expires_in_days: 90,
      seat_note: '客户 B',
    });

    expect(document.body.textContent).toContain('PH-PRO-AAAA-BBBB-1111');
    expect(document.body.textContent).toContain('PH-PRO-CCCC-DDDD-2222');
    expect(document.body.textContent).toContain('明文兑换码仅展示一次');
    expect(document.body.textContent).toContain('复制全部');
  });

  it('revokes an active code via confirmation dialog and switches to orders tab', async () => {
    vi.mocked(fetchAdminRedemptions).mockResolvedValue(CODES_LIST_FIXTURE);
    vi.mocked(revokeRedemptionCode).mockResolvedValueOnce({
      ...CODES_LIST_FIXTURE.items[0]!,
      status: 'revoked',
      revoke_reason: '客户取消',
    });
    vi.mocked(fetchAdminPlanOrders).mockResolvedValueOnce(ORDERS_LIST_FIXTURE);

    app = createApp(AdminRedemptionsPanel);
    app.mount(container);
    await flushPromises();

    container
      .querySelector<HTMLButtonElement>('[data-testid="revoke-code-rcd_active000001"]')
      ?.click();
    await nextTick();

    const reasonInput = document.body.querySelector<HTMLInputElement>('#revoke-reason-input')!;
    reasonInput.value = '客户取消';
    reasonInput.dispatchEvent(new Event('input'));
    await nextTick();

    document.body
      .querySelector<HTMLButtonElement>('[data-testid="confirm-revoke-code-btn"]')
      ?.click();
    await flushPromises();

    expect(revokeRedemptionCode).toHaveBeenCalledWith('rcd_active000001', {
      reason: '客户取消',
    });
    expect(container.textContent).toContain('已作废');

    container.querySelector<HTMLButtonElement>('#admin-redemptions-tab-orders')?.click();
    await flushPromises();

    expect(fetchAdminPlanOrders).toHaveBeenCalledTimes(1);
    expect(container.textContent).toContain('buyer@pulsehub.cn');
    expect(container.textContent).toContain('¥29.00');
  });
});
