---
title: Agent 执行轨迹懒加载与读路径性能优化计划
type: plan
status: active
owner: wwz
created: 2026-12-15
last_reviewed: 2026-12-15
scope: ui + trigger + case + domain + infrastructure + app + docs
supersedes:
superseded_by:
---

# Agent 执行轨迹懒加载与读路径性能优化计划

> 目标：普通聊天和历史会话里的 Agent 执行轨迹，只在用户真正打开对应的子 Agent 面板时加载；主会话不预取成百上千个子 Agent 的轨迹。与此同时，把工作区文件树、子 Agent 目录分页、老轮次定位三处读路径改成分层/定向查询。
>
> 不变项：不重新执行模型或工具，不改变时间线视觉、组件、工具组折叠、思考流、助手回复流和子 Agent 运行中的流式体验，不新增第二套轨迹数据结构或第二套渲染逻辑。
>
> 注意：本计划针对**普通 Agent 执行轨迹的按需加载**，不是 `2026-12-14-turn-replay-display-plan.md` 里的“单轮只读路径回放”。现有回放功能及其递归加载策略由独立计划管理，本计划不修改 `ConversationTurnReplayApplicationService`、`ConversationTurnReplay` 和 `ui/src/conversation/replay/`。

## 1. 结论与范围

### 1.1 本次要达成的结果

1. **普通子 Agent 轨迹懒加载**
   - 打开主会话时，只加载主会话自己的轮次和当前可见行。
   - 子 Agent 卡片只使用已有的 `childSessionId`、`childRequestId`、`toolCallId`、名称、状态和摘要，不预取子会话的完整 `rows`。
   - 用户点开某个子 Agent 面板后，才加载这个子 Agent 的轨迹；孙 Agent 同理，逐层打开、逐层加载。
   - 已结束的子 Agent 展示已经落库的轨迹；运行中的子 Agent 继续走现有的快照 + 增量流式更新。
   - 关闭面板、切换会话时释放无用连接和缓存，不留下“打开过一次就永久常驻”的会话。

2. **工作区文件树按层加载**
   - 切换会话、恢复会话时不再扫描整个工作区。
   - 只有用户真正打开右侧文件区时，才加载当前目录这一层。
   - 用户展开某个文件夹时，才请求该文件夹的下一层；未展开的目录不读取。

3. **子 Agent 目录翻页只查当前页**
   - 翻“已结束”列表的一页时，不再先把运行中、后台任务、派发记录三路各 500 条全部读出来合并。
   - 运行中名册单独维护；已结束目录按页查询，只给当前页补必要元数据。
   - 保留现有 cursor、总数、降级标记和前端“加载更多”行为。

4. **老轮次直接定位**
   - 不再按 200 条一页、最多扫描 5000 个 run 去找某一轮。
   - 按 `turnId` 直接查该轮的全部 run；按 `requestId` 先查 run 摘要，再取 `turnId`。
   - 只有历史脏数据缺少 `turn_id` 时才走有界兼容回退。

### 1.2 明确不做

- 不做单轮“点回放按钮、按时间轴慢放”的功能改造；那是另一个 active plan。
- 不把子 Agent 的展开变成重新执行；仍然只读 Execution Ledger 和现有冷投影。
- 不新增新的 trace 表、事件协议、`ConversationRow` 类型或专用回放渲染组件。
- 不改变现有时间线组件：`SessionPane`、`ConversationTimeline`、`ConversationTurnView`、`ConversationRowView`、`ToolGroup`、`ConclusionSection` 继续是唯一渲染链路。
- 不改变主会话 `tailRuns`、向上滚动加载更早轮次、`summary`/`full` 分级加载的既有交互。
- 不把 `sessionWorkspaceFiles` 这个历史文件清单直接删掉；它仍服务聊天文件/产物解析，只是不再在切换会话时自动扫描整棵工作区。

## 2. 现状与根因

### 2.1 普通 Agent / 子 Agent 轨迹

当前主聊天链路是：

```text
ChatView
  └─ useConversationProjection(mainSessionId)
       └─ acquireSessionConnection(sessionId)
            └─ GET /sessions/{sessionId}/rows + SSE 增量
                 └─ conversationProjectionStore
                      └─ SessionPane / ConversationTimeline
                           └─ ConversationTurnView
```

关键位置：

