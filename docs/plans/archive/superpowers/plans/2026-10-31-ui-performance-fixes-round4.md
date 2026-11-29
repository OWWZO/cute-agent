# UI 性能修复计划（第四轮，25 项）

> 状态：待审核，未实施  
> 生成日期：2026-10-31  
> 来源：OCR 会话 `27df2d27-6254-45bf-920b-998b91176566` 剩余 performance + 当前源码补审

## 一、OCR 清理结果

本轮已从 OCR 会话中删除第三轮已修复的 26 条 performance finding（对应 25 个修复点，观察流有两条重复）：

- comments：2030 → 2004
- performance：45 → 19
- JSONL：13187 行，0 解析错误
- 备份：`27df2d27-6254-45bf-920b-998b91176566.jsonl.bak-20261031-before-perf-round3-fixed`

清理后剩余 19 条 performance 中：

- 保留 13 条，均对照当前源码确认仍存在
- 排除 6 条，原因见下

### 排除项

| 位置 | 原因 |
|------|------|
| `scripts/generate-opencli-catalog.mjs` | 构建脚本，非用户运行时链路 |
| `scripts/check-design-tokens.mjs` | 构建脚本，非用户运行时链路 |
| `src/components/genui/GenUiRenderContext.tsx` | `GenUiRenderProvider` 当前没有调用方，属于未使用路径 |
| `src/lib/openui/components/map/map.tsx` 多 effect 合并 | 生成组件、描述过于笼统，无法形成可验证改动 |
| `src/pages/FeaturedConversations/view.tsx` 分页计数 | 单次除法，性能收益可忽略 |
| `src/pages/FeaturedConversations/view.tsx` 内联 handler | 页面卡片数量有限，收益可忽略 |

## 二、本轮 25 条构成

- 13 条：OCR 清理后仍存在的低中风险项
- 12 条：对照当前热点渲染链新补审的问题

## 三、优先级总表

| # | 优先级 | 位置 | 问题 | 预估 |
|---|--------|------|------|------|
| 1 | P0 | `ActionPanel/useContent.ts` | 与 `useMsgTypes` 重复解析 resultMap / toolResult | 小 |
| 2 | P0 | `ChatView/index.tsx` + `subAgentRoster.ts` | 流式每个 token 全量重建子智能体名册 | 中 |
| 3 | P0 | `ChatView/index.tsx` | 每个流式 tick 为所有任务生成文件快照 | 中 |
| 4 | P0 | `ChatView/index.tsx` | 子 Agent tab 正向遍历全部轮次并重建投影 | 中 |
| 5 | P0 | `Dialogue/AgentStepTimeline.tsx` | 每个 segment 重复取终答并做全文归一化 | 小 |
| 6 | P0 | `DataChat/chartConfig.ts` | 每次图表更新都 JSON 深拷贝全部数据 | 中 |
| 7 | P0 | `ActionPanel/FileRenderer.tsx` | 文本预览无大小/二进制上限 | 小 |
| 8 | P0 | `ActionPanel/MarkdownRenderer.tsx` + `markdownArtifacts.ts` | 流式每个 token 全量重写产物引用 | 中 |
| 9 | P0 | `ActionView/ActionView.tsx` + `FileList.tsx` | 同一 taskList 被重复收集两次文件 | 小 |
| 10 | P0 | `Dialogue/plannerHistory.ts` | 每个 token 深拷贝全部 planner rounds | 中 |
| 11 | P1 | `ChatView/index.tsx` | 任务 tab 查找同时遍历派生层与事实层 | 小 |
| 12 | P1 | `ActionView/FileList.tsx` | 文件树每次渲染都重新构建 | 小 |
| 13 | P1 | `prompt-input/attachments.ts` | blob URL 生命周期依赖外部调用方 | 中 |
| 14 | P1 | `ActionPanel/DeepSearchChapterPanel.tsx` | memo 被每次新建的 model 击穿 | 中 |
| 15 | P1 | `ActionPanel/LegacyDocCanvas.tsx` | 每次渲染新建 pageVirtualization 对象 | 小 |
| 16 | P1 | `PlanView/PlanItem.tsx` | 计时器基于自增 state，存在漂移与闭包读取 | 小 |
| 17 | P1 | `Dialogue/tools/ToolFileChip.tsx` | memo 被内联 onOpen 击穿 | 小 |
| 18 | P1 | `GeneralInput/UploadAttachmentChip.tsx` | 附件 chip 未 memo，输入时全量重渲染 | 小 |
| 19 | P2 | `DataChat/Card.tsx` | `[]` 字面量导致 useMemo 永不命中 | 小 |
| 20 | P2 | `DataChat/index.tsx` | `chartTypes` 静态配置每次渲染重建 | 小 |
| 21 | P2 | `Dialogue/UserBriefCard.tsx` | useMemo 依赖本身每次新建，缓存无效 | 小 |
| 22 | P2 | `lib/openui/.../use-street-route.ts` | 同 routingKey 并发请求未合并 | 小 |
| 23 | P2 | `components/ui/zoomable-image.tsx` | 缩略图无固有尺寸，加载前布局塌陷 | 小 |
| 24 | P2 | `lib/openui/components/html-view.tsx` | ResizeObserver 每次都 postMessage | 小 |
| 25 | P2 | `lib/openui/components/map/map.tsx` | routeNote / routeStatus 每次渲染重算 | 小 |

