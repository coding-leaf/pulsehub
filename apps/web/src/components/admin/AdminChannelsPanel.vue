<script setup lang="ts">
import { computed, onMounted, onUnmounted, reactive, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { createAdminChannel, fetchAdminChannels, updateAdminChannel } from '@/services/admin';
import type { AdminChannelItem } from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const emit = defineEmits<{
  (e: 'updated', channels: AdminChannelItem[]): void;
}>();

const CHANNEL_KEY_PATTERN = /^[a-z][a-z0-9_]{1,31}$/;
const LOCKED_COMPLIANCE_CHANNEL = 'business_industry';
const LOCKED_COMPLIANCE_HINT = '商业与产业频道强制禁止投资建议与个股推荐';

const channels = ref<AdminChannelItem[]>([]);
const loading = ref(true);
const loaded = ref(false);
const loadError = ref<string | null>(null);
const togglingKey = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

// Create / Edit modal state
const modalOpen = ref(false);
const modalMode = ref<'create' | 'edit'>('create');
const submitting = ref(false);
const modalError = ref<string | null>(null);

const form = reactive({
  channel_key: '',
  display_name: '',
  description: '',
  sort_order: 10,
  enabled: true,
  forbid_investment_advice: false,
  forbid_stock_recommendation: false,
});

const isLockedComplianceChannel = computed(
  () => form.channel_key.trim().toLowerCase() === LOCKED_COMPLIANCE_CHANNEL,
);

const sortedChannels = computed(() =>
  channels.value
    .slice()
    .sort((a, b) => a.sort_order - b.sort_order || a.channel_key.localeCompare(b.channel_key)),
);

async function loadChannels(): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    channels.value = await fetchAdminChannels();
    loaded.value = true;
    emit('updated', channels.value);
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载频道列表失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  await loadChannels();
}

function enforceLockedPolicy(): void {
  if (isLockedComplianceChannel.value) {
    form.forbid_investment_advice = true;
    form.forbid_stock_recommendation = true;
  }
}

function openCreateModal(): void {
  modalMode.value = 'create';
  const maxOrder = channels.value.reduce((max, item) => Math.max(max, item.sort_order), 0);
  form.channel_key = '';
  form.display_name = '';
  form.description = '';
  form.sort_order = Math.min(999, maxOrder + 10);
  form.enabled = true;
  form.forbid_investment_advice = false;
  form.forbid_stock_recommendation = false;
  modalError.value = null;
  modalOpen.value = true;
}

function openEditModal(item: AdminChannelItem): void {
  modalMode.value = 'edit';
  form.channel_key = item.channel_key;
  form.display_name = item.display_name;
  form.description = item.description ?? '';
  form.sort_order = item.sort_order;
  form.enabled = item.enabled;
  form.forbid_investment_advice =
    item.channel_key === LOCKED_COMPLIANCE_CHANNEL
      ? true
      : Boolean(item.compliance_policy?.forbid_investment_advice);
  form.forbid_stock_recommendation =
    item.channel_key === LOCKED_COMPLIANCE_CHANNEL
      ? true
      : Boolean(item.compliance_policy?.forbid_stock_recommendation);
  modalError.value = null;
  modalOpen.value = true;
}

function closeModal(): void {
  if (submitting.value) return;
  modalOpen.value = false;
  modalError.value = null;
}

function mapChannelError(err: unknown, fallback: string): string {
  return formatApiErrorMessage(err, fallback, {
    notFound: '未找到目标频道，可能已被修改',
    match(_apiErr, lower) {
      if (lower.includes('business_industry') || lower.includes('compliance')) {
        return LOCKED_COMPLIANCE_HINT;
      }
      if (lower.includes('already') || lower.includes('exist') || lower.includes('duplicate')) {
        return '该频道标识 (channel_key) 已存在，请更换后重试';
      }
      return null;
    },
  });
}