- 主会话订阅：`ui/src/components/ChatView/index.tsx` 的 `useConversationProjection(mainProjectionSessionId, ...)`。
- 子面板入口：`ui/src/components/ChatView/index.tsx` 的 `AgentPreviewTab`、`renderAgentTab`；`ActionView` 只在当前选中的是 agent tab 时渲染 `renderAgentTab`。
- 子会话订阅：`ui/src/components/Dialogue/AgentDetailPanel.tsx` 的 `liveProjection = useConversationProjection(childSessionId, ...)`。
- 连接租约：`ui/src/conversation/data/useConversationProjection.ts`、`ui/src/conversation/data/sessionConnection.ts`；同一 session 共享一条连接，关闭消费者后延迟释放。
- 后端快照与增量：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`、`Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java`。

当前普通链路**没有像单轮回放那样递归拉取所有子会话的 `rows`**，子面板也不是在打开前就全部挂载。但仍存在以下需要根治的边界问题：

1. **来源会话解析可能多开订阅**
   - `AgentPreviewTab` 会调用 `useConversationProjection(sourceSessionId, externalSource && !replaySourceProjection)` 来从来源会话查找工具卡身份。
   - 对子 Agent / 孙 Agent tab，如果来源会话不是当前已打开会话，或者 tab 从持久化状态恢复，这一步会提前订阅来源会话，带来额外的快照/SSE 请求。
   - 打开子 Agent 时，真正需要加载的只有当前子会话轨迹；身份优先使用已有的 `previewRef`、`fallbackModel`、`fallbackChat`，必要时再读已存在的 store 状态，不应为了标题信息新开一条来源会话连接。

2. **主会话快照携带了过重的子 Agent 目录读取**
   - `SessionProjectionService` 在冷投影、实时生命周期刷新时会调用 `SubagentDirectoryApplicationService.loadSnapshot(sessionId)`（通过 `loadDirectorySnapshot` / `refreshDirectoryDeltas`）。
   - `SubagentDirectoryApplicationService.load` 每次读取：
     - 最多 500 个直接子会话；
     - 最多 500 个后台任务；
     - 最多 500 条直接派发记录。
   - 主会话快照、SSE 重连、生命周期帧和目录翻页都会重复做这套 3×500 合并。子 Agent 很多时，主会话首屏会被名册数据拖慢。

3. **已结束子会话和运行中子会话没有区分“是否需要实时连接”**
   - `AgentDetailPanel` 对 `childSessionId` 统一使用 `useConversationProjection`，即使子会话已经结束，也会建立连接租约。
   - 当前每个打开的面板只保留一条连接，问题还不算最大；但打开过大量子 Agent 后，加上 `AgentPreviewTab` 的来源订阅和 keep-warm，容易出现多条无意义的连接。
   - 需要明确：面板未打开不建连；打开后运行中的继续实时更新；已结束的至少不应被提前预取。

4. **回放分支和普通分支的判断点需要保持清晰**
   - `AgentDetailPanel` 里已有 `replayHostActive`、`replayChildProjection`、`replayChildMissing` 分支。
   - 普通轨迹的懒加载必须显式按“当前面板是否打开、当前会话是否是普通轨迹”判断，不能依赖“子 projection 是否已经存在”，否则第一次打开时会误判成没有数据或错误连上即时流。
   - 本次只收紧普通轨迹的加载边界，不改变回放分支已有行为。

### 2.2 工作区文件树

关键位置：

- 页面恢复/切换会话时直接加载：`ui/src/pages/Home/index.tsx` 的 `loadSessionWorkspaceFiles(initialSessionId)`、`loadSessionWorkspaceFiles(session.sessionId)`。
- 前端请求：`ui/src/pages/Home/useSessionWorkspaceFiles.ts` 的 `agentWorkspaceApi.listFiles(id)`，目前没有传 `path`、`limit`、`maxDepth`。
- 前端 API：`ui/src/services/agentWorkspace.ts` 的 `listFiles`，对应 `GET /api/agent/workspace/files/tree`。
- 后端默认值：`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceStore.java`：
  - `DEFAULT_LIMIT = 2000`
  - `DEFAULT_MAX_DEPTH = 12`
- 当前实现：`LocalFsWorkspaceStore.list` 用 `Files.walkFileTree` 递归遍历，`preVisitDirectory` 只跳过忽略目录/symlink，**不会把目录作为条目返回**；`visitFile` 只收集普通文件。
- 前端当前用法：
  - `WorkspaceHomePanel` / `TaskFileSidebar` / `ActionView` 用 `collectWorkspaceFiles(taskList)` 得到完整文件列表；
  - `buildWorkspaceTree(files)` 在浏览器本地一次构造整棵树；
  - `WorkspaceFileTree` 的“显示更多”只是对已加载节点做本地分页，并不能避免首屏全量扫描；
  - `sessionWorkspaceFiles` 还同时服务聊天侧栏文件清单、Markdown 相对引用和文件点击解析；不能直接删掉这一层语义。

结论：只改前端传 `path` 还不够，因为后端当前不返回目录条目，前端无法知道哪些文件夹可以展开。需要后端补充“当前层目录列表”的明确语义，再把右侧文件浏览器的数据源与旧的完整文件清单拆开。

### 2.3 子 Agent 目录分页

关键位置：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SubagentDirectoryApplicationService.java`
  - `SOURCE_LOAD_LIMIT = 500`
  - `queryDirectory` 每翻一页先调用 `load(sessionId)`，再调用 `queryDirectSubagentPage(...)`。
  - `load` 每次读取直接子会话、后台任务、直接派发三路，各最多 500 条，再执行 `buildLoaded` 合并、排序、计算总数和运行中列表。
- 数据库已有分页能力：
  - `ExecutionLedgerQueryService.queryDirectSubagentPage(sessionId, endedOnly, cursor, limit)` 已存在；
  - `countDirectSubagents` 已存在；
  - `ExecutionLedgerReadRepository` / `dialogue_session_ledger_mapper.xml` 已支持 endedOnly 过滤和游标查询。
- 前端 `ui/src/conversation/data/useSessionSubagents.ts` 已使用 20 条分页和 `endedCursor`。

问题不是“前端没有分页”，而是**后端每翻一页都在做一次全量名册合并**。子 Agent 越多，翻一页越慢，而且与当前页无关的 500×3 数据每次都被重复读取。

### 2.4 老轮次定位

关键位置：

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
  - `resolveTurnIdForRequest`：`pageSize = 200`、`maxRuns = 5000` 循环调用 `querySessionRuns`。
  - `findTurnRuns`：同样按 200/5000 扫描会话 run，再筛出相同 `turnId`。
