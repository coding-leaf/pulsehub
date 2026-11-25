import { requestApi } from '@/services/api';
import type {
  AdminOverviewPayload,
  AuthMePayload,
  AuthTokenPayload,
  LoginRequest,
  RegisterRequest,
  RssTokenPayload,
} from '@/types/auth';

export async function registerAccount(payload: RegisterRequest): Promise<AuthTokenPayload> {
  return requestApi<AuthTokenPayload>('/api/v1/auth/register', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function loginAccount(payload: LoginRequest): Promise<AuthTokenPayload> {
  return requestApi<AuthTokenPayload>('/api/v1/auth/login', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function fetchAuthMe(): Promise<AuthMePayload> {
  return requestApi<AuthMePayload>('/api/v1/auth/me');
}

export async function rotateRssTokenApi(): Promise<RssTokenPayload> {
  return requestApi<RssTokenPayload>('/api/v1/auth/rss-token/rotate', {
    method: 'POST',
  });
}

export async function fetchAdminOverview(): Promise<AdminOverviewPayload> {
  return requestApi<AdminOverviewPayload>('/api/v1/admin/overview');
}
