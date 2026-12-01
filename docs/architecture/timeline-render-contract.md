---
title: 智能体时间线渲染契约
type: reference
status: active
owner: wwz
created: 2026-11-19
last_reviewed: 2026-11-30
verified_commit: 86e17304
scope: trigger + case + domain + ui
source_zread:
supersedes:
superseded_by:
---

# 智能体时间线渲染契约

> 适用版本：`timeline.v1`  
> 更新时间：2026-11-19

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/utils/chat/timelineFrameProjection.ts`
  - `ui/src/hooks/useSessionTimeline.ts`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
- 关键数据表 / 事件字段：`eventId`、`itemId`、`seq`、`status`、`contentMode`
- 保护测试：
  - `ui/src/utils/chat/timelineFrameProjection.test.ts`
  - `ui/src/utils/chat/agentEventProjection.test.ts`
- 已知漂移：前端调试面板只在 `VITE_TIMELINE_DEBUG=1` 或 URL 参数下启用，生产不保留诊断事件。

## 1. 单一事实源

Agent 的运行事实按以下顺序进入前端：

```text
Execution Ledger / live SSE
        ↓
TimelinePatch v1
        ↓
TimelineStore（唯一 reducer）
        ↓
ChatItem / tasks selector
        ↓
React Timeline
```

- 实时 SSE 与历史 replay 必须表达同一份 `itemId`、`seq`、`status` 和正文语义。
- React 身份只能来自 `itemId`（兼容旧数据时来自规范化适配器生成的稳定 ID）。
- `tasks` 只允许作为由 timeline facts 派生的 selector 结果，不能成为第二套事实源。

## 2. 时间线补丁写入规则

| 字段 | 规则 |
| --- | --- |
| `eventId` | 同一事件只能应用一次 |
| `itemId` | 同一逻辑卡片的稳定身份 |
| `seq` | 同一 `itemId` 不允许旧序号覆盖新序号 |
| `operation` | 显式使用 `upsert/append/replace/status/remove` |
| `contentMode` | 正文必须明确 `append/replace/snapshot` |
| `status` | 终态不得静默回退到 `RUNNING` |

禁止：

- 用 `messageTime`、数组下标、当前 query 数量或 loading 状态作为 key。
- 用文本 `startsWith/endsWith` 猜测报告是增量还是快照。
- 在 UI 组件里再次推断 Deep Research 阶段。
- 为同一逻辑卡片在不同链路生成不同 `itemId`。

### 2.1 正文合并语义

`agent_stream` / `tool_thought` / `llm_reasoning` 的正文必须由 `contentMode` 明确描述，
不能由消费方按文本内容猜测：

| 来源 | `contentMode` | `delta` 含义 | `TimelineStore` 行为 |
| --- | --- | --- | --- |
| live SSE（`transient=true`） | `append` | 本帧新增文本 | 追加到上一版 |
| 账本回放 / committed snapshot | `snapshot` | 截至该帧的完整正文 | 直接替换 |
| 旧协议无 `contentMode` | 由 `transient` 推导 | live=true 按 `append`，其余按 `snapshot` | 同上 |

- `TimelineStore` 是唯一正文合并点；committed 快照永远不能走追加分支。
- `mergeTimelineItems` 合并 live 视图时按 `snapshot` 覆盖：`live.items` 是
  `useRunTimeline` 已经累积后的完整视图，不是待拼接的增量。
- `timelineItemsToReplayFrames` 必须使用 `TimelineStore` 合并后的
  `responseAll || delta`；不能因为 `eventType` 已收口就退回单帧 `payload.eventData` 快照。
- Run timeline 服务端发送 committed snapshot 后，必须丢弃同一 item 已收口
  （`COMPLETED` / `FAILED` / `CANCELLED`）的 live 缓冲帧，避免快照与增量各投递一次。
- 中间轮 `agent_stream` 封口时，身份不能只认 provider `messageId`：旧实时会话流与
  canonical 回放可能分别使用 `b9b...` 与 `react:<round>`。同一 `llmInvocationId`
  且正文完全一致时视为同一条；同一轮正文不同时仍保留为两条，避免误合并。

## 3. 深度研究

Deep Research 是一个工具下的多阶段工作流：

```text
tool:{toolCallId}
  ├─ query:{stableQueryKey}
  ├─ chapter:{chapterId}
  └─ report
```

- `extend/search/chapter_summary` 更新同一 research 卡片集合。
- `report` 也保留在同一张时间线卡片树里，不切换到第二套工具组件；卡片点击后
  才进入右侧 Markdown/文件工作区。
- 报告未产出 artifact 时，复用 ActionPanel 的 Markdown renderer。
- 报告已产出 artifact 时，复用统一文件预览链路。
- 运行中的阶段快照必须写入 Execution Ledger 的 Deep Research 输出表；
  刷新后优先从同一份 typed stages 恢复。
- 运行中写入的阶段快照不得把 report 提前标记为 final；只有最终帧才能切换终态。

## 4. 思考过程

- 思考块只消费 `reasoning` item 事实。
- 一次 run 未结束时，不因 token 级短暂停顿自动收起。
- 时间线动画使用 `isTimelineRunLive()`，不复用“父循环是否还能 inject”的结论；
  终答已出现但 run 仍在收口时，思考块保持稳定。
- 用户手动折叠后，本轮后续更新不得强制展开。

## 5. 子智能体

子 Agent 详情按以下状态区分：

- `starting`：父卡有 agentId，但 childSessionId 尚未建立。
- `loading_trace`：childSessionId / childRequestId 已知，轨迹仍在读取。
- `live`：已收到实时或历史轨迹。
- `completed_empty`：子 run 已终态，且确认没有可见轨迹。
- `failed`：读取失败，且不能伪装成空轨迹。

要求：

- 子 run 初始化完成前不得广播 `subagent_start`。
- 子 run 必须同时登记 live projection 和 active run。
- 父卡只有 `childSessionId`、历史索引尚未写回时，也必须先显示“正在读取轨迹”，
  给索引一个发现窗口；不能立即进入 `completed_empty`。
- 同一 childSessionId 的旧投影不得与新 run 同时向观察者回放。

### 5.1 会话级读取边界

- 子会话事件可能同时带父会话的 `parentToolUseId`；读取子会话时必须剥离外部父链，
  否则父卡不存在，事件会被挂起后丢弃。
- `isolatedSession` 必须由 `sessionId`（`sub_` 前缀）在投影入口统一派生，
  不能要求每个入口调用方自己记得传。
- 父 Agent 工具回放优先从账本结构化列 `child_session_id` / `child_request_id` 投影身份；
  列为空时才解析已持久化的 observation JSON 兜底，禁止从自由文本猜身份。
- 本端刚发起、仍为 `RUNNING` 的 run 不抢跑 replay；进入终态后补一次完整回放。
- 该 run 正在回放时进入终态，只能登记「待补」；回放结束后必须强制再拉一次，
  单 run 回放与页面级批量回放都要消费这个标记，否则终态快照会被固定下来。

## 6. 观测

开发环境设置 `VITE_TIMELINE_DEBUG=1` 或 URL 加 `?timelineDebug=1` 后显示
Timeline 调试面板，记录：

- duplicate event
- illegal transition
- itemId churn
- unknown stage
- replay/live diff

生产环境不保留诊断事件，避免无界内存增长。
