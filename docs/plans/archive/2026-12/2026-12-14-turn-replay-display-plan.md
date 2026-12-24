---
title: 单轮执行轨迹回放（只读展示）开发计划：复用同一渲染链路与子 Agent 树
type: plan
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-15
scope: ui + trigger + case + domain + docs
supersedes:
superseded_by:
---

# 单轮执行轨迹回放（只读展示）开发计划：复用同一渲染链路与子 Agent 树

> 2026-12-22 王确认免验收，直接归档。

## 1. 结论

本次实现的是**纯展示回放**，不是执行回放：

- 点击某一轮最终回复下方的“回放”按钮；
- 后端**只读** Execution Ledger 与已有冷投影结果，用一次请求返回这一轮完整的展示行数据和子 Agent 回放树；
- 前端使用本地回放控制器，把返回的数据转换成与实时聊天相同的 `ConversationRow` 增量序列，再走同一套 projection 归约、`buildTurnRenderUnits` 和现有对话组件；
- 全程不调用模型、不执行工具、不写执行账本、不写工作记忆、不写 Session Inbox，也不建立会话 SSE 连接；
- 子 Agent 不作为普通工具卡处理，而是按独立子会话组成的“回放树”一起返回和播放，但渲染仍然复用现有 `AgentDetailPanel` / `SessionPane` / `ConversationTurnView` 组件。

核心约束只有一句话：**只替换数据来源和播放时钟，不复制任何渲染组件，不新增第二套卡片、折叠或状态机逻辑。**

## 2. 背景与问题

### 2.1 当前现状

当前主聊天已经统一到 canonical 行链路：

```text
Execution Ledger / ReplayProjector
        ↓
SessionProjectionService + ConversationRowMapper
        ↓
ConversationSnapshot / ConversationRow 增量
        ↓
前端 conversationProjectionStore
        ↓
buildTurnRenderUnits
        ↓
ConversationTurnView / ConversationRowView / ToolGroup / ConclusionSection
```

相关证据：

- 主聊天使用 `useConversationProjection` 和 `ConversationTurnView`：
  `ui/src/components/ChatView/index.tsx:506`、`ui/src/components/ChatView/index.tsx:2106`。
- 轮次渲染、工具组折叠和最终结论：
  `ui/src/conversation/render/ConversationTurnView.tsx:102`（`buildRenderBlocks`）、
  `ui/src/conversation/render/ConversationTurnView.tsx:497`（`ToolGroup`）、
  `ui/src/conversation/render/ConversationTurnView.tsx:542`（`ConclusionSection`）。
- 最终回复工具栏：
  `ui/src/components/Dialogue/ConclusionSection.tsx:71`（`MessageToolbar`）。
- 实时行归约：
  `ui/src/conversation/data/conversationProjectionStore.ts`、
  `ui/src/conversation/data/useConversationProjection.ts`。
- 后端冷投影和单轮行读取：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java:140`
  （`queryTurnRows`）、
  `SessionProjectionService.java:558`（`coldProjection`）、
  `SessionProjectionService.java:178`（`findTurnRuns`）。
- canonical 行映射：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:97`
  （`mapRun`）、`ConversationRowMapper.java:255`（`mapItem`）。
- 现有单轮行与回放接口：
  `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java:67`
  （`/rows`）、
  `AgentConversationProjectionController.java:101`（`/turns/{turnId}/rows`）、
  `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationHistoryController.java:328`
  （单 run `/runs/{requestId}/replay`）。
- 现有 `ReplayDisclosure` 是“展开/折叠过程 + 按需补拉历史回放”，不是逐块重放动画：
  `ui/src/components/Dialogue/ReplayDisclosure.tsx:121`。
- 子 Agent 已有独立子会话与独立展示链路：
  `ui/src/components/Dialogue/AgentDetailPanel.tsx:122`（`useConversationProjection(childSessionId)`）、
  `AgentDetailPanel.tsx:389`（`SessionPane`）、
  `AgentDetailPanel.tsx:429`（`SessionComposer`）；
  账本侧已有会话树与直接派发查询：
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java:192`
  （`querySessionTree`）、
  `ExecutionLedgerQueryService.java:209`（`queryDirectSubagentDispatches`）。
- 子 Agent 边界约定见 `docs/rfcs/0002-child-session-replay-boundary.md`：
  子 Agent 是独立子会话，不把子会话明细直接合入父会话时间线。
- 当前回放数据已经包含思考、中间回复、工具调用、工具结果、产物等事实：
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java:104`
  已装配 LLM、工具、结构化工具输出和产物；现有回放投影入口为
  `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/ConversationHistoryReplayService.java:176`。

### 2.2 仍然缺少的能力

当前只缺“按真实渲染链路逐块播放”的能力：

1. 没有“单轮最终回复下方，点击后重放这一轮”的入口；
2. 没有一次请求返回“整轮 + 子 Agent 回放树”的只读接口；
3. 没有把最终行数据转换成逐块展示节奏的本地回放控制器；
4. `AgentDetailPanel` 只能订阅真实 `childSessionId` 的行流，不能注入本地回放 projection。

### 2.3 为什么不能直接复用旧回放或重新执行

- 不能重新执行：本需求明确不调用模型、不执行工具，回放只消费已经落库的事实。
- 不能直接依赖旧 `replayFrames` 路径做动画：主聊天现在消费 canonical rows；如果回放走旧的 `replayFrames` / `ChatItem` 路径，就不是“同一套渲染逻辑”，会掩盖真实的显示偏差。
- 不能只把最终 rows 切片展示：那样会绕过 `conversationProjectionStore` 的增量归约、状态变更、工具组折叠和加载态，不能验证真实渲染链路。
- 不能把子 Agent 明细塞进父会话 rows：这违反既有子会话边界，也会让父子卡和预览面板的关系失真。

## 3. 目标与非目标

### 3.1 目标

