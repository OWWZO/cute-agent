---
title: ChatView 与流式层职责拆分计划
type: plan
status: active
owner: wwz
created: 2026-12-11
last_reviewed: 2026-12-11
scope: ui + docs
supersedes:
superseded_by:
---

# ChatView 与流式层职责拆分计划

日期：2026-12-11

关联文档：

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/timeline-render-contract.md`
- `docs/plans/active/2026-12-11-typed-view-and-frame-contract-plan.md`
- `docs/reference/test-suite-map.md`

## 1. 问题与证据

当前前端不是“组件太大”一个问题，而是三类职责混在同一个闭包里：

1. **接线**：tab 打开、文件预览、Agent 预览、工作区收起/展开。
2. **派生**：会话文件、产物清单、名册、任务清单的缓存与去重。
3. **协议**：发送、跟随、重连、命令 ACK、HITL 恢复、停止/撤销。

实测体量（2026-12-11）：

| 文件 | 行数 | 主要职责 |
| --- | ---: | --- |
| `ui/src/components/ChatView/useConversationStream.ts` | 3582 | 提交、跟随、重连、replay、HITL、后台唤醒、停止 |
| `ui/src/components/ChatView/index.tsx` | 2869 | 布局、tab 意图、文件缓存、composer、三种 tab 渲染 |
| `ui/src/components/ActionView/ActionView.tsx` | 1418 | tab 管理器、工作区首页、任务/会话预览 |
| `ui/src/pages/Home/index.tsx` | 1697 | 会话切换与页面接线（已抽出 featured/files/tree） |

`useConversationStream.ts` 内部有三个巨型闭包：

- `sendMessage`：约 765 行（2693–3458）
- `followActiveRun`：约 690 行（1131–1821）
- `resumeHitlRun`：约 484 行（2081–2565）

ZCode 的容器也不小（`SessionPane.tsx` 4834 行、`ConversationRowView.tsx`
2125 行），它靠的不是消灭大文件，而是：

- 协议行（`ConversationRow` / `ToolCallRow`）是唯一事实；
- 右侧 tab 只存身份（`parentSessionId / childSessionId / toolCallId`）；
- 纯逻辑（投影、分组、滚动锚点、命令队列）单独成文件；
- 行级适配是纯函数，组件不自己读全局 store。

因此本计划不推倒重写，只做“职责搬家 + 类型收口”，视觉零变化。

## 2. 目标与非目标

### 2.1 目标

- `ChatView/index.tsx` 降到 1800 行以内，只保留布局与接线。
- `useConversationStream.ts` 按“命令 / 跟随 / HITL / 传输”拆开，对外 API 不变。
- 工作区 tab 意图从 8 个 `pending*` 状态收敛为一个判别联合。
- 任务预览 tab 只存 `{sessionId, rowId}`，内容按行身份回投影读取。
- 每步都有测试或类型护栏，不改变用户可见行为。

### 2.2 非目标

- 不改视觉语言、布局、动效、文案。
- 不改后端协议版本，不新增表。
- 不引入 zod 或第二套 schema。
- 不一次性删除 `CHAT.Task` 适配层；它是最后一步。
- 不做“为了行数而拆”的纯搬运；每个新文件必须有单一职责和明确输入输出。

## 3. 实施阶段

### R0 基线与护栏

- 记录当前基线：`vitest` 254 文件 / 2119 用例、`tsc -b`、eslint 0 error。
- 每阶段结束都重跑同样四项：`tsc -b`、`vitest run`、改动文件 eslint、
  `scripts/check-docs.ps1`。
- 任何阶段导致视觉或行为变化，先回退该阶段，不继续叠加。

### R1 ChatView 纯辅助与会话文件缓存

目标：先把“不依赖组件状态机”的部分搬出去。

- 新增 `ChatView/sessionFiles.ts`：
  - `getFileSnapshot`
  - `getSessionFileTaskSnapshot`
  - `sameStringList`
  - `findTaskByStableKey`
  - `collectRunPeerTasks`
- 新增 `ChatView/useSessionFileTasks.ts`：
  - 输入：`workspaceSessionKey`、`visibleChatList`、`taskList`、
    `deferredChatList`、`sessionWorkspaceFiles`、`sessionWorkspaceFilesLoaded`
  - 输出：`sessionFileTasks`、`sessionArtifactFiles`
  - 保留现有的按会话清缓存、按任务引用缓存快照、同快照返回旧数组。
- `ChatView` 只保留 `onTaskListChange` 的 effect 和渲染。

验收：

- `ChatView/index.tsx` 减少约 250–300 行。
- `workspaceFiles.test.ts`、`useSessionWorkspaceFiles.test.tsx`、
  `ChatView/layout.test.tsx` 全绿。
- 文件列表、产物预览、相对路径解析行为不变。

风险：低。缓存键写错会导致列表抖动，必须保留 `conversationId` 重置逻辑。

### R2 工作区 tab 意图收口

目标：把“想开什么 tab”从 8 个并列状态收敛成一个请求对象。

- 新增 `ChatView/workspaceTabIntents.ts`：
  - `WorkspaceOpenIntent` 判别联合：`file / source / agent / agentDirectory /
    session / workspaceHome / task / desktop`
  - `workspaceIntentKey(intent)` 与 `consumeIntent` 纯函数。
- 新增 `ChatView/useWorkspaceTabIntents.ts`：
  - 管理 `ownerSessionKey` + 当前 intent + `reset` / `open` / `consume`。
  - 保留“切会话后旧意图不生效”的现有语义。
- `ChatView` 的 `pendingPreviewFile / pendingSourceTab / pendingAgentTab / ...`
  改为通过 hook 读取；ActionView 入参形状不变。

验收：

- 主会话、左侧会话树、右侧面板、嵌套孙 Agent 四入口打开行为不变。
- `layout.test.tsx`、`SubAgentsPanel.test.tsx`、`SessionTimelinePreview.test.tsx` 全绿。

风险：中。tab 挂载时序（ActionView 未挂载时暂存）必须逐条对照现有 effect。

### R3 useConversationStream 拆分

目标：把 3582 行按协议职责拆开，对外返回值不变。

- `stream/sessionRuntime.ts`：所有共享 ref 收成一个 `SessionRuntime` 对象
  （当前 16 个 ref 中的会话级状态）。
- `stream/useCommandSender.ts`：`sendMessage`、`injectActiveRun`、
  `stopActiveRun`、`undoLastUserTurn`、`regenerateLastMessage`。
- `stream/useRunFollower.ts`：`followActiveRun`、`scheduleFollowReconnect`、
  `requestRunReplay`、`applyTerminalRunReplay`。
- `stream/useHitlResume.ts`：`resumeHitlRun`、`resumeAskUserRun`、
  `resumePlanApprovalRun`、`resumeDesktopControlRun`。
- `useConversationStream.ts` 只做组合与返回，保持导出签名不变。

验收：

- 现有 `useConversationStream.test.ts`（616 行）、
  `useConversationStreamWakeFailed.test.tsx` 不改断言即可通过。
- 发送、停止、注入、HITL 恢复、后台唤醒、断线重连行为不变。

风险：高。必须先抽共享 runtime，再逐个搬闭包；禁止在搬家的同时改逻辑。

### R4 ActionView 侧栏模型

目标：把 tab 管理从组件状态机变成纯模型。

- 新增 `ActionView/workspaceTabs.ts`：tab 增删改、稳定 key、前台历史、
  同 key 聚焦、关闭后回退，全部纯函数。
- `ActionView.tsx` 只保留 JSX、ref 和事件接线。
- 8 个 `pending*` props 合并为 `openIntent`。

验收：

- `ActionView` 相关测试全绿；tab 切换、关闭、恢复、移动端收起行为不变。

风险：中。tab 前台历史与“自动跟随不抢焦点”是两套规则，不能合并。

### R5 A4 第二半：任务预览按行身份读取

目标：任务 tab 不再携带任务快照，面板读强类型行 payload。

- `WorkspaceTaskTab` 从 `{taskKey, fallbackTask}` 改为
  `{sessionId, rowId, fallbackFile?}`。
- 新增 `conversation/rowsIndex.ts`：从投影 turns 建 `rowId -> ConversationRow`
  索引，供任务预览、Agent 预览、文件预览共用。
- `panelTaskModel` 新增 `fromConversationRow(row)` 入口；旧 `CHAT.Task`
  入口只保留给尚未迁移的 Home 历史任务。
- 卡片和面板读同一条行，不再出现“卡片有内容、面板没有”。

验收：

- 工具卡点开、刷新、运行中、子 Agent、三层嵌套、HITL 六种入口内容一致。
- 无“该文件不在会话产物中”“历史身份缺失”“空白面板”。

风险：中高。必须先保证行索引覆盖实时尾行与已加载历史窗口。

### R6 清理

- 删除 `resolveTaskFields` 恒等函数与剩余局部 `resultMap` 命名。
- 删除 R5 后不再使用的 `CHAT.Task` 面板适配。
- 更新 `docs/reference/test-suite-map.md`、`frontend-architecture.md`、
  `timeline-render-contract.md`。

## 4. 验证矩阵

每个阶段至少跑：

```powershell
cd ui
pnpm exec tsc -b
pnpm exec vitest run
pnpm exec eslint --no-warn-ignored <changed files>
```

```powershell
powershell -NoProfile -File scripts/check-docs.ps1
```

R2、R3、R5 额外做真实浏览器回归：

- 新建会话发第一条消息；
- 派发子 Agent，子 Agent 再派发孙 Agent；
- 主会话卡 / 顶部智能体列表 / 左侧会话树 / 右侧嵌套面板四入口；
- 运行中刷新、HITL 待确认刷新、停止后刷新；
- 长会话向上翻页。

## 5. 回滚策略

- 每个阶段是独立提交单元；失败只回退该阶段文件。
- R3 保留原 `useConversationStream.ts` 的导出签名，必要时可把拆出的 hook
  内联回去，不改调用方。
- R5 保留旧任务预览入口直到真实浏览器验收通过，再删除。

## 6. 实施进度

### 2026-12-11 · R1 完成

- 新增 `ChatView/sessionFiles.ts`：稳定身份查找、任务/文件快照、同轮 peer 任务。
- 新增 `ChatView/useSessionFileTasks.ts`：会话文件任务与产物表的两级缓存。
- `ChatView/index.tsx` 从 2869 行降到 2565 行；文件列表、产物预览、
  相对路径解析行为不变。

### 2026-12-11 · R2 完成

- 新增 `ChatView/workspaceTabIntents.ts`：`WorkspaceOpenIntent` 判别联合，
  同一时刻只允许一个待打开意图；切会话后旧意图自动失效。
- `ChatView/index.tsx` 从 2565 行降到 2441 行；8 个并列 `pending*` 状态删除。
- ActionView 的入参形状保持不变，tab 挂载时序与消费语义不变。

### 2026-12-11 · R3 第一刀完成（纯状态函数）

- 新增 `ChatView/stream/streamStateHelpers.ts`：草稿控制器、停止收口、
  guard error、控制流建连判定、wake_failed 快照选择等纯函数。
- `useConversationStream.ts` 从 3582 行降到 3370 行；通过 re-export 保持
  既有测试与调用方导入路径不变。
- 三个巨型闭包（`sendMessage` / `followActiveRun` / `resumeHitlRun`）尚未搬出：
  它们与 16 个 ref、事件处理器、重连计时器互相引用，必须单独一批做，
  并且要配真实浏览器回归。当前先保留行为不变。

验证：`tsc -b` 通过；`vitest` 全量通过；改动文件 eslint 0 error。
