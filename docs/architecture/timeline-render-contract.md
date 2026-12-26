---
title: 智能体时间线渲染契约
type: reference
status: active
owner: wwz
created: 2026-11-19
last_reviewed: 2026-12-20
verified_commit: working-tree
scope: trigger + case + domain + ui
source_zread:
supersedes:
superseded_by:
---

# 智能体时间线渲染契约

> 2026-12-09 收尾改动（顶部加载锚点、HITL `waiting_input`）仍在工作区，
> 尚未提交；`verified_commit` 待提交后回填，当前以本文“证据基线”和测试为准。

> 适用版本：`timeline.v1`  
> 更新时间：2026-11-19

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `ui/src/components/ChatView/index.tsx`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/timeline/TimelineItemProjection.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/data/RunSqlTool.java`
  - `ui/src/components/ActionPanel/DataQueryPanel.tsx`
- 关键数据表 / 事件字段：`eventId`、`itemId`、`seq`、`status`、`contentMode`
- 保护测试：
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/components/ActionPanel/dataQueryModel.test.ts`
  - `ui/src/conversation/render/ConversationRowView.test.tsx`
  - `ui/src/conversation/render/toolCardModel.test.ts`
  - `ui/src/components/Dialogue/tools/SubAgentToolCall.test.tsx`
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
SessionTurnSummary / tasks selector
        ↓
React Timeline
```

- 实时 SSE 与历史 replay 必须表达同一份 `itemId`、`seq`、`status` 和正文语义。
- React 身份只能来自 `itemId`（兼容旧数据时来自规范化适配器生成的稳定 ID）。
- `tasks` 只允许作为由 timeline facts 派生的 selector 结果，不能成为第二套事实源。
- 名册、工作区文件、任务预览和输入框任务条只读 `TurnRenderUnit` /
  `ToolCardModel`；`CHAT.SessionTurnSummary`、`CHAT.ChatItem` 与 `CHAT.Task`
  已从展示链路删除，没有兼容壳。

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
- 助手正文（`ASSISTANT_MESSAGE`）在一次 run 内只会增长：committed 快照比已收到的
  live 正文更短、且旧正文以新快照为前缀时，`TimelineStore` 必须保留更长的那一版，
  不能用旧快照把正文截短（刷新/重连回退）。其他 kind 仍按快照替换。
- `timelineItemsToReplayFrames` 必须使用 `TimelineStore` 合并后的
  `responseAll || delta`；不能因为 `eventType` 已收口就退回单帧 `payload.eventData` 快照。
- Run timeline 服务端发送 committed snapshot 后，必须丢弃同一 item 已收口
  （`COMPLETED` / `FAILED` / `CANCELLED`）的 live 缓冲帧，避免快照与增量各投递一次。
- 中间轮 `agent_stream` 封口时，身份不能只认 provider `messageId`：旧实时会话流与
  canonical 回放可能分别使用 `b9b...` 与 `react:<round>`。同一 `llmInvocationId`
  且正文完全一致时视为同一条；同一轮正文不同时仍保留为两条，避免误合并。

### 2.2 结论的唯一来源

- 结论只来自 canonical 行：`run:<requestId>:final`，或终轮 `agent_stream`
  （`isFinal=true` 且 `moreRounds=false`）。
- `run.finalSummaryText` / `finalSummaryPreview` 只在行里找不到终答时兜底；
  若该文本已经作为助手行出现，不得再复制成第二条结论。
- 中间轮 `agent_stream`（`moreRounds=true`）只进时间线，不写结论区。
- 主会话、会话预览、子 Agent 预览共用同一投影入口；不能按“行数多少”在
  控制流快照与 canonical 投影之间来回切换。

### 2.3 断线重连

- 客户端不维护“该补哪一段”的游标：每次（重）连都请求完整 committed 快照，
  再接收 live 增量；是否补增量、是否重发快照由服务端决定。
- 服务端 `stream.follow_pending` 表示投影正在恢复，连接保持，客户端不重连。
- 服务端 `stream.follow_idle` 表示该 run 当前没有活跃投影：客户端停止热重连，
  等外层通过 `revision` 重新订阅，不能按秒轮询空流。

### 2.4 主会话的单一可见列表

主会话的可见事实只允许有一个入口：`conversationProjectionStore`。

```text
Execution Ledger / live SSE
        ↓
conversationProjectionStore（唯一客户端状态）
        ↓
buildTurnRenderUnits
        ↓
TurnRenderUnit / ToolCardModel
        ├─ ChatView 对话区 / 轮次导航
        ├─ 子 Agent 名册 / Agent tab
        ├─ 会话文件任务
        └─ 工作区 tab 模型
