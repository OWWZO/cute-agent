# UI 性能修复计划（第五轮，25 条候选审查）

> 状态：待审核，未实施；本轮未修改源码  
> 日期：2026-11-01  
> 范围：OCR 会话 `27df2d27-6254-45bf-920b-998b91176566` 剩余 6 条 performance + 当前源码补审候选 19 条

## 一、审查结论

- 候选总数：25 条
- 采信：17 条（下面列入修复计划）
- 驳回：8 条（原因见文末）
- 计划只覆盖当前源码中确实存在、且可能形成可验证优化的问题；不代表现在开始实施。

## 二、优先级总表

| # | 优先级 | 位置 | 问题摘要 | 预估 |
|---|---|---|---|---|
| 1 | P0 | `src/components/ChatView/index.tsx:1142-1176`、`src/utils/markdownArtifacts.ts:522-537` | 流式更新时重复扫描会话全部产物并生成快照 | 中 |
| 2 | P0 | `src/components/Dialogue/AgentStepTimeline.tsx:670-689`、`src/components/Dialogue/agentProcessModel.ts:996-1176` | 每次 chat 更新都从头派生全部时间线步骤 | 中 |
| 3 | P0 | `src/components/ActionPanel/MarkdownCodeBlock.tsx:62-64`、`src/components/Dialogue/markdown/KimiCodeFence.tsx:22-32,98-119` | 流式 diff 每帧重新解析并渲染完整代码块 | 中 |
| 4 | P0 | `src/components/Dialogue/useSubAgentSession.ts:507-550` | 累积 SSE 帧缓冲时反复复制数组 | 中 |
| 5 | P0 | `src/components/Dialogue/AgentDetailPanel.tsx:102-125`、`src/utils/chat/subAgentChildSession.ts:478-493,503-543` | 子会话每帧按“轮数 × 全部帧”重复分组和投影 | 中-大 |
| 6 | P1 | `src/components/ChatView/index.tsx:1284-1303`、`src/components/ActionView/ActionView.tsx:997-1004` | 流式任务变化使任务 tab render callback 每次换引用 | 小-中 |
| 7 | P1 | `src/components/Dialogue/index.tsx:90-100`、`src/utils/chat.ts:2335-2353` | 时间线派生层缺失时，流式更新重复克隆并重建任务树 | 中 |
| 8 | P1 | `src/components/ChatView/useConversationStream.ts:774-832` | 单个 run 的事件更新仍复制整个 chatList | 小-中 |
| 9 | P1 | `src/components/ChatView/index.tsx:443-459`、`src/lib/turnGroups.ts:39-118` | 每次历史快照更新都重新分组并合并全部轮次 | 中 |
| 10 | P1 | `src/components/ActionPanel/MarkdownRenderer.tsx:217-226`、`src/lib/markdownBlocks.ts:40-54,100-121` | Markdown 内容变化时重新扫描所有块的链接定义 | 中 |
| 11 | P1 | `src/components/ActionPanel/MermaidBlock.tsx:22-41` | Mermaid 代码每次流式变化都触发全页面 Mermaid 扫描 | 中 |
| 12 | P1 | `src/components/DataChat/SimpleTable.tsx:105-139` | 大结果表一次性创建所有行和单元格 DOM | 中 |
| 13 | P1 | `src/components/ActionView/WorkspaceFileTree.tsx:117-127,176-179` | 展开的文件树对子项全量递归渲染，没有长列表窗口化 | 中 |
| 14 | P1 | `src/components/Dialogue/ThinkingBlock.tsx:47-55,168-171` | 折叠状态下仍逐次扫描整段流式思考文本生成摘要 | 小-中 |
| 15 | P1 | `src/components/Dialogue/ConversationTurnNavigator.tsx:78`、`src/lib/conversationNavigator.ts:86-113` | 长会话变化时逐轮处理完整回复后才截短导航预览 | 中 |
| 16 | P1 | `src/components/Dialogue/TurnNavigatorMarks.tsx:47-73,85-125` | 导航条刻度及悬浮项都按全部轮数创建 DOM | 中 |
| 17 | P1 | `src/components/Dialogue/AgentDetailPanel.tsx:127-134,276-295` | 子 Agent 详情将全部子会话轮次同时挂载 | 中 |