---

## P0：流式主链路与大数据量（10 项）

### P0-1 useContent 复用已解析任务结果

**文件：** `src/components/ActionPanel/useContent.ts`、`ActionPanel.tsx`

**现状：** `ActionPanel` 先调用 `useMsgTypes`，其中已经执行 `resolveTaskResultMap`、`resolveTaskToolResult`、`resolveTaskToolResultText`；随后 `useContent` 又独立执行一遍 `resolveTaskResultMap` 和 `resolveTaskToolResultText`。流式时每个 token 都会重复遍历最多 4 层 resultMap。

**修改：**
1. `resolveMarkdownContent` 增加可选参数，接收已解析的 `resultMap` / `toolResultText`。
2. `useContent` 接收同一份已解析结果，缺失时再回退解析，兼容其他调用方。
3. `ActionPanel` 把 `msgTypes.resultMap` / `msgTypes.toolResultText` 传进去。
4. 不改变 Markdown 内容生成规则。

**验证：**
- 现有 ActionPanel / Markdown 渲染测试通过。
- 添加计数测试：一次 ActionPanel 渲染中 `resolveTaskResultMap` 只调用一次。

**验收：** 每个面板渲染不再重复解析同一任务。

---

### P0-2 子智能体名册按任务增量缓存

**文件：** `src/components/ChatView/index.tsx`、`src/utils/chat/subAgentRoster.ts`、`src/utils/chat/agentRuntimeProjector.ts`

**现状：** `subAgentRoster = useMemo(() => collectSubAgentRoster(conversation.chatList, activeChat), [conversation.chatList, activeChat])`。`activeChat` 是流式末轮，每个 token 都是新对象，因此 memo 每 token 失效。`collectSubAgentRoster` 会遍历所有 chat，`projectSubAgentItems` 每轮又同时遍历 timeline 和 fact 两套任务树。

**修改：**
1. 用 `WeakMap<CHAT.ChatItem, DockTaskItem[]>` 缓存每个 chat 的子 Agent 投影结果。
2. 名册合并时优先从 activeChat 取增量，历史 chat 直接读缓存。
3. 同一任务 id 保持现有去重与排序语义。
4. 不改变运行中优先排序。

**验证：**
- 30 轮历史 + 当前流式时，名册结果与改造前一致。
- 单次流式 tick 不再对历史轮次重复投影。

**验收：** 名册刷新成本只跟当前轮变化量相关。

---

### P0-3 会话文件快照只重算变化部分

**文件：** `src/components/ChatView/index.tsx`

**现状：** `sessionFileTasks` 每次 `taskList` 变化都会对全部任务执行 `getSessionFileTaskSnapshot`，其中还会对每个任务的全部文件做数组拼装和 `join`。流式时 `taskList` 按帧更新，文件多时会重复扫描整个会话。

