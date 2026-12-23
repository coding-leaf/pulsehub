import type { PlanTier } from '@/types/auth';

export type ApiKeyScope = 'events:read' | 'channels:read' | 'radars:read';

export type ApiKeyStatus = 'active' | 'revoked';

export interface ApiKeyItem {
  key_id: string;
  name: string;
  key_prefix: string;
  key_masked: string;
  scopes: ApiKeyScope[];
  status: ApiKeyStatus;
  expires_at: string | null;
  last_used_at: string | null;
  request_count: number;
  revoked_at: string | null;
  created_at: string;
}

export interface DeveloperApiKeyListResponse {
  active_key_count: number;
  max_active_keys: number;
  effective_plan_tier: PlanTier;
  daily_quota_used: number;
  daily_quota_limit: number;
  available_scopes: ApiKeyScope[];
  items: ApiKeyItem[];
}

export interface CreateApiKeyRequest {
  name: string;
  scopes: ApiKeyScope[];
  expires_in_days?: number | null;
}

export interface CreateApiKeyResponse {
  api_key: string;
  item: ApiKeyItem;
}

export interface OpenApiSandboxHeaders {
  rateLimitLimit: string | null;
  rateLimitRemaining: string | null;
  rateLimitReset: string | null;
  quotaLimit: string | null;
  quotaRemaining: string | null;
  quotaReset: string | null;
  retryAfter: string | null;
}

export interface OpenApiSandboxResult {
  status: number;
  ok: boolean;
  durationMs: number;
  headers: OpenApiSandboxHeaders;
  rawText: string;
  parsedJson: unknown | null;
  curlCommand: string;
}
