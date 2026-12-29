---
title: 前端统一文件预览类型与面板分派契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: frontend file preview kind + action panel dispatch
source_zread:
supersedes:
superseded_by:
---

# 前端统一文件预览类型与面板分派契约

## 它解决什么问题

历史上“这个文件该用哪个 renderer”分散在 `useMsgTypes`、`panelResolver`、`FileRenderer`、`FileList.renderContent` 和 `taskArtifacts` 五处，各自维护扩展名表，出现过 `.xlsm` 漏判。现在类型判定收敛到 `FilePreviewKind`，面板选择收敛到 `resolvePanelView`。

## 适用范围

- 文件卡、DeepSearch 报告、桌面预览、工具预览面板。
- 扩展名 / MIME 到预览类型的映射。
- 大文件、源码高亮、patch 渲染的有界降级。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `ui/src/lib/filePreview/kinds.ts`
  - `ui/src/components/ActionPanel/panelResolver.ts`
  - `ui/src/components/ActionPanel/useMsgTypes.ts`
  - `ui/src/components/ActionPanel/FileRenderer.tsx`
  - `ui/src/components/ActionPanel/MarkdownFileRenderer.tsx`
  - `ui/src/components/ActionPanel/tableFileSize.ts`
  - `ui/src/components/ActionPanel/SourceCodeView.tsx`
  - `ui/src/components/ActionPanel/DataQueryPanel.tsx`
  - `ui/src/components/ActionPanel/dataQueryModel.ts`
  - `ui/src/components/ActionView/workspaceFiles.ts`
  - `ui/src/components/ActionView/FilePreview.tsx`
  - `ui/src/components/ActionView/fileTabFreshness.ts`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts`
  - `ui/src/components/ActionView/WorkspaceFileTree.tsx`
  - `ui/src/services/agentWorkspace.ts`
  - `ui/src/conversation/data/workspaceFileWatch.ts`
  - `ui/src/pages/Home/useSessionWorkspaceFiles.ts`
  - `ui/src/components/Dialogue/tools/toolPreviewSource.ts`
  - `ui/src/components/ChatView/index.tsx`（文件 chip 打开入口）
  - `ui/src/pages/Home/index.tsx`（会话快照与目录浏览器接线）
  - `ui/src/components/ActionView/useWorkspaceFileTreeWatchers.ts`
  - `ui/src/components/ActionView/useWorkspaceFilePreviewWatch.ts`
- 保护测试：
  - `ui/src/components/ActionPanel/fileContentRender.test.ts`
  - `ui/src/components/ActionPanel/tableFileSize.test.ts`
  - `ui/src/components/ActionPanel/dataQueryModel.test.ts`
  - `ui/src/components/ChatView/workspaceTabSentinel.test.ts`
  - `ui/src/components/ActionView/workspaceFiles.test.ts`
  - `ui/src/components/ActionView/FilePreview.test.ts`
  - `ui/src/utils/taskArtifacts.preview.test.ts`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.test.tsx`
  - `ui/src/components/ActionView/WorkspaceFileTree.test.tsx`
  - `ui/src/components/ChatView/AgentPreviewTab.test.tsx`
  - `ui/src/components/ActionView/fileTabFreshness.test.ts`
  - `ui/src/services/agentWorkspace.test.ts`
  - `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx`
  - `ui/src/components/Dialogue/tools/toolPreviewSource.test.ts`
  - `ui/src/conversation/data/workspaceFileWatch.test.ts`
  - `ui/src/components/ActionView/useWorkspaceFilePreviewWatch.test.tsx`

## 工作区文件实时同步与首开兜底

左侧文件列表、工具卡文件 chip 和右侧文件 tab 必须指向同一份 workspace 文件事实，
不能各自靠“本次会话的转发事件”猜。文件树和预览的实时性以文件系统 watcher 为唯一
失效源，不再消费 `workspace_file` / `workspace.changed`。

- 目录浏览器打开后，为工作区根目录和每个已展开目录调用
  `POST /api/agent/workspace/watch`；目录折叠或组件卸载时调用
  `DELETE /api/agent/workspace/watch/{watchId}`。切换会话会先释放旧会话的全部监听。