**修改：**
1. 为每个 task 快照增加 `WeakMap<object, string>` 缓存。
2. 历史 chat 的任务快照继续复用；只对 live taskList 中新增/变化的任务重算。
3. 先比较任务数组长度和尾部引用，再决定是否生成完整快照。
4. 保持“快照未变时返回原数组”的现有行为。

**验证：**
- 100 个文件、20 轮流式时，快照计算次数明显下降。
- 文件新增/内容更新仍能触发侧栏刷新。

**验收：** 每个 tick 的会话文件处理从 O(全部任务) 降到 O(变化任务)。

---

### P0-4 子 Agent tab 从最新轮次反向查找

**文件：** `src/components/ChatView/index.tsx`

**现状：** `renderAgentTab` 从 `conversation.chatList` 第一条开始正向遍历，每轮都调用 `getRenderedChat`，后者在需要时执行 `buildConversationTaskData` 重建投影。历史越长、打开子 Agent tab 时每次流式渲染越慢。

**修改：**
1. 改为从 `chatList` 末尾向前找，命中当前/最新轮次即停止。
2. 优先直接用 `chat.tasks` 查找；只有派生层缺失时才调用 `getRenderedChat` 重建。
3. 可用 `WeakMap` 缓存每轮投影结果，供同一轮重复查找复用。
4. 不改变找不到父卡时的 fallback 逻辑。

**验证：**
- 现有 SubAgentsPanel / AgentDetailPanel 测试通过。
- 50 轮历史下，打开子 Agent tab 的 `buildConversationTaskData` 调用次数 ≤ 1。

**验收：** 子 Agent 详情不再为历史轮次重复建树。

---

### P0-5 AgentStepTimeline 终答归一化只做一次

**文件：** `src/components/Dialogue/AgentStepTimeline.tsx`

**现状：** `model.segments.map` 内部每个 segment 都调用 `resolveTaskSummaryText(chat.conclusion)`；`isDuplicateOfConclusion` 又对终答和 segment 文本各执行一次正则归一化。终答很长、过程分段很多时，单次渲染会重复扫描全文多次。

**修改：**
1. 在 `map` 外计算一次 `conclusionText`。
2. 预计算 `normalizedConclusion`，传入重复判断函数，避免每个 segment 重新归一化终答。
3. 保留现有的去重判定与 final_reply 规则。
4. 不改变空终答时全部展示的行为。

**验证：**
- 现有 AgentStepTimeline 相关测试通过。
- 构造 50 个 segment + 长终答，归一化调用次数从 O(segment) 降到 1。

**验收：** 过程区渲染不再重复扫描终答全文。

---

### P0-6 DataChat 图表配置去掉 JSON 深拷贝

**文件：** `src/components/DataChat/chartConfig.ts`

**现状：** `buildChartConfig` 第一行 `clonePlainObject(chartCfg)`，内部是 `JSON.parse(JSON.stringify(...))`。每次 `chartData` 更新都会把整份列/行数据序列化再反序列化，大结果集下成本很高。

**修改：**
1. 只克隆会被 `formatData` 修改的层级（row、column、overwriteSource 等），不要整对象 JSON 往返。
2. 或明确 `formatData` 只读输入，改为就地构造新数组/新行对象。
3. 保持 `buildChartConfig` 不修改上游 SSE 对象的约束。
4. 不改变图表、表格、KPI 输出结构。

**验证：**
- 现有 chartConfig 测试通过。
- 1 万行数据下 `buildChartConfig` 耗时不高于改造前，且输入对象未被修改。

**验收：** 图表数据处理不再做整份 JSON 深拷贝。

---

### P0-7 FileRenderer 文本读取增加上限

**文件：** `src/components/ActionPanel/FileRenderer.tsx`

**现状：** code/text/unknown/diff/csv 以及 `forceSource` 模式下直接 `fetch` + `response.text()`，没有 Content-Length、Content-Type 或字节数上限。大文件或二进制文件会整块进内存。

