<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue';
import { formatApiErrorMessage } from '@/services/api';
import { fetchAdminOpsAlertConfig, updateAdminOpsAlertConfig } from '@/services/admin';
import type {
  AdminOpsAlertConfigPayload,
  AdminOpsAlertConfigUpdateRequest,
  OpsAlertConfigSource,
  OpsAlertWebhookChannelType,
} from '@/types/admin';
import { formatDateTime } from '@/utils/format';
import { EMAIL_PATTERN } from '@/utils/validation';

interface PanelFeedback {
  type: 'success' | 'error';
  text: string;
}

const props = withDefaults(
  defineProps<{
    sendingTestAlert?: boolean;
    testAlertFeedback?: PanelFeedback | null;
  }>(),
  {
    sendingTestAlert: false,
    testAlertFeedback: null,
  },
);

const emit = defineEmits<{
  (e: 'updated'): void;
  (e: 'send-test-alert'): void;
  (e: 'clear-test-feedback'): void;
}>();

const ALLOWED_WEBHOOK_HOSTS = new Set([
  'open.feishu.cn',
  'open.larksuite.com',
  'oapi.dingtalk.com',
  'qyapi.weixin.qq.com',
]);

const SOURCE_META: Record<OpsAlertConfigSource, { label: string; cls: string }> = {
  database: {
    label: '数据库覆盖',
    cls: 'bg-[var(--ph-accent-soft)] text-[var(--ph-accent)]',
  },
  env: {
    label: '环境变量兜底',
    cls: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-secondary)]',
  },
  unconfigured: {
    label: '未配置',
    cls: 'bg-[var(--ph-surface-subtle)] text-[var(--ph-text-muted)]',
  },
};

const CHANNEL_TYPE_LABELS: Record<OpsAlertWebhookChannelType, string> = {
  feishu: '飞书',
  dingtalk: '钉钉',
  wecom: '企业微信',
};

const config = ref<AdminOpsAlertConfigPayload | null>(null);
const loading = ref(true);
const loadError = ref<string | null>(null);
const saving = ref(false);
const localFeedback = ref<PanelFeedback | null>(null);

const form = reactive({
  webhook_url: '',
  clear_webhook_url: false,
  alert_email: '',
  clear_alert_email: false,
  cooldown_seconds: 1800 as number | string,
  dlq_alert_threshold: 10 as number | string,
});

function syncFormFromConfig(cfg: AdminOpsAlertConfigPayload): void {
  form.webhook_url = '';
  form.clear_webhook_url = false;
  form.alert_email = cfg.email_source === 'database' ? (cfg.alert_email ?? '') : '';
  form.clear_alert_email = false;
  form.cooldown_seconds = cfg.cooldown_seconds;
  form.dlq_alert_threshold = cfg.dlq_alert_threshold;
}

const activeFeedback = computed<PanelFeedback | null>(
  () => localFeedback.value ?? props.testAlertFeedback,
);

const overallSourceMeta = computed(() => {
  const src = config.value?.source ?? 'unconfigured';
  return SOURCE_META[src];
});

const webhookSourceMeta = computed(() => {
  const src = config.value?.webhook_source ?? 'unconfigured';
  return SOURCE_META[src];
});

const emailSourceMeta = computed(() => {
  const src = config.value?.email_source ?? 'unconfigured';
  return SOURCE_META[src];
});

const webhookChannelLabel = computed(() => {
  const type = config.value?.webhook_channel_type;
  return type ? (CHANNEL_TYPE_LABELS[type] ?? type) : null;
});

const formattedCooldownPreview = computed(() => {
  const value = Number(form.cooldown_seconds);
  if (!Number.isInteger(value) || value < 60 || value > 86400) return '';
  if (value % 3600 === 0) return `= ${value / 3600} 小时`;
  if (value % 60 === 0) return `= ${value / 60} 分钟`;
  const min = Math.floor(value / 60);
  const rem = value % 60;
  return `= ${min} 分 ${rem} 秒`;
});

