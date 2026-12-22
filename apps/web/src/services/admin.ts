import { requestApi } from '@/services/api';
import type {
  AdminAiBillingPayload,
  AdminAiBudgetConfigPayload,
  AdminAiBudgetConfigUpdateRequest,
  AdminAiBudgetPayload,
  AdminAiEmergencyStopRequest,
  AdminAlertTestPayload,
  AdminAuditLogPagePayload,
  AdminAuditLogQuery,
  AdminChannelCreateRequest,
  AdminChannelItem,
  AdminChannelPatchRequest,
  AdminCrawlTriggerRequest,
  AdminDlqBatchDeletePayload,
  AdminDlqBatchReplayPayload,
  AdminDlqBatchRequest,
  AdminDlqDeletePayload,
  AdminDlqListPayload,
  AdminDlqReplayPayload,
  AdminEventBlockPayload,
  AdminEventBlockRequest,
  AdminHydrateShortArticlesRequest,
  AdminOpsAlertConfigPayload,
  AdminOpsAlertConfigUpdateRequest,
  AdminOpsCommandPayload,
  AdminPipelineRunItem,
  AdminRefreshTrendsRequest,
  AdminRevokeSessionsPayload,
  AdminRevokeSessionsRequest,
  AdminSafetyStatsPayload,
  AdminSourceCreateRequest,
  AdminSourceDeletePayload,
  AdminSourceItem,
  AdminSourcePatchRequest,
  AdminSourceTestPayload,
  AdminSystemHealthPayload,
  AdminUserItem,
  AdminUserListQuery,
  AdminUserPagePayload,
  AdminUserUpdateRequest,
} from '@/types/admin';
import type { AdminOverviewPayload } from '@/types/auth';

export async function fetchAdminOverview(): Promise<AdminOverviewPayload> {
  return requestApi<AdminOverviewPayload>('/api/v1/admin/overview');
}

export async function fetchAdminSources(): Promise<AdminSourceItem[]> {
  return requestApi<AdminSourceItem[]>('/api/v1/admin/sources');
}

