---
title: 文件卡与 artifactKeys 契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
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
  - `ui/src/utils/conversationHistory.test.ts`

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
- 相对路径要基于 artifact 文件所在目录解析。
- 同名文件要结合 session / artifact lineage 判断，不能全局覆盖。
- 文件段解析失败时保留正文，不能吞掉最终答案。

## 修改检查清单

- 是否同时改了后端和前端解析？
- 是否影响旧 `$$` 兼容？
- 是否误把公式当成文件段？
- 是否改变路径合法性规则？
- 是否同步历史回放测试？
