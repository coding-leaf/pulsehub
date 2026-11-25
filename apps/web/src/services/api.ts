export const AUTH_TOKEN_STORAGE_KEY = 'pulsehub-access-token';

export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T | null;
  trace_id: string;
  timestamp: string;
}

export interface HealthPayload {
  service: string;
  status: string;
  version: string;
  env: string;
  nosql_mode: string;
}

export class ApiError extends Error {
  readonly status: number;
  readonly code?: number;

  constructor(message: string, status: number, code?: number) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }

  get isUnauthorized(): boolean {
    return this.status === 401 || this.code === 40101;
  }

  get isForbidden(): boolean {
    return this.status === 403 || this.code === 40301;
  }

  get isQuotaExceeded(): boolean {
    return this.code === 40302 || this.code === 42902;
  }

  get isNotFound(): boolean {
    return this.status === 404 || this.code === 40401;
  }

  get isRateLimited(): boolean {
    return (this.status === 429 && this.code !== 42902) || this.code === 42901;
  }

  get isAiBudgetOrUnavailable(): boolean {
    return this.status === 503 || this.code === 50301 || this.code === 50302;
  }

  get isTimeout(): boolean {
    return this.status === 504 || this.code === 50401;
  }
}

type TokenGetter = () => string | null;
type UnauthorizedHandler = () => void;

let tokenGetter: TokenGetter | null = null;
let unauthorizedHandler: UnauthorizedHandler | null = null;

export function configureApiAuth(options: {
  getToken?: TokenGetter;
  onUnauthorized?: UnauthorizedHandler;
}): void {
  if (options.getToken) {
    tokenGetter = options.getToken;
  }
  if (options.onUnauthorized) {
    unauthorizedHandler = options.onUnauthorized;
  }
}

export function getAccessToken(): string | null {
  const fromGetter = tokenGetter?.();
  if (fromGetter) return fromGetter;
  if (typeof window === 'undefined') return null;
  try {
    return window.localStorage.getItem(AUTH_TOKEN_STORAGE_KEY);
  } catch {
    return null;
  }
}

async function sendEnvelopeRequest<T>(url: string, init: RequestInit = {}): Promise<ApiResponse<T>> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) {
    headers.set('Accept', 'application/json');
  }
  if (init.body && typeof init.body === 'string' && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  const token = getAccessToken();
  const sentBearer = Boolean(token) && !headers.has('Authorization');
  if (sentBearer && token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const response = await fetch(url, { ...init, headers });
  const contentType = response.headers.get('content-type') ?? '';
  let envelope: ApiResponse<T> | null = null;

  if (contentType.includes('application/json')) {
    try {
      envelope = (await response.json()) as ApiResponse<T>;
    } catch {
      envelope = null;
    }
  }

  if (response.status === 401 || envelope?.code === 40101) {
    if (sentBearer) {
      unauthorizedHandler?.();
    }
    const message = envelope?.message || '登录状态已失效，请重新登录';
    throw new ApiError(message, response.status, envelope?.code ?? 40101);
  }

  if (!response.ok) {
    const message = envelope?.message || `HTTP ${response.status}`;
    throw new ApiError(message, response.status, envelope?.code);
  }

  if (!envelope || envelope.code !== 0) {
    throw new ApiError(
      envelope?.message || `API code ${envelope?.code ?? 'invalid'}`,
      response.status,
      envelope?.code,
    );
  }

  return envelope;
}

export async function requestApi<T>(url: string, init: RequestInit = {}): Promise<T> {
  const envelope = await sendEnvelopeRequest<T>(url, init);
  if (envelope.data === null || envelope.data === undefined) {
    throw new ApiError(envelope.message || '响应数据为空', 200, envelope.code);
  }
  return envelope.data;
}

export async function requestVoid(url: string, init: RequestInit = {}): Promise<void> {
  await sendEnvelopeRequest<unknown>(url, init);
}

export function formatApiErrorMessage(err: unknown, fallback: string): string {
  if (!(err instanceof ApiError)) {
    return err instanceof Error && err.message ? err.message : fallback;
  }

  if (err.isRateLimited) {
    return '操作过于频繁，请稍后再试';
  }
  if (err.isQuotaExceeded) {
    return '今日配额已达上限，请明日再试或调整规则';
  }
  if (err.isTimeout) {
    return 'AI 分析耗时较长，请稍后重试';
  }
  if (err.isAiBudgetOrUnavailable) {
    return 'AI 服务当前忙碌或今日公共预算已达上限，请稍后再试';
  }
  if (err.isUnauthorized) {
    return '登录状态已失效，请重新登录';
  }
  if (err.isForbidden) {
    return '当前账号暂无权限执行此操作';
  }

  const raw = err.message.trim();
  if (!raw || raw.startsWith('HTTP ')) {
    return fallback;
  }
  return raw;
}

export async function fetchHealth(): Promise<HealthPayload> {
  return requestApi<HealthPayload>('/api/v1/health');
}
