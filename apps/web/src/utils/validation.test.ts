import { describe, expect, it } from 'vitest';
import { OTP_PATTERN, isValidEmail, isValidNewPassword } from '@/utils/validation';

describe('isValidEmail', () => {
  it('accepts valid emails with surrounding whitespace', () => {
    expect(isValidEmail('user@example.com')).toBe(true);
    expect(isValidEmail('  alice.dev+tag@pulsehub.cn  ')).toBe(true);
  });

  it('rejects malformed email addresses', () => {
    expect(isValidEmail('')).toBe(false);
    expect(isValidEmail('plain-text')).toBe(false);
    expect(isValidEmail('user@')).toBe(false);
    expect(isValidEmail('@example.com')).toBe(false);
    expect(isValidEmail('user@example')).toBe(false);
    expect(isValidEmail('user name@example.com')).toBe(false);
  });
});

describe('isValidNewPassword', () => {
  it('accepts 8 to 72 char passwords containing letters and digits', () => {
    expect(isValidNewPassword('abc12345')).toBe(true);
    expect(isValidNewPassword('A'.repeat(71) + '9')).toBe(true);
  });

  it('rejects too short, too long, letter-only, or digit-only passwords', () => {
    expect(isValidNewPassword('abc1234')).toBe(false);
    expect(isValidNewPassword('a'.repeat(72) + '1')).toBe(false);
    expect(isValidNewPassword('abcdefgh')).toBe(false);
    expect(isValidNewPassword('12345678')).toBe(false);
  });
});

describe('OTP_PATTERN', () => {
  it('matches exactly 6 digits', () => {
    expect(OTP_PATTERN.test('000000')).toBe(true);
    expect(OTP_PATTERN.test('123456')).toBe(true);
    expect(OTP_PATTERN.test('12345')).toBe(false);
    expect(OTP_PATTERN.test('1234567')).toBe(false);
    expect(OTP_PATTERN.test('12345a')).toBe(false);
  });
});
