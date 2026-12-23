import { requestApi } from '@/services/api';
import type {
  AdminPlanOrderListQuery,
  AdminPlanOrderListResponse,
  AdminRedemptionCodeItem,
  AdminRedemptionListQuery,
  AdminRedemptionListResponse,
  CreateRedemptionBatchRequest,
  CreateRedemptionBatchResponse,
  RevokeRedemptionCodeRequest,
} from '@/types/billing';

export async function createRedemptionBatch(
  payload: CreateRedemptionBatchRequest,
): Promise<CreateRedemptionBatchResponse> {
  return requestApi<CreateRedemptionBatchResponse>('/api/v1/admin/redemptions/batches', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function fetchAdminRedemptions(
  query: AdminRedemptionListQuery = {},
): Promise<AdminRedemptionListResponse> {
  const params = new URLSearchParams();
  if (query.status) params.set('status', query.status);
  if (query.batch_id) params.set('batch_id', query.batch_id);
  if (query.q) params.set('q', query.q);
  params.set('page', String(query.page ?? 1));
  params.set('size', String(query.size ?? 20));
  return requestApi<AdminRedemptionListResponse>(`/api/v1/admin/redemptions?${params.toString()}`);
}

export async function revokeRedemptionCode(
  codeId: string,
  payload: RevokeRedemptionCodeRequest = {},
): Promise<AdminRedemptionCodeItem> {
  return requestApi<AdminRedemptionCodeItem>(
    `/api/v1/admin/redemptions/${encodeURIComponent(codeId)}/revoke`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  );
}

export async function fetchAdminPlanOrders(
  query: AdminPlanOrderListQuery = {},
): Promise<AdminPlanOrderListResponse> {
  const params = new URLSearchParams();
  if (query.source) params.set('source', query.source);
  if (query.q) params.set('q', query.q);
  params.set('page', String(query.page ?? 1));
  params.set('size', String(query.size ?? 20));
  return requestApi<AdminPlanOrderListResponse>(`/api/v1/admin/plan-orders?${params.toString()}`);
}
