import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { askInCorpusQa, compareEvents } from '@/services/qa';

function jsonResponse(data: unknown): Response {
  return new Response(
    JSON.stringify({
      code: 0,
      message: 'ok',
      data,
      trace_id: 'tr_qa_test',
      timestamp: '2026-12-23T00:00:00Z',
    }),
    { status: 200, headers: { 'Content-Type': 'application/json' } },
  );
}

describe('qa service Slice 4 contract', () => {
  const fetchMock = vi.fn<typeof fetch>();

  beforeEach(() => {
    fetchMock.mockReset();
    vi.stubGlobal('fetch', fetchMock);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('forwards up to the last 5 conversation history turns on askInCorpusQa', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        qa_id: 'qa_1',
        scope_type: 'global',
        question: '第七问',
        answer: '回答七',
        key_points: [],
        citations: [],
        insufficient_evidence: false,
        safety_status: 'passed',
        created_at: '2026-12-23T00:00:00Z',
      }),
    );

    const sixTurns = Array.from({ length: 6 }, (_, i) => ({
      question: `问题${i + 1}`,
      answer: `回答${i + 1}`,
    }));

    await askInCorpusQa({
      question: '第七问',
      scope_type: 'global',
      history: sixTurns,
    });

    const body = JSON.parse(String(fetchMock.mock.calls[0]?.[1]?.body)) as {
      question: string;
      history: Array<{ question: string; answer: string }>;
    };
    expect(body.question).toBe('第七问');
    expect(body.history).toHaveLength(5);
    expect(body.history[0]?.question).toBe('问题2');
    expect(body.history[4]?.question).toBe('问题6');
  });

  it('posts snake_case payload to /api/v1/qa/compare', async () => {
    fetchMock.mockResolvedValueOnce(
      jsonResponse({
        status: 'ok',
        safety_status: 'passed',
        title: '对比结果',
        executive_summary: '摘要',
        common_threads: [],
        key_differences: [],
        event_matrix: [],
        citations: [],
        model: 'deepseek-chat',
      }),
    );

    await compareEvents({ event_ids: ['evt_1', 'evt_2'], focus: ' 时间线差异 ' });
    expect(fetchMock.mock.calls[0]?.[0]).toBe('/api/v1/qa/compare');
    expect(JSON.parse(String(fetchMock.mock.calls[0]?.[1]?.body))).toEqual({
      event_ids: ['evt_1', 'evt_2'],
      focus: '时间线差异',
    });
  });
});
