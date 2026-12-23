import type { PagePayload } from '@/types/common';
import type { RadarAlertType } from '@/types/radars';

export type NotificationChannelType = 'in_app' | 'feishu' | 'dingtalk' | 'wecom' | 'email' | 'rss';

export type CreatableNotificationChannelType = 'feishu' | 'dingtalk' | 'wecom' | 'email';

export type DeliveryStatus = 'queued' | 'sent' | 'failed' | 'retrying' | 'skipped';

export type NotificationChannelScope = 'in_app' | 'external' | 'all';

export interface NotificationChannelCreateRequest {
  channel_type: CreatableNotificationChannelType;
  label?: string | null;
  target: string;
  enabled?: boolean;
}

export interface NotificationChannelPatchRequest {
  label?: string;
  target?: string;
  enabled?: boolean;
}

export interface NotificationChannelItem {
  channel_config_id: string;
  channel_type: NotificationChannelType;
  label: string;
  target_masked: string;
  enabled: boolean;
  verified: boolean;
  created_at: string;
}

export interface ChannelTestPayload {
  channel_config_id: string;
  channel_type: string;
  delivered: boolean;
  message: string;
}

export type NotificationAlertType = RadarAlertType | 'report_ready' | 'report_failed';

export interface NotificationItem {
  delivery_id: string;
  radar_id: string;
  radar_name: string;
  event_id: string;
  event_title: string;
  event_summary_lead?: string | null;
  channel_key: string;
  channel_type?: NotificationChannelType;
  attempt_count?: number;
  error_message?: string | null;
  match_score: number;
  matched_terms: string[];
  alert_type?: NotificationAlertType;
  alert_reason?: string | null;
  status: DeliveryStatus;
  is_read: boolean;
  read_at?: string | null;
  created_at: string;
}

export interface NotificationPagePayload extends PagePayload<NotificationItem> {
  unread_count: number;
}

export interface NotificationListQuery {
  unread_only?: boolean;
  radar_id?: string;
  channel_scope?: NotificationChannelScope;
  status?: DeliveryStatus;
  page?: number;
  page_size?: number;
}
