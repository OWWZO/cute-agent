---
title: 会话流协议契约单一真相源
type: explanation
status: active
owner: wwz
created: 2026-12-28
last_reviewed: 2026-12-28
verified_commit: 28b27ca94
scope: conversation stream protocol + command ACK + HITL pending + bootstrap + delivery tiers + backpressure
source_zread:
supersedes:
superseded_by:
---

# 会话流协议契约单一真相源

## 它解决什么问题

会话流协议此前在 Java DTO 与前端 `rows.ts` / `delta.ts` 各写一份：
版本常量两边各写 `"3.0"`，帧类型、增量 op、行 kind/status 枚举双份维护，
字段改名只能靠契约 fixture 事后发现。REST 层命令 ACK、HITL pending、
bootstrap 三处高频响应是 `Map<String, Object>` 拼装，字段集没有类型约束。

本批借鉴的规则是「一份 schema 派生类型 + 边界运行时校验，未知键剥离
兼容版本偏斜」，只借规则不抄实现。范围只覆盖 conversation 流协议面
与上述三处 REST，不做全仓 codegen。

## 当前系统怎么做

### 单源生成

真相源是 Java DTO：`ConversationFrame` / `ConversationDelta` /
`ConversationSnapshot` / `ConversationSessionState`（case 层）与
`ConversationRow` / `ConversationRowKind` / `ConversationRowStatus` /
`ConversationRowPayload`（domain 层）。

`ui/scripts/generate-conversation-protocol.mjs` 做字段级提取，生成
`ui/src/conversation/protocol/generated.ts`（协议版本、帧类型、增量 op、
行 kind/status 枚举、各 wire 形状字段清单、wire 类型），生成物进仓。

- 改协议：先改 Java，再跑 `pnpm protocol:generate`，检查生成物 diff。
- CI 跑 `pnpm protocol:check`：Java 改字段名未重新生成时当场红。
- 前端手写富类型（`ToolDisplay` 等展示解释）保留在 `rows.ts`，
  以键子集类型断言对齐生成字段清单；重新生成后没跟上的键会让
  `tsc` 报错并指出漂移的键名。前端自有键（乐观占位
  `sourceCommandId` / `provisional`、未知 kind 排障 `unknownKind`、
  HITL 的 `toolCallId` / `editedPlanContent`）在断言里显式豁免。

不用 OpenAPI / JSON-Schema 工具链的原因：协议面只有一条流，
引入框架要先给 Java 侧加注解与构建插件，维护成本覆盖不了收益；
字段级提取已能让改名在校验或 diff 上当场暴露。

### 帧入口运行时校验

`delta.ts` / `snapshot.ts` 用 zod schema 在边界校验帧信封与
delta op 判别联合，未知键剥离（服务端先行加字段时旧客户端不断流）：

- 未知 op / 未知 frameType：整条丢弃，不猜测。
- 未知 row kind：仍降级 `systemNotice` 并保留原始 kind（rows normalizer）。
- 未知 notice kind：保留，载荷按 kind 开放，是唯一不剥离未知键的载荷。
- 信封字段缺失或类型不对：回退安全值，不整帧丢弃。
- 行 payload 与会话状态的深归一化仍由 `rows.ts` normalizer 负责，
  不与 zod 双份校验；`appendText` 高频帧只过信封与 op 层，
  实测约 1.0µs/帧（20 万帧 201ms，本地 vitest 环境）。
- zod 具名导入 tree-shake：命名空间导入实测 min 327KB / gzip 65KB，
  具名导入 min 74KB / gzip 20KB（esbuild 单独打包估算，
  非整站构建差值）。

### REST 三处类型化

- 命令 ACK：入站提交、inject、冲突（409）、注入失败（503）共用
  `AgentCommandAckRespVO`；命令对账改 `CommandReconcileItemRespVO`。
  字段裁剪（旧协议不下发 `mode` 等）与 null 省略语义不变；
  唯一 wire 变化：注入失败时 `activeRequestId` 为 null 不再显式下发。
- HITL pending：三类 pending 接口与 bootstrap 共用
  `AskUserPendingRespVO` / `DesktopControlPendingRespVO` /
  `PlanApprovalPendingRespVO`。应用层 `listPending` 仍返回与 SSE
  观察载荷共用的 Map 投影，REST 出口经 `HitlPendingRespMapper`
  收口：未知键剥离、null 省略。`questions` 是工具自有问题结构，
  在 DTO 内原样承载。
