import { requestApi } from '@/services/api';
import type {
  ApiKeyItem,
  CreateApiKeyRequest,
  CreateApiKeyResponse,
  DeveloperApiKeyListResponse,
  OpenApiSandboxResult,
} from '@/types/openapi';

export const OPEN_API_PATH_PREFIX = '/api/v1/open/';

export async function fetchDeveloperApiKeys(): Promise<DeveloperApiKeyListResponse> {
  return requestApi<DeveloperApiKeyListResponse>('/api/v1/developer/api-keys');
}

export async function createDeveloperApiKey(
  payload: CreateApiKeyRequest,
): Promise<CreateApiKeyResponse> {
  return requestApi<CreateApiKeyResponse>('/api/v1/developer/api-keys', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function revokeDeveloperApiKey(keyId: string): Promise<ApiKeyItem> {
  return requestApi<ApiKeyItem>(`/api/v1/developer/api-keys/${encodeURIComponent(keyId)}`, {
    method: 'DELETE',
  });
}

function escapeSingleQuotedShellArg(value: string): string {
  return value.replace(/'/g, "'\\''");
}

function resolveCurlBaseUrl(): string {
  if (typeof window !== 'undefined' && window.location?.origin) {
    return window.location.origin;
  }
  return 'https://your-pulsehub-host';
}

export function buildOpenApiCurlCommand(path: string, apiKey: string): string {
  const safePath = path.startsWith('/') ? path : `/${path}`;
  const fullUrl = `${resolveCurlBaseUrl()}${safePath}`;
  const trimmedKey = apiKey.trim() || 'ph_live_YOUR_API_KEY';
  return `curl -i -H 'X-API-Key: ${escapeSingleQuotedShellArg(trimmedKey)}' -H 'Accept: application/json' '${escapeSingleQuotedShellArg(fullUrl)}'`;
}

export interface ExecuteOpenApiSandboxParams {
  path: string;
  apiKey: string;
}

/**
 * Intentionally uses raw fetch() instead of requestApi() / sendAuthorizedFetch() so that:
 * 1) Only X-API-Key is transmitted (never the user's JWT Authorization header).
 * 2) A 401 response from an invalid/revoked/missing-scope key never triggers logout.
 * 3) Full rate-limit and quota response headers are preserved for inspection.
 */
export async function executeOpenApiSandboxRequest(
  params: ExecuteOpenApiSandboxParams,
): Promise<OpenApiSandboxResult> {
  const path = params.path.trim();
  if (!path.startsWith(OPEN_API_PATH_PREFIX)) {
    throw new Error('试跑器仅支持 /api/v1/open/ 下的开放接口');
  }

  const trimmedKey = params.apiKey.trim();
  const curlCommand = buildOpenApiCurlCommand(path, trimmedKey);
  const startedAt = typeof performance !== 'undefined' ? performance.now() : Date.now();

  const response = await fetch(path, {
    method: 'GET',
    headers: {
      'X-API-Key': trimmedKey,
      Accept: 'application/json',
    },
  });

  const finishedAt = typeof performance !== 'undefined' ? performance.now() : Date.now();
  const durationMs = Math.max(0, Math.round(finishedAt - startedAt));
  const rawText = await response.text();

  let parsedJson: unknown | null = null;
  if (rawText.trim()) {
    try {
      parsedJson = JSON.parse(rawText) as unknown;
    } catch {
      parsedJson = null;
    }
  }

  return {
    status: response.status,
    ok: response.ok,
    durationMs,
    headers: {
      rateLimitLimit: response.headers.get('X-RateLimit-Limit'),
      rateLimitRemaining: response.headers.get('X-RateLimit-Remaining'),
      rateLimitReset: response.headers.get('X-RateLimit-Reset'),
      quotaLimit: response.headers.get('X-Quota-Limit'),
      quotaRemaining: response.headers.get('X-Quota-Remaining'),
      quotaReset: response.headers.get('X-Quota-Reset'),
      retryAfter: response.headers.get('Retry-After'),
    },
    rawText,
    parsedJson,
    curlCommand,
  };
}
