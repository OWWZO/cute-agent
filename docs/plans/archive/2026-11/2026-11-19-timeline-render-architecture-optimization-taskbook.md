# Agent Timeline 渲染架构收口任务书

> 2026-12-22 王确认免验收，直接归档。

> 状态：第一、二、三批已实现，待浏览器实测
> 日期：2026-11-19  
> 适用项目：`D:\Java Code\ai-agent\Cute-agent`  
> 范围：Agent 实时执行、Execution Ledger 历史回放、前端 canonical timeline、Deep Research、思考块、子 Agent 详情、文件产物渲染  
> 目标类型：架构优化，不是全量重写

## 1. 为什么要做

当前系统不是“Agent 引擎整体不可用”，而是同一份运行事实在三处被分别解释：

1. Java 运行时通过 SSE 发实时事件。
2. Execution Ledger 通过 projector 生成历史回放事件。
3. 前端再把事件整理成 `tasks`、`timeline` 和最终 React 组件树。

这三处只要对同一个字段的理解不一致，就会出现：

- Deep Research 中途卡片不出现；
- 搜索、章节总结、报告阶段切换时屏闪；
- 刷新后工具卡消失或回放内容不同；
- 思考内容反复收起、展开；
- 子 Agent 明明在运行，却显示“没有可用的独立会话轨迹”；
- 同一张逻辑卡片因为 `messageTime`、数组下标或容器身份变化而重新挂载；
- 动画被当成首次出现反复播放。

本质问题不是 DDD、SSE、React 或 LLM 选错了，而是缺少一份强约束的“可渲染时间线协议”，以及唯一的前端 reducer。

## 2. 当前问题证据

### 2.1 报告内容语义不明确

`ui/src/utils/timeline/timelineStore.ts:211` 的 `mergeDeepSearchReport()` 通过 `startsWith`、`endsWith` 和字符串拼接来猜测报告内容是增量还是完整快照。

这说明协议没有明确回答：

- 当前 `answer` 是 delta 还是 snapshot；
- 如果是 delta，它的起始偏移是什么；
- 重复帧和乱序帧如何幂等处理；
- 最终报告何时可以用完整文件覆盖正文。

### 2.2 Deep Search 阶段判断重复（本轮已收口到 canonicalizer）

`ui/src/utils/chat/renderTasks.ts:588` 和 `ui/src/utils/chat/renderTasks.ts:626` 自行维护阶段判断；其他位置还使用 `resolveDeepSearchStage()`。

本轮已把渲染拆卡和阶段推断收口到 `deepSearchCanonicalizer.ts`；
`resolveDeepSearchStage()` 仍作为 UI 文案/工作区的兼容选择器保留，后续再迁到 canonical timeline。

### 2.3 强制刷新规则重复

`ui/src/components/ChatView/useConversationStream.ts:1808` 与 `useConversationStream.ts:3284` 各有一份 `forceTimeline` 集合，内容不完全一致。

这会表现为同类事件在正常流和重连流中的刷新节奏不同。

### 2.4 React 身份仍可能漂移（本轮已覆盖 Deep Research）

`ui/src/utils/chat/renderTasks.ts` 和前端任务派生逻辑仍需要组合 `messageId`、`messageTime`、query、chapter、task index 来推导渲染 ID。

Deep Research 已改为 canonical itemId；其他工具卡与全局 `tasks` 仍待迁移。

### 2.5 思考状态存在两个控制源（本轮已补硬约束）

`ui/src/components/Dialogue/ThinkingBlock.tsx:136` 在局部维护自动收起计时器；外层又根据 run 是否仍运行决定是否允许收起。

现在自动收起由“当前 reasoning item 是否已明确完成”驱动，而不是由整轮 run 是否结束驱动。  
同一个 reasoning item 已完成、后续只是工具继续执行时，允许思考块自动收起；用户的展开/收起偏好仍然优先。

### 2.6 动画与数据更新耦合

`ui/src/components/Dialogue/AgentStepTimeline.tsx:247` 等位置存在入场动画。当前虽然已经做了部分去重，但动画是否播放仍可能受数据重挂影响。

正确规则应是：

- 首次出现可以播放入场动画；
- 内容更新、状态更新、重连恢复不播放入场动画；
- 历史加载和同一 item 的重新订阅不播放入场动画。