- bootstrap：`ConversationSessionBootstrapRespVO` 的三类 pending 与
  `sessionTasks`（`SessionTasksRespVO`）全部类型化；空 Todo 下发
  空 `tasks` 与零计数（此前下发空对象 `{}`）。

### 合并节流、投递档位与慢消费者背压

出帧分三层节流，分工写死：

- 后端会话级合并窗 30ms（`ConversationDeltaCoalescer`，系统属性
  `cute.conversation.coalesceFlushMillis` 可调，512 条上限）：同行
  `appendText` 拼接、`updateState` 顶层字段浅合并（后者非空覆盖）、
  `upsertRow` 吞同行先行未发增量、`removeRow` 为屏障不跨越合并、
  终态/审批（HITL、WAITING_INPUT、state 带 pendingInteractions）/
  错误立即 flush。合并后的帧才编号并写入增量日志，续传补发与
  实时下发一致，水位只按合并帧推进。快照、建连、通知、关闭前
  先收口合并窗，保证快照行与 seq 一致、不重复拼接 appendText。
- 投递档位随订阅传入（SSE `delivery=continuous|replayable`，缺省
  continuous 兼容旧前端）：continuous 全流；replayable 订阅端再攒
  约 120ms 窗（总延迟约 150ms），只流正文 `appendText`，工具/
  推理/子 Agent 行只给状态级更新，被过滤的流式内容必须由终态
  upsert 整行收口（只有终态 `updateStatus` 时以当前投影整行合成
  upsert）。两档共用序号空间与日志，过滤序号由下帧
  `(fromSeq, toSeq]` 区间覆盖，前端 store 按区间衔接应用。
  前端按 `navigator.connection` 弱网/saveData 或 localStorage
  手动开关 `cute.conversation.delivery` 选档，每次建连重新判定。

- 工具入参增量：`appendText` 带 `field` 判别，缺省 `text`，
  `inputText` 只发脱敏稳定前缀的新增片段并随帧带未截断计数
  （`inputTruncated/inputLength/inputBodyLength/inputLineCount`）；
  同行同 field 合并拼接、整行 upsert 吞先行增量、终态 upsert 收口。
  快照行 `inputText` 存头尾窗口（4096）+ 未截断计数，seq 之后
  片段接窗口尾部续拼不重复；坐标断裂整行回退。replayable 滤掉
  `inputText` 增量只给状态级。未知 field 客户端丢弃文本推进水位，
  旧前端对 toolCall 行 appendText 本就丢弃，终态收口不炸。
- 前端 rAF 渲染合并保留（`sessionConnection.ts`）：后端合并管
  网络帧数与日志，前端 rAF 管一帧内多次 token 只提交一次 store，
  终态 delta 前端仍立即 flush；两者不互相替代。
- 慢消费者背压：单连接待发队列异步串行排空，慢消费者只堵自己。
  待发条数 512 与估算字节 4MiB 双上限，超限清队列标记 resync，
  排空到标记时以最新快照收口，期间增量丢弃由快照覆盖，不无限
  积压、不推倒其他连接；单帧超限不分片照常下发。前端待应用
  队列超 240 条携已应用水位重订阅，与后端 resync 对齐。

黄金测试 `ConversationDeliveryFilterTest` 同一事件序列走两档
终态逐行一致；`ConversationDeltaCoalescerTest` 逐条覆盖合并
规则与高频 appendText 帧数；背压条数/字节双限与快连接不受
影响在 `ConversationResumeTest`。

## 命令并发语义（第 4 批，借鉴 ZCode 规则）

保留现有 REST 端点，只补语义，不做单命令端点重构：

- 统一 ACK 状态词表 `CommandAckStatus`：
  `accepted / duplicate / stale / noop / rejected / failed`，
  非 accepted 带 `reasonCode`（`CommandAckReason` 常量）。
  命令 ACK（`AgentCommandAckRespVO`）在保留 `mode` 兼容的同时
  下发 `status/reasonCode`；旧协议不下发新字段。并发冲突回
  `rejected+concurrent_run`，inject 失败回 `failed+inject_failed`，
  重复 commandId 回 `duplicate+duplicate_command`。
