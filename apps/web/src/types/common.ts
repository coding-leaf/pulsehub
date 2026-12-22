export interface PagePayload<T> {
  page: number;
  page_size: number;
  total: number;
  items: T[];
}

export interface BaseChannelItem {
  channel_key: string;
  display_name: string;
  description: string;
  sort_order: number;
  enabled: boolean;
}