1. 在某一轮最终回复下方增加“回放”按钮，只回放该轮执行轨迹。
2. 点击后**只发起一次**只读 HTTP 请求，拿到该轮及所有相关子会话的完整展示数据。
3. 前端用返回数据构造本地增量序列，**复用真实聊天的同一套组件与渲染逻辑**：
   - `ConversationTurnView`
   - `ConversationRowView`
   - `ToolGroup`
   - `ConclusionSection`
   - `SessionPane`
   - `AgentDetailPanel`
4. 模拟真实展示节奏：
   - 思考文本和助手回复文本逐块追加（本地切分，不要求原始 token 边界）；
   - 工具卡从运行态进入记录中的最终状态；
   - 工具组折叠/展开沿用现有逻辑；
   - HITL 显示等待态后再显示记录中的答案；
   - 最终回复在结尾重新流式呈现；
   - 播放过程较快，并可暂停、继续、重播、跳过到结束和退出。
5. 子 Agent 及其子 Agent 树按会话树一起回放：
   - 父会话播到派发卡时，子会话回放开始；
   - 点开子 Agent 面板时，展示的仍是同一个 `AgentDetailPanel` 组件，但数据源切换为该回放树中的本地 projection；
   - 父卡状态与子会话播放进度保持和记录一致。
6. 回放完全只读、彼此隔离：
   - 不写真实会话 store；
   - 不建立 SSE 连接；
   - 不触发任何发送、停止、重试、HITL 提交或会话刷新请求；
   - 切换会话、退出或卸载时清理定时器和本地状态。

### 3.2 非目标

- 不做“执行回放 / Cassette 回放 / 重新驱动 Agent 运行时”。
- 不重新调用 LLM，不重新执行工具、MCP、浏览器、沙箱或文件系统操作。
- 不新增数据库表、不修改 Execution Ledger 表结构、不新增消费模型请求或工具参数的录制字段。
- 不做独立回放库、冻结快照管理或跨会话分享；这些留作后续独立需求。
- 不新建独立的回放卡片、回放时间线或回放状态机；不在回放里重算工具组折叠规则。
- 不改现有 `/runs/{requestId}/replay` 的兼容语义，也不移除 `ReplayDisclosure` 的展开/折叠能力。
- 不追求还原原始 token 粒度和原始墙钟耗时；只保证内容、顺序、状态和最终画面一致。
- 不回放不属于本轮 `turnId` 的历史轮次；后台唤醒产生的独立新轮次不作为本轮回放的隐式子项。

## 4. 成功标准

### 4.1 功能验收

- [x] 在已结束且有最终回复的轮次下方显示“回放”按钮；运行中的轮次不显示或禁用。
- [x] 点击后只出现一次回放数据请求，不产生 SSE、模型、工具或写接口请求。
- [x] 回放顺序与账本中的顺序一致：用户输入 → 思考 → 中间回复 → 工具调用与结果 → 下一轮模型 → 最终回复。
- [x] 工具卡在回放中会出现运行态、最终成功/失败态；工具组按现有组件行为折叠/展开。
- [x] 失败、超时、停止、等待输入等记录状态不会被伪装成成功。
- [x] 回放结束后，页面最终状态与直接打开该轮历史记录的最终状态一致。
- [x] 子 Agent 派发卡和其子会话轨迹都能在回放中播放，点开子 Agent 面板看到的仍是同一套组件。
- [x] 子 Agent 树的多子节点和两层嵌套可以按树播放；缺失子会话时有明确占位，不伪造内容。
- [x] 回放过程中或结束后，真实会话的标题、行、SSE、输入框状态和数据库内容都没有被回放修改。
- [x] 暂停、继续、重播、跳过、退出以及切换会话时，行为稳定且无残留定时器。

### 4.2 一致性验收

- [x] 回放结束时，前端本地回放 projection 的最终行集合与后端返回的最终行集合在 `rowId`、`entityId`、`orderKey`、`kind`、`status`、`payload` 上一致。
- [x] 回放渲染必须经过 `buildTurnRenderUnits` 和 `ConversationTurnView`，不得存在独立的回放卡片渲染分支。
- [x] 子 Agent 回放必须经过 `SessionPane` / `ConversationTurnView`，不得在 `AgentDetailPanel` 之外复制一份子会话渲染逻辑。

## 5. 总体设计

### 5.1 设计原则

1. **只读**：后端只查账本和已有投影数据，不触发任何写入。
2. **一次请求**：一轮回放包含该轮根会话和其子 Agent 树，不按子会话发额外请求。
3. **同一套渲染**：后端返回既有 `ConversationRow` 结构；前端复用同一套 store 归约逻辑和组件。
4. **隔离回放状态**：回放写入独立的本地 projection，不污染全局 `useConversationProjectionStore` 和真实 SSE。
5. **确定性**：排序只使用服务端行顺序 / `orderKey`，播放节奏由前端合成，不依赖原始时间戳或原始等待时长。
6. **最终收敛**：回放中允许临时构造“运行中”状态，但结束时必须收敛到后端给的原始最终行。

### 5.2 端到端数据流

```text
最终回复下方点击“回放”
        │
        ▼
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay
        │  （只读，一次返回根轮次 + 子 Agent 回放树）
        ▼
TurnReplayBundle {
  root: ReplaySessionNode { rows, sessionState },
  subSessions: [ReplaySessionNode { childSessionId, childRequestId, parentToolCallId, rows, subSessions }]
}
        │
        ▼
前端 replayScript：从最终 rows 生成确定性的本地增量脚本
        │
        ▼
本地 replayProjectionStore（复用 conversationProjectionStore 的纯归约函数）
        │
        ▼
buildTurnRenderUnits → ConversationTurnView / ConversationRowView / ToolGroup / ConclusionSection
        │
        └── 点开子 Agent 卡 → AgentDetailPanel → SessionPane → 同一套 ConversationTurnView
                              └── 数据来自同一回放树中对应 childSessionId 的本地 projection
```