---

## P0：流式热点与累积复制

### P0-1 会话产物收集避免重复扫历史任务

**位置：** `src/components/ChatView/index.tsx:1142-1176`、`src/utils/markdownArtifacts.ts:522-537`

**现状：** `sessionArtifactFiles` 的 memo 依赖 `sessionFileTasks`；活动任务随流式推进时，该值会变化，触发本段重新执行。每次先从 `sessionFileTasks` 收集工作区文件，再从所有 `deferredChatList` 轮次递归收集 artifact 文件，去重后还为每个文件生成快照。活动轮数据在两条来源中可能重复出现，历史 artifact 也会在每次活动更新时重新扫描。

**修改方案：** 在保持后写优先和现有文件身份规则的前提下，复用会话文件任务已有的按轮缓存，避免再次扫描所有历史轮；活动轮仅合并其变化文件。若两类文件来源语义不能完全合并，则至少按 chat 引用缓存历史轮的 artifact 投影，并避免对未变化文件反复生成快照。

**验证方式：** 为 30 轮历史 + 1 个活动轮构造测试，连续改变活动轮时断言历史轮产物投影不重复执行；验证重名文件仍保留最新文件、相对引用仍可解析。运行 Markdown artifact 和 ChatView 定向测试。

### P0-2 仅在任务事实变化时重建 Agent 时间线模型

**位置：** `src/components/Dialogue/AgentStepTimeline.tsx:670-689`、`src/components/Dialogue/agentProcessModel.ts:996-1176`

**现状：** `AgentStepTimeline` 的 `model` memo 依赖整个 `chat` 对象；流式时 chat 每次都会更新，导致 `deriveAgentProcessModel` 重新遍历全部 task groups、扁平化 children、构造全部步骤与分组、计算时长。该模型构建本身是 O(当前轮任务数)，所以即使步骤行使用 memo，成本仍然发生在父级。

**修改方案：** 以能检测任务事实变化的版本/签名作为派生模型失效条件，将运行状态、当前思考文本等独立展示状态与稳定任务模型区分；活动任务事实变化时仍正确更新相应步骤与耗时，不得只按 chat 引用缓存，避免漏掉原地更新。

**验证方式：** 为大量已完成任务追加不改变任务事实的正文更新，断言模型构建不重复执行；再分别新增工具、推进活动工具状态、切换 loading，验证时间线和耗时及时更新。运行 AgentStepTimeline / agentProcessModel 定向测试。

### P0-3 流式 diff 仅在内容稳定后构造完整 diff 视图

**位置：** `src/components/ActionPanel/MarkdownCodeBlock.tsx:62-64`、`src/components/Dialogue/markdown/KimiCodeFence.tsx:22-32,98-119`

**现状：** `createCodeBlock(streaming)` 对 Mermaid 和 Shiki 做了流式降级，但 `diff` 分支没有检查 `streaming`。`DiffCodeFence` 每收到新代码都会 `split("\\n").map(...)` 重新解析所有 diff 行，并映射成对应的全部 DOM 行。

**修改方案：** 流式期间用轻量、受控的纯文本/普通代码展示，不对每个增量构造完整 diff 行视图；完成后再统一解析。保留流式期间可读性、完成后的 diff 展示和复制功能。

**验证方式：** 添加大 diff 流式测试，确认中间态不调用完整 diff parser、最终态显示行数/增删样式与现状一致；运行 MarkdownCodeBlock / KimiCodeFence 测试。

### P0-4 子会话帧缓冲采用增量友好的存储与更新

**位置：** `src/components/Dialogue/useSubAgentSession.ts:507-550`

**现状：** 每批帧都通过 `[...prev.frames, ...patch.frames]` 复制此前累计帧，再由 `pruneBufferedFrames` 可能再次遍历并复制。帧缓冲不能任意裁剪，因为末帧写入账本前的增量内容没有其他副本；但在长时间未结束的流中，帧数组会持续增长，单帧追加成本也随已有帧数上升。

