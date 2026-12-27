---
title: 前端架构与状态流
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-27
verified_commit: working-tree
scope: ui/src + services + hooks + timeline
source_zread:
supersedes:
superseded_by:
---

Turn 分组、续跑 / 后台唤醒合并、导航轨和工作时长口径见 `docs/architecture/turn-grouping-and-navigation-contract.md`。

# 前端架构与状态流

## 它解决什么问题

本文说明前端不是简单的“接口展示层”，而是一个流式事件投影系统：它同时接收提交响应、会话观察流和会话行流，再把三类数据合并成用户看到的对话、任务卡、工作区和运行阶段。

## 当前系统怎么做

前端使用 React 19 + TypeScript + Vite。路由入口在 `ui/src/router/index.tsx`，页面通过 `React.lazy` 懒加载；`RequireAuth` 包住需要登录的主工作区。主界面是 `Home` / `ChatView`，核心状态集中在 `ChatView` 与流式 hook 中。

对外入口由 `HomeEntry` 分流：`/product` 始终渲染懒加载的产品展示页 `pages/Product`；未登录且无查询参数/锚点的 `/` 也渲染该展示页；已登录或带 `?view=`/hash 的 `/` 走原有 `RequireAuth → Home`。分流规则抽为 `shouldShowProductHome`，原有工作台、精选回放和登录回跳链路不变。展示页只含静态示例数据与本地媒体，不请求后端模型或工作区文件。

请求入口分为三类：

- 提交用户消息：`ui/src/services/agentRun.ts` 的 `submitAcceptedCommand` 走 ingress 协议，带 `X-Device-Id`、ingress version、`Authorization`。409 表示已有 run，会把消息改投为指导。
- 会话观察流：`buildAgentSessionStreamUrl` 按 `sessionId + lastEventSeq` 订阅会话级事件，负责跨 run 的连续观察。
- 会话行流：`buildConversationRowsStreamUrl` 按 `sessionId + tailRuns` 订阅服务端组装好的 canonical 行。

`X-Device-Id` 的固定值由无业务依赖的 `ui/src/lib/deviceId.ts` 唯一提供。HTTP 拦截器、
SSE、Agent 提交、文件下载、修复请求和 Task Review 请求直接读取该常量；请求基础设施不再
依赖会话服务。普通 HTTP 上传仍由 `request.ts` 移除 JSON Content-Type 并设置 multipart timeout。

## 模块边界

- `ui/src/router/`：路由与登录守卫。
- `ui/src/pages/`：页面级组合，主要是 `Home`、对外产品展示页 `Product`、`WorkspaceMRag`、`TaskReview`、管理页；精品对话管理状态已抽到 `ui/src/pages/Home/useFeaturedAdmin.ts`。
- `ui/src/pages/Hotspot/Public/`：热点公开阅读站与 Agent 接入页，注册为匿名公开路由 `/hotspot/**`。2026-12-27 已完成 Apple Design 统一重构，取代此前 1:1 复刻 AIHOT 的平行 token 系统：`PublicLayout` 提供 224px 毛玻璃侧栏（941–1175px 为 80px 图标栏、文章阅读页隐藏侧栏）、手机底部毛玻璃 TabBar、跳转链接与焦点管理，不套工作台侧栏；选中胶囊、`PillTabs` 分段滑块、下拉菜单、搜索浮层与底部 `Sheet` 全部走 `@/lib/motion` 的 `SPRING_*` 弹簧预设与 `AnimatePresence`（可中断、可中途反向），底部 Sheet 支持手柄拖拽关闭并带速度交接。视觉 token 不再自建色板，`styles/hotspot.css` 仅将布局尺寸、动效镜像与正文 `.prose` 样式锁在 `.hotspot-scope` 内，颜色/圆角/阴影统一消费全局 `--apple-*`；深浅色统一走 `lib/theme.ts`（`html.dark` + `cute:theme`），不再使用 `data-hotspot-theme`。桌面端支持 `⌘K` / `Ctrl+K` 唤起居中 Spotlight 毛玻璃搜索面板（最近搜索、热门主题、当前热点建议），点击桌面搜索框同样唤起；宽屏首页为左侧时间线卡片流 + 右侧吸顶「当前热点」双栏。页面覆盖首页、全部动态、条目详情/原文、热点榜、事件归档/详情、日报/周报/月报、主题、收藏、反馈、关于/条款/隐私/更新日志/更多；`readingStore.ts`（Zustand + localStorage）保存 `cute:theme`（明暗）、`hotspot:favorites`、`hotspot:read`、`hotspot:font`、`hotspot:recent-searches`、`hotspot:feedback-draft`；首页和全部动态接入只看未读、收藏、已读标记和最近搜索；`publicApi.ts`/`types.ts` 统一处理 Problem JSON、404/410、搜索 503 与反馈 multipart 提交，`seo.ts` 输出标题/描述/canonical/OG/Twitter/JSON-LD/robots 元数据。`pages/Hotspot/` 与 `styles/hotspot.css` 已取消 `check:tokens` / `check:debt` 豁免，与主工作台共用同一套 Apple token 与动效门禁。
- `ui/src/pages/Hotspot/Admin/`：热点运营后台，注册在受保护路由 `/workspace/hotspot/**`，由 `ui/src/router/RequireAdmin.tsx` 校验 `ADMIN` 角色。`AdminLayout` 提供 Sources、Runs、Content、Settings 导航；`adminApi.ts` 复用现有 access token、401 刷新、`Response<T>` 解包与 401/403/409 错误提示。页面覆盖信源管理、运行队列诊断、内容全链路与人工纠正、预算/模型/通知/二维码设置。
- `ui/src/pages/Home/ConversationSidebar.tsx`：工作台侧栏「工作空间」分组与收缩图标栏提供「AI热点」入口，点击跳转 `/hotspot`。
- Home 的会话文件缓存、实时事件合并与 250ms 对账已抽到 `ui/src/pages/Home/useSessionWorkspaceFiles.ts`。
- `ui/src/components/ChatView/`：主对话提交、观察流、前台状态判断、HITL 交互。
- `ui/src/components/Dialogue/`：时间线渲染、工具卡、子智能体卡、最终答案区。
- `ui/src/components/ActionPanel/`：右侧工作区，承载文件、HTML、PDF、PPTX、代码预览。
  `ActionPanel.tsx` 内部直接从 `PanelProvider.tsx` 引用 context provider；`index.ts` 保留对外聚合导出。