```

- 当前活跃 run 由 canonical 行实时投影；已投影过的历史轮保持原对象；
  投影还没到时用本地“待发送轮”占位，不回退任何旧任务树。
- 运行态只由 `sessionState.control.canStop` + 最后一轮 `turnHeader` 收口，
  不再读 `activeMainRequestId` 或 `chatList.loading`。
- 主会话的对话区、子 Agent 名册、Agent tab、文件任务和工作区不得各自重新派生
  行集合；它们必须消费同一个 `ConversationProjectionView`。
- 精品详情等只读入口通过 `readOnlyProjection` 注入同一份投影，不建 SSE，
  也不再从 `replayFrames` 拼第二套展示事实。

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
- 对话区每章只渲染一张章节卡：章节卡只展示章节标题、状态与“点击在右侧查看”；
  还没有章节时保留主卡展示查询、状态和一句说明。搜索方向、来源列表、章节正文和报告正文
  都不得内联到对话区，统一由右侧工作区展示。
- `deep_search` 的 artifact 行不得再画成对话区文件卡，避免同一次调用出现“工具卡 + 章节卡 + 文件卡”三张卡。
- 点击章节卡打开
  `task:<rowId>:chapter:<chapterId>`，同一任务的多个章节可并存。`WorkspaceTaskTab.chapterId`
  只决定右侧选取哪一章，任务身份仍按 `rowId` 回找最新实时数据，章节面板展示该章来源与总结。
- `report` 阶段必须保留累计的 `queries/results/chapters`，不能只传正文导致来源栏与章节栏
  在总结阶段被清空；`ToolDisplayProjector` 需递归展开嵌套 docs 数组后再投影 `sources`。
- 实时 `extend/search` 阶段同样累计已出现的 `queries/results`；阶段帧必须显式携带
  `toolName/toolCallId/toolParam`，让实时行固定为 `tool:<toolCallId>` 并与历史回放合并，
  不能退化成 `item:<messageId>` 临时行后停在运行态。
- 最终报告必须写入当前会话真实工作区并完成产物登记后，工具行才回填 `reportSaved=true`；
  前端 `rows.ts` 的产物归一化从 `previewUrl/downloadUrl/domainUrl/url` 恢复可点击预览地址。
- 报告产物上传成功后，工具行 `artifacts` 带预览 URL；`ChatView` 在轮次收口时强制刷新会话
  文件清单，并把右侧预览切到最新 DeepSearch 报告（不依赖文件清单缓存是否命中）。
- 运行中 `extend/search/chapter_summary/report` 尚无来源、章节或正文时，右侧渲染
  `DeepSearchProgressPanel`（“深度研究进行中”、阶段说明与检索方向），不得回退到“暂无内容”；
  `report` 阶段一旦有 `answer` 就优先展示 Markdown 流式正文，未到正文时显示“正在生成最终报告”。
- `deep_search` 的实时行按阶段帧累计：`SessionProjection` 合并 `output.display` 时按字段保留
  `answer/chapters/sources/queries`，后到的 `tool_result` 兜底帧不能把已有报告和章节覆盖成空壳；
  `report` 阶段缺正文但已有章节时右侧展示最后章节面板，不再回退到进度转圈。
- `chapter_summary` 与后续 `search/report` 帧都携带累计章节及 `chapterSummary`，章节面板按累计
  结果渲染，不能因为进入下一阶段而被清空；`extend/search` 与 `report` 同样保留累计查询方向与来源。
- 报告正文的实时帧由 Java 按约 250ms 时间窗口推送累计全文，首帧立即推送，保证首段尽快出现，
  同时避免整份累计正文高频重复推送。
- 报告正文只允许出现在右侧 Markdown/文件预览中；对话区的 DeepSearch 卡片不能承载报告正文。

## 3.1 原子取数工具流

模型可见的是 4 个原子工具：`list_data_sources`、`recall_schema`、
`get_model_schema`、`run_sql`。`nl2sql` 只是 Python 的 `/v1/tool/nl2sql` 服务，
Java 不再调用，模型更不会直接调用它。整条链路不新开 SSE，全部复用同一条
Agent run 的工具卡：

```text
list_data_sources      选择数据源
recall_schema          召回数据
get_model_schema       查看表结构 / joinHints
run_sql(dryRun=true)   校验 SQL
run_sql                执行查询 + 落盘 CSV
```

- 每次 `run_sql` 是独立工具卡；SQL 写错会返回结构化错误，Agent 修正后再次
  调用，不倒回上一次的结果。
- `run_sql` 成功结果包含 `sql / columns / rows / rowCount / csvPath / truncated`；
  模型 observation 只允许 `CSV written / rows / columns / truncated / sql`，
  不得包含预览行值。
- 右侧问数面板按 `toolCallId` 隔离；失败的调用不打开面板，dry-run 只展示
  “静态校验通过”。
- 阶段条由前端按同一轮的工具调用记录推导，只展示发生过的阶段；当前任务
  决定 running / done / failed。
- 本轮第一个成功面板自动打开并抢焦点，后续成功只新增 tab；单轮最多 3 个
  自动面板。
- `run_sql` 即使已经登记 CSV artifact，也固定打开任务 tab（`data-query`），
  CSV 只作为面板内下载入口，不能把自动跟随重定向成文件预览。
- `tool_result` 只带最多 200 行 / 20,000 字符的预览；`truncated` 表示服务端按
  `maxRows` 截断，完整数据以 CSV 为准。

## 4. 思考过程

- 思考块只消费 `reasoning` item 事实。
- 段终态优先：`llm_reasoning / agent_stream / tool_thought / plan_thought` 的
  `isFinal=true` 帧到达后，该行立即 `COMPLETED` 并触发思考块自动收起；
  整轮 run 仍可以是 `RUNNING`，后续工具卡继续实时出现。
- 没有 `isFinal=true` 时，不因 token 级短暂停顿自动收起。
- 时间线动画使用 `isTimelineRunLive()`，不复用“父循环是否还能 inject”的结论；
  终答已出现但 run 仍在收口时，思考块保持稳定。
- 用户手动折叠后，本轮后续更新不得强制展开。
- 流式跟随只认两种事实：用户向上滚动 = 停止跟随；回到底部附近（70px）= 恢复跟随。
  思考块自己吸底写入 `scrollTop` 后，浏览器回抛的 `scroll` 事件必须按目标位置识别为
  程序化滚动并忽略；否则内容在事件派发前继续变高时，会被算成“离底部变远”，
  跟随从此永久失效。
- 向下滚动但没回到底部，不恢复跟随；不能只凭“接近底部”就重新吸底，
  否则用户向上阅读时会被每个 token 拽回底部。
- 顶部“加载更早记录”时，视口锚点是**加载前第一条真实可见行**，不是列表
  第 0 行，也不能用 `scrollToIndex` 的估算偏移做最终定位。锚点随用户滚动
  实时记录（不能只在行变化时记，否则会拿到打开会话那一刻的旧位置）。加载时
  先按 `scrollHeight` 差值补偿，再用真实 DOM 行位置逐帧校正，直到锚点回到原位置。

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

### 5.0 progress 不是派发事实

对齐 ZCode v4 的 `subagent.lifecycle`：只有 `spawned / stopped` 能创建 subagent 行，
progress 属于运行态，不是一条新的派发事实。

- `subagent_progress` 只允许补丁已有派发行的
  `subAgentPhase / subAgentElapsedMs / subAgentLiveText / subAgentProgressLines`；
  不得创建新 row，也不得创建新 turn。
- 找不到派发行时直接丢弃。子会话自己的心跳即使带 `parentToolUseId`，
  它指向的派发行也在外层会话、不在当前投影里，因此不会在子会话时间线里
  长出一张“孙 Agent”卡。
- 只有 `subagent_start` / `subagent_end` 可以创建 `SUBAGENT` 行；该行必须至少有
  `toolCallId` 或 `childSessionId`，否则 `ConversationRowMapper` 直接丢弃。
- `removeDispatchToolRow` 只能删除“已带身份摘要行”对应的工具行；无身份摘要行
  不得反过来删掉唯一可下钻的 Agent 工具卡。
- 前端同一规则：progress-only 的 Agent-like 形状不得进入子 Agent 名册，
  也不得渲染成可点击卡片；无身份 `SUBAGENT` 行在 `ConversationRowView` 不渲染。
- ZCode 的 `SubagentRowView` 对未配对的 bare subagent 行只显示普通摘要；
  本仓库选择更严格的规则：无 `toolCallId` / `childSessionId` 的 `SUBAGENT` 行
  整行不渲染（后端 `ConversationRowMapper` 丢弃、前端 `ConversationRowView` 兜底），
  避免出现一张点不开的卡片。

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

### 5.2 停止与取消的展示语义

- `tool_result.status` 为 `cancelled` / `canceled` / `stopped` / `aborted` /
  `suspended` 时，工具行统一投影为 `suspended`，文案是“已停止”，不能显示成
  “执行失败”或绿色成功。
- 取消行的 `errorMsg` 是停止原因（例如“父 run 已取消，连带停止”），不是失败
  证据；只要状态属于取消类，就不能被 `errorMsg` 反向降级为 `error`。
- 只有 `failed` / `error` / `timeout` / `timed_out` / `lost`，或没有取消状态但
  有真实错误事实时，才投影为 `error`。
- 父 run 停止后，主卡、Agent 卡、右上角名册、输入框徽标和子 Agent 详情必须
  以账本终态为准；子会话详情里的子工具行也必须跟随同一份终态，不能停留在旧的
  `RUNNING` live 快照。
- 用户 stop 与成功收口并发时，停止优先：`closeSuccessfulTurn` 必须先读取消令牌，
  命中后写 `STATUS_STOPPED`，不能返回“任务已执行完成”的成功兜底终答。
- 同一 run 的停止提示只发送一次；停止收口与 `/stop` 请求共用
  `RunControl.stopNotified` 原子标记，避免前端收到两条“已停止”。
- 停止文案同时写入账本终答，而不是只发实时帧；运行循环来不及收口或用户刷新后，
  冷回放仍应看到同一句“已停止”，不会退回“任务已执行完成”的兜底文案。

### 5.3 终态单向锁与扫光

- `subagent_end` 是子 Agent 生命周期的终态事实。父卡一旦进入
  `completed / failed / suspended`，后续迟到的 `subagent_start`、
  `subagent_progress` 或仍写 `running` 的 `tool_result` 只能补充元数据，
  不能把相位改回 `working`。
- `resolveSubAgentDisplay` 只读 task 顶层的
  `subAgentPhase / phase / status`；终态优先级高于 observation 里的 `running`。
- `resolveTaskToolStatus` 对子 Agent 先做终态判定，再做普通工具判定；已完成
  子 Agent 不再返回 `running`，因此卡片不会重新扫光，右侧计时也不会重新走。
- `isTimelineToolActive` 必须识别同一组终态相位；父 run 仍处于 `loading` 时，
  已完成的工具组也不能因为父状态继续闪动。
- 普通工具的 `success / completed / failed / suspended` 同样是终态；迟到帧不得
  把终态降级回 `running`。合并入口按 status rank 取最高，展示入口再做一次
  终态兜底。
- 运行中的 MCP 进度卡必须保持 `messageType=tool_call + status=running +
  isFinal=false`；不能用 `isFinal=true` 的运行卡表示进度，否则会被终态锁误收口。

### 5.4 ZCode 派发契约与历史兼容投影（2026-12-14）

- 前端 `ui/src/utils/chat/subagent.ts` 同时识别新结构化输出与历史文本：
  - 结构化 JSON：`status: "completed" | "async_launched"`、`isAsync: true`、`content` 文本块数组、`backgroundTaskId`、`totalTokens`、`errorMsg`、`childSessionId` / `childRequestId`。
  - ZCode 文本：`Async agent launched successfully.` + `agentId: ...` → 运行态；`正文 + agentId + <usage>` → 完成态并解析 `subagent_tokens` / `tool_uses` / `duration_ms`；`(Subagent completed but returned no output.)` 归一为空正文。
  - 旧历史：`status=running`、`run_in_background=true`、`key=value` 元数据头与旧回执 JSON 只读兼容，不再由后端生成。
- `async_launched` / `isAsync` 投影为运行中后台 Agent：`runInBackground=true`，`backgroundTaskId` 缺失时回退为 `agentId`；`totalTokens` 只透传真实数值。
- 终态单向锁：`subAgentPhase`（`subagent_end` 落成的相位）与顶层取消/失败状态优先于迟到的 `async_launched`、`running` 回执，已完成的子 Agent 卡片不能回到运行态。
- `conversation/render/toolCardModel.ts` 把 `subagent` 行映射成 Agent 卡时保留 `agentId`、`backgroundTaskId`、`totalTokens`、`errorMsg`、`subAgentPhase`、`childSessionId` / `childRequestId`；`errorMsg` 优先取工具错误，再回退子 Agent `errorMsg`。
- `ToolDisplayProjector` 只有在 `agent` / `task` 带真实派发身份（`agentId` 或 `childSessionId`，且非失败/拒绝）时才产出 `display.kind = "agent"`；`agent_list` / `session_search` / `get_ui_components` 投影为 `list`，`memory` 投影为 `keyvalue`，`run_sql` 投影为 `table`，`read_mcp_resource` 投影为 `read`，`task_stop` 投影为 `task_stop`。
- `SendMessage` 只有 `delivery: "resumed_background"`（或旧 `resumed` / 真正后台续跑标记）且非失败时才生成 Agent 卡；`queued` / `steered` 是普通发送回执，`status: "failed"` 按失败展示。
- 前端 `toolCardModel.ts` 对 `display.kind = "agent"` 再做一次身份兜底：没有 `agentId` / `childSessionId` 时降级为普通工具卡，避免查询类工具被画成派发卡。
- 前端不展示也不依赖 `outputFile` / `canReadOutputFile` / `output_file`；后台任务身份与终态来自 canonical 行、会话级 `subagents` / `backgroundWorks` 和结算事件。

## 6. 观测

开发环境设置 `VITE_TIMELINE_DEBUG=1` 或 URL 加 `?timelineDebug=1` 后显示
Timeline 调试面板，记录：

- duplicate event
- illegal transition
- itemId churn
- unknown stage
- replay/live diff

生产环境不保留诊断事件，避免无界内存增长。

## 7. 服务端会话行投影（032 方案 A）

> 状态：Phase 0–7 已全部落地。主会话、左侧会话树、右侧 Agent 面板、子会话预览
> 都只消费 canonical 行；旧事件派生链与 run timeline SSE 已删除。

### 7.1 为什么要有这一层

第 1–5 节的契约把“时间线项”统一到了 `itemId`，但历史上“这一轮有哪些行、行是什么
类型、从哪个会话取”仍由每个入口自己推导：主会话走旧任务树 + `handleTaskData`，
左侧树与右侧面板走 `useSessionTimeline`，Agent tab 再去主会话反查 `toolCallId`。
同一份账本被解释多次，规则一不同就出现“同一功能两种表现”。2026-12-09 起这些
派生入口已全部删除。

方案 A 把展示行的所有权收回服务端：**Execution Ledger 是唯一业务事实源，
`ConversationRow` 是可丢弃、可重建的派生展示行**。不新建持久化 row 表。

### 7.2 读取入口

```http
GET /api/agent/conversation/sessions/{sessionId}/rows?tailRuns=8
GET /api/agent/conversation/sessions/{sessionId}/rows/older?beforeCursor=...&tailRuns=20
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/rows
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay
```

- `tailRuns` 为需要回溯的用户可见 run 数，缺省 8，上限 100。
- 返回 `ConversationSnapshot`：`sessionId / logEpoch / seq / watermark / status /
  rows / hasOlder / oldestCursor / latestRequestId`。`oldestCursor` 只在
  `hasOlder=true` 时存在，是继续向前翻页的 opaque run 游标。
- `/rows/older` 只返回更早的 rows，调用方必须按 `rowId` 合并，不能当成快照替换。
  分页边界会向前扩展到 turn 起点，续跑 run 不会跨页后丢掉用户输入或轮次头。
- `state` 与 `rows` 来自同一份投影，包含 `control`、`pendingInteractions`、
  `subagents`（typed 会话级名册）、`backgroundWorks`、`plan` 和 `queue` 壳；
  客户端优先读 state，不能把“没有 state”当成“没有待确认”。
- `detail=summary` 与 `tailRuns` 只裁剪 `rows`，不得裁剪 `state.subagents` /
  `state.backgroundWorks`；名册由会话级查询独立组装，不随当前加载窗口变化。
- `/turns/{turnId}/rows` 用于展开某一轮时补齐完整轨迹；`/turns/{turnId}/replay`
  用于只读展示回放，一次返回该轮与子 Agent 树的 canonical 行，不触发执行。

### 7.3 行身份与收敛规则

| 规则 | 实现位置 | 解决的问题 |
|---|---|---|
| `rowId` 直接取账本实体 ID（`llm:*` / `tool:*` / `subagent:*` / `artifact:*` / `hitl:*`） | `ConversationRowMapper` | 同一实体不会被画成两行 |
| `orderKey = runId × 1e6 + run 内序号`；轮次头/用户输入占用 `runId × 1e6 − 2/− 1` | `ConversationRowMapper`、`SessionProjectionService` | 顺序由事实决定，不由到达顺序决定 |
| `agent_stream` 的 `isFinal=true` 且 `moreRounds=false` 快照标 `FINAL`；其它正文保持 `INTERMEDIATE` | `TimelineItemProjection#resolvePhase` | 终轮正文没有终答身份，前端只能猜 |
| assistantText 的渲染入口不按 `phase` 分叉：过程区与结论区都用 `OpenUiMarkdown`，`phase` 只决定位置/外框 | `ConversationRowView`、`ConversationTurnView#ConclusionSection` | 工具轮流式正文退回普通 Markdown，OpenUI 不再渐进渲染 |
| 投影的 `streaming` 必须显式传入 `ConversationTurnView`：主聊天页传 `mainProjection.streaming`，`SessionPane` 传 `projection.streaming` | `ChatView`、`SessionPane`、`ConversationTurnView` | 主聊天页把未定版 `cute-ui` 围栏误判成终稿，逐 token 编译并触发修复 |
| 判断“本轮是否收口”只读 canonical 最后一轮与 `sessionState.control.canStop`；不读取旧 `chatList.activeMainRequestId` | `buildTurnRenderUnits#resolveCanonicalRunSettled`、`ChatView` | 后台唤醒 notice 丢失时加载球永久转圈；工具轮之间停止按钮闪没 |
| 同一 run 内 `llm:*` 助手行与 `run:*:final` 同文时，显式 `final` 的 `llm:*` 行优先；若归并掉的是流式 `intermediate` 行，合成 `run:*:final` 继承前者的 `assistantResponseId` | `ConversationRowNormalizer`、`SessionProjection` | 重复终答；以及界面 DOM 身份、沙箱状态和动作上下文在收口时换 key。修复意图改按稳定 `runId` 关联，不依赖该字段 |
| 终答身份是轮次级事实：`turnHeader.payload` 下发 `closed` 与 `conclusionRowId`，只有该行保留 `phase=final`，其余终答降级为 `intermediate` | `ConversationRowMapper#resolveTurnConclusionRowId`、`SessionProjectionService#turnHeaderRows`、`ConversationLiveProjector#updateTurnHeader` | 前一段 run 被画成“最终回复”，后一段 run 的工具卡又接在它下面 |
| 前端只认 `closed` + `conclusionRowId`：未收口时保持中间行语义，唯独运行中或回放末尾含 cute-ui 围栏的正文预先使用结论区同一挂载位置，按 assistantResponseId 维持沙箱和 DOM 身份；终答不是本轮最后一行时原位渲染 | `ConversationTurnView#finalAssistantRow`、`ConversationTurnView` | 前端把中间回复临时提升到底部、结论与后续 run 互相替换 |
| 轮次来源是持久化的类型化事实：`turnHeader.payload` 下发 `origin`（`userInput` / `backgroundResult`）与 `originMeta`（`backgroundSource / workId / title`）；`backgroundResult` 轮不生成可见 `userInput` 行 | `TurnOrigin`、`TurnOriginMeta`、`SessionProjectionService`、`ConversationRowMapper`、`ConversationLiveProjector` | 空闲后台完成轮被画成用户新消息，或只能靠 `runKind`/文案猜测 |
| 前端只按 `origin` / `originMeta` 渲染后台结果轮；`runKind` 只保留为历史诊断字段，不再决定轮次类型 | `ConversationTurnView`、`conversationHistory.ts`、`buildRunControlShell` | 后台结果轮出现伪用户气泡或泛化“工作中”文案 |
| 子 Agent 名册是会话级状态：`state.subagents = { revision, childSessionIds, running[], endedTotal, degraded }`；`running` 为 typed 对象而不是字符串数组 | `SubagentDirectoryApplicationService`、`SessionProjectionService`、`ConversationSessionState` | 展开轨迹、500 行窗口或尾部 8 轮裁剪导致名册和头部入口漂移 |
| 同一 run 内存在 `subagent` 行时，删除同 `childSessionId` 的派发 `toolCall` 行 | `ConversationRowNormalizer` | 父会话同时显示工具卡和子 Agent 卡 |
| 派发工具行一旦带 `childSessionId`，直接产出 `subagent` 行（规范身份为 `subagent:*`） | `ConversationRowMapper#promoteDispatchToSubagent` | 历史回放没有 `subagent_start` 帧时也能还原子 Agent 身份 |
| 行进入终态后，迟到的正文/状态不得改回 `RUNNING` | `ConversationRowNormalizer#mergeStatus`、`ConversationRowMapper#resolveStatus` | 已完成工具卡又扫光 |
| run 已终态时，残留 `RUNNING` 的子行跟随 run 终态 | `ConversationRowMapper#resolveStatus` | 刷新后工具卡永远转圈 |
| 工具行按字段级合并：后到的 delta/result 只覆盖自己携带的非空字段 | `SessionProjection#mergePayload` | 迟到帧把 `toolName / toolCallId` 抹掉 |
| `tool_call_delta` 与后续 `tool_call` 共用同一行；临时 `tool:<streamToolKey>` 被规范行吸收 | `TimelineItemProjection#resolveItemId`、`SessionProjection#absorbToolStreamDraft` | 一个工具出现两张卡、参数不增长 |
| 思考/正文段 `isFinal=true` 时只结束当前行，不结束整轮 run | `TimelineItemProjection#resolveStatus` | 思考不折叠、中间回复一直闪光 |
| 实时 run 收口时同步收敛 `turn:*:header` 的 `state / endedAt / activeMs / workSegments`；续跑 run 开始时重新打开为 RUNNING | `ConversationLiveProjector`、`SessionProjection#updatePayload` | 工作结束了“已工作 X”还在计时；续跑仍停在上一轮已完成 |
| 轮次头下发 `activeMs`（首 run 开始 → 末 run 收口）；运行中不下发，由 `startedAt + now` 显示 | `SessionProjectionService`、`buildTurnRenderUnits` | 前端按行时间估算导致实时 42 秒、刷新后 54 秒 |
| 轮次头下发 `runOutcome`（`running / waiting_input / success / incomplete / stopped / failed`）；前端只读它决定停止/缺终答提示 | `ConversationRunOutcomes`、`SessionProjectionService`、`ConversationLiveProjector`、`buildTurnRenderUnits` | 暂停后仍显示“任务已执行完成”，或把缺终答当成成功 |
| HITL 让步帧（`ask_user_question / plan_approval / desktop_control`）携带 `runStatus=waiting_input`；实时轮次头必须是 `WAITING_INPUT / waiting_input`，不能落成 `COMPLETED / incomplete` | `AgentSessionPrinter#isHitlYieldMessageType`、`BaseAgentStreamEventHandler#resolveRunStatus`、`ConversationRunOutcomes` | 实时多出“本轮已结束但没有最终说明”，刷新后才消失 |
| 停止 `result` 帧携带 `runStatus=stopped`，不再被协议层统一标成 `success`；STOPPED 账本摘要中的缺终答文案会被规范停止摘要替换 | `AgentRunStopApplicationService`、`ReactTurnCloseSupport`、`BaseAgentStreamEventHandler`、`ConversationRowMapper` | 实时停止后轮次头停在运行中，刷新前后结论不一致 |
| 工具行缺少 `toolName` 但仍有 `toolCallId` 时显示“工具身份缺失（toolCallId=…）”，不再退化成空壳“工具调用” | `conversationToolTask` | 工具卡只剩一个没有身份的 `tool` 标签 |
| `heartbeat / follow_idle / stream_settle / context_usage` 等传输与运维事件不生成行 | `ConversationRowMapper` | 每轮多出空行噪音 |
| `session_tasks` 落成 `systemNotice` 行，`payload.messageType=session_tasks`、快照在扁平 `payload.stage`；`todo_write` 自身的 `toolCall` 行在 `ConversationRowView` 直接返回 `null` | `ConversationRowMapper`、`ConversationRowView` | 同一 Todo 调用同时出现 `Todo N todos` 和「开始「…」」两张卡 |
| 产物是否成卡按“父子身份”判断：`fileListOnly=true`、或同一轮存在对应 `toolCallId` 的 `toolCall` 行（父行 `tool:` / `tool_call:` 或 payload `toolCallId`）时，`artifact` 行一律不生成文件卡；只有找不到父工具卡的纯文件产物才保留。工具名名单只保留给无父关系、无 `toolCallId` 的历史数据兜底 | `ConversationRowMapper#dropIndexOnlyFileArtifacts`、`AbstractDocRemoteTool#emitFileMessage`、`CodeExecutionTool`、`CliArtifactMaterializer#emitFileEvent`、`WorkspaceFileRegistration#buildFileEvent`、`ImageGenerationTool#emitFileMessage` | 新工具默认多画一张文件卡；OCR / 多模态 / 代码执行 / DeepSearch 刷新前后卡片数量不一致 |
| 保留下来的文档产物 `artifact` 行必须自包含 `previewUrl / downloadUrl / path / title / size`；payload 从 `fileInfo[0]` 读取，再回落到 `artifactRefs` 和顶层字段 | `ConversationRowMapper#payloadOf(ARTIFACT)` | 文件卡只有文件名、没有可读 URL，点击后无法预览 |
| 续跑 run 共享源 run 的持久化 `turn_id`，不重复生成用户输入；`resume_` 前缀只作为旧数据兜底 | `SessionProjectionService`、`ConversationTurnIdResolver` | 续跑覆盖上一轮终答、轮次边界糊在一起 |
| 轮次对象身份只在 `turnRevisions[turnId]` 变化时更新；未变化的轮次复用上一帧 `TurnRenderUnit` | `useConversationProjection`、`buildTurnRenderUnits` | 流式每帧重建全部轮次，已完成轮次和终答 Markdown 跟着重渲染 |
| 快照归一化按 `updatedAt / status / orderKey` 复用未变化的行对象；变化的行只递增所属轮次的 revision | `conversationProjectionStore#reuseUnchangedRow` | 重连/刷新把整表变成新对象，`memo` 全部失效 |
| 工具卡的 askuser / desktop / browser 视图由 `ToolCardModel.presentation` 直接携带；Agent 预览身份只来自 `ToolPreviewRef`，不再回扫父会话任务 | `conversation/render/toolCardModel.ts`、`toolPreviewRef.ts`、`ChatView#openAgentPanel` | 预览身份不再依赖“当前主会话里能不能找到卡” |

