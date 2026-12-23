import { requestApi, requestVoid } from '@/services/api';

export type SensitiveWordRuleType = 'block' | 'allow_context' | 'finance_advice';

export interface SensitiveWordRule {
  rule_id: string;
  term: string;
  rule_type: SensitiveWordRuleType;
  category: string;
  enabled: boolean;
  note: string | null;
  created_by: string | null;
  created_at: string | null;
  updated_at: string | null;
}

export interface ComplianceDynamicCounts {
  block: number;
  allow_context: number;
  finance_advice: number;
  total: number;
}

export interface ComplianceLexiconSummary {
  version: string;
  builtin_tier1_count: number;
  builtin_category_counts: Record<string, number>;
  builtin_leader_count: number;
  builtin_finance_rule_count: number;
  dynamic_counts: ComplianceDynamicCounts;
}

export interface ComplianceRuleListQuery {
  rule_type?: SensitiveWordRuleType | '';
  category?: string;
  q?: string;
  enabled?: boolean | '';
}

export interface ComplianceRuleListResponse {
  items: SensitiveWordRule[];
  total: number;
}

export interface CreateComplianceRuleRequest {
  term: string;
  rule_type: SensitiveWordRuleType;
  category: string;
  enabled: boolean;
  note: string;
}

export interface UpdateComplianceRuleRequest {
  enabled?: boolean;
  category?: string;
  note?: string;
}

export interface ComplianceHardBlockMatch {
  term: string;
  category: string;
  source: string;
}

export type ComplianceTestAction = 'block' | 'sanitize' | 'pass';

export interface ComplianceTestResult {
  blocked: boolean;
  action: ComplianceTestAction;
  hard_block_matches: ComplianceHardBlockMatch[];
  finance_advice_matches: string[];
  leader_mentions: string[];
  sanitized_text: string;
}

export const COMPLIANCE_CATEGORY_LABELS: Record<string, string> = {
  political_redline: '涉政红线',
  separatism_sovereignty: '分裂主权',
  cult_extremism: '邪教极端',
  terrorism_violence: '暴恐自杀',
  pornography_illegal: '色情违法',
  gambling_fraud: '赌博诈骗',
  drugs_contraband: '毒品违禁',
  profanity_abuse: '辱骂脏话',
  telecom_scam_gray: '电诈灰产',
  privacy_doxxing: '隐私网暴',
  illegal_medical_trafficking: '违禁医疗',
  hate_illegal_ads: '仇恨黑产',
  finance_advice: '财经合规',
  custom: '自定义',
};

export const COMPLIANCE_RULE_TYPE_OPTIONS: ReadonlyArray<{
  value: SensitiveWordRuleType;
  label: string;
}> = [
  { value: 'block', label: '硬拦截词' },
  { value: 'allow_context', label: '白名单例外' },
  { value: 'finance_advice', label: '财经荐股词' },
];

export const COMPLIANCE_RULE_TYPE_LABELS: Record<SensitiveWordRuleType, string> = {
  block: '硬拦截词',
  allow_context: '白名单例外',
  finance_advice: '财经荐股词',
};

export function resolveComplianceCategoryLabel(category: string): string {
  return COMPLIANCE_CATEGORY_LABELS[category] ?? category;
}

export function resolveRuleSourceLabel(source: string): string {
  if (source === 'builtin') return '内置';
  if (source === 'dynamic') return '动态';
  return source;
}

export async function fetchComplianceLexiconSummary(): Promise<ComplianceLexiconSummary> {
  return requestApi<ComplianceLexiconSummary>('/api/v1/admin/compliance/lexicon/summary');
}

export async function fetchComplianceRules(
  query: ComplianceRuleListQuery = {},
): Promise<ComplianceRuleListResponse> {
  const params = new URLSearchParams();
  if (query.rule_type) params.set('rule_type', query.rule_type);
  if (query.category?.trim()) params.set('category', query.category.trim());
  if (query.q?.trim()) params.set('q', query.q.trim());
  if (typeof query.enabled === 'boolean') params.set('enabled', String(query.enabled));
  const qs = params.toString();
  return requestApi<ComplianceRuleListResponse>(
    qs ? `/api/v1/admin/compliance/rules?${qs}` : '/api/v1/admin/compliance/rules',
  );
}

export async function createComplianceRule(
  payload: CreateComplianceRuleRequest,
): Promise<SensitiveWordRule> {
  return requestApi<SensitiveWordRule>('/api/v1/admin/compliance/rules', {
    method: 'POST',
    body: JSON.stringify(payload),
  });
}

export async function updateComplianceRule(
  ruleId: string,
  payload: UpdateComplianceRuleRequest,
): Promise<SensitiveWordRule> {
  return requestApi<SensitiveWordRule>(
    `/api/v1/admin/compliance/rules/${encodeURIComponent(ruleId)}`,
    {
      method: 'PATCH',
      body: JSON.stringify(payload),
    },
  );
}

export async function deleteComplianceRule(ruleId: string): Promise<void> {
  await requestVoid(`/api/v1/admin/compliance/rules/${encodeURIComponent(ruleId)}`, {
    method: 'DELETE',
  });
}

export async function testComplianceText(text: string): Promise<ComplianceTestResult> {
  return requestApi<ComplianceTestResult>('/api/v1/admin/compliance/test', {
    method: 'POST',
    body: JSON.stringify({ text }),
  });
}
