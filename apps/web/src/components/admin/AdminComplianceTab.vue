<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import FeedbackBanner from '@/components/common/FeedbackBanner.vue';
import { formatApiErrorMessage } from '@/services/api';
import {
  COMPLIANCE_CATEGORY_LABELS,
  COMPLIANCE_RULE_TYPE_LABELS,
  COMPLIANCE_RULE_TYPE_OPTIONS,
  createComplianceRule,
  deleteComplianceRule,
  fetchComplianceLexiconSummary,
  fetchComplianceRules,
  resolveComplianceCategoryLabel,
  resolveRuleSourceLabel,
  testComplianceText,
  updateComplianceRule,
  type ComplianceLexiconSummary,
  type ComplianceTestResult,
  type SensitiveWordRule,
  type SensitiveWordRuleType,
} from '@/services/adminCompliance';
import { formatDateTime } from '@/utils/format';

type RuleTypeFilter = '' | SensitiveWordRuleType;

const emit = defineEmits<{
  feedback: [payload: { type: 'success' | 'error'; text: string }];
}>();

const CATEGORY_SELECT_OPTIONS = Object.entries(COMPLIANCE_CATEGORY_LABELS).map(
  ([value, label]) => ({
    value,
    label,
  }),
);

const QUICK_SAMPLES: ReadonlyArray<{ label: string; text: string }> = [
  { label: '硬拦截示例', text: '高薪刷单兼职日结，加群了解详情' },
  { label: '财经荐股示例', text: '机构给予买入评级，建议逢低买入满仓操作' },
  { label: '正常资讯示例', text: '央行发布年度货币政策执行报告，支持科技企业研发投入' },
];

// --- Section 1: Summary ---
const summary = ref<ComplianceLexiconSummary | null>(null);
const summaryLoading = ref(false);
const summaryError = ref<string | null>(null);
const categoriesExpanded = ref(true);

const formattedVersion = computed(() => {
  const raw = summary.value?.version?.trim();
  if (!raw) return '—';
  return raw.startsWith('v') || raw.startsWith('V') ? raw : `v${raw}`;
});

const categoryEntries = computed(() => {
  const counts = summary.value?.builtin_category_counts ?? {};
  return Object.entries(counts)
    .map(([key, count]) => ({
      key,
      label: resolveComplianceCategoryLabel(key),
      count,
    }))
    .sort((a, b) => b.count - a.count);
});

async function loadSummary(): Promise<void> {
  summaryLoading.value = true;
  summaryError.value = null;
  try {
    summary.value = await fetchComplianceLexiconSummary();
  } catch (err) {
    summaryError.value = formatApiErrorMessage(err, '加载合规词库概览失败，请稍后重试');
  } finally {
    summaryLoading.value = false;
  }
}

// --- Section 2: Live Compliance Tester ---
const testInput = ref('');
const testLastInput = ref('');
const testLoading = ref(false);
const testError = ref<string | null>(null);
const testResult = ref<ComplianceTestResult | null>(null);

const verdictMeta = computed(() => {
  const action = testResult.value?.action;
  if (action === 'block') {
    return {
      label: '硬拦截',
      badgeClass:
        'border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
    };
  }
  if (action === 'sanitize') {
    return {
      label: '脱敏放行',
      badgeClass:
        'border-[var(--ph-warning)]/35 bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]',
    };
  }
  return {
    label: '合规通过',
    badgeClass:
      'border-[var(--ph-success)]/35 bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
  };
});

const showSanitizedPreview = computed(() => {
  if (!testResult.value) return false;
  return (
    testResult.value.action === 'sanitize' ||
    (testResult.value.sanitized_text !== '' &&
      testResult.value.sanitized_text !== testLastInput.value)
  );
});

function applyQuickSample(text: string): void {
  testInput.value = text;
  testError.value = null;
}

function clearTester(): void {
  testInput.value = '';
  testLastInput.value = '';
  testResult.value = null;
  testError.value = null;
}

async function runComplianceTest(): Promise<void> {
  if (testLoading.value) return;
  const text = testInput.value.trim();
  if (!text) {
    testError.value = '请输入待检测文本';
    return;
  }
  testLoading.value = true;
  testError.value = null;
  try {
    const res = await testComplianceText(text);
    testLastInput.value = text;
    testResult.value = res;
  } catch (err) {
    testError.value = formatApiErrorMessage(err, '执行合规检测失败，请稍后重试');
  } finally {
    testLoading.value = false;
  }
}