### 7.4 已落地代码

| 层 | 入口 |
|---|---|
| domain | `domain/agent/conversation/ConversationRow.java`、`ConversationRowKind.java`、`ConversationRowStatus.java` |
| case | `application/agent/conversation/SessionProjectionService.java`、`SessionProjection.java`、`ConversationLiveProjector.java`、`ConversationRowMapper.java`、`ConversationRowNormalizer.java`、`ConversationSnapshot.java`、`ConversationDelta.java`、`ConversationFrame.java` |
| trigger | `trigger/http/agent/AgentConversationProjectionController.java`（快照 + 观察流） |
| ui | `ui/src/conversation/protocol/`（wire 类型、未知 kind 降级、稳定排序）、`data/`（per-session store + 订阅 hook）、`render/`（按 turnId 分组 + 按 kind 分发）、`SessionPane.tsx` |
| 保护测试 | `ConversationRowContractTest`、`ConversationRowPayloadWireTest`、`ConversationFrameWireTest`、`ConversationRowMapperTest`、`ConversationRowNormalizerTest`、`SessionProjectionServiceTest`、`ConversationLiveProjectorTest`、`TimelineItemProjectionTest`、`rows.test.ts`、`delta.test.ts`、`frameContract.test.ts`、`conversationProjectionStore.test.ts`、`buildTurnRenderUnits.test.ts`、`ConversationTurnView.test.tsx` |