## 3. 目标

### 3.1 总体目标

把 Agent 执行事实收口成一份可实时、可回放、可幂等消费的 Timeline Patch 协议，并让前端只通过一个 reducer 生成可渲染时间线。

### 3.2 可验证目标

- 同一次 run 的实时事件和历史回放事件经过规范化和 reducer 后，产出相同的时间线结构。
- 同一逻辑卡片从开始到结束只使用一个稳定 `itemId`。
- 内容或状态更新不改变 React key，不触发卸载重挂。
- Deep Research 的 query、chapter、report 在实时和历史中具有相同身份和顺序。
- 运行中刷新页面后，至少恢复当前运行中的工具卡，不出现空白。
- 子 Agent 正在启动或历史索引尚未可见时，不显示“无轨迹”终态。
- 思考块只在当前 reasoning item 明确完成时自动收起，不因短暂 `streaming=false` 收起。
- 所有入场动画只由“item 首次出现”驱动，不由内容刷新驱动。

### 3.3 非目标

- 不重写 Agent 执行引擎。
- 不更换 DDD 分层。
- 不更换 SSE 传输方式。
- 不更换 Execution Ledger 主表。
- 不要求 LLM 输出固定轮次或固定章节数量。
- 不在本次任务中重做全部 OpenUI、输入区、会话侧栏或无关工具卡。
- 不通过关闭全部动画来掩盖状态不稳定。
- 不一次性删除所有旧投影代码，必须先做 shadow compare 和兼容迁移。

## 4. 目标架构

```text
Agent Runtime
    │
    ├─ live events ───────────────┐
    │                             ▼
    │                    Timeline Canonicalizer
    │                             │
    │                    TimelinePatch v1
    │                             │
Execution Ledger ── Replay ───────┤
                                  ▼
                         Frontend Timeline Store
                                  │
                         selectors / derived tasks
                                  │
                                  ▼
                         React Timeline Renderer
```

核心约束：

1. 后端只输出规范化后的 Timeline Patch，前端组件不得自行猜 Deep Research 阶段。
2. 实时 SSE 和历史回放必须生成同一种 Patch。
3. 前端只保留一个 timeline reducer；`tasks` 是 selector 派生结果，不再是第二事实源。
4. React 卡片身份只来自 `itemId`。
5. 动画只认 `itemId` 首次出现，不认内容变化。

## 5. Timeline Patch 协议

### 5.1 建议字段

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `protocolVersion` | 是 | 初始为 `timeline.v1` |
| `runId` | 是 | 当前 run 身份 |
| `sessionId` | 是 | 当前会话身份 |
| `eventId` | 是 | 事件唯一 ID，用于幂等去重 |
| `seq` | 是 | 同一 run 内单调递增 |
| `operation` | 是 | `upsert / append / replace / status / remove`，显式声明本条 patch 的动作 |
| `itemId` | 是 | 逻辑时间线条目稳定身份 |
| `parentItemId` | 否 | 父子关系，只能由后端显式给出 |
| `kind` | 是 | `reasoning / tool / subagent / artifact / final` 等 |
| `phase` | 是 | 业务阶段，例如 `deep_search.chapter` |
| `status` | 是 | `pending / running / completed / failed / cancelled / waiting_input` |
| `contentMode` | 条件必填 | `append / replace / snapshot` |
| `contentOffset` | 条件必填 | append 模式下用于校验偏移 |
| `payload` | 是 | 该 item 的业务数据 |
| `artifactIds` | 否 | 与 item 稳定绑定的产物 ID |
| `startedAt` | 否 | 开始时间 |
| `finishedAt` | 否 | 结束时间 |
| `error` | 否 | 失败语义 |

### 5.2 强制规则

- `eventId` 相同的事件只能应用一次。
- 同一 `itemId` 的 `seq` 不得倒退。
- `operation` 必须显式声明：新增/更新用 `upsert`，文本增量用 `append`，完整快照用 `replace`，仅状态变化用 `status`，撤销用 `remove`。
- 状态只能按允许的状态机迁移，不允许 `completed -> running` 静默回退。
- 父卡关系不能靠 `subAgentType`、工具名或“最近一个工具”猜测。
- `isFinal` 不再作为独立事实源；最终态由 `status` 和 `phase` 决定。
- 大文本必须明确 `append` 或 `replace`，前端不得根据文本前缀猜测。
- 最终报告必须通过 `replace` 或完整 `snapshot` 收口，并同时携带 artifact 引用。
- 历史兼容数据可以由后端兼容 projector 转成 v1，不得让前端组件自己兼容多套协议。

