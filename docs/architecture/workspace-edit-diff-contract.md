---
title: workspace_write / workspace_edit 的 structuredPatch 前后端契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: backend structuredPatch generation + projection + frontend tool diff rendering
source_zread:
supersedes:
superseded_by:
---

# workspace_write / workspace_edit 的 structuredPatch 前后端契约

## 它解决什么问题

工作区写入和编辑不只要改对文件，还要让用户看清改了哪几行。本文说明后端如何基于完整文件内容生成 `structuredPatch`（`DiffHunk[]`），展示投影层如何把它转成 unified diff，前端如何优先消费后端 patch、失效时回退片段 LCS，以及新结构的事实边界。

## 适用范围

- `workspace_write` / `workspace_edit` 结果里的 `filePath`、`originalFile`、`structuredPatch` 与 `replaceAll`。
- `WorkspaceStructuredPatch` 的行号、上下文、超时与降级规则。
- `ToolDisplayProjector.fileDiff` 到 `ToolDisplay.FileDiff.patch` 的投影。
- `toolDiff.ts` 的 edit / write diff 合成与回退。
- 新运行直接写入 `filePath` / `originalFile` / `structuredPatch`；旧历史工具结果不迁移、不做兼容读。

## 证据基线

- 代码基线：`working-tree`（2026-12-22，基于 `master@8a8e45de`）
- 核对日期：2026-12-22
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStructuredPatch.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceWriteTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceEditTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjector.java`
  - `ui/src/components/Dialogue/tools/toolDiff.ts`
  - `ui/src/components/Dialogue/tools/EditToolCall.tsx`
  - `ui/src/components/ActionPanel/codeViewer/PatchViewer.tsx`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStructuredPatchTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceEditToolTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceWriteSyncTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`
  - `ui/src/components/Dialogue/tools/toolDiff.test.ts`
  - `ui/src/components/Dialogue/tools/toolPreviewSource.test.ts`
- 已知漂移：
  - 旧的 `UnifiedDiffBuilder` 与 `UnifiedDiffBuilderTest` 已删除，不再作为当前实现或测试指针。

## 后端生成

`WorkspaceStructuredPatch.create(oldContent, newContent)` 使用 `io.github.java-diff-utils` 的 `DiffUtils.diff` 对完整文件按行求差：

1. 按行切分原文与新版文本，保留行尾换行信息。
2. 对完整行列表做 diff，取每个 delta 的位置与长度。
3. 每个 delta 向两侧扩 3 行上下文；相邻变更的上下文区间相接或重叠时合并为一个 hunk。
4. 输出 `DiffHunk[]`，每项为 `{oldStart, oldLines, newStart, newLines, lines}`；行号是 1-based 文件真实行号，`lines` 保留 ` ` / `+` / `-` 前缀与 `\ No newline at end of file` 标记。
5. diff 计算通过 `DiffAlgorithmListener.diffStep` 检查 5 秒截止时间与线程中断，超时会在算法内部中止；原文与新版完全相同、新旧总长度超过 10,000,000 字符、diff 抛异常或超时时返回空数组，不返回半截 patch。

注意：Java diff 库的 hunk 切分与 tie-break 可能和 npm `diff` 不完全一致，差异只影响展示粒度；`DiffHunk[]` 结构、3 行上下文、空数组降级和前端可应用性必须一致。

工具层的出参：

- `workspace_write`：
  - 新建或原文件为空：`type=create`、`originalFile=null`、`structuredPatch=[]`；
  - 覆盖已有非空文件：`type=update`、`originalFile=写入前完整内容`、`structuredPatch=DiffHunk[]`。
- `workspace_edit`：`filePath`、`oldString` / `newString`（实际命中的文本）、`originalFile`（编辑前完整内容）、`structuredPatch=DiffHunk[]`、`userModified=false`、`replaceAll`；命中非精确匹配时额外带 `matchStrategy` / `matchCandidateCount`。

## 展示投影

`ToolDisplayProjector.fileDiff` 读取结果里的 `structuredPatch`：

1. 若 `structuredPatch` 是非空 hunk 数组，调用 `WorkspaceStructuredPatch.toUnifiedDiff(path, hunks)` 转成带真实行号的 unified diff 字符串，写入 `ToolDisplay.FileDiff.patch`。
2. `create` 且没有 hunks 时合成“整文件新增”patch。
3. 从 patch 统计 additions / deletions；patch 超过 12,000 字符时截断并标记 `truncated`。
4. 前端 `EditToolCall` / `toolPreviewSource` 从 `model.display.patch` 取 `backendPatch`，不再直接解析账本 `tool_result.structuredPatch`。

## 前端消费

`toolDiff.ts` 的判定顺序：

1. `backendPatch` 非空且包含 `@@` 时原样使用（带文件真实行号和上下文）。
2. 没有可用后端 patch 时，用 `old_string` / `new_string` 片段 LCS 合成裸 `@@` patch（投影缺失或后端 patch 不可用时）。
3. 仍拿不到则退回“参数 + 结果”两段。

前端 LCS 仍有 5000 行 / 1,000,000 单元格上限，并使用 `Int32Array` 连续内存避免大量小数组；`replace_all` 在前端片段 LCS 中直接返回 null，避免错误展示单块 patch。`PatchViewer` 对带行号区间的 unified diff 走 `@pierre/diffs`，对裸 `@@` 走 `DiffCodeFence`；超过 1200 行或 180,000 字符退化为纯文本。

## 历史数据边界

旧结构的 `path`、`diff` 字符串字段已从代码读取链路移除。旧历史工具结果**不做迁移**，也不做运行时兼容读；旧会话里缺少 `structuredPatch` 的旧 diff 不保证按新结构完整展示。新运行只保证写入当前契约。

## 关键不变量

- `structuredPatch` 使用真实 1-based 文件行号，描述真正写盘的内容。
- 超限、超时或异常时整体返回空数组，不返回半截 hunk。
- 前端先验证 `backendPatch` 可用性，再决定是否回退 LCS。
- 多文件入参不能共用单文件 `backendPatch`。
- 成功态已有 patch 预览时，不再重复渲染普通 Result 段。
- 旧账本结构不做迁移、不做运行时兼容读；旧历史 diff 展示不完整是可接受的取舍。

## 修改检查清单

- 是否改变上下文行数、hunk 合并条件、超时或大小上限？
- 是否改变 `DiffHunk` 字段或 `toUnifiedDiff` 输出？
- 是否让无效 patch 被当成可用？
- 是否改变前端字段优先级或投影入口？
- 是否同步 `WorkspaceStructuredPatchTest` 与 `toolDiff.test.ts`？

## 相关文档

- `docs/architecture/workspace-and-artifacts.md`
- `docs/reference/frontend-file-preview-contract.md`
- `docs/reference/tool-contract.md`
