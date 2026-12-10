---
title: 工具预览源与模型轮次排序契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: CodeViewerSource + tool preview + model turn reordering
source_zread:
supersedes:
superseded_by:
---

# 工具预览源与模型轮次排序契约

## 它解决什么问题

本文说明工具结果预览如何从“只看 diff”扩展为 `patch / file / text` 三类来源，以及正文和工具卡如何按模型轮次重排。

## 当前系统怎么做

`CodeViewerSource` 统一预览来源。`toolPreviewSource.ts` 根据工具名和结果结构判断来源类型；`ToolPreviewPanel.tsx` 按 `file / detail` 两种意图打开；`toolRegistry.tsx` 决定哪些工具能进入预览。

`ConversationTurnView` / `buildTurnRenderUnits` 按服务端 `turnId` 组织正文和工具卡，
避免同一轮内容被拆散或跨轮错位。

## 模块边界

- `ui/src/lib/codeViewerSource.ts`
- `ui/src/components/Dialogue/tools/toolPreviewSource.ts`
- `ui/src/components/Dialogue/ToolPreviewPanel.tsx`
- `ui/src/components/Dialogue/tools/toolRegistry.tsx`
- `ui/src/conversation/render/ConversationTurnView.tsx`
- `ui/src/conversation/render/buildTurnRenderUnits.ts`
- `ui/src/lib/conversationNavigator.ts`

## 主调用链

1. 工具结果进入前端投影。
2. `toolPreviewSource.ts` 识别 patch/file/text。
3. `toolRegistry.tsx` 判断是否可预览。
4. `ToolPreviewPanel.tsx` 按打开意图选择渲染。
5. `ConversationTurnView` 把结果放入对应 `turnId` 的 canonical 轮次。
6. 导航器按轮次跳转。

## 关键不变量

- patch、file、text 三类来源不能混用渲染器。
- `read`、`write`、`edit` 有不同预览语义。
- 文件意图和详情意图不能互相替代。
- 工具卡不能跨模型轮次错位。
- 预览失败不能影响主时间线。

## 已知偏差

- `frontend-architecture.md` 讲大状态流；本文讲工具预览分派和轮次排序的局部契约。

## 相关决策

- 用统一 CodeViewerSource 替代散落的 diff-only 判断。
- 轮次排序由服务端 `turnId` + `orderKey` 决定，前端不再二次分段。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/codeViewerSource.ts`
  - `ui/src/components/Dialogue/tools/toolPreviewSource.ts`
  - `ui/src/components/Dialogue/ToolPreviewPanel.tsx`
  - `ui/src/conversation/render/ConversationTurnView.tsx`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
- 保护测试：
  - `ui/src/components/Dialogue/tools/toolPreviewSource.test.ts`
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `ui/src/lib/codePreviewWrap.test.ts`
- 修改检查清单：
  - 是否新增来源类型？
  - 是否改变打开意图？
  - 是否影响轮次排序？
  - 是否同步预览测试？