export async function createAdminSource(
  payload: AdminSourceCreateRequest,
): Promise<AdminSourceItem> {
  return requestApi<AdminSourceItem>('/api/v1/admin/sources', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function patchAdminSource(
  sourceId: string,
  payload: AdminSourcePatchRequest,
): Promise<AdminSourceItem> {
  return requestApi<AdminSourceItem>(`/api/v1/admin/sources/${encodeURIComponent(sourceId)}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export async function deleteAdminSource(sourceId: string): Promise<AdminSourceDeletePayload> {
  return requestApi<AdminSourceDeletePayload>(
    `/api/v1/admin/sources/${encodeURIComponent(sourceId)}`,
    { method: 'DELETE' },
  );
}

export async function testAdminSource(sourceId: string): Promise<AdminSourceTestPayload> {
  return requestApi<AdminSourceTestPayload>(
    `/api/v1/admin/sources/${encodeURIComponent(sourceId)}/test`,
    { method: 'POST' },
  );
}

export async function fetchAdminChannels(): Promise<AdminChannelItem[]> {
  return requestApi<AdminChannelItem[]>('/api/v1/admin/channels');
}

export async function createAdminChannel(
  payload: AdminChannelCreateRequest,
): Promise<AdminChannelItem> {
  return requestApi<AdminChannelItem>('/api/v1/admin/channels', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function patchAdminChannel(
  channelKey: string,
  payload: AdminChannelPatchRequest,
): Promise<AdminChannelItem> {
  return requestApi<AdminChannelItem>(
    `/api/v1/admin/channels/${encodeURIComponent(channelKey)}`,
    {
      method: 'PATCH',
      body: JSON.stringify(payload),
    },
  );
}

export async function resetAdminSourceCircuit(sourceId: string): Promise<AdminOpsCommandPayload> {
  return requestApi<AdminOpsCommandPayload>(
    `/api/v1/admin/sources/${encodeURIComponent(sourceId)}/reset-circuit`,
    { method: 'POST' },
  );
}

export async function fetchAdminPipelineRuns(limit = 20): Promise<AdminPipelineRunItem[]> {
  const params = new URLSearchParams({ limit: String(limit) });
  return requestApi<AdminPipelineRunItem[]>(`/api/v1/admin/pipeline-runs?${params.toString()}`);
}

export async function triggerAdminCrawl(
  payload: AdminCrawlTriggerRequest = {},
): Promise<AdminOpsCommandPayload> {
  return requestApi<AdminOpsCommandPayload>('/api/v1/admin/ops/crawl', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function fetchAdminSafetyStats(days = 7): Promise<AdminSafetyStatsPayload> {
  const params = new URLSearchParams({ days: String(days) });
  return requestApi<AdminSafetyStatsPayload>(`/api/v1/admin/safety-stats?${params.toString()}`);
}

export async function fetchAdminDlq(limit = 30): Promise<AdminDlqListPayload> {
  const params = new URLSearchParams({ limit: String(limit) });
  return requestApi<AdminDlqListPayload>(`/api/v1/admin/dlq?${params.toString()}`);
}

export async function replayAdminDlqEntry(entryId: string): Promise<AdminDlqReplayPayload> {
  return requestApi<AdminDlqReplayPayload>(
    `/api/v1/admin/dlq/${encodeURIComponent(entryId)}/replay`,
    { method: 'POST' },
  );
}

export async function resetAdminAiBudgetCircuit(): Promise<AdminAiBudgetPayload> {
  return requestApi<AdminAiBudgetPayload>('/api/v1/admin/ai-budget/reset-circuit', {
    method: 'POST',
  });
}

export async function fetchAdminAiBilling(days = 7): Promise<AdminAiBillingPayload> {
  const params = new URLSearchParams({ days: String(days) });
  return requestApi<AdminAiBillingPayload>(`/api/v1/admin/ai-budget/billing?${params.toString()}`);
}

export async function updateAdminAiBudgetConfig(
  payload: AdminAiBudgetConfigUpdateRequest,
): Promise<AdminAiBudgetConfigPayload> {
  return requestApi<AdminAiBudgetConfigPayload>('/api/v1/admin/ai-budget/config', {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

export async function setAdminAiEmergencyStop(
  payload: AdminAiEmergencyStopRequest,
): Promise<AdminAiBudgetConfigPayload> {
  return requestApi<AdminAiBudgetConfigPayload>('/api/v1/admin/ai-budget/emergency-stop', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function blockAdminEvent(
  eventId: string,
  payload: AdminEventBlockRequest = {},
): Promise<AdminEventBlockPayload> {
  return requestApi<AdminEventBlockPayload>(
    `/api/v1/admin/events/${encodeURIComponent(eventId)}/block`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  );
}

export async function fetchAdminUsers(
  query: AdminUserListQuery = {},
): Promise<AdminUserPagePayload> {
  const params = new URLSearchParams();
  if (query.q?.trim()) params.set('q', query.q.trim());
  if (query.status) params.set('status', query.status);
  if (query.role) params.set('role', query.role);
  if (query.plan_tier) params.set('plan_tier', query.plan_tier);
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));
  const qs = params.toString();
  return requestApi<AdminUserPagePayload>(qs ? `/api/v1/admin/users?${qs}` : '/api/v1/admin/users');
}

export async function updateAdminUser(
  userId: string,
  payload: AdminUserUpdateRequest,
): Promise<AdminUserItem> {
  return requestApi<AdminUserItem>(`/api/v1/admin/users/${encodeURIComponent(userId)}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export async function revokeAdminUserSessions(
  userId: string,
  payload: AdminRevokeSessionsRequest = {},
): Promise<AdminRevokeSessionsPayload> {
  return requestApi<AdminRevokeSessionsPayload>(
    `/api/v1/admin/users/${encodeURIComponent(userId)}/revoke-sessions`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  );
}

export async function fetchAdminAuditLogs(
  query: AdminAuditLogQuery = {},
): Promise<AdminAuditLogPagePayload> {
  const params = new URLSearchParams();
  if (query.action?.trim()) params.set('action', query.action.trim());
  if (query.actor_user_id?.trim()) params.set('actor_user_id', query.actor_user_id.trim());
  if (query.target_type?.trim()) params.set('target_type', query.target_type.trim());
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));
  const qs = params.toString();
  return requestApi<AdminAuditLogPagePayload>(
    qs ? `/api/v1/admin/audit-logs?${qs}` : '/api/v1/admin/audit-logs',
  );
}

export async function fetchAdminSystemHealth(): Promise<AdminSystemHealthPayload> {
  return requestApi<AdminSystemHealthPayload>('/api/v1/admin/system-health');
}

export async function sendAdminTestAlert(): Promise<AdminAlertTestPayload> {
  return requestApi<AdminAlertTestPayload>('/api/v1/admin/ops/alerts/test', {
    method: 'POST',
  });
}

export async function fetchAdminOpsAlertConfig(): Promise<AdminOpsAlertConfigPayload> {
  return requestApi<AdminOpsAlertConfigPayload>('/api/v1/admin/ops/alerts/config');
}

export async function updateAdminOpsAlertConfig(
  payload: AdminOpsAlertConfigUpdateRequest,
): Promise<AdminOpsAlertConfigPayload> {
  return requestApi<AdminOpsAlertConfigPayload>('/api/v1/admin/ops/alerts/config', {
    method: 'PUT',
    body: JSON.stringify(payload),
  });
}

export async function triggerAdminRefreshTrends(
  payload: AdminRefreshTrendsRequest = {},
): Promise<AdminOpsCommandPayload> {
  return requestApi<AdminOpsCommandPayload>('/api/v1/admin/ops/refresh-trends', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function triggerAdminHydrateShortArticles(
  payload: AdminHydrateShortArticlesRequest = {},
): Promise<AdminOpsCommandPayload> {
  return requestApi<AdminOpsCommandPayload>('/api/v1/admin/ops/hydrate-short-articles', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function deleteAdminDlqEntry(entryId: string): Promise<AdminDlqDeletePayload> {
  return requestApi<AdminDlqDeletePayload>(`/api/v1/admin/dlq/${encodeURIComponent(entryId)}`, {
    method: 'DELETE',
  });
}

export async function batchReplayAdminDlq(
  payload: AdminDlqBatchRequest,
): Promise<AdminDlqBatchReplayPayload> {
  return requestApi<AdminDlqBatchReplayPayload>('/api/v1/admin/dlq/batch-replay', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function batchDeleteAdminDlq(
  payload: AdminDlqBatchRequest,
): Promise<AdminDlqBatchDeletePayload> {
  return requestApi<AdminDlqBatchDeletePayload>('/api/v1/admin/dlq/batch-delete', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}
