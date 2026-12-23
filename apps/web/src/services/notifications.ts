import { requestApi, requestVoid } from '@/services/api';
import type {
  ChannelDigestNowResponse,
  ChannelTestPayload,
  NotificationChannelCreateRequest,
  NotificationChannelItem,
  NotificationChannelPatchRequest,
  NotificationItem,
  NotificationListQuery,
  NotificationPagePayload,
} from '@/types/notifications';

export async function fetchNotifications(
  query: NotificationListQuery = {},
): Promise<NotificationPagePayload> {
  const params = new URLSearchParams();
  if (query.unread_only) params.set('unread_only', 'true');
  if (query.radar_id) params.set('radar_id', query.radar_id);
  if (query.channel_scope) params.set('channel_scope', query.channel_scope);
  if (query.status) params.set('status', query.status);
  if (query.page && query.page > 0) params.set('page', String(query.page));
  if (query.page_size && query.page_size > 0) params.set('page_size', String(query.page_size));

  const qs = params.toString();
  const url = qs ? `/api/v1/notifications?${qs}` : '/api/v1/notifications';
  return requestApi<NotificationPagePayload>(url);
}

export async function retryNotificationDelivery(deliveryId: string): Promise<NotificationItem> {
  return requestApi<NotificationItem>(
    `/api/v1/notifications/${encodeURIComponent(deliveryId)}/retry`,
    {
      method: 'POST',
    },
  );
}

export async function markNotificationRead(deliveryId: string): Promise<void> {
  return requestVoid(`/api/v1/notifications/${encodeURIComponent(deliveryId)}/read`, {
    method: 'POST',
  });
}

export async function markAllNotificationsRead(): Promise<void> {
  return requestVoid('/api/v1/notifications/read-all', {
    method: 'POST',
  });
}

export async function fetchNotificationChannels(): Promise<NotificationChannelItem[]> {
  return requestApi<NotificationChannelItem[]>('/api/v1/notification-channels');
}

export async function createNotificationChannel(
  payload: NotificationChannelCreateRequest,
): Promise<NotificationChannelItem> {
  return requestApi<NotificationChannelItem>('/api/v1/notification-channels', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateNotificationChannel(
  channelConfigId: string,
  payload: NotificationChannelPatchRequest,
): Promise<NotificationChannelItem> {
  return requestApi<NotificationChannelItem>(
    `/api/v1/notification-channels/${encodeURIComponent(channelConfigId)}`,
    {
      method: 'PATCH',
      body: JSON.stringify(payload),
    },
  );
}

export async function deleteNotificationChannel(channelConfigId: string): Promise<void> {
  return requestVoid(`/api/v1/notification-channels/${encodeURIComponent(channelConfigId)}`, {
    method: 'DELETE',
  });
}

export async function testNotificationChannel(
  channelConfigId: string,
): Promise<ChannelTestPayload> {
  return requestApi<ChannelTestPayload>(
    `/api/v1/notification-channels/${encodeURIComponent(channelConfigId)}/test`,
    {
      method: 'POST',
    },
  );
}

export async function sendChannelDigestNow(
  channelConfigId: string,
): Promise<ChannelDigestNowResponse> {
  return requestApi<ChannelDigestNowResponse>(
    `/api/v1/notification-channels/${encodeURIComponent(channelConfigId)}/digest-now`,
    {
      method: 'POST',
    },
  );
}
