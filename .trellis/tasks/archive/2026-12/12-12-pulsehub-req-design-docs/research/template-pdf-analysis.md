# Research: Template Thesis PDF Analysis (Requirements & System Design Blueprint + Typography Spec)

- **Query**: Analyze the reference undergraduate thesis template PDF (`(模板)121052021014+洪雅婷+软件工程+倪友聪+针灸馆管理信息系统的设计与实现-正文.pdf`) using PyMuPDF (`fitz`) and visual inspection to extract exact document structure, Chapter 2 (需求分析) blueprint, Chapter 3 (系统设计) blueprint, print typography/formatting spec, and front-matter conventions for producing standalone PulseHub Requirements and System Design Word documents.
- **Scope**: `d:\code\Workspace\pulsehub\docs\(模板)121052021014+洪雅婷+软件工程+倪友聪+针灸馆管理信息系统的设计与实现-正文.pdf` (55 PDF pages; 福建师范大学 计算机与网络空间安全学院 2025 届本科毕业设计, created by `WPS 文字`).
- **Date**: 2026-12-12
- **Visual Snapshots**: 19 representative pages rendered at 150 DPI under `C:\Users\15262\.gemini\antigravity\brain\b3317ea3-ad76-449e-b4ad-4ae2194da745\scratch\template_pages\` (see Files Found table).

---

## 1. Overall Document Structure & Full Table of Contents

- **Total length**: 55 PDF pages = **4 unnumbered front-matter pages** (PDF p1–p4) + **51 numbered body/back-matter pages** (PDF p5–p55, printed Arabic page numbers `1`–`51`).
- **Creator / Source**: `WPS 文字`, PDF 1.7, uniform **A4** portrait (`595.3 × 841.9 pt` = `210.01 × 297.0 mm`).
- **Global Visual Density**: 55 figures (`图2-1..2-19` = 19, `图3-1..3-20` = 20, `图4-1..4-15` = 15, plus 2 cover images on p1) and 28 tables (`表1-1` = 1, `表2-1..2-2` = 2, `表3-1..3-17` = 17, `表5-1..5-8` = 8).
- **Chapter Page-Break Behavior**: Chapters in this template do **NOT** force a new page before Heading 1 (`2 ACMIS需求分析` starts mid-page on PDF p7 at `y0=244.1pt`; `6 总结与展望` starts mid-page on PDF p52 at `y0=437.6pt`; `致谢` and `参考文献` share PDF p53). `3 ACMIS系统设计` and `5 ACMIS系统测试` happen to begin at the top of a page only because the preceding table/figure filled the prior page.

### Full Table of Contents (PDF Pages + Printed Body Pages)

| Level | Heading / Section Title | PDF Page | Printed Page | Figures / Tables |
| :--- | :--- | :---: | :---: | :--- |
| Front | 封面（2025 届本科毕业设计） | p01 | (无) | 校徽 + 校名题字 2 图 |
| Front | 中文摘要与关键词（无英文摘要于卷首） | p02 | (无) | — |
| Front | 目录 | p03–p04 | (无) | 3 级目录（51 项） |
| **L1** | **1 绪论** | **p05** | **1** | **0 图 / 1 表** |
| L2 | 1.1 课题背景 | p05 | 1 | — |
| L3 | 1.1.1 国内外研究进展 | p05 | 1 | — |
| L3 | 1.1.2 研究目的与意义 | p05 | 1 | — |
| L3 | 1.1.3 特定项目背景与针灸特色需求 | p06 | 2 | — |
| L2 | 1.2 系统概述 | p06 | 2 | — |
| L2 | 1.3 论文结构安排 | p06–p07 | 2–3 | 表1-1（跨页） |
| **L1** | **2 ACMIS 需求分析** | **p07** | **3** | **19 图 / 2 表** |
| L2 | 2.1 系统功能性需求 | p08 | 4 | 图2-1 |
| L3 | 2.1.1 系统管理子系统 | p08–p11 | 4–7 | 图2-2 至 图2-8 |
| L3 | 2.1.2 诊前管理子系统 | p11–p13 | 7–9 | 图2-9 至 图2-12 |
| L3 | 2.1.3 诊中管理子系统 | p13–p15 | 9–11 | 图2-13 至 图2-16 |
| L3 | 2.1.4 诊后管理子系统 | p15–p16 | 11–12 | 图2-17 至 图2-19 |
| L2 | 2.2 系统非功能性需求 | p16 | 12 | 表2-2 |
| **L1** | **3 ACMIS 系统设计** | **p17** | **13** | **20 图 / 17 表** |
| L2 | 3.1 系统设计概述 | p17 | 13 | — |
| L3 | 3.1.1 系统设计目标 | p17 | 13 | — |
| L3 | 3.1.2 系统技术路线 | p17 | 13 | — |
| L2 | 3.2 架构设计 | p17 | 13 | — |
| L3 | 3.2.1 逻辑视图 | p17–p19 | 13–15 | 图3-1 |
| L3 | 3.2.2 开发视图 | p19 | 15 | 图3-2、图3-3（并排） |
| L3 | 3.2.3 数据视图 | p19–p22 | 15–18 | 表3-1 至 表3-10 |
| L3 | 3.2.4 物理视图 | p22 | 18 | 图3-4 |
| L2 | 3.3 Foundation 层详细设计 | p23 | 19 | 表3-11 |
| L2 | 3.4 Domain 层详细设计 | p23 | 19 | — |
| L3 | 3.4.1 系统管理子系统 | p23–p27 | 19–23 | 图3-5 至 图3-10 |
| L3 | 3.4.2 诊前管理子系统 | p28–p29 | 24–25 | 图3-11 至 图3-13 |
| L3 | 3.4.3 诊中管理子系统 | p30–p31 | 26–27 | 图3-14 至 图3-16 |
| L3 | 3.4.4 诊后管理子系统 | p31–p33 | 27–29 | 图3-17 至 图3-18 |
| L2 | 3.5 API 层详细设计 | p33–p34 | 29–30 | 表3-12（跨页） |
| L3 | 3.5.1 就诊人端 API | p34 | 30 | 表3-13（24 接口） |
| L3 | 3.5.2 医师端 API | p35–p36 | 31–32 | 表3-14（37 接口，跨页） |
| L3 | 3.5.3 技师端 API | p36–p37 | 32–33 | 表3-15（20 接口，跨页） |
| L3 | 3.5.4 护管端 API | p37–p39 | 33–35 | 表3-16（62 接口，跨3页） |
| L3 | 3.5.5 系统管理员端 API | p39–p40 | 35–36 | 表3-17（17 接口） |
| L2 | 3.6 用户界面层详细设计 | p40–p41 | 36–37 | 图3-19、图3-20 |
| **L1** | **4 ACMIS 功能实现** | **p42** | **38** | **15 图 / 0 表** |
| L2 | 4.1–4.4 各子系统核心功能实现 | p42–p48 | 38–44 | 图4-1 至 图4-15（界面截图） |
| **L1** | **5 ACMIS 系统测试** | **p49** | **45** | **0 图 / 8 表** |
| L2 | 5.1–5.4 各子系统功能/系统测试 | p49–p52 | 45–48 | 表5-1 至 表5-8（测试用例表） |
| **L1** | **6 总结与展望** | **p52** | **48** | **0 图 / 0 表** |
| L2 | 6.1 总结 / 6.2 展望 | p52–p53 | 48–49 | — |
| **L1** | **致谢** | **p53** | **49** | — |
| **L1** | **参考文献** | **p53–p54** | **49–50** | 参考文献条目（至少 `[1]`–`[24]`） |
| Back | 英文题目、作者、Abstract 与 Keywords（置于卷尾） | p55 | 51 | — |

---

## 2. Detailed Chapter 2 Blueprint (Requirements Document Template)

Chapter 2 spans **PDF p07–p16** (printed body pages **3–12**, ~9.5 pages total) and follows a **visual UML Use-Case-driven + Structured Summary Table** methodology (Enterprise Architect UML style).

### 2.1 Exact Heading Hierarchy & Prose Depth

| Level | Exact Number & Title | PDF Page | Approx. Length (Chinese chars / non-ws chars) | Structural Pattern & Role |
| :---: | :--- | :---: | :---: | :--- |
| L1 | `2 ACMIS需求分析` | p07 | 808 / 891 (incl. 表2-1) | 4 short intro paragraphs (methodology + field research + iterative model) → `表2-1 用户视角需求分析表` → 1 concluding paragraph deriving the 4 subsystems. |
| L2 | `2.1 系统功能性需求` | p08 | 67 / 84 | 2-sentence lead-in introducing `图2-1 ACMIS 功能模块图` (horizontal tree decomposition). |
| L3 | `2.1.1 系统管理子系统` | p08–p11 | 422 / 498 | 1 overview paragraph + `图2-2` (subsystem UML Package overview) → lead-in line `"下面介绍系统管理子系统下各个功能模块："` → **6 inline module paragraphs** (`系统配置管理功能模块：`、`用户管理功能模块：`、`就诊人管理功能模块：`、`权限管理功能模块：`、`通知管理：`、`日志管理功能模块：`), each 1–2 sentences + 1 UML Use Case diagram (`图2-3`–`图2-8`). |
| L3 | `2.1.2 诊前管理子系统` | p11–p13 | 274 / 326 | 1 overview paragraph + `图2-9` (subsystem overview) → lead-in → **3 inline module paragraphs** (`坐诊计划管理功能模块：`、`排班管理功能模块：`、`预约管理功能模块：`) + `图2-10`–`图2-12`. |
| L3 | `2.1.3 诊中管理子系统` | p13–p15 | 298 / 357 | 1 overview paragraph + `图2-13` (subsystem overview) → lead-in → **3 inline module paragraphs** (`疗方模板管理功能模块：`、`坐诊记录管理功能模块：`、`治疗记录管理：`) + `图2-14`–`图2-16`. |
| L3 | `2.1.4 诊后管理子系统` | p15–p16 | 194 / 237 | 1 overview paragraph + `图2-17` (subsystem overview) → lead-in → **2 inline module paragraphs** (`评价管理功能模块：`、`绩效管理功能模块：`) + `图2-18`–`图2-19`. |
| L2 | `2.2 系统非功能性需求` | p16 | 639 / 702 (incl. 表2-2) | 2-sentence lead-in defining NFR importance → pointer `"本系统具体非功能性要求描述见下表2-2。"` → `表2-2 系统非功能性需求表` (5 categories). |

### 2.2 Complete Inventory of Chapter 2 Figures (19 Figures)

All UML figures (`图2-2` to `图2-19`) were drawn in **Enterprise Architect** with clean outer diagram frames (top-left pentagon header) and structured 6-digit hierarchical use-case IDs (`SSMMUU` = 2-digit Subsystem + 2-digit Module + 2-digit Use Case, e.g., `010101`, `020204`, `040203`).

| Fig # | Exact Caption | PDF / Body p | Diagram Type | Visual Elements & Notation |
| :---: | :--- | :---: | :--- | :--- |
| 图2-1 | `图2-1 ACMIS 功能模块图` | p08 / p4 | Functional Decomposition Tree (Mind-map / XMind style) | Root node (`针灸馆信息管理系统`) → 4 subsystem boxes → 15 leaf module labels; light gray rounded nodes + orthogonal branch connectors. |
| 图2-2 | `图2-2 系统管理子系统用例概览图` | p08 / p4 | UML Package / Use-Case Overview (`class 01系统管理`) | 6 UML Package boxes (`0101`–`0106`), each listing its coded use cases (`+ 010101添加配置项`, etc.) with mini oval icons; dashed dependency arrows (`--->`) between packages (e.g. `0103`/`0104`/`0105` → `0102`). |
| 图2-3 | `图2-3 系统配置管理用例图` | p09 / p5 | UML Use Case (`uc 配置管理`) | 1 Actor (`系统管理员`) → 4 light-blue ovals (`010101`–`010104`). |
| 图2-4 | `图2-4 用户管理用例图` | p09 / p5 | UML Use Case (`uc 0102用户管理`) | 3 Actors with generalization (`系统管理员 —▷ 用户`, `就诊人 —▷ 用户`), 5 ovals (`010202`–`010206`), **2 UML Note boxes** (dog-eared rectangles linked by dashed lines) specifying business constraints. |
| 图2-5 | `图2-5 就诊人管理用例图` | p10 / p6 | UML Use Case | Actors + coded ovals for patient profile CRUD & default patient setting (`0103xx`). |
| 图2-6 | `图2-6 权限管理用例图` | p10 / p6 | UML Use Case | RBAC actors + coded ovals (`010401`–`010404`). |
| 图2-7 | `图2-7 通知管理用例图` | p11 / p7 | UML Use Case | Notification publish/revoke/delete/view (`0105xx`). |
| 图2-8 | `图2-8 日志管理用例图` | p11 / p7 | UML Use Case | Log add/query (`010601`–`010602`). |
| 图2-9 | `图2-9 诊前管理子系统用例概览图` | p11 / p7 | UML Package Overview (`02诊前管理`) | 3 packages (`0201坐诊计划`, `0202排班`, `0203预约`) with coded UC lists + package dependencies. |
| 图2-10 | `图2-10 坐诊计划管理用例图` | p12 / p8 | UML Use Case (`uc 坐诊计划管理`) | 2 Actors (`医师`, `护管`), base UCs (`020101`–`020103`, `020108`), plus 4 `«extend»` sub-use-cases (`020104`–`020107`). |
| 图2-11 | `图2-11 排班管理用例图` | p12 / p8 | UML Use Case (`uc 排班管理`) | 3 Actors (`就诊人`, `护管`, `医师`), 4 UCs (`020201`–`020204`) with **`«include»`** relationships (`020204调诊` includes `020202停诊` & `020203加诊`). |
| 图2-12 | `图2-12 预约管理用例图` | p13 / p9 | UML Use Case | Appointment creation, slot lookup, QR sign-in (`0203xx`). |
| 图2-13 | `图2-13 诊中管理子系统用例概览图` | p13 / p9 | UML Package Overview (`03诊中管理`) | 3 packages (`疗方模板`, `坐诊记录`, `治疗记录`) + coded UC lists. |
| 图2-14 | `图2-14 疗方模板管理用例图` | p14 / p10 | UML Use Case | Prescription template CRUD (`0301xx`). |
| 图2-15 | `图2-15 坐诊记录管理用例图` | p14 / p10 | UML Use Case | Consultation record management (`0302xx`). |
| 图2-16 | `图2-16 治疗记录管理用例图` | p15 / p11 | UML Use Case | Treatment execution record management (`0303xx`). |
| 图2-17 | `图2-17 诊后管理子系统用例概览图` | p15 / p11 | UML Package Overview (`04诊后管理`) | 2 packages (`评价管理`, `绩效管理`) + coded UC lists. |
| 图2-18 | `图2-18 评价管理用例图` | p15 / p11 | UML Use Case | Patient feedback & evaluation (`0401xx`). |
| 图2-19 | `图2-19 绩效管理用例图` | p16 / p12 | UML Use Case (`uc 0402绩效管理`) | 3 Actors with generalization (`护管 —▷ 技师`), `医师`, 3 UCs (`040201绩效让渡`, `040202查看个人报表`, `040203查看总报表`) with UC generalization (`040203 —▷ 040202`). |

### 2.3 Complete Inventory of Chapter 2 Tables (2 Tables)

1. **`表2-1 用户视角需求分析表`** (PDF p07 / body p3, 5 rows including header, 3 columns):
   - **Headers**: `序号` | `用户` | `简介与相关需求描述`
   - **Row Structure**: 4 user roles (`1 就诊人`, `2 医师`, `3 技师`, `4 护管`), each cell in column 3 containing 2 sentences (~70–90 Chinese characters): Sentence 1 defines the role's identity; Sentence 2 states what the role needs/expects from the system.
   - **Example Row**:
     - `1` | `就诊人` | `通过平台预约和接受诊疗服务的用户。就诊人希望系统界面设计简洁明了，操作便捷，能够快速完成预约、查询就诊记录以及获取个性化治疗方案，确保就诊过程的顺畅和个人隐私信息的安全。`
2. **`表2-2 系统非功能性需求表`** (PDF p16 / body p12, 6 rows including header, 3 columns):
   - **Headers**: `序号` | `非功能性需求` | `需求描述`
   - **Row Structure**: 5 quality attributes (`1 安全性`, `2 易用性`, `3 可靠性`, `4 性能`, `5 可维护性、可扩展性与适应性`), each cell in column 3 containing 2–3 sentences (~80–120 Chinese characters) with concrete expectations (encryption/auth/audit logs, UI consistency/smart fill, backup/recovery, `≥100` concurrent users & `<30s` response under high load, modular low-coupling + docs).

### 2.4 Chapter 2 Writing Style, Tone & Notable Omissions

- **Tone**: Formal academic Chinese (`第三人称` / `本系统` / `我们` occasionally in intro, switching to impersonal `本模块主要提供……` / `图X-Y 给出了其主要功能项。` throughout 2.1).
- **Compact Prose Pattern ("图为主、文为辅")**:
  - Each subsystem (`2.1.X`) has **1 short summary paragraph (40–70 Chinese chars)** citing its overview figure.
  - Each leaf module has **1 inline bold-free lead-in paragraph** (`<模块名>功能模块：主要用于……，图2-X 给出了其主要功能项。`, 25–65 Chinese chars) immediately followed by its centered Use Case diagram.
  - Complex business rules are placed inside **UML Note boxes** inside the use case diagrams rather than long narrative walls.
- **What is NOT in the template's Chapter 2** (important when authoring a *standalone* Requirements Specification for PulseHub):
  - No Feasibility Analysis (`可行性分析`) subsection.
  - No Business Process / Swimlane Flowcharts (`业务流程图`).
  - No Use Case Specification Tables (`用例规约表` with preconditions / main flow / alternate flow / postconditions) or formal Data Dictionary / Constraint section — if we produce a standalone *需求分析文档* (not just a single thesis chapter), we should keep the template's clean subsystem/use-case/NFR backbone while enriching it with structured Use Case Specifications, Business Workflow Diagrams, and Role/Permission Matrix so it stands solidly on its own for defense review!

---

## 3. Detailed Chapter 3 Blueprint (Design Document Template)

Chapter 3 is the centerpiece of the thesis, spanning **PDF p17–p41** (printed body pages **13–37**, **25 full pages**!). It adopts a rigorous **4+1 Architecture View + Top-Down Layered Detailed Design** structure (`Foundation → Domain → API → UI`).

### 3.1 Exact Heading Hierarchy & Prose Depth

| Level | Exact Number & Title | PDF Page | Approx. Length (CN chars / non-ws chars) | Content & Pattern |
| :---: | :--- | :---: | :---: | :--- |
| L1 | `3 ACMIS系统设计` | p17 | 4 / 10 | Immediately followed by `3.1` (no intro paragraph between L1 and L2). |
| L2 | `3.1 系统设计概述` | p17 | 6 / 9 | Immediately followed by `3.1.1`. |
| L3 | `3.1.1 系统设计目标` | p17 | 379 / 445 | 1 intro sentence + **5 numbered items** `（1）满足用户需求` … `（5）易维护性和可测试性` (each item = standalone heading line + 1–2 sentence body paragraph). |
| L3 | `3.1.2 系统技术路线` | p17 | 417 / 594 | 1 intro sentence + **2 numbered items** `（1）前端技术概述` (UniApp, Vue.js, Pinia, wot-design-uni with academic citations `[15]`–`[17]`) and `（2）后端技术概述` (Spring Boot, Maven multi-module). |
| L2 | `3.2 架构设计` | p17 | 4 / 7 | Immediately followed by `3.2.1` (4 architectural views). |
| L3 | `3.2.1 逻辑视图` | p17–p19 | 362 / 609 | 1 intro sentence → `图3-1 系统逻辑视图` → `"其中，各层介绍如下："` → **4 numbered items** `（1）Foundation 基础层`, `（2）Domain 业务层`, `（3）API 接口层`, `（4）用户界面层` (1 short paragraph each). |
| L3 | `3.2.2 开发视图` | p19 | 107 / 141 | 2-sentence explanation of module/directory mapping → side-by-side `图3-2 系统前端单元结构` & `图3-3 系统后端单元结构`. |
| L3 | `3.2.3 数据视图` | p19–p22 | 1112 / 2104 (incl. 10 tables) | 1 short lead-in + 1 paragraph justifying DB selection (MongoDB BSON/indexing/MVCC/reference relations with citations `[22]`–`[24]`) → 1 intro sentence → **`表3-1` to `表3-10`** (10 key data collection definitions). |
| L3 | `3.2.4 物理视图` | p22 | 191 / 256 | 2 short paragraphs explaining Docker containerized deployment & HTTPS inter-container communication → `图3-4 系统物理视图`. |
| L2 | `3.3 Foundation 层详细设计` | p23 | 550 / 743 (incl. 表3-11) | 1 paragraph describing infrastructure encapsulation → `表3-11 Foundation 层核心构件表` (5 components). |
| L2 | `3.4 Domain 层详细设计` | p23 | 239 / 386 | 2 intro paragraphs describing the 4 business subsystems (`systemMgr`, `preConsMgr`, `inConsMgr`, `postConsMgr`) and the uniform `Entity + Dao + Service` layered dependency rule (`Dao → Entity`, `Service → Dao & Entity`). |
| L3 | `3.4.1 系统管理子系统` | p23–p27 | 517 / 609 | **6 numbered modules**: `（1）系统配置管理` (`图3-5`), `（2）用户管理` (`图3-6`), `（3）就诊人管理` (`图3-7`), `(4) 通知单管理` (`图3-8`), `(5) 权限管理` (`图3-9`), `(6) 日志管理` (`图3-10`). Each module = 1 paragraph (50–120 CN chars) + 1 composite 3-panel UML Class Diagram. |
| L3 | `3.4.2 诊前管理子系统` | p28–p29 | 636 / 721 | **3 numbered modules**: `（1）坐诊计划管理` (`图3-11`), `（2）排班管理` (`图3-12`), `（3）预约管理` (`图3-13`). Slightly richer domain narratives (120–210 CN chars each, explaining entity cardinalities, `1:1` rules, `QueryCriteria`, slot inventory check). |
| L3 | `3.4.3 诊中管理子系统` | p30–p31 | 331 / 385 | **3 numbered modules**: `（1）疗方模板管理` (`图3-14`), `（2）坐诊记录管理` (`图3-15`), `（3）治疗记录管理` (`图3-16`). |
| L3 | `3.4.4 诊后管理子系统` | p31–p33 | 376 / 432 | **2 numbered modules**: `（1）评价管理` (`图3-17`, detailing immutability & enum levels), `（2）绩效管理` (`图3-18`, detailing transfer rules). |
| L2 | `3.5 API 层详细设计` | p33–p34 | 330 / 446 (incl. 表3-12) | 2 intro paragraphs → `表3-12 API 层子包划分表` (5 role-scoped packages). |
| L3 | `3.5.1 就诊人端API` | p34 | 301 / 1088 | 1-line intro (`就诊人端接口设计表如表3-13 所示。`) → `表3-13` (24 APIs). |
| L3 | `3.5.2 医师端API` | p35–p36 | 479 / 1906 | 1-line intro → `表3-14` (37 APIs). |
| L3 | `3.5.3 技师端API` | p36–p37 | 278 / 955 | 1-line intro → `表3-15` (20 APIs). |
| L3 | `3.5.4 护管端API` | p37–p39 | 777 / 3113 | 1-line intro → `表3-16` (62 APIs). |
| L3 | `3.5.5 系统管理员端API` | p39–p40 | 235 / 635 | 1-line intro → `表3-17` (17 APIs). |
| L2 | `3.6 用户界面层详细设计` | p40–p41 | 454 / 532 | 4 paragraphs covering multi-terminal strategy (Mini-app / Pad / Web), layout pattern (`顶部固定标题栏+角色化底部导航栏+动态功能模块`), and role-adapted UX → `图3-19` & `图3-20`. |

### 3.2 Complete Inventory of Chapter 3 Figures (20 Figures)

| Fig # | Exact Caption | PDF / Body p | Diagram Type | Visual Elements & Layout |
| :---: | :--- | :---: | :--- | :--- |
| 图3-1 | `图3-1 系统逻辑视图` | p18 / p14 | 4-Tier UML Package Architecture Diagram (B&W) | Top `系统用户` (`↕`) → 4 stacked UML Package layers (`用户界面层`, `API接口层`, `Domain业务层`, `Foundation基础层`), each enclosing sub-package boxes; vertical arrows between layers labeled `请求/应答` (down) and `事件` (up). |
| 图3-2 | `图3-2 系统前端单元结构` | p19 / p15 | IDE Project Directory Tree Screenshot (Left col) | VS Code Explorer dark-theme tree of `DACP-FRONT-END` (`src/components`, `hooks`, `interceptors`, `layouts`, `pages`, `service`, `store`, `style`, `types`, `utils`, `App.vue`). Placed **side-by-side** with `图3-3`. |
| 图3-3 | `图3-3 系统后端单元结构` | p19 / p15 | IDE Project Directory Tree Screenshot (Right col) | Explorer tree of `DACP-BACK-END/ACMIS` (`api/*`, `documents`, `domain/*`, `foundation`, `pom.xml`). |
| 图3-4 | `图3-4 系统物理视图` | p22 / p18 | UML Deployment Diagram (B&W 3D Nodes + Components) | 2 Client 3D cubes (`客户机: 浏览器`, `小程序`) → 6 `<<container>>` 3D cubes (`Container_frontend`, `Container_backend`, `Container_Nacos`, `Container_MongoDB`, `Container_RocketMQ`, `Container_XXL-JOB`) with internal UML Component icons and directed solid arrows. |
| 图3-5 | `图3-5 系统配置管理模块设计图` | p24 / p20 | Composite 3-Panel UML Class Diagram (EA) | 3 framed panels: `class SysConfEntity` (`ParamType 1 — 0..* Param` + field notes), `class SysConfDao` (CRUD methods + notes), `class SysConfService` (service methods + notes). |
| 图3-6 | `图3-6 用户管理模块设计图` | p24 / p20 | Composite 3-Panel UML Class Diagram (EA) | `class UserMgrEntity` (`Account` 1–`0..1` `Doctor`/`Therapist`), `class UserMgrDao`, `class UserMgrService` (includes `<<interface>> UserMgrService` realized by `UserService` & `AccountService`). |
| 图3-7 | `图3-7 就诊人管理模块设计图` | p25 / p21 | Composite 3-Panel UML Class Diagram (EA) | Entity (`Account`–`Patient`), DAO, Service + Chinese UML Notes. |
| 图3-8 | `图3-8 通知单管理模块设计图` | p26 / p22 | Composite 3-Panel UML Class Diagram (EA) | Notification Entity, DAO, Service + Chinese UML Notes. |
| 图3-9 | `图3-9 权限管理模块设计图` | p27 / p23 | Composite 3-Panel UML Class Diagram (EA) | Role/Function Entity, DAO, Service + Chinese UML Notes. |
| 图3-10 | `图3-10 日志管理模块设计图` | p27 / p23 | Composite 3-Panel UML Class Diagram (EA) | Log Entity, DAO, Service + Chinese UML Notes. |
| 图3-11 | `图3-11 坐诊计划管理模块设计图` | p28 / p24 | Composite 3-Panel UML Class Diagram (EA) | `ConsultationSchedule` 1–`0..*` `ConsultationScheduleItem`, `Place`, plus `ScheduleQueryCriteria` dependency in DAO & Service, plus business time-slot notes (`[7:00,12:00]`, `[12:01,18:00]`, `[18:01,22:00]`). |
| 图3-12 | `图3-12 排班管理模块设计图` | p29 / p25 | Composite 3-Panel UML Class Diagram (EA) | Adjust/Suspend/Add schedule entities (`1:1`), `QueryCriteria`, DAO, Service. |
| 图3-13 | `图3-13 预约管理模块设计图` | p29 / p25 | Composite 3-Panel UML Class Diagram (EA) | OrderInfo, Patient link, OrderSource slot entity, DAO, Service. |
| 图3-14 | `图3-14 疗方模板管理模块设计图` | p30 / p26 | Composite 3-Panel UML Class Diagram (EA) | `TreatmentScheme` 1–`0..*` `BasicPrescription` 1–`0..*` `AcuPoint` & `TreatmentMethod`, plus `PrescriptionFormDao` and `PrescriptionFormService` (stacked vertically cleanly across full page width). |
| 图3-15 | `图3-15 坐诊记录管理模块设计图` | p31 / p27 | Composite 3-Panel UML Class Diagram (EA) | ConsultationRecord Entity, DAO, Service + Chinese Notes. |
| 图3-16 | `图3-16 治疗记录管理模块设计图` | p32 / p28 | Composite 3-Panel UML Class Diagram (EA) | TreatmentRecord Entity, DAO, Service + Chinese Notes. |
| 图3-17 | `图3-17 评价管理模块设计图` | p32 / p28 | Composite 3-Panel UML Class Diagram (EA) | Evaluation Entity + efficacy enum, DAO, Service. |
| 图3-18 | `图3-18 绩效管理模块设计图` | p33 / p29 | Composite 3-Panel UML Class Diagram (EA) | Performance Entity, DAO, Service + transfer logic notes. |
| 图3-19 | `图3-19 微应用端各角色首页` | p41 / p37 | Multi-Screen UI Prototype / High-Fidelity Mockup | 3 mobile phone mockups placed side-by-side (`就诊人端`, `技师端`, `护管端`) showing header bar, card grid, and bottom tab bar. |
| 图3-20 | `图3-20 医师Pad 端入口界面` | p41 / p37 | Tablet Dashboard UI Prototype / Mockup | Landscape Pad wireframe/mockup showing patient queue table, QR scan panel, and bottom navigation bar with mock data (`张三`/`王五`). |

### 3.3 Complete Inventory of Chapter 3 Tables (17 Tables)

All 17 tables are **classic academic three-line tables (三线表)**.

#### Group A — Data View Collection Definitions (`表3-1`–`表3-10`, PDF p20–p22)
- **Exact Column Headers (uniform across all 10 tables)**: `键名` | `值的数据类型` | `说明`
- **Table List & Data Row Counts** (excluding header):
  - `表3-1 patient 集合的定义` (p20, **12 fields**): e.g. `patientId | 长整型 | 就诊人的唯一标识ID`, `name | 字符串 | 就诊人姓名`, `birthDate | 长整型 | 就诊人出生日期（时间戳）`, `accountId | 整型 | 就诊人所属账号ID`
  - `表3-2 ConsultationSchedule 集合的定义` (p20, **7 fields**): e.g. `scheduleId | 长整型 | 坐诊计划的唯一标识ID`, `ConsultationScheduleItems | 数组 | 坐诊计划下具体计划项`
  - `表3-3 ConsultationScheduleItem 集合的定义` (p20, **5 fields**)
  - `表3-4 SuspendScheduleRecord 集合的定义` (p21, **8 fields**)
  - `表3-5 AdjustScheduleRecord 集合的定义` (p21, **3 fields**)
  - `表3-6 AddScheduleRecord 集合的定义` (p21, **8 fields**)
  - `表3-7 treatmentScheme 集合的定义` (p21, **3 fields**)
  - `表3-8 basicPrescription 集合的定义` (p22, **4 fields**)
  - `表3-9 methond 集合的定义` (p22, **2 fields**)
  - `表3-10 acuPoint 集合的定义` (p22, **2 fields**)
- **Note**: Because ACMIS used MongoDB (NoSQL), Chapter 3 has **no E-R diagram** and uses 3 columns (`键名 | 值的数据类型 | 说明`). For PulseHub (PostgreSQL relational schema via Flyway), adding a **Conceptual/Logical E-R Diagram** plus relational table columns (`字段名 | 数据类型 | 约束（主/外键/非空） | 说明`) in the exact same 三线表 style is a natural and higher-scoring adaptation.

#### Group B — Foundation Components (`表3-11`, PDF p23)
- **Exact Caption**: `表3-11 Foundation 层核心构件表` (5 data rows)
- **Exact Column Headers**: `序号` | `构件` | `说明`
- **Rows**: `1 Common`, `2 RocketMQ`, `3 Nacos`, `4 XXL-JOB`, `5 MongoDB` (each description 2–3 sentences, 55–85 CN chars).

#### Group C — API Sub-Package & Endpoint Design Tables (`表3-12`–`表3-17`, PDF p33–p40)
- **`表3-12 API 层子包划分表`** (p33–p34, spans page break with **repeated header row**, 5 data rows):
  - **Exact Column Headers**: `序号` | `包名` | `对应端口` | `说明`
  - **Example Row**: `1 | patientApi | 就诊人端 | 为就诊人提供的服务接口，包括预约、查看个人信息等功能。`
- **`表3-13`–`表3-17` Role-Based Endpoint Tables** (total **160 API rows**, 156 `POST` + 4 `GET`):
  - **Exact Column Headers (uniform across all 5 tables)**: `序号` | `功能` | `API` | `请求方式` | `所属模块`
  - **Counts & Page Spans**:
    - `表3-13 就诊人端接口设计表` (p34): **24 endpoints** (`23 POST`, `1 GET`), fits 1 page.
    - `表3-14 医师端接口设计表` (p35–p36): **37 endpoints** (`36 POST`, `1 GET`), spans 2 pages with repeated header.
    - `表3-15 技师端接口设计表` (p36–p37): **20 endpoints** (`20 POST`), spans 2 pages with repeated header.
    - `表3-16 护管端接口设计表` (p37–p39): **62 endpoints** (`61 POST`, `1 GET`), spans 3 pages with repeated header.
    - `表3-17 系统管理员端接口设计表` (p40): **17 endpoints** (`16 POST`, `1 GET`), fits 1 page.
  - **Example Rows (`表3-13`)**:
    - `1 | 通过Token 解析ID | /account/getData | POST | 用户管理`
    - `20 | 二维码生成 | /orderInfo/generateQrcode | GET | 预约管理`
    - `24 | 添加评价 | /evaluation/add | POST | 评价管理`

### 3.4 Chapter 3 Writing Style, Depth & Notable Observations

- **Tone & Structure**: Engineering-focused, crisp, declarative (`在本系统中，采用……`、`该模块主要用于……`、`此模块的设计结构如图3-X 所示。`). Zero fluff; diagrams and tables carry ~70% of the visual page area.
- **No Sequence Diagrams in Template**: Notice Chapter 3 does **not** contain UML Sequence Diagrams (`时序图`) or Flowchart/State-Machine diagrams — it relies entirely on **4+1 Views + Entity/DAO/Service Class Diagrams + Data Schema Tables + Role-Based API Tables + UI Mockups**. For PulseHub (which has an async Java API ↔ PostgreSQL ↔ Python Worker pipeline for scraping/parsing/ranking/AI summarization/briefings), adding 2–3 **UML Sequence Diagrams** (e.g., manual/scheduled scrape-parse-dedup-rank-summarize pipeline, AI Q&A / briefing generation flow) in Section 3.4/3.5 will substantially strengthen the architectural clarity while keeping 100% visual consistency with the template!

---

## 4. Formatting & Print Typography Specification (Direct PyMuPDF Measurements)

Every dimension below was measured directly from `page.rect`, `page.get_text("dict")` spans/origins, and `page.get_drawings()` vector strokes.

### 4.1 Page Geometry, Margins, Running Header & Footer

| Property | Exact Measured Value (PDF `pt`) | Metric (`mm` / `cm`) | Implementation Notes (`python-docx` / Word) |
| :--- | :--- | :--- | :--- |
| **Paper Size** | `595.3 × 841.9 pt` (A4 Portrait) | `210.0 × 297.0 mm` | Standard A4 (`21.0 × 29.7 cm`) |
| **Left Margin** | `70.92 pt` (text `x0`) | **`25.0 mm` (`2.5 cm`)** | Slightly wider left margin for left-side binding |
| **Right Margin** | `56.73 pt` (`595.3 − 538.57`) | **`20.0 mm` (`2.0 cm`)** | Content width = `467.65 pt` = **`165.0 mm`** |
| **Top Margin** | `57.4–59.2 pt` (top line `y0`) | **`20.2–20.9 mm` (`2.0 cm`)** | Use `2.0 cm` (or `2.5 cm` if adding a running header) |
| **Bottom Margin** | `60.8–67.8 pt` (`841.9 − 774.1..781.1`) | **`21.5–23.9 mm` (`2.2 cm`)** | Body content ends at `y1 ≤ 781.1 pt` |
| **Text-Area Center X** | `304.75 pt` (`(70.92+538.57)/2`) | `107.5 mm` from left edge | All centered captions & page numbers align to `304.75 pt` |
| **Running Header** | **NONE** (0 text spans, 0 lines `< 50pt`) | — | Template has **no running header** and **no header rule** |
| **Running Footer** | Plain Arabic page number only (`1`..`51`); **no footer rule** | `y0 = 802.5 pt` (p5–p19, `~13.9 mm` from bottom) / `790.4 pt` (p20–p55, `~18.2 mm` from bottom) | **Times New Roman, 小五 (`9.0 pt`), Regular**, centered on text area; Front Matter (p1–p4) suppresses page numbers (`different_first_page` / section break) |

### 4.2 Exact Font, Size, Alignment & Spacing Matrix

> **Key Finding**: Unlike templates that use 小四 (`12pt`) for body text, this university template uses **五号 (`10.5pt`) 宋体 + Times New Roman** for body text, tables, captions, and Heading 3, paired with **黑体** for Headings 1–3 (`四号 14pt` → `小四 12pt` → `五号 10.5pt`).

| Element | Chinese Font | English / Number Font | Size (`pt` / 号数) | Bold / Style | Alignment | Line Spacing | Space Before / After | Indent |
| :--- | :--- | :--- | :---: | :---: | :--- | :--- | :--- | :--- |
| **H1 (章标题)** e.g. `2 ACMIS需求分析` | **黑体 (`SimHei`)** | `Times New Roman` | **`14.05 pt` (四号 `14pt`)** | Regular (`SimHei` inherent weight) | **Left** (`x0=70.9`) | Single / grid | Before `~18–33 pt` (1–2 lines), After `~16 pt` (~1 line) | `0`; tab gap `~21.6 pt` between num & title |
| **H2 (节标题)** e.g. `2.1 系统功能性需求` | **黑体 (`SimHei`)** (title) / `SimSun` (num) | `Times New Roman` | **`12.0 pt` (小四 `12pt`)** | Regular | **Left** (`x0=70.9`) | Single / grid | Before `~11–16 pt` (~0.8–1 line), After `~10–12 pt` (~0.7 line) | `0`; tab gap `~10.8 pt` |
| **H3 (条标题)** e.g. `2.1.1 系统管理子系统` | **黑体 (`SimHei`)** (title) / `SimSun` (num) | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular | **Left** (`x0=70.9`) | Single / grid | Before `~11–13 pt` (~0.7 line), After `~11–13 pt` (~0.7 line) | `0`; tab gap `~9.8 pt` |
| **H4 / Sub-item** e.g. `（1）满足用户需求` | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular (not bold) | **Left** | `15.60 pt` | `0 pt` / `0 pt` | **First-line 2 chars** (`21.0 pt`, `x0=91.9`) |
| **Body Text (正文)** | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular | **Justified (两端对齐)** | **`15.60 pt`** baseline pitch (CJK Word grid = 44 lines/p ≈ 1.25×/Fixed `15.6pt`) | `0 pt` / `0 pt` | **First-line 2 chars** (`21.0 pt`, `x0=91.92`) |
| **In-text Citations** `[13]` | — | `Times New Roman` | **`6.85 pt` (~六号)** | Superscript (`flags=5`) | Inline | — | — | — |
| **Figure Caption (图题)** e.g. `图2-1 ACMIS 功能模块图` | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular (not bold) | **Centered** (`cx=304.7`) | `15.60 pt` | **BELOW figure** (`9–16 pt` below img bottom); `~10–12 pt` after | `0` |
| **Table Caption (表题)** e.g. `表2-1 用户视角需求分析表` | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular (not bold) | **Centered** (`cx=304.7`) | `15.60 pt` | **ABOVE table** (`~8–10 pt` before, `~9–11 pt` to top rule) | `0` |
| **Table Header Cells** | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular (not bold) | **Centered** (H & V) | `15.60 pt` | Row height `~26–32 pt` | `0` |
| **Table Body Cells** | **宋体 (`SimSun`)** | `Times New Roman` | **`10.45 pt` (五号 `10.5pt`)** | Regular | Short cols (`序号`/`类型`/`请求方式`/`模块`) **Centered**; Long descriptions & API paths **Left-aligned** (vertically centered or top-aligned) | `15.60 pt` (compact tables like `表3-1` use `~18.2 pt` row height) | `0 pt` / `0 pt` | `0` |
| **Page Number (页码)** | — | `Times New Roman` | **`9.0 pt` (小五 `9pt`)** | Regular | **Centered** (`cx=304.75`) | — | Footer only | `0` |

### 4.3 Table Styling & Border Specification (Strict 三线表)

Directly measured from `page.get_drawings()` across `表1-1`, `表2-1`, `表2-2`, `表3-1..3-17`:
- **Style**: **Strict Academic Three-Line Table (三线表)** — **ZERO vertical borders (`V-lines = 0`)** and **ZERO interior horizontal row borders** between data rows!
- **Exact Stroke Widths & Colors**:
  - **Top border (顶线)**: Solid black `#000000`, **`1.44 pt`** (Word **`1.5 pt`** / `sz="12"` in OOXML `1/8 pt` units).
  - **Header-bottom border (栏目线)**: Solid black `#000000`, **`0.48 pt`** (Word **`0.5 pt`** / `sz="4"` in OOXML).
  - **Bottom border (底线)**: Solid black `#000000`, **`1.44 pt`** (Word **`1.5 pt`** / `sz="12"` in OOXML).
  - **Cell Shading**: Pure white `(1.0, 1.0, 1.0)` / transparent — **NO gray header fill**.
- **Multi-Page Continuation**: Every table that crosses a page break (`表1-1`, `表3-12`, `表3-14`, `表3-15`, `表3-16`) enables **Repeat Header Row (`w:tblHeader`)** and renders full top (`1.5pt`), header-bottom (`0.5pt`), and bottom (`1.5pt`) rules on each continued page!
- **Caption Numbering Convention**: Hyphenated chapter-sequence format **`图X-Y`** and **`表X-Y`** (NOT dot `图2.1`), with automatic WPS CJK-Latin spacing (`图 2-1` visually, single space after number before title).

---

## 5. Front Matter, Cover, Abstract & TOC Pattern

### 5.1 Observed Front Matter in Template Thesis (PDF p1–p4, unnumbered)

1. **Page 1 — Cover (`p01_cover.png`)**:
   - Top centered University Emblem (`200×200`, `y=64.3–154.3pt`) + University Name Banner (`196×82`, `y=155.6–250.5pt`).
   - Document Type Banner: `2025 届本科毕业设计` — **`STZhongsong` (华文中宋), 一号 (`26 pt`), Centered** (`y=261.5–296.0pt`).
   - 6-row borderless metadata table with bottom underline rules (`x=182.9–486.8pt`, 6 horizontal strokes) under values:
     - Labels (`题 目：`, `姓 名：`, `学 院：`, `专 业：`, `学 号：`, `指导教师：`): **宋体 (`SimSun`), 三号 (`16 pt`)**, 4-character distributed alignment (`分散对齐`).
     - Values: **宋体 (`SimSun`) / `Times New Roman`, 三号 (`16 pt`)**, centered above each underline.
2. **Page 2 — Chinese Abstract (`p02_abstract.png`)**:
   - Thesis Title: **黑体 (`SimHei`), 小二 (`18 pt`)**, centered (`y=94.5pt`).
   - Affiliation / Author / Advisor block (2 lines, centered, **楷体 `KaiTi`, 小四 `12 pt`**, Student ID in `SimSun 12pt`):
     - Line 1: `<学院>    <专业>`
     - Line 2: `<学号>    <姓名>    指导教师:<姓名>`
   - `【摘要】` (**黑体 小五 `9 pt`**) + abstract body inline (**楷体 小五 `9 pt`**, English tech names bold `Times New Roman 9pt`, first-line indent 2 chars, justified, line pitch `11.64 pt`).
   - `【关键词】` (**黑体 小五 `9 pt`**) + 5 semicolon-separated (`；`) keywords inline (**楷体 小五 `9 pt`**, first-line indent 2 chars).
   - *(Note: English Abstract & Keywords appear on the **final page**, PDF p55 / body p51, after `参考文献`: Title `Times New Roman Bold 16pt`, Author/Advisor `Times New Roman 12pt`, `【Abstract】`/`【Keywords】` bold `10.5pt`, body `Times New Roman 10.5pt`.)*
3. **Pages 3–4 — Table of Contents (`p03_toc.png`)**:
   - Title: `目录` — **黑体 (`SimHei`), 三号 (`16 pt`)**, centered (`y=64.3pt`).
   - Entries (3 levels, line spacing `~18.0 pt`, dotted leaders `...`, right-aligned page numbers at `x1=538.6pt`):
     - **TOC L1**: **黑体 五号 (`10.5 pt`)** + `Times New Roman 10.5pt`, left indent `0` (`x0=70.9`).
     - **TOC L2**: **宋体 五号 (`10.5 pt`)** + `Times New Roman 10.5pt`, left indent `~10.5 pt` (1 char, `x0=81.4`).
     - **TOC L3**: **宋体 五号 (`10.5 pt`)** + `Times New Roman 10.5pt`, left indent `~21.0 pt` (2 chars, `x0=91.9`).

### 5.2 Recommended Adaptation for Standalone PulseHub Word Documents (Defense Submission)

Since we are producing **two standalone defense documents** (*《PulseHub 系统需求分析说明书》* and *《PulseHub 系统概要与详细设计说明书》*) aligned with this exact university aesthetic:
1. **Cover Page (Unnumbered, Section 1)**: Follow the exact p01 proportions (centered clean title banner `华文中宋 一号 26pt` or `黑体 小一 24pt`, subtitle `PulseHub 开源情报聚合与智能简报平台`, 6-row underlined metadata table in `宋体 三号 16pt` with document name, version, author/student ID, college/major, advisor, date).
2. **Document Control / Overview or Abstract Page (Unnumbered, Section 1)**: Brief document summary + keywords (or revision history table in 三线表 format) using the exact p02 hierarchy.
3. **Auto-Generated TOC (`目录`, Unnumbered, Section 1)**: `目录` in `黑体 三号 16pt` centered; 3-level Word TOC field (`TOC \o "1-3" \h \z \u`) styled in `黑体/宋体 五号 10.5pt` with dotted leaders.
4. **Main Body (Arabic Page Numbers starting at `1`, Section 2)**:
   - Use exact margins (`L=2.5cm, R=2.0cm, T=2.0cm, B=2.2cm`), exact fonts (`H1 黑体四号 14pt`, `H2 黑体小四 12pt`, `H3 黑体五号 10.5pt`, `Body 宋体五号 10.5pt + Times New Roman`, `15.6pt` / `1.25–1.3×` spacing, `首行缩进 2 字符`), exact `图X-Y` (below) / `表X-Y` (above) captions, and **strict 三线表** (`1.5pt / 0.5pt / 1.5pt`, no vertical lines, repeating header rows).
   - **Recommended polish over template**: Start each major Chapter (`H1`) on a clean new page (for standalone docs this reads far more cleanly than mid-page chapter starts), keep footer page-number position constant (`1.5cm` from bottom) across all body pages, and fix the template's minor inconsistencies listed in Section 7 below.

---

## 6. Files Found & Artifacts Generated

| Path | Role |
| :--- | :--- |
| `d:\code\Workspace\pulsehub\docs\(模板)121052021014+洪雅婷+软件工程+倪友聪+针灸馆管理信息系统的设计与实现-正文.pdf` | Primary source template thesis PDF (55 pages, analyzed via PyMuPDF `1.25.2`) |
| `C:\Users\15262\.gemini\antigravity\brain\b3317ea3-ad76-449e-b4ad-4ae2194da745\scratch\template_pages\p01_cover.png` | Cover layout snapshot |
| `...\template_pages\p02_abstract.png` | Chinese abstract & keywords layout snapshot |
| `...\template_pages\p03_toc.png` | 3-level TOC layout snapshot |
| `...\template_pages\p07_ch2_intro_table2-1.png` | Chapter 2 intro + `表2-1` 三线表 snapshot |
| `...\template_pages\p08_ch2_fig2-1_2-2.png` | `图2-1` Functional Tree + `图2-2` UML Package Overview snapshot |
| `...\template_pages\p09_ch2_fig2-3_2-4.png` | `图2-3` & `图2-4` UML Use Case + Generalization + UML Notes snapshot |
| `...\template_pages\p12_ch2_fig2-10_2-11.png` | `图2-10` (`«extend»`) & `图2-11` (`«include»`) UML Use Case snapshot |
| `...\template_pages\p16_ch2_nfr_table2-2.png` | `图2-19` + Section 2.2 + `表2-2` NFR 三线表 snapshot |
| `...\template_pages\p17_ch3_intro.png` | Chapter 3 intro (`3.1.1`, `3.1.2`, `3.2.1`) typography snapshot |
| `...\template_pages\p18_ch3_fig3-1_logical_view.png` | `图3-1` 4-Tier Logical View UML Package Diagram snapshot |
| `...\template_pages\p19_ch3_fig3-2_3-3_dev_view.png` | `图3-2` & `图3-3` Side-by-side Development View trees + `3.2.3` snapshot |
| `...\template_pages\p20_ch3_data_tables.png` | `表3-1`–`表3-3` Data View 三线表 snapshot |
| `...\template_pages\p22_ch3_fig3-4_physical_view.png` | `表3-8`–`表3-10` + `图3-4` UML Deployment Physical View snapshot |
| `...\template_pages\p23_ch3_foundation_domain.png` | `3.3` `表3-11` Foundation table + `3.4` Domain intro snapshot |
| `...\template_pages\p24_ch3_fig3-5_3-6_domain_class.png` | `图3-5` & `图3-6` Composite 3-Panel UML Class Diagrams (Entity/DAO/Service) snapshot |
| `...\template_pages\p28_ch3_fig3-11_domain_precons.png` | `3.4.2` + `图3-11` Complex Domain Class Diagram with `QueryCriteria` & notes snapshot |
| `...\template_pages\p30_ch3_fig3-14_domain_incons.png` | `3.4.3` + `图3-14` Vertically Stacked 3-Panel UML Class Diagram snapshot |
| `...\template_pages\p34_ch3_api_table3-13.png` | `表3-12` (cont. header) + `3.5.1` + `表3-13` 5-col API 三线表 snapshot |
| `...\template_pages\p41_ch3_ui_fig3-19_3-20.png` | `3.6` + `图3-19` & `图3-20` Multi-Terminal UI Mockups snapshot |

---

## 7. Relevant `.trellis/spec/` Files Discovered

For the upcoming PulseHub documentation & verification phases, the following project spec files were found in `.trellis/spec/` (candidate references when ensuring the Requirements & Design documents stay 100% faithful to the actual PulseHub codebase):
- `.trellis/spec/backend/index.md`
- `.trellis/spec/backend/directory-structure.md`
- `.trellis/spec/backend/database-guidelines.md`
- `.trellis/spec/backend/error-handling.md`
- `.trellis/spec/backend/logging-guidelines.md`
- `.trellis/spec/frontend/index.md`
- `.trellis/spec/frontend/directory-structure.md`
- `.trellis/spec/frontend/design-system.md`
- `.trellis/spec/frontend/state-management.md`
- `.trellis/spec/frontend/component-guidelines.md`
- `.trellis/spec/guides/cross-layer-thinking-guide.md`

---

## 8. Caveats, Template Quirks to Avoid & Open Questions

### Template Defects / Inconsistencies Found (Do NOT Copy These!)
1. **Cross-reference typos in template**:
   - PDF p15 (`2.1.4`): prose says `"图2-17 为诊前管理子系统用例概览图"` when caption is `诊后管理子系统`.
   - PDF p19 (`3.2.2`): prose cites `"图3-13、图3-14"` when the actual figures right below are `图3-2` and `图3-3`.
   - PDF p37 (`表3-15`): duplicate row number `14` appears twice in `序号`.
   - Schema typos: `identiryCard` (`表3-1`), `methond` (`表3-9`), `updateDocotrInfo` (`图3-6`).
2. **Minor formatting drift in template**:
   - Accidental `FangSong` (`仿宋 10.5pt`) leaked into data cells of `表3-6`–`表3-10` (p21–p22), while all other tables use `SimSun`. Always enforce uniform `宋体 五号`.
   - Footer page-number vertical position jumped upward by `12.1 pt` at PDF p20 (`y0=802.5pt` on p5–p19 → `y0=790.4pt` on p20–p55), likely due to a WPS section break. Keep a uniform footer distance in `python-docx`.
   - H4 numbering switches inconsistently between full-width `（3）` and half-width `(4)` on PDF p25. Standardize on full-width `（1）`、`（2）`、`（3）` everywhere.
   - Data tables (`表3-1` vs `表3-2`) flip between centered and left-aligned columns. Standardize cleanly (short codes/types centered, descriptions/paths left-aligned).
   - `«extend»` arrows in `图2-10` point from base UC to extension UC; use strict UML 2.5 direction (extension → base for `«extend»`, base → included for `«include»`).
   - NFR response time contradiction: `表2-2` states `不超过30 秒` (p16) while `3.1.1` states `不超过2 秒` (p17). Ensure quantitative SLAs stay strictly consistent across PulseHub's Requirements and Design documents!

### Open Questions for Main Session / User
1. **Standalone Doc Body Font Size Choice**: The template uses **五号 (`10.5pt`)** body text (`黑体 四号/小四/五号` for H1/H2/H3) — should PulseHub's standalone Requirements and Design Word docs strictly replicate this exact `10.5pt` university thesis typography, or confirm if any updated 2026 college rubric requests `小四 (12pt)`?
2. **Enrichment Scope for Standalone Defense Docs**: Beyond the template's Chapter 2 & Chapter 3 baseline, confirm whether to include:
   - In Requirements Doc: Business Workflow / Swimlane Diagrams + Tabular Use Case Specifications (`用例规约表`) + Role Permission Matrix (in addition to `表2-1`, `图2-1`, Subsystem Overviews, Module Use-Case Diagrams, and `表2-2`).
   - In Design Doc: PostgreSQL Conceptual/Logical **E-R Diagram** + 4-column relational table definitions (`字段名 | 数据类型 | 约束 | 说明`) + 2–3 core **UML Sequence Diagrams** (async Worker pipeline & AI briefing flow) in addition to the template's 4+1 Views, Composite Class Diagrams, Foundation Table, API Tables, and UI Mockups.
