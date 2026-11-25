import { requestApi } from '@/services/api';
import type { QaAskPayload, QaAskRequest } from '@/types/qa';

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