### 7.5 实时增量与观察流

```http
GET /api/agent/conversation/sessions/{sessionId}/rows/stream
Accept: text/event-stream
```

帧序列固定为 `hello → snapshot → delta*`，空闲期发 `heartbeat`。事件名统一为 `frame`，
`data` 是 `ConversationFrame` JSON。

| 字段 | 说明 |
|---|---|
| `protocolVersion` | 当前 `3.0`；主版本不匹配时客户端必须拒绝（2.0 旧连接需刷新） |
| `frameType` | `hello` / `snapshot` / `delta` / `notice` / `heartbeat` / `error` |
| `topic` | 当前固定 `conversation` |
| `sessionId` | 会话 |
| `logEpoch` | 投影纪元；投影重建后变化 |
| `seq` | 该会话内连续水位 |
| `payload` | 按 `frameType` 判别的封闭类型：`ConversationSnapshot` / `ConversationDelta` / 通知 / hello / null |

帧类型与载荷一一对应，前端在 `normalizeConversationFrame` 边界只解析一次，
消费方拿到的是判别联合，不再持 `unknown` 二次猜测。后端对应
`ConversationFramePayload` sealed 类型；`payload` 直接序列化为业务对象，
不额外包一层 `{"snapshot": …}`。契约由同一份
`ui/src/conversation/protocol/__fixtures__/frames.json` 同时约束
`ConversationFrameWireTest`（Java）与 `frameContract.test.ts`（TS）。

增量操作只有五种：`upsertRow`（整行替换）、`appendText`（向运行中的正文行追加）、
`updateStatus`（单向状态迁移）、`removeRow`（同轮终答收敛、子 Agent 规范行替换）、
`updateState`（会话级状态字段级整体替换）。

`ConversationSnapshot.state` 与 `rows` 来自同一份投影，包含：

| 字段 | 内容 | 当前来源 |
|---|---|---|
| `control` | `phase` / `canStop` / `stopState` / `lastError` | 最新轮次头的行状态；无轮次头时回落会话顶层状态 |
| `pendingInteractions` | 仍在等待用户的 HITL 行索引（`rowId` + 类型 + run/turn） | HITL 行的 `hitlStatus` / `resolved` / 行状态 |
| `subagents` | `childSessionIds` / `running` / `endedTotal` | 规范 `subagent:*` 行 |
| `plan` | 最新计划的 `title` / `steps` / `status` | 最新 `plan` 行 |
| `queue` | `items` / `autoDrain` / `pauseReason` | `ai_agent_session_inbox` 的 PENDING / CLAIMED / HELD / FAILED 用户消息；ACK 后消失 |
| `contextUsage` | `max` / `used` / `promptTokens` / `completionTokens` / `sys` / `tools` / `history` / `source` / `breakdown` / `method` / `confidence` / `tokenizer` | `context_usage` 帧的摊平载荷；`used = prompt + completion`，`breakdown` 只描述输入侧；冷回放取最近 run 的 usage 摘要 |

规则：

- 客户端收到 `snapshot` 必须整体替换本地行集合；只应用 `seq == 本地 seq + 1` 的增量。
- `updateState` 是字段级整体替换，不做深合并；只有 state 真正变化时才发，
  普通正文增量不携带 state。
- 前端 HITL dock、停止收口、计划优先读 `state`；`state` 缺失（旧服务端）时
  才回落到行级判断，不能把“没有 state”当成“没有待确认”。
- `context_usage` 不是一行：行投影会把它当噪音丢弃，但它是会话级状态，
  必须由 `SessionProjection.setContextUsage()` 进入 `updateState`。
  前端上下文仪表只读 `state.contextUsage`，没有第二套兜底。
- `SessionProjection.snapshot()` 与 `syncState()` 重新归约 state 时必须带上
  当前 `contextUsage`；漏传会让冷回放和任何状态增量把仪表打回 0。
- 当前不保留增量历史，因此每次建连都由服务端重新给完整快照，不做“补哪一段”的猜测；
  这是协议允许的服务端裁决路径。
- 增量在快照发出前按连接缓冲，避免“先收到增量、后收到快照”。
- 客户端把 16ms 内到达的连续增量合并成一次 `applyDeltas` 提交；跳号仍在入队时立即重连，
  不让错误状态多画一帧。
- `applySnapshot` 不刷新未变化行的 `turnRevisions`；只有实际改动的轮次才递增，
  因此刷新和流式共用同一套轮次身份。
- 活投影在 run 启动时由 `SessionProjectionRegistry` 触发建立，客户端晚连也不会丢掉开头几帧。
- 新会话在首条消息被 POST 接受前还没有 session 行；此时观察流不能返回 500，
  而是空收口让客户端按重连节奏重试。session 落库后同一入口会自然返回真实快照。
- 实时帧与冷回放共用 `TimelineItemProjection` + `ConversationRowMapper`：
  实时链路只多负责“轮次归属”和“增量还是整行”。
- 正文与增量必须读原始载荷，不能读 `TimelineItemView.delta`：domain 投影会对文本做 trim，
  流式增量会因此丢掉首尾空格。
- 队列不是行：`state.queue.items` 只由 Inbox 投影产生，不新增 `queue` row kind，
  不参与排序、轮次分组和滚动锚点。Inbox 写操作发布 `SessionInboxChangedEvent`，
  `SessionProjectionService` 重读 Inbox 后推一条同水位的 `updateState`；前端不本地增删。
- 队列项身份只认 `itemId / clientMessageId`；`preview` 是服务端截断后的展示文本，
  不能反推消息内容。`PENDING / HELD / FAILED` 可取消，`CLAIMED` 只能等待 ACK。
- `FAILED` 表示重试预算耗尽，不再自动唤醒；前端显示失败摘要和“重试”按钮。
  重试只把 Inbox 项从 `FAILED` 重置为 `PENDING`，是否开新 run 仍由服务端唤醒裁决。
- 队列项带 `attemptCount / lastErrorCode / lastErrorMsg / canRetry`；它们只用于展示，
  不能作为前端自行重投的依据。
- 点“继续”只释放 `HELD` 用户消息并强制触发一次唤醒：不能被会话的 `STOPPED`
  状态再次挡回。唤醒成功必须开出新 run，队列项按 `HELD → PENDING → CLAIMED`
  收敛，投递后从 `state.queue` 消失；如果只把状态改回 `PENDING` 而没有新 run，
  属于未实现的继续。
- 协议版本按 `major.minor` 判断：主版本相同兼容，未知字段忽略；主版本不同时
  客户端不落 store、进入明确错误态并停止自动重连，服务端在握手阶段直接拒绝建流。

### 7.5.1 行 payload 判别联合（协议 3.0）

`ConversationRow.payload` 不是自由 map，而是按 `kind` 判别的封闭 schema：

- 后端 `ConversationRowPayload` 为 10 种 kind 各定义一个 record；
  投影内部的 `Map` 只作为归约载体，序列化时统一经
  `ConversationRowPayloads.of(kind, map)` 转成 wire payload，多余键在这里丢弃。
- 前端 `ConversationRow` 是 `ConversationRowBase & { kind; payload }` 的联合，
  `normalizeConversationRow` 按 kind 解析 payload，未知字段不进入结果；
  `payload` 不再出现 `Record<string, unknown>`。
- 工具自有 JSON（`stage` / `input` / `output` / `artifacts` / `steps` /
  `questions` / `answers` / `options`）按不透明值透传，由工具卡适配器解释。
- 协议主版本为 `3.0`：在 2.0 的行 payload 判别联合基础上，
  `state.subagents.running` 改为 typed `RunningSubagent[]` 并新增
  `state.backgroundWorks`、`turnHeader.origin/originMeta`；旧 `2.0` / `1.x`
  客户端/服务端在握手阶段直接拒绝，不做双形状降级解析。

### 7.6 前端消费（Phase 3）

```
rows/stream ──hello/snapshot/delta──▶ sessionConnection（per-session 唯一连接）
                                          ▼
                             conversationProjectionStore（per-session）
                                          │ snapshot 整体替换
                                          │ delta 只在 seq+1 时应用
                                          ▼
                             buildTurnRenderUnits（只按 turnId 分组）
                                          ▼
                   SessionPane → ConversationTimeline → ConversationRowView
```

规则：

- 所有入口只决定 `sessionId`，统一渲染 `SessionPane`；不允许入口自己组装行。
- store 同时保存 `state`（control / pendingInteractions / subagents / plan / queue），
  `updateState` 整体替换。HITL dock 以 `state.pendingInteractions` 为准，
  `control.canStop` 参与停止按钮/loading 收口，计划优先读 `state.plan`；
  这些字段缺失时才回落到行级判断。
- 同一 `sessionId` 的多个入口共享一条 rows SSE：`sessionConnection` 按引用计数
  建连/释放，最后一个消费者释放后 keep-warm 5 秒再断开。`useConversationProjection`
  不再各自建连，避免主会话 + 多个 Agent tab 撞浏览器同源 6 连接上限。
- 跨标签页/窗口只广播水位：每个标签页有独立 `clientId`，通过 BroadcastChannel
  发送 `(sessionId, logEpoch, seq)`，不发送行内容。收到更大水位后先等 200ms
  让本地流追上；仍落后才 `resyncSessionConnection` 重取完整快照。同水位、更小
  水位直接丢弃，旧标签页的迟到广播不会覆盖新状态；同一会话最多 1 秒重取一次。