// --- Section 3: Dynamic Rules CRUD ---
const rules = ref<SensitiveWordRule[]>([]);
const rulesTotal = ref(0);
const rulesLoading = ref(false);
const rulesLoaded = ref(false);
const rulesError = ref<string | null>(null);
const typeFilter = ref<RuleTypeFilter>('');
const searchInput = ref('');
const activeSearch = ref('');

const actionFeedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);
const busyRuleIds = ref<Record<string, boolean>>({});
const confirmingDeleteId = ref<string | null>(null);

const createFormOpen = ref(false);
const createSubmitting = ref(false);
const createError = ref<string | null>(null);
const createForm = reactive({
  term: '',
  rule_type: 'block' as SensitiveWordRuleType,
  category: 'custom',
  note: '',
  enabled: true,
});

const typeFilterTabs: ReadonlyArray<{ value: RuleTypeFilter; label: string }> = [
  { value: '', label: '全部' },
  { value: 'block', label: '硬拦截词' },
  { value: 'allow_context', label: '白名单例外' },
  { value: 'finance_advice', label: '财经荐股词' },
];

function ruleTypeBadgeClass(ruleType: SensitiveWordRuleType): string {
  if (ruleType === 'block') {
    return 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]';
  }
  if (ruleType === 'allow_context') {
    return 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]';
  }
  return 'bg-[var(--ph-warning-soft)] text-[var(--ph-warning)]';
}

async function loadRules(): Promise<void> {
  rulesLoading.value = true;
  rulesError.value = null;
  try {
    const res = await fetchComplianceRules({
      rule_type: typeFilter.value || undefined,
      q: activeSearch.value || undefined,
    });
    rules.value = res.items;
    rulesTotal.value = res.total;
    rulesLoaded.value = true;
  } catch (err) {
    rulesError.value = formatApiErrorMessage(err, '加载动态词条列表失败，请稍后重试');
  } finally {
    rulesLoading.value = false;
  }
}

function selectTypeFilter(next: RuleTypeFilter): void {
  if (typeFilter.value === next) return;
  typeFilter.value = next;
  confirmingDeleteId.value = null;
  void loadRules();
}

function handleSearchRules(): void {
  activeSearch.value = searchInput.value.trim();
  confirmingDeleteId.value = null;
  void loadRules();
}

function handleResetSearch(): void {
  searchInput.value = '';
  activeSearch.value = '';
  confirmingDeleteId.value = null;
  void loadRules();
}

function openCreateForm(): void {
  createForm.term = '';
  createForm.rule_type = typeFilter.value || 'block';
  createForm.category =
    createForm.rule_type === 'finance_advice' ? 'finance_advice' : 'custom';
  createForm.note = '';
  createForm.enabled = true;
  createError.value = null;
  createFormOpen.value = true;
}

function closeCreateForm(): void {
  if (createSubmitting.value) return;
  createFormOpen.value = false;
  createError.value = null;
}

async function handleCreateRule(): Promise<void> {
  if (createSubmitting.value) return;
  const term = createForm.term.trim();
  const category = createForm.category.trim() || 'custom';
  const note = createForm.note.trim();

  if (!term) {
    createError.value = '请输入词条内容';
    return;
  }
  if (term.length > 80) {
    createError.value = '词条长度不能超过 80 个字符';
    return;
  }
  if (note.length > 200) {
    createError.value = '备注长度不能超过 200 个字符';
    return;
  }

  createSubmitting.value = true;
  createError.value = null;
  try {
    const created = await createComplianceRule({
      term,
      rule_type: createForm.rule_type,
      category,
      enabled: createForm.enabled,
      note,
    });
    createFormOpen.value = false;
    const msg = `已新增${COMPLIANCE_RULE_TYPE_LABELS[created.rule_type]}「${created.term}」`;
    actionFeedback.value = { type: 'success', text: msg };
    emit('feedback', { type: 'success', text: msg });
    await Promise.allSettled([loadRules(), loadSummary()]);
  } catch (err) {
    createError.value = formatApiErrorMessage(err, '新增词条失败，请稍后重试');
  } finally {
    createSubmitting.value = false;
  }
}