### 5.3 回放范围：按 `turnId`，不是单个 `requestId`

一个用户可见轮次可能包含：

- 原始的根 run；
- HITL 之后的 `resume_*` 续跑 run（共享同一个 `turnId`）；
- 该轮派发出去的子会话及其对应 run。

因此回放范围定义为：

> 根会话中点击的 `turnId` 对应的全部 runs（包含续跑 run） + 这些 runs 通过子 Agent 派发关系关联到的子会话树。

不使用单个 `requestId` 作为范围，否则 HITL 之后的部分会被截掉。后端复用现有 `SessionProjectionService.findTurnRuns` / `resolveTurnId` 的轮次归组口径，不另起一套轮次规则。

### 5.4 后端接口与数据契约

#### 5.4.1 接口

建议新增只读接口，挂在现有 `/api/agent/conversation` 前缀下：

```http
GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay
```

选择 GET + 只读查询的原因：

- 不改任何服务端状态；
- 可由同一个按钮点击重试；
- 和现有 `/sessions/{sessionId}/turns/{turnId}/rows` 形成清晰的“普通展示行 vs 回放树”配对。

鉴权复用 `conversationSessionAuthorizationService.ensureExistingSessionAccessible(userId, sessionId)`；子会话只通过已授权的根会话树推导，不单独接受任意 `sessionId` 越权查询。

#### 5.4.2 响应结构

响应复用现有 canonical `ConversationRow` 结构，不引入第二套卡片或事件模型：

```json
{
  "protocolVersion": "与现有 ConversationRow 协议一致",
  "sessionId": "根会话 ID",
  "turnId": "当前回放轮次",
  "requestId": "根 run ID",
  "root": {
    "sessionId": "根会话 ID",
    "turnId": "当前回放轮次",
    "rows": ["ConversationRow..."],
    "sessionState": {
      "subagents": {
        "childSessionIds": ["sub_xxx"],
        "running": [],
        "endedTotal": 1
      }
    }
  },
  "subSessions": [
    {
      "childSessionId": "sub_xxx",
      "childRequestId": "sub:...:req",
      "parentToolCallId": "call_xxx",
      "subAgentType": "Explore",
      "description": "子任务描述",
      "status": "COMPLETED",
      "rows": ["ConversationRow..."],
      "sessionState": {},
      "subSessions": []
    }
  ],
  "meta": {
    "truncated": false,
    "omittedSubSessionIds": [],
    "missingSubSessionIds": []
  }
}
```

约定：

- 每个节点的 `rows` 必须是该会话该轮（或该子会话对应轮次）的 canonical 行，包含 `turnHeader`、`userInput`、`reasoning`、`assistantText`、`toolCall`、`hitl`、`subagent`、`artifact` 等现有类型。
- `rowId`、`entityId`、`orderKey`、`parentRowId`、`payload` 必须沿用现有冷投影结果，前端不重新生成身份或补业务字段。
- 子 Agent 行的 `childSessionId` / `childRequestId` / `toolCallId` 必须与 `subSessions` 中的节点对应上，供前端建立父子关系。
- `sessionState.subagents` 只包含本次回放树中相关子会话，不把根会话整个历史中与本轮无关的子 Agent 带进来。
- `root` 中如果旧数据缺少 subagent 派发卡，沿用 `SessionProjectionService.appendMissingSubAgentSessionRows` 的最小派发卡规则补齐，保证子会话仍能找到父卡。

#### 5.4.3 后端装配方式

新增应用层只读服务（建议放在 `Cute-agent-case` 的 conversation 应用包，例如 `ConversationTurnReplayApplicationService`）：

1. 校验根会话归属和 `turnId`；
2. 通过“冷读”方式构建该轮根会话 `ConversationRow`：
   - 复用 `SessionProjectionService` 的 `build` / `ConversationRowMapper.mapRun` 逻辑；
   - **绕过 live 内存 projection 和缓存**，只从账本重建，确保回放不会读到运行中的临时状态；
   - 过滤到目标 `turnId`，保留 `turnHeader` 与 `sessionState`。
3. 从根行中的 `subagent` 行（以及 `ExecutionLedgerQueryService.queryDirectSubagentDispatches` 的派发事实）找出子会话；
4. 对每个子会话按 `childRequestId` 定位其对应轮次，再递归读取冷投影 rows，组装 `subSessions`；
5. 使用已访问集合防止异常数据成环；
6. 按 `SubAgentTreeLimits.MAX_DELEGATION_DEPTH`（2）和 `ExecutionLedgerQueryService.MAX_SESSION_TREE_SIZE`（100）设置保护上限；超限时返回 `meta.truncated=true` 和缺失/省略的 `childSessionId`，不静默截断。

该服务不依赖任何写仓储、LLM Port 或工具执行器；只依赖账本查询和已有投影/行映射逻辑。

#### 5.4.4 不新增数据库和协议字段

- 不新增表，不改 `schema.sql`。
- 不新增 `ai_agent_llm_invocation`、`ai_agent_tool_invocation` 字段。
- 不新增回放事件表。
- 不修改现有会话行主协议；回放接口返回现有 `ConversationRow` 结构。
- 如果实现时发现当前 `ConversationRow.PROTOCOL_VERSION` 与前端协议版本存在版本差异，以当前主聊天 `/rows` 的实际协议为准，回放接口与它保持一致，不单独发明版本号。

### 5.5 前端回放引擎：完全复用同一渲染链路

#### 5.5.1 复用归约逻辑，建立独立本地 projection

当前实时行归约在 `ui/src/conversation/data/conversationProjectionStore.ts` 中，负责：

- `upsertRow`；
- `appendText`；
- `updateStatus`；
- `updateState`；
- 行合并、终态保护、轮次 revision 递增。

回放不能直接写全局 `useConversationProjectionStore`（会覆盖真实会话或触发订阅者），也不应复制一份归约代码。实施时做一次行为保持的提取：

