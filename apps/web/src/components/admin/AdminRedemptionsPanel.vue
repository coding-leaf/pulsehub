<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import CopyButton from '@/components/common/CopyButton.vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PaginationBar from '@/components/common/PaginationBar.vue';
import PhDialog from '@/components/common/PhDialog.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import PhTabs, { type PhTabItem } from '@/components/common/PhTabs.vue';
import {
  createRedemptionBatch,
  fetchAdminPlanOrders,
  fetchAdminRedemptions,
  revokeRedemptionCode,
} from '@/services/adminRedemptions';
import { formatApiErrorMessage } from '@/services/api';
import type { PlanTier } from '@/types/auth';
import type {
  AdminPlanOrderSummary,
  AdminRedemptionCodeItem,
  AdminRedemptionSummary,
  CreateRedemptionBatchResponse,
  PlanOrderItem,
  PlanOrderSource,
  RedemptionCodeStatus,
} from '@/types/billing';
import { formatDateTime } from '@/utils/format';

const emit = defineEmits<{
  updated: [];
}>();

type SubTab = 'codes' | 'orders';

const PAGE_SIZE = 20;
const DURATION_PRESETS = [30, 90, 365] as const;

const subTab = ref<SubTab>('codes');
const subTabs: PhTabItem[] = [
  { key: 'codes', label: '兑换码批次管理' },
  { key: 'orders', label: '订阅与兑换流水' },
];

const feedback = ref<{ type: 'success' | 'error' | 'warning'; text: string } | null>(null);

// Redemption codes list state
const codeStatusFilter = ref<RedemptionCodeStatus | ''>('');
const codeBatchFilter = ref('');
const codeSearchInput = ref('');
const codeActiveQuery = ref('');
const codePage = ref(1);
const codeTotal = ref(0);
const codes = ref<AdminRedemptionCodeItem[]>([]);
const codeSummary = ref<AdminRedemptionSummary>({
  active: 0,
  redeemed: 0,
  revoked: 0,
  expired: 0,
});
const codesLoading = ref(false);
const codesLoaded = ref(false);
const codesError = ref<string | null>(null);

const codeTotalPages = computed(() => Math.max(1, Math.ceil(codeTotal.value / PAGE_SIZE)));

// Orders list state
const orderSourceFilter = ref<PlanOrderSource | ''>('');
const orderSearchInput = ref('');
const orderActiveQuery = ref('');
const orderPage = ref(1);
const orderTotal = ref(0);
const orders = ref<PlanOrderItem[]>([]);
const orderSummary = ref<AdminPlanOrderSummary>({
  total_orders: 0,
  redemption_orders: 0,
  admin_grant_orders: 0,
  total_reference_revenue_cny: 0,
  active_pro_users: 0,
});
const ordersLoading = ref(false);
const ordersLoaded = ref(false);
const ordersError = ref<string | null>(null);

const orderTotalPages = computed(() => Math.max(1, Math.ceil(orderTotal.value / PAGE_SIZE)));

// Batch generation modal state
const batchModalOpen = ref(false);
const batchCount = ref<string | number>('5');
const batchDurationDays = ref<string | number>('30');
const batchExpiresInDays = ref<string | number>('90');
const batchSeatNote = ref('');
const batchSubmitting = ref(false);
const batchError = ref<string | null>(null);
const generatedBatch = ref<CreateRedemptionBatchResponse | null>(null);

const allGeneratedCodesText = computed(() => {
  if (!generatedBatch.value) return '';
  return generatedBatch.value.codes.map((item) => item.code).join('\n');
});

// Revoke confirmation modal state
const revokeTarget = ref<AdminRedemptionCodeItem | null>(null);
const revokeReason = ref('');
const revoking = ref(false);
const revokeError = ref<string | null>(null);

const STATUS_META: Record<RedemptionCodeStatus, { label: string; badgeClass: string }> = {
  active: {
    label: '可用',
    badgeClass: 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  },
  redeemed: {
    label: '已核销',
    badgeClass: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  revoked: {
    label: '已作废',
    badgeClass: 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
  },
  expired: {
    label: '已过期',
    badgeClass: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
  },
};

function formatPlanTier(tier: PlanTier): string {
  return tier === 'pro' ? '专业版 Pro' : '公测免费版';
}

function formatOrderSource(source: PlanOrderSource): string {
  return source === 'redemption_code' ? '兑换码升级' : '管理员授权';
}

function formatCurrency(value: number): string {
  return Number.isFinite(value) ? `¥${value.toFixed(2)}` : '¥0.00';
}

function formatDateOnly(iso?: string | null): string {
  if (!iso) return '不过期';
  const parsed = new Date(iso);
  if (Number.isNaN(parsed.getTime())) return iso;
  return parsed.toLocaleDateString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  });
}