**修改：**
1. 定义 2MB 文本读取上限。
2. 有 `Content-Length` 时先拒绝超限。
3. 读取后按 UTF-8 字节数兜底。
4. 明确二进制 MIME 时给出友好错误；octet-stream 仍允许文本尝试，避免误伤后端未标类型的文本。
5. 复用现有 `resolveUnavailableReason` 展示。

**验证：**
- 正常代码文件预览不变。
- 超限文件显示“文件过大”。
- 二进制 URL 不再整块转字符串。

**验收：** 通用文件预览不会因超大响应卡死页面。

---

### P0-8 Markdown 产物引用改写按文件集缓存

**文件：** `src/components/ActionPanel/MarkdownRenderer.tsx`、`src/utils/markdownArtifacts.ts`

**现状：** 流式每个 token 都调用 `rewriteMarkdownArtifactRefs(整个内容, artifactFiles)`；函数内部每次重新构建 matcher 和 lookup，并对全文做 fence split、链接正则、裸路径正则。有产物文件时这会在每帧重复扫描整段回复。

**修改：**
1. 按 `artifactFiles` 引用缓存 matcher / lookup（模块级 WeakMap）。
2. `MarkdownRenderer` 用 `useMemo` 包住 `normalizedContent`，至少避免同内容重复改写。
3. 评估只改写新增尾部块；若实现成本高，先完成 1 + 2。
4. 不改变链接解析优先级和代码围栏跳过规则。

**验证：**
- 现有 markdownArtifacts / MarkdownRenderer 测试通过。
- 长回复 + 产物文件流式时，matcher/lookup 构建次数从每 token 一次降为每文件集一次。

**验收：** 产物引用改写不再重复构建索引。

---

### P0-9 ActionView / FileList 共享文件收集结果

**文件：** `src/components/ActionView/ActionView.tsx`、`src/components/ActionView/FileList.tsx`

**现状：** `ActionView` 已用 `collectWorkspaceFiles(taskList)` 生成 `catalog` 和 `catalogMap`；嵌入的 `FileList` 又对同一个 `taskList` 调用一次 `collectWorkspaceFiles`，再建一次 map。流式文件变化时两处都重新遍历全部任务/文件。

**修改：**
1. `FileList` 增加可选的已收集文件列表 prop（例如 `filesOverride`）。
2. ActionView 渲染嵌入式 FileList 时传入已收集的 `catalog`。
3. FileList 未传时保持现有自收集逻辑，兼容独立使用。
4. 不改变文件树、搜索、类型筛选行为。

**验证：**
- FileList 独立测试通过。
- ActionView 嵌入场景下 `collectWorkspaceFiles` 每次更新只调用一次。

**验收：** 同一批文件不再被收集两遍。

---

### P0-10 planner rounds 避免每 token 深拷贝

**文件：** `src/components/Dialogue/plannerHistory.ts`、`Dialogue/index.tsx`

**现状：** `buildPlannerRoundsForDisplay` 每次调用都会 `map` 全部 planner rounds，并复制 plan 的 notes/stages/steps/stepStatus 四个数组。`Dialogue` 的 useMemo 依赖整个 `chat` 和 `streamingThought`，流式时每个 token 都触发，历史轮次也被重复深拷贝。

**修改：**
1. 只复制最后一轮（流式可能原地更新的那一轮），历史轮次保持原引用。
2. `Dialogue` 的 memo 依赖收敛为 `chat.multiAgent?.plannerRounds`、`chat.thought`、`chat.plan`、`streamingThought` 等真实输入。
3. 保持 `syncPlannerVersionCursor` 的版本游标语义。
4. 不改变展示内容。

**验证：**
- 现有 plannerHistory / Dialogue 测试通过。
- 10 轮 planner 数据流式时，历史轮次的数组复制次数为 0。

**验收：** planner 展示数据只随最后一轮变化。

---

## P1：高频渲染与内存生命周期（8 项）

### P1-1 任务 tab 查找复用稳定身份

**文件：** `src/components/ChatView/index.tsx`

**现状：** `findTaskByStableKey` 从最新轮次向前遍历，但每轮同时遍历 `chat.tasks` 和 `chat.multiAgent.tasks` 两套任务树，并对每个任务计算稳定身份。任务预览 tab 打开时，流式每次渲染都可能重复全量查找。

