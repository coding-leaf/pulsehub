export interface ApiResponse<T> {
  code: number;
  message: string;
  data: T | null;
  trace_id: string;
  timestamp: string;
}

export interface HealthPayload {
  service: string;
  status: string;
  version: string;
  env: string;
  nosql_mode: string;
}

export async function fetchHealth(): Promise<HealthPayload> {
  const response = await fetch('/api/v1/health', {
    headers: { Accept: 'application/json' },
  });
  if (!response.ok) {
    throw new Error(`HTTP ${response.status}`);
  }
  const envelope = (await response.json()) as ApiResponse<HealthPayload>;
  if (envelope.code !== 0 || !envelope.data) {
    throw new Error(envelope.message || `API code ${envelope.code}`);
  }
  return envelope.data;
}