**修改方案：** 不改变“末帧确认前不丢数据”的语义，调整为按消息/工具分组维护可追加缓冲或采用其他增量结构，在对外发布 React 快照时再生成所需数组；末帧确认后只清理对应分组，不对所有旧帧重新做无关解析。

**验证方式：** 测试同组 delta 保留、final 后只压缩对应组、非目标帧顺序不变；用大量连续追加帧的单元测试/基准确认追加不再每次复制完整历史数组。运行 useSubAgentSession 定向测试。

### P0-5 子会话实时帧按 run 单次分组

**位置：** `src/components/Dialogue/AgentDetailPanel.tsx:102-125`、`src/utils/chat/subAgentChildSession.ts:478-493,503-543`

**现状：** `childSession.frames` 每次变化都会重跑 `buildChildSessionRounds`。它对每个历史 run 都调用 `pickRunFrames`，而该函数对整份帧缓冲执行 `filter`；随后每个 run 再合并 replay/live 帧并构造完整 ChatItem。多个历史 run 与持续增多的帧同时存在时，每帧都会重复扫描帧缓冲多次。

**修改方案：** 先将帧按 requestId 一次性分组；没有 requestId 的帧按现有规则归入 live run。再逐 run 构造 ChatItem，并对未变化的历史 run 复用投影结果；保留 replay 在前、live frame 在后的合并优先级及 pending run 行为。

**验证方式：** 覆盖多 requestId、无 reqId live 帧、回放与实时帧重叠、pendingRun 及 run 顺序；用计数测试确认一次构造只扫描帧集合一次。运行 subAgentChildSession / AgentDetailPanel 测试。

---

## P1：长列表与重复派生

### P1-1 减少任务 tab 的 render prop 引用抖动

**位置：** `src/components/ChatView/index.tsx:1284-1303`、`src/components/ActionView/ActionView.tsx:997-1004`

**现状：** `renderTaskTab` 依赖 `taskList`、`workspaceStreamTask`、`conversation.chatList` 等流式状态；其中任务列表会随执行更新。依赖变化导致 callback 身份变化，传入 memoized 的 `ActionView` 后使其重新渲染。这个行为有一部分是为了让当前任务预览实时刷新，不能直接冻结整个 callback。

**修改方案：** 将频繁变化的查找输入通过 ref 或最小化的订阅边界传递给任务预览内容，让 ActionView 的 tab 框架不因每个 taskList 更新而整体重渲染；当前选中的任务内容仍能及时更新。

**验证方式：** 渲染计数测试覆盖“任务数据更新但 tab 未切换”和“选中任务结果更新”；前者断言 tab 框架不重渲染，后者断言预览展示最新内容。运行 ActionView/ChatView 定向测试。

### P1-2 避免时间线兜底重复克隆任务树

**位置：** `src/components/Dialogue/index.tsx:90-100`、`src/utils/chat.ts:2335-2353`

**现状：** 当 `chat.tasks` 暂无 timeline children、但 `chat.multiAgent.tasks` 有事实数据时，每次 chat 更新都会执行 `buildConversationTaskData`。该函数复制 chat 的数据并为每个 task 克隆 plan、resultMap 数组和 toolParam，再完整派生时间线。流式任务推进期间会重复对整组事实任务做这套工作。

**修改方案：** 先确认派生层缺失的具体边界，按事实层引用与任务内容版本签名缓存投影；活动轮只重建确实变化的任务/分组，历史轮继续复用。不能省略原地更新检测，也不能改变 children 重建顺序。

**验证方式：** 构造已存在大量历史工具、当前只追加/更新一张工具卡的 chat，断言历史任务投影复用、活动卡仍能更新；覆盖“派生层暂缺”与“派生层已有 children”两种分支。运行 chat.ts / Dialogue 定向测试。

### P1-3 单个流式 run 更新时避免复制整个 chatList

**位置：** `src/components/ChatView/useConversationStream.ts:774-832`