**修改：**
1. 优先只遍历 `chat.tasks`（派生层），为空时再回退 `multiAgent.tasks`。
2. 或按 `taskKey` 建立当前 chatList 的查找缓存，chat/任务引用变化时失效。
3. 保留“最新轮次优先”和 fallbackTask 逻辑。

**验证：**
- 现有任务 tab / FilePreview 测试通过。
- 双来源同任务时只返回一次。

**验收：** 任务 tab 查找不再重复走两套任务树。

---

### P1-2 FileList 文件树构建结果缓存

**文件：** `src/components/ActionView/FileList.tsx`

**现状：** 渲染时直接 `<WorkspaceFileTree nodes={buildWorkspaceTree(visibleFiles)} />`。FileList 因复制状态、选中文件、搜索输入等重渲染时，即使 `visibleFiles` 没变，也会重新构建整棵树并排序。

**修改：**
1. 用 `useMemo(() => buildWorkspaceTree(visibleFiles), [visibleFiles])` 缓存。
2. 不改变树的排序和目录聚合规则。

**验证：**
- 现有文件树/搜索测试通过。
- 选中文件或复制状态变化时 `buildWorkspaceTree` 不再执行。

**验收：** 文件树只在文件集合变化时重建。

---

### P1-3 PromptInput 附件 blob URL 生命周期收口

**文件：** `src/components/ai-elements/prompt-input/attachments.ts`

**现状：** `createPromptInputAttachmentItems` 每次都为文件创建 blob URL，但清理完全依赖调用方记得执行 `revokePromptInputAttachmentUrls`。调用方替换列表、抛错或卸载遗漏时，blob 会保留到页面销毁。

**修改：**
1. 在创建入口附近明确所有权注释。
2. 最好由同一个 hook/状态机负责创建与回收，附件移除、清空、卸载时统一 revoke。
3. 不改变附件 item 结构和上传流程。

**验证：**
- 添加/移除/清空/卸载附件后，`URL.revokeObjectURL` 调用次数与创建次数匹配。
- 现有 prompt-input 测试通过。

**验收：** blob URL 不再依赖调用方手工兜底。

---

### P1-4 DeepSearchChapterPanel 模型引用稳定

**文件：** `src/components/ActionPanel/panelResolver.ts`、`DeepSearchChapterPanel.tsx`

**现状：** `DeepSearchChapterPanel` 用 `memo`，但 `panelResolver` 每次解析 deep_search 都调用 `buildDeepSearchChapterWorkspaceModel` 生成新对象，父组件流式更新时 memo 失效。

**修改：**
1. 按 task 稳定身份 + 来源列表签名缓存 chapter model。
2. 或给 `DeepSearchChapterPanel` 增加自定义 comparator，比较 order/title/content/sources 引用等关键字段。
3. 不改变章节展示优先级。

**验证：**
- 现有 DeepSearch 相关测试通过。
- 相同 model 内容重渲染时章节面板不重渲染。

**验收：** 章节面板只在内容实际变化时刷新。

---

### P1-5 LegacyDocCanvas 缓存 pageVirtualization

**文件：** `src/components/ActionPanel/LegacyDocCanvas.tsx`

**现状：** `pageVirtualization={{ zoomScale }}` 每次 `EditorCanvas` 渲染都新建对象，可能触发查看器内部 effect/memo 重新执行。

**修改：**
1. `const pageVirtualization = useMemo(() => ({ zoomScale }), [zoomScale]);`
2. 不改变缩放适配和只读模式。

**验证：**
- 现有 WordRenderer / LegacyDoc 测试通过。
- 拖动面板改变 fit 时，pageVirtualization 只在 zoomScale 变化时换引用。

**验收：** 缩放过程中的无意义对象重建消失。

---

### P1-6 PlanItem 用起始时间推导耗时

**文件：** `src/components/PlanView/PlanItem.tsx`

**现状：** 每秒 `setRunTime(runTime + 1)`，依赖闭包读取旧值；`setTimeout` 实际间隔 ≥1000ms，显示会逐渐漂移，且每次更新都重新渲染整个 PlanItem。

