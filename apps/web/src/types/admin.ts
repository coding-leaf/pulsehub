import type { PlanTier, UserRole } from '@/types/auth';
import type { BaseChannelItem, PagePayload } from '@/types/common';

export interface AdminOverviewPayload {
  users_total: number;
  active_radars_total: number;
  deliveries_24h: number;
  passed_events_total: number;
  blocked_clusters_total: number;
  ai_budget_used_usd?: number;
  ai_budget_limit_usd?: number;
  ai_circuit_open?: boolean;
  ai_tokens_used_today?: number;
  ai_token_limit_today?: number;
  ai_emergency_stop?: boolean;
  sources_enabled_total?: number;
  sources_open_circuit_total?: number;
  dlq_count?: number;
  recent_runs_failed_24h?: number;
}

export type SourceRegion = 'domestic' | 'overseas';

export type SourceCircuitState = 'closed' | 'open';

export type SourceConnectorType = 'rss' | 'eastmoney_json' | 'qstheory_html' | 'xinhua_html';

export interface AdminSourceItem {
  source_id: string;
  name: string;
  region: SourceRegion;
  connector_type: SourceConnectorType;
  base_url?: string | null;
  default_channel_key: string;
  use_proxy: boolean;
  max_items_per_run: number;
  enabled: boolean;
  circuit_state: SourceCircuitState;
  failure_count: number;
  circuit_open_until?: string | null;
  last_fetched_at?: string | null;
  last_error?: string | null;
}

export interface AdminSourceCreateRequest {
  source_id: string;
  name: string;
  region: SourceRegion;
  connector_type: SourceConnectorType;
  base_url: string;
  use_proxy: boolean;
  default_channel_key: string;
  max_items_per_run: number;
  enabled: boolean;
}

export interface AdminSourcePatchRequest {
  enabled?: boolean;
  name?: string;
  region?: SourceRegion;
  connector_type?: SourceConnectorType;
  base_url?: string;
  use_proxy?: boolean;
  default_channel_key?: string;
  max_items_per_run?: number;
}

export interface AdminSourceDeletePayload {
  source_id: string;
  deleted: boolean;
}

export interface AdminSourceTestPayload {
  source_id: string;
  ok: boolean;
  status_code?: number | null;
  latency_ms: number;
  content_type?: string | null;
  preview_count: number;
  proxy_skipped: boolean;
  detail: string;
}

export interface AdminChannelCompliancePolicy {
  forbid_investment_advice: boolean;
  forbid_stock_recommendation: boolean;
}

export interface AdminChannelItem extends BaseChannelItem {
  compliance_policy: AdminChannelCompliancePolicy;
  updated_at?: string | null;
}

export interface AdminChannelCreateRequest {
  channel_key: string;
  display_name: string;
  description: string;
  sort_order: number;
  enabled: boolean;
  compliance_policy: AdminChannelCompliancePolicy;
}

export interface AdminChannelPatchRequest {
  display_name?: string;
  description?: string;
  sort_order?: number;
  enabled?: boolean;
  compliance_policy?: AdminChannelCompliancePolicy;
}

export interface AdminCrawlTriggerRequest {
  source_id?: string | null;
}

export interface AdminSourceRunStat {
  source_id: string;
  fetched: number;
  inserted: number;
  status: string;
  error?: string | null;
  duration_ms: number;
}

export interface AdminPipelineRunItem {
  run_id: string;
  trigger: string;
  trace_id?: string | null;
  started_at: string;
  finished_at?: string | null;
  status: string;
  articles_fetched: number;
  articles_new: number;
  clusters_updated: number;
  stage1_passed: number;
  stage1_blocked: number;
  stage2_ready: number;
  error_summary?: string | null;
  sources_stats?: AdminSourceRunStat[];
}

export interface AdminOpsCommandPayload {
  command_id: string;
  event_type: string;
  source_id?: string | null;
  accepted: boolean;
}

export interface SafetyReasonCount {
  reason: string;
  count: number;
}

export interface SafetyDailyBucket {
  day: string;
  passed: number;
  blocked: number;
}

export interface AdminSafetyStatsPayload {
  days: number;
  total_passed: number;
  total_blocked: number;
  total_pending: number;
  reason_counts: SafetyReasonCount[];
  daily_series: SafetyDailyBucket[];
}

export interface AdminDlqItem {
  entry_id: string;
  origin_stream: string;
  origin_entry_id?: string | null;
  error: string;
  attempts: number;
  occurred_at?: string | null;
  trace_id?: string | null;
  raw_payload?: string | null;
}

export interface AdminDlqListPayload {
  total_count: number;
  items: AdminDlqItem[];
}

export interface AdminDlqReplayPayload {
  entry_id: string;
  origin_stream: string;
  replayed_entry_id?: string | null;
  replayed: boolean;
}

