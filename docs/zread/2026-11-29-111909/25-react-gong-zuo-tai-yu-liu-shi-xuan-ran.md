---
title: React 工作台与流式渲染
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前页面位于文档目录的“交付与前端工作台”分组，标记为 **[You are currently here]**。本页只讨论 `ui/src` 中 React 工作台如何组织对话区与产物工作区，以及后端 SSE 帧如何被前端接收、规范化、投影并渐进渲染；后端事件生成、账本持久化和产物渲染细节分别放到相邻页面讨论。Sources: [index.tsx](ui/src/components/ChatView/index.tsx), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [ChatWorkspaceLayout.tsx](ui/src/components/ChatView/ChatWorkspaceLayout.tsx)

## 工作台心智模型：事实层、投影层、展示层

React 工作台的核心不是“把 SSE 文本直接塞进组件”，而是维护三层状态：**事实层**保存会话中的原始任务、思考、结论与工具事件；**投影层**把事实层转换成时间线、右侧工作区、计划与 HITL 卡片；**展示层**再以虚拟列表、Markdown、工具卡片和文本追赶动画呈现给用户。这样的分层让同一个事件既能更新时间线，也能决定是否打开右侧工作区，而不会让网络层直接绑定 UI 结构。Sources: [agentEventProjection.ts](ui/src/utils/chat/agentEventProjection.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

下面的序列图先建立端到端心智模型：`sendMessage` 负责提交与建立观察流，SSE 帧经过协议解析后进入 `applyStreamEventData`，随后由 `combineData` 和 `handleTaskData` 派生出不同视图。阅读时请把 `sessionStorage` 游标理解为“续流坐标”，而不是业务数据本身。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [querySSE.ts](ui/src/utils/querySSE.ts), [activeRunStorage.ts](ui/src/utils/activeRunStorage.ts)

```mermaid
sequenceDiagram
    participant U as 用户输入
    participant CV as ChatView / useConversationStream
    participant API as submitAgentQuery
    participant SSE as querySSE
    participant P as sseParsers / applyAgentEventToChat
    participant S as React 状态与会话快照
    participant V as 时间线与工作区

    U->>CV: sendMessage(inputInfo)
    CV->>CV: 建立 requestId 与乐观 running chat
    CV->>API: POST 提交请求
    API-->>CV: accepted / concurrent / guidance
    CV->>SSE: GET session/{sessionId}/stream?lastEventSeq
    SSE-->>CV: eventSeq + eventData 帧
    CV->>P: parseAgentAnswer + normalizeEventData
    P->>CV: 规范化事件
    CV->>P: applyStreamEventData
    P->>S: combineData 写入事实层
    CV->>S: handleTaskData 派生 taskList / plan / chat.tasks
    S->>V: 节流刷新时间线与右侧工作区
```

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [sseParsers.ts](ui/src/utils/sseParsers.ts), [agentEventProjection.ts](ui/src/utils/chat/agentEventProjection.ts)

| 层次 | 主要对象 | 职责 | 关键文件 |
|---|---|---|---|
| 传输层 | `querySSE`、`buildAgentSessionStreamUrl` | 建立 SSE、解析 JSON、维护游标、处理断线回调 | `utils/querySSE.ts`、`services/agentRun.ts` |
| 事实层 | `chat.multiAgent`、`eventData`、`conclusion` | 保存原始事件与最终结论 | `utils/chat.ts`、`utils/chat/agentEventProjection.ts` |
| 投影层 | `chat.tasks`、`taskList`、`plan`、`streamingThoughtMap` | 从事实派生时间线与工作区视图 | `utils/chat.ts`、`ChatView/useConversationStream.ts` |
| 展示层 | `Dialogue`、`VirtualizedTurnList`、`ActionView` | 渲染对话、过程卡、文件与桌面预览 | `components/Dialogue`、`components/ChatView` |

Sources: [index.tsx](ui/src/components/ChatView/index.tsx), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [agentRuntimeProjector.ts](ui/src/utils/chat/agentRuntimeProjector.ts)

## 工作台布局：单栏对话到常驻双栏

工作台的可见形态由 `ChatWorkspaceLayout` 决定。没有需要保活的工作区时，它保留轻量的单栏外壳；一旦会话产生可观看的产物，布局切换为 `react-resizable-panels` 的水平 `Group`，左侧是对话列，右侧是工作区面板。这里的关键点是“先保活、再分栏”：右侧 `ActionView` 以隐藏容器方式常驻，避免切换 tab 时重复挂载 iframe 或丢失预览状态。Sources: [ChatWorkspaceLayout.tsx](ui/src/components/ChatView/ChatWorkspaceLayout.tsx)

左侧面板的宽度约束使用 `panelPercent` 显式转换百分比，避免把百分比当作像素；`defaultSize` 使用常量而非拖拽中的实时宽度，否则会与库内部布局状态互相干扰。分隔条视觉上是透明命中区，hover、键盘焦点或拖拽时才显示指示线，这体现了工作台把“可操作性”与“视觉克制”分开处理的设计。Sources: [ChatWorkspaceLayout.tsx](ui/src/components/ChatView/ChatWorkspaceLayout.tsx)

右侧工作区是否自动出现，不是由“有没有 SSE 事件”决定，而由事件产物类型决定。`streamState.ts` 明确排除了 `task_summary`、`result`、`tool_thought`、`llm_reasoning` 等噪声类型，同时把 `file`、`html`、`markdown`、`ppt`、`code`、`browser`、`knowledge`、`data_analysis`、`deep_search`、`desktop_control` 视为可能抢占工作区注意力的类型。Sources: [streamState.ts](ui/src/components/ChatView/streamState.ts)

这个过滤策略解释了两个常见现象：工具调用本身不一定打开右侧面板，只有带产物引用或可预览内容时才打开；AskUser、PlanApproval 等交互停留在底部 Dock，而不是把用户注意力拉到右侧工作区。Sources: [streamState.ts](ui/src/components/ChatView/streamState.ts), [index.tsx](ui/src/components/ChatView/index.tsx)

## 流式请求的生命周期

一次用户发送并不是“打开一个 POST SSE”这么简单。前端先尝试把消息注入仍存活的父 ReAct 循环；如果后端返回 `new_run`、`held` 或注入失败，再根据结果创建新 run 或提示并发冲突。只有确认需要新 run 时，前端才生成 `requestId`、终止同会话旧观察流、保存 active run，并创建乐观的 running chat。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

提交成功后，前端再建立独立的 GET 会话流进行观察。这样做避免了 POST 请求断线后自动重发导致重复创建 Agent：POST 只负责提交，GET 负责以 `lastEventSeq` 续接同一个会话的事件流。Sources: [agentRun.ts](ui/src/services/agentRun.ts), [agentRun.ts](ui/src/services/agentRun.ts), [querySSE.ts](ui/src/utils/querySSE.ts)

| 分支 | 前端行为 | 用户可见结果 | 依据 |
|---|---|---|---|
| 父循环仍可 inject | 调 `agentRunApi.inject`，不开新 SSE | “已作为指导发送”或等待提示 | `useConversationStream.ts#L2818-L2841` |
| 提交被接受 | 创建乐观 chat，打开 GET session stream | 时间线进入 running 态 | `useConversationStream.ts#L2844-L2925` |
| HTTP 409 并发 | 尝试把消息改投为对当前 run 的指导 | 避免重复起 run | `useConversationStream.ts#L3493-L3535` |
| POST 建立前失败 | 撤回乐观壳，写入 guard error | 明确失败提示，不进入 follow | `useConversationStream.ts#L3333-L3348`, `useConversationStream.ts#L3350-L3359` |
| SSE 中途断开 | 释放旧流并通过 follow 续绑同一 `requestId` | 显示“任务仍在后台执行”并追赶 | `useConversationStream.ts#L3383-L3399` |

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

## SSE 客户端：传输层只做协议边界

`querySSE` 是前端所有流式观察的公共适配器。它设置 `text/event-stream`、设备 ID 和 Authorization，支持 401 刷新后重试一次，并在 `onopen` 中校验响应状态与 Content-Type。业务帧被 `JSON.parse` 后交给调用方提供的 `parser`，单帧解析失败只记录错误，不会误判为整条连接断开。Sources: [querySSE.ts](ui/src/utils/querySSE.ts), [querySSE.ts](ui/src/utils/querySSE.ts)

`parseAgentAnswer` 使用 zod 校验顶层信封，同时兼容 timeline envelope 到 legacy envelope 的归一化。它只承诺校验过的字段，未知字段通过 `passthrough` 保留给业务投影层继续收窄，避免网络协议层与富业务模型过度耦合。Sources: [sseParsers.ts](ui/src/utils/sseParsers.ts), [sseParsers.ts](ui/src/utils/sseParsers.ts)

| 通道 | 方法与地址 | 用途 | 失败策略 |
|---|---|---|---|
| 提交 | `POST /web/api/v1/gpt/queryAgentStreamIncr` | 创建或接收 agent run | 409 转指导，503 可重试，其他错误落 guard error |
| 观察 | `GET /api/agent/session/{sessionId}/stream?lastEventSeq=...` | 接收业务与心跳帧 | 不自动重发；由上层按 active run 续绑 |
| 控制流 | `GET buildAgentSessionStreamUrl(...)` | 接收后台结算、run wake、wake failed | 关闭后短延迟重建，收到首帧后才视为有效 |
| 数据聊天 | `parseDataChatEvent` | 解析 `THINK`、`CHART_DATA`、`ERROR`、`READY` | 严格 discriminated union，未声明字段不进入投影 |

Sources: [agentRun.ts](ui/src/services/agentRun.ts), [agentRun.ts](ui/src/services/agentRun.ts), [sseParsers.ts](ui/src/utils/sseParsers.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

## 事件进入 React：规范化、合并、派生、节流

事件进入组件后，`applyStreamEventData` 先识别 workspace file event，文件类事件写入会话级文件列表而不污染时间线；其余事件经 `applyAgentEventToChat` 规范化身份字段与状态，再调用 `combineData` 写入 `chat.multiAgent` 事实层。之后 `handleTaskData` 才派生出左侧时间线所需的 `chat.tasks`、右侧 `taskList` 与 `plan`。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [agentEventProjection.ts](ui/src/utils/chat/agentEventProjection.ts)

下面的模块关系图强调“事实不可频繁重写，视图可以节流派生”。SSE 高频帧先落到 `currentChat`，再通过 `requestAnimationFrame` 与毫秒级间隔分别刷新会话快照、任务视图、工作区任务和思考文本。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

```mermaid
flowchart LR
    Frame[AgentAnswerEnvelope] --> Parse[parseAgentAnswer]
    Parse --> Norm[normalizeEventData]
    Norm --> Apply[applyStreamEventData]
    Apply --> Fact[combineData → chat.multiAgent]
    Apply --> Files[readWorkspaceFileEvent]
    Fact --> Derive[handleTaskData]
    Derive --> Timeline[chat.tasks / plan]
    Derive --> Action[taskList / showAction]
    Timeline --> RAF[rAF + flush interval]
    Action --> RAF
    RAF --> React[setState / commitConversation]
```

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [agentEventProjection.ts](ui/src/utils/chat/agentEventProjection.ts)

节流参数体现了不同 UI 的敏感度：会话正文快照约 16ms 刷新，`taskList` 约 96ms 刷新，工作区任务约 32ms 刷新，cluster 模式的思考文本约 48ms 刷新。过程型事件如 `tool_call`、`tool_result`、`llm_reasoning`、`ask_user_question` 会强制刷新时间线，避免用户等到工具执行结束才看到过程卡。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts)

## 续绑、断档与账本回放

续流状态保存在 `sessionStorage`：`cute.activeRun` 记录当前 `sessionId`、`requestId`、`lastEventId` 与 `lastEventSeq`，`cute.sessionCursor.*` 记录每个会话的事件水位。存储不可用时代码静默降级，不影响当前对话；这让页面刷新或标签页恢复后仍可从已知坐标重新观察 run。Sources: [activeRunStorage.ts](ui/src/utils/activeRunStorage.ts)

`followActiveRun` 并不盲目从游标续接。若本地壳没有内容，或来自账本快照且仍 running，它会从 0 全量重放，因为带游标续接可能跳过服务端内存投影中已缓冲的历史帧；重放与实时帧通过 `combineData` 的幂等语义合并。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

事件序号是断点恢复的核心。前端丢弃 `eventSeq <= lastEventSeq` 的重复帧；当本 run 的帧序号发生断档时，它不猜测缺失内容，而是触发一次基于账本的 rich replay。`shouldMarkStreamGap` 只判断目标 run 的帧，避免同会话其他 run 或非 durable 帧造成误判。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

| 控制帧 | 前端处理 | 设计意图 |
|---|---|---|
| `heartbeat` | 更新运行提示，但不覆盖 LLM 重试提示 | 保持长任务“仍在工作”的反馈 |
| `follow_idle` | 调 run replay，按账本决定收口或重连 | 服务端进程内已无投影时的权威裁决 |
| `follow_pending` | 保持 loading，按后端 `retryMs` 退避续绑 | 账本仍 RUNNING 但 registry 暂不可用 |
| `background_task_settled` | patch 父任务结算状态 | 后台子任务结果回流到父卡 |
| `run_wake` | 创建 wake chat，按新 `requestId` 续订 | 后台任务触发新一轮 run |
| `run_wake_failed` | 删除对应 wake 占位 chat | 后端确认唤醒失败时避免幽灵卡片 |

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

断线恢复设置了明确边界：每个会话只保留一条活 SSE；重连采用指数退避；连续失败上限为 20 次；超过上限后不再续绑，而是按账本终态收口。页签重新可见或浏览器恢复在线时，前端会立即尝试恢复所有仍需要观察的 run。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

HITL 场景是续绑逻辑的重要例外。`WAITING_INPUT` 或存在未决 AskUser、PlanApproval、DesktopControl 卡片时，run 不应被当作断线任务自动重挂；用户提交后，前端先在本地把卡片标记为已决，再通过 resume 流程建立新的观察流。Sources: [streamState.ts](ui/src/components/ChatView/streamState.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

## 文本、工具入参与过程卡的渐进渲染

流式正文在显示层由 `useStreamingText` 做二次平滑：后端累计文本进入 `targetRef`，前端以约 28ms 的帧间隔小步追赶，每帧最多 24 个字符；积压超过 2000 字符时直接对齐，标签页恢复或重连造成前缀不一致时按公共前缀回退，避免乱序拼接。Sources: [useStreamingText.ts](ui/src/hooks/useStreamingText.ts)

工具入参常常是尚未闭合的 JSON，因此不能等待 `JSON.parse` 成功才显示。`pickJsonStringField` 会先尝试完整解析，失败时扫描未闭合字符串中的字段值，使工具卡片能在 LLM 仍生成参数时给出 live 预览；字段仍不可用时，调用方可用原始前缀兜底。Sources: [jsonStreamField.ts](ui/src/utils/jsonStreamField.ts), [jsonStreamField.ts](ui/src/utils/jsonStreamField.ts)

| 渲染对象 | 渐进策略 | 关键控制 |
|---|---|---|
| 正文 / 思考文本 | 小步追赶，积压过大直接对齐 | 28ms 帧间隔、24 字符上限、2000 字符 snap |
| cluster 思考 | `streamingThoughtMap` 单独节流 | 48ms throttle，`plan_thought` 并行更新 |
| 工具入参 | 完整 JSON 优先，未闭合则字段扫描 | `pickJsonStringField` / `pickJsonStringFieldAny` |
| 时间线过程卡 | 过程事件强制刷新 | `shouldForceTimelineFlush` |
| 右侧工作区 | 只跟踪可预览产物 | `shouldRefreshWorkspaceTask` 与 attention 类型集合 |

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts), [jsonStreamField.ts](ui/src/utils/jsonStreamField.ts), [useStreamingText.ts](ui/src/hooks/useStreamingText.ts)

左侧长会话通过 turn 分组和虚拟列表承接渲染压力。`ChatView` 组合 `Dialogue`、`DataDialogue`、`GeneralInput`、`ActionView`、`VirtualizedTurnList` 以及底部 HITL Dock，把“时间线过程”“输入区”“产物工作区”拆成独立组件，再由流式状态统一驱动。Sources: [index.tsx](ui/src/components/ChatView/index.tsx), [index.tsx](ui/src/components/ChatView/index.tsx)

## 交互约束与排障理解

理解以下不变量，比逐行记忆组件更容易定位问题：一个会话同一时间只观察一条 SSE；新 run 会中止旧观察流；组件卸载时中止所有 live stream；主动切会话释放的 controller 会进入 released 集合，避免 close 回调误判为断线并重连。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

| 现象 | 优先检查 | 代码中的防护 |
|---|---|---|
| 页面一直转圈 | follow 是否收到 `follow_idle`，是否走到重连上限 | `applyFollowIdleReplay`、`FOLLOW_RECONNECT_ATTEMPT_CAP` |
| 正文突然截断 | 本 run 是否发生 eventSeq 断档 | `shouldMarkStreamGap` 触发账本重同步 |
| 断线后重复创建任务 | POST 是否被自动重发 | POST 不 retry，恢复走 GET follow |
| 右侧工作区空白 | 事件是否属于 attention 类型且有产物 | `shouldRefreshWorkspaceTask`、`hasWorkspaceArtifacts` |
| 等待用户回答时又自动续绑 | 是否误把 `WAITING_INPUT` 当作 running | `isChatItemFollowable` 排除等待态 |
| 工具卡片一直空白 | 工具参数是否为未闭合 JSON | `pickJsonStringField` 的部分扫描 |

Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts), [jsonStreamField.ts](ui/src/utils/jsonStreamField.ts)

终态处理也体现了前端的保守策略：普通完成会收口为 `SUCCESS`，但 HITL 让步后的 `finished` 必须进入 `WAITING_INPUT`；guard error 会写入失败结论；没有证据表明失败时，账本回放不会随意把 run 标成 `FAILED`，而是停掉转圈并保留断连提示。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts)

## 下一步阅读

如果你要继续追踪事件从哪里产生、SSE 帧如何在后端组织，请阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)。如果要理解本页反复提到的账本回放、rich replay 与 `eventSeq` 水位，请阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)。如果关注等待用户、注入指导与续跑，请阅读 [Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md)。如果要看右侧画布、3D 与 OpenUI 的渲染层，请阅读 [GenUI 画布与 3D 展示](./26-genui-hua-bu-yu-3d-zhan-shi.md)；如果要看文件预览与历史回放前端，请阅读 [文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md)。Sources: [useConversationStream.ts](ui/src/components/ChatView/useConversationStream.ts), [streamState.ts](ui/src/components/ChatView/streamState.ts)