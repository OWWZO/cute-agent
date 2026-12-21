---
title: 文件卡与 artifactKeys 契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: final answer file section + artifact keys + markdown resolver
source_zread:
supersedes:
superseded_by:
---

# 文件卡与 artifactKeys 契约

## 它解决什么问题

本文定义终答中的 `$$$` 文件段如何被后端和前端解析成 `artifactKeys`，以及 Markdown 内相对资源如何映射到真实 artifact。

## 适用范围

- 主 Agent 终答文件段。
- 前端 artifact 文件卡。
- Markdown 内相对图片/文件引用。
- 历史回放中的文件卡恢复。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/TaskSummaryArtifactProtocol.java`
  - `ui/src/utils/artifactContent.ts`
  - `ui/src/utils/markdownArtifacts.ts`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/TaskSummaryArtifactProtocolTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/ledger/replay/SummaryReplayResultResolverTest.java`
  - `ui/src/utils/markdownArtifacts.test.ts`
  - `ui/src/conversation/render/toolCardModel.test.ts`
  - `ui/src/components/ActionView/workspaceFiles.test.ts`

## 字段 / 契约来源

- 后端从最后一个合法文件段提取 keys。
- 行首 `$$` 兼容旧格式。
- 公式、正文中的 `$$$` 误报要拒绝。
- 路径长度上限 512。
- 非法字符和非法文件名形态要拒绝。
- 前端 `artifactContent.ts` 独立实现 split / normalize / key 合法性。
- `markdownArtifacts.ts` 负责相对引用规范化和 resolver。

## 默认值与不变量

- 前后端解析规则必须一致，否则历史回放和实时展示会出现不同文件卡。
- `artifactKeys` 只是引用，不承载文件内容。
- Markdown 相对引用先按「文档目录 + 引用」精确匹配工作区文件清单，再按工作区
  相对路径（`relativePath` / `originFileName` / `name`）和 basename 兜底，最后
  才落到文档自身 URL。聊天终答没有文档目录，等价于以工作区根为基准；文件预览
  必须传入工作区清单，否则会出现「聊天能显示、预览 404」。
- Markdown 媒体类型与独立文件预览共用 `ui/src/lib/filePreview/kinds.ts`：
  `![]()` 指向 PDF / Office / 压缩包等已知非图片时降级为文件卡，只有图片 /
  SVG / 未知类型才进入 `<img>`，避免裂图。
- 同名文件要结合 session / artifact lineage 判断，不能全局覆盖。
- 文件段解析失败时保留正文，不能吞掉最终答案。
- 供应商模板标记（`<tool_calls:hash>` / `<arg_value:hash>` / `<eos:hash>` 等）必须在
  LLM 文本归一化层剥离，不能进入终答。
- 终答落账统一走 `TaskSummaryArtifactProtocol.parse`，它在抽取 `artifactKeys` 前清洗；
  历史账本里已写入的标记由 `SummaryReplayResultResolver` 与 `ConversationRowMapper`
  在读取/行映射时清洗，因此旧会话刷新后也能恢复文件卡。
- 结论卡的 `$$$` 路径要匹配会话文件清单才能成卡。首屏摘要只返回轮头、提问和终答，
  不含工具行，因此 `useSessionFileTasks` 在清单尚未加载且路径匹配不全时，按需调用
  一次 `ensureCurrentSessionWorkspaceFiles` 补拉会话文件清单，不能把卡片押在
  “用户展开执行轨迹”上。
- 时间线 `artifact` 文件卡只消费自包含产物（`previewUrl / downloadUrl / path /
  title / size`）；空 URL 不渲染可点击卡，直接显示缺失态或不渲染。
- 产物是否成卡按“父子身份”判断，不按工具名：`fileListOnly=true`，或同一轮
  存在对应 `toolCallId` 的 `toolCall` 行时，`artifact` 行只同步文件树，不生成
  时间线文件卡。只有找不到父工具卡的纯文件产物才保留独立文件卡。
- 新工具默认走 `fileListOnly=true`；确需独立交付物卡片时必须在调用点显式传
  `false`，不能依赖工具名名单。工具名名单只用于无父关系、无 `toolCallId`
  的历史数据兜底。
- 文件展示走工具卡、助手正文和 workspace 文件树；CLI / browser / code_mode /
  workspace write/edit / 文档类工具 / 代码执行 / DeepSearch 都遵守同一条规则。

## 修改检查清单

- 是否同时改了后端和前端解析？
- 是否影响旧 `$$` 兼容？
- 是否误把公式当成文件段？
- 是否改变路径合法性规则？
- 是否同步历史回放测试？
- 是否确认终答没有夹带供应商模板标记？