- 已有直查能力：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReadRepository.java` 已有 `queryRunsByTurnId(sessionId, turnId)`，底层是 `dialogue_run_ledger_mapper.xml` 的 `queryBySessionIdAndTurnId`；
  - `Cute-agent-app/src/main/resources/db/schema.sql` 已有 `idx_dialogue_session_turn (session_id, deleted, turn_id)`；
  - `ExecutionLedgerQueryService` 已有 `queryRunSummary(userId, requestId)` / `queryRunSummary(requestId)` 可按 `requestId` 找 run。

问题只是领域查询接口没有暴露直查能力，导致应用层绕回分页扫描。长会话打开很早的轮次时，可能白扫几十页甚至最多 5000 条 run。

## 3. 目标行为与不变量

### 3.1 行为矩阵

| 场景 | 应发生的读取 | 不应发生的读取 | 前端表现 |
|---|---|---|---|
| 打开主会话 | 主会话 `rows` 快照（按现有 `tailRuns` / `summary`）+ 必要的运行中名册 | 子 Agent 完整 `rows`；整棵工作区文件树；500×3 已结束目录合并；按 200/5000 扫描老轮次 | 与现在完全一致 |
| 主会话里出现子 Agent 卡片 | 只更新卡片身份/状态/摘要 | 子会话 `rows` 请求、子会话 SSE | 与现在完全一致 |
| 打开已结束子 Agent 面板 | 该子会话的一次轨迹数据（沿用 `rows` 快照）；如需更早轮次按现有滚动加载 | 其他兄弟 Agent 的 `rows`；整棵工作区 | 用 `SessionPane` 展示历史轨迹，无新增视觉 |
| 打开运行中子 Agent 面板 | 该子会话快照 + 后续增量 | 其他兄弟 Agent 的 `rows`；整棵工作区 | 思考/回复/工具卡/折叠状态继续流式更新 |
| 打开孙 Agent 面板 | 该孙会话自己的轨迹；按层级继续向下 | 一次性展开整棵子树 | 与普通子 Agent 面板一致 |
| 关闭子 Agent 面板/切换会话 | 释放连接租约与过期缓存 | 保留所有打开过的子会话 | 无残留加载态 |
| 打开右侧工作区 | 当前目录一层（根目录或指定 `path`） | 整棵树递归扫描 | 文件树外观不变 |
| 展开一个文件夹 | 该文件夹下一层 | 其他未展开目录 | 展开后显示该层文件/文件夹 |
| 翻子 Agent 已结束目录页 | 当前页 + 当前页必要元数据 + 运行中名册 | 三路各 500 条全量合并 | “加载更多”行为不变 |
| 打开很老的历史轮次 | 按 `turnId` 或 `requestId` 直接定位 | 最多 5000 个 run 的逐页扫描 | 轮次内容与现在一致 |

### 3.2 必须守住的不变量

1. **同一套渲染**
   - 主会话、普通子 Agent、运行中子 Agent、已结束子 Agent、孙 Agent 仍然走同一套：
     `ConversationSnapshot` / `ConversationRow` → `conversationProjectionStore` → `buildTurnRenderUnits` → `SessionPane` / `ConversationTurnView`。
   - 不新增 `AgentTraceView`、`ReplayTimeline` 一类的平行组件；不复制工具组折叠、状态色、图标和排版。

2. **同一套数据事实**
   - 仍从 Execution Ledger 的现有投影读取。
   - 不伪造运行中状态，不把缺失子会话当作空成功，不绕过 `SessionProjectionService` 的 canonical row 映射。

3. **进入回放和普通轨迹分离**
   - 普通轨迹的加载 gate 只看“当前面板是否打开、是否是普通轨迹”，不看“是否已经存在回放 projection”。
   - 现有 `replayHostActive` 分支和 `ConversationTurnReplayApplicationService` 不纳入本计划的改造范围。

4. **权限边界不放宽**
   - 子会话 `rows` 仍由 `ConversationSessionAuthorizationService.ensureExistingSessionAccessible` 校验。
   - 工作区路径继续经过 `WorkspacePathGuard` / `resolveInsideRoot`，忽略目录和 symlink 规则不变。
   - 新增的按 `requestId` / `turnId` 查询仍限定在已授权会话内，不能凭任意 `requestId` 跨会话读取。

## 4. 详细改造方案

### 4.1 普通 Agent 执行轨迹懒加载

#### 4.1.1 主会话：只加载自己的轨迹

保持 `ChatView` 当前的主会话 `useConversationProjection` 入口不变，但明确以下边界：

- 主会话首屏只拿主会话自己的 `ConversationSnapshot`，沿用 `tailRuns`、`summary`/`full` 和按轮展开逻辑。
- 不因为在主会话里看到 `subagent` 行，就去请求任何 `childSessionId` 的 `rows`。
- 子 Agent 卡片所需的 `childSessionId`、`childRequestId`、`toolCallId` 已经来自父会话的 `subagent` 行或轻量名册；不得为了补卡片信息读取子会话完整轨迹。
- 主会话的目录/名册刷新按 4.3 拆小，不再在每次快照时读三路 500 条。

#### 4.1.2 子 Agent 面板：以“面板真正打开”为唯一入口

保留 `AgentDetailPanel` 作为唯一子 Agent 面板，不新增平行组件。把加载条件显式化为：

```text
当前 Agent tab 被选中并挂载
  + 当前处于普通轨迹模式
  + 该面板拿到 childSessionId
  └─ 才允许订阅/读取该 childSessionId 的轨迹
