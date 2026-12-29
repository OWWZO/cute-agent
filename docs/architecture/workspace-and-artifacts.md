---
title: 工作区、产物与预览体系
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit: working-tree
scope: workspace + artifacts + file preview + action view
source_zread:
supersedes:
superseded_by:
---

# 工作区、产物与预览体系

## 工作区标签页状态与滚动恢复

工作区标签页模型由 `ui/src/components/ActionView/workspaceTabsModel.ts` 等文件承担：搜索排序按标题完全匹配、词首、包含、副标题/路径、类型词五档打分；空查询保持打开顺序，同分稳定排序。

`ui/src/components/ActionView/workspaceTabStateCache.ts` 以 20 个会话为上限做 LRU 缓存，只保存 tabs、selectedKey 和 viewMode 的轻量快照；关闭工作区再展开时恢复。`workspaceTabScrollRestore.ts` 优先按 `data-scroll-anchor-id` 恢复锚点偏移，找不到锚点时回退到比例滚动；接近底部 32px 时记为 atBottom。`workspaceTabHistory.ts` 只记录前台主动切换，关闭 tab 的落点不污染返回栈。

右侧预览区可见时始终至少有一个标签：关闭最后一个预览标签或执行「关闭全部标签」会自动回落到单例「工作区」首页，展示空状态或文件树，不再因标签数归零变成空白；只有用户显式关闭工作区时才收起面板。

## Office 预览链接安全

`ui/src/lib/office/documentLinkSafety.ts` 是 docx / xlsx / pptx 预览共用的唯一链接净化实现。它只允许 http(s) 外链和文档内锚点，拒绝控制字符与非 http(s) 协议；renderer 写入 DOM 后再通过 MutationObserver 收口，外链点击统一交给受控浏览器入口，不在预览容器内直接导航。

## 它解决什么问题

本文说明 Agent 生成的文件如何进入会话工作区、如何被登记为 artifact、如何出现在前端右侧预览，以及刷新后如何恢复。

## 当前系统怎么做

工作区路径由 `WorkspacePaths` / `WorkspacePathGuard` 约束。共享 Home 阶段1（2026-12-29）起：有 userId 时工作区根是该用户 Home（`cute-tool/home-data/<userId>/home`，与 Python `CUTE_HOME_ROOT` 默认一致），所有会话共享；会话只保留 cwd 指针（`dialogue_session.cwd_rel`，相对 Home 的逻辑 POSIX 路径，默认 `workspace`，子会话继承父/root）。`workspace_read/list/write/edit/glob/grep` 在 Home 模式下经 `HomeFileClient` 走 Python `POST /v1/home/{stat,list,tree,read,write,edit,glob,grep}`（相对路径以会话 cwd 为基准、守卫边界为 Home 根）；Java 只保留工具契约、描述、结果格式与已读登记语义，编解码（UTF-8/UTF-16LE/GB 系识别、换行与 BOM 保持、原子写）、edit 8 级匹配、glob 手写翻译、grep ripgrep+fallback、if-match CAS（edit 冲突 Python 侧重读重应用、write 覆盖冲突报错要求重读）与写记账（`home_change`/`home_file`、幂等键）都在 Python 侧，Home 模式不再走 Java 本地执行。会话 cwd 可由 Agent 工具 `workspace_cd` 或 `GET/PATCH /api/agent/workspace/cwd` 切换并持久化到 `dialogue_session.cwd_rel`，子会话继承父/root cwd。无 userId、自定义工作区根或 Home client 不可用时仍过渡降级旧本地路径（无 userId 为 `cute-tool/skilloutput/{sessionId}`），阶段 6 删除旧链。工具读写都经过 workspace 层，不能绕出授权根目录。Home API 对密钥类文件设 denylist（清单与语义见 `docs/reference/api-catalog.md` Home 端点节）：目标命中拒绝、list/tree/glob/grep 子项隐藏；Home 模式的 read/list/write/edit/glob/grep 已统一受此 denylist 约束；仅过渡本地降级路径仍只有 `WorkspacePathGuard` 的根目录与 symlink 守卫，阶段 6 随旧链删除。产物登记允许根已含 `CUTE_HOME_ROOT`（`file_table_op._allowed_local_file_roots` 与 `util/file_util._local_file_storage_roots`），Home 内文件可正常 register。