- stop 防迟到误杀：`POST /api/agent/run/stop` 可带
  `expectedForegroundRequestId`（点击停止时看到的前台执行编号），
  服务端核对当前前台执行，不符回 `stale+foreground_changed`
  并带 `activeRequestId`，不停止新一轮；`stop-child` 同理带
  `expectedChildRequestId`，且带期望编号时不按 agentId 猜最新
  后台任务。已结束/重复停止回 `noop`，session 不匹配回
  `rejected` 并带理由；不带期望编号的旧请求保持原行为。
- HITL 先到先得：ask-user / plan-approval / desktop-control
  已决议后重复答复回 `ackStatus=noop+already_resolved`
  （记录自身状态仍在 `status` 字段，故 ACK 状态用 `ackStatus`），
  不报错、不产生新 `resumeRequestId`；不存在/无权回
  `rejected` 并带 `reasonCode`；取消被拒回 `noop` 或
  `rejected` 及原因，不假装成功。CAS 与 `casClaimResume`
  机制不变，只补对外语义。
- 前端乐观命令层按统一 status 回收：`duplicate/noop/stale`
  已终局直接回收、不当失败重试；stop 收到 stale 只对齐
  canonical 不报失败；HITL 收到 noop 收起 dock 且不派发 resume。
- 审批期间不许插话、命令/观察分离、commandId 幂等对账不变；
  `sessionConnection.ts` 与 cuteui 本批未改。

回归测试：`AgentRunStopApplicationServiceTest`（迟到 stop
时序、重复 stop、stop-child stale）、`HitlFirstWinsAckTest`
（三类双答复一 accepted 一 noop、取消被拒理由）、
`AgentIngressHttpContractTest`（ACK status 映射）、
`HitlNoopAckContractTest`（晚到答复 HTTP 层 noop 非错误）、
前端 `agentIngressProtocol.test.ts` 与 `agentRun.test.ts`
（回收 helper、409 语义、stop 期望编号）。双标签页真机
并发未验证。

## 第 5 批评估：侧栏 topic 订阅与行游标分页（不实施，2026-12-28）

结论：本批不写代码。第 1–4 批已收口，后面还有「工具入参流式展示」
四批排队；本批是纯体验优化、非正确性问题。核实后一半收益已被现有
机制覆盖，另一半改动面跨前后端且与 master 丝滑批同文件交叠，
现在硬做只能交半成品，故登记评估与排期，不实施。

### 侧栏现状：已是事件驱动，无轮询

- 无侧栏轮询：`useRecentSessions` 不设 interval。列表走
  `conversationHistoryApi.listSessions`，首屏 `limit=10`、游标
  `after/nextCursor` 翻页，搜索 220ms 防抖上限 100 条。
- 状态更新走本地事件：`conversationProjectionStore` 在快照/增量
  使会话 status 变化时调 `publishSessionsIndexChanged`
  （240ms 防抖），`useRecentSessions` 订阅后 300ms 防抖重取
  一次权威列表（搜索态同步重搜）；跨标签页经 BroadcastChannel
  `cute-conversation-projection-v1` 同步，终态另有
  `publishSessionStatusChanged` 直接 patch 列表行，标题/置顶/
  删除为乐观 patch。请求量已被双层防抖压到「状态变化时一次
  limit=10 列表」，不存在可被 topic 订阅省掉的周期请求。
- 真缺口只有一个：没有任何标签页打开该会话时，服务端侧变化
  （另一台设备、QQ 渠道新轮次、后台唤醒）不会推到侧栏，要等
  下一次手动刷新或本页状态变化。现有 `useChannelSessionWatcher`
  只对当前打开的渠道会话 2.5s 轮询单行状态，不覆盖侧栏。
- 补这个缺口不是加一条订阅那么小：需要用户级 topic 端点
  （鉴权作用域、连接数与多标签页选主去重）、所有会话变更点
  （新建/标题/状态/置顶/删除/渠道/后台）统一发事件、断线
  快照加序号续传，以及与游标分页、搜索、置顶排序的合并规则。
  前端要动 `sessionConnection.ts`、`conversationProjectionStore.ts`、
  Home 侧栏三处，正是 master 丝滑批（流式生长/刷新恢复/滚底）
  的同文件交叠面；本分支 merge-base 后 master 已前进 12 个
  提交，叠加改动会放大合并冲突与回归面。收益只是跨设备新鲜度
  与省下偶发一次小列表请求，不值得现在抢占工具入参流式四批。

