<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import PhStateCard from '@/components/common/PhStateCard.vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchBillingPlans, redeemPlanCode } from '@/services/billing';
import { useAuthStore } from '@/stores/auth';
import type { PlanTier } from '@/types/auth';
import type {
  BillingPlanEntitlement,
  BillingPlansPayload,
  PlanOrderSource,
} from '@/types/billing';
import { formatDateTime } from '@/utils/format';

interface EntitlementRow {
  key: keyof Pick<
    BillingPlanEntitlement,
    | 'radar_limit'
    | 'radar_matches_per_day'
    | 'webhook_pushes_per_day'
    | 'exports_per_day'
    | 'api_requests_per_day'
    | 'ai_qa_per_day'
    | 'radar_digests_per_day'
  >;
  label: string;
  unit: string;
}

const ENTITLEMENT_ROWS: ReadonlyArray<EntitlementRow> = [
  { key: 'radar_limit', label: '主题雷达上限', unit: '个' },
  { key: 'ai_qa_per_day', label: 'AI 问答', unit: '次/日' },
  { key: 'radar_digests_per_day', label: '主题简报', unit: '份/日' },
  { key: 'radar_matches_per_day', label: '雷达命中', unit: '条/日' },
  { key: 'webhook_pushes_per_day', label: '外部消息推送', unit: '次/日' },
  { key: 'exports_per_day', label: '简报导出', unit: '次/日' },
  { key: 'api_requests_per_day', label: '每日访问额度', unit: '次/日' },
];

const authStore = useAuthStore();

const payload = ref<BillingPlansPayload | null>(null);
const loading = ref(false);
const loadError = ref<string | null>(null);

const codeInput = ref('');
const redeeming = ref(false);
const redeemFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

const currentPlan = computed(() => {
  if (payload.value?.current_plan) {
    return payload.value.current_plan;
  }
  const tier: PlanTier = authStore.user?.plan_tier ?? 'beta_free';
  const expiresAt = authStore.user?.plan_expires_at ?? null;
  return {
    plan_tier: tier,
    plan_expires_at: expiresAt,
    is_permanent: tier === 'pro' && expiresAt === null,
  };
});

const plans = computed(() => payload.value?.plans ?? []);
const orders = computed(() => payload.value?.orders ?? []);

const currentPlanName = computed(() => {
  const matched = plans.value.find((item) => item.plan_tier === currentPlan.value.plan_tier);
  if (matched) return matched.display_name;
  return currentPlan.value.plan_tier === 'pro' ? '专业版 Pro' : '公测免费版';
});

function formatDateOnly(iso?: string | null): string {
  if (!iso) return '—';
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return iso;
  return date.toLocaleDateString('zh-CN', {
    year: 'numeric',
    month: '2-digit',
    day: '2-digit',
  });
}

function resolveExpiryStatus(iso?: string | null): {
  label: string;
  tone: 'neutral' | 'success' | 'warning' | 'danger';
} {
  if (currentPlan.value.plan_tier !== 'pro') {
    return { label: '免费使用中', tone: 'neutral' };
  }
  if (currentPlan.value.is_permanent || !iso) {
    return { label: '永久有效', tone: 'success' };
  }
  const parsed = new Date(iso).getTime();
  if (Number.isNaN(parsed)) {
    return { label: iso, tone: 'neutral' };
  }
  const diffMs = parsed - Date.now();
  if (diffMs <= 0) {
    return { label: '已到期', tone: 'danger' };
  }
  const remainingDays = Math.ceil(diffMs / 86_400_000);
  if (remainingDays <= 7) {
    return { label: `剩余 ${remainingDays} 天`, tone: 'warning' };
  }
  return { label: `剩余 ${remainingDays} 天`, tone: 'success' };
}

const expiryMeta = computed(() => resolveExpiryStatus(currentPlan.value.plan_expires_at));

function expiryBadgeClass(tone: 'neutral' | 'success' | 'warning' | 'danger'): string {
  if (tone === 'success') return 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]';
  if (tone === 'warning') return 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]';
  if (tone === 'danger') return 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]';
  return 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]';
}

