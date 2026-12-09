---
title: 运行中历史合并与预览统一契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-08
verified_commit: 86e17304
scope: ui session bootstrap + history replay + live timeline + preview
source_zread:
supersedes:
superseded_by:
---

# 运行中历史合并与预览统一契约

## 它解决什么问题

运行中会话的历史页、实时 SSE、Bootstrap 内联回放和会话预览可能同时提供同一轮 run 的轨迹。本文说明前端如何判断“哪份轨迹更完整”、如何合并历史与实时项，以及如何避免半截控制流快照覆盖已经落库的 canonical 轨迹。

## 适用范围

- 会话切换后从 Bootstrap 恢复正在运行的 run。
- 历史分页加载与实时 run timeline 同时存在。
- 会话预览、子 Agent 详情面板的主会话 / 子会话轨迹判断。
- 旧 run 的 `replayFrames` 与新 run 的 `timelineItems` 兼容。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/utils/chat/sessionTrace.ts`
  - `ui/src/utils/timeline/mergeTimelineItems.ts`
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/pages/Home/sessionBootstrap.ts`
  - `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/utils/sessionPaging.ts`
- 保护测试：
  - `ui/src/utils/chat/sessionTrace.test.ts`
  - `ui/src/utils/timeline/mergeTimelineItems.test.ts`
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/protocol/rows.test.ts`
- 已知漂移：
  - `docs/plans/active/2026-11-29-ocr-all-dimensions-root-cause-repair-plan.md` 曾把 `sessionTrace` helper 列为“未使用”，当前代码已经在 `ChatView` 与 `AgentDetailPanel` 中使用。

## 当前系统怎么做

### 轨迹可展示性判断

`hasRenderableSessionTrace` 判断一轮 `CHAT.ChatItem` 是否包含可展示事实：任务轨迹、子 Agent 任务组、结论、思考、响应、文件或 `replayAvailable`。它用于主会话、会话预览和子 Agent 详情面板。

`countRenderableSessionTrace` 统计可展示事实数量。任务按 `messageId`、`id` 或 `toolCallId` 形成身份键，同一个任务同时出现在 `tasks` 和 `multiAgent.tasks` 时只计一次；`thought`、`response`、`conclusion`、`files` 各计一次。它只做“多/少”比较，不承担排序语义。

这套判断解决的是“半截 canonical 覆盖”：控制流快照可能有对象但内容为空，不能因为对象存在就替换已经更完整的回放轨迹。

### 历史与实时合并

`mergeTimelineItems(history, live)` 以历史 timeline 建立底稿，再把实时项通过 `TimelineStore` upsert 进来：

- 历史项在前，实时新项在后。
- 同 `itemId` 按 `seq` / 状态幂等升级，不产生重复步骤。
- 实时为空时不能丢掉已加载历史。
- 历史晚到时不能把已 COMPLETED 的实时项改回 RUNNING。
- `live.items` 是 `useRunTimeline` 已经累积后的完整视图，不是待拼接的增量；
  合并到历史底稿时必须按 `contentMode=snapshot` 覆盖，重复合并不产生重复正文。
- 正文合并只认 `contentMode`：live 增量帧为 `append`，committed 快照为
  `snapshot`。禁止用文本前缀/后缀判断增量。

`mergeRunTimelineSource(history, live)` 在 timeline 合并之上处理 run 级状态：

- `status` 取“更终态”的一方，避免历史响应晚到把 SUCCESS 改回 RUNNING。
- 有 `items` 时不再保留 `replayFrames`，避免两套事实并存。
- 只有完全没有 canonical items 时，才保留 `replayFrames` 作为旧 run 的只读兼容来源。
- `loaded` 只要历史、实时或 items 任一存在就为真。
- 取消类终态（`CANCELLED` / `STOPPED`）和 `tool_result.status=cancelled` 必须
  优先于子会话 live 视图里的旧 `RUNNING`；父 run 停止后，子 Agent 详情的
  Bash / Agent 行不能继续按运行中展示。

### Bootstrap 与分页边界

会话切换到正在运行的 session 时，`sessionBootstrap.ts` 会把 Bootstrap 内联回放里的 replay 合并进会话，覆盖所有 pending replay，包括 RUNNING run。不能只补已完成 run，否则运行中会话在首屏会缺历史步骤。

历史拉取使用 `SESSION_HISTORY_PAGE_SIZE = 20`。`useConversationProjection.ts` 对分页
结果按 `rowId` 合并，并用服务端快照的 `seq/serverSeq` 处理同一 run 的多次来源更新。

### 预览统一

`SessionTimelinePreview` 使用 canonical timeline 渲染预览，并在切换会话时恢复滚动位置。`ChatView` 和 `AgentDetailPanel` 统一使用 `hasRenderableSessionTrace` / `countRenderableSessionTrace` 判断是否需要展示或是否允许替换轨迹，避免主会话预览与子 Agent 预览采用不同标准。

## 关键不变量

- `replayFrames` 是旧 run 的兼容读路径，不是新 run 的并行真相源。
- 历史响应晚到不能改变更终态的 run 状态。
- 半截控制流快照不能覆盖更完整的 canonical 轨迹。
- 同一 `itemId` 只能有一条时间线项。
- 同一 `itemId` 的累计正文只能保留一份；live 视图跨源合并必须幂等。
- 同一 `llmInvocationId` 的中间轮正文跨实时流 / 账本回放只能保留一份；
  不能因为 provider `messageId` 与 canonical `react:<round>` 不同而重复封口。
- 取消类工具行统一显示“已停止”；停止原因放在提示里，不能把取消行降级为失败。
- Bootstrap 恢复必须覆盖 RUNNING run 的 pending replay。
- 主会话、会话预览、子 Agent 详情共用同一套可展示轨迹判断。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 只看对象是否存在 | 空壳 chat 覆盖完整回放 | 用 `hasRenderableSessionTrace` 和计数比较 |
| 历史晚到 | SUCCESS 变回 RUNNING | `pickRunStatus` 取更终态 |
| 实时流断线 | 只剩连接后的新步骤 | 历史 timeline 建立底稿，实时项追加 |
| 重复 itemId | 时间线出现重复工具卡 | TimelineStore 幂等 upsert |
| 实时视图重复合并 | 助手正文越来越长、最后才收敛 | live 视图按 `snapshot` 覆盖，不 append |
| 实时流与回放 messageId 不同 | 同一轮助手正文在时间线出现两次 | 按 `llmInvocationId` + 正文去重，messageId 仅作兼容身份 |
| 父停止后子详情仍显示运行中 | 子会话 live 快照停在旧 RUNNING | 以账本 STOPPED / cancelled 工具行为准，终态回放刷新后投影为“已停止” |
| 只恢复已完成 run | 运行中会话首屏缺历史 | Bootstrap 覆盖所有 pending replay |
| 新旧轨迹并存 | 同一轮同时读 items 与 replayFrames | 有 items 时丢弃 replayFrames |

## 修改检查清单

- 是否改变 `hasRenderableSessionTrace` 的可展示事实范围？
- 是否改变 `countRenderableSessionTrace` 的身份键或去重规则？
- 是否保持历史在前、实时追加的顺序？
- 是否保持同 `itemId` 幂等升级？
- 是否保持 `contentMode=append/snapshot` 的正文语义，且跨源合并仍幂等？
- 是否保持 run 状态“更终态优先”？
- 是否同步更新 `sessionTrace.test.ts`、`mergeTimelineItems.test.ts`、
  `conversationProjectionStore.test.ts`、`conversation/protocol/rows.test.ts`？
- 是否同步更新会话预览与子 Agent 面板的轨迹判断？

## 相关文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-preview-contract.md`
- `docs/architecture/session-bootstrap-recovery-contract.md`
- `docs/architecture/live-timeline-envelope-adapter.md`
