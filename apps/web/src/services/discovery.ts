import { requestApi } from '@/services/api';
import type {
  SourceDirectoryPayload,
  SourceDirectoryQuery,
  TopicHubPayload,
} from '@/types/discovery';

export async function fetchSourcesDirectory(
  query: SourceDirectoryQuery = {},
): Promise<SourceDirectoryPayload> {
  const params = new URLSearchParams();
  if (query.channel?.trim()) params.set('channel', query.channel.trim());
  if (query.region) params.set('region', query.region);
  const qs = params.toString();
  return requestApi<SourceDirectoryPayload>(
    qs ? `/api/v1/sources/directory?${qs}` : '/api/v1/sources/directory',
  );
}

export async function fetchTopicHub(topic: string, limit = 20): Promise<TopicHubPayload> {
  const params = new URLSearchParams({ limit: String(limit) });
  return requestApi<TopicHubPayload>(
    `/api/v1/topics/${encodeURIComponent(topic.trim())}?${params.toString()}`,
  );
}
