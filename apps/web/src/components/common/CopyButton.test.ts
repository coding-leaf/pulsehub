// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, nextTick, type App } from 'vue';
import CopyButton from '@/components/common/CopyButton.vue';

function mountCopyButton(props: {
  text: string;
  label?: string;
  copiedLabel?: string;
  variant?: 'secondary' | 'primary' | 'ghost';
  disabled?: boolean;
}) {
  const container = document.createElement('div');
  document.body.appendChild(container);
  const onCopied = vi.fn();
  const onError = vi.fn();
  const app: App = createApp(CopyButton, {
    ...props,
    onCopied,
    onError,
  });
  app.mount(container);
  return {
    container,
    app,
    onCopied,
    onError,
    button: () => container.querySelector('button')!,
    unmount: () => {
      app.unmount();
      container.remove();
    },
  };
}

describe('CopyButton', () => {
  const writeTextMock = vi.fn<(text: string) => Promise<void>>();

  beforeEach(() => {
    vi.useFakeTimers();
    writeTextMock.mockReset();
    Object.defineProperty(navigator, 'clipboard', {
      configurable: true,
      value: { writeText: writeTextMock },
    });
  });

  afterEach(() => {
    vi.useRealTimers();
    document.body.innerHTML = '';
  });

  it('copies text, shows 已复制 feedback for 2 seconds, and resets', async () => {
    writeTextMock.mockResolvedValueOnce(undefined);
    const view = mountCopyButton({ text: 'PH-PRO-AAAA-BBBB-CCCC', label: '复制兑换码' });

    expect(view.button().textContent?.trim()).toBe('复制兑换码');
    expect(view.button().getAttribute('data-copied')).toBe('false');

    view.button().click();
    await Promise.resolve();
    await nextTick();

    expect(writeTextMock).toHaveBeenCalledWith('PH-PRO-AAAA-BBBB-CCCC');
    expect(view.onCopied).toHaveBeenCalledWith('PH-PRO-AAAA-BBBB-CCCC');
    expect(view.button().textContent?.trim()).toBe('已复制');
    expect(view.button().getAttribute('data-copied')).toBe('true');

    vi.advanceTimersByTime(2000);
    await nextTick();

    expect(view.button().textContent?.trim()).toBe('复制兑换码');
    expect(view.button().getAttribute('data-copied')).toBe('false');
    view.unmount();
  });

  it('emits error event when clipboard write fails', async () => {
    writeTextMock.mockRejectedValueOnce(new Error('Permission denied'));
    const view = mountCopyButton({ text: 'secret-code' });

    view.button().click();
    await Promise.resolve();
    await Promise.resolve();
    await nextTick();

    expect(view.onError).toHaveBeenCalledTimes(1);
    expect(view.button().getAttribute('data-copied')).toBe('false');
    view.unmount();
  });

  it('disables button when text is empty', () => {
    const view = mountCopyButton({ text: '' });
    expect(view.button().disabled).toBe(true);
    view.unmount();
  });
});
