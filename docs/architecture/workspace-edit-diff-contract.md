---
title: workspace_edit 的 Unified Diff 前后端契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: backend diff generation + frontend tool diff rendering
source_zread:
supersedes:
superseded_by:
---

# workspace_edit 的 Unified Diff 前后端契约

## 它解决什么问题

工作区编辑不只要写对文件，还要让用户看清改了哪几行。本文说明后端如何基于真实文件行号生成 unified diff，前端如何优先消费后端 patch、失效时回退片段 LCS，以及为什么成功态不重复渲染 Result。

## 适用范围

- `workspace_edit` / `multi_edit` 的 patch 字段。
- `UnifiedDiffBuilder` 的行号与截断规则。
- `toolDiff.ts` 的 edit / write diff 合成。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/UnifiedDiffBuilder.java`
  - `ui/src/components/Dialogue/tools/toolDiff.ts`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/UnifiedDiffBuilderTest.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/UnifiedDiffBuilderTest.java`
- 已知漂移：
  - `docs/architecture/workspace-and-artifacts.md` 只写“编辑文件”，没有展开 diff 契约。

## 后端生成

`UnifiedDiffBuilder` 不做全文件 diff。它已知替换点和替换前后内容，只做：

1. 把替换区间向两侧扩到整行边界。
2. 对短片段做行级 LCS。
3. 取前后各 3 行上下文，拼成 hunk。

因此 hunk 行号是文件真实 1-based 行号，不是渲染序号。相邻变更之间未改动行不超过 6 行时并入同一个 hunk。

限制：

- 单 patch 最多 50 个 hunk。
- 单 patch 最多 120,000 字符。
- 单块最多 5000 行、1,000,000 个 LCS 单元格。
- 超限或异常形态返回 null，调用方回退前端 LCS，不产出半截 patch。

`replace_all=true` 时每处匹配各生成一个 hunk；字符偏移按累计 delta 调整，保证行号对应真实写盘内容。

## 前端消费

`isUsableUnifiedPatch` 只认非空字符串且包含 `@@`。后端 patch 缺失或无效时：

1. 优先使用 `backendPatch`，它带文件真实行号和上下文。
2. 回退 `old_string` / `new_string` 片段 LCS；历史会话靠这条。
3. 仍拿不到则退回“参数 + 结果”两段。

前端 LCS 也有 5000 行 / 1,000,000 单元格上限，并使用 Int32Array 连续内存避免大量小数组。`replace_all` 在前端片段 LCS 中直接返回 null，避免错误展示单块 patch。

`write` 没有 old_string，前端合成“整文件新增”patch：每行都是 `+`，用于展开写入工具卡。`write` 正文字段优先级为 `content` → `new_string` → `text`。

## 多文件与展示

`extractEditFileSummaries` 支持 `files`、`edits`、`changes` 三种多文件入参形态，以及单文件入参。后端 patch 是一次调用一个文件的产物，只有单文件入参时才套用；多文件时套同一 patch 会把每个子卡渲染成第一个文件内容。

成功态已有 patch 预览时，不再重复渲染普通 Result 段，避免同一变更显示两遍。

## 关键不变量

- 后端 patch 使用真实文件行号。
- 后端 patch 必须描述真正写盘内容。
- 超限时整体放弃，不返回半截 patch。
- 前端先验证 patch 可用性，再决定是否回退。
- 多文件不能共用单文件 patch。
- 成功态不重复渲染 Result。

## 修改检查清单

- 是否改变上下文行数、hunk 合并阈值或上限？
- 是否改变 replace_all 的偏移计算？
- 是否让无效 patch 被当成可用？
- 是否改变前端字段优先级？
- 是否让多文件套用单文件 patch？
- 是否同步 `UnifiedDiffBuilderTest`？

## 相关文档

- `docs/architecture/workspace-and-artifacts.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/event-catalog.md`
