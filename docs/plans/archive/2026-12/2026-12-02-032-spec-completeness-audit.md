---
title: 032 会话投影规格符合度审计与剩余修复计划
type: plan
status: active
owner: wwz
created: 2026-12-02
last_reviewed: 2026-12-02
superseded_by: plans/active/2026-12-09-conversation-architecture-status.md
scope: specs/032 + ui + trigger + case + domain
---

# 032 会话投影规格符合度审计与剩余修复计划

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

> **2026-12-09 更新**：本文是 12-02 的历史审计，其中 workspace 级 stream/command
> 方案后来已回撤，物化 row 表改为服务端内存投影。当前真实状态见
> `docs/plans/active/2026-12-09-conversation-architecture-status.md`。

## 背景与问题

`032-agent-conversation-projection` 已经引入 `ConversationRow`、snapshot/delta、
per-session projection store、workspace SSE、子 Agent 身份列和文件投影，但用户仍能看到
执行轨迹重复、刷新后丢失、子会话展开为空、嵌套 Agent 身份缺失和文件首次预览失败。

本次审计的目标不是证明“代码里有多少文件”，而是回答两个问题：

1. `specs/032-agent-conversation-projection/tasks.md` 的 119 项是否全部完成；
2. 当前生产主链是否真的只消费服务端 typed rows，并且实时、刷新、历史回放语义一致。

结论：**没有完成，不能按 032 已验收签字。**
`tasks.md` 的 T001–T119 仍全部未勾选；代码侧已有大量基座实现，但还存在结构性缺口和
尚未闭环的协议能力。审计初判大致处于“后端投影基座成形、前端主链适配半程”的状态。

## 已确认的风险与证据

| 级别 | 问题 | 证据 | 用户可见后果 |
|---|---|---|---|
| P0 | typed 时间线未成为主会话主渲染 | `ui/src/components/ChatView/index.tsx` 仍 `buildProjectionChatList -> groupChatsIntoTurns -> Dialogue`；`ui/src/app-shell/ProjectionSessionPane.tsx` 同样走适配；`ConversationTimeline` 只在 `FeaturedConversationDetail/view.tsx` 使用 | 新数据被旧展示模型二次分组/合并，重复和轮次边界问题会反复出现 |
| P0 | snapshot 与 delta 的去重语义不一致 | `conversationProjectionStore.ts` 原 snapshot 只按 `rowId` 覆盖；delta 已按 `assistantResponseId` 去重 | 刷新后可能把已经收敛的重复助手行重新带回 |
| P0 | `subagent_start` 到达时未立即清掉父工具行 | `ConversationRunProjector.promotedToolRowId` 原来只识别 `tool:*` itemId；`subagent_start` 的 itemId 是 `subagent:*` | 子 Agent 运行期间可能同时显示工具卡和子 Agent 卡，直到 `tool_result` 才收敛 |
| P0 | 建连快照后的缓冲 delta 可能被误丢 | `WorkspaceStreamService.subscribeConversation` 原来用持续增长的 `projection.getSeq()` 过滤缓冲帧 | 首屏 snapshot 与后续 delta 之间可能出现丢帧，表现为轨迹缺一段 |
| P1 | 断线重连没有发送 `logEpoch/seq` resume 游标 | `workspaceConnectionRegistry.ts` 能解析游标，但建立订阅时未把当前 projection 水位传回；服务端只能走 snapshot | 不会污染数据，但会重复全量恢复，长会话首屏和重复窗口风险增大 |
| P1 | `taskIndex` 契约存在但服务端固定不可用 | `WorkspaceStreamService` 的 `taskIndex` 分支返回 `PROJECTION_UNAVAILABLE`；`WorkspaceTaskProjection` 无生产调用 | 依赖任务索引的面板拿不到权威状态，只能继续读旧视图 |
| P1 | `queue` 命令契约存在但未实现 | `WorkspaceCommandController` 对 `queue` 返回 `UNSUPPORTED_COMMAND` | 队列编辑 UI 与实际提交能力不一致 |
| P1 | `plan` row 没有真实 payload 投影 | `ConversationRunProjector.payload` 无 `PLAN` 分支；`PlanProjector` 未被生产调用 | `todoPlan` 只能依赖 session state，plan row 是空壳 |
| 已修复 | Projection 缓存没有 owner 维度 | `SessionProjectionService.ensure` 命中缓存后直接返回；`ConversationProjectionRegistry` 只按 `sessionId` 索引 | `SessionProjection` 已记录 `ownerUserId`，命中缓存后重新核对；workspace conversation subscribe 对已落库 session 再验权 |
| 已修复 | 新会话的只读恢复入口仍要求会话已落库 | `AgentConversationHistoryController.bootstrap` 先调 `ensureExistingSessionAccessible`；只有文件投影对草稿做了特判 | bootstrap 在 `sessionExists == false` 时返回空成功壳；会话存在后仍走 owner 校验 |
| P1 | 长历史的 `hasOlder` 按行数而不是更早 run 判断 | `ConversationSnapshotBuilder` 只看当前 tail 行数 | 最近 run 行数不足时 `hasOlder=false`，更早 run 可能永远不展示 |
| P1 | 文件投影尚无初始扫描 readiness 与生命周期收口 | watcher 首扫异步，`WorkspaceFileProjectionService.snapshot` 可先返回空树；watcher/context 未看到统一 close 路径 | 刚写完文件首次预览仍可能短暂显示不存在，长期运行会积累 watcher |
| P1 | 历史身份只能保证新数据 | 旧 Agent 工具行大量缺少 `child_session_id`；只有部分 `tool_result` JSON 可兜底 | 旧会话仍可能出现“身份缺失”，需要明确历史回填或不可重建提示 |
| P1 | 命令错误被统一吞成 `INVALID_COMMAND` | `WorkspaceCommandController.handle` 的兜底异常统一映射为 `INVALID_COMMAND` | 参数错误、权限、并发和内部错误无法区分，用户排障困难 |