产物由 `FileArtifactUploader` 登记，和 request/session/task 建立归属关系。前端 `ActionView` / 工作区标签模型负责把 artifact 映射成 HTML、PDF、PPTX、Word、Excel、代码等预览。

### 工作区文件工具（2026-12-22 审核修复，2026-12-29 切 Home API）

`workspace_read / workspace_write / workspace_edit / workspace_glob / workspace_grep / workspace_list / workspace_cd` 保留 Cute 工具名与路径边界，模型可见入参/出参改为 ZCode 字段，不再保留旧别名；Home 模式执行语义在 Python，Java 负责协议面与已读登记：

- `workspace_read`：`file_path / offset / limit`；`offset/limit` 全程使用 `long`；文本默认整文件受 256KB、25,000 token 估算上限约束，超过 10MB 的显式范围读取走流式增量解码；超限给出续读提示，重复读未变返回 `file_unchanged`；图片在 `supportsImage=true` 时返回原图 `ImageBlock`（PNG/JPEG/GIF/WebP，输入 20MB、base64 5MB，不缩放/压缩/重编码），PDF/视频本轮明确拒绝。
- `workspace_write` / `workspace_edit`：先读后写/编辑，已读登记保存 Home 文件 `version` 并作为 `ifMatch`；write 覆盖冲突返回 `write_file_stale` 要求重读、不盲重试，edit 冲突由 Python 重读最新内容重应用，耗尽后返回 `STALE_FILE` 并在消息中给出冲突副本路径，成功重应用时透传 `casRetried`/`attempts`。原子写、保留编码/换行/权限，BOM 解码剥离、写回按原文件保持；写路径拒绝 symlink；虚拟 `skills/...` 可读可写并映射全局技能库（系统技能只读）；Edit 支持 8 级匹配；结果返回 `filePath`、`originalFile` 与 `structuredPatch`（`DiffHunk[]`，5 秒超时在 diff 算法内部检查），diff 投影见 `docs/architecture/workspace-edit-diff-contract.md`。阶段2验收修复（2026-12-29）：read 给存量/外部改动文件建版（索引 hash 与实际对齐），write/edit 的 if-match 双比 version 与索引 hash 对当前文件 hash，外部编辑器改动不再漏检 stale；已读未建版时不退回当前 version、要求重读。read 行模式编码识别与 text_codec 对齐（GBK/UTF-16LE），首行剥 BOM。毛病修法登记：edit 的 line_number_prefix_stripped 对齐 ZCode 取 group(2) 剥行号前缀（Java 版误取 group(1) 行号本身），王已确认登记。
- `workspace_glob`：`pattern / path`；全量收集后按 mtime 降序、路径比较器升序排序，跳过 VCS/符号链接/denylist，支持 `{a,b}`、不支持字符类 `[abc]`（字面匹配，工具描述已写明），返回 cwd 相对的 Agent 可见路径。
- `workspace_grep`：`pattern / path / glob / output_mode / context / -A / -B / -C / -n / -i / -o / type / head_limit / offset / multiline`；`pattern` 不 trim。Home 模式由 Python ripgrep 主引擎 + Python fallback 执行，Java 按 entries 重建 cwd 相对路径的 `content`/计数；过渡本地降级仍用打包 ripgrep 14.1.1 + Java fallback。取消/超时返回结构化错误；`context` 有效时忽略 `-A/-B`，entries 保持引擎返回顺序。
- `workspace_cd`：`path` 相对当前 cwd（支持 Home 内 `..` 与 Home 内绝对路径），目标必须是已存在目录且不能逃出 Home、不能进入 `skills/...` 或 Home 根；成功更新当前会话 cwd 并持久化，返回 `cwd/previousCwd/persisted`。
- 预算：Read 256KB、Write/Edit 1MB inline·100KB model、Glob 100KB、Grep 20KB；旧 `maxReadChars / maxGlobResults / maxGrepMatches / maxWriteChars` 配置已删除。旧历史工具结果不迁移、不做兼容读，旧会话旧 diff 不保证完整展示。

注意：用户上传附件的 asset token 仍只把路径和元信息交给模型（见下节），不自动注入图片块；`workspace_read` 的图片媒体块是模型主动读取工作区文件时才产生的能力，两者不冲突。完整契约见 `docs/reference/workspace-browse-tool-contract.md`，与 ZCode 的有意差异登记在 `docs/architecture/known-drift.md`。