### 历史分页现状：已有 run 游标，行游标是重复建设

- 首屏 `tailRuns=8`（SSE 与 REST 快照同参），快照下发
  `hasOlder + oldestCursor`；点「加载更早记录」走
  `GET /api/agent/conversation/sessions/{id}/rows/older?beforeCursor=`
  取更早一页 run，后端 `queryOlderSnapshot` 校验游标归属会话、
  `expandToTurnStart` 把分页边界扩到 turn 起点，前端
  `prependOlderRows` 按 rowId 合并、`preservePrependAnchor`
  保滚动锚点；游标缺失时回退重取快照，失败保留游标可重试。
  后端与 store 均有游标测试（跨会话游标拒绝、游标单调推进）。
- 再做行级游标只能把一页切得更细，却会把单个 run/turn 从
  中间劈开，与 turn 分组、虚拟列表测高锚点、summary/full
  两档 detail、`orderKey` 号段全部冲突；超大单轮的补齐已有
  按轮 `getTurnRows`。收益接近零，风险落在丝滑批同文件。

### 建议排期与触发条件

- 侧栏 topic 订阅：排到工具入参流式四批之后、且丝滑批合回
  master 后再评估；或出现可度量触发信号时提前——侧栏状态
  过期投诉、跨设备/渠道会话占比上升、列表接口请求量成为
  实际成本。届时按「用户级单连接多 topic + 快照序号续传」
  一次做完，不做只推状态不推目录的半成品。
- 行游标分页：不排期。现有 run 游标加按轮补齐已覆盖；
  只有出现单 run 行数大到整页加载可测地卡顿的数据时，
  才以该数据重新评估。

## 剩余 Map 响应登记（本批不清理）

截至本批，`Cute-agent-trigger` 主代码仍有 51 个文件含
`Map<String, Object>`（含请求体解析、内部 RPC、自由 JSON 承载，
不全是响应拼装）。按区域登记，后续批次按高频优先逐个收口：

| 区域 | 代表文件 | 说明 |
|---|---|---|
| HITL 决策类 | `AgentAskUserController`、`AgentPlanApprovalController`、`AgentDesktopControlController` | answer / approve / complete / cancel 等决策响应仍为 Map，pending 已类型化 |
| 运行控制 | `AgentRunController`（stop / stop-child）、`AgentSessionInboxController`、`AgentTaskReviewController` | inject 已类型化，stop 类未动 |
| 诊断与能力 | `AgentConversationDiagnosticsController`、`AgentDiagnosticsOverviewController`、`AgentSessionCapabilityController`、`CuteUiRepairController` | 诊断面自由结构多，优先级低 |
| 热点后台 | `hotspot/admin/*Controller`（8 个）、`hotspot/ingest`、`hotspot/feedback`、`hotspot/site` | 后台 CRUD 响应，量大但低频 |
| 浏览器中继 | `browser/*`、`browser/bsk/*` | RPC 帧与中继载荷本身是自由 JSON，多为合理保留 |
| 目录与管理 | `catalog/*`、`admin/*`、`dataagent/*`、`events/*` | 含内部事件与 Webhook 入口 |
| 自由 JSON 承载 | `AgentStreamResponseVO`、`SqlExecutionResultResponseVO`、`DataQueryResultResponseVO`、`AskUserPendingRespVO.questions` | 工具自有结构，原样承载是设计选择 |

复查命令：`git grep -c 'Map<String, Object>' -- 'Cute-agent-trigger/src/main/java/*'`。

## 关键不变量

- 审批不插话、命令/观察分离、`commandId` 幂等、刷新无占位、
  增量日志水位续传语义均不因本批改变；`sessionConnection.ts` 未改动。
- 协议主版本兼容规则不变：主版本相同才兼容，缺省版本按当前处理。

## 测试保护

- `ui/src/conversation/protocol/generated.test.ts`：生成常量与共享
  fixture 键对齐。
- `ui/src/conversation/protocol/frameSchema.test.ts`：zod 边界语义
  （剥离、丢弃、降级、回退）。
- `AgentIngressHttpContractTest`：ACK DTO 契约与 Jackson wire 形状。
- `HitlPendingRespMapperTest`：pending / Todo 映射与未知键剥离。
- CI：`pnpm protocol:check` 在前端 job 阻塞。
