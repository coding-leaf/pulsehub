import { requestApi } from '@/services/api';
import type {
  BillingPlansPayload,
  RedeemPlanCodeRequest,
  RedeemPlanCodeResponse,
} from '@/types/billing';

export async function fetchBillingPlans(): Promise<BillingPlansPayload> {
  return requestApi<BillingPlansPayload>('/api/v1/billing/plans');
}

export async function redeemPlanCode(code: string): Promise<RedeemPlanCodeResponse> {
  const payload: RedeemPlanCodeRequest = { code: code.trim() };
  return requestApi<RedeemPlanCodeResponse>('/api/v1/billing/redeem', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}
