import type { CitationItem } from '@/types/events';

export type ReportTemplateType =
  | 'weekly_brief'
  | 'competitor_watch'
  | 'event_retrospective'
  | 'policy_compliance'
  | 'custom';

export type ReportTriggerType = 'manual' | 'scheduled';

export type ReportSourceMode = 'events' | 'radar';

export type ReportStatus = 'queued' | 'generating' | 'completed' | 'failed';

export type ReportShareStatus = 'active' | 'revoked';

export type ReportWritingStyle = 'executive' | 'analyst' | 'newsletter' | 'plain';

export type ReportLengthTier = 'concise' | 'standard' | 'deep';

export const MAX_REPORT_FOCUS_NOTE_LENGTH = 400;
export const MAX_REPORT_CUSTOM_STYLE_NOTE_LENGTH = 200;

export interface ReportWritingStyleMeta {
  value: ReportWritingStyle;
  label: string;
  hint: string;
}

export const REPORT_WRITING_STYLE_OPTIONS: ReportWritingStyleMeta[] = [
  {
    value: 'executive',
    label: '高管决策版',
    hint: '结论前置，聚焦关键判断与决策影响',
  },
  {
    value: 'analyst',
    label: '深度研究版',
    hint: '论据翔实，侧重因果链条与交叉印证',
  },
  {
    value: 'newsletter',
    label: '行业简讯版',
    hint: '节奏明快，适合团队周报与快览同步',
  },
  {
    value: 'plain',
    label: '通俗解读版',
    hint: '浅显直白，用日常语言解释专业脉络',
  },
];

export interface ReportLengthTierMeta {
  value: ReportLengthTier;
  label: string;
}

export const REPORT_LENGTH_TIER_OPTIONS: ReportLengthTierMeta[] = [
  { value: 'concise', label: '精简速览' },
  { value: 'standard', label: '标准研报' },
  { value: 'deep', label: '深度长文' },
];

export function resolveWritingStyleLabel(style?: ReportWritingStyle | string | null): string | null {
  if (!style) return null;
  const found = REPORT_WRITING_STYLE_OPTIONS.find((item) => item.value === style);
  return found ? found.label : null;
}

export function resolveLengthTierLabel(tier?: ReportLengthTier | string | null): string | null {
  if (!tier) return null;
  const found = REPORT_LENGTH_TIER_OPTIONS.find((item) => item.value === tier);
  return found ? found.label : null;
}

export interface ReportTemplateMeta {
  value: ReportTemplateType;
  label: string;
  description: string;
}

export const REPORT_TEMPLATE_OPTIONS: ReportTemplateMeta[] = [
  {
    value: 'weekly_brief',
    label: '行业周报',
    description: '梳理近期关键动态、趋势演进与跨事件关联脉络',
  },
  {
    value: 'competitor_watch',
    label: '竞品动态监测',
    description: '聚焦主要参与者动向、产品动作与战略节奏变化',
  },
  {
    value: 'event_retrospective',
    label: '热点事件复盘',
    description: '按时间线还原关键节点、各方反馈与后续观察点',
  },
  {
    value: 'policy_compliance',
    label: '政策合规简报',
    description: '提炼监管动向、条款变化与潜在合规关注点',
  },
];

export function resolveReportTemplateLabel(
  type: ReportTemplateType | string,
  customName?: string | null,
): string {
  const trimmedName = customName?.trim();
  if (trimmedName) return trimmedName;
  const found = REPORT_TEMPLATE_OPTIONS.find((item) => item.value === type);
  if (found) return found.label;
  if (type === 'custom') return '自定义模板';
  return type;
}

export interface ReportTemplateItem {
  template_id: string;
  name: string;
  description?: string | null;
  sections: string[];
  tone_guide?: string | null;
  default_focus_note?: string | null;
  created_at: string;
  updated_at: string;
}

export interface ReportTemplateListResponse {
  items: ReportTemplateItem[];
}

export interface CreateReportTemplateRequest {
  name: string;
  description?: string | null;
  sections: string[];
  tone_guide?: string | null;
  default_focus_note?: string | null;
}

export interface UpdateReportTemplateRequest {
  name?: string;
  description?: string | null;
  sections?: string[];
  tone_guide?: string | null;
  default_focus_note?: string | null;
}

