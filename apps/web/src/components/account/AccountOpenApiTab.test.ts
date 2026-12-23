// @vitest-environment happy-dom
import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { createApp, defineComponent, h, nextTick, type App } from 'vue';
import AccountOpenApiTab from '@/components/account/AccountOpenApiTab.vue';
import {
  createDeveloperApiKey,
  executeOpenApiSandboxRequest,
  fetchDeveloperApiKeys,
  revokeDeveloperApiKey,
} from '@/services/openapi';
import type {
  ApiKeyItem,
  CreateApiKeyResponse,
  DeveloperApiKeyListResponse,
  OpenApiSandboxResult,
} from '@/types/openapi';

vi.mock('@/services/openapi', async (importOriginal) => {
  const actual = await importOriginal<typeof import('@/services/openapi')>();
  return {
    ...actual,
    fetchDeveloperApiKeys: vi.fn(),
    createDeveloperApiKey: vi.fn(),
    revokeDeveloperApiKey: vi.fn(),
    executeOpenApiSandboxRequest: vi.fn(),
  };
});

const ACTIVE_KEY: ApiKeyItem = {
  key_id: 'apk_111122223333',
  name: 'BI 数据看板',
  key_prefix: 'ph_live_abcd1234',
  key_masked: 'ph_live_abcd1234_****9f12',
  scopes: ['events:read', 'channels:read'],
  status: 'active',
  expires_at: '2027-03-23T12:00:00Z',
  last_used_at: '2026-12-23T10:00:00Z',
  request_count: 12,
  revoked_at: null,
  created_at: '2026-12-20T08:00:00Z',
};

const LIST_FIXTURE: DeveloperApiKeyListResponse = {
  active_key_count: 1,
  max_active_keys: 2,
  effective_plan_tier: 'beta_free',
  daily_quota_used: 12,
  daily_quota_limit: 500,
  available_scopes: ['events:read', 'channels:read', 'radars:read'],
  items: [ACTIVE_KEY],
};

const CREATED_FIXTURE: CreateApiKeyResponse = {
  api_key: 'ph_live_newkey99_supersecret001122334455',
  item: {
    key_id: 'apk_aaaabbbbcccc',
    name: '本地脚本',
    key_prefix: 'ph_live_newkey99',
    key_masked: 'ph_live_newkey99_****4455',
    scopes: ['events:read', 'channels:read'],
    status: 'active',
    expires_at: '2027-03-23T12:00:00Z',
    last_used_at: null,
    request_count: 0,
    revoked_at: null,
    created_at: '2026-12-23T12:00:00Z',
  },
};

const SANDBOX_RESULT_FIXTURE: OpenApiSandboxResult = {
  status: 200,
  ok: true,
  durationMs: 38,
  headers: {
    rateLimitLimit: '60',
    rateLimitRemaining: '58',
    rateLimitReset: '1766491260',
    quotaLimit: '500',
    quotaRemaining: '487',
    quotaReset: '1766534400',
    retryAfter: null,
  },
  rawText: JSON.stringify({ code: 0, data: { items: [{ channel_key: 'ai_tech' }] } }),
  parsedJson: { code: 0, data: { items: [{ channel_key: 'ai_tech' }] } },
  curlCommand:
    "curl -i -H 'X-API-Key: ph_live_newkey99_supersecret001122334455' -H 'Accept: application/json' 'http://localhost/api/v1/open/channels'",
};

const RouterLinkStub = defineComponent({
  props: {
    to: { type: [String, Object], required: true },
  },
  setup(props, { slots }) {
    const href = typeof props.to === 'string' ? props.to : '#';
    return () => h('a', { href }, slots.default?.());
  },
});

async function flushPromises(): Promise<void> {
  await Promise.resolve();
  await Promise.resolve();
  await nextTick();
  await new Promise((resolve) => setTimeout(resolve, 0));
  await nextTick();
}

function findButtonByText(root: ParentNode, text: string): HTMLButtonElement {
  const buttons = Array.from(root.querySelectorAll('button'));
  const target = buttons.find((btn) => btn.textContent?.trim() === text);
  if (!target) {
    throw new Error(`Button not found: ${text}`);
  }
  return target;
}

