import type { PlanTier } from '@/types/auth';

export type RedemptionCodeStatus = 'active' | 'redeemed' | 'revoked' | 'expired';

export type PlanOrderSource = 'redemption_code' | 'admin_grant';

export type PlanOrderStatus = 'completed';

export interface CurrentPlanStatus {
  plan_tier: PlanTier;
  plan_expires_at: string | null;
  is_permanent: boolean;
}

export interface BillingPlanEntitlement {
  plan_tier: PlanTier;
  display_name: string;
  monthly_price_cny: number;
  radar_limit: number;
  radar_matches_per_day: number;
  webhook_pushes_per_day: number;
  exports_per_day: number;
  api_requests_per_day: number;
  ai_qa_per_day: number;
  radar_digests_per_day: number;
}

export interface PlanOrderItem {
  order_id: string;
  user_id: string;
  user_email: string;
  source: PlanOrderSource;
  code_id: string | null;
  batch_id: string | null;
  code_masked: string | null;
  from_plan_tier: PlanTier;
  to_plan_tier: PlanTier;
  duration_days: number;
  effective_from: string;
  effective_until: string | null;
  reference_price_cny: number;
  status: PlanOrderStatus | string;
  created_at: string;
}

export interface BillingPlansPayload {
  current_plan: CurrentPlanStatus;
  plans: BillingPlanEntitlement[];
  orders: PlanOrderItem[];
}

export interface RedeemPlanCodeRequest {
  code: string;
}

export interface RedeemPlanCodeResponse {
  plan_tier: PlanTier;
  plan_expires_at: string | null;
  access_token: string;
  order: PlanOrderItem;
}

export interface CreateRedemptionBatchRequest {
  count: number;
  target_plan_tier: PlanTier;
  duration_days: number;
  expires_in_days?: number | null;
  seat_note?: string | null;
}

export interface GeneratedRedemptionCodeItem {
  code_id: string;
  code: string;
  code_masked: string;
}

export interface CreateRedemptionBatchResponse {
  batch_id: string;
  target_plan_tier: PlanTier;
  duration_days: number;
  count: number;
  expires_at: string | null;
  seat_note: string | null;
  reference_price_cny_each: number;
  created_at: string;
  codes: GeneratedRedemptionCodeItem[];
}

export interface AdminRedemptionCodeItem {
  code_id: string;
  batch_id: string;
  code_masked: string;
  target_plan_tier: PlanTier;
  duration_days: number;
  seat_note: string | null;
  status: RedemptionCodeStatus;
  expires_at: string | null;
  redeemed_by_user_id: string | null;
  redeemed_by_email: string | null;
  redeemed_at: string | null;
  revoked_by: string | null;
  revoked_at: string | null;
  revoke_reason: string | null;
  created_by: string;
  created_at: string;
}

export interface AdminRedemptionSummary {
  active: number;
  redeemed: number;
  revoked: number;
  expired: number;
}

export interface AdminRedemptionListQuery {
  status?: RedemptionCodeStatus | '';
  batch_id?: string;
  q?: string;
  page?: number;
  size?: number;
}

export interface AdminRedemptionListResponse {
  items: AdminRedemptionCodeItem[];
  page: number;
  size: number;
  total: number;
  summary: AdminRedemptionSummary;
}

export interface RevokeRedemptionCodeRequest {
  reason?: string | null;
}

export interface AdminPlanOrderSummary {
  total_orders: number;
  redemption_orders: number;
  admin_grant_orders: number;
  total_reference_revenue_cny: number;
  active_pro_users: number;
}

export interface AdminPlanOrderListQuery {
  source?: PlanOrderSource | '';
  q?: string;
  page?: number;
  size?: number;
}

export interface AdminPlanOrderListResponse {
  items: PlanOrderItem[];
  page: number;
  size: number;
  total: number;
  summary: AdminPlanOrderSummary;
}
