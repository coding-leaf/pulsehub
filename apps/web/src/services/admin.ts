import { requestApi } from '@/services/api';
import type {
  AdminAiBillingPayload,
  AdminAiBudgetConfigPayload,
  AdminAiBudgetConfigUpdateRequest,
  AdminAiBudgetPayload,
  AdminAiEmergencyStopRequest,
  AdminCrawlTriggerRequest,
  AdminDlqListPayload,
  AdminDlqReplayPayload,
  AdminOpsCommandPayload,
  AdminPipelineRunItem,
  AdminSafetyStatsPayload,
  AdminSourceItem,
  AdminSourcePatchRequest,
} from '@/types/admin';
import type { AdminOverviewPayload } from '@/types/auth';

export async function fetchAdminOverview(): Promise<AdminOverviewPayload> {
  return requestApi<AdminOverviewPayload>('/api/v1/admin/overview');
}

export async function fetchAdminSources(): Promise<AdminSourceItem[]> {
  return requestApi<AdminSourceItem[]>('/api/v1/admin/sources');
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
