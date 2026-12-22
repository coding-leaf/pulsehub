<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminUsers, revokeAdminUserSessions, updateAdminUser } from '@/services/admin';
import { useAuthStore } from '@/stores/auth';
import type {
  AdminUserItem,
  AdminUserPlanTier,
  AdminUserRole,
  AdminUserStatus,
  AdminUserUpdateRequest,
} from '@/types/admin';
import { formatDateTime } from '@/utils/format';

const emit = defineEmits<{
  (e: 'updated'): void;
}>();

const authStore = useAuthStore();
const PAGE_SIZE = 20;

const searchInput = ref('');
const activeQuery = ref('');
const statusFilter = ref<AdminUserStatus | ''>('');
const roleFilter = ref<AdminUserRole | ''>('');
const planFilter = ref<AdminUserPlanTier | ''>('');

const page = ref(1);
const total = ref(0);
const users = ref<AdminUserItem[]>([]);
const loading = ref(false);
const loaded = ref(false);
const loadError = ref<string | null>(null);
const feedback = ref<{ type: 'success' | 'error'; text: string } | null>(null);

interface PendingUserAction {
  kind: 'status' | 'role' | 'plan' | 'revoke';
  user: AdminUserItem;
  title: string;
  summary: string;
  danger: boolean;
  patch?: AdminUserUpdateRequest;
}

const pendingAction = ref<PendingUserAction | null>(null);
const actionReason = ref('');
const submittingAction = ref(false);
const modalError = ref<string | null>(null);

const currentUserId = computed(() => authStore.user?.user_id ?? null);
const totalPages = computed(() => Math.max(1, Math.ceil(total.value / PAGE_SIZE)));

function isSelf(item: AdminUserItem): boolean {
  return Boolean(currentUserId.value && item.user_id === currentUserId.value);
}

async function loadUsers(targetPage = page.value): Promise<void> {
  loading.value = true;
  loadError.value = null;
  try {
    const res = await fetchAdminUsers({
      q: activeQuery.value || undefined,
      status: statusFilter.value || undefined,
      role: roleFilter.value || undefined,
      plan_tier: planFilter.value || undefined,
      page: targetPage,
      page_size: PAGE_SIZE,
    });
    page.value = res.page;
    total.value = res.total;
    users.value = res.items;
    loaded.value = true;
  } catch (err) {
    loadError.value = formatApiErrorMessage(err, '加载用户列表失败，请稍后重试');
  } finally {
    loading.value = false;
  }
}

async function reload(): Promise<void> {
  await loadUsers(page.value);
}

function handleSearch(): void {
  activeQuery.value = searchInput.value.trim();
  page.value = 1;
  void loadUsers(1);
}

function handleFilterChange(): void {
  page.value = 1;
  void loadUsers(1);
}

function handleResetFilters(): void {
  searchInput.value = '';
  activeQuery.value = '';
  statusFilter.value = '';
  roleFilter.value = '';
  planFilter.value = '';
  page.value = 1;
  void loadUsers(1);
}

function goToPage(nextPage: number): void {
  if (loading.value || nextPage < 1 || nextPage > totalPages.value || nextPage === page.value) {
    return;
  }
  void loadUsers(nextPage);
}

function openStatusAction(user: AdminUserItem): void {
  if (isSelf(user) && user.status === 'active') return;
  const nextStatus: AdminUserStatus = user.status === 'active' ? 'disabled' : 'active';
  pendingAction.value = {
    kind: 'status',
    user,
    title: nextStatus === 'disabled' ? '确认禁用用户账号' : '确认恢复启用账号',
    summary:
      nextStatus === 'disabled'
        ? `将禁用「${user.email}」，并立即递增会话版本（token_version +1）使其全部在线设备 0 延迟下线。`
        : `将恢复启用「${user.email}」，用户可重新登录使用平台服务。`,
    danger: nextStatus === 'disabled',
    patch: { status: nextStatus },
  };
  actionReason.value = '';
  modalError.value = null;
}

function openPlanAction(user: AdminUserItem): void {
  const nextPlan: AdminUserPlanTier = user.plan_tier === 'pro' ? 'beta_free' : 'pro';
  pendingAction.value = {
    kind: 'plan',
    user,
    title: '确认切换用户套餐',
    summary: `将「${user.email}」的套餐由 ${user.plan_tier === 'pro' ? '专业版 (pro)' : '公测免费版 (beta_free)'} 切换为 ${nextPlan === 'pro' ? '专业版 (pro)' : '公测免费版 (beta_free)'}。`,
    danger: false,
    patch: { plan_tier: nextPlan },
  };
  actionReason.value = '';
  modalError.value = null;
}

