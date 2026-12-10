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
  email_verified: boolean;
  created_at: string;
}

export interface AuthConfigPayload {
  turnstile_enabled: boolean;
  turnstile_site_key: string | null;
  dev_code_preview_enabled: boolean;
  otp_cooldown_seconds: number;
  otp_ttl_seconds: number;
}

export type EmailCodePurpose = 'register' | 'reset_password';

export interface SendEmailCodeRequest {
  email: string;
  purpose: EmailCodePurpose;
  turnstile_token?: string | null;
}

export interface SendEmailCodeResponse {
  sent: boolean;
  purpose: EmailCodePurpose;
  cooldown_seconds: number;
  expires_in_seconds: number;
  delivery_mode: string;
  dev_preview_code?: string | null;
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
  email_code: string;
  turnstile_token?: string | null;
}

export interface LoginRequest {
  email: string;
  password: string;
  turnstile_token?: string | null;
}

export interface ResetPasswordRequest {
  email: string;
  email_code: string;
  new_password: string;
  turnstile_token?: string | null;
}

export interface ResetPasswordResponse {
  reset: boolean;
}

export interface ChangePasswordRequest {
  current_password: string;
  new_password: string;
}

export interface LogoutRequest {
  all_devices?: boolean;
}

export interface LogoutResponse {
  logged_out: boolean;
  all_devices: boolean;
}

export interface UpdateProfileRequest {
  display_name: string;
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
