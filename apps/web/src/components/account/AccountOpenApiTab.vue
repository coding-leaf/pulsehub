<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue';
import CopyButton from '@/components/common/CopyButton.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import OpenApiPlayground from '@/components/account/OpenApiPlayground.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  createDeveloperApiKey,
  fetchDeveloperApiKeys,
  revokeDeveloperApiKey,
} from '@/services/openapi';
import type {
  ApiKeyItem,
  ApiKeyScope,
  DeveloperApiKeyListResponse,
} from '@/types/openapi';
import { formatDateTime } from '@/utils/format';

interface ScopeOption {
  scope: ApiKeyScope;
  label: string;
  description: string;
}

const SCOPE_META: ReadonlyArray<ScopeOption> = [
  { scope: 'events:read', label: '事件只读', description: '查询已过审热点事件列表与详情' },
  { scope: 'channels:read', label: '频道只读', description: '获取频道键名与显示名称字典' },
  { scope: 'radars:read', label: '雷达只读', description: '读取个人追踪雷达配置列表' },
];

const EXPIRY_OPTIONS: ReadonlyArray<{ label: string; value: number | null }> = [
  { label: '永不过期', value: null },
  { label: '30 天', value: 30 },
  { label: '90 天', value: 90 },
  { label: '365 天', value: 365 },
];

const payload = ref<DeveloperApiKeyListResponse | null>(null);
const loading = ref(false);
const loadError = ref<string | null>(null);
const pageFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

// In-memory only: NEVER persisted to localStorage or sessionStorage.
const playgroundKey = ref('');
const playgroundRef = ref<InstanceType<typeof OpenApiPlayground> | null>(null);

// Create dialog state
const createDialogOpen = ref(false);
const createName = ref('');
const createScopes = ref<ApiKeyScope[]>(['events:read', 'channels:read']);
const createExpiryDays = ref<number | null>(90);
const creating = ref(false);
const createError = ref<string | null>(null);
const createdKeyPlaintext = ref<string | null>(null);
const createdKeyItem = ref<ApiKeyItem | null>(null);

// Revoke dialog state
const revokeTarget = ref<ApiKeyItem | null>(null);
const revoking = ref(false);
const revokeError = ref<string | null>(null);

const items = computed(() => payload.value?.items ?? []);
const activeKeyCount = computed(() => payload.value?.active_key_count ?? 0);
const maxActiveKeys = computed(() => payload.value?.max_active_keys ?? 0);
const dailyQuotaUsed = computed(() => payload.value?.daily_quota_used ?? 0);
const dailyQuotaLimit = computed(() => payload.value?.daily_quota_limit ?? 0);
const isKeyLimitReached = computed(
  () => maxActiveKeys.value > 0 && activeKeyCount.value >= maxActiveKeys.value,
);

const planBadgeLabel = computed(() => {
  const tier = payload.value?.effective_plan_tier ?? 'beta_free';
  return tier === 'pro' ? '专业版 Pro' : '公测免费版';
});

const keyPercent = computed(() => {
  if (maxActiveKeys.value <= 0) return 0;
  return Math.min(100, Math.round((activeKeyCount.value / maxActiveKeys.value) * 100));
});

const quotaPercent = computed(() => {
  if (dailyQuotaLimit.value <= 0) return 0;
  return Math.min(100, Math.round((dailyQuotaUsed.value / dailyQuotaLimit.value) * 100));
});

const availableScopeOptions = computed(() => {
  const allowed = payload.value?.available_scopes;
  if (!allowed || allowed.length === 0) return SCOPE_META;
  return SCOPE_META.filter((opt) => allowed.includes(opt.scope));
});

function progressBarClass(percent: number): string {
  if (percent >= 100) return 'bg-[var(--ph-danger)]';
  if (percent >= 80) return 'bg-[var(--ph-warning)]';
  return 'bg-[var(--ph-accent)]';
}

function resolveScopeLabel(scope: ApiKeyScope): string {
  const found = SCOPE_META.find((item) => item.scope === scope);
  return found ? found.label : scope;
}

function formatExpiry(iso?: string | null): string {
  if (!iso) return '永不过期';
  return formatDateTime(iso);
}

async function loadApiKeys(options: { silent?: boolean } = {}): Promise<void> {
  if (!options.silent) {
    loading.value = true;
  }
  loadError.value = null;
  try {
    payload.value = await fetchDeveloperApiKeys();
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载 API Key 列表失败，请稍后重试');
  } finally {
    if (!options.silent) {
      loading.value = false;
    }
  }
}

