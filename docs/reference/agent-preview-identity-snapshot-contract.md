---
title: Agent 预览身份快照契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-10
verified_commit:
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

1. `sourceSessionId` 对应会话里按 `toolCallId` 解析出的实时 / 回放卡。
2. 当前主会话实时解析出的工具卡。
3. tab 上的兜底工具卡。
4. 当前会话中按 `toolCallId` 找到的任务卡。
5. 兜底会话中按 `toolCallId` 找到的任务卡。
6. 打开时写入的 `previewIdentity` 快照（仅兜底）。

身份是 `(childSessionId, childRequestId)` 元组：选中第一个带 `childSessionId` 的候选后，
整对使用它自己的字段。**禁止**把 A 候选的 session 与 B 候选的 request 拼在一起。
快照只做最后兜底，不能覆盖来源会话里的实时事实。

身份候选还必须带上自己的来源作用域：命中某个候选后，
`sourceSessionId / sourceRequestId` 与 `childSessionId / childRequestId` 必须来自
同一个候选。只取子身份、却沿用外层主会话的来源，会让嵌套预览去错误的
`chatList` 扫卡。

`buildAgentPreviewIdentity` 在打开入口统一生成快照：
工具卡身份来自 `resolveSubAgentDisplay` 与 `resultMap.toolCallId`，
source 身份来自当前 chat 的 `sessionId` / `requestId`，必要时用 `fallbackSessionId`。

从子会话面板继续下钻孙 Agent 时，`fallbackSessionId` 必须优先取当前 tab 解析出的
`childSessionId`，其次取当前预览的 `sourceSessionId`；
`resolveAgentPreviewFallbackSessionId` 是唯一入口，不能用外层主会话覆盖它。

## 身份事实来源（2026-11-30）

身份快照只是前端缓存，真正的父子关系必须由账本提供：

- `ai_agent_tool_invocation.child_session_id` / `child_request_id` 在**派发开始时**写入父卡行。
- 回放投影 `AbstractToolInvocationProjector` 优先读这两列，只有列为空时才解析派发结束后的
  observation JSON。
- 子 Agent 运行期间 `tool_result` 仍为 `NULL`，因此不能把「回执 JSON 里有没有 childSessionId」
  当作身份是否存在的判据。

这条事实保证四种场景身份一致：运行中、完成、刷新/重连、后端重启后回放。

## 派发身份最低门槛（2026-12-10）

- 可下钻的 Agent 卡必须至少有 `toolCallId` 或 `childSessionId`。
- 只有 `agentType` / `description` 的 `subagent_progress` 心跳不是派发卡；
  它只能补丁已有派发行的运行态，不能进入 Agent tab、名册或会话树。
- 无身份 `SUBAGENT` 行不生成预览入口；`ConversationRowView` 直接不渲染。
- 与 ZCode v4 的“裸行不生成下钻入口”一致；本仓库更严格：
  无身份 `SUBAGENT` 行整行不渲染，而不是显示一条不可点击的摘要。

## 会话级名册的最小身份占位（2026-12-14）

`state.subagents` 是会话级权威名册，可能包含当前时间线尚未加载到派发行、
或当前行窗口之外的子 Agent。前端 `mergeSubAgentProjection` 在名册里存在、
已加载行里暂时找不到时，用最小身份占位展示：

- 必带真实 `childSessionId` 作为下钻身份，可用 `toolCallId` / `agentId` 补展示身份；
- 展示名取 `running.title`，缺失时回退“子 Agent + childSessionId 后缀”；
- `hostChat` 只用于查找父卡，找不到时仍以名册条目合成只读详情卡，不因父卡不在
  当前 `chatList` 就判定身份缺失或清空条目；
- 展开/收起轨迹、加载更早轮次只补行，不得改变名册数量、顺序或入口可见性。

预览身份解析仍以 `(childSessionId, childRequestId)` 为一对；名册占位只能提供
`childSessionId` 与来源会话，不能伪造 `childRequestId` 或把不同来源拼成一对。
目录中无 `childSessionId` 的后台任务条目只展示状态/错误，不生成可点击的子会话预览。

## 宿主层门禁

