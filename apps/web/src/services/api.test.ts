import { describe, expect, it } from 'vitest';
import { ApiError, formatApiErrorMessage } from '@/services/api';

describe('ApiError', () => {
  it('treats 40302 quota exceeded as non-forbidden and quotaExceeded', () => {
    const err = new ApiError('quota exceeded', 403, 40302);
    expect(err.isForbidden).toBe(false);
    expect(err.isQuotaExceeded).toBe(true);
    expect(err.isSafetyBlocked).toBe(false);
  });

  it('treats 40303 safety blocked as non-forbidden and safetyBlocked', () => {
    const err = new ApiError('blocked', 403, 40303);
    expect(err.isForbidden).toBe(false);
    expect(err.isSafetyBlocked).toBe(true);
  });

  it('treats 40301 and generic 403 as forbidden', () => {
    expect(new ApiError('forbidden', 403, 40301).isForbidden).toBe(true);
    expect(new ApiError('forbidden', 403).isForbidden).toBe(true);
    expect(new ApiError('forbidden', 200, 40301).isForbidden).toBe(true);
  });

  it('treats 42901 and HTTP 429 as rate limited', () => {
    expect(new ApiError('too many requests', 429, 42901).isRateLimited).toBe(true);
    expect(new ApiError('too many requests', 200, 42901).isRateLimited).toBe(true);
    expect(new ApiError('too many requests', 429).isRateLimited).toBe(true);
    expect(new ApiError('ok', 200, 0).isRateLimited).toBe(false);
  });
});

describe('formatApiErrorMessage', () => {
  const fallback = '操作失败，请稍后重试';

  it('translates 401 invalid email or password separately from session expired', () => {
    const loginErr = new ApiError('Invalid email or password', 401, 40101);
    expect(formatApiErrorMessage(loginErr, fallback)).toBe('邮箱或密码错误，请重新输入');

    const expiredErr = new ApiError('Token expired', 401, 40101);
    expect(formatApiErrorMessage(expiredErr, fallback)).toBe('登录状态已失效，请重新登录');
  });

  it('translates email_code errors into friendly Chinese copy', () => {
    const err = new ApiError('Invalid email_code provided', 400, 40001);
    expect(formatApiErrorMessage(err, fallback)).toBe('验证码无效或已过期，请重新获取');
  });

  it('sanitizes internal exception strings and raw HTTP errors', () => {
    expect(
      formatApiErrorMessage(new ApiError('NullPointerException at Foo.java:42', 500), fallback),
    ).toBe(fallback);
    expect(
      formatApiErrorMessage(new ApiError('系统异常 NullPointerException', 500), fallback),
    ).toBe(fallback);
    expect(formatApiErrorMessage(new ApiError('MailSender 发送失败', 500), fallback)).toBe(
      fallback,
    );
    expect(formatApiErrorMessage(new ApiError('HTTP 502', 502), fallback)).toBe(fallback);
    expect(formatApiErrorMessage(new ApiError('API code 50001', 200, 50001), fallback)).toBe(
      fallback,
    );
    expect(formatApiErrorMessage(new Error('java.lang.IllegalStateException'), fallback)).toBe(
      fallback,
    );
  });

  it('preserves safe Chinese messages and handles rate limit lockouts', () => {
    expect(formatApiErrorMessage(new ApiError('雷达名称已存在', 400, 40001), fallback)).toBe(
      '雷达名称已存在',
    );
    expect(formatApiErrorMessage(new ApiError('Account locked', 429, 42901), fallback)).toBe(
      '连续输错密码次数过多，账号已临时锁定 15 分钟，请稍后再试或使用忘记密码',
    );
  });
});
