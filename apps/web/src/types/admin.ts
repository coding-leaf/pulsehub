export type SourceRegion = 'domestic' | 'overseas';

export type SourceCircuitState = 'closed' | 'open';

export interface AdminSourceItem {
  source_id: string;
  name: string;
  region: SourceRegion;
  connector_type: string;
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

export interface AdminSourcePatchRequest {
  enabled: boolean;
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

export interface AdminAiBillingPayload {
  config: AdminAiBudgetConfigPayload;
  today: AdminAiDailyBillingItem;
  period_days: number;
  period_summary: AdminAiBillingPeriodSummary;
  daily: AdminAiDailyBillingItem[];
}
