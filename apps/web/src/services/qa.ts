import { requestApi } from '@/services/api';
import type { QaAskPayload, QaAskRequest, QaHistoryPayload, QaHistoryQuery } from '@/types/qa';

export async function askInCorpusQa(payload: QaAskRequest): Promise<QaAskPayload> {
  return requestApi<QaAskPayload>('/api/v1/qa/ask', {
    method: 'POST',
    body: JSON.stringify({
      question: payload.question,
      scope_type: payload.scope_type,
      scope_id: payload.scope_id ?? null,
    }),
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
