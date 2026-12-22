export const AUTH_TOKEN_STORAGE_KEY = 'pulsehub-access-token';

export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T | null;
  trace_id: string;
  timestamp: string;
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
    return (
      (this.status === 403 && this.code !== 40302 && this.code !== 40303) || this.code === 40301
    );
  }

  get isQuotaExceeded(): boolean {
    return this.code === 40302;
  }

  get isSafetyBlocked(): boolean {
    return this.code === 40303;
  }

  get isNotFound(): boolean {
    return this.status === 404 || this.code === 40401;
  }

  get isRateLimited(): boolean {
    return this.status === 429 || this.code === 42901;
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

async function parseErrorEnvelope(
  response: Response,
): Promise<{ code?: number; message?: string } | null> {
  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('application/json')) {
    return null;
  }
  try {
    return (await response.json()) as { code?: number; message?: string };
  } catch {
    return null;
  }
}

export async function sendAuthorizedFetch(url: string, init: RequestInit = {}): Promise<Response> {
  const headers = new Headers(init.headers);
  if (init.body && typeof init.body === 'string' && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }

  const token = getAccessToken();
  const sentBearer = Boolean(token) && !headers.has('Authorization');
  if (sentBearer && token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const response = await fetch(url, { ...init, headers });

  if (response.status === 401) {
    const envelope = await parseErrorEnvelope(response);
    if (sentBearer) {
      unauthorizedHandler?.();
    }
    const message = envelope?.message || '登录状态已失效，请重新登录';
    throw new ApiError(message, response.status, envelope?.code ?? 40101);
  }

  return response;
}

async function sendEnvelopeRequest<T>(
  url: string,
  init: RequestInit = {},
): Promise<ApiResponse<T>> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) {
    headers.set('Accept', 'application/json');
  }

  const sentBearer = Boolean(getAccessToken()) && !headers.has('Authorization');
  const response = await sendAuthorizedFetch(url, { ...init, headers });
  const envelope = (await parseErrorEnvelope(response)) as ApiResponse<T> | null;

  if (envelope?.code === 40101) {
    if (sentBearer) {
      unauthorizedHandler?.();
    }
    const message = envelope.message || '登录状态已失效，请重新登录';
    throw new ApiError(message, response.status, envelope.code);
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

export async function requestText(
  url: string,
  accept = 'text/plain',
  init: RequestInit = {},
): Promise<string> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) {
    headers.set('Accept', accept);
  }

  const response = await sendAuthorizedFetch(url, { ...init, headers });
  if (!response.ok) {
    const envelope = await parseErrorEnvelope(response);
    throw new ApiError(
      envelope?.message || `HTTP ${response.status}`,
      response.status,
      envelope?.code,
    );
  }

  return response.text();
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

const CJK_CHAR_RE = /[\u4e00-\u9fff]/;

function translateKnownEnglishError(raw: string): string | null {
  const lower = raw.toLowerCase();

  if (
    lower.includes('failed to fetch') ||
    lower.includes('networkerror') ||
    lower.includes('load failed') ||
    lower.includes('network request failed') ||
    lower.includes('fetch failed')
  ) {
    return '网络连接异常，请检查网络后重试';
  }
  if (lower.includes('email already registered')) {
    return '该邮箱已被注册，请直接登录或更换邮箱';
  }
  if (lower.includes('invalid email or password') || lower.includes('invalid credentials')) {
    return '邮箱或密码错误，请重新输入';
  }
  if (
    lower.includes('current password') &&
    (lower.includes('incorrect') || lower.includes('invalid') || lower.includes('wrong'))
  ) {
    return '当前密码不正确，请重新输入';
  }
  if (
    lower.includes('password') &&
    (lower.includes('same') ||
      lower.includes('identical') ||
      lower.includes('different') ||
      lower.includes('differ'))
  ) {
    return '新密码不能与当前密码相同';
  }
  if (lower.includes('display_name') || lower.includes('displayname')) {
    return '昵称长度需在 1–40 个字符之间';
  }
  if (
    lower.includes('email_code') ||
    lower.includes('6-digit') ||
    lower.includes('verification code') ||
    lower.includes('otp')
  ) {
    return '验证码无效或已过期，请重新获取';
  }
  if (lower.includes('turnstile') || lower.includes('captcha')) {
    return '人机验证未通过，请刷新后重试';
  }
  if (lower.includes('webhook')) {
    if (lower.includes('https')) return '仅支持 https:// 开头的安全机器人地址';
    if (lower.includes('allowlist') || lower.includes('not allowed')) {
      return '该机器人地址不在官方支持列表中，请核对后重试';
    }
    if (lower.includes('private') || lower.includes('loopback') || lower.includes('reserved')) {
      return '不支持内网或本地地址，请填写官方群机器人地址';
    }
    return '推送地址格式有误或暂时不可达，请核对后重试';
  }
  if (lower.includes('radar') && lower.includes('not found')) {
    return '未找到该雷达规则，可能已被删除';
  }
  if (lower.includes('event') && (lower.includes('not found') || lower.includes('unavailable'))) {
    return '该事件暂不可查看或已下线';
  }
  if (lower.includes('no passed events')) {
    return '暂未找到足够的相关报道';
  }
  if (lower.includes('blocked by safety')) {
    return '当前问题超出资讯客观整理范围，暂不支持回答';
  }
  if (lower.includes('daily ai budget') || lower.includes('budget limit')) {
    return '服务当前繁忙，请稍后再试';
  }
  if (
    lower.includes('question') &&
    (lower.includes('length') || lower.includes('size') || lower.includes('between'))
  ) {
    return '问题长度需在 2–300 字之间';
  }
  if (
    lower.includes('password') &&
    (lower.includes('length') ||
      lower.includes('size') ||
      lower.includes('between') ||
      lower.includes('letter') ||
      lower.includes('digit') ||
      lower.includes('number') ||
      lower.includes('weak'))
  ) {
    return '密码需为 8–72 位，且同时包含英文字母和数字';
  }
  if (
    lower.includes('must not be blank') ||
    lower.includes('must not be null') ||
    lower.includes('must be a well-formed email') ||
    lower.includes('invalid request')
  ) {
    return '请检查输入内容格式后重试';
  }

  return null;
}