async function reload(): Promise<void> {
  await loadApiKeys();
}

function openCreateDialog(): void {
  createName.value = '';
  createScopes.value = ['events:read', 'channels:read'];
  createExpiryDays.value = 90;
  createError.value = null;
  createdKeyPlaintext.value = null;
  createdKeyItem.value = null;
  createDialogOpen.value = true;
}

function closeCreateDialog(): void {
  if (creating.value) return;
  createDialogOpen.value = false;
  createdKeyPlaintext.value = null;
  createdKeyItem.value = null;
  createError.value = null;
}

function toggleScope(scope: ApiKeyScope): void {
  if (createScopes.value.includes(scope)) {
    createScopes.value = createScopes.value.filter((item) => item !== scope);
  } else {
    createScopes.value = [...createScopes.value, scope];
  }
}

async function handleCreateKey(): Promise<void> {
  if (creating.value) return;
  createError.value = null;

  const trimmedName = createName.value.trim();
  if (!trimmedName) {
    createError.value = '请输入 API Key 名称';
    return;
  }
  if (trimmedName.length > 64) {
    createError.value = '名称长度不能超过 64 个字符';
    return;
  }
  if (createScopes.value.length === 0) {
    createError.value = '请至少勾选一个权限范围';
    return;
  }

  creating.value = true;
  try {
    const res = await createDeveloperApiKey({
      name: trimmedName,
      scopes: [...createScopes.value],
      expires_in_days: createExpiryDays.value,
    });
    createdKeyPlaintext.value = res.api_key;
    createdKeyItem.value = res.item;
    await loadApiKeys({ silent: true });
    pageFeedback.value = { type: 'success', text: `已创建 API Key「${res.item.name}」` };
  } catch (err) {
    createError.value = formatApiErrorMessage(err, '创建 API Key 失败，请稍后重试');
  } finally {
    creating.value = false;
  }
}

function handleBringToPlayground(): void {
  if (!createdKeyPlaintext.value) return;
  playgroundKey.value = createdKeyPlaintext.value;
  closeCreateDialog();
  playgroundRef.value?.focusKeyInput();
}

function openRevokeDialog(item: ApiKeyItem): void {
  revokeTarget.value = item;
  revokeError.value = null;
}

function closeRevokeDialog(): void {
  if (revoking.value) return;
  revokeTarget.value = null;
  revokeError.value = null;
}

async function handleConfirmRevoke(): Promise<void> {
  if (revoking.value || !revokeTarget.value) return;
  revoking.value = true;
  revokeError.value = null;
  try {
    const revoked = await revokeDeveloperApiKey(revokeTarget.value.key_id);
    revokeTarget.value = null;
    await loadApiKeys({ silent: true });
    pageFeedback.value = {
      type: 'success',
      text: `已吊销 API Key「${revoked.name}」，该密钥已立即失效`,
    };
  } catch (err) {
    revokeError.value = formatApiErrorMessage(err, '吊销 API Key 失败，请稍后重试');
  } finally {
    revoking.value = false;
  }
}

function handlePlaygroundExecuted(): void {
  void loadApiKeys({ silent: true });
}

onMounted(() => {
  void loadApiKeys();
});

onBeforeUnmount(() => {
  createdKeyPlaintext.value = null;
  playgroundKey.value = '';
});

defineExpose({ reload });
</script>