function openRoleAction(user: AdminUserItem): void {
  if (isSelf(user) && user.role === 'admin') return;
  const nextRole: AdminUserRole = user.role === 'admin' ? 'user' : 'admin';
  pendingAction.value = {
    kind: 'role',
    user,
    title: nextRole === 'admin' ? '确认授予管理员角色' : '确认降级为普通成员',
    summary:
      nextRole === 'admin'
        ? `将「${user.email}」提升为管理员（admin），并立即刷新其会话版本要求重新登录以生效新权限。`
        : `将「${user.email}」降级为普通成员（user），并立即递增会话版本（token_version +1）使其旧管理员令牌失效。`,
    danger: nextRole === 'user',
    patch: { role: nextRole },
  };
  actionReason.value = '';
  modalError.value = null;
}

function openRevokeAction(user: AdminUserItem): void {
  pendingAction.value = {
    kind: 'revoke',
    user,
    title: '确认强制踢下线全部会话',
    summary: `将递增「${user.email}」的会话版本号（token_version +1）并立即刷新缓存，所有已签发令牌将即时失效。`,
    danger: true,
  };
  actionReason.value = '';
  modalError.value = null;
}

function closeModal(): void {
  if (submittingAction.value) return;
  pendingAction.value = null;
  modalError.value = null;
}

function mapAdminUserError(err: unknown, fallback: string): string {
  return formatApiErrorMessage(err, fallback, {
    notFound: '未找到目标用户，可能已被移除',
    match(_apiErr, lower) {
      if (lower.includes('last') && lower.includes('admin')) {
        return '系统至少需保留一名处于启用状态的管理员，无法禁用或降级最后一名管理员';
      }
      if (
        (lower.includes('own') || lower.includes('self') || lower.includes('yourself')) &&
        lower.includes('disable')
      ) {
        return '不允许禁用当前登录的管理员账号';
      }
      if (
        (lower.includes('own') || lower.includes('self') || lower.includes('yourself')) &&
        (lower.includes('demote') || lower.includes('role'))
      ) {
        return '不允许将当前登录的管理员降级为普通成员';
      }
      return null;
    },
  });
}

async function confirmPendingAction(): Promise<void> {
  const action = pendingAction.value;
  if (!action || submittingAction.value) return;

  const trimmedReason = actionReason.value.trim();
  if (trimmedReason.length > 200) {
    modalError.value = '操作原因不能超过 200 个字符';
    return;
  }

  submittingAction.value = true;
  modalError.value = null;
  try {
    if (action.kind === 'revoke') {
      const res = await revokeAdminUserSessions(action.user.user_id, {
        reason: trimmedReason || undefined,
      });
      users.value = users.value.map((item) =>
        item.user_id === res.user_id ? { ...item, token_version: res.token_version } : item,
      );
      feedback.value = {
        type: 'success',
        text: `已强制下线「${action.user.email}」全部会话（最新会话版本：v${res.token_version}）`,
      };
    } else if (action.patch) {
      const updated = await updateAdminUser(action.user.user_id, {
        ...action.patch,
        reason: trimmedReason || undefined,
      });
      users.value = users.value.map((item) => (item.user_id === updated.user_id ? updated : item));
      feedback.value = {
        type: 'success',
        text: `已更新「${updated.email}」（角色：${updated.role === 'admin' ? '管理员' : '成员'} · 套餐：${updated.plan_tier === 'pro' ? '专业版' : '公测免费版'} · 状态：${updated.status === 'active' ? '正常' : '已禁用'} · 会话 v${updated.token_version}）`,
      };
    }
    pendingAction.value = null;
    emit('updated');
  } catch (err) {
    modalError.value = mapAdminUserError(err, '执行用户管理操作失败，请稍后重试');
  } finally {
    submittingAction.value = false;
  }
}

function handleKeydown(ev: KeyboardEvent): void {
  if (ev.key === 'Escape' && pendingAction.value && !submittingAction.value) {
    closeModal();
  }
}