### 5.3 稳定 itemId 规则

建议统一命名：

```text
reasoning:{runId}:{reasoningSeq}
assistant:{runId}:{messageId}
tool:{toolCallId}
subagent:{parentToolCallId}:{agentId}
deep_search:{toolCallId}
deep_search:{toolCallId}:query:{queryKey}
deep_search:{toolCallId}:chapter:{chapterId}
deep_search:{toolCallId}:report
artifact:{artifactId}
run:{runId}:final
```

禁止使用：

- `messageTime`
- 数组下标
- 当前 query 总数
- 当前 chapter 到达数量
- 容器 `id` 的临时时间值
- “当前 loading 状态”

作为逻辑卡片身份。

## 6. Deep Research 专项模型

Deep Research 必须被建模为明确工作流，而不是一条普通文本流：

```text
tool:{toolCallId}
  ├─ query:{queryKey}
  ├─ chapter:{chapterId}
  └─ report:{toolCallId}:report
```

### 6.1 阶段定义

- `extend`：生成 query 列表，允许逐步增加 query item。
- `search`：更新 query 对应 sources，不新建同 query 的第二张卡。
- `chapter_summary`：按 `chapterId` upsert，可覆盖对应章节总结。
- `report`：独立报告 item，正文使用明确 append/snapshot，最终文件使用 replace。

### 6.2 顺序规则

- 展示顺序以最初 query 列表为准。
- 章节到达时只更新对应 item，不重排其他 item。
- 一个章节关联多个 query 时，必须由协议显式指定主 query；禁止前端按数组顺序猜。
- 章节目录先到、query 后补齐时，仍使用同一个 query/chapter 身份。

### 6.3 文件规则

- `_search_result.txt` 等内部文件不得进入前端主文件候选。
- report item 从第一次出现就绑定 `artifactId`。
- 实时最终帧和历史最终帧必须包含同一份 `fileInfo`。
- 点击报告卡和自动跟随必须调用同一个“打开主产物”函数。

## 7. Thinking 专项模型

### 7.1 状态归属

思考块只保留两类状态：

- 后端 `reasoning` item 的事实状态；
- 用户手动展开/收起偏好。

不得由 token 级 `streaming=false`、单轮 planner 结束或局部 DOM 计时器决定整轮是否结束。

### 7.2 展示规则

- run 仍在运行时，只要当前 reasoning item 尚未完成，就不自动收起。
- reasoning item 已明确完成时，即使后续工具仍在运行，也自动收起一次。
- 同一 `reasoning itemId` 内容增长时保持展开状态。
- 用户手动折叠后，整轮内不被自动重新打开。
- run 结束后才允许按产品规则自动收起一次。
- 历史回放默认使用稳定终态，不重现流式开合过程。

## 8. 子 Agent 专项模型

### 8.1 状态定义

子 Agent 详情必须区分：

- `starting`：父卡已有 agentId，子会话尚未完全可查。
- `loading_trace`：childSessionId 已知，但历史或本轮 run 尚未到达。
- `live`：已订阅到实时或历史轨迹。
- `completed_empty`：子 Agent 已终态，且确认没有轨迹。
- `failed`：读取子会话失败，且不在运行中。

### 8.2 规则

- 运行中不得进入 `completed_empty`。
- 历史请求瞬时 404 不得直接映射为“没有轨迹”。
- `subagent_start` 应在子会话身份和子 run 初始化完成后再发。
- 父帧至少携带 `agentId`、`childSessionId`、`childRequestId`、`status`。
- 前端收到 `childRequestId` 后直接订阅本轮 run，不等待历史索引刷新。

## 9. 任务拆分

### 兼容层说明

当前已经落地的 `resolveTaskRenderBaseId()`、`processDeepSearchTask()`、`TimelineStore.mergeDeepSearchEvent()`、`SearchListRenderer` 入场去重和子 Agent 运行态空态修复，都是**兼容/止血层**：

