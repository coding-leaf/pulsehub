# Full-Stack Product Copy & Tone Audit (`api-java` + `web`)

> **Scope**: All non-AI-rendering user-facing surfaces across `apps/api-java/**` (emails, webhooks, Markdown export, personal RSS, exception/validation messages) and `apps/web/src/**` (App shell, Plaza, Radars, Radar Workspace, Notifications, Login, Account, Event Detail non-citation copy, QA panel chrome, Admin console, API error mapping, format utils).
> **Auditor**: `audit-fullstack-copy` (Read-Only)
> **Related Specs Inspected**:
> - `.trellis/spec/backend/index.md`
> - `.trellis/spec/backend/error-handling.md`
> - `.trellis/spec/frontend/index.md`
> - `.trellis/spec/frontend/design-system.md`
> - `.trellis/spec/guides/index.md`

---

## Executive Summary

| Category | P0 Severe | P1 Awkward / Jargon | P2 Polish |
| :--- | :---: | :---: | :---: |
| `apps/api-java/**` (Emails, Exports, RSS, API Errors) | 4 | 5 | 2 |
| `apps/web/src/**` (Global UI Copy, Error Handling, Tone) | 4 | 8 | 4 |
| **Total** | **8** | **13** | **6** |

**Banned Legacy Words Verification (`真相脉冲` / `辟谣` / `打假` / `反转` / `口径分歧` / `盲区预警`)**:
- **PASS — Zero leakage** in `apps/web/**`, `apps/api-java/**`, emails, webhooks, RSS, and Markdown exports.
- Only 3 repo matches exist, all inside internal compliance prohibition prompts/specs (`contracts/openapi-skeleton.yaml:8`, `apps/worker-py/src/pulsehub_worker/ai/safety.py:49`, `apps/worker-py/src/pulsehub_worker/ai/summarizer.py:42`).