```

具体设计：

- `ActionView` 已有“只有选中的 agent tab 才调用 `renderAgentTab`”的边界，继续保持；不要改成在后台渲染所有 agent tab。
- `AgentDetailPanel` 继续通过 `useConversationProjection(childSessionId, enabled)` 接入现有 projection store 和连接租约；`enabled` 只由当前面板是否可见/打开决定，不再由“是否已经存在 projection”反推。
- 首次打开时，`SessionPane` 继续显示现有加载态；数据到达后使用同一个 `ConversationTimeline` 渲染。
- 关闭面板或切到别的 tab 时由 React 卸载 `AgentDetailPanel`，触发 `useConversationProjection` 的 `release()`；继续使用现有 `sessionConnection` 的共享租约和 keep-warm，不另造连接管理器。
- 孙 Agent 的 `AgentDetailPanel` 同样由自己的 tab 打开触发，如此逐层向下；不为孙 Agent 做预取或递归加载。

#### 4.1.3 已结束和运行中的子会话

一期推荐**统一复用现有 `useConversationProjection`**，只把 `enabled` 收紧到面板打开：

- 运行中子 Agent：连接先拿到快照，再持续接收增量；思考、助手回复、工具卡和执行状态继续流式更新，行为与现在一致。
- 已结束子 Agent：同样先得到一次快照，之后不再有增量；界面展示已落库的完整轨迹，外观与现在一致。
- 沿用 `tailRuns` 默认值和“向上滚动加载更早轮次”的既有逻辑，不在打开面板时一口气拉取全部历史 run。

不在一期新增一套“已结束专用 snapshot hook”，原因是 `useConversationProjection` 还负责 `reload`、`loadOlder`、共享租约和未来唤醒处理；如果拆出另一套实现，容易出现滚动加载/重连行为分叉，反而违背“同一套渲染和同一套逻辑”。

权衡：

- 这样做的代价是：打开一个已结束子会话时，面板存活期间仍会占用一条 session SSE 租约；关闭后按现有 keep-warm 释放。
- 真正影响性能的是“未打开就预取 N 个子会话”，而不是“当前打开一个面板的一条租约”。先把前者彻底堵住。
- 如果后续真实压测证明“大量已结束面板长期停留”导致连接数明显偏高，再在同一个 `useConversationProjection` 内部加 `snapshot` / `live` 模式：已结束时只用 `conversationProjectionApi.getSnapshot` + `applySnapshot`，`loadOlder` / `reload` 走现有 REST 快照接口；状态若又变成运行中则切回 live。不能另造 renderer 或 store。

#### 4.1.4 收紧 `AgentPreviewTab` 的来源会话读取

`AgentPreviewTab` 需要知道当前 agent tab 的卡片身份，但不应为了标题信息给来源会话建立新的实时连接。改造原则：

1. 优先从 `tab.previewRef`、`tab.fallbackModel`、`tab.fallbackChat` 和当前已加载的 projection store 中解析身份。
2. 如果 `sourceSessionId` 就是主会话或当前已经打开的父面板，读取已有 store 状态即可，不重复建连。
3. 新增“只读 store、不 acquire 连接”的选择器；不要在 `AgentPreviewTab` 中无条件调用一个会建连的 `useConversationProjection`。
4. 只有当来源会话本身就是一个需要展示的面板，或真的需要补取来源会话的历史轮次时，才启用来源会话订阅。
5. 保留 `replaySourceProjection` / `replaySourceMatches` 的现有回放分支，不改变回放上下文判断。

验收时重点检查：从一个主会话打开子 Agent 面板，网络里不应额外出现“为了找卡片而打开另一条会话 SSE”的请求。

#### 4.1.5 回放分支的隔离

- `AgentDetailPanel` 中 `replayHostActive`、`replayChildProjection`、`replayChildMissing` 的判断顺序保持现状。
- 普通轨迹的加载 gate 放在回放分支之外，并显式命名（例如在现有 props/变量基础上区分普通轨迹入口与回放注入入口），避免用“projection 是否存在”推断模式。
- 本计划不修改回放数据加载器；如果因为共享 hook 签名变化必须触碰 `AgentDetailPanel`，回放相关测试必须全部回归通过。

### 4.2 工作区文件树按层加载

#### 4.2.1 后端：返回当前层的目录和文件

当前 `WorkspaceStore.WorkspaceEntry` 已有 `directory` 字段，但 `LocalFsWorkspaceStore.list` 没有返回目录条目。需要补上明确的目录列表语义。

建议方案（保持默认调用兼容）：

- 扩展现有 `GET /api/agent/workspace/files/tree` 参数：
  - `path`：当前要展开的目录，空或省略表示工作区根目录；
  - `maxDepth=1`：只取当前目录的直接子项；
  - `includeDirectories=true`：返回当前层的目录条目（`directory=true`）和文件条目；默认 `false` 保持旧调用行为不变；
  - `limit`：限制当前层条目数量；响应继续返回 `truncated` 和 `total`，不能静默截断。
- `WorkspaceStore.list` / `LocalFsWorkspaceStore.list` 增加 `includeDirectories` 参数；
  - 遍历到当前层时，把不在 `IGNORED_DIRS`、不是 symlink 的目录加入结果，`relativePath` 使用相对工作区根目录的路径；
  - 文件收集、修改时间排序、忽略目录规则与现有实现保持一致；
  - 不进入未展开的子目录；`maxDepth=1` 时只访问当前目录这一层。
- `WorkspaceFileApplicationService`、`AgentWorkspaceController`、`WorkspaceFileTreeRespVO` 透传该参数，并在接口文档中写清楚目录条目的格式。

兼容性要求：

- 旧调用 `listFiles(sessionId)` 不传 `includeDirectories` 时，返回内容保持现状（仅文件），避免影响现有聊天文件清单、测试和外部消费者。
- 已使用 `WorkspaceEntry.directory` 的消费者必须明确过滤；`useSessionWorkspaceFiles` 目前已有 `!entry.directory` 过滤，继续保持。

#### 4.2.2 前端：把“工作区浏览器”和“会话完整文件清单”拆开

新增一个专门的花费小的目录树状态源（可命名为 `useWorkspaceDirectoryBrowser` 或放在现有工作区 hook 内，但职责必须独立）：

状态维度：

```text
sessionId
  ├─ directories: Map<directoryPath, { status, entries, truncated, total }>
  ├─ expandedPaths: Set<directoryPath>
  └─ pendingPaths: Set<directoryPath>