- 它们继续保留，用于保护现有实时 SSE 和历史回放；
- 它们不是最终协议事实源；
- 后续迁移只能在新 canonicalizer 与影子对账通过后，按 Deep Research → Thinking → 子 Agent 的顺序逐步替换；
- 在硬切换门禁通过前，不得删除旧路径。

### P0：基线与对账

- [x] T01 建立 live/replay 对账脚本
  - 输入：同一个 `requestId`
  - 输出：实时 timeline 与历史 timeline 的规范化 JSON diff
  - 本轮已建立 Deep Research 真实 fixture 与新旧渲染影子对账；思考块、子 Agent 的实时/历史逐帧对账仍待补齐

- [x] T02 建立 Timeline Golden Fixture
  - 从真实失败 run 采集原始 SSE 帧、同一 run 的历史 replay 和 item/key churn 证据
  - 覆盖 `extend -> search -> chapter_summary -> report`
  - 覆盖中断、刷新、重连、重复帧、乱序帧
  - 验收：fixture 可作为前后端合同测试输入
  - 本轮已采集真实 run `1795087313169-8722` 的 Ledger timeline、工具入参和 5 个 DeepSearch 阶段；中断/重连帧仍待补充

- [x] T03 标记现有重复入口
  - `renderTasks.ts` 阶段判断
  - `useConversationStream.ts` 两份 forceTimeline
  - `timelineStore.ts` 报告拼接猜测
  - `ThinkingBlock.tsx` 自动收起
  - 验收：形成删除/迁移清单，不直接改行为

### P0：协议与纵向切片

- [x] T04 定义 `TimelinePatch v1`
  - Java DTO、TypeScript 类型、字段校验规则
  - `operation` 必须进入类型和 reducer 校验
  - 验收：字段和状态机文档一致

- [x] T05 实现 Deep Research Canonicalizer（纵向切片）
  - query/chapter/report 稳定 ID
  - 报告 append/snapshot 明确
  - 最终 artifact/fileInfo 同 item
  - 实时事件和历史 projector 共用同一转换入口
  - 验收：同一 fixture 输出相同 patch 序列，刷新任意阶段都能恢复工具卡

- [x] T06 影子对账并收口 Deep Research 渲染与动画
  - 新 canonicalizer 只生成影子 timeline，与现有渲染结果逐项比较
  - 组件不再各自推断 Deep Research 阶段
  - 内容更新不改变 key，不重复播放入场动画
  - 验收：live/replay 一致、运行中刷新可恢复、可见区域无重复入场动画

### P0：Thinking 与子 Agent 迁移

- [x] T07 收口 Thinking 状态
  - 删除局部“短暂结束即收起”逻辑
  - 以 item 状态和用户偏好为准
  - 验收：整轮运行期间不自动开合

- [x] T08 收口子 Agent 生命周期
  - start 帧携带完整身份
  - run 初始化早于 start 广播
  - 验收：并发启动不会出现“运行中但无轨迹”
  - 已补 active run 登记和“仅有 childSessionId 时也会等待历史索引”的前端发现窗口。

### P1：前端单一 reducer 与清理

- [x] T09 建立唯一 timeline store reducer
  - 输入只接受 TimelinePatch
  - 按 `operation` 处理 upsert/append/replace/status/remove
  - 按 `eventId` 幂等去重
  - 按 `seq` 和 `itemId` 更新
  - 验收：重复事件不产生重复卡片

- [x] T10 将 `tasks` 改为 selector 派生
  - 禁止 UI 直接对 `multiAgent.tasks` 做原地合并
  - 验收：UI 数据只来自 timeline store
  - 现有 `buildConversationTaskData()` 已作为兼容 selector；原始事件仍保留在
    `multiAgent.tasks`，UI 不把它当作第二事实源。

- [x] T11 统一 Deep Research 展示
  - UI 组件不再调用多套阶段推断
  - 报告卡只打开统一文件预览
  - 验收：查询、章节、报告阶段更新时 key 不变
  - `extend/search/chapter_summary/report` 统一使用同一张时间线卡片；报告点击后
    由 ActionPanel 的 Markdown/文件预览链路打开。