## 本轮已落地的修复

- `conversationProjectionStore.applySnapshot` 现在与 delta 共用 row 身份去重规则，
  同一 `assistantResponseId` 的不同 `rowId` 只保留最早稳定身份，内容取最后快照。
- `ConversationRunProjector` 现在会在 `subagent_start` 到达时，通过
  `parentToolUseId` / `parentToolCallId` 立即删除对应的旧 `tool:*` 行，避免运行期双卡。
- `WorkspaceStreamService` 现在只按“本次实际发送到的 snapshot/delta 水位”过滤缓冲帧，
  不再用发送期间继续增长的 projection 当前水位。
- `ConversationDeltaApplier` 已把 SSE `eventSeq` 与 projection `frameSeq` 解耦；
  `SessionProjection` 终态行只补时间戳，不接受迟到正文/工具结果覆盖。
- 冷回放 `projectInto` 会推进 `lastLiveEventSeqByRun`，减少快照后缓冲 live 帧重复 append。
- 新建会话首条消息不再因 projection 行未到达而退回欢迎页；活动 run 指针在 ACK 后写入，
  终态后按会话清理。
- 子会话过程折叠与回放幂等门禁已解耦；即使没有 replay handler，过程区仍有展开入口。
- 文件预览在 catalog 未命中时会按 workspace 再解析一次，避免第一次点击竞态直接报
  “该文件不在会话产物中”。
- `SessionProjection` 缓存增加 `ownerUserId` 作用域；同一 session 不能被另一个用户
  复用，命中缓存也必须重新核对归属。
- `WorkspaceStreamService` 在 conversation subscribe 前校验已落库 session 的 owner，
  不只依赖路径参数。
- 新会话首轮落库前的 `bootstrap` 返回空成功壳，不再误报“当前会话不存在”；会话一旦
  存在仍执行原 owner 校验。

## 2026-12-02 第二轮补充

- `ConversationSnapshotBuilder` 修复了“只有更早 run 游标、当前 tail 未超限”时的
  负数 `subList` 下标；`hasOlder` 仍由游标置真，但不再错误切片。