## 上传附件物化与正文 asset token

用户本轮随消息上传的 `sessionFiles` 先由 `PrepareAgentContextAssembly.materializeSessionFiles` 交给
`WorkspaceSessionFileMaterializer` 物化。每个附件携带 `slot`、`kind`、`relativePath`；
`GptQueryApplicationService` 在准入阶段调用 `AssetPlaceholderExpander.validateRequest`
校验 slot 唯一、类型一致、正文引用完整和路径合法，任何一项失败都 fail closed。

物化器对每个非空上传条目返回一条 `MaterializedSessionFile` 报告，覆盖成功、无下载地址、
下载失败、空内容、超限、非法路径、写入失败和工作区不可用。批内重复相对路径会加稳定后缀
（如 `same-2.txt`），`slot` 保持不变；最终路径和大小回写到 `AgentExecutionFile`。

物化完成后，`AssetPlaceholderExpander.expand` 把用户正文中的
`[Image #N]` / `[File #N]` / `[Asset #N]` 在原位置展开为：

```text
[asset:1 kind=image name="home.png" path="attachments/xxx/home.png" mime="image/png" size=327680]
```

展开结果写入 `AgentContext.modelQuery`，`BaseAgent` 直接把它作为本轮用户消息。
不再生成平行 `file_context` 清单，也不再向模型注入图片多模态内容块或 base64。
用户可见聊天记录只显示原始 query 和附件 chip。

历史回放与续跑从 Execution Ledger 的 input artifact 元数据恢复 `slot` / `kind` /
`relativePath`，工作记忆缺失时由 `WorkingMemoryReplayService` 重新展开同一份 asset token。

## 工作区文件新鲜度以文件系统 watcher 为事实源

文件产物按根会话作用域登记（`AgentContext.fileScopeId()`）。文件树和预览的失效源
不是 Agent 事件，而是真实文件系统：主 Agent、前台/后台子 Agent、任意深度嵌套子 Agent、
外部编辑器和终端写同一工作区时，变化都会由 watcher 观察到。

1. 前端打开工作区目录浏览器时，为**根目录**和**每个已展开目录**调用
   `POST /api/agent/workspace/watch` 注册监听；目录折叠或浏览器卸载时调用
   `DELETE /api/agent/workspace/watch/{watchId}` 释放。
2. 后端 `WorkspaceFileWatchApplicationService` 完成会话授权，用 `WorkspaceContext`
   解析出 `WorkspaceRef`（provider + 会话 + 根会话），再交给 `WorkspaceWatchRegistry`。
   注册表按 `providerId + rootSessionId + 目录 + recursive` 去重并引用计数：
   多个标签页或多个子会话看同一目录只产生一份物理监听，最后一个逻辑订阅释放时才真正
   `unwatch`。物理监听由 `WorkspaceProvider.watch/subscribe` 提供，本地实现
   `LocalFsWorkspaceProvider` 内部使用 `WatchService`。通知仍按**观察会话**
   `viewSessionId` 发布。
3. 文件变化后，`SessionProjectionService.publishWorkspaceWatchNotice` 把
   `workspace.watch` notice 直接写入该会话当前存活的 canonical `/rows/stream`
   live sink；不进入时间线、不落库、不补发。run 是否结束、会话是否空闲都不影响送达。
4. 前端 `workspaceFileWatch` 订阅消费该 notice：
   - 目录浏览器按目录做 300ms 防抖刷新，并发上限 2；
   - 一次刷新涉及的目录超过 50 个时，退化为刷新根目录与当前已展开目录，避免请求风暴；
   - 目录被删除时 `invalidated=true`，前端裁剪该子树并重读父目录；
   - 手动刷新失败保留旧树，watcher 刷新失败裁剪失效子树。
5. 右侧文件预览只监听文件所在目录（`recursive=false`），120ms 防抖后先
   `files/stat` 对账，再读取真实内容。文件被删除时进入缺失态而不是继续显示旧内容。
6. 完整清单 `useSessionWorkspaceFiles` 只在调用方显式加载过时才刷新缓存；
   结论卡有 `$$$` 文件段但清单尚未加载且匹配不全时，`useSessionFileTasks` 会显式
   补拉一次清单，保证首屏摘要不展开轨迹也能匹配出文件卡。