- store 只在 `frame.seq === local.seq + 1` 时应用增量；跳号、纪元变化、目标行缺失
  一律重新建连取快照，前端不维护“该补哪一段”的游标。
- 同一纪元的迟到短快照不能覆盖已经收到的更长正文（`snapshot.seq < local.seq` 丢弃）。
- `appendText` 只追加到非终态正文行；`updateStatus` 不允许把终态改回 `RUNNING`。
- 轮次边界只由服务端 `turnId` 决定；`buildTurnRenderUnits` 不按时间、run 或行数二次切分。
- 工具卡渲染统一经过 `conversation/render/toolCardModel.ts` 的单一适配器：
  `ConversationRow → ToolCardModel`。卡片类型只由 `payload.output.display.kind`
  决定，`toolRegistry` 只按 `presentation.kind` 分流；通用 / 列表 / 结构 / 说明 /
  字段 / 表格 / 命令 / 文件差异 / 读取 / MCP / 浏览器 / 深度搜索 / Agent / 产物卡
  都只读 display 字段。
  Agent 行仍走独立 `subagent` 行，由同一模型生成 `presentation.view`（`SubAgentDisplay`）；
  AskUser / Desktop / `session_tasks` 各自有只读模型（`hitlCardModel.ts`、
  `sessionTaskCardModel.ts`），canonical 行不再为工具卡构造 `CHAT.Task`。
- 右侧预览面板（`ActionPanel` 一族）统一经过
  `components/ActionPanel/panelTaskModel.ts` 的 `toPanelTaskModel(task)`：
  `useMsgTypes / panelContent / panelResolver / dataQueryModel / ActionPanel`
  只读 `PanelTaskModel` 的扁平字段，不再各自下钻 `resultMap`。
  `status` 取生命周期最靠后的值，迟到的 `running` 帧不会把终态改回运行中。
- `deep_search` 行也走同一模型：`display.kind=deep_search` 携带 query/stage/
  queries/chapters/sources/answer，适配器产出 `presentation.view`
  （`DeepSearchTimelineCardModel`），时间线与主会话只渲染这个视图。
- 工具卡/子 Agent 卡复用 `Dialogue/tools/toolRegistry.tsx` 的叶子组件，输入只来自
  当前行的自包含 `payload`，不再回扫父会话行集合找身份。
- 单轮内部继续复用旧 `Dialogue` 的正式叶子：思考行走 `ThinkingBlock`，过程回复走
  `MarkdownRenderer`，连续工具行按 `buildGroupTitle` 落成 `ToolGroup` 折叠组，
  终答走 `ConclusionSection`（统一处理 `$$$` 文件卡、终答工具栏和全部文件入口）。
  行模式只替换数据来源，不再维护一套简化版视觉。
- 主聊天区工具组折叠态按 `tool-group:<sessionId>:<rowId>` 持久化；会话轨迹和子 Agent
  详情预览使用独立命名空间 `tool-group-inspect:<sessionId>:<rowId>`，并默认展开已完成工具组，
  与主会话的折叠选择互不串用。主会话仍由 `ReplayDisclosure` 决定过程区开合，这样同一份轨迹
  不会因为“运行中挂载”还是“完成后重新挂载”出现两种默认展开态。
- 单轮外壳也与旧 `Dialogue` 对齐：不再额外画时间分割线/轮次边框；附件独立显示在
  用户消息上方；运行中显示 `TurnWorkStatus`，完成后由 `ReplayDisclosure` 控制过程区
  展开（已完成默认收起）；根节点保留 `chat-dialogue` 皮肤，HITL 行复用
  `Timeline.ToolItem` 的问答/计划审批卡片，计划行复用 `PlanSection`。
- 空闲连接由服务端心跳维持；只有连接异常才按 1s→2s→4s→8s→15s 退避重连，最多 8 次，
  之后显示可刷新的错误态，避免空闲会话形成 1 秒重连风暴。重连与 keep-warm
  都由 `sessionConnection` 统一管理，多个面板不会各自重试。
- 服务端心跳每 10 秒一次；客户端 30 秒收不到任何帧（含心跳）就主动断开重开，
  重新取完整快照，避免代理层吞掉上游断连后留下半开连接。
- 身份文案只保留三种：运行中且尚无 `childSessionId` → “正在建立子会话…”；
  终态且账本没有身份 → “历史轨迹不可用”；连接失败 → 明确的读取失败提示。
- 派发卡根节点提供稳定测试属性：`data-testid="agent-dispatch-card"`、
  `data-agent-tool-call-id`、`data-agent-child-session-id`（身份存在时）。
  E2E 按身份属性定位嵌套 Agent，不再用“Agent / 子智能体”等可见文字猜 DOM。

已接入入口：`Dialogue/AgentDetailPanel.tsx`（右侧子 Agent 面板、嵌套 tab）、
`Dialogue/SessionTimelinePreview.tsx`（左侧会话树 / 右侧会话轨迹）、
`ChatView/index.tsx`（主会话）。所有入口共享 `useConversationProjection` 和
`ConversationTurnView`，不存在第二套完成态或轨迹来源。

### 7.7 尚未完成

- ~~文件树仍是“会话产物”口径，不是 workspace 投影。~~ 2026-12-15 已落地按层读取的
  workspace 目录浏览器，见 7.19；聊天任务产物清单仍保留为独立兜底来源。
- 活投影的冷启动是全量重建；长历史会话在每次新 run 启动时会有一次可感知的重建开销，
  后续需要按 run 增量续接。

### 7.8 真实验收确认的归约规则（2026-12-08）

以下规则由真实浏览器会话 + 本机账本数据验收确认，属于 032 方案 A 的当前契约：

- **派发行与规范行按 `toolCallId` 合并**：同一派发既有工具行又有
  `subagent:*:final` 规范行时，只保留一张卡；`toolCallId` 取子 Agent 自己的调用 ID，
  不能回退成父级 `parentToolUseId`，否则孙 Agent 卡会与父卡撞同一个 tab key。
- **子 run 自己的终答不是孙派发卡**：子 Agent 终答即使带父级 `parentToolUseId`，
  只要 `requestId == runId` 且没有 `subAgentId`，就必须留在本轮终答位，不能投影成
  `subagent:*:final` 行。
- **实时 `isFinal=true` 帧是快照**：末帧可能带完整正文；对它只能 `upsert` 整行，
  不能 `append`，否则终答会成倍拼接。
- **run 收口统一收敛 RUNNING 行**：finished 帧到达时，`SessionProjection.finishRun`
  必须把该 run 名下仍为 `RUNNING` 的行（含 reasoning / tool / turn header）一次性收敛，
  迟到的运行态更新不能把终态改回运行中。
- **用户输入只认账本 `run.query_text`**：同一 run 的首帧可能不带 query，后续帧也可能
  一直不带；实时投影必须按 `runId` 回读 Execution Ledger 的提示词补 `userInput`，
  不能依赖事件帧是否携带。冷快照与活投影因此使用同一事实源，刷新后不会出现
  “实时缺提示词、刷新才补回来”。
- **刷新复用活投影**：会话仍有 SSE 订阅时 `querySnapshot` 直接返回同一份内存投影；
  所以上述问题必须在写入投影时就修正，不能指望刷新触发冷重建。
- **活投影的会话级状态跟着帧走**：`SessionProjection` 创建时的
  `status / latestRequestId` 不是常量。新 run 的第一帧（含 `run_wake`）到达时，
  `status` 必须从上一轮的 `CANCELLED/COMPLETED` 推进到 `RUNNING`，
  `latestRequestId` 必须切到新 run，并补一条 `updateState`。否则行已经在长，
  前端仍会停在“已暂停/上一轮”，直到手动刷新重建投影。

### 7.9 主会话 canonical 行（2026-12-08，2026-12-09 全量收口）

主会话只保留一套展示链：

- **生效条件**：生产环境恒为启用（没有运行时关闭开关）；集群模式、普通模式、
  历史 `dataAgent` 会话都走同一套行投影。投影尚未就绪或新消息尚未进入投影时，
  用本地“待发送轮”占位，**不回退旧 `chat.tasks` 渲染**；`hasOlder=true` 也不回退。
- **覆盖范围**：首屏固定 `tailRuns = 12`。更早内容由“加载更早记录”按
  `oldestCursor` 逐页向前补齐，不再一次拉 100 个 run。
- **渲染结构**：仍使用 `VirtualizedTurnList` + 流式尾行（运行中的最后一轮常驻挂载）；
  单轮改由
  `ConversationTurnView` 渲染。用户消息、附件、思考、工具、子 Agent、终答、
  撤销/复制/复盘都从行的自包含 payload 读取。
- **动作语义**：撤销只对最后一轮显示；撤销调用服务端账本级 rewind，软删除
  该轮时间线与 run 行并重算会话汇总，成功后前端重新拉投影快照；不再有
  `undoneTurnId` 本地隐藏。复盘按钮使用 turn header 的 `runIds`。
- **附件**：`userInput.attachments` 只投影 `artifactRole=input` 且 `visibility=visible`
  的产物；输出产物仍由工具/产物行表达，避免同一文件两张卡。
- **时间戳**：冷投影把 `LocalDateTime` 按服务端时区转成绝对时间，
  与实时帧的 `Instant` 对齐，避免相差 8 小时。轮次头、用户输入、正文、工具行
  必须共用 `ConversationRowWireTime` 这一个转换入口；任何一行单独改用 UTC
  都会让轮次开始时间和行顺序错位。工作时长本身以 `turnHeader.activeMs` 为准，
  前端不再用行时间估算。
- **运行中**：保持行渲染。投影还没落 `userInput` 时，当前运行轮用本地输入文本兜底；
  行带上提示词后以行为准。正文增量仍走同一套 `appendText`，不会因为切换渲染源回退。
- **续跑不新开轮**：续跑 run 的 `turn_id` 在账本里继承源 run，属于上一轮的收尾，
  不能再生成“待发送轮”占位。否则续跑刚开始、投影尚未出现 RUNNING 行时，会用
  同一句提示词渲染出第二个用户气泡，等投影到达又消失，表现为执行轨迹重复闪烁。
  前端分组只认服务端下发的 `turnId`；`resume_` 前缀只用于旧数据回退，不再作为
  新链路的轮次事实。
- **旧展示链已删除**：`Dialogue`、`DataDialogue`、`combineData` /
  `handleTaskData` / `buildConversationTaskData`、`useSessionTimeline*`、
  `sessionTimelineChat`、`agentEventProjection`、`timelineFrameProjection`、
  `conclusionEligibility` 均不再存在。`AgentStepTimeline`、旧过程模型
  `agentProcessModel`、`sessionTrace` 和后台结算本地改树也已删除。
  `chat.tasks` 只作为行投影给现有视觉组件的只读适配结果，不是事实源；
  生产代码不再读取 `multiAgent.tasks`，也不存在第二条生成路径。