- 从 `conversationProjectionStore.ts` 抽出纯函数（或内部纯归约模块），例如：
  - `applyConversationDelta(state, frame, delta)`；
  - `mergeConversationRow(existing, incoming)`；
  - 终态保护、文本追加、revision 计算。
- 全局 store 和新增的本地 `replayProjectionStore` 共用这些纯函数。
- 回放状态使用独立内存实例，按 `replayInstanceId` / `sessionId` 隔离，不注册全局 store，不写入 localStorage，不建立 `sessionConnection`。
- 回放渲染仍调用现有 `buildTurnRenderUnits`、`ConversationTurnView`、`ConversationRowView`、`ToolGroup`、`ConclusionSection`、`SessionPane`、`AgentDetailPanel`。

#### 5.5.2 从最终 rows 生成确定性的本地增量脚本

新增前端模块（建议放在 `ui/src/conversation/replay/`）：

- `replayTypes.ts`：回放树响应类型；直接复用 `ConversationSnapshot` / `ConversationRow` / `ConversationDelta` 类型。
- `replayScript.ts`：把每个会话节点的最终 `rows` 转成有序增量步骤列表。
- `replayProjection.ts`：本地回放 projection 与纯归约函数调用封装。
- `useTurnReplay.ts`：播放状态机（空闲、加载、播放中、暂停、完成、错误）和计时器。

脚本生成原则：

1. **身份保持一致**：所有合成运行态行沿用后端最终行的 `rowId`、`entityId`、`orderKey`、`parentRowId`、`kind`、`turnId`、`runId` 和 `payload` 键结构。
2. **顺序来自服务端行顺序**：按 `orderKey` / `createdAt` 排序，不使用原始 `startedAt`/`finishedAt` 重排；不重新推导轮次边界。
3. **最终状态严格收敛**：脚本最后一步必须把每一行恢复成后端返回的最终行；合成过程只改变展示过程中的状态和正文长度。
4. **文本增量切分**：
   - `reasoning`、`assistantText` 的最终文本由前端切成若干块；
   - 只使用现有 `appendText` 增量语义，不引入逐字符流式；每行控制为有限次更新，避免长文本产生几千次重渲染；
   - 首次插入正文行时可直接带第一小段文本，避免 `ConclusionSection` 在空 RUNNING 行上闪出兜底文案。
5. **工具卡两段式**：
   - 先 upsert 为 `RUNNING`，带原始 `toolName`、`toolCallId`、`input`/参数与原有卡片类型字段；
   - 保持短暂节拍后 upsert 回最终 `status`、`output`、`error`、`artifacts`、摘要等；
   - 最终为 `WAITING_INPUT` 的工具不伪造成功；最终为 `FAILED`/`CANCELLED` 的调用直接在终态显示对应状态。
6. **工具组不单独处理**：连续 `toolCall` 行的工具组由现有 `ConversationTurnView.buildRenderBlocks` 和 `ToolGroup` 自动派生；回放只负责同步行状态和 `turnHeader` 状态。
7. **HITL**：先 upsert 为等待输入状态并展示问题，再 upsert 记录中的答案与完成状态；不调用任何提交接口。
8. **Plan / Artifact / Notice**：按记录顺序在对应步骤 upsert；文件 URL 与缺失占位沿用现有渲染逻辑。
9. **轮次状态**：进入播放时把 `turnHeader` 置为 `RUNNING` 以驱动已有的运行态展示；最后恢复为记录中的最终状态，确保和真实历史最终态一致。

#### 5.5.3 播放节奏

播放节奏完全是前端展示时钟，不读取历史持续时长：

- 默认一次回放控制在几秒到十秒内（具体速度在实现时以长文本/多工具样本调优）；
- 文本按自适应的有限块数切分，例如每行最多约 40–80 次增量；
- 工具卡运行态可停留一个很短的展示窗口，再切到终态；
- 提供 `1x` / `2x` / 跳过到结束 / 暂停 / 重播 / 退出；
- 所有计时器在 `pause`、`exit`、卸载、切换会话时清理；
- 播放期间不发起任何后端请求。

### 5.6 回放入口与交互

#### 5.6.1 按钮位置

在 `ConclusionSection` 的最终回复操作区增加“回放”动作，沿现有 `MessageToolbar` 风格展示：

- 给 `MessageToolbar` 增加可选 `onReplay`（或 `onReplayTurn`）属性；
- `ConclusionSection` 接收并传给 `MessageToolbar`；
- `ConversationTurnView` 把当前 `unit.turnId` 回放回调传给 `ConclusionSection`；
- 仅当该轮不是 `RUNNING`、存在最终回复或可回放记录、且调用方提供回调时显示；
- 文案和 aria-label 使用“回放本轮执行轨迹”，避免和上方 `ReplayDisclosure` 的“展开/折叠过程”混淆。

原有 `ReplayDisclosure` 保持不变，继续承担：

- 过程区展开/折叠；
- 历史首次打开时的按需补拉。

不把播放动画塞进 `ReplayDisclosure`，避免改变已有历史恢复语义。

#### 5.6.2 点击后的 UI 状态

1. 点击“回放”；
2. 按钮进入加载态，发起一次 `GET .../turns/{turnId}/replay`；
3. 成功后，把该轮切换为回放渲染：
   - 外层显示回放控制条（回放中标记、暂停/继续、重播、速度、退出）；
   - 内部仍渲染 `ConversationTurnView`，只是 `unit` 来自本地回放 projection；
   - 回放期间隐藏或禁用发送、停止、撤销、重试、HITL 提交、子会话输入框等真实操作；
4. 播放完成：
   - 本地 projection 收敛到最终行；
   - 显示“回放完成”与“重播/退出回放”；
   - 退出后恢复真实聊天的该轮显示。
5. 请求失败：
   - toast 或轮内错误条提示；
   - 不改写真实轮次视图，可重新点击重试。