const UNSAFE_BACKEND_DETAIL_RE = /Exception|Sender|HTTP \d{3}/;

function isSafeChineseMessage(raw: string): boolean {
  return CJK_CHAR_RE.test(raw) && !UNSAFE_BACKEND_DETAIL_RE.test(raw);
}

export interface FormatApiErrorOptions {
  unauthorized?: string;
  forbidden?: string;
  quotaExceeded?: string;
  safetyBlocked?: string;
  rateLimited?: string;
  timeout?: string;
  unavailable?: string;
  notFound?: string;
  match?: (err: ApiError, lowerMessage: string) => string | null | undefined;
}

export function formatApiErrorMessage(
  err: unknown,
  fallback: string,
  options?: FormatApiErrorOptions,
): string {
  if (!(err instanceof ApiError)) {
    if (err instanceof Error && err.message) {
      const raw = err.message.trim();
      const translated = translateKnownEnglishError(raw);
      if (translated) return translated;
      if (isSafeChineseMessage(raw)) {
        return raw;
      }
    }
    return fallback;
  }

  const raw = err.message.trim();
  const lower = raw.toLowerCase();

  const customMatch = options?.match?.(err, lower);
  if (customMatch) {
    return customMatch;
  }

  if (err.isRateLimited) {
    if (lower.includes('locked')) {
      return '连续输错密码次数过多，账号已临时锁定 15 分钟，请稍后再试或使用忘记密码';
    }
    return options?.rateLimited ?? '操作过于频繁，请稍后再试';
  }
  if (err.isQuotaExceeded) {
    return options?.quotaExceeded ?? '今日次数已达上限，请明天再试或调整规则';
  }
  if (err.isSafetyBlocked) {
    return options?.safetyBlocked ?? '当前问题超出资讯客观整理范围，暂不支持回答';
  }
  if (err.isTimeout) {
    return options?.timeout ?? '请求处理耗时较长，请稍后重试';
  }
  if (err.isAiBudgetOrUnavailable) {
    return options?.unavailable ?? '服务当前繁忙，请稍后再试';
  }
  if (err.isUnauthorized) {
    const authTranslated = raw ? translateKnownEnglishError(raw) : null;
    if (authTranslated) {
      return authTranslated;
    }
    if (options?.unauthorized) {
      return options.unauthorized;
    }
    if (isSafeChineseMessage(raw)) {
      return raw;
    }
    return '登录状态已失效，请重新登录';
  }
  if (err.isForbidden) {
    return options?.forbidden ?? '当前账号暂无权限执行此操作';
  }
  if (err.isNotFound && options?.notFound) {
    return options.notFound;
  }

  if (!raw || raw.startsWith('HTTP ') || raw.startsWith('API code ')) {
    return fallback;
  }

  const translated = translateKnownEnglishError(raw);
  if (translated) {
    return translated;
  }

  if (isSafeChineseMessage(raw)) {
    return raw;
  }

  return fallback;
}
