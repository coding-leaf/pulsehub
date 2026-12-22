import { requestApi } from '@/services/api';

export interface HealthPayload {
  service: string;
  status: string;
  version: string;
  env: string;
  nosql_mode: string;
}

export async function fetchHealth(): Promise<HealthPayload> {
  return requestApi<HealthPayload>('/api/v1/health');
}