- `ui/src/hooks/`：会话时间线、流式文本等 hook。
- `ui/src/conversation/`：服务端会话展示行的唯一消费链。
  - `protocol/`：wire v1 类型、未知 kind 降级、稳定排序、snapshot/delta 校验；
    实时帧是 `frameType` 判别联合，`payload` 在边界一次解析，消费方不再读
    `unknown`；
  - `data/`：per-session Zustand store（快照整体替换、`seq+1` 增量、
    `state` 整体替换、跳号重取）、
    `sessionConnection.ts`（按 session 共享唯一 rows SSE 的连接租约）与订阅 hook；
  - `render/`：只按服务端持久化的 `turnId` 分组的 `buildTurnRenderUnits`，以及按 `kind` 分发的
    `ConversationTimeline` / `ConversationTurnView` / `ConversationRowView`；
    Agent 预览统一用 `ToolPreviewRef` 传身份（toolCallId / childSessionId），
    右侧 tab 不再以 `CHAT.Task` 作为身份载体。
  - `SessionPane.tsx`：所有会话入口共用的加载态、空态、错误态与时间线壳。
  - `replay/`：单轮只读展示回放本地引擎（`replayScript.ts` 时间轴、
    `replayProjection.ts` 本地投影、`useTurnReplay.ts` 播放状态机与
    `TurnReplayContext.tsx` 子会话注入）；不复制渲染组件。
  子 Agent 面板、左侧/右侧会话轨迹与主会话全部走同一条行渲染链路，没有回退分支。
- `ui/src/services/`：HTTP 与 SSE 入口，包含鉴权刷新和可信 origin 校验；设备标识定义在 `ui/src/lib/deviceId.ts`。
- `ui/src/conversation/render/buildTurnRenderUnits.ts` 与
  `ui/src/utils/conversationHistory.ts`：轮次投影与历史元数据。
- `ui/src/utils/timeline/`：canonical timeline 的状态、终态判断与合并辅助。

## 主调用链

1. 用户在 `ChatView` 提交输入。
2. `ui/src/services/agentRun.ts` 校验 URL origin 后 POST 到 ingress 接口。
3. 成功后取得 `sessionId` / `requestId`，`useConversationStream` 建立或复用会话观察流。
4. 会话行流由 `useConversationProjection` 在 session 落库后订阅 `/rows/stream`；没有单独的 run timeline SSE。
5. 控制事件由 `useConversationStream` 消费；可见轨迹直接读 `/rows` 的
   `ConversationRow`（含流式尾行），由 `buildTurnRenderUnits` 聚成轮次，
   不再有第二条事件派生路径。
   轮次分组不再由前端按 run 或 `resume_` 前缀推断：服务端在 `ai_agent_dialogue_run.turn_id`
   落库，续跑 run 继承源 run，前端只消费同一个 `turnId`。
6. `streamState.ts` 判断当前处于 queued、thinking、working、crafting、settling、idle 或 waiting input，并决定是否展示右侧工作区。
7. `ConversationTurnView` / `ConversationRowView` 只渲染 canonical 行；子 Agent 名册、
   Agent tab、文件任务和工作区也读同一份 `ConversationProjectionView`。
   非展示消费者拿到的是 `TurnRenderUnit` / `ToolCardModel`，不构造任何旧任务壳。
8. 刷新或切换会话时，行投影由服务端快照重建，但不能覆盖本地已经流式到达的 RUNNING 内容。
   “当前查看会话”由显式的已提交会话状态维护，不再用行数推断；
   `sessionId` 已存在但首轮 run 还没落库时仍算已提交会话，必须继续渲染该会话
  的加载态，不能清掉恢复指针回欢迎页。反过来，点到一个服务端已不存在、
  本地也没有快照的会话时，必须回滚已提交状态并清指针，避免停在空壳 ChatView。
  切换会话时 committed 会话先指向目标、`currentConversation` 异步追上，这段窗口内
  不得把旧会话写回恢复指针，否则刷新子会话后会错误回到主会话；子会话详情加载完成前
  只显示“正在加载会话轨迹…”，侧栏在首屏加载期间不先闪“暂无会话”。

### 侧栏会话排序

- 侧栏按会话最近真实活动时间（服务端 `last_active_at`）倒序；同一时间戳保持服务端返回顺序。
- 本地会话快照只覆盖标题、运行态、渠道身份等展示字段，不决定列表顺序。
- 只打开或切换历史会话不会刷新活动时间，因此不改变位置；发送消息时本地先写入最新活动时间即时置顶，随后由服务端列表收敛。
- canonical run 收口时，前端把终态写回本地会话快照，再合并服务端列表；这样即使服务端目录晚一拍，侧栏“运行中”计数也会立即归零，且滞后的 RUNNING 不会把已完成会话闪回运行中。
- 同一终态还会通过 `BroadcastChannel` 的 `session-status` 消息直接广播给其它标签页，接收页立即 patch 最近会话行；服务端列表随后返回同一轮次的迟到 RUNNING 时会被终态保护挡住，真正的新一轮因 `runCount` 增加仍可回到运行中。
- 回归保护：`ui/src/pages/Home/homeState.test.ts`。

### 行连接收口