**修改：**
1. 记录 `startedAt`，每秒只更新一个 tick 触发重渲染，显示值由 `Date.now() - startedAt` 推导。
2. 或使用函数式更新并基于时间戳计算。
3. 保持 `in_progress` 才计时、卸载清理 timer。

**验证：**
- 现有 PlanView 测试通过。
- 10 秒后显示值与真实耗时误差 ≤1 秒。

**验收：** 计时不漂移，不依赖闭包旧值。

---

### P1-7 ToolFileChip 稳定 onOpen 或移除 memo

**文件：** `src/components/Dialogue/tools/ToolFileChip.tsx` 及调用方

**现状：** `ToolFileChip` 是 memo 组件，但 `EditToolCall` / `ReadToolCall` 多次传入内联箭头 `onOpen={() => ...}`，父组件每次渲染都换引用，memo 永远不命中。

**修改：**
1. 调用方用 `useCallback` 按文件索引稳定 onOpen；或
2. 如果收益不足，去掉 memo，避免无效浅比较。
3. 保持 chip 的点击/阻止冒泡行为。

**验证：**
- 工具卡现有测试通过。
- 父组件重渲染时，同一文件 chip 不再重渲染（如果保留 memo）。

**验收：** memo 要么真正生效，要么不再制造无效比较。

---

### P1-8 UploadAttachmentChip 增加 memo

**文件：** `src/components/GeneralInput/UploadAttachmentChip.tsx`

**现状：** 每个附件一个 chip，输入框每敲一个字符父组件重渲染，chip 的 props 基本稳定但没有 memo，导致全部附件 chip 跟着重渲染。

**修改：**
1. 用 `memo` 包裹组件。
2. 确认 `onRemoveAttachment` / `onRetryAttachment` 在父级已是稳定引用；若不稳定，一并 useCallback。
3. 不改变上传中/成功/失败状态展示。

**验证：**
- 现有 GeneralInput 测试通过。
- 输入文字时附件 chip 渲染次数不随字符数增长。

**验收：** 输入时附件区不再全量重渲染。

---

## P2：低成本清理（7 项）

### P2-1 DataChat Card 空数组常量

**文件：** `src/components/DataChat/Card.tsx`

**现状：** `Array.isArray(data?.kpiList) ? data.kpiList : []`，无 kpiList 时每次渲染新建 `[]`，`useMemo` 依赖每次变化，缓存永远不命中。

**修改：** 模块级 `const EMPTY_KPI_LIST: KpiItem[] = [];`，回退时使用该常量。

**验证：** 无 kpiList 时 items 的 useMemo 保持引用稳定。

---

### P2-2 DataChat chartTypes 提到模块级

**文件：** `src/components/DataChat/index.tsx`

**现状：** `TypeBar` 内每次渲染新建 5 项 `chartTypes` 配置数组。

**修改：** 移到模块级 `const CHART_TYPE_OPTIONS = [...] as const`，组件内只读。

**验证：** 现有 DataChat 测试通过；TypeBar 重渲染时配置引用不变。

---

### P2-3 UserBriefCard 去掉无效 useMemo

**文件：** `src/components/Dialogue/UserBriefCard.tsx`

**现状：** `asRecord` 对非对象返回新 `{}`，依赖表达式读取的对象每次渲染都是新的，useMemo 实际不会命中，只是增加比较成本。

**修改：**
1. 直接计算 `attachments`；或
2. 把依赖改为 `[tool]`，并对 tool 做整体归一化。

**验证：** 消息卡片渲染结果不变；重渲染时不再执行无效 memo 依赖比较。

---

### P2-4 openui street-route 合并并发请求

**文件：** `src/lib/openui/components/map/use-street-route.ts`

**现状：** 两个 hook 实例在首个响应返回前使用同一 routingKey，会各自发请求；缓存只在成功后写入。

**修改：** 增加 `Map<string, Promise<...>>` in-flight 缓存，成功后转正式缓存，失败后删除。

**验证：** 同 routingKey 并发挂载两个组件，只发一次 fetch。

