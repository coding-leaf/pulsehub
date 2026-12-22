// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AUTH_TOKEN_STORAGE_KEY, ApiError } from '@/services/api';
import type { AuthMePayload } from '@/types/auth';

const fetchAuthMeMock = vi.fn<() => Promise<AuthMePayload>>();

vi.mock('@/services/auth', () => ({
  changePasswordAccount: vi.fn(),
  fetchAuthMe: () => fetchAuthMeMock(),
  loginAccount: vi.fn(),
  logoutAccount: vi.fn(),
  registerAccount: vi.fn(),
  rotateRssToken: vi.fn(),
  updateUserProfile: vi.fn(),
}));

import { useAuthStore } from '@/stores/auth';

describe('useAuthStore.hydrate', () => {
  beforeEach(() => {
    window.localStorage.clear();
    fetchAuthMeMock.mockReset();
    setActivePinia(createPinia());
  });

  it('marks hydrated without calling fetchAuthMe when no token is stored', async () => {
    const store = useAuthStore();
    await store.hydrate();

    expect(fetchAuthMeMock).not.toHaveBeenCalled();
    expect(store.hydrated).toBe(true);
    expect(store.token).toBeNull();
    expect(store.isAuthenticated).toBe(false);
  });

  it('keeps token and sets transient error on network failure', async () => {
    window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, 'tok-network');
    fetchAuthMeMock.mockRejectedValueOnce(new TypeError('Failed to fetch'));

    const store = useAuthStore();
    await store.hydrate();

    expect(store.token).toBe('tok-network');
    expect(window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY)).toBe('tok-network');
    expect(store.user).toBeNull();
    expect(store.hydrated).toBe(false);
    expect(store.hasTransientHydrateError).toBe(true);
    expect(store.hydrateError).toBe('网络连接异常，请检查网络后重试');
  });

  it('keeps token and sets transient error on 500 server error', async () => {
    window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, 'tok-500');
    fetchAuthMeMock.mockRejectedValueOnce(new ApiError('HTTP 500', 500, 50001));

    const store = useAuthStore();
    await store.hydrate();

    expect(store.token).toBe('tok-500');
    expect(window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY)).toBe('tok-500');
    expect(store.user).toBeNull();
    expect(store.hasTransientHydrateError).toBe(true);
    expect(store.hydrateError).toBe('暂时无法验证登录状态，请稍后重试');
  });

  it('clears token and storage on 401 unauthorized', async () => {
    window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, 'tok-expired');
    fetchAuthMeMock.mockRejectedValueOnce(new ApiError('Token expired', 401, 40101));

    const store = useAuthStore();
    await store.hydrate();

    expect(store.token).toBeNull();
    expect(window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY)).toBeNull();
    expect(store.user).toBeNull();
    expect(store.hydrated).toBe(true);
    expect(store.hydrateError).toBeNull();
    expect(store.hasTransientHydrateError).toBe(false);
  });

  it('populates user state when fetchAuthMe succeeds', async () => {
    window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, 'tok-valid');
    fetchAuthMeMock.mockResolvedValueOnce({
      user: {
        user_id: 'u1',
        email: 'dev@pulsehub.cn',
        display_name: 'Dev User',
        role: 'user',
        plan_tier: 'beta_free',
        preferred_channels: ['tech'],
        email_verified: true,
        created_at: '2026-01-01T00:00:00Z',
      },
      quotas: [],
      unread_count: 3,
      radar_count: 1,
      radar_limit: 10,
      rss_url: 'https://example.com/rss',
    });

    const store = useAuthStore();
    await store.hydrate();

    expect(store.isAuthenticated).toBe(true);
    expect(store.user?.email).toBe('dev@pulsehub.cn');
    expect(store.unreadCount).toBe(3);
    expect(store.hydrated).toBe(true);
    expect(store.hydrateError).toBeNull();
  });
});
