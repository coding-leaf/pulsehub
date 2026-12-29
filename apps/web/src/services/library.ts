import { requestApi, requestText, requestVoid } from '@/services/api';
import type {
  CohesionCheckPayload,
  LibraryExportRequest,
  LibraryGroupsPayload,
  LibraryListPayload,
  LibraryListQuery,
  LibraryStatusPayload,
  LibrarySuggestionsPayload,
  SavedEventItem,
  SaveLibraryItemRequest,
  UpdateLibraryItemRequest,
} from '@/types/library';

export async function fetchLibraryItems(query: LibraryListQuery = {}): Promise<LibraryListPayload> {
  const params = new URLSearchParams();
  if (query.folder?.trim()) params.set('folder', query.folder.trim());
  if (query.q?.trim()) params.set('q', query.q.trim());
  if (query.tag?.trim()) params.set('tag', query.tag.trim());
  if (query.pinned_only) params.set('pinned_only', 'true');
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));
  const qs = params.toString();
  return requestApi<LibraryListPayload>(qs ? `/api/v1/library?${qs}` : '/api/v1/library');
}

export async function fetchLibraryStatus(eventIds: readonly string[]): Promise<LibraryStatusPayload> {
  const unique = Array.from(new Set(eventIds.map((id) => id.trim()).filter(Boolean)));
  if (unique.length === 0) {
    return { saved_event_ids: [] };
  }
  const params = new URLSearchParams({ event_ids: unique.join(',') });
  return requestApi<LibraryStatusPayload>(`/api/v1/library/status?${params.toString()}`);
}

export async function saveLibraryItem(payload: SaveLibraryItemRequest): Promise<SavedEventItem> {
  return requestApi<SavedEventItem>('/api/v1/library/items', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateLibraryItem(
  savedId: string,
  payload: UpdateLibraryItemRequest,
): Promise<SavedEventItem> {
  return requestApi<SavedEventItem>(`/api/v1/library/items/${encodeURIComponent(savedId)}`, {
    method: 'PATCH',
    body: JSON.stringify(payload),
  });
}

export async function deleteLibraryItem(savedId: string): Promise<void> {
  await requestVoid(`/api/v1/library/items/${encodeURIComponent(savedId)}`, {
    method: 'DELETE',
  });
}

export async function deleteLibraryItemByEvent(eventId: string): Promise<void> {
  await requestVoid(`/api/v1/library/by-event/${encodeURIComponent(eventId)}`, {
    method: 'DELETE',
  });
}

export async function fetchLibraryGroups(folder?: string): Promise<LibraryGroupsPayload> {
  const params = new URLSearchParams();
  if (folder?.trim()) params.set('folder', folder.trim());
  const qs = params.toString();
  return requestApi<LibraryGroupsPayload>(qs ? `/api/v1/library/groups?${qs}` : '/api/v1/library/groups');
}

export async function fetchLibrarySuggestions(eventId: string): Promise<LibrarySuggestionsPayload> {
  const params = new URLSearchParams({ event_id: eventId.trim() });
  return requestApi<LibrarySuggestionsPayload>(`/api/v1/library/suggestions?${params.toString()}`);
}

export async function checkEventsCohesion(
  eventIds: readonly string[],
): Promise<CohesionCheckPayload> {
  const unique = Array.from(new Set(eventIds.map((id) => id.trim()).filter(Boolean)));
  return requestApi<CohesionCheckPayload>('/api/v1/events/cohesion-check', {
    method: 'POST',
    body: JSON.stringify({ event_ids: unique }),
  });
}

export async function exportLibraryMarkdown(
  payload: LibraryExportRequest,
  filename?: string,
): Promise<string> {
  const markdown = await requestText('/api/v1/library/export.md', 'text/markdown', {
    method: 'POST',
    body: JSON.stringify(payload),
  });

  if (typeof window !== 'undefined' && typeof URL.createObjectURL === 'function') {
    const blob = new Blob([markdown], { type: 'text/markdown;charset=utf-8' });
    const objectUrl = URL.createObjectURL(blob);
    const safeBase = (filename || payload.title || 'pulsehub-library-brief')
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