### 7.10 按 run 分页（2026-12-08）

- 服务端用 `(create_time, id)` keyset 读取游标之前的一页 run，返回旧 → 新；
  `oldestCursor` 指向当前页最老的 run。
- 分页边界如果落在续跑 run 上，服务端会按 `turn_id` 继续向前补齐到该 turn 的
  起始 run，保证同一轮只生成一个 turn header 和一条用户输入。
- 前端 `prependOlderRows` 只做 rowId 合并，不修改 `seq/logEpoch/watermark`；
  同 rowId 以本地现有行为准，历史页不能把实时状态改回运行中。
- 重连快照只覆盖 tail 时，本地已经加载的更早页会保留；只有服务端明确返回
  `hasOlder=false` 才整体收敛为完整历史。

### 7.12 轮次身份落库（2026-12-09）

- `ai_agent_dialogue_run.turn_id` 成为用户可见轮次的唯一事实：
  主 run 写入自身 `request_id`，续跑 run 在创建时写入源 run 的 `turn_id`。
- 迁移脚本 `20261209_dialogue_run_turn_id.sql` 回填历史主 run 与
  AskUser / PlanApproval / DesktopControl 三类续跑；无法追溯源 run 的旧数据
  才退化为自身 `request_id`。
- `SessionProjectionService`、`ConversationSessionBootstrapApplicationService`、
  `runSelection` 都改为显式 `turnId` 优先；`resume_` 前缀判断只保留给旧数据。
- live/cold parity 由 `ConversationProjectionParityTest` 固定：同一 run 的
  实时增量与冷回放必须得到相同的 rowId、kind、status、正文、工具身份和子 Agent 身份。

### 7.11 HITL dock 迁到行（2026-12-08）

- dock 只消费 `ConversationRow(kind=hitl)`：`hitlDockFromRows` 从 `payload`
  还原卡片需要的 `messageType / questionId / approvalId / controlId /
  questions / streamUrl / planContent ...`，不再扫描 `chat.tasks` 猜 pending。
- 同一交互在续跑 run 里再次投影时，按业务身份（questionId / approvalId /
  controlId）以后到的行为准，避免旧 pending 把已回答的卡片顶回来。
- 槽位优先级保持 desktop > ask > approval > composer；行的动作状态优先读
  `payload.hitlStatus`，`resolved` 与行终态只用于兜底，不能被 run 收口误判成
  “还在等用户”。
- 提交答案/批准/完成操作后，服务端在写业务表成功后把同一 `rowId` 原地刷新成
  `COMPLETED`（`resolved=true`、`hitlStatus=answered/decided/completed`）并作为
  `upsertRow` 增量推给所有在线连接；前端不再用本地已决事实抑制行。
- 冷回放仍从 HITL 业务记录还原 answered/decided/completed，因此实时与刷新后的
  结果由同一份事实产生。
- 投影还没有任何行（新会话首帧）时不会回退历史 `chat.tasks`；HITL 卡片等
  canonical 行到达后出现，普通会话不会因为一条旧 pending 卡重新顶掉输入框。

### 7.12 工具卡身份与字段（2026-12-08）

- 工具事件的 `toolCallId / toolName / toolParam / toolResult` 落在
  `eventData` 顶层或 `eventData.toolResult` 里。唯一读取入口是
  `StreamPayloadResolver`：它只合并这两个扁平来源，不再遍历 `resultMap` 链；
  `TimelineItemProjection` 与 `ConversationRowMapper` 共用它。
- `TimelineItemProjection.normalizeUiEvent` 只把身份、状态、delta 写到事件顶层，
  **不再创建或回写 `resultMap`**；回放侧 `TimelineFactAssembler` 的工具/产物补全
  与 `RunFinalEventAssembler.eventData` 终答事件同样只写扁平字段。
- 展示归属的 `runId` 以调用方执行上下文为准；payload 里的 `requestId` 只表达
  来源请求（例如文件事件的 `fileScopeId`），不能反向覆盖当前 run。实时投影还会
  拒绝 `runId == sessionId` 的帧，避免文件/作用域控制事件长出一个永远
  `RUNNING` 的幽灵轮次。
- 回放投影器在信封层直接写 `toolCallId / toolName`，保证实时与冷回放的
  `rowId` 都是 `tool:<toolCallId>`，不会一边是 `item:call_x:tool_result`、
  一边是 `tool:call_x`。
- `tool_call_delta` 不再丢弃：首个 delta 就生成 `TOOL_CALL` 行，`status=RUNNING`，
  并带 `argumentsText / argumentsRaw / argsStreaming / truncated`。
  有 `toolCallId` 时行身份固定为 `tool:<toolCallId>`；首帧没有 id 时用
  `tool:<streamToolKey>` 临时行。后续帧带 id 时由 `SessionProjection` 吸收临时行，
  整轮只保留一张卡。
- 2026-12-10 起，打印器、handler 和回放投影器都不再写 `resultMap`：
  `AgentSessionPrinter`、`BaseAgentStreamEventHandler`、`ReplayProjector.toFrame`、
  `AbstractToolInvocationProjector` 与当时的 `WorkspaceFileUiEventAdapter`
  （已于 2026-12-16 随文件事件链路删除）全部输出扁平字段。
  读取侧也已删除 `resultMap` 链遍历；旧持久化帧不再兼容，不进入新行 wire。
- `tool_result` 行一律落 `COMPLETED`（失败/取消除外）；帧级 `status=running`
  只代表整轮 run 还在跑，不能让已完成的工具卡继续扫光。
- 工具行必须同时带 `payload.messageType` 与 `payload.stage`：前者是卡片
  类型（`deep_search` / `browser` / `tool_result`），后者是事件 `stage`
  子对象里的阶段事实；不能只把它们塞进 `output`，否则专用卡会退化成通用工具卡。
- `deep_search` 行按 `stage.messageType` 还原 `extend / search /
  chapter_summary / report` 阶段，并复用 `DeepSearchPreviewItem`；不能把
  “阶段”当成“卡片类型”再走通用分发。
- `deep_search` 文档与阶段事件必须透传 `publishedDate / faviconUrl / author`：
  `DeepSearchResponse.SearchDoc` 顶层字段优先、`data` 兜底，`DeepSearchStageEventMapper`
  与 `DeepSearchStructuredResultBuilder` 不得丢弃；前端 `MESSAGE.Doc` →
  `DeepSearchCardItem` 过滤 `unknown` 后只向来源卡片展示 favicon 与短日期，
  `DeepSearchChapterPanel` 的来源比较需包含这些新字段。
- `hitl` 行由 `hitlCardModel.ts` 一次解析成
  `ask_user / plan_approval / desktop_control` 三种只读模型；主行渲染直接
  消费模型，不再构造旧任务对象交给 `ToolItem`；`Dialogue/Timeline.tsx`
  旧入口已删除，canonical 行是唯一入口。
- `plan_approval` 行只渲染只读 `PlanPreviewCard`；交互审批唯一入口是底部
  `PlanComposerBar`。批准后计划卡保留并优先展示 `editedPlanContent`，
  被取代的 `tool:<toolCallId>` 运行行由 `ConversationLiveProjector` 收掉。
- `desktop_control` 行在时间线只渲染只读 `DesktopControlToolCall` 紧凑工具行；
  可操作的 `DesktopControlCard` 只由底部 HITL dock 渲染，避免同一请求出现两张
  完整卡片。桌面控制完成并关闭预览后，前端按 `desktopTabKey(identity)` 关闭
  右侧桌面预览 tab；被取代的 `tool:<toolCallId>` 运行行同样由
  `ConversationLiveProjector` 收掉（三条 HITL 链路共用收口规则）。
- 目录行只有 `tool_call` / `tool_result` 时，`ConversationRowMapper` 仍按
  `toolName=deep_search` 补最小阶段：运行中为 `extend`、终态为 `report`，
  查询方向取自工具入参。阶段帧是瞬时事件，不能因为目录行没有帧就让
  刷新后的富卡退化成普通工具行。
- `report` 阶段可能只有顶层 `query` 而没有 `searchResult.query`；卡片标题
  必须按 `chapterTitle → searchResult.query → query → 默认文案` 回退。
- `extend` 阶段进入 `cancelled/failed` 终态后必须停止 `loading`，显示
  “已停止”，不能继续显示“正在搜索”。
- 专用卡适配层只读 `display.kind=deep_search`；`query / queries / chapters /
  sources / answer` 都是 display 的一等字段，不再生成 `task.resultMap` 信封。
- `browser` 行复用旧 `ToolItem` 的步骤卡；`session_tasks` 行复用
  `SessionTaskList`，并通过同一轮行派生的 `chat.tasks` 取得上一份 Todo
  快照做差异。
- 轮次头以持久化 `origin=backgroundResult` + `originMeta` 识别后台结果轮；
  前端不画用户气泡，有有效 `originMeta` 时显示服务端标题，否则安全降级为无标题。
  `payload.runKind` 只保留为历史诊断/旧数据兜底，不再作为渲染依据。
- summary 首屏只带轮头 + 终答时，终态轮（停止/失败）默认展开过程区；
  `ConversationTurnView` 必须在过程区打开且 `hasTrajectory=true` 时
  自动补拉一次完整轨迹，不能等用户先“折叠再展开”。否则过程区会
  一直空白，看起来像历史执行轨迹丢失。

### 7.13 行投影批量事实边界（2026-12-09）

- `SessionProjectionService` 不再在 run 循环里逐条 `queryRunReplay`；整页 run
  先走一次 `queryRunReplaysForRows`，replay projector 仍按 run 顺序逐个执行。
- 行投影只消费 replay 后的 timeline items，因此批量事实入口
  `queryRunFactsForRows` 只读 run / LLM / tool / artifact；working-memory
  conversation、compaction、memory fork 与 context usage 不参与行展示，
  不在首屏加载。
- 时间线目录按 requestId 批量读取一次；artifact 已随 run 摘要加载时不再重复
  查询产物表。
- 批量事实异常或结果缺项时保留逐 run 兜底，日志带 runCount / requestId；
  页面不能因为批量优化整体空白。
- 行投影构建超过 500ms 打 warn，带 sessionId / runCount / rowCount / elapsedMs。
- 前端 projection store 保留最近 8 个非活跃会话；活跃订阅按引用计数保护，
  主会话、左侧树、右侧面板共享同一会话时不会被误淘汰。

### 7.14 工具行身份与停止终态（2026-12-09）

