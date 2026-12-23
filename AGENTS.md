# PulseHub

> 多源热点情报汇聚、合规摘要与个人雷达系统（`apps/api-java` Java 21 / Spring Boot 3.4、`apps/worker-py` Python 3.11、`apps/web` Vue 3 / TS / Vite / Tailwind v4、`MongoDB 7 + Redis 7 + Qdrant`）。

## 验收命令（改完按改动面必跑）
- 编排：`docker compose -f deploy/docker-compose.yml config -q`
- Java API：`mvn -f apps/api-java/pom.xml test`
- Python Worker：`python -m pytest apps/worker-py/tests` 与 `python -X utf8 -c "import sys; sys.path.insert(0, 'apps/worker-py/src'); from pulsehub_worker.cli import main; raise SystemExit(main(['health']))"`
- 前端 Web：`pnpm --dir apps/web type-check` 与 `pnpm --dir apps/web build`

## 本项目真实暗坑（看代码推不出来的硬规则）
- **跨语言契约先行 & 全链路 `snake_case`**：MongoDB BSON（Java 须显式 `@Field("snake_case")`）、Redis Streams 与 REST JSON 统一 `snake_case`；改动字段先同步 `contracts/`；离线单测禁止依赖真实 Mongo/Redis/Qdrant 或外网 API。
- **Fail-Closed 安全与合规文案**：缺失/异常一律 `"blocked"` 且不可逆，公开接口严禁泄露 `pending`/`blocked` 标题或原文，财经摘要严禁输出投资建议；前端 UI 严禁出现旧文案（`真相脉冲`/`辟谣`/`打假`/`反转`/`口径分歧`/`盲区预警`）。
- **路径绑定规范**：改动前运行 `node .trellis/bin/cli.js spec match <paths...>` 按需召回 `.trellis/spec/` 细则。

## 工作流
- 轻量改动（单文件、意图明确）：直接改 → 跑验收命令 → 简短汇报。
- 复杂任务（跨模块、疑难排错、有取舍）：走 `tlx-plan` 与 `node .trellis/bin/cli.js task create` → 确认后 `task start` 按 `tlx-build` 编码 → 独立只读 `tlx-verify` → 提交后 `task archive`。
- 重复踩坑或用户纠偏：走 `tlx-distill`（优先沉淀为测试/Linter，不写冗余文档）。

## 协同约定
- 贴合周边风格，围绕当前切片真实需求保持结构简洁；同仓既有校验、契约与工具逻辑统一收口复用；当目标文件体量较大或承载多子域职责时，将新增子域拆分为独立子模块/子组件挂接；修改范围聚焦本片关联链路，涉及 `git push` 或线上资源变更前先经用户确认。
- 遇到真实业务歧义先用大白话对齐，意图明确即直接推进；完成后开头用 3 行大白话说明改了什么、如何实测、残余风险（无则写无）。