文件事实仍来自 workspace 读取面：读取面通过 `WorkspaceProvider` 统一端口取数
（list / stat / open / writeArchive / watch），本地实现 `LocalFsWorkspaceProvider`
把 `WorkspaceService.resolveSessionWorkspaceRootReadOnly` 解析出的根目录封在基础设施层
（按 session 查 userId → 用户 Home 根，读不到 user 降级旧会话根），
应用层只拿 `WorkspaceRef` 和相对路径。接远端沙箱或对象存储时新增一个 Provider 实现
并注册 `providerId` 即可，URL 契约不变。同一用户的不同会话面板看到同一棵 Home 树；
watch/archive 暂留本地实现，阶段5/3 再处理。watcher 只负责“什么时候重读”，
不携带文件内容，也不承担文件真相。

内容下发是 `WorkspaceContent` 三态：本地 `StreamContent` 走流式响应，
远端 `RedirectContent` / `SignedUrlContent` 返回 302 + `Location`，前端 URL 形状不变。
统一事件带 `provider / changeKind / sequence / occurredAt`；`changeKind=RESYNC`
表示调用方需要整目录重拉，`changedPath=null` 表示只保证目录级失效（轮询或对象存储实现）。

旧 `workspace_file` / `workspace.changed` 文件失效消息链路已彻底删除：
`WorkspaceFileUiEventPort`、`WorkspaceFileUiEventAdapter`、`WorkspaceFileEventPrinter`
的根会话发布职责和前端 `workspaceFileEvents` 解析都不再存在。普通会话时间线里的
`file` 事件和工具卡不受影响，它们只负责对话展示。

内容预览走 `GET /api/agent/workspace/{sessionId}/content?path=...&v=...`，不带 token：
拿到 `sessionId + homePath` 即可读取，刚写完的文件第一次点击就能打开，
不依赖 artifact 登记或文件服务索引是否已追上。路径仍受 Home 根约束，
读取侧不创建目录，未知 sessionId 只返回 404。这是公开 URL 窗口期，
签名 URL 阶段3/5 收口。

文件身份统一为 homePath（阶段2子段C）：相对用户 Home 的逻辑 POSIX 路径
（如 `workspace/reports/a.md`）。面板 `relativePath`、产物 `relativePath`、
`produced_files.relative_path`、工具结果 `homePath` 与展示
`display.path` 同一基准；`sessionId` 只作归属定位，同一用户跨会话文件
用同一 homePath 即可达。展示链（王 2026-12-29 定）：已登记产物
按 homePath 精确命中清单 previewUrl 优先；未登记的 Home 相对路径
（`workspace/...`、`memory/...`、`skills/...`、`.cute/...`）由前端
截取、补预览 URL 前缀（`ui/src/utils/homePreviewUrl.ts` 唯一定义处，
现指向 Java 内容接口，阶段3/5 换签名 URL 直连 Python 只改一处）
直接请求，图片嵌图、文件变链接；代码块/行内代码不截取，外链不动，
404 降级普通链接不破图。不做后缀匹配或剥 `workspace/` 猜目录，
裸文件名只走清单精确命中。工具
`filePath` 仍是 cwd 相对的 Agent 可见路径，只作旧结果回放兜底；
存量旧卡片引用失效按全丢弃口径接受，不保留猜测兜底。文件面板头部
展示 cwd 面包屑（点击祖先段切换），目录双击设为工作目录；
`knownVersion`/`homeVersion` 面板缓存消费未接（Java workspace 接口
未暴露版本探针，留阶段5拉取式面板）。

`version` 由 `WorkspaceProvider` 按文件元数据生成（本地实现是修改时间、大小和文件身份），
不读取文件内容。带 `v` 且与当前版本一致的请求返回
`Cache-Control: private, max-age=31536000, immutable` 和 `ETag`；`v` 缺失或与当前
版本不一致时返回 `private, no-cache` 和最新内容；`If-None-Match` 命中时返回 304。
这样文件未变时走浏览器缓存，文件变更时 URL 变化、立即读取最新版本。