```

加载规则：

1. 切换会话、恢复会话、打开聊天页时，**不再调用** `loadSessionWorkspaceFiles` 预扫工作区。
2. 只有右侧工作区/文件面板实际打开时，才加载根目录：
   - `path` 为空或 `""`
   - `maxDepth=1`
   - `includeDirectories=true`
   - 带当前层 `limit`
3. 用户点击某个目录展开时：
   - 如果该目录已加载，直接展开，不发请求；
   - 如果未加载，只请求该目录这一层；
   - 加载期间沿用现有加载态样式，不新建另一套骨架屏语言。
4. 用户折叠目录后再展开，命中已加载缓存，不重复请求。
5. 切换会话时清空该会话的目录缓存；关闭工作区时保留短期内存缓存可以不重拉，但必须有上限/清理策略，避免连续切换大量会话后内存增长。

界面复用：

- 继续使用 `WorkspaceFileTree` 的行样式、图标、间距和“显示更多”本地分页；不新写第二个文件树组件。
- 给 `WorkspaceFileTree` 增加可选的目录展开回调/受控展开参数（例如 `onToggleDirectory`、`loadingPaths`），目录节点展开前先触发按需加载，数据返回后仍传同一份 `WorkspaceTreeNode[]` 给现有渲染逻辑。
- 当前 `WorkspaceFileTree` 的根层目录默认 `expanded = depth === 0`；接入懒加载后，不能沿用“首屏自动展开所有根目录”，否则会在打开文件区时并发请求所有一级目录。懒加载模式下一次只由用户点击展开某个目录，或仅恢复已经加载过缓存的展开状态。
- `WorkspaceFileTree` 的 50 行本地分页保留；服务端 `truncated` 需要能在树上方或目录行明确提示，不能把截断当完整目录。
- `WorkspaceHomePanel`、`TaskFileSidebar` 的右侧文件浏览器统一接入新目录源；聊天任务里的产物文件列表仍可继续使用 `collectWorkspaceFiles(taskList)`，两者不要互相覆盖。

#### 4.2.3 事件刷新、文件解析和旧清单兼容

1. **`workspace.changed` 事件**
   - 有明确路径时，仍优先 `statFile(sessionId, path)`；只更新受影响路径对应的已加载目录，不重扫整棵树。
   - 没有明确路径或批量事件时，只失效并刷新当前已打开/可见的目录层；不能退回全工作区扫描。
   - 未打开工作区时，事件只记脏标记，不主动发文件树请求。

2. **工具卡/文件卡点击解析**
   - `ui/src/components/ActionView/workspaceFiles.ts` 的 `resolveWorkspaceFileByPathWithRefresh` 目前依赖“刷新完整文件清单”。
   - 改为优先使用已有 `agentWorkspaceApi.statFile(sessionId, path)` 按精确路径解析；仍保留 `sessionArtifactFiles` 作为内存命中，避免每次点击都请求。
   - 只有 `stat` 明确失败时才走现有降级提示，不再用整树扫描作为重试手段。

3. **`sessionWorkspaceFiles` 的保留边界**
   - 不再在 `Home` 初始化和会话切换时调用 `loadSessionWorkspaceFiles`。
   - 聊天侧栏的会话产物清单继续来自对话行/任务里的 artifact；`useSessionFileTasks`、Markdown 相对引用和文件卡片不需要依赖整棵工作区扫描。
   - 保留 `useSessionWorkspaceFiles` 作为显式“完整文件清单”能力，供确需完整清单的入口按需调用；不能把它的旧语义混进目录浏览器。
   - 如果以后要让左侧文件列表也看到工作区文件，应以用户已访问目录的增量为边界，禁止为了列表完整重新递归扫描 2000 个文件。

### 4.3 子 Agent 目录：运行中名册与已结束分页分离

#### 4.3.1 拆分职责

把 `SubagentDirectoryApplicationService` 内部拆成两个清晰职责：

1. **运行中名册 / 会话投影所需的最小目录状态**
   - 只查询未结束（运行中/等待中）的直接子 Agent、后台任务和必要的派发记录。
   - 用于主会话 `SessionProjection`、实时生命周期帧和 `SubagentDirectoryPage.running`。
   - 不再为了这份名册加载已结束的 500 条数据。

2. **已结束目录分页**
   - `queryDirectory(sessionId, endedCursor, endedLimit)` 不再先调用全量 `load(sessionId)`。
   - 已结束页只做当前页查询：
     - `queryDirectSubagentPage(sessionId, true, cursor, limit + 1)` 取当前页和 `hasMore`；
     - `countDirectSubagents(sessionId, true)` 取总数；
     - 只为当前页返回的 `childSessionId` 批量补充派发/后台任务元数据，而不是读全部 500 条。
   - `endedTotal`、`nextCursor`、`hasMore` 的既有语义保持不变。

#### 4.3.2 当前页元数据补齐

为了不丢掉卡片上的派发信息、后台任务信息和失败原因，需要增加定向批量查询，而不是继续用全量列表：

- 对当前页 `visibleRows` 的 `childSessionId` 集合（最多 `endedLimit` 个），批量取：
  - 直接派发记录；
  - 后台任务记录。
- 现有 `queryDirectSubagentPage` 已负责子会话主体；补齐查询只返回当前页命中的记录。
- 对没有 `childSessionId` 的已结束派发/后台任务（例如派发被拒绝或没有独立会话）：
  - 保留现有“可在已结束目录中出现”的产品语义；
  - 改为状态过滤后的有界独立查询，只在第一页需要时合并，并明确计入 `endedTotal` / 游标完整性；
  - 不能再通过读三路 500 条全量名册来把它们筛出来。
- 如果一期要保持现有合并顺序，必须为无子会话条目设计稳定的排序键，不能破坏 SQL cursor 的 `endedAt + sessionId` 排序规则；避免翻页重复或漏项。

#### 4.3.3 主会话投影不再做全量目录合并

`SessionProjectionService` 当前在主快照和实时生命周期帧都调用 `loadSnapshot`。改为按用途取数：

- 主会话快照只需要：
  - 运行中名册（供状态和目录摘要）；
  - 当前 `rows` 中出现的 `childSessionId` 对应的目录条目（用于 `SessionProjection.reconcileSubagentRows` 补全卡片身份和终态）。
- 不再把全部已结束的 500 个直接子会话带进每次主快照。
- 生命周期帧到达时，只刷新运行中名册和受当前时间线影响的条目；已结束历史卡片继续使用已经落在 `rows` 里的状态。

注意保留：

- `SubagentDirectoryApplicationService` 现有 `revision` 递增、`degraded` 降级保留 `lastKnown` 的行为；
- 超限/缺失时的显式标记，不能用空列表冒充“没有子 Agent”。

### 4.4 老轮次直接定位

#### 4.4.1 暴露按轮查询

在 `ExecutionLedgerQueryService` / `ExecutionLedgerQueryServiceImpl` 增加委托方法，直接调用现有仓储 `ExecutionLedgerReadRepository.queryRunsByTurnId(sessionId, turnId)`：

```text
ExecutionLedgerQueryService
  └─ queryRunsByTurnId(sessionId, turnId)
       └─ ExecutionLedgerReadRepository.queryRunsByTurnId
            └─ dialogue_run_ledger_mapper.xml#queryBySessionIdAndTurnId
