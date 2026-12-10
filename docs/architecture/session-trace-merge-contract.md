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
- 历史分页加载与实时会话行流同时存在。
- 会话预览、子 Agent 详情面板的主会话 / 子会话轨迹判断。
- 旧 run 的 `replayFrames` 与新 run 的 `timelineItems` 兼容。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/pages/Home/sessionBootstrap.ts`
  - `ui/src/components/Dialogue/SessionTimelinePreview.tsx`
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/utils/sessionPaging.ts`
- 保护测试：
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/protocol/rows.test.ts`
- 已知漂移：
  - 旧的 `sessionTrace` helper 已在 2026-12-09 删除；轨迹是否存在改由 canonical 行集合判断。

## 当前系统怎么做

### 轨迹可展示性判断

轨迹是否存在只认 canonical 行：`SessionProjection` 返回的 `ConversationRow`
集合非空即可展示，轮次由服务端 `turnId` 分组。主会话、会话预览和子 Agent
详情面板都消费同一份行集合，不再调用旧的 `hasRenderableSessionTrace` /
`countRenderableSessionTrace` 比较控制流快照和回放谁更完整。

投影未就绪时用本地“待发送轮”占位；投影到达后整体替换，避免半截控制流快照
覆盖已经落库的行。

### 历史与实时合并

当前没有独立的 run timeline live 视图。历史分页与实时行都进入 per-session
`conversationProjectionStore`：

- 建连时 `ConversationSnapshot` 整体替换 tail；之后只应用 `seq == 本地 seq + 1` 的 delta。
- 更早分页只按 `rowId` 合并，不能把更早页当成整体快照，也不能回退实时行状态。
- 正文合并由服务端 `contentMode` 决定：实时增量是 `append`，committed 快照是
  `snapshot`；禁止用文本前缀/后缀猜增量。
- 行终态单向锁；历史响应晚到不能把已 COMPLETED 的行改回 RUNNING。
- 取消类终态（`CANCELLED` / `STOPPED`）优先于旧 RUNNING；父 run 停止后，
  子 Agent 详情里的 Bash / Agent 行不能继续按运行中展示。

### Bootstrap 与分页边界

会话打开与历史翻页先建“控制壳”（摘要页）：普通会话不再逐 run 补 replay，
可见轨迹完全由 `conversationProjectionStore` 的 canonical 行提供；摘要壳只承担
停止、HITL、计时和文件刷新需要的事实。集群会话仍沿用旧任务树，
`sessionBootstrap.ts` 会继续把回放合并进会话。

历史拉取使用 `SESSION_HISTORY_PAGE_SIZE = 20`。`useConversationProjection.ts` 对分页
结果按 `rowId` 合并，并用服务端快照的 `seq/serverSeq` 处理同一 run 的多次来源更新。

### 预览统一

`SessionTimelinePreview` 与 `AgentDetailPanel` 都通过 `SessionPane` 渲染 canonical 行，
并在切换会话时恢复滚动位置。是否存在轨迹只由 `conversationProjectionStore` 的行集合判断，
不存在“主会话一套、子 Agent 一套”的可展示性比较。

## 关键不变量

- `replayFrames` 是旧 run 的兼容读路径，不是新 run 的并行真相源。
- 历史响应晚到不能改变更终态的 run 状态。
- 半截控制流快照不能覆盖更完整的 canonical 轨迹。
- 同一 `itemId` 只能有一条时间线项。
- 同一 `itemId` 的累计正文只能保留一份；live 视图跨源合并必须幂等。
- 同一 `llmInvocationId` 的中间轮正文跨实时流 / 账本回放只能保留一份；
  不能因为 provider `messageId` 与 canonical `react:<round>` 不同而重复封口。
- 取消类工具行统一显示“已停止”；停止原因放在提示里，不能把取消行降级为失败。
- 普通会话打开/翻页不得同步等待逐 run replay；轨迹只认 canonical 行。
  集群会话保留回放补齐。
- 主会话、会话预览、子 Agent 详情共用同一套可展示轨迹判断。

## 失败模式

| 失败模式 | 表现 | 处理 |
|---|---|---|
| 只看控制流快照 | 空壳 chat 覆盖 canonical 行 | 展示只认行集合，控制流只负责状态与命令 |
| 历史晚到 | SUCCESS 变回 RUNNING | 行状态单向锁，终态不接受回退 |
| 实时流断线 | 只剩连接后的新步骤 | 历史 timeline 建立底稿，实时项追加 |
| 重复 itemId | 时间线出现重复工具卡 | TimelineStore 幂等 upsert |
| 实时视图重复合并 | 助手正文越来越长、最后才收敛 | live 视图按 `snapshot` 覆盖，不 append |
| 实时流与回放 messageId 不同 | 同一轮助手正文在时间线出现两次 | 按 `llmInvocationId` + 正文去重，messageId 仅作兼容身份 |
| 父停止后子详情仍显示运行中 | 子会话 live 快照停在旧 RUNNING | 以账本 STOPPED / cancelled 工具行为准，终态回放刷新后投影为“已停止” |
| 会话打开逐 run 补回放 | 首屏被 N 次 replay 往返拖慢 | 普通会话只建摘要壳，轨迹由行投影提供 |
| 新旧轨迹并存 | 同一轮同时读 items 与 replayFrames | 有 items 时丢弃 replayFrames |

## 修改检查清单

- 是否改变 canonical 行集合的可展示判断？
- 是否保持历史在前、实时追加的顺序？
- 是否保持同 `itemId` 幂等升级？
- 是否保持 `contentMode=append/snapshot` 的正文语义，且跨源合并仍幂等？
- 是否保持 run 状态“更终态优先”？
- 是否同步更新 `buildTurnRenderUnits.test.ts`、
  `conversationProjectionStore.test.ts`、`conversation/protocol/rows.test.ts`？
- 是否同步更新会话预览与子 Agent 面板的轨迹判断？

## 相关文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/session-preview-contract.md`
- `docs/architecture/session-bootstrap-recovery-contract.md`
- `docs/architecture/live-timeline-envelope-adapter.md`
