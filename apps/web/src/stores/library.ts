import { defineStore } from 'pinia';
import { ref, watch } from 'vue';
import {
  deleteLibraryItem,
  deleteLibraryItemByEvent,
  fetchLibraryStatus,
  saveLibraryItem,
  updateLibraryItem,
} from '@/services/library';
import { useAuthStore } from '@/stores/auth';
import type {
  SavedEventItem,
  SaveLibraryItemRequest,
  UpdateLibraryItemRequest,
} from '@/types/library';

export const useLibraryStore = defineStore('library', () => {
  const authStore = useAuthStore();

  const savedEventIds = ref<Set<string>>(new Set());
  const itemsByEventId = ref<Record<string, SavedEventItem>>({});

  function reset(): void {
    savedEventIds.value = new Set();
    itemsByEventId.value = {};
  }

  function isSaved(eventId: string): boolean {
    return savedEventIds.value.has(eventId);
  }

  function markSaved(item: SavedEventItem): void {
    const next = new Set(savedEventIds.value);
    next.add(item.event_id);
    savedEventIds.value = next;
    itemsByEventId.value = {
      ...itemsByEventId.value,
      [item.event_id]: item,
    };
  }

  function markSavedEventIds(eventIds: readonly string[]): void {
    const next = new Set(savedEventIds.value);
    let changed = false;
    for (const rawId of eventIds) {
      const id = rawId.trim();
      if (id && !next.has(id)) {
        next.add(id);
        changed = true;
      }
    }
    if (changed) {
      savedEventIds.value = next;
    }
  }

  function unmarkEvent(eventId: string): void {
    if (savedEventIds.value.has(eventId)) {
      const next = new Set(savedEventIds.value);
      next.delete(eventId);
      savedEventIds.value = next;
    }
    if (itemsByEventId.value[eventId]) {
      const nextMap = { ...itemsByEventId.value };
      delete nextMap[eventId];
      itemsByEventId.value = nextMap;
    }
  }

  async function syncStatus(eventIds: readonly string[]): Promise<void> {
    if (!authStore.isAuthenticated) {
      reset();
      return;
    }
    const unique = Array.from(new Set(eventIds.map((id) => id.trim()).filter(Boolean)));
    if (unique.length === 0) return;

    try {
      const res = await fetchLibraryStatus(unique);
      const savedSet = new Set(res.saved_event_ids);
      const next = new Set(savedEventIds.value);
      for (const id of unique) {
        if (savedSet.has(id)) {
          next.add(id);
        } else {
          next.delete(id);
        }
      }
      savedEventIds.value = next;
    } catch {
      // Non-blocking status sync failure should not break plaza reading
    }
  }

  async function save(payload: SaveLibraryItemRequest): Promise<SavedEventItem> {
    const item = await saveLibraryItem(payload);
    markSaved(item);
    return item;
  }

  async function update(
    savedId: string,
    payload: UpdateLibraryItemRequest,
  ): Promise<SavedEventItem> {
    const item = await updateLibraryItem(savedId, payload);
    markSaved(item);
    return item;
  }

  async function remove(savedId: string, eventId?: string): Promise<void> {
    await deleteLibraryItem(savedId);
    if (eventId) {
      unmarkEvent(eventId);
    }
  }

  async function removeByEvent(eventId: string): Promise<void> {
    await deleteLibraryItemByEvent(eventId);
    unmarkEvent(eventId);
  }

  async function toggleSave(
    eventId: string,
    defaults: Omit<SaveLibraryItemRequest, 'event_id'> = {},
  ): Promise<{ saved: boolean; item?: SavedEventItem }> {
    if (isSaved(eventId)) {
      await removeByEvent(eventId);
      return { saved: false };
    }
    const item = await save({ event_id: eventId, ...defaults });
    return { saved: true, item };
  }

  watch(
    () => authStore.isAuthenticated,
    (authed) => {
      if (!authed) {
        reset();
      }
    },
  );

  return {
    savedEventIds,
    itemsByEventId,
    isSaved,
    markSaved,
    markSavedEventIds,
    unmarkEvent,
    syncStatus,
    save,
    update,
    remove,
    removeByEvent,
    toggleSave,
    reset,
  };
});