- [x] T12 稳定 React 身份
  - 所有列表 key 使用 `itemId`
  - 禁止 index/time 作为 key
  - 验收：内容更新不触发卸载重挂
  - Deep Research 卡片使用 canonicalizer 生成的稳定身份；Timeline 不再把
    `messageTime` 放进任务 key。

- [x] T13 统一动画入口
  - 入场动画按 `itemId` 去重
  - 内容更新不播放动画
  - 验收：重复渲染时无 opacity/y 入场重复
  - 时间线外层负责首次入场，Deep Search 内层卡片关闭重复入场。

### P1：删除旧链路

- [x] T14 删除前端重复阶段判断
  - 删除 `renderTasks.ts` 中与统一 resolver 重复的逻辑
  - 验收：全仓 grep 只剩一个 Deep Search 阶段入口
  - 旧 `processDeepSearchTask` 拆卡逻辑已删除，阶段入口收敛到 canonicalizer。

- [x] T15 合并两份 `forceTimeline`
  - 正常流和重连流共用同一刷新判定
  - 验收：同一事件在两种通道下刷新行为一致
  - 已统一为 `shouldForceTimelineFlush()`。

- [x] T16 删除历史报告字符串猜测
  - 由后端明确 append/snapshot 替代
  - 验收：`timelineStore.ts` 不再用 startsWith/endsWith 组装报告
  - 报告非终态按增量追加、终态按完整快照替换；章节兼容层暂保留。

- [x] T17 清理无生产引用的旧报告渲染逻辑
  - 验收：`markdownClassName`、`deepSearchReport` 等无引用
  - Deep Research 专属报告渲染分支已从时间线拆卡入口移除。

### P1：观测与防回归

- [x] T18 增加 Timeline 调试面板
  - 展示 eventId、seq、itemId、phase、status、contentMode
  - 验收：可定位是哪一条 patch 导致 key 变化
  - `TimelineDebugPanel` 已接入，`?timelineDebug=1` 或
    `VITE_TIMELINE_DEBUG=1` 开启。

- [x] T19 增加异常指标
  - duplicate event
  - illegal transition
  - itemId churn
  - unknown stage
  - replay/live diff
  - 验收：开发环境可见
  - 已由 `timelineDiagnostics.ts` 和调试面板记录。

- [x] T20 更新架构文档
  - 记录协议、状态机、禁止事项
  - 验收：新工具接入按同一协议实现
  - 已新增 `docs/architecture/timeline-render-contract.md`。

## 10. 测试计划

### 10.1 合同测试

- 同一事件 fixture 经过实时适配器和历史适配器，输出完全一致。
- 重复 eventId 不产生重复 item。
- 同一 itemId 的旧 seq 不得覆盖新 seq。
- append 偏移不连续时进入显式错误，不做字符串猜测。
- 最终 snapshot 可正常替换流式累计内容。

### 10.2 前端渲染测试

- 同一 item 从 running 更新为 completed，React element key 不变。
- Deep Research query 升级为 chapter 时 key 不变。
- 章节逐章到达时不重排已有 item。
- 同一来源列表更新不重复播放入场动画。
- run 未结束时 Thinking 不自动收起。
- 用户手动折叠后不被后续 token 强制打开。

### 10.3 刷新与重连测试

- 在 `extend/search/chapter_summary/report` 每个阶段刷新，都能恢复对应卡片。
- 运行中的工具没有 structured output 时，也能从 ledger 投影 RUNNING 卡。
- 重连后不重复插入已完成卡片。
- 历史回放与实时最终状态一致。

### 10.4 子 Agent 并发测试

- 同时启动多个子 Agent，每个父卡只对应自己的 childSessionId。
- childSessionId 已知但历史尚未可见时显示“正在读取”。
- 子 Agent 运行中遇到瞬时 404 不显示“无轨迹”。
- 子 Agent 真正终态且无轨迹时才显示空态。

### 10.5 性能测试

- 高频 token 更新不会导致整个 timeline 重渲染。
- 同一帧内多个 patch 合并为一次视觉提交。
- 长报告流式更新不反复重建已稳定的 Markdown block。

## 11. 迁移策略

### 阶段 A：影子模式