`ui/src/conversation/data/sessionConnection.ts` 是 rows SSE 的唯一建连点。
主会话、左侧会话树、右侧 Agent 面板、子 Agent 预览同时订阅同一 session 时，
只有第一个消费者建立连接，其余消费者共享同一个 store 与 `AbortController`；
最后一个消费者释放后保留 5 秒 keep-warm，再统一 abort。

服务端每 10 秒发一次心跳。客户端连续 30 秒没有收到任何帧（心跳也算）时，
认为这条连接已经失效并主动重开、重新取完整快照；这样开发代理没有把上游
断连传成 `error/close` 时，页面也不会停在“看起来还连着”的僵尸连接上。

这样做的目的不是“省一点内存”，而是消除同源 6 连接上限的结构性风险：
打开一个会话再点开几个 Agent tab，不应该按面板数量线性增加连接。重连、
快照兜底、`session-run-submitted` / `session-run-wake` 触发的重启也都收口在
连接层，`useConversationProjection` 只读 store，不再各自 `querySSE`。

## 数据流 / 状态流

前端有三套容易混淆的状态：

- **提交态**：请求是否成功、是否 409、是否需要把消息改投为当前 run 的指导。
- **观察态**：session stream 持续推送的事件序列，用 `lastEventSeq` 增量推进。
- **渲染态**：chat 数组、任务卡、工具卡、时间线项、右侧工作区可见性、前台 loading。

关键不变量是：控制流由 `useConversationStream` 管；所有会话入口都以服务端
`ConversationRow` 为唯一展示事实，旧 `Dialogue` 分支已经删除。
`chat.tasks` 只是行投影给现有视觉叶子的只读适配；`multiAgent.tasks` 不再参与
展示、重连或 HITL 判断。

### 主会话行模式（已全量）

- 开关：`MAIN_SESSION_ROWS_ENABLED`，生产默认开启；测试环境为兼容既有 fixture 关闭。
- 生效条件：所有会话模式。投影尚未就绪时用本地“待发送轮”占位，
  不回退旧任务树；`hasOlder=true` 也不回退。
- 覆盖范围：首屏固定 `tailRuns = 20`；更早内容由“加载更早记录”按 run 游标
  逐页向前补齐，不再一次拉 100 个 run，也不因为长会话切回旧链。
- 新会话首条消息被 POST 接受前，服务端还没有 session 行；REST 快照兜底
  （`conversationProjectionApi.getSnapshot`）必须 `silent`，失败只由 SSE
  连接状态表达，不能弹“当前会话不存在”的全局 toast。
- 分页合并：更早页只按 `rowId` 合并，`seq/logEpoch/watermark` 仍以实时流为准；
  同一 rowId 以本地现有行为准，历史页不能把实时状态回退。重连快照仍只覆盖 tail，
  本地已加载的更早页会保留，避免用户刚翻出的历史突然消失。
- 渲染结构：仍复用 `VirtualizedTurnList` 与尾部常驻区（最新一轮在收尾前后保持同一父节点，下一轮提交时才转为历史虚拟行）；
  单轮由
  `ConversationTurnView` 渲染，用户消息、附件、思考、工具、子 Agent、终答和
  撤销/复制/复盘动作都来自行 payload；`ConversationRow.payload` 在协议 3.0
  起是按 `kind` 收窄的判别联合，组件必须先判断 `row.kind` 再读字段。
  行内叶子与旧 `Dialogue` 同源：思考用 `ThinkingBlock`、过程回复用
  `MarkdownRenderer`、连续工具行用 `ToolGroup` 折叠、终答用 `ConclusionSection`
  （含 `$$$` 文件卡与全部文件入口），避免行模式出现“简化版”视觉。
  单轮外壳同样保持旧结构：附件独立在用户消息上方，完成后用“已工作 X”折叠过程，
  不再额外插入时间分割线或轮次边框；计划行走 `PlanSection`，HITL 行走
  `ConversationRowView` 的只读卡片 / 工具行，不再经过旧 `Timeline.ToolItem`。
- 轮次动作：撤销只对最后一轮显示；撤销走服务端 `POST /api/agent/sessions/{id}/rewind`，
  软删除该轮时间线与 run 行并重算会话汇总，前端只重新拉投影快照，不再维护
  `undoneTurnId` 本地过滤。刷新、另一个标签页和任务复盘看到的是同一份事实。
- 时间戳：冷投影按服务端本地时区把 `LocalDateTime` 转成绝对时间，避免与实时帧
  相差 8 小时。
- 乐观消息：提交命令时同时写入 `pendingCommandRegistry` 与投影 store 的
  `optimisticCommands`；投影还没落 `userInput` 时生成一个临时轮次（同一
  `requestId` 作为 turnId），新 run 的快照出现同一 turnId / runId / `sourceCommandId`
  或队列项 `clientMessageId` 后立即回收。当前运行轮仍按 `requestId` 读取本次提交快照，
  不能用 canonical 上一轮的 `query` 兜底；行一旦带上同一 `requestId` 的提示词就以行为准。
  该判断集中在 `ui/src/components/ChatView/pendingTurn.ts`，由 `pendingTurn.test.ts`
  覆盖“提交快照优先 / 同 requestId 退场 / 运行中同文本去重 / 续跑不新开占位轮”。
- guidance/held/inject 终态分支：服务端 `injected/queued/held` 只表示消息已受理，不产生新轮次。
  `useConversationStream` 统一通过 `settleOptimisticCommand` 收口：无论 accepted 还是 rejected /
  异常都同时结束 pending 命令并清理 optimistic 占位，被拒/异常另给出 toast；guidance/held 不触发
  旧快照全量重连，队列状态由 inbox 增量推送。canonical `sourceCommandId` 是可选扩展身份，不能
  当作现网唯一对账依据；新 run 仍以 `requestId` / runId / turnId 和队列项 `clientMessageId`
  回收乐观行。