<template>
  <div class="min-w-0 space-y-6">
    <!-- Feedback Banner -->
    <FeedbackBanner
      v-if="pageFeedback"
      :type="pageFeedback.type"
      :text="pageFeedback.text"
      @dismiss="pageFeedback = null"
    />

    <!-- Non-blocking refresh error when data already rendered -->
    <FeedbackBanner
      v-if="loadError && payload"
      type="error"
      :text="loadError"
      @dismiss="loadError = null"
    >
      <template #actions>
        <button
          type="button"
          class="shrink-0 font-medium underline hover:opacity-80"
          @click="loadApiKeys()"
        >
          重试
        </button>
      </template>
    </FeedbackBanner>

    <!-- Initial Loading Skeleton -->
    <div v-if="loading && !payload" class="space-y-6" aria-busy="true">
      <div class="grid grid-cols-1 gap-4 md:grid-cols-3">
        <div class="ph-card h-28 animate-pulse rounded-2xl p-5" />
        <div class="ph-card h-28 animate-pulse rounded-2xl p-5" />
        <div class="ph-card h-28 animate-pulse rounded-2xl p-5" />
      </div>
      <div class="ph-card h-56 animate-pulse rounded-2xl p-6" />
    </div>

    <!-- Initial Load Error -->
    <PhStateCard v-else-if="loadError && !payload" variant="error" :title="loadError">
      <template #actions>
        <button
          type="button"
          class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
          @click="loadApiKeys()"
        >
          重试
        </button>
      </template>
    </PhStateCard>

    <template v-else>
      <!-- Top Summary Strip -->
      <div class="grid grid-cols-1 gap-4 md:grid-cols-3">
        <section class="ph-card min-w-0 rounded-2xl p-5">
          <div class="flex items-center justify-between gap-2 text-xs">
            <span class="font-medium text-[var(--ph-text-muted)]">活跃 API Key</span>
            <span class="ph-tabular font-semibold text-[var(--ph-text)]">
              {{ activeKeyCount }} / {{ maxActiveKeys }}
            </span>
          </div>
          <div
            class="mt-3 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-recessed)]"
            role="progressbar"
            :aria-valuenow="activeKeyCount"
            aria-valuemin="0"
            :aria-valuemax="maxActiveKeys"
            aria-label="活跃 API Key 上限"
          >
            <div
              class="h-full rounded-full transition-all duration-300"
              :class="progressBarClass(keyPercent)"
              :style="{ width: `${keyPercent}%` }"
            />
          </div>
          <p class="mt-2.5 text-[11px] text-[var(--ph-text-muted)]">
            <template v-if="isKeyLimitReached">已达当前套餐上限，请吊销闲置密钥或升级套餐。</template>
            <template v-else>密钥仅以 SHA-256 哈希落库，明文仅创建时展示一次。</template>
          </p>
        </section>

        <section class="ph-card min-w-0 rounded-2xl p-5">
          <div class="flex items-center justify-between gap-2 text-xs">
            <span class="font-medium text-[var(--ph-text-muted)]">今日 api_requests 配额</span>
            <span class="ph-tabular font-semibold text-[var(--ph-text)]">
              {{ dailyQuotaUsed }} / {{ dailyQuotaLimit }}
            </span>
          </div>
          <div
            class="mt-3 h-2 w-full overflow-hidden rounded-full bg-[var(--ph-surface-recessed)]"
            role="progressbar"
            :aria-valuenow="dailyQuotaUsed"
            aria-valuemin="0"
            :aria-valuemax="dailyQuotaLimit"
            aria-label="今日 api_requests 配额"
          >
            <div
              class="h-full rounded-full transition-all duration-300"
              :class="progressBarClass(quotaPercent)"
              :style="{ width: `${quotaPercent}%` }"
            />
          </div>
          <p class="mt-2.5 text-[11px] text-[var(--ph-text-muted)]">
            开放接口按 60 次 / 分钟限流，每日配额 08:00（北京时间）重置。
          </p>
        </section>

        <section class="ph-card flex min-w-0 flex-col justify-between rounded-2xl p-5">
          <div class="flex flex-wrap items-center justify-between gap-2">
            <span class="text-xs font-medium text-[var(--ph-text-muted)]">当前有效套餐</span>
            <span
              class="inline-flex shrink-0 items-center rounded-full bg-[var(--ph-accent-soft)] px-2.5 py-0.5 text-[11px] font-medium text-[var(--ph-accent)]"
            >
              {{ planBadgeLabel }}
            </span>
          </div>
          <div class="mt-3 flex flex-wrap items-center justify-between gap-2">
            <p class="text-[11px] text-[var(--ph-text-secondary)]">
              <template v-if="isKeyLimitReached">已触达密钥上限，升级可提升至 10 把</template>
              <template v-else>只读过审接口，与登录 JWT 隔离</template>
            </p>
            <RouterLink
              v-if="isKeyLimitReached || payload?.effective_plan_tier !== 'pro'"
              to="/account?tab=billing"
              class="shrink-0 text-xs font-medium text-[var(--ph-accent)] hover:underline"
            >
              前往套餐与兑换 →
            </RouterLink>
          </div>
        </section>
      </div>

      <!-- API Keys Management Table -->
      <section class="ph-card min-w-0 overflow-hidden rounded-2xl">
        <div
          class="flex flex-wrap items-center justify-between gap-3 border-b border-[var(--ph-border)] px-6 py-4"
        >
          <div class="min-w-0">
            <h2 class="text-base font-semibold text-[var(--ph-text)]">API Key 管理</h2>
            <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
              为 BI 看板、脚本或内部服务分配最小权限只读密钥。
            </p>
          </div>
          <button
            type="button"
            :disabled="isKeyLimitReached"
            class="ph-btn ph-btn-primary shrink-0 rounded-xl px-4 py-2 text-xs font-semibold"
            @click="openCreateDialog"
          >
            创建 API Key
          </button>
        </div>

        <div v-if="items.length === 0" class="p-6">
          <PhStateCard
            compact
            variant="empty"
            title="尚未创建 API Key"
            description="点击右上角「创建 API Key」生成只读访问密钥，即可在下方试跑器直接调试。"
          />
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full min-w-[820px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-6 py-3">名称</th>
                <th class="px-3 py-3">密钥标识</th>
                <th class="px-3 py-3">权限范围</th>
                <th class="px-3 py-3 text-right">调用次数</th>
                <th class="px-3 py-3 whitespace-nowrap">最近使用</th>
                <th class="px-3 py-3 whitespace-nowrap">过期时间</th>
                <th class="px-3 py-3">状态</th>
                <th class="px-6 py-3 text-right">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="item in items"
                :key="item.key_id"
                class="hover:bg-[var(--ph-surface-subtle)]/45"
              >
                <td class="px-6 py-3.5 font-medium text-[var(--ph-text)]">
                  {{ item.name }}
                </td>
                <td class="px-3 py-3.5 font-mono text-[11px] text-[var(--ph-text-secondary)]">
                  {{ item.key_masked }}
                </td>
                <td class="px-3 py-3.5">
                  <div class="flex flex-wrap gap-1.5">
                    <span
                      v-for="scope in item.scopes"
                      :key="scope"
                      class="inline-flex items-center rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                      :title="scope"
                    >
                      {{ resolveScopeLabel(scope) }}
                    </span>
                  </div>
                </td>
                <td class="ph-tabular px-3 py-3.5 text-right text-[var(--ph-text)]">
                  {{ item.request_count }}
                </td>
                <td class="ph-tabular px-3 py-3.5 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.last_used_at) }}
                </td>
                <td class="ph-tabular px-3 py-3.5 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatExpiry(item.expires_at) }}
                </td>
                <td class="px-3 py-3.5 whitespace-nowrap">
                  <span
                    v-if="item.status === 'active'"
                    class="inline-flex items-center rounded-md bg-[var(--ph-success-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-success)]"
                  >
                    生效中
                  </span>
                  <span
                    v-else
                    class="inline-flex items-center rounded-md bg-[var(--ph-danger-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-danger)]"
                  >
                    已吊销
                  </span>
                </td>
                <td class="px-6 py-3.5 text-right whitespace-nowrap">
                  <button
                    v-if="item.status === 'active'"
                    type="button"
                    class="text-xs font-medium text-[var(--ph-danger)] hover:underline"
                    @click="openRevokeDialog(item)"
                  >
                    吊销
                  </button>
                  <span v-else class="text-[11px] text-[var(--ph-text-muted)]">—</span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- Interactive Sandbox Playground -->
      <OpenApiPlayground
        ref="playgroundRef"
        :prefilled-key="playgroundKey"
        @executed="handlePlaygroundExecuted"
      />
    </template>

    <!-- Create API Key Dialog -->
    <PhDialog
      :open="createDialogOpen"
      labelled-by="create-api-key-title"
      :close-on-backdrop="!createdKeyPlaintext"
      :disabled-close="creating"
      panel-class="w-full max-w-lg rounded-2xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-6 shadow-xl"
      @close="closeCreateDialog"
    >
      <template v-if="createdKeyPlaintext">
        <div class="space-y-4">
          <div>
            <h3 id="create-api-key-title" class="text-base font-semibold text-[var(--ph-text)]">
              API Key 创建成功
            </h3>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              密钥名称：{{ createdKeyItem?.name }}
            </p>
          </div>

          <FeedbackBanner
            type="warning"
            text="明文密钥仅本次展示一次，关闭弹窗后无法再次查看或找回，请立即复制保存。"
            :dismissible="false"
          />

          <div
            class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] p-3.5 font-mono text-xs break-all text-[var(--ph-text)]"
          >
            {{ createdKeyPlaintext }}
          </div>

          <div class="flex flex-wrap items-center justify-end gap-2.5 pt-2">
            <CopyButton
              :text="createdKeyPlaintext"
              label="复制密钥"
              copied-label="已复制"
              size="md"
            />
            <button
              type="button"
              class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
              @click="handleBringToPlayground"
            >
              带入在线试跑器
            </button>
            <button
              type="button"
              class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
              @click="closeCreateDialog"
            >
              我已保存，关闭
            </button>
          </div>
        </div>
      </template>

      <template v-else>
        <form class="space-y-4" novalidate @submit.prevent="handleCreateKey">
          <div>
            <h3 id="create-api-key-title" class="text-base font-semibold text-[var(--ph-text)]">
              创建 API Key
            </h3>
            <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
              按最小权限原则勾选所需只读范围，有效期届满后密钥自动失效。
            </p>
          </div>

          <div>
            <label
              for="api-key-name"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              密钥名称
            </label>
            <input
              id="api-key-name"
              v-model="createName"
              type="text"
              maxlength="64"
              placeholder="例如：BI 看板数据拉取"
              class="ph-input mt-1.5 w-full rounded-xl px-3.5 py-2 text-sm"
            />
          </div>

          <fieldset class="space-y-2">
            <legend class="text-xs font-medium text-[var(--ph-text-secondary)]">权限范围</legend>
            <div class="space-y-2 pt-1">
              <label
                v-for="opt in availableScopeOptions"
                :key="opt.scope"
                class="flex cursor-pointer items-start gap-2.5 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-3.5 py-2.5 text-xs transition-colors hover:border-[var(--ph-accent)]"
              >
                <input
                  type="checkbox"
                  :value="opt.scope"
                  :checked="createScopes.includes(opt.scope)"
                  class="mt-0.5 h-3.5 w-3.5 shrink-0 accent-[var(--ph-accent)]"
                  @change="toggleScope(opt.scope)"
                />
                <span class="min-w-0">
                  <span class="block font-medium text-[var(--ph-text)]">
                    {{ opt.label }}
                    <code class="ml-1.5 font-mono text-[11px] text-[var(--ph-text-muted)]">
                      {{ opt.scope }}
                    </code>
                  </span>
                  <span class="mt-0.5 block text-[11px] text-[var(--ph-text-muted)]">
                    {{ opt.description }}
                  </span>
                </span>
              </label>
            </div>
          </fieldset>

          <div>
            <label
              for="api-key-expiry"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              有效期
            </label>
            <select
              id="api-key-expiry"
              v-model="createExpiryDays"
              class="ph-input mt-1.5 w-full rounded-xl px-3.5 py-2 text-xs"
            >
              <option v-for="opt in EXPIRY_OPTIONS" :key="opt.label" :value="opt.value">
                {{ opt.label }}
              </option>
            </select>
          </div>

          <FeedbackBanner
            v-if="createError"
            type="error"
            :text="createError"
            compact
            @dismiss="createError = null"
          />

          <div class="flex items-center justify-end gap-2.5 pt-2">
            <button
              type="button"
              :disabled="creating"
              class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
              @click="closeCreateDialog"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="creating"
              class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
            >
              {{ creating ? '创建中…' : '确认创建' }}
            </button>
          </div>
        </form>
      </template>
    </PhDialog>

    <!-- Revoke Confirmation Dialog -->
    <PhDialog
      :open="Boolean(revokeTarget)"
      labelled-by="revoke-api-key-title"
      :disabled-close="revoking"
      panel-class="w-full max-w-md rounded-2xl border border-[var(--ph-border)] bg-[var(--ph-surface)] p-6 shadow-xl"
      @close="closeRevokeDialog"
    >
      <div v-if="revokeTarget" class="space-y-4">
        <div>
          <h3 id="revoke-api-key-title" class="text-base font-semibold text-[var(--ph-text)]">
            确认吊销 API Key？
          </h3>
          <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
            吊销后，密钥「<span class="font-medium text-[var(--ph-text)]">{{ revokeTarget.name }}</span>」（<code class="font-mono text-[11px]">{{ revokeTarget.key_masked }}</code>）将立即失效且无法恢复，依赖该密钥的调用将返回 401。
          </p>
        </div>

        <FeedbackBanner
          v-if="revokeError"
          type="error"
          :text="revokeError"
          compact
          @dismiss="revokeError = null"
        />

        <div class="flex items-center justify-end gap-2.5 pt-1">
          <button
            type="button"
            :disabled="revoking"
            class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
            @click="closeRevokeDialog"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="revoking"
            class="ph-btn ph-btn-danger rounded-xl px-4 py-2 text-xs font-semibold"
            @click="handleConfirmRevoke"
          >
            {{ revoking ? '吊销中…' : '确认吊销' }}
          </button>
        </div>
      </div>
    </PhDialog>
  </div>
</template>