预览 watcher 触发重载时会在渲染 URL 上追加一次性 `rev=<reloadGeneration>`。
带 `rev` 的请求强制 `private, no-cache`，且不返回 304，用来兜住“文件大小和修改时间
都未变但内容已变”或中间层缓存把旧内容返回的情况。`rev` 只用于渲染 URL，不写回
catalog，也不改变 tab 身份。

### 工作区目录按层懒加载（2026-12-15）

切换会话、恢复会话时不再自动扫描整棵工作区；`sessionWorkspaceFiles` 只保留为显式的
完整清单能力，聊天任务与 artifact 仍通过 `collectWorkspaceFiles(taskList)` /
`sessionArtifactFiles` 解析，不再反向触发全树扫描。

- 右侧工作区真正展开并显示“工作区首页”时，`useWorkspaceDirectoryBrowser` 才请求根层：
  `GET /api/agent/workspace/files/tree?sessionId=...&maxDepth=1&includeDirectories=true&limit=500`。
  背景保活实例和已收起的工作区不请求文件目录。
- 用户展开某个文件夹时才请求该文件夹这一层（带 `path=<relativePath>`），命中缓存后
  折叠再展也不重复请求；切换会话清空该会话的目录缓存。
- 后端 `WorkspaceProvider.list(..., includeDirectories)` / `LocalFsWorkspaceProvider` 在
  `includeDirectories=true` 时返回当前遍历层的目录和文件：目录条目 `directory=true`、
  `size=0`、`contentType=null`，`relativePath` 相对工作区根；继续跳过 `IGNORED_DIRS`
  与 symlink。默认 `includeDirectories=false` 保持只返回文件的旧语义。
- `WorkspaceFileTree` 复用原有行样式、图标和本地“显示更多”分页，增加目录加载态、
  错误重试、空文件夹和 `truncated` 提示；`WorkspaceHomePanel` 与 `TaskFileSidebar`
  接入同一个目录浏览器，任务产物清单仍作为独立兜底来源，不互相覆盖。
- 工具卡/文件卡路径解析改为 `resolveWorkspaceFileByPathWithStat`：先查内存命中，未命中
  按精确 homePath 调用 `files/stat`，有界重试后仍失败由调用方走缺失提示，不再刷新整树。

## 模块边界

- `domain/.../runtime/tool/workspace/`：路径、读写、搜索、编辑。
- `domain/.../runtime/artifact/`：产物登记与上传。
- `domain/.../tool/workspace/WorkspaceProvider.java`：统一工作区端口
  （list / stat / open / writeArchive / watch / subscribe / unwatch + capabilities）。
- `domain/.../tool/workspace/WorkspaceRef.java`、`WorkspaceContext.java`：
  会话工作区身份与 provider 解析，不暴露宿主机路径。
- `domain/.../tool/workspace/WorkspaceChangeEvent.java`、`WorkspaceContent.java`：
  统一变更事件和内容三态。
- `infrastructure/.../workspace/LocalFsWorkspaceProvider.java`：本地磁盘实现，
  内部组合包内 `LocalFsWorkspaceStore` 与 `WatchService` 监听。
- `case/.../agent/file/WorkspaceProviderRegistry.java`：按 `providerId` 选择实现。
- `case/.../agent/file/WorkspaceWatchRegistry.java`：逻辑订阅去重与物理监听引用计数。
- `case/.../agent/file/WorkspaceFileApplicationService.java`：会话授权 + 把存储事实
  映射成带内容 URL 的响应。
- `case/.../agent/file/WorkspaceFileWatchApplicationService.java`：watcher 注册编排、
  会话授权、`WorkspaceRef` 解析、按观察会话路由通知和资源回收。
- `trigger/.../AgentFileController.java`、`AgentWorkspaceController.java`：文件接口。
- `trigger/.../AgentWorkspaceWatchController.java`：watcher 注册/释放接口。
- `ui/src/components/ActionPanel/`、`ui/src/components/ActionView/`：预览渲染与标签模型。
- `ui/src/lib/filePreview/`、`office/`、`pdf/`、`pptx/`：具体文件预览实现。

## 主调用链

