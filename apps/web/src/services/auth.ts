import { requestApi } from '@/services/api';
import type {
  AdminOverviewPayload,
  AuthConfigPayload,
  AuthMePayload,
  AuthTokenPayload,
  ChangePasswordRequest,
  LoginRequest,
  LogoutRequest,
  LogoutResponse,
  RegisterRequest,
  ResetPasswordRequest,
  ResetPasswordResponse,
  RssTokenPayload,
  SendEmailCodeRequest,
  SendEmailCodeResponse,
  UpdateProfileRequest,
  UserProfile,
} from '@/types/auth';

export async function fetchAuthConfig(): Promise<AuthConfigPayload> {
  return requestApi<AuthConfigPayload>('/api/v1/auth/config');
}

export async function sendEmailCode(payload: SendEmailCodeRequest): Promise<SendEmailCodeResponse> {
  return requestApi<SendEmailCodeResponse>('/api/v1/auth/email-code/send', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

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

export async function resetPasswordAccount(
  payload: ResetPasswordRequest,
): Promise<ResetPasswordResponse> {
  return requestApi<ResetPasswordResponse>('/api/v1/auth/password/reset', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function changePasswordAccount(
  payload: ChangePasswordRequest,
): Promise<AuthTokenPayload> {
  return requestApi<AuthTokenPayload>('/api/v1/auth/password/change', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function logoutAccount(payload: LogoutRequest = {}): Promise<LogoutResponse> {
  return requestApi<LogoutResponse>('/api/v1/auth/logout', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateUserProfile(payload: UpdateProfileRequest): Promise<UserProfile> {
  return requestApi<UserProfile>('/api/v1/auth/profile', {
    method: 'PATCH',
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