- HITL dock：`hitlDockFromRows` 只认 `kind=hitl` 的行，按 desktop > ask >
  approval 选最新 pending；旧任务树只在投影首帧未到（新会话）或集群模式兜底。
  用户提交后由服务端把同一行原地刷新成终态并推送，前端只读行状态，不再保留
  本地“已决”桥。`desktop_control` 在时间线只渲染只读 `DesktopControlToolCall`
  紧凑行，带按钮的 `DesktopControlCard` 只出现在底部 dock；点击「我已完成」
  成功后派发关闭事件，按 `desktopTabKey(identity)` 关闭对应的桌面预览 tab。

### 子 Agent 名册与目录数据流（2026-12-14）

名册和头部入口是**会话级事实**，不再从当前已加载的时间线行推导：

- `state.subagents`（typed `RunningSubagent[]` + `endedTotal` + `revision` +
  `degraded`）与 `state.backgroundWorks` 来自 `ConversationSnapshot.state`；
  `ChatView` 以它作为“有没有子 Agent、运行中几个”的权威，已加载 chats 只补展示字段。
- `SubAgentsPanel` 将“智能体胶囊”和“会话树按钮”解耦：名册为空时只隐藏胶囊，
  `sub-agents-tree-button` 仍然常驻；入口不依赖是否展开过某轮轨迹。
- 智能体下拉面板会浮在消息区上方，因此必须可退出：点击面板外部或按 `Esc` 收起；
  开始单轮回放时由 `ChatView` 强制切回 `mini`，避免浮层盖住回放控制条的命中区。
- 右侧 `SubAgentDirectoryPanel` 保留完整会话树可视化（`/tree`），同时提供
  “目录”视图读取 `useSessionSubagents` → `GET /sessions/{sessionId}/subagents`；
  服务端把运行中名册与已结束分页拆开：首屏和刷新查运行中名册，已结束页只按
  cursor 查当前页并补齐页内子会话的派发/后台任务元数据；只有第一页合并无子会话
  终态后台任务，不依赖 `/tree` 的 100 节点上限。
- 主会话快照的 `state.subagents` 只读取运行中名册和当前可见行涉及的子会话元数据，
  不再因一次快照加载全部已结束目录；目录翻页也不再调用三路各 500 条全量合并。
- `mergeRows()/prependOlderRows()` 只合并轨迹行；任何投影行合并都不得覆盖或清空
  会话级 `state.subagents` / `state.backgroundWorks`。
- `ConversationTurnView` 只读 `turnHeader.payload` 的 `origin` / `originMeta`：
  `backgroundResult` 不画用户气泡，有有效 `originMeta` 时显示服务端标题；
  不再通过 `runKind`、特殊文案或 `resume_` 前缀猜测轮次类型。

### Agent 派发解析与终态锁（2026-12-14）

- `ui/src/utils/chat/subagent.ts` 解析 ZCode 对齐的 `completed` / `async_launched`、`isAsync`、`content` 块、`backgroundTaskId`、`totalTokens`、`errorMsg`，并兼容旧历史 `status=running`、`run_in_background=true` 与 `key=value` 观察文本。
- 后台启动回执投影为运行中 Agent（`runInBackground=true`，`backgroundTaskId` 缺失时取 `agentId`）；只有真实数据才显示 `totalTokens`。
- `agentRuntimeProjector.ts` 把上述字段透传到 `AgentMember` 与 Dock 子 Agent 项；`conversation/render/toolCardModel.ts` 直接把 `subagent` 行映射成 `presentation.kind=agent`，保留 `agentId` / `backgroundTaskId` / `totalTokens` / `errorMsg` / `subAgentPhase` / 子会话身份。旧 `conversationToolTask.ts` 已删除。
- `subAgentPhase` 与 `subagent_end` 是终态单向锁：迟到的 `async_launched` / `running` 回执不能把已完成卡片改回运行态。
- `send_message` 的 `queued / steered / resumed_background` 都投影为 `display.kind=message`，由消息卡展示目标、摘要、正文和投递状态；后台续跑不再单独生成 Agent 卡。
- `task_stop` 投影为 `display.kind=task_stop`；`agent_list` 走 `list`；`agent` / `task` 没有真实派发身份（`agentId` / `childSessionId`）或派发失败/被拒绝时也不生成 Agent 卡。前端 `toolCardModel.ts` 对缺少身份的 `display.kind=agent` 再降级为 generic 兜底。
- `SubAgentToolCall` 异步启动卡显示运行态与“后台”chip；不渲染文件路径、`outputFile` 或 `canReadOutputFile`。

### 工具卡 Display 协议（2026-12-16）

- canonical 工具卡只消费 `ToolCallPayload.output.display`。`display.kind` 是唯一卡片类型：
  `text / list / schema / describe / keyvalue / table / exec_command / write_stdin /
  code_execution / code_mode / host_cli / search / todo /
  task_stop / message / plan_guidance / plan / ask_user / skill / file_diff / read / browser /
  deep_search / agent / artifacts / mcp`。
- `ui/src/conversation/protocol/rows.ts` 的 `normalizeToolDisplay()` 在 wire 边界做白名单归一化；
  未知 `kind` 降级为 `text`，未知字段丢弃，不再把任意 JSON 传进 renderer。
- `ui/src/conversation/render/toolCardModel.ts` 的 `toToolCardModel(row)` 只读 row；
  `presentation` 由 display 生成，不再读 `messageType / stage / resultMap / rawResult / argumentsRaw`。
- `ToolCardModel` 不再保留 `messageType / rawResult / resultText / patch / files`；
  文件差异只从 `display.kind=file_diff` 取，读取片段只从 `display.kind=read` 取，
  进度只从 `display.kind=mcp` 取。
