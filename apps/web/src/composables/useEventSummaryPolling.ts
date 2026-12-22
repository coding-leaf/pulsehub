import { onUnmounted, type Ref } from 'vue';
import { ApiError } from '@/services/api';
import { fetchEventDetail } from '@/services/events';
import type { EventDetail } from '@/types/events';

const POLL_INTERVAL_MS = 3000;
const MAX_UNCLAIMED_POLLS = 20;
const MAX_TOTAL_POLLS = 40;
const TIMEOUT_MESSAGE = '脉络仍在后台整理中，稍后刷新即可查看。';

export interface UseEventSummaryPollingOptions {
  eventId: Ref<string>;
  detail: Ref<EventDetail | null>;
  notFound: Ref<boolean>;
  actionError: Ref<string | null>;
}

export function useEventSummaryPolling(options: UseEventSummaryPollingOptions) {
  let pollTimer: number | null = null;
  let awaitingClaim = false;
  let unclaimedPolls = 0;
  let totalPolls = 0;
  let dispatchedFromStatus: EventDetail['summary_status'] | null = null;
  let dispatchedUpdatedAt: string | null = null;

  function stopPolling(): void {
    if (pollTimer !== null) {
      window.clearInterval(pollTimer);
      pollTimer = null;
    }
    awaitingClaim = false;
    unclaimedPolls = 0;
    totalPolls = 0;
    dispatchedFromStatus = null;
    dispatchedUpdatedAt = null;
  }

  function startPolling(
    targetEventId: string,
    claimSnapshot?: {
      fromStatus: EventDetail['summary_status'];
      updatedAt: string;
    },
  ): void {
    if (pollTimer !== null) {
      window.clearInterval(pollTimer);
      pollTimer = null;
    }

    if (claimSnapshot) {
      awaitingClaim = true;
      unclaimedPolls = 0;
      dispatchedFromStatus = claimSnapshot.fromStatus;
      dispatchedUpdatedAt = claimSnapshot.updatedAt;
    } else {
      awaitingClaim = false;
      unclaimedPolls = 0;
      dispatchedFromStatus = null;
      dispatchedUpdatedAt = null;
    }

    totalPolls = 0;
    pollTimer = window.setInterval(async () => {
      if (options.eventId.value !== targetEventId) {
        stopPolling();
        return;
      }
      totalPolls += 1;
      try {
        const latest = await fetchEventDetail(targetEventId);
        if (options.eventId.value !== targetEventId) return;

        if (latest.summary_status === 'ready') {
          options.detail.value = latest;
          stopPolling();
          return;
        }

        if (latest.summary_status === 'generating') {
          awaitingClaim = false;
          unclaimedPolls = 0;
          options.detail.value = latest;
          if (totalPolls >= MAX_TOTAL_POLLS) {
            options.actionError.value = TIMEOUT_MESSAGE;
            stopPolling();
          }
          return;
        }

        if (awaitingClaim) {
          const newlyFailed =
            latest.summary_status === 'failed' &&
            (dispatchedFromStatus !== 'failed' || latest.updated_at !== dispatchedUpdatedAt);
          if (newlyFailed) {
            options.detail.value = latest;
            stopPolling();
            return;
          }

          unclaimedPolls += 1;
          if (unclaimedPolls >= MAX_UNCLAIMED_POLLS || totalPolls >= MAX_TOTAL_POLLS) {
            options.detail.value = latest;
            options.actionError.value = TIMEOUT_MESSAGE;
            stopPolling();
            return;
          }

          options.detail.value = { ...latest, summary_status: 'generating' };
          return;
        }

        options.detail.value = latest;
        if (latest.summary_status === 'failed' || totalPolls >= MAX_TOTAL_POLLS) {
          if (totalPolls >= MAX_TOTAL_POLLS && latest.summary_status !== 'failed') {
            options.actionError.value = TIMEOUT_MESSAGE;
          }
          stopPolling();
        }
      } catch (err) {
        if (err instanceof ApiError && err.isNotFound) {
          stopPolling();
          options.notFound.value = true;
          options.detail.value = null;
          return;
        }
        if (totalPolls >= MAX_TOTAL_POLLS) {
          options.actionError.value = TIMEOUT_MESSAGE;
          stopPolling();
        }
      }
    }, POLL_INTERVAL_MS);
  }

  onUnmounted(() => {
    stopPolling();
  });

  return {
    startPolling,
    stopPolling,
  };
}