- 后端 watcher 变化通过 canonical `/rows/stream` 的 `workspace.watch` notice 送达，
  不新增 SSE 连接，也不进入时间线。`workspaceFileWatch.readWorkspaceWatchNotice`
  负责解析和路径归一化。
- notice 里的 `changeKind` 取 `CREATED / MODIFIED / DELETED / RENAMED / INVALIDATED /
  RESYNC`，并带 `provider`、`sequence`、`occurredAt`。`RESYNC` 表示需要整目录重拉；
  目录级失效可以不带 `changedPath`，前端不能把缺失 `changedPath` 当成“无关变化”。
- 后端注册表按 `providerId + rootSessionId + 目录 + recursive` 去重；多个标签页或
  多个子会话看同一目录只占一份物理监听，前端行为不变。
- 目录刷新按 300ms 防抖、并发 2 执行；一次涉及目录超过 50 个时回退为刷新根目录和
  当前已展开目录，避免一次大批量写入产生请求风暴。`invalidated=true` 表示目录被删除，
  前端裁剪该子树并重读父目录；watcher 刷新失败同样裁剪失效子树，手动刷新失败保留旧树。
- 预览只监听文件所在目录（`recursive=false`），120ms 防抖后触发 `refreshActiveFile`。
  重载先 `stat` 对账，版本变化或 watcher 判定失效时读取最新内容；文件不存在时进入
  缺失态，并保留关闭/返回入口，不能继续展示旧内容。
- 预览重载会给渲染 URL 追加一次性 `rev=<reloadGeneration>`。服务端对带 `rev` 的
  请求强制 `private, no-cache` 且不返回 304；`rev` 只影响本次渲染，不写回 catalog，
  tab 身份始终是 `relativePath`。
- 会话快照只通过 `emitSessionSnapshot` 通知订阅方；前端不再伪造 `workspace.changed`。
  `useSessionWorkspaceFiles` 只在调用方显式加载过完整清单缓存时才刷新，
  常驻控制流重连不会擅自触发整树扫描。
- 结论卡里的 `$$$` 文件段需要会话文件清单才能匹配成卡；首屏摘要不含工具行，
  `useSessionFileTasks` 在清单尚未加载且路径匹配不全时，会显式调用一次
  `ensureCurrentSessionWorkspaceFiles` 按需补拉，不依赖用户展开执行轨迹。
- 右侧工作区目录按层加载：根层与每个展开的文件夹分别调用
  `GET /api/agent/workspace/files/tree?path=...&maxDepth=1&includeDirectories=true`；
  默认 `includeDirectories=false` 保持旧文件清单兼容。具体契约见
  `docs/architecture/workspace-and-artifacts.md`。
- 文件 chip 打开时，`resolveWorkspaceFileByPathWithStat` 先查当前内存清单；未命中按
  精确路径调用 `files/stat`，不再为了一个路径刷新整棵树。默认只等一次；文件 chip
  入口使用 3 次、每次 180ms 的有界等待，避免“刚写完、列表还没刷新”被误报成
  “文件不存在”。
- `write` 工具的正文就在入参里。点文件名 chip 时即使产物 URL 还没登记，
  `buildToolPreviewSource` 也会把写入正文作为 `fallbackContent` 交给文件 source，
  所以刚写完的文件可以立即打开；索引追上后再走完整文件 URL。
- `ToolPreviewPanel` 在 `file` source 没有 `fileUrl` 时不发请求，直接渲染
  `fallbackContent` 或降级提示，避免先闪一个必然失败的 spinner。
- 文件列表的权威来源是根 workspace 磁盘目录：`WorkspaceService` 沿
  `parent_session_id` / `root_session_id` 上溯到根，因此所有子会话与嵌套子
  Agent 共享同一棵树，不需要新增表或 SQL。
