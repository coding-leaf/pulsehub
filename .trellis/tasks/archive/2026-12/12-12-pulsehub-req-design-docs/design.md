# Design: PulseHub 需求与设计 Word 文档自动化工程方案

## 1. 流水线架构
所有临时生成脚本、SVG/HTML 模板、高清 PNG 图表和校验 PDF 均置于会话 scratch 目录：
`C:\Users\15262\.gemini\antigravity\brain\b3317ea3-ad76-449e-b4ad-4ae2194da745\scratch\`

最终交付物写入仓库 `docs/` 目录：
- `d:\code\Workspace\pulsehub\docs\PulseHub-需求分析说明书.docx`
- `d:\code\Workspace\pulsehub\docs\PulseHub-系统设计说明书.docx`

## 2. 模块化构建步骤
1. **封面静态资产提取**：用 PyMuPDF 从参考模板 PDF 第 1 页无损提取福建师范大学校徽与校名题字 PNG 图像，供两份文档封面直接复用。
2. **高清工程图表渲染引擎 (`render_diagrams.py`)**：
   - 使用 Playwright + 系统 `msedge`（`device_scale_factor=3`），以原生矢量 SVG + 精确排版样式批量渲染全部 **38 张高清 PNG 图表**：
     - 需求文档 **15 张** (`req_fig_2_1.png` .. `req_fig_2_15.png`)：功能模块横向树、4 张 Enterprise Architect 风格 UML 包图用例概览图（含 6 位编码 `SSMMUU`）、10 张 UML 用例图（含 Actor 泛化、严格 UML 2.5 `«include»`/`«extend»` 箭头与业务规则 Note）。
     - 设计文档 **23 张** (`des_fig_2_1.png` .. `des_fig_6_4.png`)：4 层 UML 包逻辑视图、前端/Java后端/Python Worker 三端开发视图目录树、跨集合逻辑 E-R 图、7 容器 Docker UML 部署物理视图、10 张 Enterprise Architect 风格三栏复合 UML 类图（Entity/Document + Repository/Store + Service/Engine + 中文 UML Note）、3 张核心跨服务 UML 时序图、4 张 PulseHub Quiet Editorial 高保真界面原型图。
   - 所有图表渲染后自动做分辨率/宽高比与非空白校验，并对代表性图表进行人工视觉抽检。
3. **Word 文档排版引擎 (`docx_builder.py` + `build_req_doc.py` + `build_des_doc.py`)**：
   - 基于 `python-docx` + 底层 OOXML (`oxml`) 精确实现：
     - 双节分页：Section 1（封面、摘要、目录，不显示页码）+ Section 2（正文，页脚居中阿拉伯页码从 `1` 起始）。
     - 精确中英混排字体（`w:eastAsia="宋体"`/`"黑体"`/`"楷体"`/`"华文中宋"` + `w:ascii="Times New Roman"` + `w:hAnsi="Times New Roman"`）。
     - 严格三线表工具函数：`top=12(1.5pt)`, `insideH=none`, `bottom=12(1.5pt)`, `left/right/insideV=none`，首行额外设 `bottom=4(0.5pt)` + `w:tblHeader` 跨页重复表头 + `w:cantSplit` 防单行劈裂。
     - `keep_with_next` 防孤立标题（H1/H2/H3/H4 及表题与下表绑定；图片与下方图题绑定）。
     - 自动嵌入 Word 原生 TOC 域（`TOC \o "1-3" \h \z \u`）并开启 `updateFields`。
4. **Microsoft Word COM 终审与 PDF 视觉质检 (`verify_docs.py`)**：
   - 通过 `win32com.client.DispatchEx("Word.Application")` 依次打开两份 `.docx`：
     - 调用 `doc.Fields.Update()` 与 `doc.TablesOfContents(1).Update()` 刷新精准页码与目录。
     - 保存 `.docx` 并导出 `.pdf` 到 scratch 目录。
   - 用 PyMuPDF 检查总页数、目录链接与渲染关键页 PNG，通过视觉审阅确认无溢出、无重叠、无孤行错位。
