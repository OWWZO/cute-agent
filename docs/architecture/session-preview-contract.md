---
title: 会话预览与预览内追问契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: session preview + timeline view + event identity
source_zread:
supersedes:
superseded_by:
---

# 会话预览与预览内追问契约

## 它解决什么问题

本文说明会话预览页如何统一主/子会话、合并分页与回放数据、追加后台唤醒结果，并避免事件身份错乱。

## 当前系统怎么做

预览页由 `SessionTimelinePreview` 和 `useSessionTimelineView` 组织。`agentEventContract.ts` 统一事件身份与父/子事件判断，`sessionEvents.ts` 广播会话级刷新事件。

预览不是简单只读列表：它支持在预览中继续追问、后台唤醒后追加新 turn、分页合并后保留已加载内容，并且要区分主会话和子会话的 display identity。

## 模块边界

- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`：预览渲染入口。
- `ui/src/hooks/useSessionTimelineView.ts`：预览数据加载与视图状态。
- `ui/src/utils/chat/agentEventContract.ts`：事件身份与父子关系。
- `ui/src/utils/chat/agentPreviewIdentity.ts`：Agent 预览身份快照与解析优先级。
- `ui/src/events/sessionEvents.ts`：会话刷新事件。
- `ui/src/utils/conversationHistory.ts`：历史 hydrate 与回放合并。

## 主调用链

1. 用户打开会话预览。
2. hook 加载 session summary / timeline 数据。
3. 分页数据按 requestId / itemId 合并，不能覆盖已加载 run。
4. live 事件按事件身份进入对应 turn 或子 Agent 卡。
5. 后台 wake 到达时追加新 turn，而不是替换旧轨迹。
6. 用户在预览中追问时，走统一 Agent run 提交入口并回到主 ChatView 语义。

## 关键不变量

- RUNNING replay 不能覆盖本地已有实时内容。
- 刷新后的 wake summary 应追加新 turn，而不是替换旧 run。
- 子事件按 parentToolUseId / toolCallId 精确挂载。
- 主/子 session 的显示身份不能互换。
- Agent tab 的父/子身份以打开时的 `previewIdentity` 快照优先，不能靠实时卡重新猜测；详见 `docs/reference/agent-preview-identity-snapshot-contract.md`。
- 预览中的追问复用主提交协议，不创建第二套事件语义。
- `session-run-submitted` 携带 `sessionId`、`requestId`、`source`；`session-run-wake` 额外携带 `sourceRunId`、`triggerSource`、`query`。
- window 事件是浏览器内刷新通道，不进入账本，也不能替代服务端 replay / SSE。
- 所有订阅者必须按 `sessionId` 过滤，并对同一 `requestId` 保持幂等。

## 已知偏差

- 很多行为由 `conversationHistory.test.ts` 固化，阅读测试比读历史计划更可靠。
- `SessionTimelinePreview` 与 `ChatView` 有部分投影逻辑重叠，修改时要同时检查两者。

## 相关决策

- 预览与 ChatView 共用 canonical timeline 语义。
- 事件身份集中到 `agentEventContract.ts`。
- 会话刷新用事件广播解耦。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - `ui/src/hooks/useSessionTimelineView.ts`
  - `ui/src/utils/chat/agentEventContract.ts`
  - `ui/src/utils/chat/agentPreviewIdentity.ts`
  - `ui/src/events/sessionEvents.ts`
- 保护测试补充：
  - `ui/src/events/sessionEvents.test.ts`
- 保护测试：
  - `ui/src/utils/conversationHistory.test.ts`
  - `ui/src/components/ChatView/streamState.test.ts`
  - `ui/src/hooks/useSessionTimeline.pages.test.ts`
- 修改检查清单：
  - 是否改变事件身份？
  - 是否影响分页合并？
  - 是否影响后台 wake 追加？
  - 是否影响子 Agent 挂载？