const isDirty = computed(() => {
  const cfg = config.value;
  if (!cfg) return false;
  const webhookChanged = form.clear_webhook_url || form.webhook_url.trim().length > 0;
  const initialDbEmail = cfg.email_source === 'database' ? (cfg.alert_email ?? '').trim() : '';
  const emailChanged = form.clear_alert_email || form.alert_email.trim() !== initialDbEmail;
  const cooldownChanged = Number(form.cooldown_seconds) !== cfg.cooldown_seconds;
  const dlqChanged = Number(form.dlq_alert_threshold) !== cfg.dlq_alert_threshold;
  return webhookChanged || emailChanged || cooldownChanged || dlqChanged;
});

function clearFeedback(): void {
  localFeedback.value = null;
  emit('clear-test-feedback');
}

function toggleClearWebhook(): void {
  form.clear_webhook_url = !form.clear_webhook_url;
  if (form.clear_webhook_url) {
    form.webhook_url = '';
  }
  clearFeedback();
}

function toggleClearEmail(): void {
  form.clear_alert_email = !form.clear_alert_email;
  if (form.clear_alert_email) {
    form.alert_email = '';
  } else if (config.value?.email_source === 'database') {
    form.alert_email = config.value.alert_email ?? '';
  }
  clearFeedback();
}

function resetForm(): void {
  if (!config.value) return;
  syncFormFromConfig(config.value);
  localFeedback.value = null;
}

function mapSaveError(err: unknown): string {
  return formatApiErrorMessage(err, '保存运维告警配置失败，请稍后重试', {
    match(_apiErr, lower) {
      if (lower.includes('cooldown')) {
        return '冷却窗口需为 60 至 86,400 秒之间的整数';
      }
      if (lower.includes('dlq') || lower.includes('threshold')) {
        return '死信告警阈值需为 1 至 10,000 之间的整数';
      }
      if (lower.includes('email')) {
        return '告警接收邮箱格式有误，请核对后重试';
      }
      if (lower.includes('webhook')) {
        if (lower.includes('https')) {
          return 'Webhook 仅支持 https:// 开头的官方群机器人地址';
        }
        if (lower.includes('clear') || lower.includes('mutually')) {
          return '填写新 Webhook 地址时不能同时勾选清除操作';
        }
        if (
          lower.includes('allowlist') ||
          lower.includes('not allowed') ||
          lower.includes('host') ||
          lower.includes('private') ||
          lower.includes('loopback') ||
          lower.includes('ssrf')
        ) {
          return '仅支持飞书、钉钉或企业微信官方 HTTPS 群机器人地址';
        }
      }
      return null;
    },
  });
}

function validateAndBuildPayload(): {
  payload?: AdminOpsAlertConfigUpdateRequest;
  error?: string;
} {
  const cfg = config.value;
  if (!cfg) {
    return { error: '当前配置尚未加载完成，请稍后重试' };
  }

  const webhookUrl = form.webhook_url.trim();
  if (form.clear_webhook_url && webhookUrl) {
    return { error: '填写新 Webhook 地址时不能同时清除已存地址' };
  }
  if (webhookUrl) {
    let parsed: URL;
    try {
      parsed = new URL(webhookUrl);
    } catch {
      return { error: 'Webhook 地址格式有误，请填写完整的 https:// 官方机器人地址' };
    }
    if (parsed.protocol !== 'https:') {
      return { error: 'Webhook 仅支持 https:// 开头的官方群机器人地址' };
    }
    if (parsed.username || parsed.password) {
      return { error: 'Webhook 地址不允许包含账号或密码信息' };
    }
    if (!ALLOWED_WEBHOOK_HOSTS.has(parsed.hostname.toLowerCase())) {
      return { error: '仅支持飞书、钉钉或企业微信官方 HTTPS 群机器人地址' };
    }
  }

  const alertEmail = form.alert_email.trim();
  if (form.clear_alert_email && alertEmail) {
    return { error: '填写新告警邮箱时不能同时清除已存邮箱' };
  }
  if (alertEmail && !EMAIL_PATTERN.test(alertEmail)) {
    return { error: '告警接收邮箱格式有误，请核对后重试' };
  }

  const cooldown = Number(form.cooldown_seconds);
  if (!Number.isInteger(cooldown) || cooldown < 60 || cooldown > 86400) {
    return { error: '冷却窗口需为 60 至 86,400 秒之间的整数' };
  }

  const dlqThreshold = Number(form.dlq_alert_threshold);
  if (!Number.isInteger(dlqThreshold) || dlqThreshold < 1 || dlqThreshold > 10000) {
    return { error: '死信告警阈值需为 1 至 10,000 之间的整数' };
  }

  const payload: AdminOpsAlertConfigUpdateRequest = {
    cooldown_seconds: cooldown,
    dlq_alert_threshold: dlqThreshold,
  };

  if (form.clear_webhook_url) {
    payload.clear_webhook_url = true;
  } else if (webhookUrl) {
    payload.webhook_url = webhookUrl;
  }

  if (form.clear_alert_email) {
    payload.clear_alert_email = true;
  } else if (alertEmail) {
    payload.alert_email = alertEmail;
  } else if (cfg.email_source === 'database' && (cfg.alert_email ?? '').trim()) {
    // User cleared an existing DB override directly in the input field.
    payload.clear_alert_email = true;
  }

  return { payload };
}