async function loadCodes(targetPage = codePage.value): Promise<void> {
  codesLoading.value = true;
  codesError.value = null;
  try {
    const res = await fetchAdminRedemptions({
      status: codeStatusFilter.value || undefined,
      batch_id: codeBatchFilter.value || undefined,
      q: codeActiveQuery.value || undefined,
      page: targetPage,
      size: PAGE_SIZE,
    });
    codes.value = res.items;
    codePage.value = res.page;
    codeTotal.value = res.total;
    codeSummary.value = res.summary;
    codesLoaded.value = true;
  } catch (err) {
    codesError.value = formatApiErrorMessage(err, '加载兑换码列表失败，请稍后重试');
  } finally {
    codesLoading.value = false;
  }
}

async function loadOrders(targetPage = orderPage.value): Promise<void> {
  ordersLoading.value = true;
  ordersError.value = null;
  try {
    const res = await fetchAdminPlanOrders({
      source: orderSourceFilter.value || undefined,
      q: orderActiveQuery.value || undefined,
      page: targetPage,
      size: PAGE_SIZE,
    });
    orders.value = res.items;
    orderPage.value = res.page;
    orderTotal.value = res.total;
    orderSummary.value = res.summary;
    ordersLoaded.value = true;
  } catch (err) {
    ordersError.value = formatApiErrorMessage(err, '加载订阅与兑换流水失败，请稍后重试');
  } finally {
    ordersLoading.value = false;
  }
}

async function reload(): Promise<void> {
  if (subTab.value === 'orders') {
    await loadOrders(orderPage.value);
  } else {
    await loadCodes(codePage.value);
  }
}

function handleSubTabChange(nextKey: string): void {
  const target: SubTab = nextKey === 'orders' ? 'orders' : 'codes';
  subTab.value = target;
  if (target === 'orders' && !ordersLoaded.value) {
    void loadOrders(1);
  } else if (target === 'codes' && !codesLoaded.value) {
    void loadCodes(1);
  }
}

function handleCodeSearch(): void {
  codeActiveQuery.value = codeSearchInput.value.trim();
  codePage.value = 1;
  void loadCodes(1);
}

function handleCodeFilterChange(): void {
  codePage.value = 1;
  void loadCodes(1);
}

function filterByBatch(batchId: string): void {
  codeBatchFilter.value = batchId;
  codePage.value = 1;
  void loadCodes(1);
}

function clearBatchFilter(): void {
  codeBatchFilter.value = '';
  codePage.value = 1;
  void loadCodes(1);
}

function resetCodeFilters(): void {
  codeStatusFilter.value = '';
  codeBatchFilter.value = '';
  codeSearchInput.value = '';
  codeActiveQuery.value = '';
  codePage.value = 1;
  void loadCodes(1);
}

function handleOrderSearch(): void {
  orderActiveQuery.value = orderSearchInput.value.trim();
  orderPage.value = 1;
  void loadOrders(1);
}

function handleOrderFilterChange(): void {
  orderPage.value = 1;
  void loadOrders(1);
}

function resetOrderFilters(): void {
  orderSourceFilter.value = '';
  orderSearchInput.value = '';
  orderActiveQuery.value = '';
  orderPage.value = 1;
  void loadOrders(1);
}

function openBatchModal(): void {
  batchError.value = null;
  generatedBatch.value = null;
  batchCount.value = '5';
  batchDurationDays.value = '30';
  batchExpiresInDays.value = '90';
  batchSeatNote.value = '';
  batchModalOpen.value = true;
}

function closeBatchModal(): void {
  if (batchSubmitting.value) return;
  batchModalOpen.value = false;
  generatedBatch.value = null;
  batchError.value = null;
}

function parsePositiveInt(raw: string | number | null | undefined): number | null {
  const trimmed = String(raw ?? '').trim();
  if (!trimmed || !/^\d+$/.test(trimmed)) return null;
  const parsed = Number.parseInt(trimmed, 10);
  if (!Number.isSafeInteger(parsed) || parsed < 1) return null;
  return parsed;
}

