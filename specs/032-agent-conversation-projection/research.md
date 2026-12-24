# Research: Agent Conversation Projection

**Feature**: `032-agent-conversation-projection`
**Date**: 2026-12-01

本文件只记录会影响架构形状的决策。所有结论以当前仓库代码、数据库 schema 和
`D:\zcode\zcode\ZCode-main` 的只读参考为依据；ZCode 不作为运行时依赖。

---

## R-01 事实源与 projection 的关系

**Decision**: Execution Ledger 仍是唯一业务事实源；`SessionProjection` 是服务端内存中的派生展示模型，默认不落库。

**Rationale**:

- 仓库现行规则 `CLAUDE.md` 明确 ledger 是唯一真相源，历史列表、回放、上下文都走 ledger。
- ZCode 的 `ProductProjection` 也是从会话事件/transcript 在运行时归约出 `ConversationRow`，没有把 row 表当业务真相。
- 当前重复 bug 的根因不是“缺一张表”，而是同一事实被前端、实时流、回放各自重建。先统一归约，才能谈缓存。

**Alternatives considered**:

- 直接新建 `ai_agent_conversation_row` 并让前端读表：会把投影变成第二套事实，历史与实时仍可能分叉；且需要重建任务与一致性校验，首版成本高。
- 扩展 `ai_agent_timeline_item` 为完整行：现有表是时间线目录，payload 不在表内；直接塞大 payload 会让目录职责变重，回放仍需组装。

**Follow-up**: 只有首帧、分页、重启恢复或多入口基准不达标时，才增加可 drop/rebuild 的物化缓存；缓存不得成为事实源。

---

## R-02 对外 wire 类型

**Decision**: 定义独立 `ConversationRow` v1 wire schema；内部 `TimelineItemView` 只做映射，不直接作为协议。

**Rationale**:

- 当前 `TimelineItemView` 带 `eventSeq`、`phase`、`contentMode` 等传输/内部语义，直接外泄会把内部重构变成协议破坏。
- 独立 schema 才能明确 `rowId`、`entityId`、`turnId`、`payload` 的稳定性，并对未知字段、未知 kind、主版本拒绝做统一处理。
- 前端不再需要理解 `TimelineItemView` 的历史字段组合。

**Alternatives considered**:

- 直接把 `TimelineItemView` 提升为 wire：改动最小，但协议与内部 DTO 耦合，后续每次内部调整都要兼容旧字段。
- 前后端共享 Java DTO：前端是 TypeScript，跨语言共享需要代码生成；首版用 JSON schema + golden fixture 更直接。

---

## R-03 Row 身份

**Decision**: `rowId` 是 session 内稳定展示身份；`entityId` 是业务实体身份；`orderKey` 只排序，不参与身份。

**Rationale**:

- 当前 `taskId` 是投影实例随机 UUID，实时与回放必然不同；以它为容器会导致同一助手正文被复制到两个组。
- ZCode 的 `rowId` 是事件日志的确定性纯函数，同一事实在 live/cold 得到同一行。
- 助手正文以 `assistantResponseId`（或 `llmInvocationId`）为实体；工具以 `toolCallId`；子 Agent 以 `childSessionId`；产物以 `artifactId`。

**Rule**:

```text
assistantText  rowId = "assistant:" + assistantResponseId
reasoning      rowId = "reasoning:" + assistantResponseId + ":" + orderKey
toolCall       rowId = "tool:" + toolCallId
artifact       rowId = "artifact:" + artifactId
subagent       rowId = "subagent:" + childSessionId
plan           rowId = "plan:" + planId
hitl           rowId = "hitl:" + interactionId
systemNotice   rowId = "notice:" + eventId
turnHeader     rowId = "turn:" + turnId
userInput      rowId = "user:" + clientCommandId
```

**Alternatives considered**:

- 文本 hash 去重：误合并同文不同轮，且流式增量无法稳定。
- `runId + orderKey`：后台续跑/子 Agent 回传会换 run，导致同一实体换 row。

---

## R-04 Turn 与 Run 语义

**Decision**: `runId` 表示一次实际执行；`turnId` 表示用户可见轮次。默认 `turnId = requestId`，后台唤醒、子 Agent 回传、排队续跑各自生成新的 run，并可归属新 turn。

**Rationale**:

- 用户要看到“上一轮最终回复”和“后台任务完成后的新一轮”之间有清晰边界。
- 当前前端把 Agent 结果回传内嵌到第一轮执行轨迹，并替换第一轮终答，本质是把 run 当成了 turn 容器。
- ZCode 的 `turnId` 只是行标签，不是移动行的容器；这与本决策一致。