async function loadConfig(preserveFeedback = false): Promise<void> {
  loading.value = true;
  loadError.value = null;
  if (!preserveFeedback) {
    localFeedback.value = null;
  }
  try {
    const res = await fetchAdminOpsAlertConfig();
    config.value = res;
    syncFormFromConfig(res);
  } catch (err) {
    const message = formatApiErrorMessage(err, '加载运维告警配置失败，请稍后重试');
    loadError.value = message;
    if (config.value) {
      localFeedback.value = { type: 'error', text: message };
    }
  } finally {
    loading.value = false;
  }
}

async function handleSave(): Promise<void> {
  if (saving.value) return;
  const { payload, error } = validateAndBuildPayload();
  if (error || !payload) {
    localFeedback.value = { type: 'error', text: error ?? '请检查配置项后重试' };
    return;
  }

  saving.value = true;
  localFeedback.value = null;
  try {
    const updated = await updateAdminOpsAlertConfig(payload);
    config.value = updated;
    syncFormFromConfig(updated);
    localFeedback.value = {
      type: 'success',
      text: '运维告警配置已保存并实时生效，可点击右侧按钮发送测试告警验证',
    };
    emit('updated');
  } catch (err) {
    localFeedback.value = { type: 'error', text: mapSaveError(err) };
  } finally {
    saving.value = false;
  }
}

function handleTriggerTestAlert(): void {
  localFeedback.value = null;
  emit('send-test-alert');
}

onMounted(() => {
  void loadConfig();
});

defineExpose({
  reload: () => loadConfig(true),
});
</script>