async function handleCreateBatch(): Promise<void> {
  if (batchSubmitting.value) return;
  batchError.value = null;

  const count = parsePositiveInt(batchCount.value);
  if (count === null || count < 1 || count > 50) {
    batchError.value = '签发数量需为 1–50 之间的整数';
    return;
  }

  const durationDays = parsePositiveInt(batchDurationDays.value);
  if (durationDays === null || durationDays < 1 || durationDays > 3650) {
    batchError.value = '有效天数需为 1–3650 之间的整数';
    return;
  }

  let expiresInDays: number | null = null;
  if (String(batchExpiresInDays.value ?? '').trim()) {
    const parsedExpiry = parsePositiveInt(batchExpiresInDays.value);
    if (parsedExpiry === null || parsedExpiry < 1 || parsedExpiry > 3650) {
      batchError.value = '兑换截止天数需留空或填写 1–3650 之间的整数';
      return;
    }
    expiresInDays = parsedExpiry;
  }

  const seatNote = batchSeatNote.value.trim() || null;
  batchSubmitting.value = true;
  try {
    const res = await createRedemptionBatch({
      count,
      target_plan_tier: 'pro',
      duration_days: durationDays,
      expires_in_days: expiresInDays,
      seat_note: seatNote,
    });
    generatedBatch.value = res;
    feedback.value = {
      type: 'success',
      text: `批次 ${res.batch_id} 已签发 ${res.count} 枚专业版兑换码`,
    };
    emit('updated');
    await loadCodes(1);
  } catch (err) {
    batchError.value = formatApiErrorMessage(err, '批量签发兑换码失败，请稍后重试');
  } finally {
    batchSubmitting.value = false;
  }
}

function handleCopyError(): void {
  feedback.value = { type: 'error', text: '无法访问剪贴板，请手动选中兑换码复制' };
}

function openRevokeModal(item: AdminRedemptionCodeItem): void {
  revokeTarget.value = item;
  revokeReason.value = '';
  revokeError.value = null;
}

function closeRevokeModal(): void {
  if (revoking.value) return;
  revokeTarget.value = null;
  revokeReason.value = '';
  revokeError.value = null;
}

async function handleConfirmRevoke(): Promise<void> {
  if (!revokeTarget.value || revoking.value) return;
  revoking.value = true;
  revokeError.value = null;
  const target = revokeTarget.value;
  try {
    await revokeRedemptionCode(target.code_id, {
      reason: revokeReason.value.trim() || undefined,
    });
    revokeTarget.value = null;
    revokeReason.value = '';
    feedback.value = {
      type: 'success',
      text: `兑换码 ${target.code_masked} 已作废`,
    };
    emit('updated');
    await loadCodes(codePage.value);
  } catch (err) {
    revokeError.value = formatApiErrorMessage(err, '作废兑换码失败，请稍后重试');
  } finally {
    revoking.value = false;
  }
}

onMounted(() => {
  void loadCodes(1);
});

defineExpose({ reload });
</script>