- 实时 `tool_result` 的 typed payload 在进入行投影前必须转成 wire 形状
  （`Map/List/标量`）；直接把 `ToolResultStreamPayload` 对象放进
  `eventData.toolResult` 会让行投影跳过 `toolName/toolParam`，工具卡退化成
  `tool` 空壳。
- 冷回放的目录行按 `toolInvocationId`（缺失时按 `toolCallId`）回查
  `ai_agent_tool_invocation`，补齐 `toolName/toolParam/toolResult/errorMsg`
  和子 Agent 身份；目录行不再依赖“必须存在完整 replay frame”才能显示工具名。
- `TOOL_CALL` 行要有可读名字（`toolName` 或可回查的 `toolInvocationId`），
  同时要有稳定身份（`toolCallId / streamToolKey / toolInvocationId`，
  或 `tool:*` itemId）；只有名字的 draft 先不入行，前端也不再用字面量 `tool` 兜底。
- 停止不是“缺少终答”：`RunReactLoopNode` 在取消后跳过终答解析，
  `ReactTurnCloseSupport.closeStoppedTurn` 统一写 `STOPPED`、发送停止提示并释放
  claim；成功收口不得覆盖既有停止终态。

### 7.15 行投影的抗坏数据与停止自描述（2026-12-09）

停止竞态下，账本可能先落下 `run:<requestId>:final` 目录行，而对应的
`result` 事件还没写；`ConversationRowMapper` 仍必须以“候选事实”读目录行，
不能让投影本身成为新的故障点。

| 契约 | 实现位置 | 解决的问题 |
|---|---|---|
| 未知/空 `logicalType` 统一归 `unknown`，并入不可渲染集合；不得把 `null` 传进 `Set.of(...).contains` | `ConversationRowMapper#logicalType`、`NON_RENDERABLE_LOGICAL_TYPES` | 半条事实让 `/rows/stream` 抛 NPE，整条会话行流 500 |
| 单条时间线项映射异常只跳过该条并 warn；单个 run 映射异常只丢该 run | `ConversationRowMapper#mapRun`、`SessionProjectionService#runRows` | 一条坏数据拖垮整个会话快照 |
| `run:*:final` 目录行自描述：`itemId/kind/phase/status/sourceType` 足以识别终答，正文优先助手文本、回落 run 终态摘要；仍为空则显式不可渲染 | `ConversationRowMapper#mapRunFinalRow`、`TimelineItemProjection#fromDirectory` | 目录行依赖 `eventData.messageType` 才有身份 |
| `STOPPED` 终态必须写规范摘要；账本摘要为空时结算/回放/投影统一补 `ExecutionLedgerConstants.STOPPED_USER_FACING_SUMMARY` | `DefaultRunCanceller`、`DefaultRunSettlementService`、`RunFinalEventAssembler`、`ReplayProjector` | 目录行与 `result` 事件各写半条，停止后没有可读终答 |
| 前端在停止请求被后端接受后先清本轮 `loading`、置 `metrics.status=STOPPED`，再由账本回放校正 | `useConversationStream#applyStopAcceptedToChatList` | 回放失败时停止按钮永久留在界面上 |

### 7.16 两阶段懒加载（2026-12-10）

第一层按轮分页保持原样：首屏只取最近 `12` 个 run，向上翻页走
`/rows/older`，按 rowId 合并。第二层是轮内轨迹按需加载：

| 层 | 首屏 | 展开后 |
|---|---|---|
| 轮次 | 最近 12 个 run | 点“加载更早记录”按页补齐 |
| 轮内轨迹 | 轮头 + 用户输入 + 最终答复 + 产物 | 点该轮的“已工作 X”展开，按轮补完整行 |

规则：

- `/rows`、`/rows/older`、`/rows/stream` 的 `detail=summary` 只影响**已完成**轮次；
  运行中 / `WAITING_INPUT` 轮次始终返回 full，避免流式正文或 HITL 卡片缺失。
- 轮头 payload 固定带 `toolCount / stepCount / hasTrajectory`；
  `hasTrajectory=true` 且行里没有 `toolCall/reasoning` 时，前端才认为轨迹未加载。
- 按轮补齐走 `sessions/{sessionId}/turns/{turnId}/rows`；
  最近窗口找不到时服务端优先按 `turnId` 调用 `queryRunsByTurnId` 直接定位该轮
  （包含 resume 续跑段），只有历史脏数据缺少 `turn_id` 时才走有界兼容扫描；
  按 requestId 定位轮次也优先走 `queryRunSummary(requestId)`，不再无条件扫描 5000 run。
- 补回的行只做 rowId upsert（`mergeRows`），**不改变** `seq / logEpoch / state`；
  它只补行，不是快照，禁止整体替换。
- 展开入口复用现有 `ReplayDisclosure`（“已工作 X” + 箭头），不新增一套视觉语言。
- 停止/失败轮次首屏可能只有轮头 + 终答；即使 `hasTrajectory=false`，前端也保留
  展开入口并补拉一次。父 run 的派发工具行若未落账，`SessionProjectionService`
  用会话账本 `parent_session_id` 的直接子会话补 `subagent` 行（身份来自账本），
  插在该轮终答之前，避免“已停止 X”不可点击或刷新后轨迹消失。
- `VITE_TURN_SUMMARY_FIRST=0` 可退回整轮全量；默认开启。

### 7.17 会话级名册、目录与后台结果轮（2026-12-14）

- `state.subagents` 由 `SubagentDirectoryApplicationService` 从直接子会话、
  后台任务与派发工具三路事实按稳定身份合并，**不由 `fromRows()` 重算**；
  `mergeRows()` / `prependOlderRows()` 只合并时间线行，不得覆盖或清空
  `state.subagents` 与 `state.backgroundWorks`。
- 直接子 Agent 目录走 `GET /api/agent/conversation/sessions/{sessionId}/subagents`：
  `endedCursor` 为 opaque base64url `(endedAt, childSessionId)`，默认页大小 20、
  最大 100；坏游标返回结构化错误；`/tree` 的 100 节点上限不再影响头部名册。
- 实时帧 `run_wake` 在进入投影时保留 typed `origin` / `originMeta`；生命周期帧
  (`run_wake` / `run_wake_failed` / `background_task_settled` / run 收口 /
  `subagent_start` / `subagent_end`) 在同一会话锁内刷新 roster 与
  `backgroundWorks`，不采用 fire-and-forget 异步合并。
- 名册/目录查询失败时保留上次已知结果并标记 `degraded=true`，前端显示错误与重试，
  不清空头部会话树按钮。
- 空闲后台完成仍开独立 turn，但 `turn_origin=backgroundResult`、
  `turn_origin_meta_json` 保存有界来源元数据；活跃父 run 的后台通知继续走同轮
  steer/drain，HITL resume 继承原 `turnId` 且不被后台结果污染。

### 7.18 单轮只读展示回放（2026-12-15）

只在终答工具栏增加“回放本轮执行轨迹”入口，回放的是已经落库的展示事实，
不是执行回放：

```http
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay?protocolVersion=3.0
```

- 后端一次返回 `{ protocolVersion, sessionId, turnId, requestId, root, subSessions, meta }`；
  `root` 与每个 `subSessions[].snapshot` 都是既有 `ConversationSnapshot`，行结构、
  `rowId`、`orderKey`、`payload` 与真实聊天完全一致，不新增 wire 字段或数据库表。
- `SessionProjectionService#queryTurnRowsCold` 绕过 live projection 与冷缓存，按 `turnId`
  冷读整轮（含 HITL `resume_` 续跑 run）；`ConversationTurnReplayApplicationService`
  依据 `subagent` 行、直接派发与直接子会话关系递归装配子 Agent 树，带 `visited`、
  `MAX_DELEGATION_DEPTH` 与 `MAX_SESSION_TREE_SIZE` 上限，缺失/省略的子会话记入
  `meta.missingSubSessionIds` / `meta.omittedSubSessionIds`，不伪造轨迹。
- 前端 `ui/src/conversation/replay/` 只把最终 rows 转成确定性本地增量脚本：
  正文按有限块 `appendText`；工具卡先 `RUNNING` 再恢复记录终态；HITL 先等待态再恢复
  记录答案；父会话播到 `subagent` 派发卡时启动对应子会话；最后一步 `final` 快照严格
  收敛到后端原始 rows。
- 播放节奏按“能慢慢看清”的本地模拟速度执行：正文每块约 `110ms`、文本行收口约 `220ms`、
  工具运行态约 `900ms`、子 Agent 与 HITL 等待态约 `1000ms`、最终收敛约 `240ms`；
  长文本最多切 72 块、目标每块约 12 个字符。它们只是前端播放节拍，不代表原始墙钟耗时。
- 回放归约复用 `conversationProjectionStore#applyConversationDeltaWork` 与
  `buildTurnRenderUnits`；渲染复用 `ConversationTurnView` / `ConversationRowView` /
  `ToolGroup` / `ConclusionSection`，子会话复用 `AgentDetailPanel` / `SessionPane`，
  不存在独立回放卡片或第二套折叠逻辑。
- 回放状态写入独立本地 projection，不写全局 store、不建立 SSE、不调用发送/停止/
  HITL/刷新接口；回放期间子会话隐藏 `SessionComposer`。`TurnReplayContext` 用
  `rootSessionId`、`turnIds` 与 `turnRunIds` 隔离会话与轮次，切换会话或卸载时清理
  定时器与本地状态；重播、跳过、暂停、继续都在本地完成，不重复请求后端。
- 代码入口：`ConversationTurnReplay.java`、`ConversationTurnReplayApplicationService.java`、
  `AgentConversationProjectionController#turnReplay`、
  `ui/src/services/conversationReplay.ts`、`ui/src/conversation/replay/`、
  `ui/src/components/Dialogue/AgentDetailPanel.tsx`、`ui/src/components/ChatView/index.tsx`。
- 回放控制条位于消息正文上方，必须保持可命中：开始回放时 `ChatView` 把头部智能体
  面板切回 `mini`；智能体面板自身也支持点击外部与 `Esc` 收起。否则浮层会盖住
  “暂停 / 重播 / 跳过 / 退出”，用户看到按钮却点不到。
- 保护测试：`ConversationTurnReplayApplicationServiceTest`、
  `AgentConversationProjectionControllerReplayTest`、`replayScript.test.ts`、
  `replayProjection.test.ts`、`ConversationTurnView.test.tsx`、
  `AgentDetailPanel.test.tsx`、`MessageToolbar.test.tsx`、`ConclusionSection.test.tsx`、
  `SubAgentsPanel.test.tsx`。

### 7.19 普通 Agent 执行轨迹懒加载与读路径性能（2026-12-15）

本节只描述普通聊天/子 Agent 面板的按需读取；7.18 的单轮只读展示回放及其
`ConversationTurnReplayApplicationService` / `ui/src/conversation/replay/` 不在本次
改造范围。两者共享 `ConversationSnapshot`、`ConversationRow` 与 `SessionPane` /
`ConversationTurnView` 渲染，但加载边界不同。

