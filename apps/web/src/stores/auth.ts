import { defineStore } from 'pinia';
import { computed, ref } from 'vue';
import { AUTH_TOKEN_STORAGE_KEY, ApiError, configureApiAuth } from '@/services/api';
import {
  changePasswordAccount,
  fetchAuthMe,
  loginAccount,
  logoutAccount,
  registerAccount,
  rotateRssTokenApi,
  updateUserProfile,
} from '@/services/auth';
import type {
  AuthMePayload,
  AuthTokenPayload,
  ChangePasswordRequest,
  LoginRequest,
  QuotaItem,
  RegisterRequest,
  RssTokenPayload,
  UserProfile,
} from '@/types/auth';

function readStoredToken(): string | null {
  if (typeof window === 'undefined') return null;
  try {
    const raw = window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY);
    return raw && raw.trim() ? raw : null;
  } catch {
    return null;
  }
}

function writeStoredToken(nextToken: string | null): void {
  if (typeof window === 'undefined') return;
  try {
    if (nextToken) {
      window.localStorage.setItem(AUTH_TOKEN_STORAGE_KEY, nextToken);
    } else {
      window.localStorage.removeItem(AUTH_TOKEN_STORAGE_KEY);
    }
  } catch {
    // Ignore storage write failures in restricted environments.
  }
}

export const useAuthStore = defineStore('auth', () => {
  const token = ref<string | null>(readStoredToken());
  const user = ref<UserProfile | null>(null);
  const quotas = ref<QuotaItem[]>([]);
  const unreadCount = ref<number>(0);
  const radarCount = ref<number>(0);
  const radarLimit = ref<number>(10);
  const rssUrl = ref<string>('');
  const hydrated = ref<boolean>(false);
  const loading = ref<boolean>(false);

  let hydratePromise: Promise<void> | null = null;
  let unauthorizedRedirectHandler: (() => void) | null = null;
  let isExplicitLogout = false;

  const isAuthenticated = computed<boolean>(() => Boolean(token.value && user.value));
  const isAdmin = computed<boolean>(() => user.value?.role === 'admin');

  function clearSessionState(): void {
    token.value = null;
    user.value = null;
    quotas.value = [];
    unreadCount.value = 0;
    radarCount.value = 0;
    radarLimit.value = 10;
    rssUrl.value = '';
    writeStoredToken(null);
  }

  function applyMePayload(payload: AuthMePayload): void {
    user.value = payload.user;
    quotas.value = payload.quotas;
    unreadCount.value = payload.unread_count;
    radarCount.value = payload.radar_count;
    radarLimit.value = payload.radar_limit;
    rssUrl.value = payload.rss_url;
  }

  function registerUnauthorizedRedirect(handler: () => void): void {
    unauthorizedRedirectHandler = handler;
  }

  configureApiAuth({
    getToken: () => token.value,
    onUnauthorized: () => {
      const hadSession = Boolean(token.value || user.value);
      clearSessionState();
      hydrated.value = true;
      if (hadSession && !isExplicitLogout) {
        unauthorizedRedirectHandler?.();
      }
    },
  });

  if (typeof window !== 'undefined') {
    window.addEventListener('storage', (ev) => {
      if (ev.key !== AUTH_TOKEN_STORAGE_KEY) return;
      const next = ev.newValue && ev.newValue.trim() ? ev.newValue : null;
      if (!next) {
        clearSessionState();
        hydrated.value = true;
      } else if (next !== token.value) {
        token.value = next;
        hydrated.value = false;
        void hydrate();
      }
    });
  }

  async function refreshMe(): Promise<AuthMePayload | null> {
    if (!token.value) return null;
    const payload = await fetchAuthMe();
    applyMePayload(payload);
    return payload;
  }

  async function hydrate(): Promise<void> {
    if (!token.value) {
      hydrated.value = true;
      return;
    }
    if (hydrated.value && user.value) {
      return;
    }
    if (hydratePromise) {
      return hydratePromise;
    }

    loading.value = true;
    hydratePromise = (async () => {
      try {
        await refreshMe();
        hydrated.value = true;
      } catch (err) {
        if (err instanceof ApiError && err.isUnauthorized) {
          clearSessionState();
          hydrated.value = true;
        }
      } finally {
        loading.value = false;
        hydratePromise = null;
      }
    })();

    return hydratePromise;
  }

  async function login(payload: LoginRequest): Promise<void> {
    const authPayload = await loginAccount(payload);
    token.value = authPayload.access_token;
    user.value = authPayload.user;
    writeStoredToken(authPayload.access_token);
    hydrated.value = true;
    try {
      await refreshMe();
    } catch {
      // Login succeeded; supplemental profile refresh failure does not block navigation.
    }
  }

  async function register(payload: RegisterRequest): Promise<void> {
    const authPayload = await registerAccount(payload);
    token.value = authPayload.access_token;
    user.value = authPayload.user;
    writeStoredToken(authPayload.access_token);
    hydrated.value = true;
    try {
      await refreshMe();
    } catch {
      // Registration succeeded; supplemental profile refresh failure does not block navigation.
    }
  }

  async function logout(allDevices = false): Promise<void> {
    const activeToken = token.value;
    isExplicitLogout = true;
    try {
      if (activeToken) {
        await logoutAccount({ all_devices: allDevices });
      }
    } catch {
      // Always clear local session state even if network fails or token already expired.
    } finally {
      clearSessionState();
      hydrated.value = true;
      isExplicitLogout = false;
    }
  }

  async function updateDisplayName(displayName: string): Promise<UserProfile> {
    const updated = await updateUserProfile({ display_name: displayName });
    user.value = updated;
    return updated;
  }

  async function changePassword(payload: ChangePasswordRequest): Promise<AuthTokenPayload> {
    const authPayload = await changePasswordAccount(payload);
    token.value = authPayload.access_token;
    user.value = authPayload.user;
    writeStoredToken(authPayload.access_token);
    hydrated.value = true;
    try {
      await refreshMe();
    } catch {
      // Password update succeeded; supplemental profile refresh failure does not invalidate new token.
    }
    return authPayload;
  }

  async function rotateRssToken(): Promise<RssTokenPayload> {
    const payload = await rotateRssTokenApi();
    rssUrl.value = payload.rss_url;
    return payload;
  }

  function setUnreadCount(count: number): void {
    unreadCount.value = Math.max(0, count);
  }

  return {
    token,
    user,
    quotas,
    unreadCount,
    radarCount,
    radarLimit,
    rssUrl,
    hydrated,
    loading,
    isAuthenticated,
    isAdmin,
    hydrate,
    login,
    register,
    logout,
    updateDisplayName,
    changePassword,
    refreshMe,
    rotateRssToken,
    setUnreadCount,
    registerUnauthorizedRedirect,
  };
});
