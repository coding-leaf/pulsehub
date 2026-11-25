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

export class ApiError extends Error {
  readonly status: number;
  readonly code?: number;

  constructor(message: string, status: number, code?: number) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.code = code;
  }

  get isNotFound(): boolean {
    return this.status === 404 || this.code === 40401;
  }
}

export async function requestApi<T>(url: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) {
    headers.set('Accept', 'application/json');
  }

  const response = await fetch(url, { ...init, headers });
  const contentType = response.headers.get('content-type') ?? '';
  let envelope: ApiResponse<T> | null = null;

  if (contentType.includes('application/json')) {
    try {
      envelope = (await response.json()) as ApiResponse<T>;
    } catch {
      envelope = null;
    }
  }

  if (!response.ok) {
    const message = envelope?.message || `HTTP ${response.status}`;
    throw new ApiError(message, response.status, envelope?.code);
  }

  if (!envelope || envelope.code !== 0 || envelope.data === null || envelope.data === undefined) {
    throw new ApiError(
      envelope?.message || `API code ${envelope?.code ?? 'invalid'}`,
      response.status,
      envelope?.code,
    );
  }

  return envelope.data;
}

export async function fetchHealth(): Promise<HealthPayload> {
  return requestApi<HealthPayload>('/api/v1/health');
}
