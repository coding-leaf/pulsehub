// @vitest-environment happy-dom
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { ApiError, configureApiAuth } from '@/services/api';
import {
  createReportShare,
  deleteReport,
  exportReportMarkdown,
  fetchPublicShare,
  fetchReportDetail,
  fetchReports,
  fetchReportShares,
  generateReport,
  retryReport,
  revokeReportShare,
  unlockPublicShare,
  updateReport,
} from '@/services/reports';

function jsonEnvelope(data: unknown, status = 200, code = 0, message = 'ok'): Response {
  return new Response(
    JSON.stringify({
      code,
      message,
      data,
      trace_id: 'tr_rpt_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status, headers: { 'Content-Type': 'application/json' } },
  );
}

describe('services/reports', () => {
  const fetchMock = vi.fn<typeof fetch>();
  const onUnauthorized = vi.fn();

  beforeEach(() => {
    fetchMock.mockReset();
    onUnauthorized.mockReset();
    vi.stubGlobal('fetch', fetchMock);
    configureApiAuth({
      getToken: () => 'jwt-secret-token',
      onUnauthorized,
    });
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('sends Authorization header for authenticated report endpoints', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonEnvelope({ items: [], page: 1, size: 20, total: 0 }))
      .mockResolvedValueOnce(jsonEnvelope({ report_id: 'rpt_1' }))
      .mockResolvedValueOnce(jsonEnvelope({ report_id: 'rpt_1' }))
      .mockResolvedValueOnce(jsonEnvelope({ report_id: 'rpt_1' }))
      .mockResolvedValueOnce(jsonEnvelope({ deleted: true, report_id: 'rpt_1' }))
      .mockResolvedValueOnce(jsonEnvelope({ items: [] }))
      .mockResolvedValueOnce(
        jsonEnvelope({
          share_token: 'tok_raw',
          share_path: '/share/tok_raw',
          item: { share_id: 'shr_1' },
        }),
      )
      .mockResolvedValueOnce(jsonEnvelope({ share_id: 'shr_1', status: 'revoked' }));

    await fetchReports(1, 20);
    await generateReport({
      template_type: 'weekly_brief',
      source_mode: 'events',
      event_ids: ['evt_1'],
    });
    await fetchReportDetail('rpt_1');
    await updateReport('rpt_1', { title: '新标题', user_notes: '备注' });
    await deleteReport('rpt_1');
    await fetchReportShares('rpt_1');
    await createReportShare('rpt_1', { expires_in_days: 7, passcode: null });
    await revokeReportShare('rpt_1', 'shr_1');

    expect(fetchMock).toHaveBeenCalledTimes(8);
    for (const call of fetchMock.mock.calls) {
      const headers = new Headers(call[1]?.headers);
      expect(headers.get('Authorization')).toBe('Bearer jwt-secret-token');
    }
  });

  it('exports report markdown with auth header', async () => {
    fetchMock.mockResolvedValueOnce(
      new Response('# 研报标题\n\n内容', {
        status: 200,
        headers: { 'Content-Type': 'text/markdown; charset=utf-8' },
      }),
    );
    const md = await exportReportMarkdown('rpt_1', '测试研报');
    expect(md).toContain('# 研报标题');
    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('/api/v1/reports/rpt_1/export?format=markdown');
    expect(new Headers(init?.headers).get('Authorization')).toBe('Bearer jwt-secret-token');
  });

  it('fetchPublicShare does NOT send Authorization header and does NOT trigger unauthorizedHandler', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonEnvelope(
        {
          locked: true,
          passcode_required: true,
          title: null,
          expires_at: '2026-12-30T00:00:00Z',
          report: null,
        },
        200,
      ),
    );

    const res = await fetchPublicShare('abc/def');
    expect(res.locked).toBe(true);
    expect(res.report).toBeNull();

    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('/api/v1/public/shares/abc%2Fdef');
    expect(new Headers(init?.headers).has('Authorization')).toBe(false);
    expect(onUnauthorized).not.toHaveBeenCalled();

    // Even if a public endpoint ever returns 401/404, unauthorizedHandler MUST NOT fire
    fetchMock.mockResolvedValueOnce(jsonEnvelope(null, 401, 40101, 'unauthorized'));
    await expect(fetchPublicShare('abc')).rejects.toBeInstanceOf(ApiError);
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  it('unlockPublicShare uses raw fetch without Authorization and throws ApiError on wrong passcode', async () => {
    fetchMock.mockResolvedValueOnce(jsonEnvelope(null, 400, 40001, '访问口令错误'));

    await expect(unlockPublicShare('tok_1', 'wrong')).rejects.toMatchObject({
      status: 400,
      code: 40001,
    });

    const [url, init] = fetchMock.mock.calls[0]!;
    expect(url).toBe('/api/v1/public/shares/tok_1/unlock');
    expect(init?.method).toBe('POST');
    expect(JSON.parse(String(init?.body))).toEqual({ passcode: 'wrong' });
    expect(new Headers(init?.headers).has('Authorization')).toBe(false);
    expect(onUnauthorized).not.toHaveBeenCalled();
  });

  it('supports HTTP 202 queued responses for generateReport and retryReport', async () => {
    fetchMock
      .mockResolvedValueOnce(jsonEnvelope({ report_id: 'rpt_async', status: 'queued' }, 202))
      .mockResolvedValueOnce(jsonEnvelope({ report_id: 'rpt/async', status: 'queued' }, 202));

    const created = await generateReport({
      template_type: 'weekly_brief',
      source_mode: 'events',
      event_ids: ['evt_1'],
    });
    expect(created.status).toBe('queued');
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/reports/generate');

    const retried = await retryReport('rpt/async');
    expect(retried.status).toBe('queued');
    const [retryUrl, retryInit] = fetchMock.mock.calls[1]!;
    expect(retryUrl).toBe('/api/v1/reports/rpt%2Fasync/retry');
    expect(retryInit?.method).toBe('POST');
    expect(new Headers(retryInit?.headers).get('Authorization')).toBe('Bearer jwt-secret-token');
  });
});