- 文件身份是 homePath（Home 相对逻辑 POSIX 路径，如
  `workspace/reports/a.md`）：`CHAT.TFile.homePath` 与 `relativePath`
  同义，工具 `display.path`、产物 `relativePath`、面板清单同一基准，
  只做精确匹配，不做后缀匹配 / 剥 `workspace/` 猜目录。工具卡里的
  artifact URL 只是历史快照，不能覆盖 workspace catalog 的当前 URL。
  展示链（王 2026-12-29 定）：登记 homePath 精确命中清单 URL 优先；
  未登记的 Home 相对路径由前端截取补预览前缀
  （`ui/src/utils/homePreviewUrl.ts` 唯一定义处）直接请求，
  404 降级普通链接；裸文件名不拼 `preview/{session}/{name}`。
  GenUI 仍走 stat。1601 旧址改写保留，阶段3/5 删。
- 文件面板头部有 cwd 面包屑：点击祖先段 `PATCH /api/agent/workspace/cwd`
  切换，目录行双击进入并设为工作目录，当前 cwd 目录带 `cwd` 标记。
- `CHAT.TFile` 保存 `version` / `modifiedAt`；workspace 内容 URL 带 `v`。
  版本未变时 Content 请求命中浏览器缓存或返回 304；版本变化时 URL 变化，
  PDF / PPTX / Word / 图片 / iframe 都会重新读取。
- 右侧文件 tab 不再长期保存“唯一正确 URL”：渲染时从最新 catalog 解析，
  刷新按钮先 `stat` 对账，版本没变不重下文件，版本变化才替换 URL。
- 右侧预览头部图标按钮必须有可访问名称：刷新按钮使用 `aria-label="刷新"`，
  不能只靠 `title`；相邻的复制链接、下载、外部打开按钮同样要有 `aria-label`。

## 任务预览主文件解析

`FilePreview` 的 `resolveFilePreviewPrimaryFile(item, files)` 是任务 tab 选主文件的唯一入口：

- 先按 `item.files[0].path || primaryPathOf(item)` 在会话文件目录 `files` 中查找，命中后
  使用目录文件（版本和 URL 以目录为准）。
- 目录未命中时，仅当 `item.display.kind === "artifacts"` 才回退到 `display.files` 中
  第一个带 `url` 的文件，经 `normalizeToolDisplayFile` 归一为 `CHAT.TFile`；生图等刚产出、
  目录索引尚未刷新的图片因此仍能直接进入图片 renderer。
- 非 `artifacts` 任务不构造主文件，避免把摘要文本当文件预览。
- 任务 tab 标题由 `ChatView` 用 `toolLabel(toolName)` 生成，生图工具显示“生成图片”，
  不再暴露内部工具名。

## 类型全集

`FilePreviewKind` 是唯一真相：

- 文档类：`markdown`、`html`、`pdf`、`docx`、`doc`、`xlsx`、`csv`、`pptx`、`diff`。
- 媒体类：`svg`、`image`、`video`、`audio`、`model3d`。

`model3d` 的 Three.js 懒加载、资源 URL 白名单与 GPU 资源释放见 `docs/reference/genui-3d-preview-contract.md`。
- 代码与文本：`code`、`text`。
- 兜底：`binary`、`unknown`。

扩展名集合由常量集中定义，再由 `KIND_BY_EXTENSION` 反推查找表。重要例子：`.md/.markdown/.mdx` → `markdown`，`.svg` 单独成类，`.xlsx/.xlsm/.xls` → `xlsx`，`.ppt/.pptx/.pps/.ppsx` → `pptx`，`.glb/.gltf` → `model3d`，`.diff/.patch` → `diff`。

压缩包、可执行文件、字体、数据库和部分媒体容器进入 `binary`，不给在线预览，只引导下载。图片 / 音视频 / Office 不属于 `binary`，它们有专门 renderer。

## 判定顺序

`resolveFilePreviewKind(source)` 接受文件名、URL 或 `{ name, mimeType, url }`：

1. 先从 `name` 取扩展名，缺失时从 `url` 取。
2. 扩展名命中映射表时直接返回；扩展名比 MIME 可靠，因为后端常把 `.md` 标成 `application/octet-stream`。
3. 已知代码扩展名 → `code`。
4. 未知扩展名再用 MIME 前缀兜底，精确项排在 `image/`、`text/` 等前缀项之前。
5. 明确的不透明 MIME（`application/octet-stream` 等）→ `binary`；其余未知扩展名 → `text`。
6. 完全没有扩展名和 MIME → `unknown`。