```

复用现有 `idx_dialogue_session_turn (session_id, deleted, turn_id)`，不再在应用层分页扫描 run。

#### 4.4.2 按 requestId 定位 turn

`SessionProjectionService.resolveTurnIdForRequest(sessionId, requestId)` 改为：

1. 使用 `ExecutionLedgerQueryService.queryRunSummary(requestId)`（或带权限校验的现有等价方法）找到 run；
2. 校验 run 的 `sessionId` 等于当前 `sessionId`，不匹配直接返回 `null`；
3. 取 run 的 `turnId` 返回，不扫描会话 run 列表。

这样，用户打开老轮次或回放某个早期请求时，定位成本从“最多 5000 个 run 的多次分页查询”降为一次按 `requestId` 查询。

#### 4.4.3 按 turnId 取整轮 run

`findTurnRuns(sessionId, turnId)` 改为：

1. 优先调用 `queryRunsByTurnId(sessionId, turnId)`；
2. 保持现有按 `create_time ASC, id ASC` 的轮内顺序，确保 resume/续跑产生在同一 turn 的多个 run 仍然归在同一轮；
3. 不把相邻轮次混入，不改变 `turnHeader` / `run` 分组逻辑。

#### 4.4.4 遗留数据的有界回退

历史数据可能存在 `turn_id` 为空或旧格式 run。处理原则：

- 正常数据全部走直查，不允许无条件回退到 5000 扫描。
- 只有明确检测到“请求锚点对应的 run 存在但 `turnId` 为空”或旧格式兼容场景时，才做一次有上限的兼容回退；回退结果也必须按原轮次规则过滤。
- 在测试中覆盖：
  - 正常老轮次直查；
  - 同一 turn 多个 resume run；
  - `requestId` 属于其他会话时返回空；
  - 缺少 `turn_id` 的遗留数据仍能按现有语义展示，不静默丢掉。

## 5. 接口与数据契约影响

### 5.1 不新增第二套轨迹 API

- 普通子会话轨迹继续使用 `GET /api/agent/conversation/sessions/{sessionId}/rows` 和现有 `/rows/stream`。
- 主会话列表与历史轮次仍使用现有 `ConversationSnapshot` / `ConversationRow`。
- 不为普通懒加载新增 `/trace`、`/agent-events`、`/replay` 类接口。
- 单轮回放接口和模型保持原样，不在本次计划中改造。

### 5.2 接口参数变化

| 接口 | 变化 | 兼容策略 |
|---|---|---|
| `GET /api/agent/workspace/files/tree` | 增加可选 `includeDirectories`；配合现有 `path`、`limit`、`maxDepth` 使用 | 默认 `false`，旧调用行为不变；右侧文件浏览器显式传 `maxDepth=1&includeDirectories=true` |
| `GET /api/agent/conversation/sessions/{sessionId}/subagents` | 响应字段保持 `running`、`ended`、`nextCursor`、`hasMore`、`endedTotal`、`degraded` 不变 | 后端改为按页取数；前端继续使用现有分页 hook |
| `GET /api/agent/conversation/sessions/{sessionId}/rows` | 请求/响应结构不变 | 后端减少目录附带读取，不改变 `ConversationSnapshot` |
| 新增/内部领域方法 `queryRunsByTurnId` | 仅在 domain/infrastructure 层暴露 | 不新增外部接口；继续经过现有会话授权 |

### 5.3 权限与安全

- 子 Agent 面板打开时，仍由原 `rows` 接口校验当前用户对 `childSessionId` 的访问权。
- `queryRunSummary` / `queryRunsByTurnId` 的调用方必须使用当前已授权会话的 `sessionId`，不能只凭前端传来的 `requestId` 读取其他用户数据。
- 工作区按目录展开时，`path` 必须在会话工作区根目录内解析；越界路径、symlink 和忽略目录仍按现有 `WorkspacePathGuard` / `LocalFsWorkspaceStore` 规则拒绝或跳过。

## 6. 文件修改清单

### 6.1 后端（按模块）

**domain**

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerQueryService.java`
  - 增加 `queryRunsByTurnId` 接口。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceStore.java`
  - 扩展 `list` 的目录条目语义或新增明确的目录列表方法。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/TasklistPersistencePort.java`
  - 视需要增加按状态/按子会话 ID 批量查询后台任务的端口方法。

**infrastructure**

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/adapter/repository/ExecutionLedgerReadRepository.java`
  - 暴露 `queryRunsByTurnId` 给领域服务；必要时补充按子会话 ID 批量查派发的方法。
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceStore.java`
  - 支持 `includeDirectories` 和单层遍历；保持忽略目录、symlink、排序和截断语义。
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tasklist/MyBatisTasklistPersistence.java`
  - 如需按状态/按 childSessionId 查后台任务，补充实现。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/impl/ExecutionLedgerQueryServiceImpl.java`
  - 委托新的 `queryRunsByTurnId`。

**case**

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SessionProjectionService.java`
  - `resolveTurnIdForRequest` 改为按 requestId 查 run 摘要；
  - `findTurnRuns` 改为按 turnId 直查，保留遗留数据有界回退；
  - 主快照/生命周期帧不再拉取三路 500 条的全量目录；按当前 rows 的 childSessionId 定向补目录条目。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/SubagentDirectoryApplicationService.java`
  - 拆分运行中名册与已结束分页；
  - `queryDirectory` 取消每页 `load(sessionId)`；
  - 仅为当前页补齐派发/后台任务元数据；
  - 保留 `revision` / `degraded` / `endedTotal` / cursor 语义。
- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationService.java`
  - 透传 `includeDirectories`，保持旧的 `listTree` 调用兼容。

**trigger**

- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java`
  - `/files/tree` 接入 `includeDirectories` 参数和响应。
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentConversationProjectionController.java`
  - 仅在必要时调整 `subagents` 的组装；不改变响应字段。

### 6.2 前端

- `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - 明确按“面板打开且普通轨迹模式”订阅 `childSessionId`；
  - 保持回放分支不变，避免用 projection 是否存在判断模式；
  - 保留 `SessionPane` 和 `SessionComposer` 的现有产品行为。
- `ui/src/components/ChatView/index.tsx`
  - 收紧 `AgentPreviewTab` 对 `sourceSessionId` 的读取，避免为了卡片标题新开来源会话连接；
  - 保持主会话 projection 不变，确认不会因渲染子 Agent 卡而请求子会话 `rows`。
- `ui/src/pages/Home/index.tsx`
  - 移除初始化和切换会话时的 `loadSessionWorkspaceFiles` 自动调用。
- `ui/src/pages/Home/useSessionWorkspaceFiles.ts`
  - 保留完整清单用的加载/缓存能力，但不再作为会话切换的副作用触发；
  - 新的目录浏览器状态放进独立 hook，按 `sessionId + path` 缓存单层结果。
- `ui/src/services/agentWorkspace.ts`
  - `listFiles` 类型和调用参数增加 `includeDirectories`；保留旧调用签名。
- `ui/src/components/ActionView/WorkspaceFileTree.tsx`
  - 增加可选目录展开/加载回调，复用现有行渲染和本地“显示更多”；
  - 支持展开前加载态与 `truncated` 提示。
- `ui/src/components/ActionView/WorkspaceHomePanel.tsx`、`TaskFileSidebar.tsx`
  - 右侧文件浏览器改用按层目录源；
  - 不改变任务产物文件列表的来源和样式。
- `ui/src/components/ActionView/workspaceFiles.ts`
  - 文件路径解析优先走 `statFile`，不再依赖完整树刷新；
  - 保留现有 `sessionArtifactFiles` 内存命中和缺失提示。