function formatPlanTierLabel(tier: PlanTier): string {
  const matched = plans.value.find((item) => item.plan_tier === tier);
  if (matched) return matched.display_name;
  return tier === 'pro' ? '专业版 Pro' : '公测免费版';
}

function formatSourceLabel(source: PlanOrderSource): string {
  return source === 'redemption_code' ? '席位兑换码' : '管理员授权';
}

function formatOrderStatusLabel(status: string): string {
  if (status === 'completed') return '已完成';
  return status;
}

function formatPrice(amount: number): string {
  return Number.isFinite(amount) ? `¥${amount.toFixed(2)}` : '¥0.00';
}

function formatMonthlyPrice(price: number): string {
  if (!Number.isFinite(price) || price <= 0) return '免费';
  return `¥${price} / 月`;
}

async function loadBillingPlans(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    payload.value = await fetchBillingPlans();
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载套餐与兑换记录失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  await loadBillingPlans();
}

async function handleRedeem(): Promise<void> {
  if (redeeming.value) return;
  const trimmed = codeInput.value.trim();
  if (!trimmed) {
    redeemFeedback.value = { type: 'error', text: '请输入席位兑换码' };
    return;
  }

  redeeming.value = true;
  redeemFeedback.value = null;
  try {
    const res = await redeemPlanCode(trimmed);
    codeInput.value = '';
    if (res.access_token) {
      await authStore.applyAccessToken(res.access_token);
    } else {
      await authStore.refreshMe();
    }
    await loadBillingPlans();
    const expiryText = res.plan_expires_at
      ? `，有效期至 ${formatDateOnly(res.plan_expires_at)}`
      : '';
    redeemFeedback.value = {
      type: 'success',
      text: `兑换成功，已升级为${formatPlanTierLabel(res.plan_tier)}${expiryText}`,
    };
  } catch (err) {
    redeemFeedback.value = {
      type: 'error',
      text: formatApiErrorMessage(err, '兑换码核销失败，请核对后重试', {
        rateLimited: '核销尝试过于频繁，请 10 分钟后再试',
      }),
    };
  } finally {
    redeeming.value = false;
  }
}

onMounted(() => {
  void loadBillingPlans();
});

defineExpose({ reload });
</script>