**现状：** `patchChatByRequestId` 已找到更新项索引，但提交时仍通过 `chatList.map` 创建与历史轮数相同的新数组并检查每一项，只实际替换其中一个元素。长会话在持续收到 run 帧时会反复扫描历史列表。

**修改方案：** 用 `slice` + 直接替换已知索引，或抽取无额外多余遍历的不可变更新工具，保持 chatList 顺序、快照提交和目标 requestId 语义。

**验证方式：** 单测验证只替换命中索引、其他元素引用不变、找不到 requestId 时不提交；以长列表测试确认不再调用全量 map。运行 useConversationStream / draft controller 定向测试。

### P1-4 续跑轮次按局部变化增量合并

**位置：** `src/components/ChatView/index.tsx:443-459`、`src/lib/turnGroups.ts:39-118`

**现状：** `deferredChatList` 任一条目更新都会重新执行 `groupChatsIntoTurns`，并为每个 turn 生成 requestId / pending replay 数组；多 run turn 还会重新 flatMap 任务、时间线、生成文件和思考文本。长会话持续流式时，历史 turn 也重复参与分组与合并。

**修改方案：** 保持 continuation 分组规则与顺序，按稳定 requestId 缓存已完成 turn 的合并结果；仅重建发生变化的活动 turn。对追加历史、回放状态变化和 continuation run 新增设置正确失效边界。

**验证方式：** 覆盖单 run、多个续跑 run、回放完成后 pending id 收缩、前置历史加载；断言历史 turn 结果引用稳定而内容与原合并逻辑一致。运行 turnGroups / ChatView 定向测试。

### P1-5 Markdown 链接定义只分析变化块

**位置：** `src/components/ActionPanel/MarkdownRenderer.tsx:217-226`、`src/lib/markdownBlocks.ts:40-54,100-121`

**现状：** Markdown 被分块后虽能通过 `MarkdownBlock` memo 避免已稳定块重解析，但任何流式内容变化都会让 `blocks` 改变，随后 `collectLinkDefinitions` 再次遍历每个 block 的每一行并创建 split 数组；有链接定义时还会逐块扫描定义和构造字符串。

**修改方案：** 保持跨块引用定义可用和代码围栏/脚注排除规则，缓存已完成块的定义集合，只扫描新增或变化的尾块；合并定义时继续去重保序，避免定义更新时已完成块的正文引用失效。

**验证方式：** 单测覆盖定义在前文、代码围栏内、脚注、重复定义及新尾块新增定义；计数测试确认流式追加只扫描尾块。运行 markdownBlocks 和 MarkdownRenderer 测试。

### P1-6 Mermaid 更新限制在当前图块

**位置：** `src/components/ActionPanel/MermaidBlock.tsx:22-41`

**现状：** `code` 每变化一次都会调用全局 `mermaid.contentLoaded()`。该 API 会扫描文档中的 Mermaid 容器，而不是只解析当前 ref，页面同时存在多个 Mermaid 图时，任一图的代码变化会再次触发其他图的扫描/处理。

**修改方案：** 使用 Mermaid 单图 render API，仅把当前 `code` 渲染到当前容器；确保生成的 SVG id 唯一、取消过期异步结果，并保留错误降级为代码文本的行为。

**验证方式：** 同屏挂载两个 MermaidBlock，仅更新其中一个，断言另一个不重新渲染；覆盖快速连续更新、卸载取消和失败降级。运行 MermaidBlock 定向测试。

### P1-7 大型数据表按可视区域渲染

**位置：** `src/components/DataChat/SimpleTable.tsx:105-139`

**现状：** 所有 `dataList` 行和每行所有列均一次性映射为 `<tr>/<td>`。大查询结果会创建 `行数 × 列数` 的 DOM 节点，超过可视区的行也持续占用渲染和内存成本。

**修改方案：** 在现有固定表头、滚动容器、行列选中与单元格提示行为下，为大结果集增加行窗口化；小表仍维持简单渲染，列语义、选中坐标及空数据提示不变。

**验证方式：** 使用大行数数据验证 DOM 行数受视口窗口约束；滚动后对应内容正确显示；测试选中行列坐标和空表。运行 SimpleTable 定向测试及前端构建。

