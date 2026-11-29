---
title: 前端架构与状态流
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: ui/src + services + hooks + timeline
source_zread:
supersedes:
superseded_by:
---

Turn 分组、续跑 / 后台唤醒合并、导航轨和工作时长口径见 `docs/architecture/turn-grouping-and-navigation-contract.md`。

# 前端架构与状态流

## 它解决什么问题

本文说明前端不是简单的“接口展示层”，而是一个流式事件投影系统：它同时接收提交响应、会话观察流、单 run 时间线流，再把三类数据合并成用户看到的对话、任务卡、工作区和运行阶段。

## 当前系统怎么做

前端使用 React 19 + TypeScript + Vite。路由入口在 `ui/src/router/index.tsx`，页面通过 `React.lazy` 懒加载；`RequireAuth` 包住需要登录的主工作区。主界面是 `Home` / `ChatView`，核心状态集中在 `ChatView` 与流式 hook 中。

请求入口分为三类：

- 提交用户消息：`ui/src/services/agentRun.ts` 的 `submitAcceptedCommand` 走 ingress 协议，带 `X-Device-Id`、ingress version、`Authorization`。409 表示已有 run，会把消息改投为指导。
- 会话观察流：`buildAgentSessionStreamUrl` 按 `sessionId + lastEventSeq` 订阅会话级事件，负责跨 run 的连续观察。
- 单 run 时间线流：`buildRunTimelineStreamUrl` 按 `requestId + afterSeq` 订阅某次 run 的 timeline 增量。

## 模块边界

- `ui/src/router/`：路由与登录守卫。
- `ui/src/pages/`：页面级组合，主要是 `Home`、`WorkspaceMRag`、`TaskReview`、管理页。
- `ui/src/components/ChatView/`：主对话提交、观察流、前台状态判断、HITL 交互。
- `ui/src/components/Dialogue/`：时间线渲染、工具卡、子智能体卡、最终答案区。
- `ui/src/components/ActionPanel/`：右侧工作区，承载文件、HTML、PDF、PPTX、代码预览。
- `ui/src/hooks/`：session timeline、run timeline、流式文本等 hook。
- `ui/src/services/`：HTTP 与 SSE 入口，包含鉴权刷新、设备 ID、可信 origin 校验。
- `ui/src/utils/chat.ts` 与 `ui/src/utils/conversationHistory.ts`：实时事件投影与历史回放投影。
- `ui/src/utils/timeline/`：canonical timeline 的状态、终态判断与合并辅助。

## 主调用链

1. 用户在 `ChatView` 提交输入。
2. `ui/src/services/agentRun.ts` 校验 URL origin 后 POST 到 ingress 接口。
3. 成功后取得 `sessionId` / `requestId`，`useConversationStream` 建立或复用会话观察流。
4. 若前端需要 run 级精确时间线，`buildRunTimelineStreamUrl` 再订阅 `requestId` 的 timeline 流。
5. 事件进入 `ui/src/utils/chat.ts` 的投影逻辑，形成 tool、task、thought、final answer、artifact 等卡片结构。
6. `streamState.ts` 判断当前处于 queued、thinking、working、crafting、settling、idle 或 waiting input，并决定是否展示右侧工作区。
7. `Timeline.tsx` / `AgentStepTimeline.tsx` 负责把投影结果渲染成用户可见时间线。
8. 刷新或切换会话时，`conversationHistory.ts` 用 ledger / replay 数据重建 chat，但不能覆盖本地已经流式到达的 RUNNING 内容。

## 数据流 / 状态流

前端有三套容易混淆的状态：

- **提交态**：请求是否成功、是否 409、是否需要把消息改投为当前 run 的指导。
- **观察态**：session stream 持续推送的事件序列，用 `lastEventSeq` 增量推进。
- **渲染态**：chat 数组、任务卡、工具卡、时间线项、右侧工作区可见性、前台 loading。

关键不变量是：控制流由 `useConversationStream` 管，可见轨迹以 canonical timeline 为准。`ChatView` 中已有注释明确说明，不能再单独用 `useRunTimeline` 的实时片段覆盖整条 session 轨迹。

## 关键不变量

- 非可信 origin 不能提交 Agent 请求。
- 401 时先刷新 access token，再重试；失败后清理 auth session 并广播过期事件。
- `WAITING_INPUT` 不等于运行结束，不能自动建立新的观察流或抢占工作区。
- 主结论已出但 run 仍在收口时，时间线仍可保持 live，但前台转圈应逐步收敛。
- RUNNING replay 不能覆盖本地已有实时内容；终态 replay 可以按账本完整替换。
- 子事件必须按 `parentToolUseId` / `toolCallId` 挂到父卡，不能在并行子 Agent 时串卡。
- `tool_call` 只作为结构化事件，不应无产物时打开右侧工作区。
- 历史会话从 summary / replay 重建时，要保留文件卡片、结论文本与 run duration。

## 已知偏差

- `ui/src/pages/ToolCatalog/openCliCatalog.generated.ts` 是生成物，不应人工维护。
- `ui/dist-doc/` 是构建产物，不应作为源码入口。
- 前端源码文件数量大，但真正需要优先维护的是 `ChatView`、`Dialogue`、`services`、`hooks`、`utils/timeline` 这几组。
- 有相当多行为约束靠测试固化，而不是单独的说明文档；修改时应先看对应测试名。

## 相关决策

- canonical timeline 优先于临时 run 片段。
- 实时流与历史回放共用投影语义，避免同一批事件在两种路径下呈现不同结构。
- 工作区是否打开由工具结果是否有产物决定，而不是只由事件类型决定。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/router/index.tsx`
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/components/ChatView/streamState.ts`
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/components/Dialogue/Timeline.tsx`
  - `ui/src/services/agentRun.ts`
  - `ui/src/utils/chat.ts`
  - `ui/src/utils/conversationHistory.ts`
- 保护测试：
  - `ui/src/components/ChatView/streamState.test.ts`
  - `ui/src/utils/chat.test.ts`
  - `ui/src/utils/conversationHistory.test.ts`
  - `ui/src/router/routes.test.ts`
- 修改检查清单：
  - 是否同时影响实时流与历史回放？
  - 是否改变 `sessionId` / `requestId` / `lastEventSeq` / `afterSeq` 的语义？
  - 是否改变前台 loading 或工作区自动打开规则？
  - 是否影响子 Agent 卡片嵌套稳定性？
  - 是否跑过对应 vitest 测试？