<template>
  <div class="min-w-0 space-y-6">
    <!-- Refresh Error Banner when data already exists -->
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
          @click="loadBillingPlans"
        >
          重试
        </button>
      </template>
    </FeedbackBanner>

    <!-- Initial Loading Skeleton -->
    <div v-if="loading && !payload" class="space-y-6" aria-busy="true">
      <div class="grid grid-cols-1 gap-6 lg:grid-cols-12">
        <div class="ph-card h-44 animate-pulse rounded-2xl p-6 lg:col-span-5" />
        <div class="ph-card h-44 animate-pulse rounded-2xl p-6 lg:col-span-7" />
      </div>
      <div class="ph-card h-72 animate-pulse rounded-2xl p-6" />
    </div>

    <!-- Initial Load Error -->
    <PhStateCard v-else-if="loadError && !payload" variant="error" :title="loadError">
      <template #actions>
        <button
          type="button"
          class="ph-btn ph-btn-secondary rounded-xl px-4 py-2 text-xs font-medium"
          @click="loadBillingPlans"
        >
          重试
        </button>
      </template>
    </PhStateCard>

    <template v-else>
      <!-- Top Row: Current Plan Summary + Redemption Form -->
      <div class="grid grid-cols-1 gap-6 lg:grid-cols-12">
        <section class="ph-card min-w-0 rounded-2xl p-6 lg:col-span-5">
          <p class="text-xs font-medium text-[var(--ph-text-muted)]">当前套餐</p>
          <div class="mt-2 flex flex-wrap items-center gap-2.5">
            <h2 class="text-xl font-semibold tracking-tight text-[var(--ph-text)]">
              {{ currentPlanName }}
            </h2>
            <span
              :class="[
                'ph-tabular inline-flex shrink-0 items-center rounded-full px-2.5 py-0.5 text-[11px] font-medium',
                expiryBadgeClass(expiryMeta.tone),
              ]"
            >
              {{ expiryMeta.label }}
            </span>
          </div>

          <dl class="mt-5 space-y-2.5 border-t border-[var(--ph-border)] pt-4 text-xs">
            <div class="flex items-center justify-between gap-3">
              <dt class="text-[var(--ph-text-muted)]">套餐标识</dt>
              <dd class="font-mono text-[var(--ph-text-secondary)]">
                {{ currentPlan.plan_tier }}
              </dd>
            </div>
            <div class="flex items-center justify-between gap-3">
              <dt class="text-[var(--ph-text-muted)]">有效期至</dt>
              <dd class="ph-tabular font-medium text-[var(--ph-text)]">
                <template v-if="currentPlan.plan_tier === 'pro' && currentPlan.is_permanent">
                  永久有效
                </template>
                <template v-else-if="currentPlan.plan_expires_at">
                  {{ formatDateOnly(currentPlan.plan_expires_at) }}
                </template>
                <template v-else>—</template>
              </dd>
            </div>
          </dl>
        </section>

        <section class="ph-card min-w-0 rounded-2xl p-6 lg:col-span-7">
          <h2 class="text-base font-semibold text-[var(--ph-text)]">兑换席位升级码</h2>
          <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
            输入管理员签发的 B2B 席位兑换码，核销后立即生效；已有未到期专业版将自动顺延天数。
          </p>

          <form class="mt-4 space-y-3" novalidate @submit.prevent="handleRedeem">
            <label for="billing-redeem-code" class="sr-only">席位兑换码</label>
            <div class="flex flex-wrap items-center gap-2.5">
              <input
                id="billing-redeem-code"
                v-model="codeInput"
                name="code"
                type="text"
                autocomplete="off"
                spellcheck="false"
                maxlength="64"
                placeholder="PH-PRO-XXXX-XXXX-XXXX"
                class="ph-input min-w-0 flex-1 rounded-xl px-3.5 py-2.5 font-mono text-sm tracking-wide"
              />
              <button
                type="submit"
                :disabled="redeeming || !codeInput.trim()"
                class="ph-btn ph-btn-primary shrink-0 rounded-xl px-5 py-2.5 text-xs font-semibold"
              >
                {{ redeeming ? '核销中…' : '立即兑换' }}
              </button>
            </div>

            <FeedbackBanner
              v-if="redeemFeedback"
              :type="redeemFeedback.type"
              :text="redeemFeedback.text"
              compact
              @dismiss="redeemFeedback = null"
            />
          </form>
        </section>
      </div>

      <!-- Entitlement Comparison Matrix -->
      <section class="ph-card min-w-0 overflow-hidden rounded-2xl">
        <div class="border-b border-[var(--ph-border)] px-6 py-4">
          <h2 class="text-base font-semibold text-[var(--ph-text)]">套餐权益对比</h2>
        </div>

        <div v-if="plans.length === 0" class="p-6">
          <PhStateCard compact variant="empty" title="暂无套餐配置数据" />
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full min-w-[560px] border-collapse text-left text-xs">
            <thead>
              <tr class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)]">
                <th class="px-6 py-3.5 font-medium text-[var(--ph-text-muted)]">权益项目</th>
                <th
                  v-for="plan in plans"
                  :key="plan.plan_tier"
                  class="px-6 py-3.5"
                  :class="
                    plan.plan_tier === currentPlan.plan_tier ? 'bg-[var(--ph-accent-soft)]/55' : ''
                  "
                >
                  <div class="flex flex-wrap items-center gap-2">
                    <span class="text-sm font-semibold text-[var(--ph-text)]">
                      {{ plan.display_name }}
                    </span>
                    <span
                      v-if="plan.plan_tier === currentPlan.plan_tier"
                      class="rounded-full bg-[var(--ph-accent)] px-2 py-0.5 text-[10px] font-semibold text-[var(--ph-on-accent)]"
                    >
                      当前套餐
                    </span>
                  </div>
                  <p class="ph-tabular mt-1 text-xs font-medium text-[var(--ph-text-secondary)]">
                    {{ formatMonthlyPrice(plan.monthly_price_cny) }}
                  </p>
                </th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="row in ENTITLEMENT_ROWS"
                :key="row.key"
                class="hover:bg-[var(--ph-surface-subtle)]/45"
              >
                <td class="px-6 py-3.5 font-medium text-[var(--ph-text-secondary)]">
                  {{ row.label }}
                </td>
                <td
                  v-for="plan in plans"
                  :key="`${row.key}-${plan.plan_tier}`"
                  class="ph-tabular px-6 py-3.5 text-sm font-semibold text-[var(--ph-text)]"
                  :class="
                    plan.plan_tier === currentPlan.plan_tier ? 'bg-[var(--ph-accent-soft)]/30' : ''
                  "
                >
                  {{ plan[row.key] }}
                  <span class="ml-1 text-[11px] font-normal text-[var(--ph-text-muted)]">
                    {{ row.unit }}
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>

      <!-- Personal Order History -->
      <section class="ph-card min-w-0 overflow-hidden rounded-2xl">
        <div class="border-b border-[var(--ph-border)] px-6 py-4">
          <h2 class="text-base font-semibold text-[var(--ph-text)]">升级与兑换记录</h2>
        </div>

        <div v-if="orders.length === 0" class="p-6">
          <PhStateCard
            compact
            variant="empty"
            title="暂无升级或兑换记录"
            description="核销席位兑换码或获得管理员授权后，流水将在此处展示。"
          />
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full min-w-[760px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-6 py-3 whitespace-nowrap">时间</th>
                <th class="px-3 py-3">来源</th>
                <th class="px-3 py-3">兑换码</th>
                <th class="px-3 py-3">套餐变更</th>
                <th class="px-3 py-3">时长</th>
                <th class="px-3 py-3">生效至</th>
                <th class="px-3 py-3 text-right">参考金额</th>
                <th class="px-6 py-3">状态</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="order in orders"
                :key="order.order_id"
                class="hover:bg-[var(--ph-surface-subtle)]/45"
              >
                <td
                  class="ph-tabular px-6 py-3.5 whitespace-nowrap text-[var(--ph-text-secondary)]"
                >
                  {{ formatDateTime(order.created_at) }}
                </td>
                <td class="px-3 py-3.5 whitespace-nowrap">
                  <span
                    class="inline-block rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
                  >
                    {{ formatSourceLabel(order.source) }}
                  </span>
                </td>
                <td class="px-3 py-3.5 font-mono text-[11px] text-[var(--ph-text-secondary)]">
                  {{ order.code_masked || '—' }}
                </td>
                <td class="px-3 py-3.5 whitespace-nowrap text-[var(--ph-text)]">
                  {{ formatPlanTierLabel(order.from_plan_tier) }} →
                  <span class="font-medium">{{ formatPlanTierLabel(order.to_plan_tier) }}</span>
                </td>
                <td class="ph-tabular px-3 py-3.5 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ order.duration_days > 0 ? `${order.duration_days} 天` : '—' }}
                </td>
                <td class="ph-tabular px-3 py-3.5 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ order.effective_until ? formatDateOnly(order.effective_until) : '永久' }}
                </td>
                <td
                  class="ph-tabular px-3 py-3.5 text-right whitespace-nowrap text-[var(--ph-text)]"
                >
                  {{ formatPrice(order.reference_price_cny) }}
                </td>
                <td class="px-6 py-3.5 whitespace-nowrap">
                  <span
                    class="inline-block rounded-md bg-[var(--ph-success-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-success)]"
                  >
                    {{ formatOrderStatusLabel(order.status) }}
                  </span>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </section>
    </template>
  </div>
</template>