- `ConversationRunProjector` 新增终答同文收敛：子 Agent 最后一次普通 LLM 回复若与
  `run:...:final` 正文完全相同，删除普通 assistant row，只保留一条 final 行。
  实时 delta 和冷 replay 共用同一规则，避免“过程正文 + 终答”显示两遍。
- HITL 协议类型补齐 `questionId` / `questions` / `options: unknown[]`，前端不再把
  后端对象选项类型收窄成 `never`。
- 真实库核对：`ai_agent_tool_invocation` 共 922 条 `tool_name='Agent'` 记录，
  其中 642 条 `tool_result` 为空；新链路运行中行已经能看到
  `child_session_id` / `child_request_id`。旧数据仍有 899 条身份列为空，属于
  “历史不可重建”，不能从文本猜身份。
- 定向验证：`ConversationProjectionCoreTest` 14/14、投影/子 Agent 身份定向套件
  25/25、`WorkspaceFileProjectionServiceTest` 2/2、前端
  `buildProjectionChat/subagent/sessionBootstrap` 23/23、`tsc -b` 通过。
- `pnpm test` 全量 1959 项中 1958 项通过；`ToolCatalog/toolCatalogContract.test.ts`
  在并发全量运行时 5 秒超时，单跑加 30 秒超时通过，属于测试超时阈值问题，未改业务代码。

## 2026-12-02 第三轮独立 E2E 后的修复

独立 E2E 判定 `Spec 未实现`，本轮按报告中的 P0 根因修复：

- **实时正文重复**：`AgentTimelineFrameEnricher` 现在区分普通增量帧与
  `isFinal=true` 的累计收口帧；后者使用 `contentMode=snapshot`，不再 append。
- **子/孙终答缺失**：`ConversationRunProjector` 丢弃正文为空的 assistant 行；
  `buildProjectionChatList` 只在有正文的行里选择终答，避免空 `run:*:final`
  把真正的最后回复降级成过程文本。
- **文件树始终为空**：`WorkspaceFileEntry.type/origin` 增加 `@JsonValue`，
  按前端契约输出小写 wire 值，修复快照有数据但 UI 全部过滤掉的问题。
- **HITL 作答不续跑**：新增 `useHitlResumeBridge`，监听三类 `cute-*-resume`
  事件并调用对应 resume 端点；此前事件没有监听方，答案落库后 run 永久停在
  `WAITING_USER_INPUT`。
- **新会话首轮空白**：`AgentIngressApplicationService` 在新 run 受理后立即
  `SessionProjectionService.ensure`，在浏览器 ACK 后打开 SSE 之前就建立会话级订阅。
- **后台提示污染普通 run**：`buildProjectionChatList` 只在 background wake run
  使用“后台任务已完成”类 systemNotice 作为 tip。
- **协议版本错误无 message**：`UNSUPPORTED_PROTOCOL_VERSION` 现在回显客户端版本。

仍未完成：主链仍是 `buildProjectionChatList -> Dialogue`；`tasks.md` 仍 0/119；
顶部 Agent 统计与树节点仍不一致；文件 watcher 首扫 readiness 仍有空 generation 窗口；
`taskIndex` 仍返回 `PROJECTION_UNAVAILABLE`。

### 第四轮 E2E 后的补充修复

第四轮真实 E2E 确认 A（首轮可见）、B（实时不重复）、C（文件实时同步 + 首次预览）
通过；D/E/F 仍有失败，已继续修：

- **D HITL 题目解析失败**：`AskUserQuestionCard` 现在同时接受 canonical
  `prompt + options[]` 和旧 `questions[]` 两种载荷，不再只认后者。
- **E 第三层终答缺失**：`ConversationHistoryReplayService` 对目录
  `run:*:final` 行回填 `run.finalSummaryText`；此前目录行只有身份、没有正文。
- **F 后台提示污染普通轮**：live 投影在首个 run 帧补 `userInput` 行
  （`AgentStreamResult.query` → `liveUserInput`），普通用户轮不再被误判成
  `backgroundWake`；HITL 续跑轮也不会被当成后台轮。
- **run 已完成但 UI 仍“工作中”**：`run.completed` / `run.failed` 帧现在会推进
  projection runStatus，并把 turnHeader 与未收口行一起 UpdateStatus 到终态。