<template>
  <section class="ph-card min-w-0 rounded-xl p-5 space-y-4">
    <div class="flex flex-wrap items-start justify-between gap-3">
      <div class="min-w-0">
        <div class="flex flex-wrap items-center gap-2">
          <h3 class="text-sm font-semibold text-[var(--ph-text)]">运维告警配置</h3>
          <span
            v-if="config"
            :class="['rounded-md px-2 py-0.5 text-[11px] font-medium', overallSourceMeta.cls]"
          >
            {{ overallSourceMeta.label }}
          </span>
        </div>
        <p class="mt-1 text-xs text-[var(--ph-text-muted)]">
          支持飞书 / 钉钉 / 企业微信官方 HTTPS
          群机器人地址，加密存储并脱敏展示；保存后免重启实时生效
        </p>
      </div>
    </div>

    <!-- Action Feedback Banner -->
    <div
      v-if="activeFeedback"
      :role="activeFeedback.type === 'error' ? 'alert' : 'status'"
      aria-live="polite"
      :class="[
        'flex items-center justify-between gap-3 rounded-xl border px-3.5 py-2 text-xs',
        activeFeedback.type === 'success'
          ? 'border-[var(--ph-success)]/30 bg-[var(--ph-success-soft)] text-[var(--ph-success)]'
          : 'border-[var(--ph-danger)]/30 bg-[var(--ph-danger-soft)] text-[var(--ph-danger)]',
      ]"
    >
      <span class="min-w-0 break-words">{{ activeFeedback.text }}</span>
      <button
        type="button"
        class="shrink-0 font-medium opacity-80 hover:opacity-100"
        @click="clearFeedback"
      >
        关闭
      </button>
    </div>

    <!-- Initial Loading Skeleton -->
    <div v-if="loading && !config" class="grid gap-3 sm:grid-cols-2" aria-busy="true">
      <div class="h-20 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)] sm:col-span-2" />
      <div class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
      <div class="h-16 animate-pulse rounded-xl bg-[var(--ph-surface-subtle)]" />
    </div>

    <!-- Initial Load Error -->
    <div
      v-else-if="loadError && !config"
      class="rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-6 text-center"
    >
      <p class="text-xs font-medium text-[var(--ph-text)]">{{ loadError }}</p>
      <button
        type="button"
        class="mt-3 rounded-lg border border-[var(--ph-border-strong)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] hover:border-[var(--ph-accent)] hover:text-[var(--ph-accent)]"
        @click="loadConfig()"
      >
        重试
      </button>
    </div>

    <!-- Config Form -->
    <form v-else-if="config" class="space-y-4" @submit.prevent="handleSave">
      <!-- Webhook URL Row -->
      <div
        class="min-w-0 space-y-2 rounded-xl border border-[var(--ph-border)] bg-[var(--ph-bg)] p-4"
      >
        <div class="flex flex-wrap items-center justify-between gap-2">
          <div class="flex flex-wrap items-center gap-2">
            <label
              for="ops-alert-webhook-url"
              class="text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              群机器人 Webhook 地址
            </label>
            <span
              :class="['rounded-md px-2 py-0.5 text-[11px] font-medium', webhookSourceMeta.cls]"
            >
              {{ webhookSourceMeta.label }}
            </span>
            <span
              v-if="webhookChannelLabel"
              class="rounded-md bg-[var(--ph-surface)] px-2 py-0.5 text-[11px] font-medium text-[var(--ph-text-secondary)] border border-[var(--ph-border)]"
            >
              {{ webhookChannelLabel }}
            </span>
          </div>

          <button
            v-if="config.webhook_source === 'database'"
            type="button"
            class="text-xs font-medium transition-colors"
            :class="
              form.clear_webhook_url
                ? 'text-[var(--ph-accent)] hover:opacity-80'
                : 'text-[var(--ph-danger)] hover:opacity-80'
            "
            @click="toggleClearWebhook"
          >
            {{ form.clear_webhook_url ? '取消清除' : '清除已存地址' }}
          </button>
        </div>

        <p
          v-if="config.webhook_configured && config.webhook_url_masked"
          class="ph-tabular break-all font-mono text-[11px] text-[var(--ph-text-muted)]"
        >
          当前脱敏地址：{{ config.webhook_url_masked }}
        </p>

        <input
          id="ops-alert-webhook-url"
          v-model="form.webhook_url"
          type="url"
          autocomplete="off"
          :disabled="form.clear_webhook_url || saving"
          :placeholder="
            form.clear_webhook_url
              ? config.env_webhook_fallback_available
                ? '保存后将清除数据库覆盖，并回退至环境变量'
                : '保存后将清除已存 Webhook 地址'
              : config.webhook_configured
                ? '留空保留当前已存地址，输入新地址则替换'
                : 'https://open.feishu.cn/open-apis/bot/v2/hook/...'
          "
          class="w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] disabled:cursor-not-allowed disabled:bg-[var(--ph-surface-subtle)] disabled:text-[var(--ph-text-muted)]"
        />

        <p v-if="form.clear_webhook_url" class="text-[11px] text-[var(--ph-warning)]">
          {{
            config.env_webhook_fallback_available
              ? '保存后将清除数据库中的 Webhook 覆盖，自动回退至环境变量配置。'
              : '保存后将移除已保存的 Webhook 地址，告警将不再推送至群机器人。'
          }}
        </p>
      </div>

      <!-- Email + Numeric Thresholds -->
      <div class="grid gap-3 sm:grid-cols-2 lg:grid-cols-3">
        <!-- Alert Recipient Email -->
        <div class="min-w-0 space-y-1.5 sm:col-span-2 lg:col-span-1">
          <div class="flex flex-wrap items-center justify-between gap-1.5">
            <label
              for="ops-alert-email"
              class="text-xs font-medium text-[var(--ph-text-secondary)]"
            >
              告警接收邮箱
            </label>
            <div class="flex items-center gap-2">
              <span
                :class="['rounded-md px-1.5 py-0.5 text-[10px] font-medium', emailSourceMeta.cls]"
              >
                {{ emailSourceMeta.label }}
              </span>
              <button
                v-if="config.email_source === 'database'"
                type="button"
                class="text-[11px] font-medium transition-colors"
                :class="
                  form.clear_alert_email
                    ? 'text-[var(--ph-accent)] hover:opacity-80'
                    : 'text-[var(--ph-danger)] hover:opacity-80'
                "
                @click="toggleClearEmail"
              >
                {{ form.clear_alert_email ? '取消清除' : '清除' }}
              </button>
            </div>
          </div>

          <input
            id="ops-alert-email"
            v-model="form.alert_email"
            type="email"
            autocomplete="off"
            :disabled="form.clear_alert_email || saving"
            :placeholder="
              form.clear_alert_email
                ? config.env_email_fallback_available
                  ? '保存后回退至环境变量'
                  : '保存后清除已存邮箱'
                : config.email_source === 'env' && config.alert_email
                  ? `当前兜底：${config.alert_email}`
                  : 'ops@example.com'
            "
            class="w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)] placeholder:text-[var(--ph-text-muted)] disabled:cursor-not-allowed disabled:bg-[var(--ph-surface-subtle)] disabled:text-[var(--ph-text-muted)]"
          />

          <p v-if="form.clear_alert_email" class="text-[11px] text-[var(--ph-warning)]">
            {{
              config.env_email_fallback_available
                ? '保存后回退至环境变量邮箱'
                : '保存后移除告警接收邮箱'
            }}
          </p>
        </div>

        <!-- Cooldown Seconds -->
        <label class="min-w-0 space-y-1.5">
          <span
            class="flex items-center justify-between gap-2 text-xs font-medium text-[var(--ph-text-secondary)]"
          >
            <span>告警冷却窗口（秒）</span>
            <span
              v-if="formattedCooldownPreview"
              class="ph-tabular text-[11px] font-normal text-[var(--ph-text-muted)]"
            >
              {{ formattedCooldownPreview }}
            </span>
          </span>
          <input
            v-model.number="form.cooldown_seconds"
            type="number"
            min="60"
            max="86400"
            step="1"
            required
            :disabled="saving"
            class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)] disabled:opacity-60"
          />
        </label>

        <!-- DLQ Alert Threshold -->
        <label class="min-w-0 space-y-1.5">
          <span class="block text-xs font-medium text-[var(--ph-text-secondary)]">
            死信告警阈值（条）
          </span>
          <input
            v-model.number="form.dlq_alert_threshold"
            type="number"
            min="1"
            max="10000"
            step="1"
            required
            :disabled="saving"
            class="ph-tabular w-full min-w-0 rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3 py-2 text-xs text-[var(--ph-text)] disabled:opacity-60"
          />
        </label>
      </div>

      <!-- Footer Actions -->
      <div
        class="flex flex-wrap items-center justify-between gap-3 border-t border-[var(--ph-border)] pt-3"
      >
        <p class="ph-tabular text-[11px] text-[var(--ph-text-muted)]">
          上次更新：{{ config.updated_by || '系统默认' }}
          <template v-if="config.updated_at"> · {{ formatDateTime(config.updated_at) }} </template>
        </p>

        <div class="flex flex-wrap items-center gap-2">
          <button
            type="button"
            :disabled="!isDirty || saving"
            class="rounded-xl border border-[var(--ph-border-strong)] bg-[var(--ph-surface)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-text-secondary)] transition-colors hover:text-[var(--ph-text)] disabled:opacity-50"
            @click="resetForm"
          >
            重置
          </button>

          <button
            type="button"
            :disabled="props.sendingTestAlert || saving"
            class="rounded-xl border border-[var(--ph-warning)]/45 bg-[var(--ph-warning-soft)] px-3.5 py-1.5 text-xs font-medium text-[var(--ph-warning)] transition-colors hover:border-[var(--ph-warning)] disabled:opacity-50"
            @click="handleTriggerTestAlert"
          >
            {{ props.sendingTestAlert ? '发送中...' : '发送测试告警' }}
          </button>

          <button
            type="submit"
            :disabled="!isDirty || saving"
            class="rounded-xl bg-[var(--ph-accent)] px-4 py-1.5 text-xs font-medium text-[var(--ph-on-accent)] transition-colors hover:bg-[var(--ph-accent-hover)] disabled:opacity-50"
          >
            {{ saving ? '保存中...' : '保存配置' }}
          </button>
        </div>
      </div>
    </form>
  </section>
</template>