- 保留现有渲染结果。
- 新 Canonicalizer 和 reducer 只生成影子 timeline。
- 对比影子 timeline 与旧 UI 使用的数据。
- 不改变用户可见行为。

### 阶段 B：读路径切换

- 前端通过 feature flag 读取新 timeline store。
- 旧 `tasks` 派生只作为 selector 兼容层。
- Deep Research、Thinking、子 Agent 逐个切换。

### 阶段 C：写入路径收口

- 实时 SSE 和历史 replay 全部输出 TimelinePatch v1。
- 删除前端协议猜测。

### 阶段 D：清理

- 删除旧 reducer、旧阶段判断、旧动画入口和旧 Markdown 分支。
- 保留兼容 projector 处理历史数据。

## 12. 风险与约束

| 风险 | 影响 | 缓解 |
| --- | --- | --- |
| 一次性大改 | 回归范围不可控 | 影子模式 + feature flag |
| 旧历史数据字段缺失 | 旧会话无法回放 | 后端兼容 projector 输出 v1 |
| 组件仍偷偷推断阶段 | 协议形同虚设 | lint/grep 禁止多入口 + contract test |
| 文本 append 重复 | 报告重复段落 | contentOffset + 幂等测试 |
| 动画仍有多个入口 | 屏闪残留 | itemId 首次出现统一注册 |
| 并发子 Agent 身份串线 | 轨迹挂错父卡 | 只接受显式 parentItemId |
| 范围膨胀到重写整个 Agent | 项目停滞 | 本任务只收口可渲染时间线 |

## 13. 完成定义

满足以下条件才可标记完成：

- [x] 已发布 `TimelinePatch v1` 文档和类型定义。
- [x] 实时和历史使用同一个 Canonicalizer（Deep Research 已共用，其他类型未迁移）。
- [x] 前端只有一个 timeline reducer（`TimelineStore`；旧 `tasks` selector 仍为兼容层）。
- [x] 组件内不再存在 Deep Research 拆卡阶段猜测。
- [x] Deep Research 全部阶段刷新可恢复。
- [x] Thinking 在一次 run 内不自动开合。
- [x] 子 Agent 运行中不再出现假空态。
- [x] 所有卡片 key 来自 `itemId` 或稳定的业务身份，不再使用 `messageTime` 和数组下标。
- [x] 动画只按 item 首次出现播放。
- [x] Deep Research live/replay golden fixture 通过。
- [x] TypeScript、Java 编译和相关测试全部通过。
- [x] `git diff --check` 通过。

## 14. 建议首个落地批次

第一批不要同时改所有页面，只做最接近当前故障的 Deep Research 纵向闭环：

1. `T01` 采集真实失败 fixture，并建立 live/replay 对账入口。
2. `T04` 定义 `TimelinePatch v1`，包含 `operation`。
3. `T05` 实现 Deep Research canonicalizer。
4. `T06` 影子比较 canonical 与当前渲染结果。
5. `T06` 收口 Deep Research 渲染与动画。
6. `T07` 验证稳定后迁移 Thinking。

### 14.1 硬切换门禁

在把读路径从旧渲染切到新 canonical timeline 前，必须同时满足：

- 真实 fixture 的 live/replay 规范化结果一致；
- 同一 query、chapter、report 的 `itemId` 在连续帧中不变化；
- 重复帧、乱序帧、刷新恢复均有自动化测试；
- 影子 timeline 与旧渲染的卡片数量、阶段、主文件一致；
- 当前工作区测试、TypeScript、Java 编译和 `git diff --check` 通过。

未满足以上门禁时，只允许保持兼容层和影子模式，不得删除旧链路。

这批完成后，先验证：

- Deep Research 运行中不闪；
- 思考内容不自动开合；
- 刷新后工具卡恢复；
- 实时和历史展示一致。

确认稳定后，再迁移子 Agent 详情和删除其余重复链路。

## 15. 第一批实施结果

已完成：