export interface AdminAiBudgetPayload {
  day: string;
  circuit_open: boolean;
  total_cost_usd: number;
  budget_limit_usd: number;
  emergency_stop?: boolean;
}

export type AdminAiOperationKey =
  | 'stage1_screen'
  | 'stage2_summary'
  | 'ai_qa'
  | 'radar_digest'
  | 'intel_report'
  | 'other';

export interface AdminAiBudgetConfigPayload {
  daily_budget_usd: number;
  daily_token_limit: number;
  prompt_usd_per_1m: number;
  completion_usd_per_1m: number;
  usd_to_cny_rate: number;
  emergency_stop: boolean;
  emergency_stop_reason?: string | null;
  updated_by?: string | null;
  updated_at?: string | null;
}

export interface AdminAiBudgetConfigUpdateRequest {
  daily_budget_usd: number;
  daily_token_limit: number;
  prompt_usd_per_1m: number;
  completion_usd_per_1m: number;
  usd_to_cny_rate: number;
}

export interface AdminAiEmergencyStopRequest {
  enabled: boolean;
  reason?: string | null;
}

export interface AdminAiOperationBreakdownItem {
  operation: AdminAiOperationKey;
  label: string;
  calls: number;
  prompt_tokens: number;
  completion_tokens: number;
  total_tokens: number;
  cost_usd: number;
  cost_cny: number;
  share_pct: number;
}

export interface AdminAiDailyBillingItem {
  day: string;
  call_count: number;
  prompt_tokens: number;
  completion_tokens: number;
  total_tokens: number;
  total_cost_usd: number;
  total_cost_cny: number;
  budget_limit_usd: number;
  token_limit: number;
  circuit_open: boolean;
  effective_blocked: boolean;
  blocked_count: number;
  breakdown: AdminAiOperationBreakdownItem[];
}

export interface AdminAiBillingPeriodSummary {
  call_count: number;
  prompt_tokens: number;
  completion_tokens: number;
  total_tokens: number;
  total_cost_usd: number;
  total_cost_cny: number;
  blocked_count: number;
  breakdown: AdminAiOperationBreakdownItem[];
}

export type AdminAiUnitCostBasis = 'observed' | 'theoretical_baseline';

export interface AdminAiOperationUnitCostDto {
  operation: AdminAiOperationKey;
  label: string;
  calls: number;
  avg_tokens_per_call: number;
  avg_cost_usd_per_call: number;
  avg_cost_cny_per_call: number;
}

export interface AdminAiProStressTestDto {
  pro_monthly_price_cny: number;
  daily_ai_qa_limit: number;
  daily_radar_digest_limit: number;
  qa_unit_cost_cny: number;
  digest_unit_cost_cny: number;
  report_unit_cost_cny: number;
  typical_monthly_cost_cny: number;
  typical_gross_margin_pct: number;
  full_load_monthly_cost_cny: number;
  full_load_gross_margin_pct: number;
}

export interface AdminAiUnitEconomicsDto {
  period_days: number;
  pro_monthly_price_cny: number;
  active_pro_users: number;
  total_reference_revenue_cny: number;
  total_ai_cost_cny: number;
  net_margin_cny: number;
  cost_basis: AdminAiUnitCostBasis;
  operation_unit_costs: AdminAiOperationUnitCostDto[];
  pro_stress_test: AdminAiProStressTestDto;
}

export interface AdminAiBillingPayload {
  config: AdminAiBudgetConfigPayload;
  today: AdminAiDailyBillingItem;
  period_days: number;
  period_summary: AdminAiBillingPeriodSummary;
  daily: AdminAiDailyBillingItem[];
  unit_economics?: AdminAiUnitEconomicsDto | null;
}

export type AdminBlockReason =
  | 'manual_block'
  | 'financial_advice'
  | 'stock_recommendation'
  | 'sensitive_topic'
  | 'policy_restricted';

export const ADMIN_BLOCK_REASON_OPTIONS: Array<{ value: AdminBlockReason; label: string }> = [
  { value: 'manual_block', label: '人工应急下架（manual_block）' },
  { value: 'financial_advice', label: '证券投顾合规拦截（financial_advice）' },
  { value: 'stock_recommendation', label: '个股推荐合规拦截（stock_recommendation）' },
  { value: 'sensitive_topic', label: '高敏话题拦截（sensitive_topic）' },
  { value: 'policy_restricted', label: '内容规范受限（policy_restricted）' },
];

export interface AdminEventBlockRequest {
  reason?: AdminBlockReason;
  note?: string;
}

export interface AdminEventBlockPayload {
  event_id: string;
  cluster_id: string;
  safety_status: 'blocked';
  safety_reason: string;
  articles_blocked: number;
  qdrant_sync_queued: boolean;
  command_id?: string | null;
  already_blocked: boolean;
}