身份解析统一在 `resolveAgentPreviewIdentity`，`AgentPreviewTab` 负责按
`previewIdentity.sourceSessionId` 读取对应会话时间线；空态判断在 `AgentDetailPanel`，
宿主不得提前短路：

- `ChatView.renderAgentTab` 不得因为「主会话 `chatList` 里扫不到父卡」就判定历史身份缺失；
  孙 Agent 的派发卡只存在于子会话，主会话本来就扫不到。
- 预览状态由 `resolveAgentPreviewState` 统一给出五态：

| 状态 | 条件 | UI 文案 |
|---|---|---|
| `READY` | 有身份，有轨迹或轨迹仍在读取 | 正常渲染 |
| `IDENTITY_PENDING` | 运行中，身份未到 | 正在建立子会话… |
| `NO_CHILD_SESSION` | 终态，派发在创建子会话前被拒绝 | 本次派发未创建子会话 |
| `IDENTITY_MISSING` | 终态，应有子会话但身份缺失 | 子会话身份缺失 |
| `NO_TRACE` | 有身份，但子会话没有可展示轨迹 | 该子 Agent 没有可用的独立会话轨迹 |

`NO_CHILD_SESSION` 只认显式启动前失败原因（同树存活上限、并发上限、父 run 停止、工具池为空等），
不能把子 Agent 自己的业务失败算成「未创建子会话」。
新契约的创建前拒绝返回 `status="failed"` 且不携带 `agentId` / `childSessionId` / `childRequestId`；
判定优先读结构化 `errorCode`（以及历史行可能存在的 `agentCreated=false`），两者都没有时才回退到错误文案匹配。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 来源会话优先于快照 | 从子会话下钻的孙 Agent 必须读子会话，而不是主会话 |
| 实时卡内容不进 tab 快照 | 避免详情面板停在打开瞬间 |
| 同一工具卡只解析一次父子身份 | 防止实时卡与兜底卡混拼 |
| 身份整对选取 | 不能跨候选拼 session/request |
| 来源作用域跟随身份候选 | 子身份不能配外层主会话的来源 |
| 身份以账本结构化列为准 | observation JSON 只做旧数据兜底 |
| 宿主不按当前会话扫描判缺失 | 子会话/孙 Agent 的卡不在宿主会话里 |
| progress 不产生派发身份 | progress-only 行不得进入 Agent 预览 |
| 无身份不生成卡片 | 没有 toolCallId/childSessionId 的 SUBAGENT 行不可点击 |

## 证据基线

- 代码基线：2026-11-30 工作区改动（未提交）
- 核对日期：2026-11-30
- 主要代码入口：
  - `ui/src/utils/chat/agentPreviewIdentity.ts`
  - `ui/src/utils/chat/agentPreviewState.ts`
  - `ui/src/components/ChatView/index.tsx`（`AgentPreviewTab`）
  - `ui/src/components/ActionView/workspaceFiles.ts`
  - `docs/architecture/session-preview-contract.md`
- 保护测试：
  - `ui/src/utils/chat/agentPreviewIdentity.test.ts`
  - `ui/src/utils/chat/agentPreviewState.test.ts`
  - `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
- 修改检查清单：
  - 是否仍按 `sourceSessionId` 读取来源会话？
  - 是否改变解析优先级？
  - 是否让低优先级来源覆盖快照？
  - 是否把实时内容写进 tab 快照？
  - 是否同时影响派发卡与会话树节点？

## 变更记录

- 2026-11-29：第 39 轮审计补充 Agent 预览身份快照。
- 2026-11-30：身份改为来源会话优先、快照兜底；新增五态空态模型与实时身份补发契约。
- 2026-12-08：身份候选整组绑定来源会话；嵌套下钻的 fallback 宿主改为当前来源子会话。
- 2026-12-10：派发卡增加稳定 DOM 身份属性；E2E 不再依赖可见文案定位嵌套 Agent。
- 2026-12-10：派发身份增加最低门槛；progress 心跳不再生成伪派发卡。
- 2026-12-10：启动前拒绝补充「单个 Agent 的直接子节点已达上限」，避免被误判为历史身份缺失。
- 2026-12-14：名册改为会话级权威投影；名册最小身份占位与预览身份解析边界分离，
  无 `childSessionId` 的后台任务不伪造可预览子会话。
