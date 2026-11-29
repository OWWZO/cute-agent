---
title: 文件预览与历史回放前端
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
当前位置：**文件预览与历史回放前端** [You are currently here]。本页只讨论前端如何把会话产物变成可交互的文件预览，以及如何把历史 run 的 canonical timeline 重建成可展开、可继续操作的回放视图；LLM 调用、后端账本写入和数据库迁移只在必要接口处点到为止。实现上，这两条链路分别落在 `ui/src/components/ActionView` / `ui/src/components/ActionPanel` 与 `ui/src/components/Dialogue` / `ui/src/hooks` 中。Sources: [FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)

## 架构假设与验证路径

本文从三条架构假设出发：**第一，文件预览不是单一 renderer，而是“工作区 tab 选型 → 文件清单 → 类型分派 → 专属渲染器/兜底渲染器”的分层管线**；**第二，组件名 `FilePreview.tsx` 实际承载的是任务预览与多产物翻页，不是文件内容渲染的唯一入口**；**第三，历史回放不是独立页面，而是把 run replay/timeline stream 投影回 `ChatItem`，再由通用 `Dialogue` 组件渲染过程区与结论**。这三条假设都能在代码中找到明确落点：`ActionView` 暴露 `setFilePreview` 并直接调用 `openFileInTab`，`FilePreviewSwitch` 注释声明自己是唯一分派点，`useSessionTimeline` 则把历史与实时 timeline 统一成 run source。Sources: [ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)

阅读下面的关系图前，先记住两个边界：左侧是**文件预览边界**，从 tab 选择进入文件 URL 与类型解析；右侧是**历史回放边界**，从 session/run 接口进入 canonical timeline，再投影成对话卡片。两者最终在“产物文件重新进入工作区”处汇合，但数据模型并不相同：前者围绕 `CHAT.TFile`，后者围绕 `AgentTimelineItem` 与 `ConversationReplayFrame`。Sources: [workspaceFiles.ts](ui/src/components/ActionView/workspaceFiles.ts)；[types/timeline.ts](ui/src/types/timeline.ts)

```mermaid
flowchart LR
    A[ChatView / 用户操作] --> B[ActionView 工作区 tab]
    B --> C[FileList / WorkspaceHomePanel]
    C --> D[resolveFilePreviewKind]
    D --> E[FilePreviewSwitch]
    E --> F[PDF / HTML / PPTX / Office / 表格 / 图片 / 媒体 / 3D]
    E --> G[FileRenderer 文本与下载兜底]

    A --> H[ReplayDisclosure]
    H --> I[useSessionTimeline]
    I --> J[session detail + run replay]
    I --> K[useRunTimeline live stream]
    J --> L[TimelineStore + mergeRunTimelineSource]
    K --> L
    L --> M[timelineProjection]
    M --> N[ChatItem]
    N --> O[Dialogue Timeline]
    N --> B
```