`isTextBackedKind` 覆盖 markdown、svg、html、code、text、csv、diff，渲染前需要取成字符串。`isBinaryBackedKind` 覆盖图片、音视频、PDF、Office、model3d、binary，交给专门引擎或直接下载。

## 面板分派优先级

`resolvePanelView` 的返回顺序就是展示优先级：

1. `ask_user_question` / `desktop_control` 工具面板。
2. `run_sql` 的 `data-query` 问数面板；即使有 CSV 产物也走任务 tab，不把自动跟随重定向成文件预览。
3. DeepSearch 章节工作区或搜索面板；报告阶段若有主文件则走统一文件预览，无文件时走 Markdown。
4. 显式 `searchList` 与 WebSearch 结果。
5. PPTX、HTML、内联 HTML。
6. Excel、browser viewport、图片、SVG、媒体、PDF、Word、老式 Word。
7. 通用文件面板。
8. 纯 JSON / 空工具结果不进入工作区；最终兜底为 Markdown。

HTML 流式期间隐藏工具栏，只有最终产物才显示工具栏。PPTX 没有文件时降级为下载引导。

## 问数面板

`run_sql` 的工具卡和最终结果都路由到 `data-query` 面板：

- 阶段条：从同一轮工具调用记录推导（选择数据源 → 召回数据 → 查看表结构 →
  校验 SQL → 执行查询），只展示发生过的阶段；当前任务决定 running / done / failed。
- SQL：来自 `tool_result.sql`。
- 结果：把 `columns / rows` 映射为 `DataChatSourceConfig`，复用 `DataChat compact`
  渲染图表、KPI 或表格；按列类型推断维度与度量。
- 下载与截断：`csvPath` 指向完整 CSV；`rowCount > rows.length` 时显示“仅预览前
  N 行，完整数据请下载 CSV”。
- 解析失败、空数据、失败状态都要有可读兜底，不能白屏；失败时不能显示成功
  图表。
- dry-run 只展示“静态校验通过”，不展示结果图表。
- 多个 `run_sql` 按 `toolCallId` 分 tab；本轮第一个成功面板自动打开并抢焦点，
  后续只新增 tab，单轮最多 3 个自动面板。

## 预览头部分隔线

`shouldShowPreviewHeaderDivider` 只在头部下方会切换成独立 viewer 时返回 `true`：PDF、PPTX、视频、音频、DOCX、DOC、XLSX。代码、文本、Markdown、SVG、图片的头部和内容同属一个平面，不画分隔线。

## 有界渲染

- 通用文本与 Markdown 预览上限：`2 * 1024 * 1024` 字节，超过后引导下载。
- 表格文件上限：`TABLE_MAX_FILE_SIZE_BYTES = 25 * 1024 * 1024`。
- 源码高亮上限：`FILE_VIEWER_MAX_TEXT_BYTES = 256 * 1024`，超限截断并提示下载。
- patch 安全阈值：`1200` 行或 `180000` 字符，超过后不进入高风险渲染路径。

这些阈值属于渲染保护，不参与文件类型判定；修改时要同步相应测试。

## 工具卡 diff 消费（2026-12-21）

`workspace_write` / `workspace_edit` 的完整结果保存 `structuredPatch`（`DiffHunk[]`），
前端不直接解析该数组：

1. 后端 `ToolDisplayProjector.fileDiff` 调用 `WorkspaceStructuredPatch.toUnifiedDiff`，把 hunks 转成
   带真实行号的 unified diff 字符串，放进 `display.kind=file_diff` 的 `patch` 字段；`create`
   无 hunks 时合成整文件新增 patch。
2. 前端 `EditToolCall` / `toolPreviewSource` 读取 `model.display.patch` 作为 `backendPatch`。
3. `toolDiff.ts` 校验 patch 字符串含 `@@` 后优先使用；缺失或无效时才回退片段 LCS（裸 `@@`）。
4. 成功态已有 patch 预览时不重复渲染普通 Result 段；`display.patch` 超过 12,000 字符会截断并标记。