- `toolRegistry` 按 `presentation.kind` 分流：`generic / edit / read / mcp / exec_command /
  write_stdin / code_execution / code_mode / host_cli / search / web_search / web_fetch /
  list / schema / describe / keyvalue / table / artifacts / todo / task_stop / message /
  plan_guidance / plan / ask_user / skill / agent / browser / deep_search`。五个终端族
  kind 共用 `TerminalToolCall` 外壳，但按 `display.kind` 使用独立标签、摘要和输出区：
  `exec_command` 显示「执行命令」、`write_stdin` 显示「终端写入」、`code_execution`
  显示「运行 Python」、`code_mode` 显示「运行 JS」、`host_cli` 显示「主机 CLI」。
  终端族摘要优先展示模型填写的 `intent`（调用目的）；缺失时回退到命令 / 源码。
  所有工具卡的头部摘要（主文本、次级文本、文件 chips、diff 计数）在折叠与展开态都常驻，
  不会在用户展开详情后收回；
  展开区里的命令、代码与输出统一使用 `text-ui-caption`（13px）。
  `code_execution` 保留原来的 Python 入参代码展示；出参只显示最终执行结果，直接接
  `ExecuteOutput`，不增加「结果」标题或额外操作按钮，也不展示状态、截断或同步等
  附加字段。投影层会剥离 `code_mode` / `code_execution` 的结构化包装，
  只保留 `stdout`、`stderr`、`result`、`preview` 等最终文本，避免界面出现 JSON 字符；
  `code_mode` 有主输出字段时只展示该字段，不再铺开外层诊断字段。
  `browser` 将 `args` 拼成 CLI 命令，展开后以 `$ 命令` 形式展示，出参走 `ExecuteOutput`；
  有 `intent` 时摘要同样在折叠与展开态常驻显示，命令 / 输出字号与终端族一致；失败时从
  `detail.stderr` 的 JSON 中提取具体错误原因，失败卡与运行态均可展开。
  `web_search` 摘要显示 `聚合检索「query」`（展开后仍常驻），右侧显示耗时；展开后以左侧竖线
  导轨列出站点图标、带下划线的标题链接和灰色域名，不把 `hits` 原始 JSON 铺给用户。
  有有效 `publishedDate` 时在域名行显示短日期标签；`imageUrls` 非空时显示最多 3 张缩略图
  （点击新标签打开原图），未请求图片或无图时不显示图片墙。
  站点图标优先用搜索源返回的 `faviconUrl`（Tavily / Exa / Brave）；源未提供或直链
  加载失败时回退后端 `/api/agent/favicon?domain=...` 解析并缓存（HTML 声明 + 常见路径 +
  图片魔数校验，同域名并发合并并落盘），仍失败时回退为域名首字母圆标，不再假设站点
  一定有 `/favicon.ico`。DeepSearch 来源卡片（`SearchListRenderer`）复用同一个
  `SearchSiteIcon` 回退组件并显示短日期标签，不展示 `author` / `timeFilter`。
  `web_fetch` 折叠行显示外链图标 + `阅读 <domain>` + 外链图标，右侧显示耗时，
  整段是可点击的外链（`target="_blank"`），点击直接打开模型抓取的 URL；
  不展示 `content` / `prompt` 等原始字段，失败时保留具体错误原因。
  `image_generation` 不展示“图片生成完成”文本，而是在工具行
  下方展示带预览 URL 的图片小窗；`image_ocr` 只展示纯文本识别结果，调用详情仅保留
  `file_path`。MCP 结果作为一级内容，说明和参数收进二级“调用详情”；compact 短文本
  直接显示，其余结果使用 ZCode 风格 `CodeBlock`（`ui/src/components/ai-elements/code-block.tsx`）
  限高滚动展示，JSON 开启语法高亮，支持自动换行与复制，不再按前 8 行截断。
  列表卡只渲染对象列表，结构卡只渲染字段/指标表，说明卡只渲染
  名称/来源/说明，字段卡只渲染业务字段，表格卡渲染列、预览行与产物文件，产物卡只渲染
  文件与文本；参数与原始 JSON 一律收进共享的二级「调用详情」，对象参数按字段展示。
- ZCode 对齐 renderer 只读 display：终端族不展示 exit_code / duration / produced_files；
  Search 不可展开；Todo 展示步骤与完成计数；MCP 结果一级、参数二级折叠；
  `exit_plan_mode` 用计划预览卡，不摊原始 JSON。
- 计划审批只有一个交互入口：底部 `PlanComposerBar`（ZCode ElicitationDialog 语义）；
  时间线 `plan_approval` 行渲染只读 `PlanPreviewCard`，批准后仍保留计划卡，
  不会出现重复审批界面或批准后空白。
- 流式自动跟随和任务卡点击共用 `isWorkspacePreviewableTask` 准入：只有文件产物、
  成功 `run_sql`、`deep_search`、`browser`、`plan` 能打开右侧任务 tab；但自动跟随
  额外用 `isPlanTask` 排除计划行，计划面板只由“查看完整计划”显式打开，避免流式
  过程中弹出空白 `exit_plan_mode` tab。MCP 原始 `result` 只在时间线 MCP 工具卡内展示，
  `panelContent` 不再把它转成右侧 Markdown。
- `browser` 只有带真实 `url / title / steps` 时才允许自动打开右侧 tab；没有页面信息但
  有命令或输出时仍按浏览器工具卡展示，只有在命令、输出与页面信息都不存在时才退化为
  “浏览器操作完成”文本卡，不把裸 JSON 的 `{` 当摘要。
- 任务预览（`FilePreview`）的主文件解析优先按路径查会话文件目录；目录未命中时，
  `artifacts` 展示回退到 `display.files[].url`（经 `normalizeToolDisplayFile` 转成预览文件），
  让刚生成的图片在目录刷新前也能直接显示图片而不是文件名文本。任务 tab 标题统一走
  `toolLabel(toolName)`，生图工具显示“生成图片”而不是内部工具名。
