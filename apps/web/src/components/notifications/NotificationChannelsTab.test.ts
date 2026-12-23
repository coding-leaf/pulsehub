// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, h, nextTick, type App } from 'vue';
import NotificationChannelsTab from '@/components/notifications/NotificationChannelsTab.vue';
import { useAuthStore } from '@/stores/auth';
import type { NotificationChannelItem } from '@/types/notifications';

const CHANNELS_FIXTURE: NotificationChannelItem[] = [
  {
    channel_config_id: 'nch_in_app',
    channel_type: 'in_app',
    label: '站内消息',
    target_masked: 'inbox',
    enabled: true,
    verified: true,
    created_at: '2026-12-01T00:00:00Z',
  },
  {
    channel_config_id: 'nch_email_1',
    channel_type: 'email',
    label: '个人邮箱',
    target_masked: 'a***@example.com',
    enabled: true,
    verified: true,
    created_at: '2026-12-02T00:00:00Z',
    push_mode: 'digest_only',
    digest_frequency: 'daily',
    digest_time: '08:30',
    daily_push_limit: null,
    quiet_hours_enabled: false,
    quiet_start: '22:00',
    quiet_end: '08:00',
  },
  {
    channel_config_id: 'nch_feishu_1',
    channel_type: 'feishu',
    label: '研发群飞书',
    target_masked: 'https://open.feishu.cn/***',
    enabled: true,
    verified: true,
    created_at: '2026-12-03T00:00:00Z',
    push_mode: 'realtime',
    digest_frequency: 'daily',
    digest_time: '08:30',
    daily_push_limit: 10,
    quiet_hours_enabled: true,
    quiet_start: '22:00',
    quiet_end: '08:00',
  },
  {
    channel_config_id: 'nch_ding_paused',
    channel_type: 'dingtalk',
    label: '暂停钉钉',
    target_masked: 'https://oapi.dingtalk.com/***',
    enabled: false,
    verified: false,
    created_at: '2026-12-04T00:00:00Z',
    push_mode: 'realtime',
    digest_frequency: 'daily',
    digest_time: '08:30',
  },
];

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_nch_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

