---
title: Agent 预览身份快照契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: workspace agent tab preview identity
source_zread:
supersedes:
superseded_by:
---

# Agent 预览身份快照契约

## 适用范围

右侧工作区的 Agent tab 在实时流、历史回放、刷新和重新打开时都可能被重建。
如果每次都靠当前消息猜测父子会话身份，同一个 tab 会指向不同预览对象。
本文记录前端统一的身份快照与解析顺序。

## 数据结构

`AgentPreviewIdentity` 保存打开预览那一刻的稳定身份：

- `previewKind`：`agent` 或 `session`。
- `sourceSessionId` / `sourceRequestId`：来源会话与请求。
- `toolCallId`：派发卡身份。
- `childSessionId` / `childRequestId`：子会话身份。
- `sessionId`：会话树节点身份。

`WorkspaceAgentTab.previewIdentity` 只保存身份字段，不保存易变的实时卡内容；
实时内容仍由宿主按 `toolCallId` 获取，`fallbackTool` / `fallbackChat` 只在父卡被历史裁剪时兜底。

## 解析顺序

`resolveAgentPreviewIdentity` 的固定优先级是：

1. 打开时写入的 `previewIdentity` 快照。
2. 当前实时解析出的工具卡。
3. tab 上的兜底工具卡。
4. 当前会话中按 `toolCallId` 找到的任务卡。
5. 兜底会话中按 `toolCallId` 找到的任务卡。

字段按来源顺序补齐：先拿到 `toolCallId` / source 身份，再补 child 身份；
一旦 `childSessionId` 与 `childRequestId` 都拿到就停止，避免后续低优先级候选覆盖快照。

`buildAgentPreviewIdentity` 在打开入口统一生成快照：
工具卡身份来自 `resolveSubAgentDisplay` 与 `resultMap.toolCallId`，
source 身份来自当前 chat 的 `sessionId` / `requestId`，必要时用 `fallbackSessionId`。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 快照优先于实时猜测 | 刷新和回放不能改变已打开 tab 的归属 |
| 实时卡内容不进 tab 快照 | 避免详情面板停在打开瞬间 |
| 同一工具卡只解析一次父子身份 | 防止实时卡与兜底卡混拼 |
| 低优先级只补空缺字段 | 不能覆盖快照里的确定身份 |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/utils/chat/agentPreviewIdentity.ts`
  - `ui/src/components/ActionView/workspaceFiles.ts`
  - `docs/architecture/session-preview-contract.md`
- 保护测试：
  - 前端预览身份由相关 workspace / chat 测试覆盖，具体以 `docs/reference/test-suite-map.md` 为准
- 修改检查清单：
  - 是否改变解析优先级？
  - 是否让低优先级来源覆盖快照？
  - 是否把实时内容写进 tab 快照？
  - 是否同时影响派发卡与会话树节点？

## 变更记录

- 2026-11-29：第 39 轮审计补充 Agent 预览身份快照。