- DeepSearch 报告产物到达后，`ChatView` 使用工具行 `artifacts[].previewUrl` 与
  `reportFileName` 主动把右侧预览切到新报告；轮次收口触发
  `syncSessionWorkspaceFiles` 强制重拉会话文件清单（不再对未缓存会话直接返回），
  使时间线四个阶段（搜索方向、来源卡、章节进展、报告流式正文）与右侧报告预览保持一致。
- 精品 Conversation 详情与主会话共用 `ConversationSnapshot`：只读入口把行快照
  注入 `ChatView.readOnlyProjection`，不保留任何旧任务适配层。

### 单轮只读展示回放（2026-12-15）

- 入口在终答工具栏：`ConclusionSection` → `MessageToolbar` 的“回放本轮执行轨迹”。
  `ChatView` 持有 `useTurnReplay(mainProjectionSessionId)`，点击后只调用一次
  `conversationReplayApi.getTurnReplay`，把返回的根轮次与 `subSessions` 树规范化后
  交给 `buildReplayTimeline`。
- 回放不重新执行模型或工具，也不重连 SSE：`replayScript` 用后端最终 rows 构造确定性
  增量脚本，文本分块、工具卡运行态到终态、HITL 等待态到答案、子 Agent 派发触发子会话；
  最后一步 `final` 直接收敛到原始最终 rows。
- 回放节拍以肉眼可跟随为准：文本按小块逐步追加，工具 / 子 Agent / HITL 状态停留足够时间，
  仍可通过暂停、继续、重播、跳过控制；这不还原原始执行耗时，也不是请求节流。
- 本地 `replayProjection` 与真实 store 共用导出的 `applyConversationDeltaWork`，再调用
  同一个 `buildTurnRenderUnits`；根轮次通过同一个 `ConversationTurnView` 渲染，子会话
  通过 `TurnReplayContext` 注入 `AgentDetailPanel` → `SessionPane`，不存在回放专用卡片。
- 回放期间 `AgentDetailPanel` 关闭真实 `useConversationProjection` 订阅并隐藏
  `SessionComposer`；上下文用 `rootSessionId`、`turnIds`、`turnRunIds` 匹配当前回放
  会话/轮次，避免同会话其他轮次或切会话后的旧状态串用。缺失子会话显示明确占位。
- 控制条支持暂停、继续、重播、跳过到结束和退出；重播复用本地缓存，不再请求后端。
  切换会话、退出或组件卸载时清理计时器与本地投影。
- 保护测试：`ui/src/conversation/replay/replayScript.test.ts`、
  `replayProjection.test.ts`、`ConversationTurnView.test.tsx`、
  `AgentDetailPanel.test.tsx`、`MessageToolbar.test.tsx`、`ConclusionSection.test.tsx`。

### 普通子 Agent 轨迹按需加载（2026-12-15）

普通会话与单轮回放是两条独立入口，但渲染链路保持同一套：

- 主会话时间线只订阅主会话自己的 `useConversationProjection`；子 Agent 卡片身份来自
  主会话行或轻量名册上的 `childSessionId / childRequestId / toolCallId / 摘要`，
  不预取任何子会话 `rows`，也不为未打开的子会话建立 SSE。
- `AgentPreviewTab` 通过 `useExistingConversationProjection` 只读取已存在的 store，
  为来源会话查找卡片身份时不再顺带 acquire 新连接；来源会话没有打开时回退到 tab 的
  `previewRef / fallbackModel / fallbackChat`。单轮回放的 `replaySourceProjection`
  分支保持优先。
- `AgentDetailPanel` 只在 `panelOpen=true` 且非回放宿主时启用普通子会话订阅；判断
  入口不依赖“投影是否已存在”。ActionView 只挂载当前选中的 Agent tab，所以打开
  某个子 Agent 才加载它的轨迹，孙 Agent 同样逐层打开、逐层加载。
- 运行中的子会话继续走现有的快照 + 增量 SSE；已结束子会话展示账本快照。关闭 tab、
  切换会话或保活宿主失活时由 `useConversationProjection` / `sessionConnection`
  释放连接租约和缓存。
- 主会话、子 Agent、孙 Agent 和单轮回放最终仍进入同一个 `SessionPane` /
  `ConversationTimeline` / `ConversationTurnView` 渲染链，不新增平行组件或第二套
  流式逻辑。

工作区浏览器也改为按需分层：切换会话不再预扫工作区；只有当前前台且已展开的
`WorkspaceHomePanel`（或打开任务文件面板的 `TaskFileSidebar`）才调用
`GET /api/agent/workspace/files/tree?maxDepth=1&includeDirectories=true` 加载根层，
用户展开文件夹时再请求该目录的下一层。同时为根目录和每个展开目录注册
`POST /api/agent/workspace/watch`；文件系统变化后消费 canonical `/rows/stream`
的 `workspace.watch` notice，做 300ms 防抖、并发 2 的目录刷新，只有目录被删除时
裁剪子树并重读父目录。右侧预览监听文件所在目录，120ms 防抖后 `stat` 并重载内容；
未打开工作区时不注册 watcher，也不发起全树请求。notice 带 `changeKind / provider /
sequence`，`RESYNC` 表示整目录重拉；后端按物理目录去重，同一目录多标签页只占一份监听。

## 关键不变量

- 非可信 origin 不能提交 Agent 请求。
- 401 时先刷新 access token，再重试；失败后清理 auth session 并广播过期事件。
- `WAITING_INPUT` 不等于运行结束，不能自动建立新的观察流或抢占工作区。
- 主结论已出但 run 仍在收口时，时间线仍可保持 live，但前台转圈应逐步收敛。
- RUNNING replay 不能覆盖本地已有实时内容；终态 replay 可以按账本完整替换。
- 子事件必须按 `parentToolUseId` / `toolCallId` 挂到父卡，不能在并行子 Agent 时串卡。
- `tool_call` 只作为结构化事件，不应无产物时打开右侧工作区；MCP 原始结果不进入
  `ActionPanel`，只在时间线 MCP 工具卡内展示。
