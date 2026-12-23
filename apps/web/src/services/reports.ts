import { ApiError, requestApi, requestText, type ApiResponse } from '@/services/api';
import type {
  CreateReportShareRequest,
  CreateReportShareResponse,
  CreateReportTemplateRequest,
  DeleteReportResponse,
  DeleteReportTemplateResponse,
  GenerateReportRequest,
  PublicShareResponse,
  ReportDetailResponse,
  ReportListResponse,
  ReportShareItem,
  ReportShareListResponse,
  ReportTemplateItem,
  ReportTemplateListResponse,
  UpdateReportRequest,
  UpdateReportTemplateRequest,
} from '@/types/reports';

export async function fetchReportTemplates(): Promise<ReportTemplateListResponse> {
  return requestApi<ReportTemplateListResponse>('/api/v1/reports/templates');
}

export async function createReportTemplate(
  payload: CreateReportTemplateRequest,
): Promise<ReportTemplateItem> {
  return requestApi<ReportTemplateItem>('/api/v1/reports/templates', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateReportTemplate(
  templateId: string,
  payload: UpdateReportTemplateRequest,
): Promise<ReportTemplateItem> {
  return requestApi<ReportTemplateItem>(
    `/api/v1/reports/templates/${encodeURIComponent(templateId)}`,
    {
      method: 'PATCH',
      body: JSON.stringify(payload),
    },
  );
}

export async function deleteReportTemplate(
  templateId: string,
): Promise<DeleteReportTemplateResponse> {
  return requestApi<DeleteReportTemplateResponse>(
    `/api/v1/reports/templates/${encodeURIComponent(templateId)}`,
    {
      method: 'DELETE',
    },
  );
}

export async function fetchReports(page = 1, size = 20): Promise<ReportListResponse> {
  const params = new URLSearchParams({
    page: String(page),
    size: String(size),
  });
  return requestApi<ReportListResponse>(`/api/v1/reports?${params.toString()}`);
}

export async function generateReport(
  payload: GenerateReportRequest,
): Promise<ReportDetailResponse> {
  return requestApi<ReportDetailResponse>('/api/v1/reports/generate', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function retryReport(reportId: string): Promise<ReportDetailResponse> {
  return requestApi<ReportDetailResponse>(
    `/api/v1/reports/${encodeURIComponent(reportId)}/retry`,
    {
      method: 'POST',
    },
  );
}

export async function fetchReportDetail(reportId: string): Promise<ReportDetailResponse> {
  return requestApi<ReportDetailResponse>(`/api/v1/reports/${encodeURIComponent(reportId)}`);
}

export async function updateReport(
  reportId: string,
  payload: UpdateReportRequest,
): Promise<ReportDetailResponse> {
  return requestApi<ReportDetailResponse>(`/api/v1/reports/${encodeURIComponent(reportId)}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export async function deleteReport(reportId: string): Promise<DeleteReportResponse> {
  return requestApi<DeleteReportResponse>(`/api/v1/reports/${encodeURIComponent(reportId)}`, {
    method: 'DELETE',
  });
}

export async function exportReportMarkdown(reportId: string, filename?: string): Promise<string> {
  const markdown = await requestText(
    `/api/v1/reports/${encodeURIComponent(reportId)}/export?format=markdown`,
    'text/markdown',
  );

  if (typeof window !== 'undefined' && typeof URL.createObjectURL === 'function') {
    const blob = new Blob([markdown], { type: 'text/markdown;charset=utf-8' });
    const objectUrl = URL.createObjectURL(blob);
    const safeBase = (filename || `pulsehub-report-${reportId}`)
      .replace(/[\\/:*?"<>|]/g, '-')
      .trim();
    const resolvedName = safeBase.endsWith('.md') ? safeBase : `${safeBase}.md`;

    try {
      const anchor = document.createElement('a');
      anchor.href = objectUrl;
      anchor.download = resolvedName;
      document.body.appendChild(anchor);
      anchor.click();
      document.body.removeChild(anchor);
    } finally {
      URL.revokeObjectURL(objectUrl);
    }
  }

  return markdown;
}

export async function fetchReportShares(reportId: string): Promise<ReportShareListResponse> {
  return requestApi<ReportShareListResponse>(
    `/api/v1/reports/${encodeURIComponent(reportId)}/shares`,
  );
}

export async function createReportShare(
  reportId: string,
  payload: CreateReportShareRequest,
): Promise<CreateReportShareResponse> {
  return requestApi<CreateReportShareResponse>(
    `/api/v1/reports/${encodeURIComponent(reportId)}/shares`,
    {
      method: 'POST',
      body: JSON.stringify(payload),
    },
  );
}

export async function revokeReportShare(
  reportId: string,
  shareId: string,
): Promise<ReportShareItem> {
  return requestApi<ReportShareItem>(
    `/api/v1/reports/${encodeURIComponent(reportId)}/shares/${encodeURIComponent(shareId)}`,
    {
      method: 'DELETE',
    },
  );
}

async function parsePublicEnvelope<T>(response: Response): Promise<ApiResponse<T> | null> {
  const contentType = response.headers.get('content-type') ?? '';
  if (!contentType.includes('application/json')) {
    return null;
  }
  try {
    return (await response.json()) as ApiResponse<T>;
  } catch {
    return null;
  }
}

async function sendPublicRequest<T>(url: string, init: RequestInit = {}): Promise<T> {
  const headers = new Headers(init.headers);
  if (!headers.has('Accept')) {
    headers.set('Accept', 'application/json');
  }
  if (init.body && typeof init.body === 'string' && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json');
  }
  // Explicitly use raw fetch without Authorization header or unauthorizedHandler redirect.
  const response = await fetch(url, { ...init, headers });
  const envelope = await parsePublicEnvelope<T>(response);

  if (!response.ok) {
    throw new ApiError(
      envelope?.message || `HTTP ${response.status}`,
      response.status,
      envelope?.code,
    );
  }
  if (!envelope || envelope.code !== 0) {
    throw new ApiError(
      envelope?.message || `API code ${envelope?.code ?? 'invalid'}`,
      response.status,
      envelope?.code,
    );
  }
  if (envelope.data === null || envelope.data === undefined) {
    throw new ApiError(envelope.message || '响应数据为空', response.status, envelope.code);
  }
  return envelope.data;
}

export async function fetchPublicShare(token: string): Promise<PublicShareResponse> {
  return sendPublicRequest<PublicShareResponse>(
    `/api/v1/public/shares/${encodeURIComponent(token)}`,
    { method: 'GET' },
  );
}

export async function unlockPublicShare(
  token: string,
  passcode: string,
): Promise<PublicShareResponse> {
  return sendPublicRequest<PublicShareResponse>(
    `/api/v1/public/shares/${encodeURIComponent(token)}/unlock`,
    {
      method: 'POST',
      body: JSON.stringify({ passcode }),
    },
  );
}