<template>
  <div class="min-w-0 space-y-4">
    <FeedbackBanner
      v-if="feedback"
      :type="feedback.type"
      :text="feedback.text"
      @dismiss="feedback = null"
    />

    <div class="flex flex-wrap items-center justify-between gap-3">
      <PhTabs
        :model-value="subTab"
        :tabs="subTabs"
        ariaLabel="兑换码与订阅视图切换"
        id-prefix="admin-redemptions"
        size="sm"
        @update:model-value="handleSubTabChange"
      />

      <button
        v-if="subTab === 'codes'"
        type="button"
        data-testid="open-batch-modal-btn"
        class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
        @click="openBatchModal"
      >
        + 批量签发兑换码
      </button>
    </div>

    <!-- Tab 1: Redemption Codes & Batches -->
    <section
      v-if="subTab === 'codes'"
      id="admin-redemptions-panel-codes"
      role="tabpanel"
      aria-labelledby="admin-redemptions-tab-codes"
      class="min-w-0 space-y-4"
    >
      <!-- Summary Counters -->
      <div class="grid grid-cols-2 gap-3 lg:grid-cols-4">
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">可用</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-success)]">
            {{ codeSummary.active }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">已核销</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-accent)]">
            {{ codeSummary.redeemed }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">已作废</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-danger)]">
            {{ codeSummary.revoked }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">已过期</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-text-secondary)]">
            {{ codeSummary.expired }}
          </p>
        </article>
      </div>

      <!-- Refresh Error Banner -->
      <FeedbackBanner
        v-if="codesError && codesLoaded"
        type="error"
        :text="codesError"
        @dismiss="codesError = null"
      >
        <template #actions>
          <button
            type="button"
            class="shrink-0 font-medium underline hover:opacity-80"
            @click="loadCodes(codePage)"
          >
            重试
          </button>
        </template>
      </FeedbackBanner>

      <div class="ph-card space-y-4 rounded-xl p-5">
        <!-- Filters Toolbar -->
        <div class="flex flex-wrap items-center justify-between gap-3">
          <form class="flex min-w-0 flex-1 flex-wrap items-center gap-2" @submit.prevent="handleCodeSearch">
            <label for="redemption-search" class="sr-only">搜索批次、备注或核销邮箱</label>
            <input
              id="redemption-search"
              v-model="codeSearchInput"
              type="search"
              placeholder="搜索备注、批次号或核销邮箱…"
              class="ph-input w-full max-w-xs rounded-xl px-3 py-1.5 text-xs"
            />
            <button
              type="submit"
              :disabled="codesLoading"
              class="ph-btn ph-btn-secondary rounded-xl px-3 py-1.5 text-xs font-medium"
            >
              搜索
            </button>
          </form>

          <div class="flex flex-wrap items-center gap-2">
            <span
              v-if="codeBatchFilter"
              class="inline-flex items-center gap-1.5 rounded-full bg-[var(--ph-accent-soft)] px-2.5 py-1 font-mono text-[11px] font-medium text-[var(--ph-accent)]"
            >
              <span>批次 {{ codeBatchFilter }}</span>
              <button
                type="button"
                aria-label="清除批次筛选"
                class="font-sans font-semibold hover:opacity-75"
                @click="clearBatchFilter"
              >
                ×
              </button>
            </span>

            <label for="redemption-status-filter" class="sr-only">按状态筛选</label>
            <select
              id="redemption-status-filter"
              v-model="codeStatusFilter"
              class="ph-input rounded-xl px-3 py-1.5 text-xs"
              @change="handleCodeFilterChange"
            >
              <option value="">全部状态</option>
              <option value="active">可用</option>
              <option value="redeemed">已核销</option>
              <option value="revoked">已作废</option>
              <option value="expired">已过期</option>
            </select>

            <button
              v-if="codeStatusFilter || codeBatchFilter || codeActiveQuery"
              type="button"
              :disabled="codesLoading"
              class="ph-btn ph-btn-secondary rounded-xl px-3 py-1.5 text-xs font-medium"
              @click="resetCodeFilters"
            >
              重置
            </button>
          </div>
        </div>

        <!-- Loading Skeleton -->
        <div v-if="codesLoading && !codesLoaded" class="space-y-2" aria-busy="true">
          <div
            v-for="idx in 5"
            :key="idx"
            class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
          />
        </div>

        <!-- Initial Error -->
        <PhStateCard
          v-else-if="codesError && !codesLoaded"
          compact
          variant="error"
          :title="codesError"
        >
          <template #actions>
            <button
              type="button"
              class="ph-btn ph-btn-secondary rounded-xl px-4 py-1.5 text-xs font-medium"
              @click="loadCodes(1)"
            >
              重试
            </button>
          </template>
        </PhStateCard>

        <!-- Empty -->
        <PhStateCard
          v-else-if="codes.length === 0"
          compact
          variant="empty"
          title="暂无兑换码记录"
          description="点击右上角「批量签发兑换码」创建面向团队或客户的席位升级码。"
        />

        <!-- Table -->
        <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
          <div class="min-w-0 overflow-x-auto">
            <table class="w-full min-w-[920px] border-collapse text-left text-xs">
              <thead>
                <tr
                  class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
                >
                  <th class="px-4 py-3">脱敏兑换码</th>
                  <th class="px-3 py-3">批次</th>
                  <th class="px-3 py-3">套餐 / 时长</th>
                  <th class="px-3 py-3">席位备注</th>
                  <th class="px-3 py-3">状态</th>
                  <th class="px-3 py-3">兑换截止</th>
                  <th class="px-3 py-3">核销 / 作废信息</th>
                  <th class="px-3 py-3 whitespace-nowrap">创建时间</th>
                  <th class="px-4 py-3 text-right">操作</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-[var(--ph-border)]">
                <tr
                  v-for="item in codes"
                  :key="item.code_id"
                  class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
                >
                  <td class="px-4 py-3 font-mono text-[11px] font-medium text-[var(--ph-text)]">
                    {{ item.code_masked }}
                  </td>
                  <td class="px-3 py-3">
                    <button
                      type="button"
                      class="font-mono text-[11px] text-[var(--ph-accent)] hover:underline"
                      @click="filterByBatch(item.batch_id)"
                    >
                      {{ item.batch_id }}
                    </button>
                  </td>
                  <td class="px-3 py-3 whitespace-nowrap text-[var(--ph-text)]">
                    <span>{{ formatPlanTier(item.target_plan_tier) }}</span>
                    <span class="ph-tabular ml-1.5 text-[var(--ph-text-muted)]">
                      {{ item.duration_days }} 天
                    </span>
                  </td>
                  <td class="max-w-[160px] px-3 py-3">
                    <span
                      v-if="item.seat_note"
                      class="block truncate text-[var(--ph-text-secondary)]"
                      :title="item.seat_note"
                    >
                      {{ item.seat_note }}
                    </span>
                    <span v-else class="text-[var(--ph-text-muted)]">—</span>
                  </td>
                  <td class="px-3 py-3 whitespace-nowrap">
                    <span
                      :class="[
                        'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                        STATUS_META[item.status].badgeClass,
                      ]"
                    >
                      {{ STATUS_META[item.status].label }}
                    </span>
                  </td>
                  <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatDateOnly(item.expires_at) }}
                  </td>
                  <td class="max-w-[200px] px-3 py-3 text-[11px]">
                    <template v-if="item.status === 'redeemed'">
                      <div class="truncate text-[var(--ph-text)]" :title="item.redeemed_by_email ?? ''">
                        {{ item.redeemed_by_email || item.redeemed_by_user_id || '—' }}
                      </div>
                      <div class="ph-tabular text-[var(--ph-text-muted)]">
                        {{ formatDateTime(item.redeemed_at) }}
                      </div>
                    </template>
                    <template v-else-if="item.status === 'revoked'">
                      <div class="truncate text-[var(--ph-danger)]" :title="item.revoke_reason ?? ''">
                        {{ item.revoke_reason || '已手动作废' }}
                      </div>
                      <div class="ph-tabular text-[var(--ph-text-muted)]">
                        {{ formatDateTime(item.revoked_at) }}
                      </div>
                    </template>
                    <span v-else class="text-[var(--ph-text-muted)]">—</span>
                  </td>
                  <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatDateTime(item.created_at) }}
                  </td>
                  <td class="px-4 py-3 text-right whitespace-nowrap">
                    <button
                      v-if="item.status === 'active'"
                      type="button"
                      :data-testid="`revoke-code-${item.code_id}`"
                      class="rounded-lg border border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)]"
                      @click="openRevokeModal(item)"
                    >
                      作废
                    </button>
                    <span v-else class="text-[var(--ph-text-muted)]">—</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <PaginationBar
          v-if="codesLoaded && codeTotal > 0"
          :page="codePage"
          :total-pages="codeTotalPages"
          :total="codeTotal"
          :loading="codesLoading"
          aria-label="兑换码分页"
          @change="loadCodes"
        />
      </div>
    </section>

    <!-- Tab 2: Plan Orders & Reference Revenue -->
    <section
      v-else
      id="admin-redemptions-panel-orders"
      role="tabpanel"
      aria-labelledby="admin-redemptions-tab-orders"
      class="min-w-0 space-y-4"
    >
      <div class="grid grid-cols-2 gap-3 lg:grid-cols-5">
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">总流水单</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-text)]">
            {{ orderSummary.total_orders }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">兑换码升级</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-accent)]">
            {{ orderSummary.redemption_orders }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">后台授权</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-text-secondary)]">
            {{ orderSummary.admin_grant_orders }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">参考营收</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-success)]">
            {{ formatCurrency(orderSummary.total_reference_revenue_cny) }}
          </p>
        </article>
        <article class="ph-card rounded-xl p-4">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">有效 Pro 用户</p>
          <p class="ph-tabular mt-1.5 text-2xl font-semibold text-[var(--ph-text)]">
            {{ orderSummary.active_pro_users }}
          </p>
        </article>
      </div>

      <FeedbackBanner
        v-if="ordersError && ordersLoaded"
        type="error"
        :text="ordersError"
        @dismiss="ordersError = null"
      >
        <template #actions>
          <button
            type="button"
            class="shrink-0 font-medium underline hover:opacity-80"
            @click="loadOrders(orderPage)"
          >
            重试
          </button>
        </template>
      </FeedbackBanner>

      <div class="ph-card space-y-4 rounded-xl p-5">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <form class="flex min-w-0 flex-1 flex-wrap items-center gap-2" @submit.prevent="handleOrderSearch">
            <label for="plan-order-search" class="sr-only">搜索流水号、用户邮箱或脱敏兑换码</label>
            <input
              id="plan-order-search"
              v-model="orderSearchInput"
              type="search"
              placeholder="搜索订单号、邮箱或脱敏码…"
              class="ph-input w-full max-w-xs rounded-xl px-3 py-1.5 text-xs"
            />
            <button
              type="submit"
              :disabled="ordersLoading"
              class="ph-btn ph-btn-secondary rounded-xl px-3 py-1.5 text-xs font-medium"
            >
              搜索
            </button>
          </form>

          <div class="flex flex-wrap items-center gap-2">
            <label for="plan-order-source-filter" class="sr-only">按来源筛选</label>
            <select
              id="plan-order-source-filter"
              v-model="orderSourceFilter"
              class="ph-input rounded-xl px-3 py-1.5 text-xs"
              @change="handleOrderFilterChange"
            >
              <option value="">全部来源</option>
              <option value="redemption_code">兑换码升级</option>
              <option value="admin_grant">管理员授权</option>
            </select>

            <button
              v-if="orderSourceFilter || orderActiveQuery"
              type="button"
              :disabled="ordersLoading"
              class="ph-btn ph-btn-secondary rounded-xl px-3 py-1.5 text-xs font-medium"
              @click="resetOrderFilters"
            >
              重置
            </button>
          </div>
        </div>

        <div v-if="ordersLoading && !ordersLoaded" class="space-y-2" aria-busy="true">
          <div
            v-for="idx in 5"
            :key="idx"
            class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
          />
        </div>

        <PhStateCard
          v-else-if="ordersError && !ordersLoaded"
          compact
          variant="error"
          :title="ordersError"
        >
          <template #actions>
            <button
              type="button"
              class="ph-btn ph-btn-secondary rounded-xl px-4 py-1.5 text-xs font-medium"
              @click="loadOrders(1)"
            >
              重试
            </button>
          </template>
        </PhStateCard>

        <PhStateCard
          v-else-if="orders.length === 0"
          compact
          variant="empty"
          title="暂无订阅与兑换流水"
        />

        <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
          <div class="min-w-0 overflow-x-auto">
            <table class="w-full min-w-[880px] border-collapse text-left text-xs">
              <thead>
                <tr
                  class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
                >
                  <th class="px-4 py-3 whitespace-nowrap">时间</th>
                  <th class="px-3 py-3">流水号</th>
                  <th class="px-3 py-3">用户</th>
                  <th class="px-3 py-3">来源</th>
                  <th class="px-3 py-3">脱敏兑换码</th>
                  <th class="px-3 py-3">套餐变更</th>
                  <th class="px-3 py-3">时长</th>
                  <th class="px-3 py-3">生效至</th>
                  <th class="px-4 py-3 text-right">参考金额</th>
                </tr>
              </thead>
              <tbody class="divide-y divide-[var(--ph-border)]">
                <tr
                  v-for="order in orders"
                  :key="order.order_id"
                  class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
                >
                  <td class="ph-tabular px-4 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ formatDateTime(order.created_at) }}
                  </td>
                  <td class="px-3 py-3 font-mono text-[11px] text-[var(--ph-text-secondary)]">
                    {{ order.order_id }}
                  </td>
                  <td class="max-w-[180px] px-3 py-3">
                    <span class="block truncate font-medium text-[var(--ph-text)]" :title="order.user_email">
                      {{ order.user_email || order.user_id }}
                    </span>
                  </td>
                  <td class="px-3 py-3 whitespace-nowrap">
                    <span
                      :class="[
                        'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                        order.source === 'redemption_code'
                          ? 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                          : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
                      ]"
                    >
                      {{ formatOrderSource(order.source) }}
                    </span>
                  </td>
                  <td class="px-3 py-3 font-mono text-[11px] text-[var(--ph-text-secondary)]">
                    {{ order.code_masked || '—' }}
                  </td>
                  <td class="px-3 py-3 whitespace-nowrap text-[var(--ph-text)]">
                    {{ formatPlanTier(order.from_plan_tier) }} →
                    <span class="font-medium">{{ formatPlanTier(order.to_plan_tier) }}</span>
                  </td>
                  <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ order.duration_days > 0 ? `${order.duration_days} 天` : '—' }}
                  </td>
                  <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                    {{ order.effective_until ? formatDateOnly(order.effective_until) : '永久' }}
                  </td>
                  <td class="ph-tabular px-4 py-3 text-right whitespace-nowrap font-medium text-[var(--ph-text)]">
                    {{ formatCurrency(order.reference_price_cny) }}
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <PaginationBar
          v-if="ordersLoaded && orderTotal > 0"
          :page="orderPage"
          :total-pages="orderTotalPages"
          :total="orderTotal"
          :loading="ordersLoading"
          aria-label="订阅流水分页"
          @change="loadOrders"
        />
      </div>
    </section>

    <!-- Modal 1: Batch Generation & Once-Only Plaintext Display -->
    <PhDialog
      :open="batchModalOpen"
      mode="modal"
      labelled-by="batch-redemption-title"
      :close-on-backdrop="!generatedBatch"
      :close-on-escape="!generatedBatch"
      :disabled-close="batchSubmitting"
      panel-class="ph-card max-h-[90vh] w-full max-w-lg overflow-y-auto rounded-2xl p-6 shadow-xl"
      @close="closeBatchModal"
    >
      <template v-if="!generatedBatch">
        <h2 id="batch-redemption-title" class="text-base font-semibold text-[var(--ph-text)]">
          批量签发专业版兑换码
        </h2>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          数据库仅保存 SHA-256 哈希，明文兑换码仅在签发成功后展示一次。
        </p>

        <form class="mt-5 space-y-4" novalidate @submit.prevent="handleCreateBatch">
          <div class="grid grid-cols-1 gap-4 sm:grid-cols-2">
            <div>
              <label for="batch-count" class="block text-xs font-medium text-[var(--ph-text-secondary)]">
                签发数量（1–50）
              </label>
              <input
                id="batch-count"
                v-model="batchCount"
                type="number"
                min="1"
                max="50"
                step="1"
                required
                class="ph-input ph-tabular mt-1.5 w-full rounded-xl px-3 py-2 text-sm"
              />
            </div>

            <div>
              <label
                for="batch-expires-in"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                兑换截止天数（留空不过期）
              </label>
              <input
                id="batch-expires-in"
                v-model="batchExpiresInDays"
                type="number"
                min="1"
                max="3650"
                step="1"
                placeholder="例如 90"
                class="ph-input ph-tabular mt-1.5 w-full rounded-xl px-3 py-2 text-sm"
              />
            </div>
          </div>

          <div>
            <label
              for="batch-duration-days"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              套餐有效天数（1–3650）
            </label>
            <div class="mt-1.5 flex flex-wrap items-center gap-2">
              <button
                v-for="preset in DURATION_PRESETS"
                :key="preset"
                type="button"
                :class="[
                  'ph-tabular rounded-lg border px-3 py-1.5 text-xs font-medium transition-colors',
                  String(batchDurationDays) === String(preset)
                    ? 'border-[var(--ph-accent)] bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                    : 'border-[var(--ph-border)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)]',
                ]"
                @click="batchDurationDays = String(preset)"
              >
                {{ preset }} 天
              </button>
              <input
                id="batch-duration-days"
                v-model="batchDurationDays"
                type="number"
                min="1"
                max="3650"
                step="1"
                required
                aria-label="自定义有效天数"
                class="ph-input ph-tabular w-28 rounded-xl px-3 py-1.5 text-xs"
              />
            </div>
          </div>

          <div>
            <label
              for="batch-seat-note"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              席位备注（可选）
            </label>
            <input
              id="batch-seat-note"
              v-model="batchSeatNote"
              type="text"
              maxlength="120"
              placeholder="例如：XX研究团队 Q1 采购席位"
              class="ph-input mt-1.5 w-full rounded-xl px-3 py-2 text-sm"
            />
          </div>

          <FeedbackBanner
            v-if="batchError"
            type="error"
            :text="batchError"
            compact
            @dismiss="batchError = null"
          />

          <div class="flex items-center justify-end gap-2 pt-1">
            <button
              type="button"
              :disabled="batchSubmitting"
              class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
              @click="closeBatchModal"
            >
              取消
            </button>
            <button
              type="submit"
              data-testid="submit-batch-btn"
              :disabled="batchSubmitting"
              class="ph-btn ph-btn-primary rounded-xl px-4 py-2 text-xs font-semibold"
            >
              {{ batchSubmitting ? '签发中…' : '立即签发' }}
            </button>
          </div>
        </form>
      </template>

      <template v-else>
        <div class="flex flex-wrap items-start justify-between gap-3">
          <div>
            <h2 id="batch-redemption-title" class="text-base font-semibold text-[var(--ph-text)]">
              已签发 {{ generatedBatch.count }} 枚兑换码
            </h2>
            <p class="mt-0.5 font-mono text-[11px] text-[var(--ph-text-muted)]">
              批次 {{ generatedBatch.batch_id }} · {{ generatedBatch.duration_days }} 天 · 单价参考
              {{ formatCurrency(generatedBatch.reference_price_cny_each) }}
            </p>
          </div>
          <CopyButton
            :text="allGeneratedCodesText"
            label="复制全部"
            copied-label="已复制全部"
            variant="primary"
            @error="handleCopyError"
          />
        </div>

        <FeedbackBanner
          class="mt-4"
          type="warning"
          text="明文兑换码仅展示一次，关闭此窗口后系统无法再次查看，请立即复制并妥善保存。"
          :dismissible="false"
          compact
        />

        <ul
          class="ph-scroll mt-4 max-h-64 space-y-2 overflow-y-auto rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3"
        >
          <li
            v-for="item in generatedBatch.codes"
            :key="item.code_id"
            class="flex items-center justify-between gap-2 rounded-lg bg-[var(--ph-surface)] px-3 py-2"
          >
            <code class="min-w-0 truncate font-mono text-xs font-medium text-[var(--ph-text)]">
              {{ item.code }}
            </code>
            <CopyButton
              :text="item.code"
              :aria-label="`复制兑换码 ${item.code_masked}`"
              @error="handleCopyError"
            />
          </li>
        </ul>

        <div class="mt-5 flex justify-end">
          <button
            type="button"
            data-testid="close-generated-batch-btn"
            class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
            @click="closeBatchModal"
          >
            我已保存，关闭窗口
          </button>
        </div>
      </template>
    </PhDialog>

    <!-- Modal 2: Revoke Confirmation -->
    <PhDialog
      :open="Boolean(revokeTarget)"
      mode="modal"
      labelled-by="revoke-redemption-title"
      :disabled-close="revoking"
      panel-class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl"
      @close="closeRevokeModal"
    >
      <template v-if="revokeTarget">
        <h2 id="revoke-redemption-title" class="text-base font-semibold text-[var(--ph-text)]">
          确认作废兑换码
        </h2>
        <p class="mt-2 text-xs leading-relaxed text-[var(--ph-text-secondary)]">
          作废后兑换码
          <code class="font-mono font-semibold text-[var(--ph-text)]">
            {{ revokeTarget.code_masked }}
          </code>
          将不可再核销或恢复。
        </p>

        <div class="mt-4">
          <label
            for="revoke-reason-input"
            class="block text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            作废原因（可选）
          </label>
          <input
            id="revoke-reason-input"
            v-model="revokeReason"
            type="text"
            maxlength="200"
            placeholder="例如：客户取消采购或误签发"
            class="ph-input mt-1.5 w-full rounded-xl px-3 py-2 text-sm"
          />
        </div>

        <FeedbackBanner
          v-if="revokeError"
          class="mt-3"
          type="error"
          :text="revokeError"
          compact
          @dismiss="revokeError = null"
        />

        <div class="mt-5 flex items-center justify-end gap-2">
          <button
            type="button"
            :disabled="revoking"
            class="ph-btn ph-btn-secondary rounded-xl px-3.5 py-2 text-xs font-medium"
            @click="closeRevokeModal"
          >
            取消
          </button>
          <button
            type="button"
            data-testid="confirm-revoke-code-btn"
            :disabled="revoking"
            class="ph-btn ph-btn-danger rounded-xl px-4 py-2 text-xs font-semibold"
            @click="handleConfirmRevoke"
          >
            {{ revoking ? '作废中…' : '确认作废' }}
          </button>
        </div>
      </template>
    </PhDialog>
  </div>
</template>