- 历史会话从 summary / replay 重建时，要保留文件卡片、结论文本与 run duration。
- 单轮展示回放只能复用真实聊天的行归约与组件；回放状态必须与全局 store、真实 SSE 和
  执行链完全隔离。
- 普通子 Agent 轨迹只在当前面板打开时订阅；不能用“子 projection 已存在”反推是否
  属于回放，也不能为未打开的兄弟或孙会话预取 `rows`。
- 工作区目录按层加载；隐藏/后台工作区实例与未打开的会话切换不得触发全树扫描。
- 文件树/预览的新鲜度只由文件系统 watcher 驱动，Agent 文件事件不能作为失效源。

### JS 智能界面（cute-ui，施工中）

- 助手正文的新围栏是 `cute-ui`，入口为 `CuteUiMarkdown`。它只切分新围栏；其余文本继续交给旧 Markdown/OpenUI 渲染器，因此旧消息仍可显示，旧 DSL 链路暂未删除。
- 流式链路：围栏扫描 → 懒加载编译 Worker（Sucrase）→ QuickJS Worker（32MiB 堆 / 512KiB 栈 / 500ms）→ `ViewNode` 视图树 → 注册表 Zod 校验 → React 宿主组件。编译、运行、交互都在浏览器侧，后端不执行模型代码。投影层的 `streaming` 必须由所有会话入口传给 `ConversationTurnView`：`SessionPane` 传 `projection.streaming`，主聊天页 `ChatView` 传 `mainProjection.streaming`。未闭合围栏按闭合节点 / 默认 30ms 尾随节流增量编译，可发布完整或部分完整子树（含 `cond ? (<Grid>…)` 三元分支在 `: null` 写出前先渲染已闭合子树）；补全不会替未写完的 hook 调用补 `useState()`。沙箱每次加载用独立函数作用域隔离顶层声明并先快照；流式 `preview` 对尚未流到的数据标识符用不可序列化的占位 Proxy 让静态骨架先显示，真实数据到达后只重建未交互的预览状态；空视图或异常回滚并保留上一版，中间残缺或坏片断不展示诊断、不触发修复。围栏定版后以 `preview: false` 重发一次严格执行，展示错误并按需进入 Autofix。
- 同消息多块由 `MessageRuntime` 协调：`useValue` 变化广播给其它块，块身份由“消息身份 + 顺序号”组成，流式增长时不变。
- `CompileScheduler` 允许同一围栏的追加流先展示已完成的在途编译，改写与定版隔离旧结果。未补全的 HtmlView 保留外部标题和局部占位，完整 HTML 只在加载完成后显示。常驻提示词要求首块先闭合标题和第一张卡片，长列表拆成多个独立围栏块（单消息最多 8 块），`HtmlView` 只用于独立游戏、画布或必须完整 HTML 的嵌入页。
- 新生成图片界面使用 `Image` 展示模型通过 `web_search(include_images: true)` 拿到的真实 http(s) 图片 URL，组件本身不请求搜索接口；旧消息里的 `SearchImage query` 只显示占位，不进入自动搜图或 Autofix。
- `useQuery` 由宿主 `runtime/host-query.ts` 代理外部公网 http(s) GET：统一处理协议/内网地址/凭据校验、默认不带 Cookie、超时、取消、并发与最小间隔限流、内存缓存和 1MB 响应上限；查询结果以 `__query:` 前缀只回灌当前块。`useInterval` 由宿主时钟按最小 250ms 调度并在隐藏页暂停，tick 是合成事件，不授予 `toAssistant` / `openUrl` / `copy` 的宿主动作。模型仍不能直接写 `fetch` 或定时器。
- 交互组件统一采用“宿主组件 + 受控事件 + 宿主 rAF/Canvas”边界：新增图形画布、画板、3D/点云、关系图，实时图表、虚拟表格，CodeMirror 6 代码编辑、TipTap 富文本、dnd-kit 拖拽/看板、文件元数据选择、音频/视频/图片标注对比、树/时间线/Diff；`Map` 增加热力、路径和区域图层。高频指针、动画和滚动都留在宿主，不逐帧穿过 QuickJS；`HtmlView` 仍是完整 HTML 逃生口，不做半截流式。
  - 新版本试跑失败时，`SandboxSession` 恢复上一版 hook 状态并用独立作用域重新加载最后有效代码，`BlockController` 保留最后有效视图；LRU 淘汰前保存状态快照、上次有效代码与 `preview` 标志，恢复后仍可交互。