async function handleToggleRule(rule: SensitiveWordRule): Promise<void> {
  if (busyRuleIds.value[rule.rule_id]) return;
  busyRuleIds.value = { ...busyRuleIds.value, [rule.rule_id]: true };
  actionFeedback.value = null;
  const nextEnabled = !rule.enabled;
  try {
    const updated = await updateComplianceRule(rule.rule_id, { enabled: nextEnabled });
    rules.value = rules.value.map((item) =>
      item.rule_id === updated.rule_id ? updated : item,
    );
    const msg = `已${updated.enabled ? '启用' : '停用'}词条「${updated.term}」`;
    actionFeedback.value = { type: 'success', text: msg };
    emit('feedback', { type: 'success', text: msg });
    void loadSummary();
  } catch (err) {
    const msg = formatApiErrorMessage(err, `更新词条「${rule.term}」状态失败`);
    actionFeedback.value = { type: 'error', text: msg };
    emit('feedback', { type: 'error', text: msg });
  } finally {
    const next = { ...busyRuleIds.value };
    delete next[rule.rule_id];
    busyRuleIds.value = next;
  }
}

function requestDeleteRule(ruleId: string): void {
  if (busyRuleIds.value[ruleId]) return;
  confirmingDeleteId.value = ruleId;
}

function cancelDeleteRule(): void {
  confirmingDeleteId.value = null;
}

async function confirmDeleteRule(rule: SensitiveWordRule): Promise<void> {
  if (busyRuleIds.value[rule.rule_id]) return;
  busyRuleIds.value = { ...busyRuleIds.value, [rule.rule_id]: true };
  actionFeedback.value = null;
  try {
    await deleteComplianceRule(rule.rule_id);
    rules.value = rules.value.filter((item) => item.rule_id !== rule.rule_id);
    rulesTotal.value = Math.max(0, rulesTotal.value - 1);
    confirmingDeleteId.value = null;
    const msg = `已删除词条「${rule.term}」`;
    actionFeedback.value = { type: 'success', text: msg };
    emit('feedback', { type: 'success', text: msg });
    void loadSummary();
  } catch (err) {
    const msg = formatApiErrorMessage(err, `删除词条「${rule.term}」失败`);
    actionFeedback.value = { type: 'error', text: msg };
    emit('feedback', { type: 'error', text: msg });
  } finally {
    const next = { ...busyRuleIds.value };
    delete next[rule.rule_id];
    busyRuleIds.value = next;
  }
}

async function reload(): Promise<void> {
  await Promise.allSettled([loadSummary(), loadRules()]);
}

