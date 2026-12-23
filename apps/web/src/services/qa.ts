import { requestApi } from '@/services/api';
import type {
  EventComparePayload,
  EventCompareRequest,
  QaAskPayload,
  QaAskRequest,
  QaHistoryPayload,
  QaHistoryQuery,
} from '@/types/qa';

export async function askInCorpusQa(payload: QaAskRequest): Promise<QaAskPayload> {
  const body: Record<string, unknown> = {
    question: payload.question,
    scope_type: payload.scope_type,
    scope_id: payload.scope_id ?? null,
  };
  if (payload.history && payload.history.length > 0) {
    body.history = payload.history.slice(-5).map((turn) => ({
      question: turn.question,
      answer: turn.answer,
    }));
  }
  return requestApi<QaAskPayload>('/api/v1/qa/ask', {
    method: 'POST',
    body: JSON.stringify(body),
  });
}

export async function fetchQaHistory(query: QaHistoryQuery): Promise<QaHistoryPayload> {
  const params = new URLSearchParams();
  params.set('scope_type', query.scope_type);
  if (query.scope_id) {
    params.set('scope_id', query.scope_id);
  }
  if (typeof query.limit === 'number' && query.limit > 0) {
    params.set('limit', String(query.limit));
  }
  return requestApi<QaHistoryPayload>(`/api/v1/qa/history?${params.toString()}`);
}

export async function compareEvents(payload: EventCompareRequest): Promise<EventComparePayload> {
  const body: Record<string, unknown> = {
    event_ids: payload.event_ids,
  };
  if (payload.focus?.trim()) {
    body.focus = payload.focus.trim();
  }
  return requestApi<EventComparePayload>('/api/v1/qa/compare', {
    method: 'POST',
    body: JSON.stringify(body),
  });
}