- 视图树新挂载节点在根元素上带 `cute-node-enter` 入场动画（`ViewTree` 克隆组件根元素加 class，不插 DOM 包裹层；错峰最多 6 档，尊重 `prefers-reduced-motion`）；已有节点更新不重挂载、不重放动画。
- `Input` / `Textarea` 在中文输入法 composition 期间使用本地草稿，结束后才回沙箱；视图更新不会重建正在组字的 DOM 节点。
- 宿主动作桥 `lib/cuteui/bridge.ts` 只允许用户事件触发 `toAssistant` / `openUrl` / `copy`，payload 上限 8KB，`openUrl` 仅 http/https。
- 编译/运行时诊断可走新接口 `POST /api/agent/cuteui/repair`（默认开启，`CUTE_UI_REPAIR_ENABLED=false` 关闭），后端通过流式模型调用返回修复所需的全部 SEARCH/REPLACE 块，不限制块数；前端相同源码/诊断/反馈共享 single-flight 请求且最多同时 2 路，后端同 key 共享 in-flight 且最多同时 4 路模型调用；前端单次等待 70 秒、最多修 2 轮且总预算 135 秒，后端单次模型调用硬超时 60 秒，流式未定版时只增量预览、不展示错误也不修复，定版后才显示诊断并按需 Autofix，失败保留最后有效版或显示诊断与原始代码，不白屏。
- 当前注册表 104 个正式组件。通用图表共用 `Chart` 的行对象数据契约，迷你图共用 `Sparkline` 的一维数据契约；雷达、热力、漏斗、日历热图和实时图保留独立入口。单选和多选保留分开的状态及事件形状，外观由各自 `variant` 选择；`Steps` 同时承接步骤面板，`Button` 支持图标。历史旧名只在回放解析时映射，不进入模型目录和提示词。`pnpm cuteui:build` 生成三份目录并同步后端资源；切换前仍保留旧链路，默认不切换。
- 施工期设置 `CUTE_UI_PROTOCOL=cuteui` 后提示词与 `get_ui_components` 目录一起切到 JS 协议；`get_ui_components` 也按会话提示词标记选择目录，避免会话串线。
- 单块源码不设字符上限、单消息最多 8 个界面块；超出时降级提示，不执行超限块。
- 实时收尾与流式末行复用同一回答身份。历史首次打开先编译渲染原始回复，只有原始回复确实无效时才查修复意图；修复通过编译、执行及宿主校验后，依序合并两轮补丁。修复意图身份为 `sessionId + runId/requestId + 原始源码 SHA-256`（接口字段沿用 `messageId`），落库和重放均最多 64 块；Execution Ledger 的最终回复不被改写，修复只在展示层按原始回复加补丁重放。接口为 `/api/agent/cuteui/repair/intents`。
- 组件标签在沙箱前转成字符串标签，`Math`、`Map` 这类同名组件不会覆盖 JS 内置对象。
- SVG 图元的有限数字字符串（如 `cx="50"`、`size="14"`）在组件校验前归一化为数字，避免模型按 HTML 习惯输出字符串时被误判为需要自动修复的 props 错误；带单位的长度值仍走严格校验。
- 5 个读取 `Series` 的旧图表组件在适配层把普通 JS `series` 对象转为旧实现要求的 element 节点；直接传普通 JSON 不再渲染空图。
- `applyTheme` 同步 `dark` class、`data-theme` 与 `data-openui-theme`，旧官方组件使用的 `--openui-*` 变量才会跟随应用内手动暗色切换。
- OpenUI 卡片的图标不走 `lucide-react/dynamicIconImports`（1700+ 动态 import 会被 Vite 展开成上千个碎 chunk）：`vite.config.ts` 把该 specifier alias 到 `src/lib/openui/lucide-icon-set.ts` 的静态白名单，键名与 `() => Promise<{ default }>` 形状对齐上游；新增图标只改这张表，未收录由 OpenUI `circle-dot` 兜底。
- 浏览器验收用 `pnpm cuteui:accept`：真实 Chrome 跑 CDP 中文组字、核心控件交互、扩展交互矩阵和当前注册表组件的亮/暗渲染；2026-12-27 本轮覆盖 104 个正式组件（亮/暗各 104/104）和 34 个扩展交互矩阵。

## 已知偏差

- `ui/src/pages/ToolCatalog/openCliCatalog.generated.ts` 是生成物，不应人工维护。
- `ui/dist-doc/` 是构建产物，不应作为源码入口。
- 前端源码文件数量大，但真正需要优先维护的是 `ChatView`、`Dialogue`、`services`、`hooks`、`utils/timeline` 这几组。
- `ChatView` 的边界按职责拆：会话文件/产物缓存在 `ChatView/useSessionFileTasks.ts`，
  待打开 tab 意图在 `ChatView/workspaceTabIntents.ts`，流式纯状态函数在
  `ChatView/streamState.ts`；`index.tsx` 只保留布局与接线。
- 有相当多行为约束靠测试固化，而不是单独的说明文档；修改时应先看对应测试名。
- 服务端会话行投影已接入子 Agent 面板和主会话（含运行中），并按 run 游标支持
  “加载更早记录”。普通主会话的旧展示分支已删除；`combineData` /
  `handleTaskData`、`chat.tasks`、`multiAgent.tasks` 均已不存在。
  非展示消费者统一使用 `TurnRenderUnit` / `ToolCardModel`。

## 相关决策

- canonical timeline 优先于临时 run 片段。
- 实时流与历史回放共用投影语义，避免同一批事件在两种路径下呈现不同结构。
- 工作区是否打开由工具结果是否有产物决定，而不是只由事件类型决定。

## 证据基线

- 代码基线：`ec64d0195`（2026-12-12 复审，含未提交改动）
- 核对日期：2026-12-12
- 主要代码入口：
  - `ui/src/router/index.tsx`
  - `ui/src/components/ChatView/useConversationStream.ts`
  - `ui/src/components/ChatView/streamState.ts`
  - `ui/src/components/ChatView/index.tsx`
  - `ui/src/conversation/data/useConversationProjection.ts`
  - `ui/src/components/Dialogue/AgentDetailPanel.tsx`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts`
  - `ui/src/conversation/render/ConversationTimeline.tsx`
  - `ui/src/services/agentRun.ts`
  - `ui/src/conversation/render/buildTurnRenderUnits.ts`
  - `ui/src/utils/conversationHistory.ts`
- 保护测试：
  - `ui/src/conversation/data/conversationProjectionStore.test.ts`
  - `ui/src/conversation/render/buildTurnRenderUnits.test.ts`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
  - `ui/src/components/Dialogue/AgentDetailPanel.test.tsx`
  - `ui/src/components/ChatView/AgentPreviewTab.test.tsx`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.test.tsx`
  - `ui/src/components/ActionView/WorkspaceFileTree.test.tsx`
  - `ui/src/router/routes.test.ts`
- 修改检查清单：
  - 是否同时影响实时流与历史回放？
  - 是否改变 `sessionId` / `requestId` / `lastEventSeq` / `afterSeq` 的语义？
  - 是否改变前台 loading 或工作区自动打开规则？
  - 是否影响子 Agent 卡片嵌套稳定性？
  - 是否跑过对应 vitest 测试？