async function handleToggleEnabled(item: AdminChannelItem): Promise<void> {
  if (togglingKey.value) return;
  togglingKey.value = item.channel_key;
  feedback.value = null;
  try {
    const updated = await updateAdminChannel(item.channel_key, { enabled: !item.enabled });
    channels.value = channels.value.map((ch) =>
      ch.channel_key === updated.channel_key ? updated : ch,
    );
    emit('updated', channels.value);
    feedback.value = {
      type: 'success',
      text: updated.enabled
        ? `已启用频道「${updated.display_name}」`
        : `已停用频道「${updated.display_name}」（历史事件保留，前台列表不再展示该频道入口）`,
    };
  } catch (err) {
    feedback.value = {
      type: 'error',
      text: mapChannelError(err, `切换频道「${item.display_name}」状态失败`),
    };
  } finally {
    togglingKey.value = null;
  }
}

async function handleSubmit(): Promise<void> {
  if (submitting.value) return;
  modalError.value = null;

  const key = form.channel_key.trim().toLowerCase();
  const displayName = form.display_name.trim();
  const description = form.description.trim();
  const sortOrder = Number(form.sort_order);

  if (modalMode.value === 'create' && !CHANNEL_KEY_PATTERN.test(key)) {
    modalError.value = '频道标识需以小写字母开头，仅含小写字母、数字和下划线（2–32 位）';
    return;
  }
  if (!displayName || displayName.length > 40) {
    modalError.value = '频道名称长度需在 1–40 个字符之间';
    return;
  }
  if (description.length > 200) {
    modalError.value = '频道描述不能超过 200 个字符';
    return;
  }
  if (!Number.isInteger(sortOrder) || sortOrder < 0 || sortOrder > 999) {
    modalError.value = '排序权重需为 0–999 之间的整数';
    return;
  }

  const locked = key === LOCKED_COMPLIANCE_CHANNEL;
  const compliancePolicy = {
    forbid_investment_advice: locked ? true : form.forbid_investment_advice,
    forbid_stock_recommendation: locked ? true : form.forbid_stock_recommendation,
  };

  submitting.value = true;
  try {
    if (modalMode.value === 'create') {
      const created = await createAdminChannel({
        channel_key: key,
        display_name: displayName,
        description,
        sort_order: sortOrder,
        enabled: form.enabled,
        compliance_policy: compliancePolicy,
      });
      channels.value = [...channels.value, created];
      emit('updated', channels.value);
      modalOpen.value = false;
      feedback.value = {
        type: 'success',
        text: `已新建频道「${created.display_name}」(${created.channel_key})`,
      };
    } else {
      const updated = await updateAdminChannel(form.channel_key, {
        display_name: displayName,
        description,
        sort_order: sortOrder,
        enabled: form.enabled,
        compliance_policy: compliancePolicy,
      });
      channels.value = channels.value.map((ch) =>
        ch.channel_key === updated.channel_key ? updated : ch,
      );
      emit('updated', channels.value);
      modalOpen.value = false;
      feedback.value = {
        type: 'success',
        text: `已更新频道「${updated.display_name}」(${updated.channel_key})，广场缓存版本已刷新`,
      };
    }
  } catch (err) {
    modalError.value = mapChannelError(
      err,
      modalMode.value === 'create' ? '新建频道失败，请稍后重试' : '更新频道失败，请稍后重试',
    );
  } finally {
    submitting.value = false;
  }
}

function handleKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && modalOpen.value && !submitting.value) {
    closeModal();
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleKeydown);
  void loadChannels();
});

onUnmounted(() => {
  window.removeEventListener('keydown', handleKeydown);
});

defineExpose({ reload });
</script>