onMounted(() => {
  void reload();
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <!-- Section 1: Built-in Lexicon Overview -->
    <section class="ph-card rounded-xl p-5 space-y-4" aria-labelledby="compliance-summary-heading">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <h2 id="compliance-summary-heading" class="text-sm font-semibold text-[var(--ph-text)]">
          内置底线词库概览
        </h2>
        <button
          v-if="categoryEntries.length > 0"
          type="button"
          class="text-xs font-medium text-[var(--ph-accent)] hover:underline"
          @click="categoriesExpanded = !categoriesExpanded"
        >
          {{ categoriesExpanded ? '收起分类' : '展开分类' }}
        </button>
      </div>

      <FeedbackBanner
        v-if="summaryError && summary"
        type="error"
        :text="summaryError"
        :dismissible="false"
      >
        <template #actions>
          <button
            type="button"
            class="shrink-0 font-medium underline hover:opacity-80"
            @click="loadSummary"
          >
            重试
          </button>
        </template>
      </FeedbackBanner>

      <div
        v-if="summaryLoading && !summary"
        class="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5"
        aria-busy="true"
      >
        <div
          v-for="idx in 5"
          :key="idx"
          class="h-20 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <div
        v-else-if="summaryError && !summary"
        class="rounded-xl border border-[var(--ph-border)] p-6 text-center"
      >
        <p class="text-sm text-[var(--ph-text)]">{{ summaryError }}</p>
        <button
          type="button"
          class="mt-3 rounded-xl border border-[var(--ph-border-strong)] px-4 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadSummary"
        >
          重试
        </button>
      </div>

      <template v-else-if="summary">
        <div class="grid grid-cols-2 gap-3 sm:grid-cols-3 lg:grid-cols-5">
          <div class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">词库版本</p>
            <p
              data-testid="summary-version"
              class="ph-tabular mt-1.5 font-mono text-xl font-semibold text-[var(--ph-text)]"
            >
              {{ formattedVersion }}
            </p>
          </div>
          <div class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">Tier-1 硬拦截词</p>
            <p
              data-testid="summary-tier1-count"
              class="ph-tabular mt-1.5 text-xl font-semibold text-[var(--ph-text)]"
            >
              {{ summary.builtin_tier1_count }}
            </p>
          </div>
          <div class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">领导人脱敏</p>
            <p
              data-testid="summary-leader-count"
              class="ph-tabular mt-1.5 text-xl font-semibold text-[var(--ph-text)]"
            >
              {{ summary.builtin_leader_count }}
            </p>
          </div>
          <div class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3">
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">财经合规规则</p>
            <p
              data-testid="summary-finance-count"
              class="ph-tabular mt-1.5 text-xl font-semibold text-[var(--ph-text)]"
            >
              {{ summary.builtin_finance_rule_count }}
            </p>
          </div>
          <div
            class="col-span-2 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] px-4 py-3 sm:col-span-1"
          >
            <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">动态扩展词</p>
            <p
              data-testid="summary-dynamic-total"
              class="ph-tabular mt-1.5 text-xl font-semibold text-[var(--ph-text)]"
            >
              {{ summary.dynamic_counts.total }}
            </p>
            <p class="ph-tabular mt-0.5 text-[11px] text-[var(--ph-text-muted)]">
              拦 {{ summary.dynamic_counts.block }} · 白 {{ summary.dynamic_counts.allow_context }} ·
              财 {{ summary.dynamic_counts.finance_advice }}
            </p>
          </div>
        </div>

        <div
          v-if="categoriesExpanded && categoryEntries.length > 0"
          data-testid="category-pills"
          class="flex flex-wrap gap-2 pt-1"
        >
          <span
            v-for="entry in categoryEntries"
            :key="entry.key"
            class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-xs text-[var(--ph-text-secondary)]"
          >
            <span>{{ entry.label }}</span>
            <span class="ph-tabular font-semibold text-[var(--ph-text)]">{{ entry.count }}</span>
          </span>
        </div>
      </template>
    </section>

    <!-- Section 2: Live Compliance Tester -->
    <section class="ph-card rounded-xl p-5 space-y-4" aria-labelledby="compliance-tester-heading">
      <div class="flex flex-wrap items-center justify-between gap-2">
        <h2 id="compliance-tester-heading" class="text-sm font-semibold text-[var(--ph-text)]">
          在线合规检测台
        </h2>
        <div class="flex flex-wrap items-center gap-1.5">
          <button
            v-for="sample in QUICK_SAMPLES"
            :key="sample.label"
            type="button"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
            @click="applyQuickSample(sample.text)"
          >
            {{ sample.label }}
          </button>
        </div>
      </div>

      <form class="space-y-3" @submit.prevent="runComplianceTest">
        <label for="compliance-test-input" class="sr-only">待检测文本</label>
        <textarea
          id="compliance-test-input"
          v-model="testInput"
          rows="3"
          placeholder="输入待检测文本..."
          class="ph-input w-full resize-y rounded-xl px-3.5 py-2.5 text-sm placeholder:text-[var(--ph-text-muted)]"
        />

        <div class="flex flex-wrap items-center justify-end gap-2">
          <button
            v-if="testInput || testResult"
            type="button"
            :disabled="testLoading"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="clearTester"
          >
            清空
          </button>
          <button
            type="submit"
            :disabled="testLoading"
            data-testid="run-compliance-test-btn"
            class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-medium text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
          >
            {{ testLoading ? '检测中...' : '执行检测' }}
          </button>
        </div>
      </form>

      <FeedbackBanner
        v-if="testError"
        type="error"
        :text="testError"
        compact
        @dismiss="testError = null"
      />

      <div
        v-if="testResult"
        data-testid="compliance-test-result"
        class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4 space-y-3"
      >
        <div class="flex flex-wrap items-center gap-2.5">
          <span
            data-testid="test-verdict-badge"
            :class="[
              'inline-flex items-center rounded-lg border px-2.5 py-1 text-xs font-semibold',
              verdictMeta.badgeClass,
            ]"
          >
            {{ verdictMeta.label }}
          </span>
          <span class="ph-tabular text-xs text-[var(--ph-text-muted)]">
            硬拦截 {{ testResult.hard_block_matches.length }} · 荐股信号
            {{ testResult.finance_advice_matches.length }} · 领导人提及
            {{ testResult.leader_mentions.length }}
          </span>
        </div>

        <div v-if="testResult.hard_block_matches.length > 0" class="space-y-1.5">
          <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">硬拦截命中</p>
          <div class="flex flex-wrap gap-2">
            <span
              v-for="(hit, idx) in testResult.hard_block_matches"
              :key="`${hit.term}-${hit.source}-${idx}`"
              class="inline-flex items-center gap-1.5 rounded-lg border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-xs text-[var(--ph-danger)]"
            >
              <span class="font-medium">{{ hit.term }}</span>
              <span class="opacity-80">{{ resolveComplianceCategoryLabel(hit.category) }}</span>
              <span
                class="rounded bg-[var(--ph-surface)]/80 px-1.5 py-0.5 text-[10px] font-semibold"
              >
                {{ resolveRuleSourceLabel(hit.source) }}
              </span>
            </span>
          </div>
        </div>

        <div v-if="testResult.finance_advice_matches.length > 0" class="space-y-1.5">
          <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">财经荐股信号</p>
          <div class="flex flex-wrap gap-2">
            <span
              v-for="(term, idx) in testResult.finance_advice_matches"
              :key="`${term}-${idx}`"
              class="inline-flex items-center rounded-lg border border-[var(--ph-warning)]/30 bg-[var(--ph-warning-soft)] px-2.5 py-1 text-xs font-medium text-[var(--ph-warning)]"
            >
              {{ term }}
            </span>
          </div>
        </div>

        <div v-if="testResult.leader_mentions.length > 0" class="space-y-1.5">
          <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">领导人提及</p>
          <div class="flex flex-wrap gap-2">
            <span
              v-for="(name, idx) in testResult.leader_mentions"
              :key="`${name}-${idx}`"
              class="inline-flex items-center rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2.5 py-1 text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              {{ name }}
            </span>
          </div>
        </div>

        <div v-if="showSanitizedPreview" class="space-y-1.5">
          <p class="text-[11px] font-medium text-[var(--ph-text-muted)]">脱敏后预览</p>
          <p
            data-testid="sanitized-preview"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-2 text-xs leading-relaxed text-[var(--ph-text)] break-words"
          >
            {{ testResult.sanitized_text }}
          </p>
        </div>
      </div>
    </section>

    <!-- Section 3: Dynamic Lexicon Management -->
    <section class="ph-card rounded-xl p-5 space-y-4" aria-labelledby="compliance-rules-heading">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div class="flex items-center gap-2">
          <h2 id="compliance-rules-heading" class="text-sm font-semibold text-[var(--ph-text)]">
            动态词库管理
          </h2>
          <span
            class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)]"
          >
            {{ rulesTotal }} 条
          </span>
        </div>

        <button
          type="button"
          data-testid="toggle-create-rule-btn"
          class="rounded-xl bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)]"
          @click="createFormOpen ? closeCreateForm() : openCreateForm()"
        >
          {{ createFormOpen ? '收起表单' : '新增词条' }}
        </button>
      </div>

      <FeedbackBanner
        v-if="actionFeedback"
        :type="actionFeedback.type"
        :text="actionFeedback.text"
        compact
        @dismiss="actionFeedback = null"
      />

      <!-- Inline Create Form -->
      <form
        v-if="createFormOpen"
        data-testid="create-rule-form"
        class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] p-4 space-y-3"
        @submit.prevent="handleCreateRule"
      >
        <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-4">
          <div>
            <label
              for="compliance-rule-term"
              class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
            >
              词条 <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="compliance-rule-term"
              v-model="createForm.term"
              type="text"
              maxlength="80"
              placeholder="输入词条..."
              class="ph-input mt-1 w-full rounded-lg bg-[var(--ph-surface)] px-3 py-1.5 text-xs placeholder:text-[var(--ph-text-muted)]"
            />
          </div>

          <div>
            <label
              for="compliance-rule-type"
              class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
            >
              规则类型
            </label>
            <select
              id="compliance-rule-type"
              v-model="createForm.rule_type"
              class="ph-input mt-1 w-full rounded-lg bg-[var(--ph-surface)] px-3 py-1.5 text-xs"
            >
              <option
                v-for="opt in COMPLIANCE_RULE_TYPE_OPTIONS"
                :key="opt.value"
                :value="opt.value"
              >
                {{ opt.label }}
              </option>
            </select>
          </div>

          <div>
            <label
              for="compliance-rule-category"
              class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
            >
              分类
            </label>
            <select
              id="compliance-rule-category"
              v-model="createForm.category"
              class="ph-input mt-1 w-full rounded-lg bg-[var(--ph-surface)] px-3 py-1.5 text-xs"
            >
              <option v-for="opt in CATEGORY_SELECT_OPTIONS" :key="opt.value" :value="opt.value">
                {{ opt.label }}
              </option>
            </select>
          </div>

          <div>
            <label
              for="compliance-rule-note"
              class="block text-[11px] font-medium text-[var(--ph-text-secondary)]"
            >
              备注
            </label>
            <input
              id="compliance-rule-note"
              v-model="createForm.note"
              type="text"
              maxlength="200"
              placeholder="选填（最多 200 字）"
              class="ph-input mt-1 w-full rounded-lg bg-[var(--ph-surface)] px-3 py-1.5 text-xs placeholder:text-[var(--ph-text-muted)]"
            />
          </div>
        </div>

        <p
          v-if="createForm.rule_type === 'allow_context'"
          class="text-[11px] text-[var(--ph-warning)]"
        >
          白名单例外仅放宽动态词与上下文误判，无法覆盖内置 Tier-1 硬拦截词库。
        </p>

        <FeedbackBanner
          v-if="createError"
          type="error"
          :text="createError"
          compact
          @dismiss="createError = null"
        />

        <div class="flex flex-wrap items-center justify-between gap-3 pt-1">
          <label class="inline-flex items-center gap-2 text-xs text-[var(--ph-text-secondary)]">
            <input
              v-model="createForm.enabled"
              type="checkbox"
              class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
            />
            立即启用
          </label>

          <div class="flex items-center gap-2">
            <button
              type="button"
              :disabled="createSubmitting"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
              @click="closeCreateForm"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="createSubmitting"
              data-testid="submit-create-rule-btn"
              class="rounded-xl bg-[var(--ph-accent)] px-4 py-1.5 text-xs font-medium text-[var(--ph-on-accent)] hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
            >
              {{ createSubmitting ? '保存中...' : '保存词条' }}
            </button>
          </div>
        </div>
      </form>

      <!-- Filter Bar -->
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div
          role="group"
          aria-label="按规则类型筛选"
          class="inline-flex flex-wrap rounded-xl bg-[var(--ph-surface-recessed)] p-1"
        >
          <button
            v-for="tab in typeFilterTabs"
            :key="tab.value || 'all'"
            type="button"
            :aria-pressed="typeFilter === tab.value"
            :data-testid="`filter-type-${tab.value || 'all'}`"
            :class="[
              'rounded-lg px-3 py-1 text-xs font-medium transition-colors',
              typeFilter === tab.value
                ? 'bg-[var(--ph-surface-elevated)] text-[var(--ph-text)] shadow-2xs'
                : 'text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]',
            ]"
            @click="selectTypeFilter(tab.value)"
          >
            {{ tab.label }}
          </button>
        </div>

        <form class="flex flex-wrap items-center gap-2" @submit.prevent="handleSearchRules">
          <label for="compliance-rules-search" class="sr-only">搜索词条关键词</label>
          <input
            id="compliance-rules-search"
            v-model="searchInput"
            type="search"
            placeholder="搜索词条或备注..."
            class="ph-input w-48 rounded-xl px-3 py-1.5 text-xs placeholder:text-[var(--ph-text-muted)]"
          />
          <button
            type="submit"
            :disabled="rulesLoading"
            class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
          >
            搜索
          </button>
          <button
            v-if="searchInput || activeSearch"
            type="button"
            :disabled="rulesLoading"
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
            @click="handleResetSearch"
          >
            重置
          </button>
        </form>
      </div>

      <FeedbackBanner
        v-if="rulesError && rulesLoaded"
        type="error"
        :text="rulesError"
        :dismissible="false"
      >
        <template #actions>
          <button
            type="button"
            class="shrink-0 font-medium underline hover:opacity-80"
            @click="loadRules"
          >
            重试
          </button>
        </template>
      </FeedbackBanner>

      <!-- Loading -->
      <div v-if="rulesLoading && !rulesLoaded" class="space-y-2" aria-busy="true">
        <div
          v-for="idx in 4"
          :key="idx"
          class="h-11 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <!-- Initial Error -->
      <div
        v-else-if="rulesError && !rulesLoaded"
        class="rounded-xl border border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm text-[var(--ph-text)]">{{ rulesError }}</p>
        <button
          type="button"
          class="mt-3 rounded-xl border border-[var(--ph-border-strong)] px-4 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadRules"
        >
          重试
        </button>
      </div>

      <!-- Empty -->
      <div
        v-else-if="rules.length === 0"
        class="rounded-xl border border-dashed border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm font-medium text-[var(--ph-text)]">暂无匹配的动态词条</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          点击「新增词条」添加自定义拦截、例外或财经合规规则
        </p>
      </div>

      <!-- Table -->
      <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[700px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-3">词条</th>
                <th class="px-3 py-3 whitespace-nowrap">类型</th>
                <th class="px-3 py-3 whitespace-nowrap">分类</th>
                <th class="px-3 py-3">备注</th>
                <th class="px-3 py-3 whitespace-nowrap">状态</th>
                <th class="px-3 py-3 whitespace-nowrap">更新时间</th>
                <th class="px-4 py-3 text-right whitespace-nowrap">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="rule in rules"
                :key="rule.rule_id"
                :data-testid="`rule-row-${rule.rule_id}`"
                class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
              >
                <td class="px-4 py-3 font-medium text-[var(--ph-text)]">
                  {{ rule.term }}
                </td>
                <td class="px-3 py-3 whitespace-nowrap">
                  <span
                    :class="[
                      'rounded-md px-2 py-0.5 text-[11px] font-medium',
                      ruleTypeBadgeClass(rule.rule_type),
                    ]"
                  >
                    {{ COMPLIANCE_RULE_TYPE_LABELS[rule.rule_type] ?? rule.rule_type }}
                  </span>
                </td>
                <td class="px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ resolveComplianceCategoryLabel(rule.category) }}
                </td>
                <td class="max-w-[220px] truncate px-3 py-3 text-[var(--ph-text-secondary)]">
                  {{ rule.note || '—' }}
                </td>
                <td class="px-3 py-3 whitespace-nowrap">
                  <span
                    :class="[
                      'rounded-md px-2 py-0.5 text-[11px] font-medium',
                      rule.enabled
                        ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                        : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
                    ]"
                  >
                    {{ rule.enabled ? '已启用' : '已停用' }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(rule.updated_at || rule.created_at) }}
                </td>
                <td class="px-4 py-3 text-right whitespace-nowrap">
                  <div class="inline-flex items-center gap-1.5">
                    <button
                      type="button"
                      :disabled="Boolean(busyRuleIds[rule.rule_id])"
                      :data-testid="`toggle-rule-${rule.rule_id}`"
                      class="rounded-lg border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)] disabled:opacity-50"
                      @click="handleToggleRule(rule)"
                    >
                      {{ rule.enabled ? '停用' : '启用' }}
                    </button>

                    <template v-if="confirmingDeleteId === rule.rule_id">
                      <button
                        type="button"
                        :disabled="Boolean(busyRuleIds[rule.rule_id])"
                        :data-testid="`confirm-delete-rule-${rule.rule_id}`"
                        class="rounded-lg bg-[var(--ph-danger)] px-2.5 py-1 text-[11px] font-semibold text-[var(--ph-on-danger)] hover:opacity-90 disabled:opacity-50"
                        @click="confirmDeleteRule(rule)"
                      >
                        确认删除
                      </button>
                      <button
                        type="button"
                        :disabled="Boolean(busyRuleIds[rule.rule_id])"
                        class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
                        @click="cancelDeleteRule"
                      >
                        取消
                      </button>
                    </template>
                    <button
                      v-else
                      type="button"
                      :disabled="Boolean(busyRuleIds[rule.rule_id])"
                      :data-testid="`delete-rule-${rule.rule_id}`"
                      class="rounded-lg border border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-danger)] transition-colors hover:border-[var(--ph-danger)] disabled:opacity-50"
                      @click="requestDeleteRule(rule.rule_id)"
                    >
                      删除
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </section>
  </div>
</template>
