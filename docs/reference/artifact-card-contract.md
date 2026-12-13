---
title: 文件卡与 artifactKeys 契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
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
  - `ui/src/utils/markdownArtifacts.test.ts`
  - `ui/src/conversation/render/conversationToolTask.test.ts`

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
- 时间线 `artifact` 文件卡只消费自包含产物（`previewUrl / downloadUrl / path /
  title / size`）；空 URL 不渲染可点击卡，直接显示缺失态或不渲染。
- CLI / browser / code_mode / workspace write/edit 的 `fileListOnly` 事件只同步
  文件树，不生成时间线文件卡；文件展示走工具卡、助手正文和 workspace 文件树。

## 修改检查清单

- 是否同时改了后端和前端解析？
- 是否影响旧 `$$` 兼容？
- 是否误把公式当成文件段？
- 是否改变路径合法性规则？
- 是否同步历史回放测试？