---

### P2-5 ZoomableImage 预留缩略图尺寸

**文件：** `src/components/ui/zoomable-image.tsx`

**现状：** 缩略图 `<img>` 没有 width/height 或 aspect-ratio，图片加载前按钮高度为 0，加载后布局跳动。

**修改：**
1. 透传可选 `width` / `height`，或给 img 设置 `aspect-ratio`。
2. 不改变点击放大和 Dialog 行为。

**验证：** 慢网下缩略图加载前后布局不跳动。

---

### P2-6 openui html-view 节流 postMessage

**文件：** `src/lib/openui/components/html-view.tsx`

**现状：** iframe 内 ResizeObserver 每次回调都 `parent.postMessage`，内容频繁变化时消息可能过密。

**修改：** 注入的 REPORTER 用 requestAnimationFrame 合并同一帧内的 resize，只在高度变化 >1px 时发送。

**验证：** 复杂 HTML 内容连续变化时，postMessage 次数不超过每帧 1 次。

---

### P2-7 openui map route 文案缓存

**文件：** `src/lib/openui/components/map/map.tsx`

**现状：** `routeNote` / `routeStatus` 每次渲染用条件表达式重算，并创建新的 `routeStatus` 对象。

**修改：** 用 `useMemo` 按 `routeKind` 缓存文案；对象可用模块级常量表。

**验证：** 地图内无关状态更新时 routeNote/routeStatus 引用稳定。

---

## 四、建议实施顺序

| 批次 | 内容 | 说明 |
|------|------|------|
| 批次 1 | P0-1 ~ P0-5 | 流式对话主链路，收益最直接 |
| 批次 2 | P0-6 ~ P0-10 | 数据图表、文件预览、planner 展示 |
| 批次 3 | P1-1 ~ P1-8 | 高频渲染与内存生命周期 |
| 批次 4 | P2-1 ~ P2-7 | 低成本清理，可顺手完成 |
| 验证 | 定向测试 + tsc + build + 全量测试 | 基线仍为 2 个既有失败 |

## 五、自动化验证

```bash
cd ui
pnpm exec vitest run \
  src/components/ActionPanel \
  src/components/ActionView \
  src/components/ChatView \
  src/components/DataChat \
  src/components/Dialogue \
  src/components/GeneralInput \
  src/components/PlanView \
  src/components/ui \
  src/lib/openui \
  src/lib/markdownArtifacts.test.ts \
  src/utils/chat \
  src/utils/chat.test.ts
pnpm exec tsc --noEmit
pnpm build
pnpm test
```

基线：`pnpm test` 目前有 2 个与本轮无关的失败：

- `src/pages/WorkspaceMRag/utils.test.ts` 默认工具地址
- `src/components/GeneralInput/index.test.tsx` “深度思考”旧文案

不允许新增失败。

## 六、风险与缓解

| 风险 | 说明 | 缓解 |
|------|------|------|
| 缓存任务投影 | chat 对象原地更新时 WeakMap 可能返回旧值 | 以任务树引用/内容签名为缓存键，或只在对象引用变化时使用缓存 |
| 文件快照增量 | 任务内容原地变更可能漏刷新 | 保留长度/尾部签名兜底，异常时回退全量 |
| Markdown 引用改写 | 只改写尾部块可能破坏跨块链接定义 | 第一阶段只做 matcher/lookup 缓存，不改写范围 |
| DataChat 浅拷贝 | 可能让格式化函数修改上游对象 | 增加输入未被修改的测试 |
| FileRenderer 上限 | 误伤后端未标类型的文本文件 | 只在明确超限或明确二进制 MIME 时拒绝 |
| memo 调整 | 依赖遗漏会导致不更新 | 保留现有测试，补引用稳定性断言 |

## 七、完成标准

- [ ] 25 项全部实施并有对应测试或手动验证记录
- [ ] 不新增依赖，不改变视觉 token
- [ ] `tsc --noEmit`、`pnpm build` 通过
- [ ] `pnpm test` 无新增失败
- [ ] 流式对话、DataChat、文件预览、子 Agent 详情手动回归通过