export interface DeleteReportTemplateResponse {
  deleted: boolean;
  template_id: string;
}

export function resolveReportStatus(status?: ReportStatus | null): ReportStatus {
  return status ?? 'completed';
}

export interface ReportBulletPoint {
  text: string;
  cite_id?: string | null;
  event_id?: string | null;
}

export interface ReportSection {
  heading: string;
  content: string;
  bullet_points: ReportBulletPoint[];
}

export interface ReportSummaryItem {
  report_id: string;
  title: string;
  template_type: ReportTemplateType;
  custom_template_id?: string | null;
  template_name?: string | null;
  trigger_type?: ReportTriggerType;
  writing_style?: ReportWritingStyle | null;
  length_tier?: ReportLengthTier | null;
  custom_style_note?: string | null;
  source_mode: ReportSourceMode;
  source_radar_id?: string | null;
  source_event_count: number;
  executive_summary: string;
  model: string;
  total_tokens: number;
  cost_usd: number;
  cost_cny: number;
  active_share_count: number;
  status?: ReportStatus;
  error_code?: string | null;
  error_message?: string | null;
  created_at: string;
  updated_at: string;
}

export interface ReportListResponse {
  items: ReportSummaryItem[];
  page: number;
  size: number;
  total: number;
}

export interface ReportDetailResponse {
  report_id: string;
  title: string;
  template_type: ReportTemplateType;
  custom_template_id?: string | null;
  template_name?: string | null;
  trigger_type?: ReportTriggerType;
  writing_style?: ReportWritingStyle | null;
  length_tier?: ReportLengthTier | null;
  custom_style_note?: string | null;
  source_mode: ReportSourceMode;
  source_radar_id?: string | null;
  source_event_ids: string[];
  focus_note?: string | null;
  executive_summary: string;
  sections: ReportSection[];
  key_takeaways: ReportBulletPoint[];
  citations: CitationItem[];
  user_notes?: string | null;
  model: string;
  prompt_tokens: number;
  completion_tokens: number;
  total_tokens: number;
  cost_usd: number;
  cost_cny: number;
  redacted_event_count: number;
  redacted_notice?: string | null;
  status?: ReportStatus;
  error_code?: string | null;
  error_message?: string | null;
  created_at: string;
  updated_at: string;
}

export interface GenerateReportRequest {
  template_type: ReportTemplateType;
  custom_template_id?: string | null;
  source_mode: ReportSourceMode;
  event_ids?: string[];
  radar_id?: string | null;
  focus_note?: string | null;
  writing_style?: ReportWritingStyle | null;
  length_tier?: ReportLengthTier | null;
  custom_style_note?: string | null;
}

export interface UpdateReportRequest {
  title?: string;
  user_notes?: string;
}

export interface DeleteReportResponse {
  deleted: boolean;
  report_id: string;
}

export interface ReportShareItem {
  share_id: string;
  report_id: string;
  token_prefix: string;
  passcode_required: boolean;
  status: ReportShareStatus;
  expires_at?: string | null;
  view_count: number;
  last_viewed_at?: string | null;
  revoked_at?: string | null;
  created_at: string;
}

export interface ReportShareListResponse {
  items: ReportShareItem[];
}

export interface CreateReportShareRequest {
  expires_in_days: 1 | 7 | 30 | null;
  passcode?: string | null;
}

export interface CreateReportShareResponse {
  share_token: string;
  share_path: string;
  item: ReportShareItem;
}

export interface PublicSharedReportDto {
  report_id?: string | null;
  title: string;
  template_type: ReportTemplateType;
  custom_template_id?: string | null;
  template_name?: string | null;
  executive_summary: string;
  sections: ReportSection[];
  key_takeaways: ReportBulletPoint[];
  citations: CitationItem[];
  redacted_event_count: number;
  redacted_notice?: string | null;
  created_at?: string | null;
  updated_at?: string | null;
}

export interface PublicShareResponse {
  locked: boolean;
  passcode_required: boolean;
  title?: string | null;
  expires_at?: string | null;
  shared_at?: string | null;
  view_count?: number;
  report: PublicSharedReportDto | null;
}