- **系统提示重复**：占位 systemNotice（正文为空或仅“系统提示”）不再进入投影。

## 目标与非目标

目标：

1. 让主会话、左侧会话树、右侧 Agent 面板和精选/历史预览共享同一份 typed row 数据面；
2. 让运行中、刷新后、断线后和历史回放使用同一套行身份与轮次边界；
3. 把协议中已声明但不可用的能力标成未完成并逐项闭环，不允许 UI 假装成功。

非目标：

1. 本轮不新建第二套业务事实源或持久化 row 表；
2. 本轮不扩展权限模型，只按现有会话/工作区权限补 owner 判定；
3. 本轮不重写历史数据；旧 run 无法重建时必须明确提示不可用。

## 实施步骤

1. **P0 数据面收口**：为主会话和子会话统一接入 `ConversationTimeline` 或等价的 typed
   renderer，停止把 rows 转成 `ChatItem` 后再交给旧 `Dialogue` 做 turn 合并；旧
   `chat.tasks` / `multiAgent.tasks` 只作为已退役适配的删除对象。
2. **P0 身份与重复**：为 `subagent_start`、`tool_result`、冷回放补齐“旧行删除”和
   `assistantResponseId` 去重回归；每条用户可画行必须有且只有一个稳定 rowId。
3. **P1 恢复链路**：前端订阅携带 `logEpoch/seq`，服务端优先发连续 delta，只有 gap /
   epoch 变化才发 snapshot；刷新和断线都走同一 `ProjectionResumeDecider`。
4. **P1 协议完整性**：实现或明确隐藏 `taskIndex`、`queue`、`plan`；命令错误要区分
   参数错误、会话不存在、权限、并发和内部错误，不再统一吞成 `INVALID_COMMAND`。
5. **P1 文件投影**：补首次扫描 readiness、generation 单调拒绝、watcher close 和
   files topic 的端到端测试。
6. **P1 历史身份**：对旧数据建立回填或显式不可重建策略；不能用文本相似度猜身份。
7. **P2 文档与验收**：更新 `frontend-architecture.md`、`session-preview-contract.md`、
   `timeline-render-contract.md`、`sse-stream.md`、`test-suite-map.md`，跑通
   `quickstart.md` 的 A–J 场景后再勾选 `tasks.md`。

## 验证方式

- 后端定向测试：projection core、live/cold parity、cold replay、子 Agent 身份、
  workspace files、SSE frame contract。
- 前端定向测试：projection store、snapshot recovery、`ConversationTimeline`、
  子 Agent 多入口 e2e、文件投影/预览竞态。
- 构建：`pnpm exec tsc -b`、`pnpm build`。
- 文档：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`。
- 手工：新建会话发首条消息、运行中刷新、子会话展开过程、嵌套 Agent 下钻、
  子 Agent 写文件后立即点击预览、断线重连、历史会话打开。

## 结论与遗留项

当前仍不能把 032 标记为 done。已修复终答同文重复、游标分页越界、子 Agent 身份列
消费、首轮 bootstrap、刷新恢复、HITL 载荷、子 Agent 计时和文件预览重试，但
`ChatView` / `ProjectionSessionPane` 仍通过 `buildProjectionChatList -> Dialogue`
适配，typed `ConversationTimeline` 尚未成为主链；`taskIndex` / `queue` / `plan`
和 resume 游标也仍有未闭环项。剩余结构缺口必须在主链路上收口，不能继续用前端兜底
或 `mergeTurnChats` 掩盖。

## 文档影响

- 新增/更新：本审计、`docs/architecture/frontend-architecture.md`、
  `docs/architecture/session-preview-contract.md`、`docs/architecture/known-drift.md`、
  `specs/032-agent-conversation-projection/tasks.md`。
- 是否需要更新能力地图：否，用户可见能力未新增。
- 是否需要更新架构文档：是，修正 typed 主链现状。
- 是否需要更新参考文档：是，测试与投影契约按实际实现同步。
- 是否需要写决策记录：否。
- 是否需要更新 known-drift：是，登记 typed 主链未完成。
- 是否需要重跑 zread：否。