历史 `ai_agent_tool_invocation.tool_result` 的旧 `path` / `diff` 字段不做迁移、不做运行时兼容读。
新运行直接消费 `filePath` / `structuredPatch`；旧会话的旧 diff 可能无法按新结构完整展示，
这是已经确认的取舍。详见 `docs/architecture/workspace-edit-diff-contract.md`。

## Markdown 内嵌资源解析

`MarkdownFileRenderer` 同时接收文档 URL 和同工作区文件清单，交给
`MarkdownRenderer` 的 `artifactFiles` / `baseUrl` 按以下顺序解析：

1. 先把「文档目录 + 相对引用」算成绝对 URL，再按 URL pathname 在文件清单里
   精确匹配；命中时使用该文件，保证标准 Markdown 的同目录引用优先。
2. 未命中时按 homePath 精确匹配（`homePath`/`relativePath`，缺失时用
   `originFileName` 或 `name`）。
3. 仍未命中时退回 basename 匹配清单内文件（只匹配已下发清单，
   不拼 URL 猜地址）。
4. 聊天终答里引用是 Home 相对路径且未命中清单时，前端截取补
   预览前缀直接请求（跨会话同 Home 文件可达，404 降级普通链接）；
   正文裸写的 Home 相对路径同理截取（图片嵌图、文件变链接，
   代码块/行内代码不截取）；文档预览最后落到文档 URL 解析结果，
   文件不在清单里时仍可能 404。

媒体扩展名统一复用 `ui/src/lib/filePreview/kinds.ts`，Markdown 不再维护
`MARKDOWN_*_EXTENSIONS`。因此 `.ogv` 在 Markdown 和独立预览里都按视频，
`.weba` 两边都按音频，`.aac` 两边都按二进制/下载，不会再出现同一扩展名两边
结论不同的漂移。

`![]()` 的目标不是图片时不直接交给 `<img>`，而是按 `resolveFilePreviewKind`
分流：图片 / SVG / 未知类型（无扩展名或未收录扩展名）→ `<img>`，视频 / 音频
→ 内嵌播放器，PDF / Office / 压缩包 / 3D 等 → 文件卡（点击打开真实 preview
URL）。未知扩展名保持历史行为，不因为「不在已知图片表里」被误降级。内嵌
视频或音频加载失败时显示「无法播放该视频/音频，请下载后用本地播放器打开」
和打开入口，不再只剩一个空白播放器。

原始 HTML（例如在 Markdown 里直接写 `<video src="a.mp4">`）仍然不解析：
`rehype-raw` 没有开启，原始 HTML 也不会进入文件清单解析。

文件预览传入 `rewriteBareRefs={false}`：正文里的裸路径（例如「图片在
assets/cat03.jpg 里」）保持原文，只解析真正的 Markdown 链接和图片，不把
文档正文改写成图片或链接。

工作区文件树把 `fileList` 传给 `FilePreviewSwitch`；任务卡预览由
`FilePreview` 用 `collectWorkspaceFiles(taskListProp)`（未过滤的原始任务列表）
收集后经 `ActionPanel`
传入。两条入口都不能漏传，否则 `notes/观察笔记.md` 引用
`assets/cat03.jpg` 时会被拼成 `notes/assets/cat03.jpg`，即使文件存在也会 404。

保护测试：

- `ui/src/utils/markdownArtifacts.test.ts`：文档相对命中优先、工作区路径兜底、
  清单未命中回退文档 URL、裸路径可关闭改写、`.ogv` / `.weba` / `.aac` 与
  独立预览判定一致。
- `ui/src/lib/filePreview/kinds.test.ts`：统一扩展名表（含 `.ogv` 视频、
  `.aac` 二进制）。
- `ui/src/components/ActionPanel/MarkdownFileRenderer.test.tsx`：文件清单存在时
  图片 URL 不变形，正文裸路径保持原文。
- `ui/src/components/ActionPanel/MarkdownRenderer.test.tsx`：图片 / 视频 /
  音频 / 非图片降级 / 远程无扩展名图片的分流。
- `ui/src/components/ActionPanel/MarkdownMedia.test.tsx`：播放失败文案与打开
  入口。