describe('NotificationChannelsTab', () => {
  let container: HTMLDivElement;
  let app: App<Element> | null = null;
  const fetchMock = vi.fn<typeof fetch>();

  function mountTab() {
    const feedbacks: Array<{ type: 'success' | 'error'; text: string }> = [];
    const pinia = createPinia();
    setActivePinia(pinia);
    const authStore = useAuthStore();
    authStore.token = 'tok_test';
    authStore.user = {
      user_id: 'u_1',
      email: 'a@example.com',
      display_name: 'Tester',
      role: 'user',
      plan_tier: 'beta_free',
      preferred_channels: [],
      email_verified: true,
      created_at: '2026-12-01T00:00:00Z',
    };
    authStore.rssUrl = 'https://pulse.example.com/rss/abc';

    app = createApp({
      render: () =>
        h(NotificationChannelsTab, {
          onFeedback: (payload: { type: 'success' | 'error'; text: string }) => {
            feedbacks.push(payload);
          },
        }),
    });
    app.use(pinia);
    app.mount(container);
    return { el: container, feedbacks };
  }

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    if (app) {
      app.unmount();
      app = null;
    }
    container?.remove();
    document.body.innerHTML = '';
    vi.unstubAllGlobals();
  });

  it('auto-presets digest_only for email and realtime for feishu, and sends all policy fields on create', async () => {
    let postedBody: Record<string, unknown> | undefined;
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/notification-channels' && method === 'GET') {
        return jsonEnvelope(CHANNELS_FIXTURE.map((c) => ({ ...c })));
      }
      if (url === '/api/v1/notification-channels' && method === 'POST') {
        postedBody = JSON.parse(String(init?.body)) as Record<string, unknown>;
        return jsonEnvelope({
          channel_config_id: 'nch_email_new',
          channel_type: postedBody.channel_type,
          label: postedBody.label || '',
          target_masked: 'b***@example.com',
          enabled: true,
          verified: false,
          created_at: '2026-12-23T12:00:00Z',
          push_mode: postedBody.push_mode,
          digest_frequency: postedBody.digest_frequency,
          digest_time: postedBody.digest_time,
          daily_push_limit: postedBody.daily_push_limit ?? null,
          quiet_hours_enabled: postedBody.quiet_hours_enabled,
          quiet_start: postedBody.quiet_start,
          quiet_end: postedBody.quiet_end,
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { el } = mountTab();
    await flushPromises();

    // Default create channel type is feishu -> realtime mode pressed
    expect(
      el.querySelector('[data-testid="create-mode-realtime"]')?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(el.querySelector('[data-testid="create-daily-limit"]')).not.toBeNull();

    // Switch to email -> auto-preset digest_only
    el.querySelector<HTMLButtonElement>('[data-testid="create-channel-type-email"]')?.click();
    await nextTick();
    expect(
      el.querySelector('[data-testid="create-mode-digest_only"]')?.getAttribute('aria-pressed'),
    ).toBe('true');
    expect(el.querySelector('[data-testid="create-freq-weekdays"]')).not.toBeNull();

    // Switch back to feishu -> auto-preset realtime
    el.querySelector<HTMLButtonElement>('[data-testid="create-channel-type-feishu"]')?.click();
    await nextTick();
    expect(
      el.querySelector('[data-testid="create-mode-realtime"]')?.getAttribute('aria-pressed'),
    ).toBe('true');

    // Switch back to email, choose weekdays + 09:00 and submit
    el.querySelector<HTMLButtonElement>('[data-testid="create-channel-type-email"]')?.click();
    await nextTick();
    el.querySelector<HTMLButtonElement>('[data-testid="create-freq-weekdays"]')?.click();
    const timeInput = el.querySelector<HTMLInputElement>('[data-testid="create-digest-time"]')!;
    timeInput.value = '09:00';
    timeInput.dispatchEvent(new Event('input'));

    const targetInput = el.querySelector<HTMLInputElement>('#channel-target')!;
    targetInput.value = 'boss@example.com';
    targetInput.dispatchEvent(new Event('input'));
    await nextTick();

    el.querySelector<HTMLFormElement>('form')?.dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(postedBody).toBeDefined();
    expect(postedBody?.channel_type).toBe('email');
    expect(postedBody?.target).toBe('boss@example.com');
    expect(postedBody?.push_mode).toBe('digest_only');
    expect(postedBody?.digest_frequency).toBe('weekdays');
    expect(postedBody?.digest_time).toBe('09:00');
    expect(postedBody?.quiet_hours_enabled).toBe(false);
    expect(postedBody?.quiet_start).toBe('22:00');
    expect(postedBody?.quiet_end).toBe('08:00');
  });

  it('edits channel policy inline including clear_daily_push_limit and digest_frequency', async () => {
    const patchBodies: Array<{ id: string; body: Record<string, unknown> }> = [];
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/notification-channels' && method === 'GET') {
        return jsonEnvelope(CHANNELS_FIXTURE.map((c) => ({ ...c })));
      }
      if (url.startsWith('/api/v1/notification-channels/') && method === 'PATCH') {
        const id = decodeURIComponent(url.split('/').pop()!);
        const body = JSON.parse(String(init?.body)) as Record<string, unknown>;
        patchBodies.push({ id, body });
        const existing = CHANNELS_FIXTURE.find((c) => c.channel_config_id === id)!;
        return jsonEnvelope({
          ...existing,
          ...body,
          daily_push_limit: body.clear_daily_push_limit
            ? null
            : (body.daily_push_limit ?? existing.daily_push_limit),
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { el, feedbacks } = mountTab();
    await flushPromises();

    // Policy badges displayed cleanly
    expect(el.querySelector('[data-testid="channel-policy-badge-nch_email_1"]')?.textContent).toContain(
      '定时汇总 · 每天 08:30',
    );
    expect(el.querySelector('[data-testid="channel-policy-badge-nch_feishu_1"]')?.textContent).toContain(
      '实时推送 · 每日上限 10 条 · 22:00–08:00 免打扰',
    );

    // Edit feishu: clear daily_push_limit and save
    el.querySelector<HTMLButtonElement>('[data-testid="channel-policy-toggle-nch_feishu_1"]')?.click();
    await nextTick();
    const limitInput = el.querySelector<HTMLInputElement>(
      '[data-testid="edit-nch_feishu_1-daily-limit"]',
    )!;
    expect(limitInput.value).toBe('10');
    limitInput.value = '';
    limitInput.dispatchEvent(new Event('input'));
    await nextTick();

    el.querySelector<HTMLButtonElement>('[data-testid="channel-policy-save-nch_feishu_1"]')?.click();
    await flushPromises();

    expect(patchBodies).toHaveLength(1);
    expect(patchBodies[0]?.id).toBe('nch_feishu_1');
    expect(patchBodies[0]?.body.clear_daily_push_limit).toBe(true);
    expect(patchBodies[0]?.body.daily_push_limit).toBeUndefined();
    expect(feedbacks[0]?.type).toBe('success');

    // Edit email: switch frequency to weekly_monday and save
    el.querySelector<HTMLButtonElement>('[data-testid="channel-policy-toggle-nch_email_1"]')?.click();
    await nextTick();
    el.querySelector<HTMLButtonElement>(
      '[data-testid="edit-nch_email_1-freq-weekly_monday"]',
    )?.click();
    await nextTick();
    el.querySelector<HTMLButtonElement>('[data-testid="channel-policy-save-nch_email_1"]')?.click();
    await flushPromises();

    expect(patchBodies).toHaveLength(2);
    expect(patchBodies[1]?.id).toBe('nch_email_1');
    expect(patchBodies[1]?.body.digest_frequency).toBe('weekly_monday');
    expect(
      el.querySelector('[data-testid="channel-policy-badge-nch_email_1"]')?.textContent,
    ).toContain('定时汇总 · 每周一 08:30');
  });

  it('triggers sendChannelDigestNow for enabled channels and disables it for paused channels', async () => {
    const calledUrls: string[] = [];
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input);
      const method = (init?.method ?? 'GET').toUpperCase();
      if (url === '/api/v1/notification-channels' && method === 'GET') {
        return jsonEnvelope(CHANNELS_FIXTURE.map((c) => ({ ...c })));
      }
      if (url.endsWith('/digest-now') && method === 'POST') {
        calledUrls.push(url);
        return jsonEnvelope({
          delivered: true,
          event_count: 4,
          radar_count: 2,
          message: '已发送 2 个雷达共 4 条事件汇总',
        });
      }
      throw new Error(`Unexpected fetch: ${method} ${url}`);
    });

    const { el, feedbacks } = mountTab();
    await flushPromises();

    const pausedBtn = el.querySelector<HTMLButtonElement>(
      '[data-testid="channel-digest-now-nch_ding_paused"]',
    )!;
    expect(pausedBtn.disabled).toBe(true);

    const emailBtn = el.querySelector<HTMLButtonElement>(
      '[data-testid="channel-digest-now-nch_email_1"]',
    )!;
    expect(emailBtn.disabled).toBe(false);
    emailBtn.click();
    await flushPromises();

    expect(calledUrls).toEqual(['/api/v1/notification-channels/nch_email_1/digest-now']);
    expect(feedbacks).toEqual([
      { type: 'success', text: '已发送 2 个雷达共 4 条事件汇总' },
    ]);
  });
});