<template>
  <div class="space-y-4">
    <!-- Feedback Banner -->
    <div
      v-if="feedback"
      :role="feedback.type === 'error' ? 'alert' : 'status'"
      aria-live="polite"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-4 py-2.5 text-xs',
        feedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span class="min-w-0 break-words">{{ feedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="feedback = null"
      >
        关闭
      </button>
    </div>

    <!-- Non-empty Refresh Error -->
    <div
      v-if="loadError && loaded"
      role="alert"
      class="flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-2.5 text-xs text-[var(--ph-danger)]"
    >
      <span class="min-w-0 break-words">{{ loadError }}</span>
      <button
        type="button"
        class="shrink-0 font-medium underline hover:opacity-80"
        @click="loadChannels"
      >
        重试
      </button>
    </div>

    <!-- Header & Controls -->
    <section class="ph-card rounded-xl p-5 space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">频道与合规策略管理</h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            直接控制公开广场顶部分类标签（资讯频道）的排序、名称与启停，以及 AI
            审核与摘要时的财经禁投顾、禁荐股等合规规则（不提供硬删除以避免悬空历史事件）。
            <span class="text-[var(--ph-text-secondary)]">{{ LOCKED_COMPLIANCE_HINT }}。</span>
          </p>
        </div>

        <div class="flex flex-wrap items-center gap-2">
          <button
            type="button"
            :disabled="loading"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="loadChannels"
          >
            {{ loading ? '刷新中...' : '刷新频道' }}
          </button>
          <button
            type="button"
            class="rounded-lg bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] dark:text-[#0f1414]"
            @click="openCreateModal"
          >
            新建频道
          </button>
        </div>
      </div>

      <!-- Loading Skeleton -->
      <div v-if="loading && !loaded" class="space-y-2" aria-busy="true">
        <div
          v-for="idx in 5"
          :key="idx"
          class="h-12 animate-pulse rounded-lg bg-[var(--ph-surface-subtle)]"
        />
      </div>

      <!-- Initial Error -->
      <div
        v-else-if="loadError && !loaded"
        class="rounded-xl border border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm text-[var(--ph-text)]">{{ loadError }}</p>
        <button
          type="button"
          class="mt-3 rounded-xl border border-[var(--ph-border-strong)] px-4 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)]"
          @click="loadChannels"
        >
          重试
        </button>
      </div>

      <!-- Empty State -->
      <div
        v-else-if="sortedChannels.length === 0"
        class="rounded-xl border border-dashed border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm font-medium text-[var(--ph-text)]">暂无频道配置</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          点击右上角「新建频道」添加第一个资讯频道
        </p>
      </div>

      <!-- Table -->
      <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[760px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-3 text-right whitespace-nowrap">排序</th>
                <th class="px-3 py-3">频道名称 / 标识</th>
                <th class="px-3 py-3">描述</th>
                <th class="px-3 py-3 whitespace-nowrap">合规策略</th>
                <th class="px-3 py-3 whitespace-nowrap">状态</th>
                <th class="px-3 py-3 whitespace-nowrap">更新时间</th>
                <th class="px-4 py-3 text-right whitespace-nowrap">操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="item in sortedChannels"
                :key="item.channel_key"
                class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
              >
                <td
                  class="ph-tabular px-4 py-3 text-right font-mono text-[var(--ph-text-secondary)]"
                >
                  {{ item.sort_order }}
                </td>
                <td class="px-3 py-3">
                  <div class="font-medium text-[var(--ph-text)]">{{ item.display_name }}</div>
                  <div class="mt-0.5 font-mono text-[11px] text-[var(--ph-text-muted)]">
                    {{ item.channel_key }}
                  </div>
                </td>
                <td class="max-w-[260px] px-3 py-3">
                  <span
                    v-if="item.description"
                    class="line-clamp-2 text-[var(--ph-text-secondary)]"
                    :title="item.description"
                  >
                    {{ item.description }}
                  </span>
                  <span v-else class="text-[var(--ph-text-muted)]">—</span>
                </td>
                <td class="px-3 py-3">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span
                      v-if="item.compliance_policy?.forbid_investment_advice"
                      :title="
                        item.channel_key === LOCKED_COMPLIANCE_CHANNEL
                          ? LOCKED_COMPLIANCE_HINT
                          : '禁止输出投资建议'
                      "
                      class="rounded-md bg-[var(--ph-warning-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-warning)]"
                    >
                      禁投顾
                    </span>
                    <span
                      v-if="item.compliance_policy?.forbid_stock_recommendation"
                      :title="
                        item.channel_key === LOCKED_COMPLIANCE_CHANNEL
                          ? LOCKED_COMPLIANCE_HINT
                          : '禁止推荐个股'
                      "
                      class="rounded-md bg-[var(--ph-warning-soft)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-warning)]"
                    >
                      禁荐股
                    </span>
                    <span
                      v-if="
                        !item.compliance_policy?.forbid_investment_advice &&
                        !item.compliance_policy?.forbid_stock_recommendation
                      "
                      class="text-[11px] text-[var(--ph-text-muted)]"
                    >
                      常规合规
                    </span>
                  </div>
                </td>
                <td class="px-3 py-3 whitespace-nowrap">
                  <span
                    :class="[
                      'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                      item.enabled
                        ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                        : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
                    ]"
                  >
                    {{ item.enabled ? '已启用' : '已停用' }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.updated_at) }}
                </td>
                <td class="px-4 py-3">
                  <div class="flex items-center justify-end gap-1.5 whitespace-nowrap">
                    <button
                      type="button"
                      role="switch"
                      :aria-checked="item.enabled"
                      :aria-label="`${item.enabled ? '停用' : '启用'}频道 ${item.display_name}`"
                      :disabled="togglingKey === item.channel_key"
                      :class="[
                        'rounded-lg border px-2 py-1 text-[11px] font-medium transition-colors disabled:opacity-50',
                        item.enabled
                          ? 'border-[var(--ph-border-strong)] bg-[var(--ph-surface)] text-[var(--ph-text-secondary)] hover:border-[var(--ph-danger)] hover:text-[var(--ph-danger)]'
                          : 'border-[var(--ph-success)]/40 bg-[var(--ph-success-soft)] text-[var(--ph-success)]',
                      ]"
                      @click="handleToggleEnabled(item)"
                    >
                      {{
                        togglingKey === item.channel_key ? '处理中' : item.enabled ? '停用' : '启用'
                      }}
                    </button>
                    <button
                      type="button"
                      class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2.5 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                      @click="openEditModal(item)"
                    >
                      编辑
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </section>

    <!-- Create / Edit Channel Modal -->
    <div
      v-if="modalOpen"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="admin-channel-modal-title"
      @click.self="closeModal"
    >
      <div class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl">
        <div class="flex items-start justify-between gap-3">
          <div>
            <h3
              id="admin-channel-modal-title"
              class="text-base font-semibold text-[var(--ph-text)]"
            >
              {{ modalMode === 'create' ? '新建频道' : '编辑频道' }}
            </h3>
            <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
              {{
                modalMode === 'create'
                  ? '创建新的资讯频道并设置合规约束'
                  : `修改频道 ${form.channel_key} 的展示与合规配置`
              }}
            </p>
          </div>
          <button
            type="button"
            :disabled="submitting"
            class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="closeModal"
          >
            关闭
          </button>
        </div>

        <form class="mt-4 space-y-3.5" novalidate @submit.prevent="handleSubmit">
          <div>
            <label
              for="admin-channel-key"
              class="block text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              频道标识 (channel_key) <span class="text-[var(--ph-danger)]">*</span>
            </label>
            <input
              id="admin-channel-key"
              v-model="form.channel_key"
              type="text"
              spellcheck="false"
              :disabled="modalMode === 'edit' || submitting"
              placeholder="如 macro_energy（小写字母开头，含数字/下划线）"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 font-mono text-xs text-[var(--ph-text)] placeholder:font-sans placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none disabled:cursor-not-allowed disabled:opacity-60"
              @input="enforceLockedPolicy"
            />
          </div>

          <div class="grid grid-cols-1 gap-3 sm:grid-cols-3">
            <div class="sm:col-span-2">
              <label
                for="admin-channel-name"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                显示名称 <span class="text-[var(--ph-danger)]">*</span>
              </label>
              <input
                id="admin-channel-name"
                v-model="form.display_name"
                type="text"
                maxlength="40"
                :disabled="submitting"
                placeholder="如 能源与大宗"
                class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
              />
            </div>

            <div>
              <label
                for="admin-channel-sort"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                排序 (0–999)
              </label>
              <input
                id="admin-channel-sort"
                v-model.number="form.sort_order"
                type="number"
                step="1"
                min="0"
                max="999"
                :disabled="submitting"
                class="ph-tabular mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
              />
            </div>
          </div>

          <div>
            <div class="flex items-center justify-between gap-2">
              <label
                for="admin-channel-desc"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                频道描述
              </label>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ form.description.length }} / 200
              </span>
            </div>
            <textarea
              id="admin-channel-desc"
              v-model="form.description"
              rows="2"
              maxlength="200"
              :disabled="submitting"
              placeholder="简要说明该频道覆盖的新闻范围（最多 200 字）"
              class="mt-1.5 w-full resize-none rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
          </div>

          <label class="flex cursor-pointer items-center gap-2 text-xs text-[var(--ph-text)]">
            <input
              v-model="form.enabled"
              type="checkbox"
              :disabled="submitting"
              class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)]"
            />
            <span>启用该频道（在前台广场导航展示）</span>
          </label>

          <!-- Compliance Policy -->
          <div
            class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-3.5 space-y-2.5"
          >
            <div class="flex items-center justify-between gap-2">
              <span class="text-xs font-semibold text-[var(--ph-text)]">合规约束策略</span>
              <span
                v-if="isLockedComplianceChannel"
                class="rounded-md bg-[var(--ph-warning-soft)] px-2 py-0.5 text-[10px] font-semibold text-[var(--ph-warning)]"
              >
                合规红线锁定
              </span>
            </div>

            <label
              :title="isLockedComplianceChannel ? LOCKED_COMPLIANCE_HINT : undefined"
              class="flex items-center gap-2 text-xs"
              :class="
                isLockedComplianceChannel
                  ? 'cursor-not-allowed text-[var(--ph-text-secondary)]'
                  : 'cursor-pointer text-[var(--ph-text)]'
              "
            >
              <input
                v-model="form.forbid_investment_advice"
                type="checkbox"
                :disabled="isLockedComplianceChannel || submitting"
                class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)] disabled:opacity-60"
              />
              <span>禁止输出投资建议（forbid_investment_advice）</span>
            </label>

            <label
              :title="isLockedComplianceChannel ? LOCKED_COMPLIANCE_HINT : undefined"
              class="flex items-center gap-2 text-xs"
              :class="
                isLockedComplianceChannel
                  ? 'cursor-not-allowed text-[var(--ph-text-secondary)]'
                  : 'cursor-pointer text-[var(--ph-text)]'
              "
            >
              <input
                v-model="form.forbid_stock_recommendation"
                type="checkbox"
                :disabled="isLockedComplianceChannel || submitting"
                class="h-3.5 w-3.5 rounded border-[var(--ph-border-strong)] accent-[var(--ph-accent)] disabled:opacity-60"
              />
              <span>禁止个股推荐（forbid_stock_recommendation）</span>
            </label>

            <p
              v-if="isLockedComplianceChannel"
              class="text-[11px] leading-relaxed text-[var(--ph-warning)]"
            >
              {{ LOCKED_COMPLIANCE_HINT }}
            </p>
          </div>

          <p
            v-if="modalError"
            role="alert"
            class="rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-3 py-2 text-xs text-[var(--ph-danger)]"
          >
            {{ modalError }}
          </p>

          <div class="flex items-center justify-end gap-2 pt-1">
            <button
              type="button"
              :disabled="submitting"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
              @click="closeModal"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="submitting"
              class="rounded-xl bg-[var(--ph-accent)] px-4 py-2 text-xs font-semibold text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-55 dark:text-[#0f1414]"
            >
              {{ submitting ? '保存中...' : modalMode === 'create' ? '确认新建' : '保存修改' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>
