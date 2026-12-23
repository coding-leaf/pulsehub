import { defineStore } from 'pinia';
import { computed, ref } from 'vue';
import {
  AUTH_TOKEN_STORAGE_KEY,
  ApiError,
  configureApiAuth,
  formatApiErrorMessage,
} from '@/services/api';
import {
  changePasswordAccount,
  fetchAuthMe,
  loginAccount,
  logoutAccount,
  registerAccount,
  rotateRssToken as rotateRssTokenRequest,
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
  const hydrateError = ref<string | null>(null);
  const loading = ref<boolean>(false);

  let hydratePromise: Promise<void> | null = null;
  let unauthorizedRedirectHandler: (() => void) | null = null;
  let isExplicitLogout = false;

  const isAuthenticated = computed<boolean>(() => Boolean(token.value && user.value));
  const isAdmin = computed<boolean>(() => user.value?.role === 'admin');
  const hasTransientHydrateError = computed<boolean>(() =>
    Boolean(token.value && !user.value && hydrateError.value),
  );
  const userInitial = computed<string>(() => {
    const name = user.value?.display_name?.trim();
    if (name) return name.slice(0, 1).toUpperCase();
    const email = user.value?.email?.trim();
    if (email) return email.slice(0, 1).toUpperCase();
    return 'U';
  });
  const planTierLabel = computed<string>(() =>
    user.value?.plan_tier === 'pro' ? '专业版' : '公测免费版',
  );

  function clearSessionState(): void {
    token.value = null;
    user.value = null;
    quotas.value = [];
    unreadCount.value = 0;
    radarCount.value = 0;
    radarLimit.value = 10;
    rssUrl.value = '';
    hydrateError.value = null;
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
      hydrateError.value = null;
      hydrated.value = true;
      return;
    }
    if (hydrated.value && user.value) {
      hydrateError.value = null;
      return;
    }
    if (hydratePromise) {
      return hydratePromise;
    }

    loading.value = true;
    hydrateError.value = null;
    hydratePromise = (async () => {
      try {
        await refreshMe();
        hydrateError.value = null;
        hydrated.value = true;
      } catch (err) {
        if (err instanceof ApiError && err.isUnauthorized) {
          clearSessionState();
          hydrated.value = true;
        } else {
          // Transient 5xx/network error: keep token so the user isn't falsely bounced to /login.
          hydrateError.value = formatApiErrorMessage(err, '暂时无法验证登录状态，请稍后重试');
        }
      } finally {
        loading.value = false;
        hydratePromise = null;
      }
    })();

    return hydratePromise;
  }

  async function applyAccessToken(nextToken: string): Promise<void> {
    const trimmed = nextToken.trim();
    if (!trimmed) return;
    token.value = trimmed;
    writeStoredToken(trimmed);
    hydrateError.value = null;
    hydrated.value = false;
    await hydrate();
  }

  async function applyAuthTokenPayload(authPayload: AuthTokenPayload): Promise<void> {
    token.value = authPayload.access_token;
    user.value = authPayload.user;
    writeStoredToken(authPayload.access_token);
    hydrateError.value = null;
    hydrated.value = true;
    try {
      await refreshMe();
    } catch {
      // Token update succeeded; supplemental profile refresh failure does not block navigation.
    }
  }

  async function login(payload: LoginRequest): Promise<void> {
    const authPayload = await loginAccount(payload);
    await applyAuthTokenPayload(authPayload);
  }

  async function register(payload: RegisterRequest): Promise<void> {
    const authPayload = await registerAccount(payload);
    await applyAuthTokenPayload(authPayload);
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
    await applyAuthTokenPayload(authPayload);
    return authPayload;
  }

  async function rotateRssToken(): Promise<RssTokenPayload> {
    const payload = await rotateRssTokenRequest();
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
    hydrateError,
    hasTransientHydrateError,
    loading,
    isAuthenticated,
    isAdmin,
    userInitial,
    planTierLabel,
    hydrate,
    applyAccessToken,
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