回放只影响当前点击的那一轮；其他轮次、侧边栏会话列表、真实 SSE、后台运行状态不受影响。切换会话或页面卸载时即时中止请求并清理状态。

### 5.7 子 Agent 与子 Agent 树回放

#### 5.7.1 数据结构与范围

子 Agent 的事实来源是真实子会话：

- 父会话的 `subagent` 行带 `childSessionId`、`childRequestId`、`toolCallId` 等身份；
- 子会话本身有独立的 `sessionId`、run 和 canonical rows；
- 不把子会话 rows 合并到父会话 rows。

后端回放响应中 `subSessions` 是树形结构，每个节点携带：

- `childSessionId`、`childRequestId`、`parentToolCallId`；
- 子 Agent 类型、描述、记录状态；
- 子会话对应轮次的 canonical rows；
- 嵌套的 `subSessions`（子 Agent 自己再派发子 Agent 的情况）。

#### 5.7.2 前端树回放控制器

新增 `ReplayTreeController`（可以放在 `useTurnReplay` 内部或独立模块）：

- 以根 `sessionId` 为入口；
- 为根会话和所有子会话分别维护本地 replay projection，全部使用同一套纯归约函数；
- 所有节点共享同一个“回放实例”生命周期；每个子会话记录播放游标和完成状态；
- 父会话播放到 `subagent` 行时：
  1. 如果记录中该派发是失败/拒绝且没有 `childSessionId`，直接展示记录的失败态，不等待子会话；
  2. 如果存在 `childSessionId`，把父卡置为运行态，并启动该子会话的本地回放；
  3. 前台子 Agent：父会话在该子会话回放完成后再继续后续块，并将父卡更新为记录的最终摘要和状态；
  4. 后台子 Agent：父会话按自己的记录继续，子会话并行回放；最终状态严格按记录展示，不补造未记录完成；
- 多个直接子 Agent 支持并行播放；
- 深度递归复用同一逻辑，受后端回放树深度上限保护。

#### 5.7.3 复用 `AgentDetailPanel`，不复制组件

当前 `AgentDetailPanel` 通过 `useConversationProjection(childSessionId, Boolean(childSessionId))` 订阅真实子会话：

```text
ui/src/components/Dialogue/AgentDetailPanel.tsx:122
```

回放模式只改变数据注入方式：

- 给 `AgentDetailPanel` 增加可选的回放 projection / replay context 来源；
- Hook 始终调用，但回放模式下将真实 `useConversationProjection` 的 `enabled` 置为 `false`，避免建立 SSE；
- 组件内部选择 `projection = replayProjection ?? liveProjection`；
- `SessionPane` 已接受 `projection` 参数，直接传入本地回放 projection 即可，组件不改；
- 回放模式下不渲染 `SessionComposer`，不执行 `resyncSessionConnection`、不触发 `onSubmitted`；
- 从子会话里再点开孙 Agent 时，继续传递同一个回放树上下文，保证孙 Agent 也使用回放 projection。

这样父卡摘要、子会话时间线、工具卡、折叠状态和完整预览都复用真实组件，不出现“回放版子面板”。

#### 5.7.4 子 Agent 的边界规则

- 子会话缺失或旧数据没有 childSessionId：父卡照常展示，子详情显示“子会话轨迹不可用”，不伪造空轨迹为成功；
- 子会话记录最后仍在 `RUNNING` 或 `WAITING_INPUT`：回放停在该记录状态，不补造完成；
- 子 Agent 失败/停止：父卡与子会话均按记录显示；
- 不把子 Agent 子会话的分页、刷新或实时连接逻辑带入回放；
- 后台唤醒产生的新独立轮次不自动并入本轮，保持“一次请求、一轮回放”的边界。

### 5.8 不同类型行的回放规则汇总

| 行类型 | 开始状态 | 播放过程 | 结束状态 |
|---|---|---|---|
| `turnHeader` | `RUNNING` | 记录中已有真实轮次头信息 | 记录的最终状态 |
| `userInput` | `COMPLETED` | 直接出现，不逐字输出 | `COMPLETED` |
| `reasoning` | `RUNNING` + 空/首段正文 | 分段追加记录文本 | 记录最终状态 |
| `assistantText`（过程） | `RUNNING` + 首段 | 分段追加完整文本 | 记录最终状态 |
| `assistantText`（终答） | `RUNNING` + 首段 | 分段追加并走 `ConclusionSection` | 记录最终状态 |
| `toolCall` | `RUNNING`，展示入参与卡片类型 | 短暂运行态后应用记录结果/错误/产物 | 记录的 `COMPLETED` / `FAILED` / `CANCELLED` / `WAITING_INPUT` |
| `subagent` | `RUNNING`（可派发时） | 启动对应子会话回放，等待或并行 | 记录的最终状态与摘要 |
| `hitl` | `WAITING_INPUT` | 显示问题，短暂停留后显示记录答案 | 记录状态 |
| `plan` / `artifact` / `systemNotice` | 记录的初始态 | 按顺序出现，不重新计算 | 记录状态 |

所有行最终都必须回到后端返回的原始最终行，不能被前端脚本改写内容或状态。

## 6. 实施步骤

### Phase 0：契约、夹具与基线（不改生产行为）

目标：先把数据结构和验收夹具定下来，避免前后端各自发明协议。

任务：

1. 定义回放树响应 DTO/VO：
   - 根节点与子节点均复用现有 `ConversationRow`；
   - 明确 `meta.truncated`、`omittedSubSessionIds`、`missingSubSessionIds`；
   - 明确不新增协议版本体系，沿用 `/rows` 的兼容规则。
2. 用账本测试夹具构造覆盖样本：
   - 普通多工具轮次；
   - 工具失败/停止轮次；
   - HITL + resume 同 `turnId` 轮次；
   - 有子 Agent、孙 Agent 的树；
   - 子会话缺失、派发被拒绝的异常样本。
3. 记录当前冷投影输出作为对照基线：
   - 同一轮的 `/turns/{turnId}/rows` 与未来回放接口的根 rows 必须一致。

