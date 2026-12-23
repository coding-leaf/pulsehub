// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { AUTH_TOKEN_STORAGE_KEY, configureApiAuth } from '@/services/api';
import {
  buildOpenApiCurlCommand,
  createDeveloperApiKey,
  executeOpenApiSandboxRequest,
  fetchDeveloperApiKeys,
  revokeDeveloperApiKey,
} from '@/services/openapi';

describe('services/openapi', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const onUnauthorizedMock = vi.fn();

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    window.sessionStorage.clear();
    vi.stubGlobal('fetch', fetchMock);
    configureApiAuth({
      getToken: () => 'jwt-session-token-should-not-leak',
      onUnauthorized: onUnauthorizedMock,
    });
    window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, 'jwt-session-token-should-not-leak');
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    configureApiAuth({
      getToken: () => null,
      onUnauthorized: () => undefined,
    });
  });

  it('calls management endpoints with envelope decoding', async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            code: 0,
            message: 'ok',
            data: {
              active_key_count: 0,
              max_active_keys: 2,
              effective_plan_tier: 'beta_free',
              daily_quota_used: 0,
              daily_quota_limit: 500,
              available_scopes: ['events:read', 'channels:read', 'radars:read'],
              items: [],
            },
            trace_id: 'tr_1',
            timestamp: '2026-12-23T12:00:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            code: 0,
            message: 'ok',
            data: {
              api_key: 'ph_live_abcd1234_secretvalue',
              item: {
                key_id: 'apk_111122223333',
                name: 'BI 看板',
                key_prefix: 'ph_live_abcd1234',
                key_masked: 'ph_live_abcd1234_****',
                scopes: ['events:read'],
                status: 'active',
                expires_at: null,
                last_used_at: null,
                request_count: 0,
                revoked_at: null,
                created_at: '2026-12-23T12:00:00Z',
              },
            },
            trace_id: 'tr_2',
            timestamp: '2026-12-23T12:00:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            code: 0,
            message: 'ok',
            data: {
              key_id: 'apk_111122223333',
              name: 'BI 看板',
              key_prefix: 'ph_live_abcd1234',
              key_masked: 'ph_live_abcd1234_****',
              scopes: ['events:read'],
              status: 'revoked',
              expires_at: null,
              last_used_at: null,
              request_count: 0,
              revoked_at: '2026-12-23T12:05:00Z',
              created_at: '2026-12-23T12:00:00Z',
            },
            trace_id: 'tr_3',
            timestamp: '2026-12-23T12:05:00Z',
          }),
          { status: 200, headers: { 'Content-Type': 'application/json' } },
        ),
      );

    const list = await fetchDeveloperApiKeys();
    expect(list.max_active_keys).toBe(2);
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/developer/api-keys');

    const created = await createDeveloperApiKey({
      name: 'BI 看板',
      scopes: ['events:read'],
      expires_in_days: null,
    });
    expect(created.api_key).toBe('ph_live_abcd1234_secretvalue');
    expect(fetchMock.mock.calls[1]?.[0]).toBe('/api/v1/developer/api-keys');
    expect(fetchMock.mock.calls[1]?.[1]?.method).toBe('POST');

    const revoked = await revokeDeveloperApiKey('apk_111122223333');
    expect(revoked.status).toBe('revoked');
    expect(fetchMock.mock.calls[2]?.[0]).toBe('/api/v1/developer/api-keys/apk_111122223333');
    expect(fetchMock.mock.calls[2]?.[1]?.method).toBe('DELETE');
  });

  it('uses raw fetch with X-API-Key only, never sends Authorization, and parses rate-limit/quota headers', async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ code: 0, data: { items: [{ channel_key: 'ai_tech' }] } }), {
        status: 200,
        headers: {
          'Content-Type': 'application/json',
          'X-RateLimit-Limit': '60',
          'X-RateLimit-Remaining': '59',
          'X-RateLimit-Reset': '1766491260',
          'X-Quota-Limit': '500',
          'X-Quota-Remaining': '487',
          'X-Quota-Reset': '1766534400',
        },
      }),
    );

    const result = await executeOpenApiSandboxRequest({
      path: '/api/v1/open/channels',
      apiKey: '  ph_live_test_key_123  ',
    });

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('/api/v1/open/channels');
    expect(init?.method).toBe('GET');

    const headers = init?.headers as Record<string, string>;
    expect(headers['X-API-Key']).toBe('ph_live_test_key_123');
    expect(headers.Accept).toBe('application/json');
    expect(headers.Authorization).toBeUndefined();
    expect(headers.authorization).toBeUndefined();

    expect(result.status).toBe(200);
    expect(result.ok).toBe(true);
    expect(result.durationMs).toBeGreaterThanOrEqual(0);
    expect(result.headers).toEqual({
      rateLimitLimit: '60',
      rateLimitRemaining: '59',
      rateLimitReset: '1766491260',
      quotaLimit: '500',
      quotaRemaining: '487',
      quotaReset: '1766534400',
      retryAfter: null,
    });
    expect(result.parsedJson).toEqual({ code: 0, data: { items: [{ channel_key: 'ai_tech' }] } });
    expect(result.curlCommand).toContain("X-API-Key: ph_live_test_key_123");
    expect(result.curlCommand).toContain('/api/v1/open/channels');
    expect(onUnauthorizedMock).not.toHaveBeenCalled();
  });

  it('does not trigger unauthorizedHandler on 401 and captures Retry-After on 429', async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ code: 40101, message: 'invalid api key' }), {
          status: 401,
          headers: { 'Content-Type': 'application/json' },
        }),
      )
      .mockResolvedValueOnce(
        new Response('rate limit exceeded', {
          status: 429,
          headers: {
            'Content-Type': 'text/plain',
            'X-RateLimit-Limit': '60',
            'X-RateLimit-Remaining': '0',
            'Retry-After': '42',
          },
        }),
      );

    const unauthorizedRes = await executeOpenApiSandboxRequest({
      path: '/api/v1/open/events',
      apiKey: 'ph_live_revoked',
    });
    expect(unauthorizedRes.status).toBe(401);
    expect(unauthorizedRes.ok).toBe(false);
    expect(onUnauthorizedMock).not.toHaveBeenCalled();

    const rateLimitedRes = await executeOpenApiSandboxRequest({
      path: '/api/v1/open/events',
      apiKey: 'ph_live_busy',
    });
    expect(rateLimitedRes.status).toBe(429);
    expect(rateLimitedRes.headers.retryAfter).toBe('42');
    expect(rateLimitedRes.parsedJson).toBeNull();
    expect(rateLimitedRes.rawText).toBe('rate limit exceeded');
  });

  it('rejects paths outside /api/v1/open/ and escapes single quotes in curl', async () => {
    await expect(
      executeOpenApiSandboxRequest({
        path: '/api/v1/auth/me',
        apiKey: 'ph_live_abc',
      }),
    ).rejects.toThrow('/api/v1/open/');
    expect(fetchMock).not.toHaveBeenCalled();

    const curl = buildOpenApiCurlCommand("/api/v1/open/events?q=a'b", "key'1");
    expect(curl).toContain("X-API-Key: key'\\''1");
    expect(curl).toContain("/api/v1/open/events?q=a'\\''b");
  });
});