1. Agent 工具、外部编辑器或终端写入 workspace 文件。
2. 文件系统 watcher 观察到变化，按已注册的目录生成 `workspace.watch` notice。
3. notice 走 canonical `/rows/stream` 送达该会话；不进入时间线、不落库。
4. 目录浏览器防抖刷新受影响目录；文件预览防抖后 `stat` 并读取真实内容。
5. 文件标签以 `relativePath` 为身份；workspace catalog 的版本化 URL 优先，工具卡快照 URL 只做兜底。
6. 刷新后从 session / replay 数据恢复 artifact 引用；打开文件时先对账版本，再决定命中缓存还是重载。

## 关键不变量

- 所有路径必须落在授权 workspace root。
- 子 Agent 文件产物要保留根 session 归属，不能丢失 lineage。
- 文件树和预览的新鲜度只由 watcher 驱动；Agent 文件事件不得再作为文件树/预览的失效源。
- `workspace.watch` 不带 eventSeq，不进入时间线回放；观察流断开期间不补发，
  前端重连后通过重新注册 watcher 并刷新目录自行收敛。
- watcher 注册必须按观察会话（根会话或子会话视图）路由，根/子各自注册、各自释放。
- 最后一个会话观察 sink 关闭时释放该会话的全部 watcher，避免句柄泄漏。
- 文件身份是 `relativePath`，不是某一次 artifact 的 URL；同路径的工具卡和文件树必须收敛到同一个 tab。
- 有 `v` 且版本匹配的内容 URL 才允许 immutable；无版本或旧版本 URL 必须 no-cache。
- 带 `rev` 的内容 URL 必须 no-cache 且跳过 304。
- `/files` 是后台对齐读取，失败不弹全局 toast；草稿会话（只有前端 sessionId）不建控制流。
- `$$$` 文件卡要能映射到真实 workspace 文件。
- HTML 产物不能因截断被误判为损坏。
- 工作区标签不能因普通 `tool_call` 无产物而空打开。
- PDF/PPTX/Office 预览失败要保留文件入口，而不是整体消失。

## 已知偏差

- `ui/dist-doc/` 是构建产物，不应作为预览源码入口。
- 大量相关缺陷修复散在 `docs/plans/active/`，当前稳定行为要按代码和测试核对。

## 相关决策

- workspace 工具统一做路径守卫。
- artifact 与事件分离，事件只携带引用和元信息。
- 前端按文件类型选择预览器，不在后端渲染业务 UI。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-12-18
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/FileArtifactUploader.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceSessionFileMaterializer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AssetPlaceholderExpander.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/MaterializedSessionFile.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspacePaths.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceProvider.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceChangeEvent.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/workspace/LocalFsWorkspaceProvider.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceWatchRegistry.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentWorkspaceController.java`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.ts`
  - `ui/src/components/ActionView/WorkspaceFileTree.tsx`
  - `ui/src/components/ActionView/workspaceFiles.ts`
  - `ui/src/components/ActionView/workspaceTabsModel.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspacePathsTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkspaceHomeLineageTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/workspace/AssetPlaceholderExpanderTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/execute/PrepareAgentContextAssemblyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/agent/BaseAgentModelQueryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/infrastructure/LocalFsWorkspaceProviderTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceProviderContractTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/application/agent/file/WorkspaceFileApplicationServiceTest.java`
  - `ui/src/components/ActionView/useWorkspaceDirectoryBrowser.test.tsx`
  - `ui/src/components/ActionView/WorkspaceFileTree.test.tsx`
  - `ui/src/components/ActionView/workspaceFiles.test.ts`
  - `ui/src/pages/Home/useSessionWorkspaceFiles.test.tsx`
  - `ui/src/components/ActionPanel/dataQueryModel.test.ts`
  - `ui/src/conversation/render/toolCardModel.test.ts`
- 修改检查清单：
  - 是否改变 workspace root 或路径守卫？
  - 是否影响 artifact lineage？
  - 是否影响刷新后的预览恢复？
  - 是否保留无产物工具不打开工作区的规则？
  - 是否仍由正文占位符承载附件位置，不新增平行附件清单？
  - 是否保证用户上传附件不凭空转多模态块、不写 base64 或签名 URL 到模型 Prompt？（`workspace_read` 主动读图除外）
  - 是否同步五文件工具的入参/出参契约、预算、取消/超时与旧历史不迁移说明？

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL，过期经 `POST /api/agent/file/transfer/preview-url` 续签。无票无登录返回 401。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