验证：

- DTO 单元测试通过；
- 夹具能稳定构造出每种行类型和子会话关系。

### Phase 1：后端一次请求返回“单轮回放树”

目标：后端只读装配出根轮次 + 子 Agent 树，不触发执行。

主要改动位置：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/`：
  - 新增只读应用服务（如 `ConversationTurnReplayApplicationService`）；
  - 在 `SessionProjectionService` 增加冷读单轮行/按 `turnId` 解析轮次的方法，确保不读 live projection；
  - 复用 `ConversationRowMapper`、`appendMissingSubAgentSessionRows` 和现有 `sessionState` 组装逻辑。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/`：
  - 如现有查询接口无法在一次调用中拿到需要的派发和轮次信息，只新增只读查询方法，不新增写路径；
  - 继续使用 `querySessionTree` / `queryDirectSubagentDispatches` 的现有语义。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java`：
  - 增加 `GET /sessions/{sessionId}/turns/{turnId}/replay`；
  - 复用会话归属校验；
  - 返回 VO，不暴露 domain 内部对象。

关键约束：

- 只调用读仓储和已有投影服务；
- 不调用 LLM、不调用 Tool、不调用写入仓储；
- 子会话遍历带 visited set、深度上限 2、节点上限 100；
- 超限/缺失在 `meta` 中显式标记，不静默丢弃。

验证：

- 控制器和应用服务测试覆盖：
  - 单工具/多工具轮次；
  - HITL 续跑轮次；
  - 一层和两层子 Agent 树；
  - 多子 Agent 并行；
  - 缺失子会话、拒绝派发；
  - 非 owner 和无权限访问；
  - 验证未调用任何写仓储、LLM、Tool。

### Phase 2：前端本地回放引擎 + 根轮次回放

目标：根轮次可以一次请求、按真实渲染链路逐步播放。

主要改动位置：

- 提取 `conversationProjectionStore` 中的纯归约逻辑，保证实时 store 与回放 store 共用；
- 新增 `ui/src/conversation/replay/`：
  - `replayScript.ts`：最终 rows → 本地增量脚本；
  - `replayProjection.ts`：本地 projection；
  - `useTurnReplay.ts`：播放状态机与计时器；
  - 类型和 API service：`ui/src/services/conversationReplay.ts`。
- `ui/src/components/Dialogue/MessageToolbar.tsx` / `ConclusionSection.tsx`：
  - 增加“回放本轮执行轨迹”按钮入口；
- `ui/src/conversation/render/ConversationTurnView.tsx`：
  - 增加最小回放模式属性（只禁用实时操作/切换数据来源，不复制渲染分支）；
  - 将回放回调传递到最终回复操作区；
- `ui/src/components/ChatView/index.tsx`：
  - 管理当前轮的回放实例；
  - 回放期间用本地 projection 驱动同一 `ConversationTurnView`；
  - 退出/切换会话时清理。

验证：

- 用 fake timers 跑完整脚本，断言：
  - 文本按增量追加；
  - 工具行经历运行态并到达记录终态；
  - HITL 等待态到记录答案；
  - 工具组仍由 `buildTurnRenderBlocks` / `ToolGroup` 自动折叠；
  - 最终行集合与后端最终 rows 完全一致；
- 组件测试断言回放与直接渲染使用同一组件树和关键 `data-testid`，没有独立回放卡片；
- 请求测试断言点击后只有一次 replay 请求，播放期间没有任何额外 fetch / SSE。

### Phase 3：子 Agent 与子 Agent 树回放

目标：回放树中的子会话使用同一套面板和组件一起播放。

主要改动位置：

- 后端：完成 `subSessions` 递归装配与状态/身份字段；
- `ui/src/conversation/replay/`：
  - 增加树回放控制器；
  - 支持父卡运行态与子会话播放联动、多个并行子 Agent、两层递归；
- `ui/src/components/Dialogue/AgentDetailPanel.tsx`：
  - 支持注入本地回放 projection；
  - 回放模式关闭真实 `useConversationProjection` 订阅；
  - 回放模式隐藏 `SessionComposer` 及提交/刷新行为；
- `ui/src/components/ChatView/index.tsx` / `SessionPane` 调用链：
  - 将回放上下文传给 `AgentDetailPanel`，包括从子会话继续打开孙 Agent 的场景。

验证：

- 根会话回放遇到 `subagent` 行时，子会话按记录状态开始播放；
- 完成时父卡收敛到记录中的摘要和状态；
- 打开子 Agent 面板渲染的是同一个 `AgentDetailPanel` / `SessionPane`；
- 子会话回放期间无 SSE 订阅、无 `SessionComposer` 申请、无 `resyncSessionConnection` 调用；
- 多个子 Agent 与两层树均能回放，缺失子会话有明确占位；
- 并行子 Agent 之间不互相串行阻塞（除记录语义要求的前台等待）。

### Phase 4：边界加固、真实浏览器验收与文档同步

任务：

1. 覆盖失败/停止/超时/等待输入/派发拒绝/缺失子会话等边界；
2. 校准播放速度、文本块大小、长轮次性能与内存释放；
3. 检查回放期间不会污染全局 store、不会触发真实 HITL 或输入提交；
4. 真实浏览器回归：
   - 多工具轮次；
   - HITL 续跑轮次；
   - 含子 Agent 和孙 Agent 的轮次；
   - 失败/停止轮次；
   - 播放中切换会话、退出和重播。
5. 按“文档影响”同步稳定文档，运行文档检查。

播放节奏校准（2026-12-15）：根据真实浏览器验收反馈，把本地模拟速度调慢到可逐步查看：
文本块间隔 `110ms`、文本行收口 `220ms`、工具运行态 `900ms`、子 Agent / HITL 等待态
`1000ms`、最终收敛 `240ms`；长文本上限 72 块、目标每块 12 字符。

## 7. 实施记录（2026-12-15）

### 已落地

- 后端：
  - `SessionProjectionService#queryTurnRowsCold` / `queryTurnRowsByRequestCold` /
    `resolveTurnIdForRequest`：绕过 live projection 与冷缓存，按 `turnId` 冷读整轮并支持续跑 run；
  - `ConversationTurnReplay` / `ConversationTurnReplayApplicationService`：根轮次 +
    递归子 Agent 树装配，带访问集合、深度上限与节点上限，缺失/省略显式进入 `meta`；
  - `AgentConversationProjectionController#turnReplay`：新增只读接口
    `GET /api/agent/conversation/sessions/{sessionId}/turns/{turnId}/replay`。