Sources: [ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[timelineProjection.ts](ui/src/utils/chat/timelineProjection.ts)

## 关键模块地图

从目录结构看，前端把“文件预览”和“历史回放”拆成可测试的纯模型与 React 外壳：文件侧的模型集中在 `workspaceFiles.ts`、`filePreviewModel.ts`、`lib/filePreview/kinds.ts`，回放侧的模型集中在 `types/timeline.ts`、`utils/timeline/timelineStore.ts`、`utils/chat/sessionTimelineChat.ts` 与多个 hooks。组件层只负责把状态变成 UI，尽量不把选择规则写死在 JSX 里。Sources: [filePreviewModel.ts](ui/src/components/ActionView/filePreviewModel.ts)；[kinds.ts](ui/src/lib/filePreview/kinds.ts)；[timelineStore.ts](ui/src/utils/timeline/timelineStore.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)

```text
ui/src
├── components/ActionView
│   ├── ActionView.tsx              # 工作区 tab 外壳与文件预览头
│   ├── FileList.tsx                # 文件清单、筛选、预览外壳
│   ├── FilePreview.tsx             # 任务预览与多产物翻页
│   ├── WorkspaceFileTree.tsx       # 目录树
│   └── filePreviewModel.ts         # 预览任务筛选/选择/标题
├── components/ActionPanel
│   ├── FilePreviewSwitch.tsx       # 文件类型 → renderer 唯一分派点
│   ├── FileRenderer.tsx            # 文本/二进制兜底
│   ├── PdfRenderer.tsx / WordRenderer.tsx / TableRenderer.tsx ...
│   └── panelResolver.ts            # 消息类型 → PanelView
├── components/Dialogue
│   ├── ReplayDisclosure.tsx        # 回放入口与状态折叠
│   ├── SessionTimelinePreview.tsx  # 会话轨迹 tab
│   ├── Timeline.tsx                # 过程时间线渲染
│   └── tools/                      # 工具卡、diff、文件 chip
├── hooks
│   ├── useRunTimeline.ts           # 单个 run 的 SSE timeline
│   ├── useSessionTimeline.ts       # session/run 回放聚合
│   └── useSessionTimelineView.ts   # rounds → turns 视图
└── utils
    ├── fileUrl.ts                  # 文件 URL 归一化
    ├── workspacePreview.ts         # 最新轮产物选择
    ├── timeline/timelineStore.ts   # canonical timeline 合并
    └── chat/timelineProjection.ts  # timeline → ChatItem
```

Sources: [FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)；[useSessionTimelineView.ts](ui/src/hooks/useSessionTimelineView.ts)；[workspacePreview.ts](ui/src/utils/workspacePreview.ts)

## 文件预览：从 tab 到渲染器

`ActionView` 是文件预览的外壳，而不是渲染器本身。它通过 `useImperativeHandle` 暴露 `setFilePreview(file)`，调用后只是把文件打开或激活为工作区 tab；真正的内容区完全由 `selectedTab` 决定。当前 tab 若是文件 tab，`ActionView` 会计算 `previewUrl`、`downloadUrl`、文件 kind、是否可进入源码模式，然后把 `FileList` 以 `embedded` 模式挂到内容区，并传入 `activeFile` 与 `forceSource`。Sources: [ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)

`FileList` 在没有选中文件时展示搜索、类型筛选和目录树；选中文件后统一调用 `FilePreviewSwitch`。值得注意的是，类型分组、图标、是否沉浸式和外壳样式都在 `FileList` 里决定，但“扩展名对应哪个 renderer”不再由它判断，而是交给唯一分派点。这消除了历史上文件列表与 ActionPanel 判定漂移的问题。Sources: [FileList.tsx](ui/src/components/ActionView/FileList.tsx)；[FileList.tsx](ui/src/components/ActionView/FileList.tsx)；[FileList.tsx](ui/src/components/ActionView/FileList.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

`components/ActionView/FilePreview.tsx` 这个名字容易造成误解：它管理的是**任务预览 tab**，即在一组可预览任务之间上一页/下一页切换。它先用 `filterPreviewTaskList` 排除纯文件列表任务、摘要和最终结果，再用 `resolvePreviewTaskSelection` 决定当前任务；若产物被标记为 `missing`，显示“引用内容不可读取”，否则渲染 `ActionPanel`。它的底部导航时间戳来自 `messageTime`，用于把多个产物任务按时间顺序回放式浏览。Sources: [FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[filePreviewModel.ts](ui/src/components/ActionView/filePreviewModel.ts)

| 入口 | 主要职责 | 输出 |
|---|---|---|
| `ActionView.setFilePreview` | 把 `CHAT.TFile` 打开成工作区 tab | tab 状态与预览头 |
| `FileList` | 文件搜索、类型筛选、目录树、选中态 | `FilePreviewSwitch` 入参 |
| `FilePreview.tsx` | 任务预览与多产物翻页 | `ActionPanel` |
| `FilePreviewSwitch` | 文件类型到 renderer 的唯一分派 | 具体预览组件 |
| `FileRenderer` | 文本高亮、二进制/大文件兜底 | `SourceCodeView` 或错误态 |

Sources: [ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[FileList.tsx](ui/src/components/ActionView/FileList.tsx)；[FilePreview.tsx](ui/src/components/ActionView/FilePreview.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

### 文件预览时序

下面时序图描述一次典型的文件点击：用户点击工作区文件树，`ActionView` 更新选中 tab，`FileList` 找到文件项，`resolveFilePreviewKind` 得到 kind，最后由 `FilePreviewSwitch` 决定交给哪个 renderer。源码模式是一个前置短路，会绕过图形化预览直接走 `FileRenderer`。Sources: [WorkspaceFileTree.tsx](ui/src/components/ActionView/WorkspaceFileTree.tsx)；[ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

```mermaid
sequenceDiagram
    participant U as 用户
    participant AV as ActionView
    participant FL as FileList
    participant K as resolveFilePreviewKind
    participant SW as FilePreviewSwitch
    participant R as Renderer

    U->>AV: 点击文件 tab / setFilePreview
    AV->>AV: selectedTab = 文件项
    AV->>FL: activeFile + forceSource
    FL->>K: name / mimeType / url
    K-->>FL: FilePreviewKind
    FL->>SW: fileUrl + fileName + downloadUrl
    alt forceSource
        SW->>R: FileRenderer 源码高亮
    else 专属 kind
        SW->>R: PDF/HTML/PPTX/表格/图片/媒体/3D
    else 文本或未知
        SW->>R: FileRenderer 文本兜底
    end
```

Sources: [FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)；[FileRenderer.tsx](ui/src/components/ActionPanel/FileRenderer.tsx)；[kinds.ts](ui/src/lib/filePreview/kinds.ts)

## 文件类型分派与兜底策略

`resolveFilePreviewKind` 是全项目的类型真相，判定顺序为**扩展名 → MIME → 文本兜底**。扩展名优先是因为后端可能把 `.md` 标记为 `application/octet-stream`；扩展名未知时才使用 MIME 表；两者都不可用时返回 `unknown`。此外，代码扩展名由 `isKnownCodeExtension` 识别，压缩包、可执行文件、字体、数据库文件等明确归入 `binary`，避免把未知二进制整块读成字符串。Sources: [kinds.ts](ui/src/lib/filePreview/kinds.ts)；[kinds.ts](ui/src/lib/filePreview/kinds.ts)；[kinds.ts](ui/src/lib/filePreview/kinds.ts)

| Kind | 典型扩展名 | 渲染路径 |
|---|---|---|
| `markdown` | `md` / `mdx` | `MarkdownFileRenderer` |
| `svg` | `svg` | `SvgFileRenderer`，支持图形/源码双模式 |
| `image` | `png` / `jpg` / `webp` | `ImageRenderer` |
| `video` / `audio` | `mp4` / `mp3` / `wav` | `MediaFileRenderer` |
| `html` | `html` / `htm` | `HTMLRenderer` |
| `pdf` | `pdf` | `PdfRenderer` |
| `docx` / `doc` | `docx` / `doc` | `WordRenderer`，老式 `.doc` 走 legacy 分支 |
| `xlsx` / `csv` | `xlsx` / `xls` / `csv` / `tsv` | `TableRenderer` |
| `pptx` | `ppt` / `pptx` / `pps` | `PptxRenderer` |
| `model3d` | `glb` / `gltf` | `GenUiModel3D` |
| `code` / `text` / `diff` | 代码扩展名或未知文本 | `FileRenderer` → `SourceCodeView` |
| `binary` / `unknown` | 压缩包、可执行文件、未知资源 | 下载引导或文本兜底 |

Sources: [kinds.ts](ui/src/lib/filePreview/kinds.ts)；[kinds.ts](ui/src/lib/filePreview/kinds.ts)；[FilePreviewSwitch.tsx](ui/src/components/ActionPanel/FilePreviewSwitch.tsx)

`FileRenderer` 负责的不是“所有文件”，而是文本与二进制兜底。它只在 `forceSource`、`unknown` 或 `isTextBackedKind(kind)` 时拉取文本；请求前检查 `missingReason` 和空 URL，响应后检查 content-type 是否为二进制、声明大小与实际编码大小是否超过 2 MB，并在卸载时 abort 未完成的请求。超过限制或网络失败会转成统一的“内容不可读取 / 引用资源不存在或已失效”错误态。Sources: [FileRenderer.tsx](ui/src/components/ActionPanel/FileRenderer.tsx)；[FileRenderer.tsx](ui/src/components/ActionPanel/FileRenderer.tsx)；[FileRenderer.tsx](ui/src/components/ActionPanel/FileRenderer.tsx)

文件 URL 在进入渲染器前会经过 `utils/fileUrl.ts` 归一化。历史产物里可能保留本地开发端口、旧工具域名或 `/tool` 路径，前端会把这些地址迁移到当前页面同源的 tool base；`toFilePreviewUrl` 还会把 `/download/` 路径改写为 `/preview/`，确保“在新窗口打开”不会触发直接下载。Sources: [fileUrl.ts](ui/src/utils/fileUrl.ts)；[fileUrl.ts](ui/src/utils/fileUrl.ts)；[fileUrl.ts](ui/src/utils/fileUrl.ts)

## 历史回放：统一时间线契约

历史回放的前端契约以 `AgentTimelineItem` 为中心。实时 SSE 与历史 replay 共用 `itemId` 作为 React 身份、`eventId` 做幂等去重、`seq` 阻止旧帧覆盖新帧；`TimelinePatch` 明确声明 `upsert`、`append`、`replace`、`status`、`remove`，前端不再根据文本前后缀猜测追加还是覆盖。Sources: [types/timeline.ts](ui/src/types/timeline.ts)；[types/timeline.ts](ui/src/types/timeline.ts)；[types/timeline.ts](ui/src/types/timeline.ts)

`TimelineStore` 是 canonical 合并层。它用 `items` map 保存当前项，用 `itemIdByEventId` 记录事件幂等关系，用 `latestSeqByItemId` 记录每个 item 的最新序号；重复 eventId、非法终态回退、旧 seq 覆盖都会被拒绝并记录诊断。`values()` 按时间线顺序返回排序后的 item，因此上层 hook 不需要自己处理乱序帧。Sources: [timelineStore.ts](ui/src/utils/timeline/timelineStore.ts)；[timelineStore.ts](ui/src/utils/timeline/timelineStore.ts)；[timelineStore.ts](ui/src/utils/timeline/timelineStore.ts)

```mermaid
classDiagram
    class ConversationHistoryApi {
        +getSessionDetail()
        +getRunReplay()
    }
    class UseSessionTimeline {
        +runs
        +history
        +loadRun()
        +reload()
        +observeRun()
    }
    class UseRunTimeline {
        +items
        +status
        +loading
        +reconnectExhausted
    }
    class TimelineStore {
        -items: Map
        -itemIdByEventId: Map
        -latestSeqByItemId: Map
        +upsertMany()
        +values()
    }
    class TimelineProjection {
        +applyTimelineSourcesToChat()
    }
    class Dialogue {
        +ReplayDisclosure
        +Timeline
    }

    ConversationHistoryApi --> UseSessionTimeline
    UseSessionTimeline --> UseRunTimeline
    UseRunTimeline --> TimelineStore
    UseSessionTimeline --> TimelineProjection
    TimelineProjection --> Dialogue
```

Sources: [agentConversation.ts](ui/src/services/agentConversation.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[timelineProjection.ts](ui/src/utils/chat/timelineProjection.ts)

## 回放数据获取与合并

`useSessionTimeline` 是会话级入口。首屏通过 `conversationHistoryApi.getSessionDetail` 读取 run 列表，再按 `requestId` 并行补拉 `getRunReplay`；单个 run 失败时保留 summary 壳，允许用户从 `ReplayDisclosure` 重试。历史 run 的 `timelineItems` 优先，只有旧 run 没有 canonical items 时才使用 `replayFrames`。Sources: [useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[agentConversation.ts](ui/src/services/agentConversation.ts)

当前 run 则交给 `useRunTimeline` 订阅 `/api/agent/runs/{requestId}/timeline/stream`。它把带 `itemId` 的 canonical envelope 转成 `AgentTimelineItem`，把无 `itemId` 的 run 终态帧视为控制帧，并识别 `WAITING_INPUT` 空闲帧；断线后按指数退避重连，超过 20 次进入 `reconnectExhausted`。Sources: [agentRun.ts](ui/src/services/agentRun.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)

历史与实时源通过 `mergeRunTimelineSource` 合并：items 交给 `mergeTimelineItems`，状态通过 `pickRunStatus` 取更“终态”的一方，避免历史响应晚到把 `SUCCESS` 改回 `RUNNING`；`replayFrames` 只在没有 canonical items 时保留。这个设计让同一套 `Dialogue` 组件既能显示历史 run，也能显示正在流动的 run。Sources: [useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)

| 信号 | 含义 | 前端行为 |
|---|---|---|
| `replayAvailable === false` | 后端明确无可回放数据 | `ReplayDisclosure` 不渲染 |
| `replayLoaded === true` | 回放数据已补齐 | 点击只折叠/展开，不再请求 |
| `replayAvailable !== false && !replayLoaded` | 可补但未补 | 首次展开触发 `loadRun(requestId)` |
| `timelineItems.length > 0` | 新 canonical 时间线存在 | 优先投影，不再用 `replayFrames` |
| `status` 为终态 | run 已成功/失败/停止/超时 | 停止 live 订阅或保留终态 |
| `WAITING_INPUT` | 等待人工输入 | 停止重连，显示需要用户帮助 |

Sources: [ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)

## 回放入口与展开交互

`ReplayDisclosure` 是用户可见的回放入口。它没有状态图标，只用文字表达“已工作 X / 执行失败 / 已停止 / 已超时 / 等待回答”，右侧箭头承担展开语义。更重要的是它通过 `shouldHydrateRunReplay` 保证同一个 `requestId` 只在需要时补一次回放；`createReplayRequestGate` 还会锁住同步双击，避免重复请求。Sources: [ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)

在 `Dialogue` 中，`ReplayDisclosure` 出现在用户消息与 AI 回复之间；运行中由 `TurnWorkStatus` 显示“已工作”，结束后才切换为回放入口。若回放尚未加载，组件仍然传入 `onToggle`，让一次点击同时表达“加载回放并展开”的意图；加载完成后 `openAfterHydrate` 再真正打开过程区。Sources: [Dialogue/index.tsx](ui/src/components/Dialogue/index.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)

会话轨迹 tab 由 `SessionTimelinePreview` 提供。它调用 `useSessionTimelineView` 把 `sessionId → history/live → rounds → turns` 转换成可渲染的轮次，并用 `Dialogue` 逐轮展示；提交新消息后通过 `reload` 与 `observeRun` 进入下一轮实时观察，滚动位置则按 tab scope 缓存与恢复。Sources: [useSessionTimelineView.ts](ui/src/hooks/useSessionTimelineView.ts)；[useSessionTimelineView.ts](ui/src/hooks/useSessionTimelineView.ts)；[SessionTimelinePreview.tsx](ui/src/components/Dialogue/SessionTimelinePreview.tsx)；[SessionTimelinePreview.tsx](ui/src/components/Dialogue/SessionTimelinePreview.tsx)

## 回放如何重建过程与产物

投影层负责把时间线变成现有 UI 能理解的结构。`applyTimelineSourcesToChat` 优先把 canonical items 转成 replay frames，只有没有 items 时才用旧 `replayFrames`；每个 frame 经 `applyTimelineFrameToChat` 写入 chat 的 process/tasks/结论，独立子会话还会剥离不属于自己的父链标签。Sources: [timelineProjection.ts](ui/src/utils/chat/timelineProjection.ts)；[timelineProjection.ts](ui/src/utils/chat/timelineProjection.ts)

`buildSessionTimelineChat` 则为每个 run 创建一个 `ChatItem` 壳，填入 query、status、duration、contextUsage 等 summary 元数据，再把 source timeline 投影进去；`buildConversationTaskData` 最终派生出 `tasks`、`timeline`、`multiAgent` 和 conclusion。这样历史回放不需要另写一套卡片渲染，所有工具卡、思考块、diff 预览、文件 chip 都沿用实时对话的组件。Sources: [sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)

文件预览与回放的汇合点也在这一层：结论中的 artifactKeys、时间线中的文件事件、会话文件接口都会重新进入工作区文件清单；`selectLatestTurnPreviewFile` 则按 requestId 与 artifactRole 选择最新一轮的非输入产物作为默认展示文件。换句话说，历史回放负责把“当时发生了什么”还原成聊天数据，文件预览负责把“当时产出了什么”展示成可交互内容。Sources: [sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)；[workspacePreview.ts](ui/src/utils/workspacePreview.ts)；[FileList.tsx](ui/src/components/ActionView/FileList.tsx)

## 排查表

| 现象 | 优先检查 | 对应代码 |
|---|---|---|
| 文件预览空白或报“内容不可读取” | `fileUrl`、`missingReason`、content-type、2 MB 限制 | `FileRenderer` fetch 与大小检查 |
| 新窗口打开变成下载 | URL 是否含 `/download/`，`toFilePreviewUrl` 是否改写为 `/preview/` | `utils/fileUrl.ts` |
| 同类文件展示成源码 | `forceSource` 是否由源码模式触发，kind 是否被识别 | `ActionView` + `FilePreviewSwitch` |
| 历史过程区没有出现 | `requestId`、`replayAvailable`、`chat.loading` 是否阻断 `ReplayDisclosure` | `Dialogue/index.tsx` + `ReplayDisclosure` |
| 回放点击不请求 | `replayLoaded`、`attemptedRunsRef`、request gate 是否已锁定 | `ReplayDisclosure` + `useSessionTimeline` |
| 回放中有旧帧覆盖新内容 | `eventId`、`itemId`、`seq` 与 `TimelineStore` 诊断 | `utils/timeline/timelineStore.ts` |
| live 回放一直 loading | run 终态控制帧、`WAITING_INPUT`、重连上限 | `useRunTimeline` |

Sources: [FileRenderer.tsx](ui/src/components/ActionPanel/FileRenderer.tsx)；[fileUrl.ts](ui/src/utils/fileUrl.ts)；[ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[ReplayDisclosure.tsx](ui/src/components/Dialogue/ReplayDisclosure.tsx)；[useSessionTimeline.ts](ui/src/hooks/useSessionTimeline.ts)；[timelineStore.ts](ui/src/utils/timeline/timelineStore.ts)；[useRunTimeline.ts](ui/src/hooks/useRunTimeline.ts)

## 下一步阅读

若要继续沿前端方向深入，建议先读 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)，理解 `ChatView` 如何把工作区 tab、任务预览和会话流组合起来；若要追到数据契约来源，再读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)。关注产物生成与交付边界时，继续读 [文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)；需要确认 timeline、artifact、run 的持久化字段时，再读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)。Sources: [ActionView.tsx](ui/src/components/ActionView/ActionView.tsx)；[timelineProjection.ts](ui/src/utils/chat/timelineProjection.ts)；[sessionTimelineChat.ts](ui/src/utils/chat/sessionTimelineChat.ts)