**Alternatives considered**:

- 一个 requestId 永远一个 turn：后台续跑无法独立展示，终答会被覆盖。
- 每次模型输出一个 turn：轮次过碎，用户无法理解任务边界。

---

## R-05 Snapshot / Delta / Epoch

**Decision**:

- 首屏、刷新、epoch 变化、gap 使用完整 snapshot，整体替换。
- delta 只带 `upsert` / `append` / `status` / `remove` / `snapshotRequired` 五类操作，必须在连续 `seq` 上应用。
- 服务端保存有界 delta 窗；客户端带 `{logEpoch, seq}` 订阅，由服务端裁决 `resume` 或 `snapshot`。

**Rationale**:

- 当前前端 `mergeTimelineItems(history, live)`、seed + 全量 replay 会在断线/刷新时把两段完整轨迹拼接。
- ZCode 的客户端 store 只做 `snapshot` 替换和连续 delta apply；断档由服务端决定重发快照。
- 服务端裁决避免每个客户端各写一套合并规则。

**Alternatives considered**:

- 客户端按 itemId 合并：实时增量与历史快照的字段新旧无法判断，终态可能回退。
- 每次重连都发全量：可行但长会话成本高；有界 delta 窗 + snapshot 兜底更平衡。

---

## R-06 传输粒度

**Decision**: 每个 workspace 一条复用 SSE，按 topic 订阅 `conversation`、`files`、`taskIndex`；命令走 HTTP + ACK。

**Rationale**:

- 当前按 session/按 run 建流，主会话、右侧面板、子会话、文件树会各开连接；空闲时 `follow_idle` + 1 秒重连形成循环。
- 同一 workspace 的会话、子会话、文件、任务索引共享连接后，入口数量不再放大连接数。
- 命令需要明确 ACK 与幂等语义，HTTP 比在 SSE 上做双向请求-响应更简单。

**Alternatives considered**:

- WebSocket 双向：能力更全，但改动部署/代理/鉴权面更大；首版用 SSE + HTTP 足够。
- 继续按 session SSE，仅去掉 follow_idle：连接数仍随入口增长，文件 topic 仍要另开通道。

---

## R-07 文件投影

**Decision**: 独立 `WorkspaceFileProjection`，代表整个 workspace，拥有独立 generation、snapshot/delta 和 `files` topic；最后一次成功写入生效，旧响应拒绝。

**Rationale**:

- 当前文件树由 `collectWorkspaceFiles(tasks)` 从工具卡/任务反推，后台 Agent 或子 Agent 写入不一定进入主会话 chat。
- 现有 `WorkspaceFileUiEventAdapter` 仍把文件事件发成根会话控制帧，属于过渡补丁；spec 要求文件树不依赖主会话转发。
- 用户、外部编辑器、任意层级 Agent 都改变同一 workspace，只有 workspace 级投影能覆盖。

**Alternatives considered**:

- 继续用会话控制帧：文件可见性依赖根会话连接与前端合并，无法保证后台/子 Agent 实时可见。
- 每次轮询 `/files`：实时性差，且旧响应覆盖新状态的风险更高。

---

## R-08 子 Agent 身份

**Decision**: 派发开始时就把 `childSessionId` / `childRequestId` 写成结构化事实（tool invocation 列）；`subagent` row 直接带稳定身份，父会话不扫描 `chatList`。

**Rationale**:

- 当前身份只存在于实时 `subagent_start` 帧和结束后的 observation JSON；运行中回放没有身份，点开就“历史身份缺失”。
- 打开瞬间快照无法覆盖“子会话在下一轮才派发”的情况。
- 结构化列是 ledger 事实，不依赖前端猜测，也不依赖 JSON 文本解析。

**Current state**: 该结构化列与派发时写入已经落地（`20261130_tool_invocation_child_identity.sql`、`SubAgentRunner.bindParentChildIdentity`、`AbstractToolInvocationProjector`）。本 feature 剩余工作是把新 wire projection 接到这两个字段，并补运行中回归测试。

**Alternatives considered**:

- 前端从工具结果 JSON 反解：运行中没有结果，且历史数据格式不稳定。
- 保留 `previewIdentity` 快照兜底：刷新/多入口仍然会丢身份。

---

## R-09 子 Agent 的展示边界

**Decision**: 子 Agent 是独立 session；父会话只显示一行 `subagent` 摘要，子轨迹在独立 `SessionPane` 中读取。

**Rationale**:

- 当前父会话内嵌子轨迹，导致同一工具/正文在父子两个上下文中重复，且父会话终答被回传替换。
- ZCode 的 `SubagentSessionSidePane` 就是另一个 `SessionPane`，父会话只保留摘要。
- 独立 session 让“从任意入口打开同一子 Agent”天然一致。

**Alternatives considered**:

- 父会话展开子轨迹：多叉树会把父会话撑爆，且入口间行集合难以一致。

---

## R-10 历史重建

**Decision**: 不设时间/数量 cutoff；用户打开旧 run 时按需 cold replay。事实足够则重建，不足则返回明确不可用原因，不回退旧前端链路。

**Rationale**:

- 旧数据也是用户资产；按时间拒绝会让历史会话无故打不开。
- live 与 cold 必须共用同一归约器，否则同一 run 在实时和回放会不同。
- 明确失败比静默空白或旧链路回退更可诊断。

**Alternatives considered**:

- 只支持新 run：旧会话全部不可用，违反用户预期。
- 保留旧渲染链路做兜底：会长期双轨，重复 bug 无法删除。

---

## R-11 多标签页与单实例

**Decision**: 首版单实例；同一 workspace 的多标签页/窗口共享服务端事实，允许短暂延迟，刷新后必须收敛。

**Rationale**:

- projection 在内存中，跨实例共享需要分布式事件总线/共享存储，超出首版范围。
- 多标签页若各自合并，会出现“一个标签页看到旧快照覆盖新状态”；服务端裁决 + generation 才能收敛。

**Alternatives considered**:

- 首版就做多实例：需要会话路由、共享 projection、跨实例 delta，风险和工期都显著增加。

---

## R-12 协议版本与未知内容

**Decision**: 协议带主/次版本；不支持的主版本明确拒绝；未知字段忽略；未知 row kind 渲染为安全 `systemNotice` fallback。

**Rationale**:

- 前后端同版本升级，但仍需要防止旧客户端静默误解新字段。
- 未知 kind 不能导致整段会话崩溃；fallback 保留可诊断信息。

**Alternatives considered**:

- 静默按旧版本解释：会把新语义渲染错，比明确拒绝更危险。
- 未知 kind 直接抛错：一个新增行类型会让整页不可用。

---

## R-13 旧链路退役

**Decision**: 新链路验收后直接删除 `combineData`、`chat.tasks`、`multiAgent.tasks`、`handleTaskData`、`projectChatWithTimelineSource`，不保留兼容适配器。

**Rationale**:

- 用户明确要求删除旧链路，不做备用链路。
- 双轨会让“哪份数据是真的”重新变得模糊，重复 bug 会以另一种形式回来。
- 旧历史由统一 projector 从 ledger 重建，不需要旧前端状态机。

**Alternatives considered**:

- 保留只读适配器：短期安全，长期成为第二事实源；与 spec FR-030 冲突。

---

## R-14 可观测性

**Decision**: 投影与传输必须暴露最小指标：projection 行数、首帧耗时、snapshot 次数、gap 次数、delta 丢弃、重连次数、文件 generation 拒绝次数。

**Rationale**:

- 这类 bug 的共同特征是“看起来偶发”；没有指标只能靠用户截图复现。
- 指标能区分“服务端没发”“客户端丢了”“客户端合并错”三种故障。

**Alternatives considered**:

- 只加日志：日志量大且无法聚合；指标更适合回归门禁。

---

## R-15 Workspace 身份映射

**Decision**: 首版 `workspaceId` 直接映射为 `rootSessionId`；实际文件根目录仍由现有 `workspaceRoot` 解析。协议保留抽象 `workspaceId` 字段，但不新增 workspace 实体或表。

**Rationale**:

- 当前代码没有独立 `workspace` 表或 `workspaceId` 列；文件事件、后台任务、子会话树都以 `rootSessionId` 聚合。
- `WorkspaceFileEventPrinter` 已经把 `rootSessionId` 作为根会话身份；直接复用它能让文件投影覆盖整棵 Agent 树。
- 新增独立 workspace 实体属于另一层建模，首版没有必要，也会扩大迁移面。

**Alternatives considered**:

- 新增 `ai_agent_workspace` 表：职责更清晰，但需要迁移会话/文件/任务关联，超出本 feature。
- 用当前 `sessionId` 作为 workspace：子 Agent 会各自成 workspace，文件树无法汇总整棵树。

---

## Open Questions

无。所有影响架构的澄清项已在 `spec.md` 的 Clarifications 中关闭；
实现细节（类名、包名、具体 SQL 迁移编号）在 `tasks.md` 中确定，不阻塞本计划。