## HTML 子资源解析

HTML 由 iframe 直接加载，浏览器按 HTML 自身地址解析 `<img>`、`<video>`、
`<audio>`、`<source>`、CSS `url()` / `@import` 以及相对路径 `fetch()`。
当 `reports/report.html` 引用 `assets/x.png` 时，浏览器会请求
`reports/assets/x.png`。

文件服务在精确路径缺失时，按同一 `request_id` 从完整路径逐段剥离目录做
后缀查找：

1. `reports/assets/x.png` 精确查找；
2. 未命中则依次尝试 `assets/x.png`、`x.png`；
3. 每个候选先按完整 `filename` 精确匹配，命中直接返回（根目录精确路径优先）；
4. 精确未命中再做路径后缀匹配，只有唯一命中才返回；多个候选直接 404，
   避免猜错同名文件；
5. 回退不跨 `request_id`，不接受绝对路径、盘符、UNC 或 `..`；
6. 原始请求路径精确存在时不触发回退。

以 `/` 开头的根路径（例如 `/assets/x.png`）仍由浏览器按站点根解析，不在
这条回退范围内。

保护测试：`cute-tool/tests/test_file_manage_api.py` 覆盖根目录精确优先、
唯一后缀命中、多候选 404、精确命中不回退与路径穿越不进入回退；
`cute-tool/tests/test_file_info_suffix_query.py` 用临时 SQLite 真实执行
`request_id` 隔离与 `LIKE` 通配符转义。

## 关键不变量

- 扩展名 / MIME 判定只有一处真相。
- SVG 不能被普通位图 renderer 吞掉。
- 已知二进制不能被当成文本整块读取。
- DeepSearch 最终报告有产物时走统一文件预览。
- 同一事件不能被多个 renderer 抢占。
- Markdown 相对引用先按文档目录精确匹配清单，再按 homePath 和 basename 匹配清单；未登记 Home 相对路径截取补预览前缀，404 降级不破图。
- Markdown 媒体扩展名与独立预览共用 `kinds.ts`，不得再写第二份集合。
- Markdown 图片语法指向已知非图片类型时必须降级为文件卡，不能输出裂图。
- HTML 子资源回退只在精确路径缺失时发生，且必须唯一命中。
- 文件树/预览的新鲜度只由 watcher 驱动，Agent 文件事件不能成为文件失效源。
- `workspace.watch` 只做失效提示，不携带文件内容，不进入时间线，也不补发。
- 预览 `rev` 只能用于渲染 URL，不能改变 tab 身份或写回 catalog。

## 修改检查清单

- 是否新增扩展名或 MIME？是否同步 `KIND_BY_EXTENSION` / `KIND_BY_MIME`？
- 是否改变判定优先级？
- 是否改变面板优先级？
- 是否引入新的大文件渲染路径？
- 是否同步 `fileContentRender.test.ts` 和 `tableFileSize.test.ts`？

## 相关文档

- `docs/architecture/frontend-architecture.md`
- `docs/architecture/workspace-and-artifacts.md`
- `docs/reference/artifact-card-contract.md`
- `docs/reference/remote-tool-artifact-adapter-contract.md`

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **前端落地**：唯一封装在 `ui/src/services/homeTransfer.ts` 的 `uploadFile(file, purpose, opts?)`，复用现有 `request` 拦截器解包/鉴权，直传 `fetch` 不带 Authorization（票据即凭证），任一步失败抛后端 info/message。`agentFileApi.uploadConversationFile`（attachment，`relativePath=homePath`）、`skillAdminApi.parsePackage/upload` 与 `catalogApi.parseSkillPackage/uploadSkill` 均已切直连，前端再无旧 multipart 上传入口。`purpose=skill-parse` 直传即预览、不 confirm（无落点可核实，pending 由对账过期）；后端预览不回 `contentPreview/nameTaken`，`nameTaken` 由前端用现有技能/能力列表补判。Skill 安装无 replace 字段、同名覆盖安装，`skillAdminApi.upload` 的 `replace` 参数仅保留签名兼容。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL，过期经 `POST /api/agent/file/transfer/preview-url` 续签。无票无登录返回 401。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
