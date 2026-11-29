---
title: OpenUI 意图修复执行器契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: openui SEARCH/REPLACE intent repair execution
source_zread:
supersedes:
superseded_by:
---

# OpenUI 意图修复执行器契约

## 它解决什么问题

OpenUI 意图修复允许模型只提交 SEARCH / REPLACE 块，由前端在真实 parser 环境中执行。本文说明块数量、SEARCH 长度、唯一性、重叠和部分成功语义，避免把“修复意图”变成整段重写。

## 适用范围

- `ui/src/lib/openui/repairIntent.ts` 的块执行器。
- `OpenUiMarkdown` 的本地纠偏、意图修复和整段 Autofix 分层。
- 修复后重新 parse 验收与模型重试上限。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/openui/repairIntent.ts`
  - `ui/src/components/openui/OpenUiMarkdown.tsx`
- 保护测试：
  - `ui/src/lib/openui/repairIntent.test.ts`
- 已知漂移：
  - `docs/architecture/openui-protocol.md` 只写“SEARCH/REPLACE 块、前端执行与验收”，没有写执行器上限和失败语义。

## 执行顺序

`OpenUiMarkdown` 在程序段流结束并解析失败后分层处理：

1. 本地 normalize 纠偏。
2. 意图修复：首次加最多 2 次重试，总共最多 3 次模型调用。
3. 仍失败时回退整段 Autofix。

意图修复拿回块后，前端执行 `applyIntents`，再用真实 parser 全量验收。快速短路可以使用程序 hash，但最终验收必须走 parser。

## 块约束

- `MAX_SEARCH_LENGTH = 600` 字符；按“一条语句”的规模控制，避免整段重写。
- `MAX_BLOCKS = 3`。
- 空 SEARCH 失败：`empty_search`。
- SEARCH 超长失败：`too_long`。
- SEARCH 找不到失败：`not_found`。
- SEARCH 出现多次失败：`not_unique`，不允许歧义替换。
- 块位置重叠时保留先出现的块，后续块失败：`overlapping`。
- 超过 3 个有效块时，多余块失败：`too_many`。

## 部分成功语义

`applyIntents` 返回：

- `result`：应用成功后的程序；没有任何块成功时为 null。
- `appliedCount`：成功应用块数。
- `failures`：每个失败块的下标与原因。

部分块失败时仍返回已应用结果，调用方必须同时检查 `failures`，不能只看 `result` 非空就认为修复完整。应用时从后往前替换，避免前面的替换改变后面块的位置。

## 关键不变量

- SEARCH 原文必须精确、唯一匹配，匹配本身就是防幻觉闸门。
- 模型不能改动块之外的字符。
- 重叠块按位置确定性处理，不依赖输入顺序。
- 部分成功必须显式暴露失败块。
- 意图修复后必须重新全量 parse 验收。

## 修改检查清单

- 是否改变 SEARCH 上限或块上限？
- 是否允许非唯一 SEARCH 替换？
- 是否从前往后替换导致位置漂移？
- 是否忽略 `failures`？
- 是否不再做全量 parse 验收？
- 是否同步 `repairIntent.test.ts`？

## 相关文档

- `docs/architecture/openui-protocol.md`
- `docs/reference/event-catalog.md`
