export type UserRole = 'user' | 'admin';

export type PlanTier = 'beta_free' | 'pro';

export type QuotaMetric =
  | 'radar_matches'
  | 'webhook_pushes'
  | 'exports'
  | 'api_requests'
  | 'ai_qa'
  | 'radar_digests';

export interface UserProfile {
  user_id: string;
  email: string;
  display_name: string;
  role: UserRole;
  plan_tier: PlanTier;
  preferred_channels: string[];
  created_at: string;
}

export interface QuotaItem {
  metric: QuotaMetric;
  used: number;
  limit: number;
  day: string;
}

export interface RegisterRequest {
  email: string;
  password: string;
  display_name?: string | null;
}

export interface LoginRequest {
  email: string;
  password: string;
}

export interface AuthTokenPayload {
  access_token: string;
  token_type: string;
  expires_in: number;
  user: UserProfile;
}

export interface AuthMePayload {
  user: UserProfile;
  quotas: QuotaItem[];
  unread_count: number;
  radar_count: number;
  radar_limit: number;
  rss_url: string;
}

export interface RssTokenPayload {
  rss_token: string;
  rss_url: string;
}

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
