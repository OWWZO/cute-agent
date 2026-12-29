---
title: 会话预览与预览内追问契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-30
verified_commit:
scope: session preview + timeline view + event identity
source_zread:
supersedes:
superseded_by:
---

# 会话预览与预览内追问契约

## 它解决什么问题

本文说明会话预览页如何统一主/子会话、合并分页与回放数据、追加后台唤醒结果，并避免事件身份错乱。

## 当前系统怎么做

预览页由 `SessionTimelinePreview` 和 `useConversationProjection` 组织。
`conversation/protocol/rows.ts` 只负责解析服务端下发的 canonical 行，
`sessionEvents.ts` 广播会话级刷新事件。

预览不是简单只读列表：它支持在预览中继续追问、后台唤醒后追加新 turn、分页合并后保留已加载内容，并且要区分主会话和子会话的 display identity。

## 模块边界

- `ui/src/components/Dialogue/SessionTimelinePreview.tsx`：预览渲染入口。
- `ui/src/conversation/data/useConversationProjection.ts`：预览数据加载与视图状态。
- `ui/src/conversation/protocol/rows.ts`：canonical 行身份与父子关系。
- `ui/src/pages/Home/useSessionWorkspaceFiles.ts`：按 session 缓存 workspace 文件树；
  左侧文件列表与预览共用这份事实。
- `Cute-agent-domain/.../workspace/WorkspaceProvider.java`：工作区统一端口
  （list / stat / open / writeArchive / watch）；本地实现为
  `Cute-agent-infrastructure/.../workspace/LocalFsWorkspaceProvider.java`，
  远端/对象存储只需新增实现并注册 `providerId`，预览 URL 契约不变。
- `ui/src/utils/chat/agentPreviewIdentity.ts`：Agent 预览身份快照与解析优先级。
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`：子 Agent 预览五态与回放对齐。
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

- 工作区文件以存储后端为事实源：`GET /api/agent/workspace/files/tree`
  和 `GET /api/agent/workspace/files/stat` 通过 `WorkspaceProvider` 端口读取；
  本地实现直接读根工作区，远端实现可替换，不按会话产物索引拼装。
  面板一层走 `GET /api/agent/workspace/files/list`（Home list 语义），
  新鲜度由 `homeVersion` 拉取探针驱动（未变 304），无 watcher 实时链。
- 子会话与父会话共享根工作区：`WorkspaceService.resolveSessionWorkspaceRoot`
  沿 `parent_session_id` 上溯；因此主 Agent、子 Agent、后台 Agent 写出的文件
  会进入同一份文件树。
- 文件内容 URL 不带 token：拿到 `sessionId + 精确相对路径` 即可读取，供 iframe /
  img / 外部分享直接打开。路径仍受 workspace 根约束；读取侧不创建目录，
  未知 sessionId 只返回 404。
- 文件列表与工具卡预览按同一个 `relativePath` 身份键匹配；刚写完的文件不依赖
  “先刷新产物索引”才能第一次打开。
- RUNNING replay 不能覆盖本地已有实时内容。
- 刷新后的 wake summary 应追加新 turn，而不是替换旧 run。
- 子事件按 parentToolUseId / toolCallId 精确挂载。
- 主/子 session 的显示身份不能互换。
- Agent tab 的父/子身份先读 `previewIdentity.sourceSessionId` 对应会话，再回退主会话与打开快照；
  快照不能覆盖来源会话里的实时事实；详见 `docs/reference/agent-preview-identity-snapshot-contract.md`。
- Agent tab 先按 `previewIdentity.sourceSessionId` 读取来源会话时间线；只有来源会话读不到时，
  才回退当前主会话与打开快照。从子会话面板下钻孙 Agent 时，主会话本来就扫不到那张卡。
- 只读入口（精品详情）打开 Agent tab 时，`AgentDetailPanel` 消费传入的
  `previewProjection`，不再订阅子会话 SSE，也不显示续聊输入框；子会话轨迹与
  主会话一样只来自 canonical 行快照。
- 身份候选必须整组绑定：每个候选只提供自己的
  `(childSessionId, childRequestId)` 与 `(sourceSessionId, sourceRequestId)`；
  禁止用 A 候选的子身份配 B 候选的来源会话。
- 从子会话预览继续下钻孙 Agent 时，fallback 宿主必须是当前预览的
  当前 tab 解析出的 `childSessionId`，其次是 `sourceSessionId`，不是外层主会话；
  `resolveAgentPreviewFallbackSessionId` 是唯一选择入口。
- 派发边以 `ai_agent_tool_invocation.child_session_id` / `child_request_id` 为账本事实，
  在派发开始时写入；回放投影优先读结构化列，observation JSON 只做旧数据兜底。
- `subagent_start` / `subagent_end` 不再依赖隔离流是否可用；隔离流只决定子事件写到哪里，
  父卡身份必须无条件发出。Agent 终态 `tool_call` / `tool_result` 也带同一对身份字段。
- 子会话详情订阅「该子会话当前 run」，不能把 spawn 时的 `childRequestId` 钉成订阅键；
  否则孙 Agent 在后续轮次派发时收不到实时帧。
- 宿主层不得用「当前会话行里扫不到父卡」判定历史身份缺失；
  空态必须由 `AgentDetailPanel` 按五态区分：`READY` / `IDENTITY_PENDING` /
  `NO_CHILD_SESSION` / `IDENTITY_MISSING` / `NO_TRACE`。
- Run 分组只认显式来源：`resume_` 前缀或 `runKind === "continuation"`。
  空 query 不再默认并入上一轮，宁可多一轮，也不能让后一轮 conclusion 覆盖上一轮终答。
- 会话身份只由 `sessionId` 决定，不再构造 `buildSessionTimelineChat` 一类旧壳。
- 预览中的追问复用主提交协议，不创建第二套事件语义。
- `session-run-submitted` 携带 `sessionId`、`requestId`、`source`；`session-run-wake` 额外携带 `sourceRunId`、`triggerSource`、`query`。
- window 事件是浏览器内刷新通道，不进入账本，也不能替代服务端 replay / SSE。
- 所有订阅者必须按 `sessionId` 过滤，并对同一 `requestId` 保持幂等。

## 身份候选的来源绑定

`resolveAgentPreviewIdentity` 的候选既包含子 Agent 身份，也包含这个候选是从哪个
会话/请求里读出来的。候选命中后，`childSessionId / childRequestId` 与
`sourceSessionId / sourceRequestId` 必须整组来自同一个候选。

这条约束解决的是嵌套预览：

```text
主会话
  └─ 子会话 A（Agent tab 的来源会话）
       └─ 孙 Agent 派发卡