**Top 4 Systemic Themes**:
1. **Raw English & internal Java/HTTP errors leak directly to Chinese users**: 14/15 `ErrorCode` defaults, nearly all `PulseHubException` messages, Bean Validation `field: message` output, and `SmtpMailSender` / `DevLogMailSender` / `WebhookClient` test results are raw English — and `formatApiErrorMessage` passes 400/404/500/502 through verbatim (while `PlazaView` and `EventDetailView` don't even call `formatApiErrorMessage`).
2. **Internal compliance & NLP jargon permeates public pages**: Phrases like `安全门控`, `已审校语料`, `已过审信源`, `系统已按安全策略拒绝生成回答`, `cite_id`, `库内有据` appear across Plaza, Event Detail, Radar Workspace, QA Panel, Notifications, and Personal RSS.
3. **Export / RSS / Email / Webhook outputs leak raw `[A1-S1]` IDs, raw enum keys, and UTC ISO timestamps**: `MarkdownBriefRenderer`, `PersonalRssService`, and `RadarMatchDeliveryService` output raw `summaryLead` (which may contain `[A1-S1]`), unlinked `[citeId]` brackets, raw `channelKey` (`ai_tech`), raw `summaryStatus` (`ready`), and UTC timestamps.
4. **Cross-page brand & UX terminology drift**: Plan names (`公测版` vs `Beta 免费版`), RSS reset button (`重置链接` vs `重置 RSS Token`), home naming (`广场` / `探索广场` / `公共事件广场` / `首页`), and dev jargon (`吊销列表`, `派发任务`, `轮询`, `UTC`, `灵敏度 0.62`).

---

## 1. P0 Severe Findings (Must Fix)

### P0-1. Channel test API leaks raw English & internal Java class name (`DevLogMailSender`) into UI toasts
- **Locations**:
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/DevLogMailSender.java:22`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/SmtpMailSender.java:86,89`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/WebhookClient.java:55,57,60,64`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/NotificationChannelService.java:181-195,215`
  - `apps/web/src/views/NotificationsView.vue:294-296`
- **Verbatim Quote**:
  - `DevLogMailSender.java:22`: `"delivered via DevLogMailSender (SMTP not configured)"`
  - `SmtpMailSender.java:86,89`: `"delivered via SMTP"`, `"smtp delivery failed: " + ex.getMessage()`
  - `WebhookClient.java:55,57,60,64`: `"webhook responded with HTTP " + response.statusCode()`, `"webhook delivered"`, `"webhook delivery interrupted"`, `"webhook delivery failed: " + ex.getMessage()`
  - `NotificationsView.vue:294-296`: `showFeedback('success', result.message || '测试消息已发送，请查收')`
- **Why P0**: Clicking "发送测试" displays raw English developer strings and internal Java class names directly in the Chinese UI toast banner (while `in_app` at `NotificationChannelService.java:168` returns Chinese `"站内消息中心通道正常"` — jarring language split).
- **Suggested Replacement**:
  - `DevLogMailSender`: `"测试邮件已模拟发送（当前环境未配置邮件服务）"`
  - `SmtpMailSender`: `"测试邮件已发送，请查收邮箱"` / `"邮件发送失败，请检查邮箱地址或稍后重试"` (keep raw `ex.getMessage()` in `log.warn` only)
  - `WebhookClient`: `"测试消息已发送，请在群聊中查收"` / `"推送失败（对方返回异常状态 " + response.statusCode() + "），请检查机器人地址"` / `"推送连接失败，请确认机器人地址有效并稍后重试"`

### P0-2. Raw English API errors & Java camelCase Bean Validation fields leak directly to Chinese users
- **Locations**:
  - `apps/api-java/src/main/java/com/pulsehub/api/common/ErrorCode.java:10-22`
  - `apps/api-java/src/main/java/com/pulsehub/api/common/GlobalExceptionHandler.java:32-34,44,51`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/AuthService.java:119,123,145,166,198,213,216,228,263,267,270,314,319,347,363`
  - `apps/api-java/src/main/java/com/pulsehub/api/security/AuthOtpService.java:59,68,79,102,116,122`
  - `apps/api-java/src/main/java/com/pulsehub/api/security/TurnstileVerifier.java:77,101,107,113,116`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/NotificationChannelService.java:78,112,124,153,155,165,222`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/WebhookUrlValidator.java:40,43,50,54,57,62,66,79,83,95,101,110,113`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/QaService.java:62,72,84,90,102,105,109`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/RadarService.java:66,99,149,170` & `RadarWorkspaceService.java:171,367,482`
  - `apps/api-java/src/main/java/com/pulsehub/api/quota/QuotaService.java:48,72` & `SlidingWindowRateLimiter.java:62`
  - `apps/api-java/src/main/java/com/pulsehub/api/api/dto/RegisterRequest.java:13`, `ResetPasswordRequest.java:11`, `EventQuery.java:29,35,38,41`, `NotificationQuery.java:19,22`
  - `apps/web/src/services/api.ts:175-179`
- **Verbatim Quote**:
  - `GlobalExceptionHandler.java:33`: `err.getField() + ": " + err.getDefaultMessage()` → e.g. `"emailCode: must be a 6-digit code"`, `"newPassword: size must be between 8 and 72"`
  - `ErrorCode.java:10-22`: `"invalid request"`, `"no passed events available for analysis"`, `"blocked by safety policy"`, `"event not found or unavailable"`, `"daily ai budget limit reached"` (only line 23 `AI_TIMEOUT` is Chinese!)
  - `WebhookUrlValidator.java:54,79,95`: `"webhook URL must use https://"`, `"webhook host '...' is not in official allowlist for feishu"`, `"webhook host resolves to private or loopback IP"`
  - `AuthService.java:119,267,314`: `"email already registered"`, `"current password is incorrect"`, `"display_name must be between 1 and 40 characters"`
  - `services/api.ts:175-179`: falls through to `return raw;` for all 400 / 404 / 500 / 502 responses.
- **Why P0**: Only `LoginView` and `AccountView` password change wrote ad-hoc English substring matchers (`mapAuthError`, `mapChangePasswordError`). Every other form/action (`AccountView` profile/RSS, `NotificationsView` channels, `RadarsView`, `QaAskPanel`, `EventDetailView`) renders raw English developer errors on 400/404/500.
- **Suggested Replacement**:
  - Localize `ErrorCode` defaults and user-facing `PulseHubException` messages in `api-java` to clean Chinese (e.g., `"该邮箱已被注册"`, `"当前密码不正确"`, `"昵称长度需在 1–40 个字符之间"`, `"仅支持 https:// 开头的官方机器人地址"`, `"问题长度需在 2–300 字之间"`, `"未找到该雷达规则"`, `"该事件暂不可查看"`).
  - In `GlobalExceptionHandler.handleValidationException`, map common field names or return concise Chinese (`"请求参数格式有误，请检查后重试"`) instead of dumping raw Java field names + Hibernate English strings.
  - In `services/api.ts` (`formatApiErrorMessage`), add safety fallback: if `raw` looks like pure ASCII/English developer text or `Failed to fetch` / `HTTP xxx`, map by `err.code` or return `fallback` instead of leaking English.

### P0-3. Views bypassing `formatApiErrorMessage` leak raw HTTP status codes & network errors
- **Locations**:
  - `apps/web/src/services/events.ts:52`
  - `apps/web/src/views/EventDetailView.vue:246,284,337`
  - `apps/web/src/views/PlazaView.vue:160`
  - `apps/web/src/components/QaAskPanel.vue:176`
- **Verbatim Quote**:
  - `services/events.ts:52`: ``throw new ApiError(`导出失败 (HTTP ${response.status})`, response.status);``
  - `EventDetailView.vue:246`: `errorMessage.value = err instanceof Error ? err.message : '加载事件详情失败';`
  - `EventDetailView.vue:284`: `actionError.value = err instanceof Error ? err.message : '派发多源综述任务失败';`
  - `EventDetailView.vue:337`: `actionError.value = err instanceof Error ? err.message : '导出 Markdown 简报失败';`
  - `PlazaView.vue:160`: `errorMessage.value = err instanceof Error ? err.message : '加载事件列表失败';`
  - `QaAskPanel.vue:176`: `text: err instanceof Error && err.message ? err.message : 'AI 追问请求失败，请稍后重试。'`
- **Why P0**: Unauthenticated or quota-exceeded export displays `"导出失败 (HTTP 403)"` or `"导出失败 (HTTP 429)"`; offline/network failures display raw browser `"Failed to fetch"`.
- **Suggested Replacement**:
  - In `downloadEventMarkdown`, parse JSON error envelope when `content-type` is `application/json` (to preserve `code` like `40302` quota exceeded or `42901` rate limit), and throw clean `ApiError`.
  - Route all 5 catch blocks through `formatApiErrorMessage(err, fallback)` (and in `formatApiErrorMessage`, map `TypeError("Failed to fetch")` → `'网络连接异常，请检查网络后重试'`).

### P0-4. `MarkdownBriefRenderer` leaks raw unlinked `[A1-S1]` IDs, raw internal enums, and UTC ISO timestamps
- **Locations**:
  - `apps/api-java/src/main/java/com/pulsehub/api/service/MarkdownBriefRenderer.java:19,25-26,34,40,42,66-68,82-84,96,99-101,113-116`
- **Verbatim Quote**:
  - Line 25–26: ``- **频道**：`ai_tech` `` / ``- **综述状态**：`ready` ``
  - Line 34 & 96: `ISO_UTC.format(...)` → `2026-12-10T08:00:00Z`
  - Line 42: ``_多源综述尚未就绪（当前状态：`pending`）。_``
  - Line 40, 67, 83, 100: raw `summaryLead()` + unlinked `[A1-S1]` appended to metrics, mosaic, and timeline; citations section (line 113) uses `### [A1-S1] ...` without anchor/footnote binding.
- **Why P0**: Exported `.md` files are meant for readers to share or archive in Notion/Obsidian/GitHub. Raw `ai_tech`, `ready`, `2026-12-10T08:00:00Z`, and dead `[A1-S1]` brackets look like a raw database dump.
- **Suggested Replacement**:
  - Map `channelKey` to Chinese display name (e.g., `ai_tech` → `AI 与科技`) and `summaryStatus` to human text (or omit status line when `ready`).
  - Format timestamps in Asia/Shanghai (`YYYY-MM-DD HH:mm (UTC+8)`).
  - Resolve `[A1-S1]` in `summaryLead`, metrics, mosaic, and timeline into clickable Markdown links `[[1]](url)` or Markdown footnotes `[^A1-S1]` pointing to the citation URL/entry.

### P0-5. Personal RSS & Radar Email/Webhook pushes leak raw `[A1-S1]` tags and internal compliance jargon
- **Locations**:
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/PersonalRssService.java:96,112-115,121`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/RadarMatchDeliveryService.java:331-333`
- **Verbatim Quote**:
  - `PersonalRssService.java:96`: `"PulseHub 脉络智汇个人主题雷达精选事件（仅包含安全审核通过的多源客观综述）"`
  - `PersonalRssService.java:113`: `event.summaryLead()` directly concatenated into `<description>`
  - `RadarMatchDeliveryService.java:332`: `sb.append("导语：").append(event.summaryLead()).append("\n");`
- **Why P0**: Neither RSS `<description>` nor plain-text emails/Feishu/DingTalk/WeCom webhook messages contain a citation list. Any `[A1-S1]` inline marker inside `summary_lead` becomes unreadable noise in RSS readers and chat bots. Also RSS `<description>` exposes internal compliance wording `"仅包含安全审核通过的"`.
- **Suggested Replacement**:
  - Strip inline `[A\d+-S\d+]` citation markers cleanly when formatting plain-text RSS descriptions and email/webhook bodies.
  - Line 96: `"PulseHub 脉络智汇个人主题雷达精选事件与多源客观综述"`

### P0-6. Robotic refusal & heavy `安全门控` / `语料` jargon inside `QaAskPanel.vue`
- **Locations**:
  - `apps/web/src/components/QaAskPanel.vue:25-26,57-63,114,167,214,228,306,332,341,343`
- **Verbatim Quote**:
  - Line 332: `"当前问题超出客观信息检索范围或触及内容合规限制，系统已按安全策略拒绝生成回答。"`
  - Line 341 & 343: `"站内已审核语料依据不足"` / `"当前已收录并通过安全门控的报道中暂无足够证据直接回答该问题，请尝试调整关键词或扩大检索范围。"`
  - Line 57–63: `'当前事件语料'` / `'当前雷达命中语料'` / `'当前频道已审校语料'` / `'全站已审校语料'`
  - Line 25, 114: `'库内有据 AI 追问'`
  - Line 167: `'当前追问对象尚未通过安全审核或暂不可用。'`
  - Line 214, 228, 306: `'仅检索站内已过审信源 · 每条结论附带原文出处核验'`, `'登录后即可围绕站内已审核信源发起有据 AI 追问并查看溯源引文。'`, `'正在检索站内已审核信源并整理溯源回答…'`
- **Why P0**: Concentrates almost every anti-pattern in one high-visibility interactive panel: bureaucratic refusal ("系统已按安全策略拒绝生成回答"), NLP jargon (`语料`, `已审校语料`), internal pipeline jargon (`安全门控`, `已过审`, `库内有据`), repeated 7+ times.
- **Suggested Replacement**:
  - Default title: `'AI 脉络追问'`
  - Scope badges: `'当前事件'` / `'当前雷达'` / `'当前频道'` / `'全站收录'`
  - Subtitle (line 214): `'基于站内多源报道回答，每条结论均附原文出处'`
  - Unauth prompt (line 228): `'登录后即可向 AI 追问事件细节，每条回答均附原文出处。'`
  - Loading (line 306): `'正在查阅相关报道并整理回答…'`
  - Not-found (line 167): `'该内容暂不可用，请换一个话题试试。'`
  - Refused (line 332): `'该问题暂不在本平台客观资讯回答范围内（不支持投资建议或主观预测），请换个事实性问题试试。'`
  - Insufficient evidence (lines 341, 343): `'暂未找到足够的相关报道'` / `'目前收录的公开报道中暂无直接依据回答该问题，建议换个问法或扩大范围再试。'`

### P0-7. Internal `安全门控` & raw field name `cite_id` exposed across public views & `format.ts`
- **Locations**:
  - `apps/web/src/utils/format.ts:41,47`
  - `apps/web/src/views/EventDetailView.vue:428`
  - `apps/web/src/views/RadarWorkspaceView.vue:549,589,655,728,730`
  - `apps/web/src/views/PlazaView.vue:57,412,417,551,552`
  - `apps/web/src/views/NotificationsView.vue:668`
- **Verbatim Quote**:
  - `utils/format.ts:41`: `'该事件已通过安全门控，进入详情页可按需生成多源客观综述。'`
  - `utils/format.ts:47`: `'正在汇聚多源原文并校验逐句 cite_id 溯源索引，请稍候...'`
  - `EventDetailView.vue:428`: `'该事件可能尚未通过安全门控或已被归档，请返回探索广场浏览其他脉络。'`
  - `RadarWorkspaceView.vue:728,730`: `'暂未命中新的过审事件'` / `'新事件形成多源综述并通过安全门控后，匹配结果会按时间倒序呈现于此。'`
  - `RadarWorkspaceView.vue:549,589,655`: `'综合近期已过审命中事件...'` / `'正在综合该专题近期过审报道...'` / `'基于当前已命中过审事件...'`
  - `PlazaView.vue:57,412,417,551,552`: `'全部合规频道'`, `'库内 AI 追问'`, `'作用范围：全站已审校语料'`, `'库内有据 AI 追问'`, `'提问近期热点动态，系统仅检索站内已过审报道并附原文溯源…'`
  - `NotificationsView.vue:668`: `'聚合命中你个人雷达且已通过安全审核的事件动态，可导入任意 RSS 阅读器使用。'`
- **Why P0**: End users should never see internal safety-gate mechanics (`安全门控`, `过审`, `已审校语料`, `合规频道`) or schema keys (`cite_id`) on public reading pages.
- **Suggested Replacement**:
  - `format.ts:41`: `'尚未生成多源综述，点击上方按钮即可即时整理。'`
  - `format.ts:47`: `'正在汇总多方报道并核对原文出处，请稍候…'`
  - `EventDetailView.vue:428`: `'该事件可能已下线或暂未收录，请返回广场浏览其他热点。'`
  - `RadarWorkspaceView.vue:728,730`: `'暂未匹配到新进展'` / `'后续出现相关热点报道时，会按时间倒序自动汇总到这里。'`
  - `RadarWorkspaceView.vue:549,589,655`: `'汇总近期相关进展，提炼事件演变脉络并附原文出处'` / `'正在汇总近期相关报道并核对原文出处…'` / `'尚未生成该雷达的阶段脉络综述，点击右侧按钮即可基于近期进展一键提炼。'`
  - `PlazaView.vue:57,412,417,551,552`: `'全部频道'`, `'AI 追问'`, `'范围：全站报道'` / `'范围：{{ selectedChannelLabel }}频道'`, `'AI 脉络追问'`, `'提问近期热点动态，基于站内多源报道作答并附原文出处…'`
  - `NotificationsView.vue:668`: `'自动汇总你关注的雷达新进展，可导入任意 RSS 阅读器订阅。'`

### P0-8. Cross-cutting: Raw `summary_lead` / `latest_digest_summary` rendered unstripped on feed/inbox cards
- **Locations**:
  - `apps/web/src/views/PlazaView.vue:722,826`
  - `apps/web/src/views/NotificationsView.vue:598`
  - `apps/web/src/views/RadarsView.vue:457`
  - `apps/web/src/views/RadarWorkspaceView.vue:770`
- **Verbatim Quote**: `{{ featuredItem.summary_lead }}`, `{{ item.summary_lead }}`, `{{ item.event_summary_lead }}`, `{{ radar.latest_digest_summary }}`
- **Why P0**: Coordinate with `audit-web-citations` — card previews have no citation rail, so if AI text contains inline `[A1-S1]` tokens, raw bracket IDs leak onto the homepage, radar list, and notification inbox.
- **Suggested Replacement**: Pass card preview summaries through a shared `stripCiteIds(text)` helper (while Event Detail / Digest / QA full views render interactive citation chips/links).

---

## 2. P1 Awkward / Jargon / Inconsistency Findings

### P1-1. `AccountView.vue` leaks developer jargon (`RSS Token`, `UTC`, `吊销列表`, `Webhook 回调投递`, `受控接口`)
- **Locations**:
  - `apps/web/src/views/AccountView.vue:21,23,316,321,355,502,590,708,797,804,808`
- **Verbatim Quote**:
  - Line 21: `'自动化外部 Webhook 回调投递'`
  - Line 23: `'个人账户每日受控接口调用'`
  - Line 316 / 321 / 797 / 808: `'个人 RSS Token 已重置，旧订阅链接已立即失效'`, `'重置 RSS Token'`, `'重置后将生成新的专属订阅 Token'`
  - Line 355: `'ACCOUNT & QUOTA CENTER'` (English kicker inconsistent with all other views)
  - Line 502: `'统计日期 {{ quotaDayLabel }}（UTC）· 每日 UTC 00:00 自动重置'`
  - Line 590: `'修改密码后系统会立即吊销其他设备的旧登录凭证，并为当前设备颁发新会话。'`
  - Line 708: `'退出后当前令牌将立即加入服务端吊销列表；如怀疑账号异常，可一键下线所有设备。'`
- **Suggested Replacement**:
  - Line 21: `'外部消息推送'` / `'飞书、钉钉、企微与邮件自动提醒'`
  - Line 23: `'每日访问额度'` / `'账户每日数据访问与操作次数'`
  - Line 316 / 797 / 808: `'个人 RSS 订阅链接已重置，旧链接已立即失效'` / `'重置订阅链接'` / `'重置后将生成新的专属订阅链接，旧地址会立即失效，需要在阅读器中更新。'`
  - Line 355: remove English kicker or replace with `'个人中心'`
  - Line 502: `'统计周期 {{ quotaDayLabel }} · 每日北京时间 08:00 自动重置'`
  - Line 590: `'修改密码后，其他已登录设备将自动退出，当前设备保持在线。'`
  - Line 708: `'退出后当前设备将立即失效；如怀疑账号异常，可一键下线全部设备。'`

### P1-2. `EventDetailView.vue` & `format.ts` expose backend ops jargon (`确认后台服务运行`, `轮询`, `派发任务`)
- **Locations**:
  - `apps/web/src/views/EventDetailView.vue:167,191,284`
  - `apps/web/src/utils/format.ts:59`
- **Verbatim Quote**:
  - `EventDetailView.vue:167`: `'综述任务等待超时，请确认后台服务运行后重试。'`
  - `EventDetailView.vue:191`: `'轮询综述状态超时，请稍后刷新重试。'`
  - `EventDetailView.vue:284`: `'派发多源综述任务失败'`
  - `utils/format.ts:59`: `'本次多源综述未成功完成，可点击重试重新派发生成任务。'`
- **Suggested Replacement**:
  - Line 167: `'摘要生成响应较慢，请稍后刷新或重试。'`
  - Line 191: `'获取最新摘要超时，请稍后刷新页面。'`
  - Line 284: `'提交摘要生成请求失败，请稍后重试'`
  - `format.ts:59`: `'本次摘要未能生成，请点击重试。'`

### P1-3. `RadarWorkspaceView.vue` exposes internal cache/force terminology
- **Locations**:
  - `apps/web/src/views/RadarWorkspaceView.vue:558,569`
- **Verbatim Quote**:
  - Line 558: `'已复用最新缓存'`
  - Line 569: `'强制重新生成'`
- **Suggested Replacement**:
  - Line 558: `'已是最新'`
  - Line 569: `'重新生成'`

### P1-4. `RadarsView.vue` (and duplicated drawer in `RadarWorkspaceView.vue`) exposes confusing cosine threshold & NLP jargon
- **Locations**:
  - `apps/web/src/views/RadarsView.vue:57-61,559,623,634,763,782`
  - `apps/web/src/views/RadarWorkspaceView.vue:60-64` (and drawer form)
- **Verbatim Quote**:
  - `RadarsView.vue:58-60,559,763`: `灵敏度：均衡 (0.62)` / `精准 (0.74)` — mathematically counter-intuitive: higher threshold `0.74` means *stricter* (fewer matches), not *more sensitive*!
  - `RadarsView.vue:623,634`: `'自然语言关注描述'` / `'用一句话描述你希望追踪的事件方向，支持跨语言语义匹配'`
- **Suggested Replacement**:
  - Label: `'匹配精准度'` (instead of `'匹配灵敏度'`), display `'宽松'` / `'均衡'` / `'精准'` on cards (keep numeric threshold inside tooltip or secondary hint: `'阈值 0.62，数值越高越严格'`).
  - Line 623 / 634: `'关注方向'` / `'用一句话描述你想追踪的话题，系统会自动关联中英文相关报道'`

### P1-5. `App.vue` footer disclaimer reads like an internal policy directive & leaks `unreachable`
- **Locations**:
  - `apps/web/src/App.vue:69,72,499`
  - `apps/web/src/stores/health.ts:21`
- **Verbatim Quote**:
  - `App.vue:499`: `'PulseHub 脉络智汇 · 客观热点摘要与主题追踪，不做真伪裁定，严禁任何证券投顾与个股推荐。'`
  - `App.vue:69,72`: `` `后端服务在线 (${healthStore.payload?.version ?? 'v0.3'}) · 点击刷新` `` / `` `后端服务离线 (${healthStore.errorMessage ?? 'unreachable'}) · 点击重试` ``
  - `stores/health.ts:21`: `errorMessage.value = err instanceof Error ? err.message : 'unavailable';`
- **Suggested Replacement**:
  - `App.vue:499`: `'PulseHub 脉络智汇 · 客观多源热点摘要与主题追踪，内容基于公开报道整理，仅供参考，不构成任何投资建议。'`
  - `App.vue:69,72`: `'服务运行正常 · 点击刷新'` / `'服务暂时离线 · 点击重试'` (keep raw error in console/admin).

### P1-6. `KeyMetricsGrid.vue` empty state uses NLP jargon
- **Location**: `apps/web/src/components/event/KeyMetricsGrid.vue:42`
- **Verbatim Quote**: `'暂未提取到结构化量化指标。'`
- **Suggested Replacement**: `'本事件暂无披露关键数据。'`

### P1-7. `NotificationsView.vue` HTTPS validation sounds bureaucratic
- **Location**: `apps/web/src/views/NotificationsView.vue:337`
- **Verbatim Quote**: `'出于安全合规要求，仅支持 https:// 加密地址'`
- **Suggested Replacement**: `'仅支持 https:// 开头的安全链接'`

### P1-8. Cross-page terminology inconsistencies (Plan tier, Home name, RSS button, Tracking loading)
- **Locations & Verbatim Quotes**:
  1. **Plan tier**: `App.vue:51` (`'专业版'` / `'公测版'`) vs `AccountView.vue:65` (`'Pro 专业版'` / `'Beta 免费版'`) → unify to `'专业版'` / `'公测免费版'` (or `'公测版'`).
  2. **Home / Plaza name**: `App.vue:26` (`'广场'`), `EventDetailView.vue:434,459` (`'返回探索广场'`), `EventDetailView.vue:476` (`'返回首页'`), `ViewPlaceholder.vue:45` (`'返回探索广场'`), `LoginView.vue:817` (`'先逛逛公共事件广场'`) → unify to `'热点广场'` (short nav label `'广场'`).
  3. **RSS reset CTA**: `NotificationsView.vue:715` (`'重置链接'`) vs `AccountView.vue:797` (`'重置 RSS Token'`) → unify to `'重置订阅链接'`.
  4. **Tracking spinner text**: `PlazaView.vue:773` (`'加入中…'`) vs `PlazaView.vue:876` (`'追踪中…'`) vs `EventDetailView.vue:515` (`'加入追踪中...'`) → unify to `'加入中…'`.

### P1-9. Email, Webhook, RSS & Markdown Export copy lacks warm editorial polish
- **Locations**:
  - `apps/api-java/src/main/java/com/pulsehub/api/service/AuthService.java:129-135`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/RadarMatchDeliveryService.java:231,322-337`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/NotificationChannelService.java:177,184`
  - `apps/api-java/src/main/java/com/pulsehub/api/notification/PersonalRssService.java:114,121`
  - `apps/api-java/src/main/java/com/pulsehub/api/service/MarkdownBriefRenderer.java:51`
- **Verbatim Quotes & Replacements**:
  - **OTP Email (`AuthService.java:129-135`)**:
    - Current: `"[PulseHub] 注册邮箱验证码"` / `"您好，\n\n您的 PulseHub 验证码为：123456\n有效期 10 分钟，请勿向他人泄露。\n\n如非本人操作，请忽略此邮件。"`
    - Suggested: Subject `"【PulseHub 脉络智汇】注册验证码"` / `"【PulseHub 脉络智汇】重置密码验证码"`; Body clearly states the action (`"你正在注册 PulseHub 脉络智汇账号，本次邮箱验证码为：..."` / `"你正在重置 PulseHub 脉络智汇登录密码，本次验证码为：..."`).
  - **Radar Alert Email/Webhook (`RadarMatchDeliveryService.java:231,328-337`)**:
    - Current: Subject `"[PulseHub 雷达命中] " + event.title()`, Body `"【PulseHub 主题雷达命中】\n雷达：...\n事件：...\n导语：...\n匹配词：语义匹配（匹配度 85%）\n详情：..."`
    - Suggested: Subject `"【PulseHub 追踪进展】" + radar.name() + "：" + event.title()`, Body `"【PulseHub 脉络智汇 · 追踪进展】\n关注雷达：{radar}\n最新事件：{title}\n摘要：{cleanSummaryLead}\n关联线索：{terms}（相关度 85%）\n查看完整脉络：{eventUrl}"`
  - **Channel Test Message (`NotificationChannelService.java:177,184`)**:
    - Current: Subject `"[PulseHub] 主题雷达邮件通道测试"`, Body `"【PulseHub 脉络智汇】这是一条渠道连通性测试消息。\n控制台：" + url`
    - Suggested: Subject `"【PulseHub 脉络智汇】推送渠道测试邮件"`, Body `"【PulseHub 脉络智汇】推送渠道已连接成功！后续你关注的主题雷达有新进展时，提醒将发送到此处。\n前往 PulseHub：" + url`
  - **RSS Fallback & Category (`PersonalRssService.java:114,121`)**:
    - Current: `"多源客观脉冲事件综述已就绪。"` and raw `<category>ai_tech</category>`
    - Suggested: `"点击查看该事件的多源报道与时间线进展。"` and map `channelKey` to localized Chinese channel name.
  - **Markdown Export Footer (`MarkdownBriefRenderer.java:51`)**:
    - Current: `"_PulseHub 客观多源脉冲简报 · 仅汇总公开事实与原始引文，不构成任何证券投资建议或个股推荐。_"`
    - Suggested: `"_由 PulseHub 脉络智汇生成 · 基于公开多源报道整理并附原文出处，仅供参考，不构成投资建议。_"`

---

## 3. P2 Polish Findings

1. **`NotificationsView.vue:44,50,56,324,849`** — `Webhook` terminology: For non-technical users, label as `飞书机器人地址（Webhook）` / `群机器人推送地址（Webhook）` rather than bare `Webhook 地址`.
2. **`EventDetailView.vue:529` & `AccountView.vue:22`** — `导出 Markdown` / `Markdown 专题简报下载导出`: Consider `导出简报 (.md)` for broader reader familiarity while still signaling Markdown format.
3. **`AdminAiBillingPanel.vue:27`** — `{ operation: 'ai_qa', label: '库内 AI 追问' }`: Align label with the updated public feature name (`AI 脉络追问`) so admin metrics match product naming. (Note: other ops terms in `/admin` like `熔断`, `DLQ`, `Stage-1`, `Token` are intentionally scoped to `/admin` per `.trellis/spec/frontend/index.md`.)
4. **`AdminView.vue:404`** — `` `全量抓取指令已受理（指令 ID：${res.command_id}），后台 Worker 将按队列顺序执行` ``: Minor English mix (`Worker` → `后台采集服务`).
5. **`RadarMatchDeliveryService.java:144,212,220`** — Internal `DeliveryLogDocument.errorMessage` writes raw English (`"radar_matches quota exceeded"`, `"webhook_pushes quota exceeded"`, `"missing encrypted target"`). Not currently displayed in `NotificationsView`, but worth localizing if delivery failure details are later exposed to users.
6. **`LoginView.vue:635`** — `'本地演示验证码（未配置 SMTP 时仅开发环境显示）'`: Dev-only banner, acceptable as-is; optionally soften `未配置 SMTP` to `本地演示模式自动生成，无需查收邮件`.

---

## 4. Recommended Spec & Task Curation Notes

- **Relevant existing specs**:
  - `.trellis/spec/backend/error-handling.md` (currently a blank template — ideal place to codify the rule: *all user-facing `ErrorCode` / `PulseHubException` / `ChannelTestResponse` messages must be crisp Chinese; keep technical details in server logs*).
  - `.trellis/spec/frontend/design-system.md` & `.trellis/spec/frontend/quality-guidelines.md` (add a concise **Editorial Product Copy & Tone Checklist**: banned legacy words, no internal `安全门控`/`语料`/`cite_id`/`Token`/`UTC` leakage on public pages, always use `formatApiErrorMessage`).
- **Cross-agent coordination**:
  - Coordinate **P0-4, P0-5, P0-8** with `audit-web-citations` and `audit-ai-prompts` on a single canonical inline-citation strip/render rule across `worker-py`, `api-java` (`MarkdownBriefRenderer`, `PersonalRssService`, `RadarMatchDeliveryService`), and `web` (feed/inbox cards vs detail views).