- `ui/src/conversation/data/useSessionSubagents.ts`
  - 保持分页合并逻辑；如后端调整 `running` 返回时机，确保翻页响应不会覆盖已有运行中名册。

### 6.3 测试文件

- 后端：
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SubagentDirectoryApplicationServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/SessionProjectionServiceTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java`
  - `LocalFsWorkspaceStore` 对应测试或新增目录列表测试
- 前端：
  - `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
  - `ui/src/components/ActionView/workspaceFiles.test.ts`
  - `ui/src/pages/Home/sessionWorkspaceFiles.test.ts`
  - `ui/src/conversation/data/useConversationProjection` / `sessionConnection` 相关测试
  - `WorkspaceFileTree` / `WorkspaceHomePanel` / `useSessionSubagents` 对应测试（按现有测试布局新增）

## 7. 实施顺序与里程碑

### Phase 1：先修读路径（后端可独立验收）

1. 暴露 `queryRunsByTurnId`，改造 `resolveTurnIdForRequest` / `findTurnRuns`，补老轮次、resume 多 run、跨会话 requestId 和遗留 `turn_id` 测试。
2. 拆分 `SubagentDirectoryApplicationService` 的运行中名册和已结束分页，补“翻页不触发全量三路加载”的调用断言。
3. 收紧 `SessionProjectionService` 目录读取为运行中名册 + 当前 rows 定向元数据。
4. 验证：现有会话投影、目录分页、SSE 生命周期回归通过；查询日志中不再出现每页 3×500。

### Phase 2：普通 Agent 轨迹懒加载（前端为主）

1. 整理 `AgentPreviewTab` 来源会话读取，避免额外建连。
2. 明确 `AgentDetailPanel` 普通轨迹的面板打开 gate；保留回放分支和 5 秒 keep-warm。
3. 补测试：
   - 未打开子面板不出现子会话 `rows` 请求；
   - 打开运行中子面板后继续收到增量；
   - 打开已结束子面板能显示历史轨迹；
   - 孙 Agent 只有打开其面板才加载。
4. 验证：同一 `SessionPane` / `ConversationTurnView` 渲染，无新组件。

### Phase 3：工作区按层懒加载

1. 后端补 `includeDirectories` 与单层目录返回，补根目录/子目录/忽略目录/symlink/越界路径测试。
2. 前端新增目录浏览器状态，去掉会话切换时的预扫描。
3. `WorkspaceFileTree` 接入展开按需加载，保留现有视觉和本地分页。
4. 把文件点击解析从“刷新整树”改为 `statFile`。
5. 验证：切换会话零 `/files/tree`；打开工作区只请求根层；展开目录只请求该层。

### Phase 4：联调、浏览器验收与文档同步

1. 用 `scripts/start-all.ps1` 启动前后端。
2. 用 Ego 浏览器做真实会话验收：
   - 打开含大量子 Agent 的主会话，确认首屏无子轨迹请求；
   - 打开一个已结束子 Agent，确认只加载该子会话并正确显示；
   - 打开一个运行中子 Agent，确认思考/回复/工具卡继续流式；
   - 打开孙 Agent，确认逐层加载；
   - 打开右侧文件区，确认按目录层请求；
   - 翻“已结束”目录页，确认 UI 正常且不再全量合并；
   - 打开很早的历史轮次，确认定位快且内容不丢；
   - 回归现有单轮回放功能，确认不受影响。
3. 同步本计划第 8 节列出的文档，并运行 `scripts/check-docs.ps1`。

## 8. 测试计划

### 8.1 后端测试

1. **老轮次定位**
   - `resolveTurnIdForRequest` 命中时只查 run 摘要，不调用 `querySessionRuns`；
   - `resolveTurnIdForRequest` 的 `requestId` 属于其他 session 时返回 `null`；
   - `findTurnRuns` 调用 `queryRunsByTurnId(sessionId, turnId)`；
   - 同一 turn 多个 run（resume/续跑）顺序与现有行为一致；
   - 缺少 `turn_id` 的遗留 run 走有界回退而不是直接丢失。

2. **子 Agent 目录**
   - 第二页请求不触发 `queryDirectSubagents(sessionId, 500)`、`findBackgroundTasksByParentSessionId(sessionId, 500)`、`queryDirectSubagentDispatches(sessionId, 500)`；
   - `endedTotal` 用 count SQL，`nextCursor` 继续基于 SQL 排序键；
   - `running` 与 `ended` 不交叉重复；
   - 查询失败时保留 `lastKnown` 并设置 `degraded`，不伪造空名册；
   - 当前页补齐 dispatch/background 元数据只查页内 childSessionId。

3. **主会话投影**
   - 主快照不加载已结束的 500 个直接子会话全量；
   - 当前 `rows` 里的子 Agent 卡片仍能补到名称、状态、`childSessionId`；
   - SSE 生命周期帧刷新运行中名册，不重扫已结束目录。

4. **工作区目录**
   - 根目录 `maxDepth=1&includeDirectories=true` 只返回当前层文件和目录；
   - 目录条目的 `relativePath`、`directory=true`、`name` 正确；
   - 忽略目录和 symlink 不进入结果；
   - 指定 `path` 时不能逃逸会话工作区根目录；
   - 默认 `includeDirectories=false` 时旧响应兼容；
   - `limit` 生效并正确返回 `truncated`。

### 8.2 前端测试

1. **普通轨迹懒加载**
   - 主会话渲染多个子 Agent 卡片时，不触发任何 `childSessionId` 的 `useConversationProjection` / 连接；
   - 打开子 Agent tab 才触发一次该子会话读取；
   - 关闭 tab 触发连接 release；
   - 运行中子会话收到增量后，`ConversationTurnView` 的思考、工具卡、最终回复仍按现有逻辑展示；
   - 已结束子会话显示历史数据，不伪造运行态；
   - 孙 Agent 不在打开前加载。

2. **来源会话解析**
   - `AgentPreviewTab` 在已有 `previewRef`/`fallbackModel` 时不为来源会话新建连接；
   - 回放上下文中的 `replaySourceProjection` 仍优先生效。

3. **工作区**
   - 初次加载和切换会话不调用 `agentWorkspaceApi.listFiles`；
   - 打开右侧工作区只调用一次根层目录接口；
   - 展开目录只请求该目录；重复展开不重复请求；
   - 折叠/再次展开不丢失已有层；
   - `workspace.changed` 有路径时只 stat/刷新对应目录；
   - 点击工具卡文件时优先按精确路径 stat，而不是触发全树刷新；
   - 文件树已有行样式、图标、分页和空态不回归。