```

点孙 Agent 时，如果只带 `childSessionId` 却回主会话找来源，就会去错误的
会话里扫卡，最后表现成“历史身份缺失”。正确行为是：

- 新 tab 的宿主优先取当前预览的 `childSessionId`（子会话 A），
  其次取当前预览的 `sourceSessionId`；
- `AgentPreviewTab` 去子会话 A 的时间线里按 `toolCallId` 找回孙 Agent 派发卡；
- 找不到实时卡时，才回退打开瞬间的 `fallbackTool` / `fallbackChat`。

## 已知偏差

- 很多行为由 `ConversationTurnView.test.tsx`、`conversationProjectionStore.test.ts`
  固化，阅读测试比读历史计划更可靠。
- `SessionTimelinePreview` 与 `ChatView` 共用 `useConversationProjection` 和
  `ConversationTurnView`，修改渲染规则时只需要改一处。

## 相关决策

- 预览与 ChatView 共用 canonical timeline 语义。
- 行身份集中到 `conversation/protocol/rows.ts`。
- 会话刷新用事件广播解耦。

## 证据基线

- 代码基线：2026-11-30 工作区改动（未提交）
- 核对日期：2026-11-30
- 主要代码入口：
  - `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/conversation/protocol/rows.ts`
  - `ui/src/utils/chat/agentPreviewIdentity.ts`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `ui/src/events/sessionEvents.ts`
- 保护测试补充：
  - `ui/src/events/sessionEvents.test.ts`
- 保护测试：
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `ui/src/components/ChatView/SubAgentsPanel.test.tsx`
  - `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- 修改检查清单：
  - 是否改变事件身份？
  - 是否影响分页合并？
  - 是否影响后台 wake 追加？
  - 是否影响子 Agent 挂载？