- **普通轨迹只在面板打开时订阅**：主会话只读自己的 `rows` / `rows/stream`；子 Agent
  卡片所需的 `childSessionId`、`childRequestId`、`toolCallId` 等来自父行与轻量名册，
  不预取子会话 `rows`。`AgentPreviewTab` 用 `useExistingConversationProjection` 只读
  已存在的来源会话 store，不再为找卡片身份新建 SSE；`AgentDetailPanel` 以
  `panelOpen && !replayHostActive` 作为普通订阅 gate，孙 Agent 继续逐层打开、逐层加载。
- **运行中与已结束体验不变**：运行中子会话继续使用快照 + 增量 SSE；已结束子会话展示
  落库轨迹；关闭面板/切换会话时沿用 `sessionConnection` 租约释放与缓存清理。未新增
  轨迹 API、`ConversationRow` 类型或专用渲染组件。
- **子 Agent 目录拆分读取**：`SubagentDirectoryApplicationService` 把运行中名册与已结束
  分页拆开。`queryDirectory` 不再每页调用三路各 500 条全量 `load`；第一页合并无子会话
  终态后台任务，已结束页只查当前 cursor 页，并按页内 `childSessionId` 批量补派发/后台
  任务元数据；`endedTotal` 用 SQL 计数，`revision` / `degraded` / cursor 语义保持。
  `SessionProjectionService` 的主快照只读取运行中名册与当前行涉及的子会话条目。
- **老轮次直接定位**：`SessionProjectionService#resolveTurnIdForRequest` 先
  `queryRunSummary(requestId)` 校验会话并取 `turnId`；`findTurnRuns` 先
  `queryRunsByTurnId(sessionId, turnId)`，继续按 `create_time ASC, id ASC` 保留 resume
  续跑段。只有历史数据 `turn_id` 为空时才走有界兼容回退。
- **工作区按层读取**：切换会话不再预扫工作区。`GET /api/agent/workspace/files/tree`
  新增可选 `includeDirectories=false`；右侧目录浏览器显式传
  `maxDepth=1&includeDirectories=true&path=<当前层>`，只加载当前目录层，展开子目录
  才请求下一层。目录条目为 `directory=true / size=0 / contentType=null`，路径仍受
  `WorkspacePathGuard` 约束；默认 `false` 保持旧文件清单兼容。
- **事件与文件解析**：文件系统 watcher 通过 `workspace.watch` 会话通知刷新工作区；
  已加载目录只刷新受影响目录，未打开时不注册 watcher、不发请求。工具卡/文件卡
  点击改走 `resolveWorkspaceFileByPathWithStat` + `files/stat`，不再为了解析一个路径
  刷新整棵树。`useSessionWorkspaceFiles` 仅保留为显式完整清单能力。
- **代码入口**：`SessionProjectionService`、`SubagentDirectoryApplicationService`、
  `ExecutionLedgerQueryService`、`LocalFsWorkspaceProvider`、`WorkspaceFileApplicationService`、
  `AgentWorkspaceController`、`AgentDetailPanel`、`AgentPreviewTab`（`ChatView/index.tsx`）、
  `useConversationProjection`、`useWorkspaceDirectoryBrowser`、`WorkspaceFileTree`、
  `WorkspaceHomePanel`、`TaskFileSidebar`。
- **保护测试**：`SessionProjectionServiceTest`、`SubagentDirectoryApplicationServiceTest`、
  `LocalFsWorkspaceProviderTest`、`WorkspaceFileApplicationServiceTest`、
  `AgentDetailPanel.test.tsx`、`AgentPreviewTab.test.tsx`、
  `useWorkspaceDirectoryBrowser.test.tsx`、`WorkspaceFileTree.test.tsx`、
  `workspaceFiles.test.ts`、`useSessionWorkspaceFiles.test.tsx`。

### 7.20 工具卡 Display 协议（2026-12-16）

工具卡从“字段袋 + 多源解析”切换为“canonical 行 + 独立 display 判别联合”：

- **三层数据面**：模型看 `llmObservation`；账本保留完整 `tool_result` /
  `structuredOutput` / artifacts；前端工具卡只看 `payload.output.display`。
- **wire 收窄**：`toolCall.payload` 只保留 `toolCallId / streamToolKey / toolName /
  status / inputText / input / output{text,display,truncated} / error{code,message} /
  artifacts / childSessionId / childRequestId`。旧 `messageType / stage /
  argumentsText / argumentsRaw / argsStreaming / displayName / truncated` 不再出现在
  工具行上。
- **display 投影唯一入口**：`ToolDisplayProjector` 由 `ConversationRowMapper`
  调用，实时与冷回放共用。当前 `kind`：`text / exec_command / write_stdin /
  code_execution / code_mode / host_cli / search / web_fetch / todo /
  task_stop / message / plan_guidance / plan / ask_user / skill / file_diff / read /
  browser / web_search / deep_search / agent / artifacts / mcp`。五个终端族工具各自使用同名
  `display.kind`，由 `ToolDisplayProjector` 的独立方法投影，不再共用旧的
  `command / bash` 展示类型。
- **Agent 卡判定**：`agent` 只表示真实子 Agent 派发或后台续跑，不表示 Agent 管理工具。
  `agent_list` 落到 `list`；`task_stop` 落到 `task_stop`；`send_message` 所有投递模式
  都落到 `message`，`resumed_background` 不再伪装成 Agent 卡；`Agent` / `Task`
  缺真实身份或派发被拒绝时落到 `text`。
- **ZCode 对齐卡片**：`exec_command / write_stdin / code_execution / code_mode / host_cli /
  search / todo / task_stop / message / plan_guidance /
  plan / ask_user / skill / mcp` 各自只投影 ZCode renderer 真正展示的字段。
  `search` 不可展开；`web_search` 显示 `聚合检索「query」` 与耗时（展开后摘要仍常驻），
  展开显示 `hits` 的站点图标、下划线标题和域名列表（不铺原始 JSON；图标优先用搜索源
  返回的 `faviconUrl`，源未提供或加载失败时经后端解析，仍失败回退首字母圆标；有有效
  `publishedDate` 时显示短日期标签，`imageUrls` 非空时最多显示 3 张缩略图，未请求或无图时
  不显示图片墙）；DeepSearch 来源卡片（`SearchListRenderer`）同样显示 favicon 回退与短日期，
  不展示 `author` / `timeFilter`；终端族不展示
  `web_fetch` 折叠显示 `阅读 <domain>` 与耗时，整段为可点击外链，直接打开抓取 URL；
  终端族不展示
  exit_code / duration / produced_files；
  `code_execution` 保留原来的 Python 入参代码展示，出参只显示最终执行结果，直接
  接 `ExecuteOutput`，不额外增加标题或操作按钮，也不展示状态、截断或同步字段；
  终端族与浏览器卡优先展示模型填写的 `intent`（缺失时回退命令 / 源码），所有工具卡的
  头部摘要、次级文本、文件 chips 与 diff 计数在折叠和展开态都常驻，不随展开收回，
  展开后的命令、代码与输出统一使用 `text-ui-caption`（13px）；
  `code_mode` / `code_execution` 的结构化结果在投影层剥离
  `exit_code`、`duration_ms`、`truncated`、`hostExec*` 等包装，只保留最终文本；
  `code_mode` 有 `preview` / `stdout` / `result` 等主输出时只展示主输出；
  `browser` 投影 `command` / `output`，失败时从 `detail.stderr` 提取具体 `error.message`；
  冷回放由 `BrowserToolInvocationProjector` 保留失败时的结构化 `tool_result`（含 `detail`），
  不再只回放 `errorMsg` 错误码；`image_generation` 回放的 `tool_result` 事件携带
  `artifactRefs`，保证刷新后仍能渲染图片小窗；
  图片生成只投影图片 `files` 与预览 URL，前端在工具行下方显示图片小窗而不是结果文本；
  `image_ocr` 只投影识别文本且参数仅保留 `file_path`；
  `todo` 展示步骤与完成计数；`mcp` 结果是一级内容，说明和参数收进二级“调用详情”，
  compact 短文本直接显示，其余结果进入可滚动的 ZCode 风格 `CodeBlock`（JSON 语法高亮、
  自动换行、复制，不按前 8 行截断）。
- **右侧自动跟随边界**：`isWorkspacePreviewableTask` 只放行文件产物、成功 `run_sql`、`deep_search`、`browser`、
  `plan` 这类有实际右侧预览内容的工具项才会自动打开任务 tab。MCP、Search、
  Todo、`task_stop`、`send_message` 等工具只在时间线工具卡内展示；终端族不打开右侧预览；
  MCP 原始 `result` 不进入 `ActionPanel`，也不会因流式自动跟随生成右侧原始 JSON 面板。
- **任务预览主文件回退**：`resolveFilePreviewPrimaryFile` 先按路径命中会话文件目录；目录
  未命中且 `display.kind=artifacts` 时回退到 `display.files[].url`，避免刚生成的图片在
  目录刷新前退化成纯文件名文本。任务 tab 标题取 `toolLabel(toolName)`（生图为“生成图片”）。
- **MCP 服务名事实**：服务可读名（配置里的 `mcpName`）随工具元数据写入
  `input.__mcpServerName`，说明写入 `input.__toolDescription`，投影时两者都不进入
  `parameters`。FQ 名里的服务段只用于路由，不能反解展示名：中文名归一化后会退化成
  ASCII 片段。工具行合并（ToolCall 包装帧 + 真实工具帧 + 终态帧）后必须按合并事实
  重新投影 `display`，否则卡片会在终态退回归一化片段。
- **前端收口**：`normalizeToolDisplay()` 在边界做白名单归一化，未知 `kind`
  降级为 `text`；`toToolCardModel(row)` 只按 `display.kind` 生成
  `presentation`，不再读 `stage / messageType / resultMap / rawResult`。
- **入口唯一**：主会话、子会话预览与精品详情都只消费 `ConversationRow`；
  精品详情通过只读 projection 注入，没有旧任务适配器。
- **HITL 独立**：ask-user / desktop / plan-approval 的交互仍由 `hitl` 行承载；
  `AskUserQuestion` 同时有一条 `display.kind=ask_user` 的工具卡，只展示题干与答案，
  不复制选项列表，也不接管作答交互；`desktop_control` 时间线只读、dock 可操作，
  完成后关闭对应桌面预览 tab。
- **URL 边界**：文件类 display 保留 name/path/mime/size；图片生成等需要前端直接预览的
  产物可在 `files[].url` 携带预览地址，只供 UI 缩略图与打开预览使用，不进入模型
  observation 或工具摘要文本。