4. **子 Agent 目录**
   - `loadMore` 只追加当前页；
   - 翻页响应不把已有运行中名册清空；
   - cursor 重复/失败时不重复追加条目，不伪造 `hasMore=false`。

### 8.3 端到端验收

使用 `scripts/start-all.ps1` 启动项目，用 Ego 浏览器执行：

1. 打开一个有大量子 Agent 的主会话，记录网络请求；确认没有子 Agent 轨迹请求和工作区整树请求。
2. 打开一个已结束子 Agent 面板，确认只出现该子会话请求，内容与时间线组件样式一致。
3. 打开一个运行中子 Agent 面板，确认后续思考/回复/工具卡增量持续更新。
4. 从子 Agent 面板打开孙 Agent，确认孙会话按需加载，不连带加载其兄弟节点。
5. 打开右侧工作区，展开多层目录，确认每次只请求当前层；刷新会话后不再全量扫描。
6. 进入子 Agent 目录，连续翻多页“已结束”，确认内容稳定且无重复/漏项。
7. 打开很早的历史轮次，确认记录能直接显示，不再出现长时间等待。
8. 运行现有单轮回放用例，确认“回放本轮执行轨迹”按钮和时间线渲染没有回归。

## 9. 文档同步清单

代码实施时，必须按 `docs/AGENT-DOC-ENTRY.md` 同步以下文档，而不是只改代码：

- `docs/architecture/frontend-architecture.md`
  - 普通主会话、子 Agent 面板、孙 Agent 面板的按需加载边界；
  - 复用 `SessionPane` / `ConversationTurnView`，不新增平行渲染器。
- `docs/architecture/timeline-render-contract.md`
  - 普通执行轨迹的加载/流式契约；
  - 与单轮回放的区别和边界。
- `docs/architecture/workspace-and-artifacts.md`
  - 工作区目录单层 API、右侧文件区懒加载、事件增量刷新；
  - `sessionWorkspaceFiles` 与目录浏览器的职责拆分。
- `docs/reference/frontend-file-preview-contract.md`
  - 文件路径解析改走 `statFile`，不再依赖完整树刷新。
- `docs/reference/api-catalog.md`
  - `/api/agent/workspace/files/tree` 新增 `includeDirectories` 参数及目录条目语义；
  - 其他接口不改变响应的说明。
- `docs/reference/test-suite-map.md`
  - 新增/更新的后端与前端保护测试及其覆盖目标。
- `docs/product/feature-matrix.md`
  - 如果工作区文件浏览或 Agent 面板加载行为对用户可见，补充当前产品行为。
- `docs/architecture/module-map.md` / `docs/architecture/request-flow.md`
  - 如新增 `queryRunsByTurnId`、目录批量查询或服务职责拆分改变了调用链，同步更新。
- `docs/architecture/known-drift.md`
  - 记录旧的“整树扫描 / 每页三路 500 / 按 5000 run 扫描”结论已被替换，避免后续 Agent 继续引用旧说法。

文档完成后运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 10. 验收标准、风险与回滚

### 10.1 验收标准

- [ ] 主会话首屏不请求子 Agent `rows`，不为未打开的子会话建 SSE。
- [ ] 子 Agent / 孙 Agent 只有打开对应面板才加载；运行中继续流式，已结束展示落库轨迹。
- [ ] 主会话快照不再做已结束目录的三路 500 条全量合并。
- [ ] 子 Agent 目录翻页不重查全部已结束名册；cursor、总数、降级状态与前端“加载更多”正常。
- [ ] 切换会话不扫描工作区；打开右侧工作区只取根层，展开目录只取该层。
- [ ] 老轮次按 `requestId` / `turnId` 直接定位，不再做 5000 run 分页扫描。
- [ ] 所有渲染仍复用现有 `SessionPane` / `ConversationTimeline` / `ConversationTurnView`，无第二套卡片、折叠或流式逻辑。
- [ ] 现有单轮回放功能回归通过。
- [ ] 文档检查通过，文档与代码一致。

### 10.2 风险点

1. **共享连接租约**
   - `useConversationProjection` / `sessionConnection` 被主会话、子面板、侧栏多方共享；修改 `enabled` 或订阅时机不能让某个消费者提前 release 其他消费者的连接。
2. **运行中子会话漏帧**
   - 如果为了“只在打开时加载”错误地延迟了运行中的生命周期帧，可能丢失 `subagent_start`、工具状态或最终回复；必须保持运行中子会话的快照 + 增量连续性。
3. **已结束子会话后来被唤醒**
   - 如果一期沿用现有 live projection，自然能收到后续唤醒；如果未来加 snapshot 专用模式，必须在状态重新变为运行中时切回 live，不能永久停留旧快照。
4. **来源会话身份解析**
   - `AgentPreviewTab` 去掉无条件订阅后，已持久化 tab 或缺少 fallback 的旧数据必须仍能解析卡片身份；需要覆盖回放来源和普通来源两种情况。
5. **目录 API 兼容**
   - `includeDirectories=true` 不能让旧消费者把目录当文件；默认 `false` 必须保持旧响应。
6. **工作区清单与文件解析**
   - `sessionWorkspaceFiles` 还服务 Markdown 相对引用、文件卡和路径匹配；不能直接删除或让它永远为空。必须用 `statFile` 补精细路径解析，并保留任务产物来源。
7. **遗留 run 数据**
   - `turn_id` 为空的历史数据必须保留有界 fallback，不能因为改成直查就让老会话突然打不开。
8. **目录分页合并顺序**
   - 如果已结束目录同时包含有子会话条目和 childless 条目，必须重新确认稳定排序和 cursor 计算，不能翻页出现重复或跳项。

### 10.3 回滚策略

- 4 个改造块按 Phase 独立提交、独立测试；出现回归时可单独回退对应块，不把整个读路径一次性重写。
- 工作区目录 API 默认关闭 `includeDirectories`，新前端显式开启；如前端有问题，可暂时恢复旧调用路径而不影响后端其他消费者。
- 不保留长期并存的两套轨迹渲染或两套 projection store；回滚只回退取数入口，渲染层始终只有一套。