### P1-8 大型工作区文件树限制已展开行数

**位置：** `src/components/ActionView/WorkspaceFileTree.tsx:117-127,176-179`

**现状：** 所有根节点直接 map；目录打开后会递归 map 它的全部子节点。文件树虽然按目录折叠，但某个目录包含大量文件时，展开就会一次创建该目录下所有行 DOM；多个根目录默认展开。

**修改方案：** 只对超过合理阈值的同层文件列表启用虚拟化或分页窗口，小目录保持原交互；目录展开状态、选中态、键盘/鼠标选择及滚动行为保持一致。避免为了虚拟化把整个树拍平后丢失层级。

**验证方式：** 覆盖大量根文件、单目录大量子文件、多层目录及筛选结果；断言可见行正确、选择回调正确且 DOM 行数受控。运行 WorkspaceFileTree / FileList 定向测试。

### P1-9 折叠思考摘要只检查尾部文本

**位置：** `src/components/Dialogue/ThinkingBlock.tsx:47-55,168-171`

**现状：** 用户折叠仍在流式的思考区后，组件每次 `text` 更新都会调用 `resolveStreamingSummary`，先把整段文本 split 为所有行再从后向前找最后一个非空行。文本越长，折叠状态下每次新增内容的工作和临时数组都越多。

**修改方案：** 仅在折叠且流式时提取最后一行摘要，避免创建完整行数组；若流式 chunk 不一定按换行分割，需在原文本末尾查找最后换行位置并保留当前最后行语义。展开状态不额外做摘要扫描。

**验证方式：** 覆盖空文本、尾部换行、连续空行、超长单行、分块追加和展开/折叠切换；对长文本确认不再生成全量 split 数组。运行 ThinkingBlock 定向测试。

### P1-10 导航预览先限长再整理文本

**位置：** `src/components/Dialogue/ConversationTurnNavigator.tsx:78`、`src/lib/conversationNavigator.ts:41-113`

**现状：** 任一 chat 引用变化都会重建全部导航项。助手预览先对完整 response 执行 trim，再切段落、清理空白并过滤，最后才最多截取 220 字；当前流式回复很长时，每次更新都处理远超展示所需的完整文本。

**修改方案：** 对助手预览采用语义保持的有界解析：只识别前两段和最多 220 字需要的内容，同时保持 trim、空段过滤、空响应和 running 提示规则。可以按 chat 引用缓存历史导航项，只重建变化轮次。

**验证方式：** 对照现有算法覆盖空白、多个段落、换行、超长首段和空响应；长会话更新末轮时断言历史项复用且只读取末轮预览所需的前缀。运行 conversationNavigator 测试。

### P1-11 导航刻度与悬浮列表按需呈现

**位置：** `src/components/Dialogue/TurnNavigatorMarks.tsx:47-73,85-125`

**现状：** 导航刻度和 HoverCard 内容都遍历所有 items 创建按钮；即使聊天正文已虚拟化，导航 DOM 仍与全部对话轮数成正比，活跃下标变化也会使所有刻度重新计算视觉状态。

**修改方案：** 对刻度本身限制可见窗口或使用轻量虚拟化；悬浮列表在打开时按需渲染并对长列表窗口化。保留当前活跃项定位、所有轮次可导航以及无障碍标签。

**验证方式：** 长会话下验证默认导航 DOM 数量有界、悬浮列表仍可滚动访问所有轮次、点击任一窗口项跳转正确；测试活跃项变化和键盘可达性。

### P1-12 子 Agent 详情对历史轮次虚拟化

**位置：** `src/components/Dialogue/AgentDetailPanel.tsx:127-134,276-295`

**现状：** 真实子会话的所有 `childSessionTurns` 都被映射为完整 `Dialogue`。虽然未加载回放的轮次较轻，但数量多时所有轮次壳仍同时挂载；已加载回放的历史工具卡会进一步扩大 DOM 与渲染成本。主会话虚拟列表没有覆盖此独立滚动面板。