describe('AccountOpenApiTab', () => {
  let app: App | null = null;
  let container: HTMLDivElement;

  beforeEach(() => {
    vi.clearAllMocks();
    window.localStorage.clear();
    window.sessionStorage.clear();
    setActivePinia(createPinia());
    container = document.createElement('div');
    document.body.appendChild(container);
  });

  afterEach(() => {
    app?.unmount();
    app = null;
    container.remove();
  });

  it('renders summary strip, key list, and billing link when key cap is reached', async () => {
    vi.mocked(fetchDeveloperApiKeys).mockResolvedValueOnce({
      ...LIST_FIXTURE,
      active_key_count: 2,
      max_active_keys: 2,
      items: [ACTIVE_KEY, { ...ACTIVE_KEY, key_id: 'apk_222233334444', name: '导出任务' }],
    });

    app = createApp(AccountOpenApiTab);
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await flushPromises();

    const text = container.textContent ?? '';
    expect(text).toContain('2 / 2');
    expect(text).toContain('12 / 500');
    expect(text).toContain('公测免费版');
    expect(text).toContain('BI 数据看板');
    expect(text).toContain('ph_live_abcd1234_****9f12');
    expect(findButtonByText(container, '创建 API Key').disabled).toBe(true);
    const billingLink = container.querySelector('a[href="/account?tab=billing"]');
    expect(billingLink).not.toBeNull();
  });

  it('creates key, displays plaintext once, brings it to playground in memory only, and executes sandbox', async () => {
    const localSetSpy = vi.spyOn(Storage.prototype, 'setItem');

    vi.mocked(fetchDeveloperApiKeys)
      .mockResolvedValueOnce(LIST_FIXTURE)
      .mockResolvedValueOnce({
        ...LIST_FIXTURE,
        active_key_count: 2,
        items: [CREATED_FIXTURE.item, ACTIVE_KEY],
      })
      .mockResolvedValueOnce({
        ...LIST_FIXTURE,
        active_key_count: 2,
        daily_quota_used: 13,
        items: [{ ...CREATED_FIXTURE.item, request_count: 1 }, ACTIVE_KEY],
      });
    vi.mocked(createDeveloperApiKey).mockResolvedValueOnce(CREATED_FIXTURE);
    vi.mocked(executeOpenApiSandboxRequest).mockResolvedValueOnce(SANDBOX_RESULT_FIXTURE);

    app = createApp(AccountOpenApiTab);
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await flushPromises();

    // Open create modal
    findButtonByText(container, '创建 API Key').click();
    await flushPromises();

    const nameInput = document.body.querySelector<HTMLInputElement>('#api-key-name')!;
    nameInput.value = '本地脚本';
    nameInput.dispatchEvent(new Event('input'));
    await nextTick();

    document.body
      .querySelector('[role="dialog"] form')!
      .dispatchEvent(new Event('submit', { cancelable: true }));
    await flushPromises();

    expect(createDeveloperApiKey).toHaveBeenCalledWith({
      name: '本地脚本',
      scopes: ['events:read', 'channels:read'],
      expires_in_days: 90,
    });
    expect(document.body.textContent).toContain(CREATED_FIXTURE.api_key);
    expect(document.body.textContent).toContain('明文密钥仅本次展示一次');

    // Bring key into playground (in memory only)
    findButtonByText(document.body, '带入在线试跑器').click();
    await flushPromises();

    expect(document.body.querySelector('[role="dialog"]')).toBeNull();
    const sandboxKeyInput = container.querySelector<HTMLInputElement>('#openapi-sandbox-key')!;
    expect(sandboxKeyInput.value).toBe(CREATED_FIXTURE.api_key);
    expect(localSetSpy).not.toHaveBeenCalled();
    expect(window.localStorage.length).toBe(0);
    expect(window.sessionStorage.length).toBe(0);

    // Execute sandbox request
    findButtonByText(container, '发送请求').click();
    await flushPromises();

    expect(executeOpenApiSandboxRequest).toHaveBeenCalledWith({
      path: '/api/v1/open/channels',
      apiKey: CREATED_FIXTURE.api_key,
    });

    const text = container.textContent ?? '';
    expect(text).toContain('HTTP 200');
    expect(text).toContain('耗时 38 ms');
    expect(text).toContain('限流余量 58 / 60');
    expect(text).toContain('日配额余量 487 / 500');
    expect(text).toContain('ai_tech');
    expect(fetchDeveloperApiKeys).toHaveBeenCalledTimes(3);

    // Switch to Headers tab and cURL tab
    const headersTab = container.querySelector<HTMLButtonElement>(
      '#openapi-playground-tab-headers',
    )!;
    headersTab.click();
    await nextTick();
    expect(container.textContent).toContain('X-RateLimit-Remaining');
    expect(container.textContent).toContain('X-Quota-Limit');

    const curlTab = container.querySelector<HTMLButtonElement>('#openapi-playground-tab-curl')!;
    curlTab.click();
    await nextTick();
    expect(container.textContent).toContain("curl -i -H 'X-API-Key:");
  });

  it('opens revoke PhDialog, revokes key, and refreshes list', async () => {
    vi.mocked(fetchDeveloperApiKeys)
      .mockResolvedValueOnce(LIST_FIXTURE)
      .mockResolvedValueOnce({
        ...LIST_FIXTURE,
        active_key_count: 0,
        items: [{ ...ACTIVE_KEY, status: 'revoked', revoked_at: '2026-12-23T12:10:00Z' }],
      });
    vi.mocked(revokeDeveloperApiKey).mockResolvedValueOnce({
      ...ACTIVE_KEY,
      status: 'revoked',
      revoked_at: '2026-12-23T12:10:00Z',
    });

    app = createApp(AccountOpenApiTab);
    app.component('RouterLink', RouterLinkStub);
    app.mount(container);
    await flushPromises();

    findButtonByText(container, '吊销').click();
    await flushPromises();

    expect(document.body.querySelector('[role="dialog"]')?.textContent).toContain(
      '确认吊销 API Key？',
    );
    findButtonByText(document.body, '确认吊销').click();
    await flushPromises();

    expect(revokeDeveloperApiKey).toHaveBeenCalledWith('apk_111122223333');
    expect(fetchDeveloperApiKeys).toHaveBeenCalledTimes(2);
    expect(container.textContent).toContain('已吊销');
  });
});