onMounted(() => {
  window.addEventListener('keydown', handleKeydown);
  void loadUsers(1);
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

    <!-- Non-empty Refresh Error Banner -->
    <div
      v-if="loadError && loaded"
      role="alert"
      class="flex items-center justify-between gap-3 rounded-xl border border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] px-4 py-2.5 text-xs text-[var(--ph-danger)]"
    >
      <span class="min-w-0 break-words">{{ loadError }}</span>
      <button
        type="button"
        class="shrink-0 font-medium underline hover:opacity-80"
        @click="loadUsers(page)"
      >
        重试
      </button>
    </div>

    <!-- Filter Bar -->
    <section class="ph-card rounded-xl p-5 space-y-4">
      <div class="flex flex-wrap items-center justify-between gap-3">
        <div>
          <h2 class="text-sm font-semibold text-[var(--ph-text)]">平台用户与权限治理</h2>
          <p class="mt-0.5 text-xs text-[var(--ph-text-muted)]">
            禁用账号、变更角色或强制踢下线均会即时递增
            <code class="font-mono">token_version</code> 并刷新会话缓存
          </p>
        </div>
        <span
          class="ph-tabular rounded-md bg-[var(--ph-surface-subtle)] px-2.5 py-1 text-[11px] font-medium text-[var(--ph-text-secondary)]"
        >
          共 {{ total }} 位用户
        </span>
      </div>

      <form class="flex flex-wrap items-center gap-2.5" @submit.prevent="handleSearch">
        <label for="admin-users-q" class="sr-only">搜索用户邮箱或昵称</label>
        <input
          id="admin-users-q"
          v-model="searchInput"
          type="search"
          placeholder="搜索邮箱或昵称..."
          class="min-w-[200px] flex-1 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
        />

        <label for="admin-users-status" class="sr-only">按状态筛选</label>
        <select
          id="admin-users-status"
          v-model="statusFilter"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
          @change="handleFilterChange"
        >
          <option value="">全部状态</option>
          <option value="active">正常 (active)</option>
          <option value="disabled">已禁用 (disabled)</option>
        </select>

        <label for="admin-users-role" class="sr-only">按角色筛选</label>
        <select
          id="admin-users-role"
          v-model="roleFilter"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
          @change="handleFilterChange"
        >
          <option value="">全部角色</option>
          <option value="admin">管理员 (admin)</option>
          <option value="user">成员 (user)</option>
        </select>

        <label for="admin-users-plan" class="sr-only">按套餐筛选</label>
        <select
          id="admin-users-plan"
          v-model="planFilter"
          class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-1.5 text-xs text-[var(--ph-text)] focus:border-[var(--ph-accent)] focus:outline-none"
          @change="handleFilterChange"
        >
          <option value="">全部套餐</option>
          <option value="beta_free">公测免费版 (beta_free)</option>
          <option value="pro">专业版 (pro)</option>
        </select>

        <button
          type="submit"
          :disabled="loading"
          class="rounded-xl bg-[var(--ph-accent)] px-3.5 py-1.5 text-xs font-medium text-white transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50 dark:text-[#0f1414]"
        >
          查询
        </button>
        <button
          v-if="activeQuery || searchInput || statusFilter || roleFilter || planFilter"
          type="button"
          :disabled="loading"
          class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1.5 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)]"
          @click="handleResetFilters"
        >
          重置
        </button>
      </form>

      <!-- Loading Skeleton -->
      <div v-if="loading && !loaded" class="space-y-2" aria-busy="true">
        <div
          v-for="idx in 6"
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
          @click="loadUsers(1)"
        >
          重试
        </button>
      </div>

      <!-- Empty State -->
      <div
        v-else-if="users.length === 0"
        class="rounded-xl border border-dashed border-[var(--ph-border)] p-8 text-center"
      >
        <p class="text-sm font-medium text-[var(--ph-text)]">当前筛选条件下暂无匹配用户</p>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">可调整筛选条件或清空关键词后重试</p>
      </div>

      <!-- Users Table -->
      <div v-else class="min-w-0 overflow-hidden rounded-xl border border-[var(--ph-border)]">
        <div class="min-w-0 overflow-x-auto">
          <table class="w-full min-w-[880px] border-collapse text-left text-xs">
            <thead>
              <tr
                class="border-b border-[var(--ph-border)] bg-[var(--ph-bg)] text-[11px] font-medium text-[var(--ph-text-muted)]"
              >
                <th class="px-4 py-3">用户</th>
                <th class="px-3 py-3">角色</th>
                <th class="px-3 py-3">套餐</th>
                <th class="px-3 py-3">状态</th>
                <th class="px-3 py-3 text-right">雷达</th>
                <th class="px-3 py-3 text-right">会话版本</th>
                <th class="px-3 py-3 whitespace-nowrap">注册时间</th>
                <th class="px-4 py-3 text-right">治理操作</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[var(--ph-border)]">
              <tr
                v-for="item in users"
                :key="item.user_id"
                class="transition-colors hover:bg-[var(--ph-surface-subtle)]/50"
              >
                <td class="max-w-[240px] px-4 py-3">
                  <div class="flex flex-wrap items-center gap-1.5">
                    <span class="truncate font-medium text-[var(--ph-text)]">
                      {{ item.display_name || '未命名用户' }}
                    </span>
                    <span
                      v-if="isSelf(item)"
                      class="rounded-md bg-[var(--ph-accent-soft)] px-1.5 py-0.5 text-[10px] font-semibold text-[var(--ph-accent)]"
                    >
                      当前账号
                    </span>
                  </div>
                  <div class="mt-0.5 truncate text-[11px] text-[var(--ph-text-secondary)]">
                    {{ item.email }}
                  </div>
                  <div class="mt-0.5 font-mono text-[10px] text-[var(--ph-text-muted)]">
                    {{ item.user_id }}
                  </div>
                </td>
                <td class="px-3 py-3 whitespace-nowrap">
                  <span
                    :class="[
                      'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                      item.role === 'admin'
                        ? 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]'
                        : 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
                    ]"
                  >
                    {{ item.role === 'admin' ? '管理员' : '成员' }}
                  </span>
                </td>
                <td class="px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ item.plan_tier === 'pro' ? '专业版' : '公测免费版' }}
                </td>
                <td class="px-3 py-3 whitespace-nowrap">
                  <span
                    :class="[
                      'inline-block rounded-md px-2 py-0.5 text-[11px] font-medium',
                      item.status === 'active'
                        ? 'bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
                        : 'bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
                    ]"
                  >
                    {{ item.status === 'active' ? '正常' : '已禁用' }}
                  </span>
                </td>
                <td class="ph-tabular px-3 py-3 text-right text-[var(--ph-text-secondary)]">
                  {{ item.radar_count }}
                </td>
                <td
                  class="ph-tabular px-3 py-3 text-right font-mono text-[11px] text-[var(--ph-text-muted)]"
                >
                  v{{ item.token_version }}
                </td>
                <td class="ph-tabular px-3 py-3 whitespace-nowrap text-[var(--ph-text-secondary)]">
                  {{ formatDateTime(item.created_at) }}
                </td>
                <td class="px-4 py-3">
                  <div class="flex items-center justify-end gap-1.5 whitespace-nowrap">
                    <button
                      type="button"
                      :disabled="isSelf(item) && item.status === 'active'"
                      :title="
                        isSelf(item) && item.status === 'active'
                          ? '不能禁用当前登录管理员账号'
                          : item.status === 'active'
                            ? '禁用该账号并立即踢下线'
                            : '恢复启用该账号'
                      "
                      :class="[
                        'rounded-lg border px-2 py-1 text-[11px] font-medium transition-colors disabled:cursor-not-allowed disabled:opacity-40',
                        item.status === 'active'
                          ? 'border-[var(--ph-danger)]/40 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)] hover:border-[var(--ph-danger)]'
                          : 'border-[var(--ph-success)]/40 bg-[var(--ph-success-soft)] text-[var(--ph-success)] hover:border-[var(--ph-success)]',
                      ]"
                      @click="openStatusAction(item)"
                    >
                      {{ item.status === 'active' ? '禁用' : '启用' }}
                    </button>

                    <button
                      type="button"
                      class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
                      @click="openPlanAction(item)"
                    >
                      {{ item.plan_tier === 'pro' ? '改免费版' : '升专业版' }}
                    </button>

                    <button
                      type="button"
                      :disabled="isSelf(item) && item.role === 'admin'"
                      :title="
                        isSelf(item) && item.role === 'admin'
                          ? '不能将当前登录管理员降级为普通成员'
                          : item.role === 'admin'
                            ? '降级为普通成员'
                            : '提升为管理员'
                      "
                      class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-1 text-[11px] text-[var(--ph-text-secondary)] transition-colors hover:border-[var(--ph-warning)] hover:text-[var(--ph-warning)] disabled:cursor-not-allowed disabled:opacity-40"
                      @click="openRoleAction(item)"
                    >
                      {{ item.role === 'admin' ? '降为成员' : '设为管理员' }}
                    </button>

                    <button
                      type="button"
                      class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-2 py-1 text-[11px] text-[var(--ph-text-muted)] transition-colors hover:border-[var(--ph-danger)] hover:text-[var(--ph-danger)]"
                      @click="openRevokeAction(item)"
                    >
                      踢下线
                    </button>
                  </div>
                </td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>

      <!-- Pagination -->
      <div
        v-if="loaded && total > 0"
        class="flex flex-wrap items-center justify-between gap-3 pt-1 text-xs text-[var(--ph-text-muted)]"
      >
        <span class="ph-tabular">第 {{ page }} / {{ totalPages }} 页（共 {{ total }} 位）</span>
        <div class="flex items-center gap-2">
          <button
            type="button"
            :disabled="loading || page <= 1"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-45"
            @click="goToPage(page - 1)"
          >
            上一页
          </button>
          <button
            type="button"
            :disabled="loading || page >= totalPages"
            class="rounded-lg border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3 py-1 text-xs text-[var(--ph-text-secondary)] hover:border-[var(--ph-border-strong)] hover:text-[var(--ph-text)] disabled:opacity-45"
            @click="goToPage(page + 1)"
          >
            下一页
          </button>
        </div>
      </div>
    </section>

    <!-- User Governance Confirmation Modal -->
    <div
      v-if="pendingAction"
      class="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-labelledby="admin-user-action-title"
      @click.self="closeModal"
    >
      <div class="ph-card w-full max-w-md rounded-2xl p-6 shadow-xl">
        <div class="flex items-start justify-between gap-3">
          <div>
            <h3 id="admin-user-action-title" class="text-base font-semibold text-[var(--ph-text)]">
              {{ pendingAction.title }}
            </h3>
            <p class="mt-0.5 font-mono text-xs text-[var(--ph-text-muted)]">
              {{ pendingAction.user.user_id }} · {{ pendingAction.user.email }}
            </p>
          </div>
          <button
            type="button"
            :disabled="submittingAction"
            class="rounded-lg px-2 py-1 text-xs text-[var(--ph-text-muted)] hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="closeModal"
          >
            关闭
          </button>
        </div>

        <p
          :class="[
            'mt-3 rounded-xl border px-3.5 py-2.5 text-xs leading-relaxed',
            pendingAction.danger
              ? 'border-[var(--ph-danger)]/35 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]'
              : 'border-[var(--ph-border)] bg-[var(--ph-bg)] text-[var(--ph-text-secondary)]',
          ]"
        >
          {{ pendingAction.summary }}
        </p>

        <form class="mt-4 space-y-3.5" @submit.prevent="confirmPendingAction">
          <div>
            <div class="flex items-center justify-between gap-2">
              <label
                for="admin-user-action-reason"
                class="block text-xs font-medium text-[var(--ph-text-secondary)]"
              >
                操作原因
                <span class="font-normal text-[var(--ph-text-muted)]"
                  >（选填，将写入审计日志）</span
                >
              </label>
              <span class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
                {{ actionReason.length }} / 200
              </span>
            </div>
            <input
              id="admin-user-action-reason"
              v-model="actionReason"
              type="text"
              maxlength="200"
              :disabled="submittingAction"
              placeholder="例如：账号异常排查 / 套餐升级"
              class="mt-1.5 w-full rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-bg)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] focus:border-[var(--ph-accent)] focus:outline-none"
            />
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
              :disabled="submittingAction"
              class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-surface)] px-3.5 py-2 text-xs font-medium text-[var(--ph-text-secondary)] hover:text-[var(--ph-text)] disabled:opacity-50"
              @click="closeModal"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="submittingAction"
              :class="[
                'rounded-xl px-4 py-2 text-xs font-semibold text-white transition-opacity hover:opacity-90 disabled:opacity-55',
                pendingAction.danger
                  ? 'bg-[var(--ph-danger)]'
                  : 'bg-[var(--ph-accent)] dark:text-[#0f1414]',
              ]"
            >
              {{ submittingAction ? '正在提交...' : '确认执行' }}
            </button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>