**修改方案：** 对子会话轮次使用现有 `VirtualizedTurnList` 或同等窗口化组件；保留子会话专属滚动区域、轮次顺序、按需回放、live run 常驻尾部和面板内跳转行为。

**验证方式：** 大量子会话 run 下检查仅窗口内 Dialogue 挂载；滚动到历史轮次时内容、回放状态和工具卡正确；活动轮持续增长时保持可见。运行 AgentDetailPanel / 子会话列表测试。

---

## 三、驳回项及理由

以下 8 条候选均已核对真实源码；其中部分代码现象存在，但收益不足或问题描述不成立，因此不写入修复计划。

| # | 候选来源/位置 | 结论与理由 |
|---|---|---|
| 1 | OCR：`ui/scripts/generate-opencli-catalog.mjs:249` | **驳回。** 无条件写文件确实会改 mtime，但这是手动运行的目录生成脚本，不在用户聊天运行时链路；修改属于构建工具体验，不纳入本轮前端运行时性能修复。 |
| 2 | OCR：`ui/scripts/check-design-tokens.mjs:164-195` | **驳回。** 遍历和读文件是串行属实，但脚本是设计 token 门禁，扫描约 669 个源码文件且非每帧/用户操作路径；应单独评估 CI 门禁耗时，不与本轮交互性能问题混合。 |
| 3 | OCR：`src/components/genui/GenUiRenderContext.tsx:8-18,23` | **驳回。** 仓库内没有 `GenUiRenderProvider` 的实际调用点，只有 `GenUiModel3D` 使用 context hook；尚不存在实际 Provider 的高频 value 变化场景，因此“Provider value 身份变化导致消费者重渲染”不成立。其未接线问题属于功能/正确性审查，不作为本轮性能项。 |
| 4 | OCR：`src/lib/openui/components/map/map.tsx:173-208` | **驳回。** 多个 effect 职责分别是 reconcile markers 与更新视野，依赖相近不等于会重复执行同一工作；当前缺乏可复现的重复副作用或用户可感知耗时证据，合并反而可能改变相机/标记时序。 |
| 5 | OCR：`src/pages/FeaturedConversations/view.tsx:103-120` | **驳回。** 页数计算虽重复，但只是少量 `Math.ceil` 运算，渲染页数又受分页数据限制，提取常量没有可测的实际收益。 |
| 6 | OCR：`src/pages/FeaturedConversations/view.tsx:92-130` | **驳回。** 内联 handler 每次 render 会产生新函数属实，但页面分页回调只有少数按钮，底层分页组件没有证据表明会因 handler 引用变化触发昂贵子树更新；收益可忽略。 |
| 7 | 补审：`src/components/ChatView/index.tsx:1062-1119` 活动 chat 与 live taskList 重复收集文件任务 | **驳回。** 活动 chat 的派生任务与 live taskList 在某些阶段可能重复代表同一批任务，但 `sessionFileTasks` 对历史 chat 已按引用缓存，live taskList 也只在引用变化时展平；此处仍需每次组装下一份快照并按其语义合并，不能简单删除一侧而保证后轮新数据和活动帧内容正确。单独优化的净收益尚未证明；P0-1 处理会话文件投影时再一起观察。 |
| 8 | 补审：`src/components/DataChat/Chart.tsx:25-54` 每次 option 更新显示 loading | **驳回。** 代码会对新 option 设置 loading，但每个 DataChat 的图表一般在数据返回后才挂载；ECharts 的 `setOption` 已在同一异步 effect 中执行，loading overlay 的短暂出现更像更新反馈，不是“实例重新初始化”。当前没有证据说明它造成显著闪烁或额外数据处理成本，需先通过实际运行复现再列性能修复。 |

## 四、执行边界与验收要求

1. 本文件是待审核计划，不包含代码变更；审核通过前不实施。
2. 实施时先补能复现性能成本的定向测试或计数基准，再逐项改动。
3. 优先级表示用户运行时影响与发生频率的综合排序；P0/P1 均不意味着当前已批准实施。
4. 不改变现有消息、任务、子会话、工具卡和文件产物语义；不新增前端生图 API 配置。