- 前端：
  - `conversationProjectionStore` 导出纯归约函数 `applyConversationDeltaWork`，真实 store
    与本地回放 projection 共用；
  - `ui/src/conversation/replay/` 完成 `replayScript`、`replayProjection`、`useTurnReplay`、
    `TurnReplayContext` 与 `TurnReplayControls`；
  - `ConclusionSection` / `MessageToolbar` 增加终答下方回放入口；`ChatView` 用同一
    `ConversationTurnView` 渲染回放根轮次；`AgentDetailPanel` / `SessionPane` 注入回放子会话
    projection 并隐藏 `SessionComposer`；
  - 重播复用本地缓存不重复请求后端；`rootSessionId` / `turnIds` / `turnRunIds` 防止切会话或
    同会话其他轮次串用回放数据。

### 已执行验证

- `mvn -pl Cute-agent-case test "-Dskip.tests=false" "-Dtest=ConversationTurnReplayApplicationServiceTest"`：通过；
- `mvn -pl Cute-agent-trigger test "-Dskip.tests=false" "-Dtest=AgentConversationProjectionControllerReplayTest"`：通过；
- `pnpm exec tsc --noEmit`：通过；
- `pnpm exec vitest run <replay 与相关组件测试>`：7 个文件、82 条测试通过；
- `pnpm exec vitest run src/conversation src/components/ChatView ...`：41 个文件、392 条测试通过；
- `pnpm build`：生产构建通过；
- `pnpm exec eslint <本次改动前端文件>`：0 error（仅仓库既有 warning）。

### 后续可选

- 真实浏览器人工回归（多工具、HITL、子/孙 Agent、失败/停止、播放中切会话）尚未执行，
  当前结论以单元/组件测试、TypeScript 与 lint 校验为准。

验证：

- 浏览器 Network 面板确认仅一次 replay 请求，无 `/rows/stream`、LLM、MCP、工具执行请求；
- 回放完成后画面与直接打开历史记录的该轮一致；
- 全局会话数据、数据库记录、SSE 连接状态未变化；
- 定向前端/后端测试、类型检查、lint、文档检查全部通过。

## 7. 验证方式

### 7.1 后端测试

建议新增或扩展：

- `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationTurnReplayApplicationServiceTest.java`
  - 冷读单轮输出与现有 `queryTurnRows` 的 canonical rows 一致；
  - HITL resume run 合并在同一 `turnId`；
  - 子 Agent 树递归、多层、多子节点、缺失/拒绝派发；
  - 上限/截断标记；
  - 不调用任何写仓储/LLM/工具。
- `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/agent/AgentConversationReplayControllerTest.java`（或扩展现有 conversation controller test）
  - 路径、鉴权、非 owner、空轮次、异常返回；
  - 响应结构契约。
- 扩展现有 `SessionProjectionServiceTest`：
  - 冷读方法与 live 内存态隔离；
  - `ConversationRowMapper` 行身份/顺序保持不变。

执行命令按根 `CLAUDE.md` 的 Maven 规范，使用 `-DskipTests=false`；只运行本次相关测试模块。

### 7.2 前端测试

建议新增或扩展：

- `ui/src/conversation/replay/replayScript.test.ts`
  - 各类 row 的脚本生成、文本切分、最终行收敛；
  - `WAITING_INPUT` / `FAILED` / `CANCELLED` 不伪装成功。
- `ui/src/conversation/replay/useTurnReplay.test.ts`
  - 一次请求后的播放、暂停、继续、重播、跳过、取消；
  - 卸载/切换会话清理定时器。
- `ui/src/conversation/data/conversationProjectionStore.parity.test.ts`（或扩展现有 store 测试）
  - 实时 store 与回放 store 的纯归约结果一致；
  - 回放不修改全局 store。
- `ui/src/conversation/render/ConversationTurnView.replay.test.tsx`
  - 回放模式仍使用 `ConversationTurnView` / `ConversationRowView` / `ToolGroup` / `ConclusionSection`；
  - 回放期间禁用真实操作按钮；
  - 回放最终结构与普通历史渲染一致。
- `ui/src/components/Dialogue/AgentDetailPanel.replay.test.tsx`
  - 注入回放 projection 后不建立 SSE、不渲染 `SessionComposer`；
  - 父卡和子会话进度联动；
  - 缺失子会话占位。
- 扩展 `ui/src/components/Dialogue/ConclusionSection.test.tsx` / `MessageToolbar` 测试：
  - 回放按钮显示条件和回调。

执行按 `ui` 现有方式使用 `pnpm exec vitest run ...`、`pnpm exec tsc --noEmit`、定向 eslint。

### 7.3 真实浏览器验收

在真实会话上逐项确认：

1. 打开一个已完成、包含思考、多个工具调用、HITL 和子 Agent 的轮次；
2. 点击最终回复下方的“回放”按钮；
3. 观察块按顺序出现，思考/助手正文有快速分段显示，工具卡有运行到完成/失败的变化，工具组能按原有组件折叠；
4. 回放过程中点开子 Agent 卡，子会话轨迹在同一面板组件中播放；
5. 回放结束时最终画面与刷新后直接查看该轮历史一致；
6. 打开 Network 面板确认只有一次 replay GET，没有额外 SSE、模型或工具请求；
7. 播放中切换会话、退出和重播，确认没有残留计时器、重复渲染或状态串扰。