export type AdminUserRole = UserRole;

export type AdminUserStatus = 'active' | 'disabled';

export type AdminUserPlanTier = PlanTier;

export interface AdminUserItem {
  user_id: string;
  email: string;
  display_name: string;
  role: AdminUserRole;
  plan_tier: AdminUserPlanTier;
  status: AdminUserStatus;
  email_verified: boolean;
  token_version: number;
  radar_count: number;
  created_at: string;
  updated_at: string;
}

export interface AdminUserListQuery {
  q?: string;
  status?: AdminUserStatus | '';
  role?: AdminUserRole | '';
  plan_tier?: AdminUserPlanTier | '';
  page?: number;
  page_size?: number;
}

export type AdminUserPagePayload = PagePayload<AdminUserItem>;

export interface AdminUserUpdateRequest {
  status?: AdminUserStatus;
  role?: AdminUserRole;
  plan_tier?: AdminUserPlanTier;
  reason?: string;
}

export interface AdminRevokeSessionsRequest {
  reason?: string;
}

export interface AdminRevokeSessionsPayload {
  user_id: string;
  token_version: number;
  revoked: boolean;
}

export interface AdminAuditLogQuery {
  action?: string;
  actor_user_id?: string;
  target_type?: string;
  page?: number;
  page_size?: number;
}

export interface AdminAuditLogItem {
  audit_id: string;
  actor_user_id: string;
  actor_email: string;
  actor_ip?: string | null;
  action: string;
  target_type: string;
  target_id: string;
  reason?: string | null;
  before?: Record<string, unknown> | null;
  after?: Record<string, unknown> | null;
  created_at: string;
}

export type AdminAuditLogPagePayload = PagePayload<AdminAuditLogItem>;

export type DependencyHealthStatus = 'UP' | 'DOWN' | 'UNKNOWN';

export interface AdminDependencyStatus {
  status: DependencyHealthStatus;
  latency_ms?: number | null;
  detail?: string | null;
}

export interface AdminWorkerHeartbeatItem {
  role: string;
  online: boolean;
  consumer?: string | null;
  updated_at?: string | null;
  age_seconds?: number | null;
}

export interface AdminStreamLagItem {
  stream: string;
  length: number;
  pending: number;
}

export interface AdminSystemAlertsInfo {
  webhook_configured: boolean;
  email_configured: boolean;
  cooldown_seconds: number;
  active_warnings: string[];
}

export interface AdminSystemHealthPayload {
  overall_status: 'UP' | 'DEGRADED';
  checked_at: string;
  dependencies: {
    mongo: AdminDependencyStatus;
    redis: AdminDependencyStatus;
  };
  workers: AdminWorkerHeartbeatItem[];
  streams: AdminStreamLagItem[];
  alerts: AdminSystemAlertsInfo;
}

export interface AdminAlertTestPayload {
  sent: boolean;
  channels_attempted: number;
  channels_succeeded: number;
  detail: string;
}

export type OpsAlertConfigSource = 'database' | 'env' | 'unconfigured';

export type OpsAlertWebhookChannelType = 'feishu' | 'dingtalk' | 'wecom';

export interface AdminOpsAlertConfigPayload {
  source: OpsAlertConfigSource;
  webhook_configured: boolean;
  webhook_source: OpsAlertConfigSource;
  webhook_channel_type?: OpsAlertWebhookChannelType | null;
  webhook_url_masked?: string | null;
  email_configured: boolean;
  email_source: OpsAlertConfigSource;
  alert_email?: string | null;
  cooldown_seconds: number;
  dlq_alert_threshold: number;
  env_webhook_fallback_available: boolean;
  env_email_fallback_available: boolean;
  updated_at?: string | null;
  updated_by?: string | null;
}

export interface AdminOpsAlertConfigUpdateRequest {
  webhook_url?: string | null;
  clear_webhook_url?: boolean;
  alert_email?: string | null;
  clear_alert_email?: boolean;
  cooldown_seconds: number;
  dlq_alert_threshold: number;
}

export interface AdminRefreshTrendsRequest {
  days?: number;
}

export interface AdminHydrateShortArticlesRequest {
  limit?: number;
  source_id?: string | null;
}

export interface AdminDlqDeletePayload {
  entry_id: string;
  deleted: boolean;
}

export interface AdminDlqBatchRequest {
  entry_ids: string[];
}

export interface AdminDlqBatchErrorItem {
  entry_id: string;
  error: string;
}

export interface AdminDlqBatchReplayPayload {
  requested: number;
  succeeded: number;
  failed: number;
  errors: AdminDlqBatchErrorItem[];
}

export interface AdminDlqBatchDeletePayload {
  requested: number;
  deleted: number;
}