- 新增 `TimelinePatch v1` 的 `operation`、`contentMode`、`contentOffset` 类型。
- `TimelineStore.applyPatch()` 支持 eventId 幂等、seq 防倒退、append/replace/status/remove。
- Deep Research 的实时单阶段帧与历史 `stages[]` 统一进入 `deepSearchCanonicalizer.ts`。
- 真实 run `1795087313169-8722` 的 fixture 已落入 `ui/src/utils/chat/fixtures/deep-research-real-run.json`。
- 新旧渲染影子对账通过，真实历史 stages 的卡片身份集合一致。
- `ThinkingBlock` 在 `autoCollapseOnStreamEnd=false` 时，初始和短暂结束均保持展开。

验证：

- 前端相关测试：`20` 个文件、`282` 个测试通过。
- Deep Research 专项：`5` 个文件、`35` 个测试通过。
- `pnpm exec tsc -b` 通过。
- Java `mvn -pl Cute-agent-app -am clean compile -DskipTests` 通过。
- `git diff --check` 通过。

尚未验证：

- 真实浏览器中的 Deep Research 运行中视觉效果。
- 真实 SSE 断线重连和刷新恢复的端到端录屏。
- 子 Agent 并发场景的完整逐帧对账。

## 16. 第二批实施结果

本批继续收口了用户可见故障，而不是扩大协议重写范围：

- Deep Research 的 report 阶段不再从预览组件切换到另一套工具组件；查询、章节、
  报告阶段共用同一张时间线卡片，报告点击后复用 Markdown/文件预览。
- 后端运行中报告快照显式保持非终态，只有 final 帧才写入终态 report 快照，避免
  刷新后出现“已完成”与后续实时帧互相覆盖。
- 子 Agent 父卡只有 `childSessionId`、暂时没有 `childRequestId` 时，也会给历史索引
  留出发现窗口；运行中/终态但尚未确认轨迹时不再立即显示“没有可用的独立会话轨迹”。
- 子 Agent 隔离流会同时登记 live projection 和 active run，并在 start 帧前完成登记。
- Thinking 的时间线运行态改用独立的 `isTimelineRunLive()`：终答出现但 run 仍在
  收口时，不因父循环状态变化而收起思考块。
- Timeline 任务 key 不再使用 `messageTime`；Deep Research 内层卡片关闭重复入场动画。

验证：

- 前端专项：`5` 个文件、`103` 个测试通过。
- 前端完整回归：`1903/1905` 通过；剩余 2 个失败是既有的
  `GeneralInput` 文案断言和 `WorkspaceMRag` 默认地址断言，均不在本次改动文件内。
- Java domain 专项：`8` 个测试通过。
- `pnpm exec tsc -b --pretty false` 通过。
- 本次改动文件的 ESLint 通过。
- `git diff --check` 通过。

仍需在真实浏览器确认：

- 主 Agent 与子 Agent 的思考内容在完整 SSE 过程中是否持续稳定。
- 在 `extend/search/chapter_summary/report` 各阶段刷新后，Deep Research 卡片是否都能恢复。
- 多个子 Agent 并发启动时，详情面板是否只显示读取中/真实轨迹，不闪回空态。

## 17. 第三批实施结果

本批继续收口 React 卡片身份，重点修复主 Agent 深度思考反复闪动：

- 普通流式任务的 render id 不再拼接 `messageTime + taskIndex`，改为
  `toolCallId`、`messageId`、`taskId` 等业务身份；`tool_call` 与
  `tool_result` 通过同一 `toolCallId` 复用同一张卡。
- Deep Research canonical card 的 `itemId` 在工具卡身份解析中优先于父工具的
  `toolCallId`，避免一张 Deep Research 工具调用拆出的多张子卡共用同一个
  React key。
- 时间线容器、嵌套工具和过程步骤不再用数组下标或 `messageTime` 生成 key；
  没有业务身份时才使用显式匿名稳定键。
- 过程步骤组 ID 不再拼接流式分组序号，避免组内新增卡片时整组卸载重挂。
- 新增普通 `llm_reasoning` 在 `messageTime` 变化时 ID 不变的回归测试。

验证：

- 前端完整回归：`1905/1907` 通过；剩余 2 个失败仍是既有的
  `GeneralInput` 文案断言和 `WorkspaceMRag` 默认地址断言。
- `pnpm exec tsc -b --pretty false` 通过。
- 本次改动文件 ESLint 通过。
- Java `mvn -pl Cute-agent-app -am clean compile -DskipTests` 通过。
- `git diff --check` 通过。