### 7.4 文档检查

实现完成后运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

要求 `failures: 0`、`broken links: 0`，并同步受影响的稳定文档与索引。

## 8. 风险与规避

| 风险 | 影响 | 规避 |
|---|---|---|
| 回放写到全局 projection store | 冲掉真实会话状态、触发额外渲染 | 回放使用独立本地 projection；不调用 `applySnapshot` 到全局 store |
| 回放过程中走旧 `replayFrames` 渲染路径 | 无法验证主聊天真实渲染链路 | 后端返回 canonical `ConversationRow`；前端使用同一 `ConversationTurnView` |
| 长文本每字符触发 React 更新 | 卡顿、掉帧 | 有限分块更新、批处理、可跳过 |
| 一轮响应或子 Agent 树过大 | 请求慢、内存高 | 复用树深/节点上限；返回显式 `truncated` / `missing` 标记；必要时 HTTP gzip |
| 子会话被当作普通工具卡或并入父 rows | 违反子会话边界、预览错乱 | 独立 `subSessions` 树 + 现有 `AgentDetailPanel` projection 注入 |
| 回放触发真实 SSE / 输入框 / HITL 提交 | 产生副作用 | 回放模式关闭相关 hook 的 `enabled`，隐藏/禁用输入与提交 |
| 仅在回放里伪造成功态 | 回放看起来正常但事实错误 | 终态严格取记录值；失败/停止/等待输入不伪装成功 |
| 回放结束与真实历史不一致 | 用户无法信任回放 | 脚本最后一步收敛到后端原始最终 rows；测试做最终状态一致性断言 |
| 旧数据缺少子会话 id 或派发行 | 无法定位子轨迹 | 复用 `appendMissingSubAgentSessionRows` 与派发查询；缺失时展示明确占位 |

## 9. 默认决策与待确认项

以下按默认方案实现，如需调整可在开发前确认：

1. **回放范围**：默认按用户可见 `turnId`（包含同轮 `resume_*` run），不按单个 `requestId`。理由：HITL 续跑是同一轮的组成部分。
2. **子 Agent 自动播放**：默认在父会话回放到派发卡时自动启动子会话回放；用户点开子会话卡时看到当前进度，并可在子面板内单独重播。若希望“点开才播放”，只需延后启动子时钟，不影响数据结构。
3. **回放按钮位置**：默认放在最终回复的 `MessageToolbar` 操作区（图标 + tooltip，并在更多菜单中出现同名项），沿用现有工具栏视觉；若需要更醒目的文字按钮可在组件层调整，不改变回放引擎。
4. **响应保护上限**：默认沿用树深 2、会话树节点 100 的保护；具体字节上限在真实样本压测后确定，超限必须显式标记，不静默截断。
5. **旧接口兼容**：保留 `/runs/{requestId}/replay` 与 `ReplayDisclosure` 现状；新增回放接口和按钮，不做破坏性替换。

## 10. 文档影响

- 新增/更新：
  - 新增本计划：`docs/plans/active/2026-12-14-turn-replay-display-plan.md`。
  - 实施后更新 `docs/architecture/timeline-render-contract.md`：补充单轮只读回放、同渲染链路与本地回放状态契约。
  - 实施后更新 `docs/architecture/frontend-architecture.md`：补充回放按钮、本地 projection、子会话回放数据源。
  - 实施后更新 `docs/reference/api-reference.md`、`docs/reference/api-catalog.md`：登记单轮回放只读接口。
  - 实施后更新 `docs/reference/test-suite-map.md`：登记新增后端/前端测试。
  - 实施后更新 `docs/product/feature-matrix.md`：增加用户可见的“单轮执行轨迹回放”能力。
  - 如现有回放文档仍把 `ReplayDisclosure` 描述为“回放播放器”或混淆旧 `replayFrames` 与 canonical rows，同步登记/修正 `docs/architecture/known-drift.md`。
- 是否需要更新能力地图：是，属于用户可见能力，需更新 `docs/product/capability-map.md`（或在实现同轮中确认现有入口已覆盖）。
- 是否需要更新架构文档：是，至少 `timeline-render-contract.md` 与 `frontend-architecture.md`。
- 是否需要更新参考文档：是，接口目录、API 参考与测试地图。
- 是否需要写决策记录：暂不新增 ADR；本方案沿用 `docs/rfcs/0001-execution-ledger-as-source-of-truth.md` 和 `docs/rfcs/0002-child-session-replay-boundary.md`。如实现中调整回放协议或子会话回放范围，再补决策记录。
- 是否需要更新 known-drift：实施后检查旧回放描述与 canonical rows 新链路是否冲突，有则登记。
- 是否需要重跑 zread：否，不改变 zread 快照来源。
- 验证人 / 日期：wwz / 2026-12-14。

## 11. 结论与遗留项

本计划将“单轮执行轨迹回放”收敛为一个纯只读、单请求、前端本地播放的展示能力：

- 后端只负责返回同一轮及子 Agent 树的 canonical rows；
- 前端只负责把最终行转换成同一协议的本地增量，并通过原有组件和归约逻辑播放；
- 不改变线上执行链、不改变账本、不新增数据库结构；
- 先完成根轮次回放，再接入子 Agent 树，最后做真实浏览器验收和文档同步。

当前遗留项（实现阶段确认）：

- 真实样本下响应体量上限与长轮次播放节奏；
- 后台子 Agent 与独立后台唤醒轮次是否需要在后续版本纳入更长的回放范围；
- 是否需要把“冻结的回放样本”做成独立回放库（不作为本计划首版范围）。

## 12. 实施记录

待实施后补充：

- 实际改动文件列表；
- 新增接口与协议样例；
- 新增测试与运行结果；
- 真实浏览器验收截图/结论；
- 文档同步与 `scripts/check-docs.ps1` 结果。
