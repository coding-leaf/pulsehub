export const EMAIL_PATTERN = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;
export const OTP_PATTERN = /^\d{6}$/;

const PASSWORD_LETTER_PATTERN = /[A-Za-z]/;
const PASSWORD_DIGIT_PATTERN = /[0-9]/;

export const PASSWORD_POLICY_MESSAGE = '密码需为 8–72 位，且同时包含英文字母和数字';

export function isValidEmail(value: string): boolean {
  return EMAIL_PATTERN.test(value.trim());
}

export function isValidNewPassword(value: string): boolean {
  return (
    value.length >= 8 &&
    value.length <= 72 &&
    PASSWORD_LETTER_PATTERN.test(value) &&
    PASSWORD_DIGIT_PATTERN.test(value)
  );
}
