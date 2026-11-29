# UI 性能修复计划（第三轮，25 项）

> 状态：待实施  
> 生成日期：2026-10-31  
> 来源：Open Code Review 会话 `27df2d27-6254-45bf-920b-998b91176566`  
> OCR 当前状态：2030 条发现，其中 performance 45 条；已删除 23 条前两轮已修的旧结果。

## 目标

从 OCR 剩余的 performance 发现中，筛出当前代码仍存在、影响优先级最高的 25 条，按 P0 → P1 → P2 分批修复。只改性能相关路径，不新增依赖，不改变现有交互和视觉语义。

## 筛选说明

- 已排除 23 条前两轮已修但 OCR 未清理的旧结果，包括 `toolDiff` 扁平 DP、`jsonStreamField` 单次解析、`useStreamingText` 追字步长、openui 滑动窗口/聚合、PPT 前缀和、Shiki LRU、生图并发池、MRag 历史依赖、`agentProcessModel` 反向扫描、EditToolCall 统计复用、ToolRow RAF、prompt-input/GenUiModel3D memo、CSS 动效等。
- 已排除 scripts、openui 生成组件、FeaturedConversations 微优化、blob URL 契约说明、布局位移类等非本轮范围项。
- 本计划 25 条均对照当前源码核实过；OCR 行号可能因后续改动漂移，实施时以文件与函数名为准。

## 优先级总表

| # | 优先级 | 位置 | 问题 | 预估 |
|---|--------|------|------|------|
| 1 | P0 | `ActionPanel/MermaidBlock.tsx` | `children` 引用不稳定，重复加载 mermaid / 全局扫描 | 小 |
| 2 | P0 | `ChatView/useWorkspacePanels.ts` | 拖拽每帧 setState，整个 ChatView 重渲染 | 中 |
| 3 | P0 | `ActionPanel/HTMLRenderer.tsx` | 流式每帧重建 iframe `srcDoc` | 中 |
| 4 | P0 | `ChatView/VirtualizedTurnList.tsx` | `getItemKey` 不稳定导致虚拟列表回调链重建 | 小 |
| 5 | P0 | `ActionPanel/useMsgTypes.ts` | 同一段 JSON 被解析两次 | 小 |
| 6 | P0 | `lib/filePreview/kinds.ts` | 未知扩展名 + opaque MIME 被当文本读取 | 小 |
| 7 | P0 | `prompt-input/usePromptInputDrop.ts` | `add` 身份变化导致拖拽监听反复拆装 | 小 |
| 8 | P0 | `lib/motion.ts` | 每渲染新建动画配置和 variants | 小 |
| 9 | P0 | `WorkspaceImageGeneration/utils.ts` | `hasCanvasDrawing` 零尺寸/tainted 异常与大图扫描 | 中 |
| 10 | P0 | `ActionPanel/MarkdownFileRenderer.tsx` | 文本预览无大小/类型上限 | 小 |
| 11 | P1 | `ActionPanel/panelResolver.ts` | 同一次解析重复遍历 resultMap/toolResult | 中 |
| 12 | P1 | `ChatView/useConversationStream.ts` | 观察流/结算集合永久累积 | 中 |
| 13 | P1 | `App.tsx` | 根组件订阅整个 auth state | 小 |
| 14 | P1 | `WorkspaceMRag/useMragQuery.ts` | 输入每个字符重建提交回调 | 小 |
| 15 | P1 | `utils/chat/taskIdentity.ts` | 同时遍历派生层与事实层，任务重复 | 小 |
| 16 | P1 | `utils/hitlResumeIntent.ts` | resume 去重表过期项不清理 | 小 |
| 17 | P1 | `pages/Home/homeState.ts` | pending files 未变更仍创建新对象 | 小 |
| 18 | P1 | `ActionView/workspaceTabsModel.ts` | 每个条目重复规范化查询词 | 小 |
| 19 | P1 | `Dialogue/markdown/codeHighlightPolicy.ts` | 空白围栏仍触发 shiki | 小 |
| 20 | P1 | `ActionPanel/FileRenderer.tsx` | `forceSource` 触发重复下载 | 小 |
| 21 | P2 | `Dialogue/tools/ExecuteOutput.tsx` | 冻结时复制整段命令输出 | 小 |
| 22 | P2 | `ai-elements/code-block.tsx` | 重新高亮时先清空导致闪空 | 小 |
| 23 | P2 | `Dialogue/ThinkingBlock.tsx` | 每个 token 重扫整段思考文本 | 小 |
| 24 | P2 | `GeneralInput/index.tsx` | 每次渲染 querySelector 找 textarea | 小 |
| 25 | P2 | `ai-elements/reasoning.tsx` | Context value 每次渲染新建 | 小 |

---

## P0：主链路和明显卡顿（10 项）

### P0-1 MermaidBlock 依赖归一化

**文件：** `src/components/ActionPanel/MermaidBlock.tsx`、`MarkdownCodeBlock.tsx`、`SourceCodeView.tsx`

**现状：** `useEffect` 依赖 `children`。上游把数组/元素作为 children 传入时，每次父组件渲染都会产生新引用，effect 重复执行，进而反复 `loadMermaid()` 和全局 `mermaid.contentLoaded()` 扫描。

**修改：**
1. 把 `MermaidBlockProps.children` 改成 `code: string`。
2. 组件内部只渲染 `{code}`，effect 依赖改为 `[code]`。
3. 两个调用方改为传字符串：`MarkdownCodeBlock` 传 `trimmed`，`SourceCodeView` 传 `code`。
4. 不改 mermaid 的渲染方式和错误兜底。

**验证：**
- 同一段 mermaid 源码在父组件重渲染时不重复触发 `contentLoaded`。
- 源码变化时仍重新渲染。
- `MarkdownCodeBlock` 现有 SSR 测试通过。

**验收：** 折叠/展开、主题切换、父组件重渲染不再重复扫描 mermaid。

---

### P0-2 拖拽时避免每帧重渲染 ChatView

**文件：** `src/components/ChatView/useWorkspacePanels.ts`

**现状：** `handleLayoutChange` 在拖拽每一帧调用 `setLeftPanelWidth`，整个 ChatView 跟着重渲染。`data-workspace-resizing` 和 START 事件本身已有去重，但 React state 没有。

**修改：**
1. 拖拽中只更新 `leftPanelWidthRef.current`，不调用 `setLeftPanelWidth`。
2. 在 `notifyResizeEnd`（`Group` 的 `onLayoutChanged`）里用 ref 的值提交一次 state。
3. 折叠/沉浸模式的 `applyLeftWidth` 仍走现有逻辑；确保提交时机不会把程序化布局写回旧值。
4. 如果库对程序化 `setLayout` 也触发 `onLayoutChanged`，提交前比较值与当前 state，避免无意义更新。

**验证：**
- 拖动分隔条时用 React Profiler 确认 ChatView 不再每帧渲染，只在松手时渲染一次。
- 松手后折叠/沉浸模式仍使用最新宽度。
- 现有布局相关测试通过。

**验收：** 拖拽期间不出现整页重渲染，视觉和宽度行为不变。

---

### P0-3 HTML 流式预览节流 srcDoc

**文件：** `src/components/ActionPanel/HTMLRenderer.tsx`

**现状：** `htmlContent` 每来一段就更新 `srcDoc`，iframe 重新解析整份 HTML、重载子资源并丢滚动/脚本状态；`useLayoutEffect` 还会反复启动 loading。

**修改：**
1. 增加 `displayedHtmlContent` state。
2. `isStreaming` 时用约 200–250ms 的尾部节流更新；最后一帧或 `isStreaming=false` 时立即同步最终内容。
3. 流式更新期间不再重复 `startLoading()`；只在首次挂载和最终内容落地时控制 loading。
4. `htmlUrl` 分支保持现状。

**验证：**
- 流式 HTML 不再每 token 重载 iframe，视觉上有节流但最终内容完整。
- 最终 HTML 的脚本、滚动位置和元素选择正常。
- 现有 HTML 预览测试通过。

**验收：** 流式预览掉帧和闪烁明显下降，最终状态与原行为一致。

---

### P0-4 稳定 VirtualizedTurnList 的 getItemKey

**文件：** `src/components/ChatView/VirtualizedTurnList.tsx`

**现状：** `getScopedItemKey` 依赖 `getItemKey` prop；调用方常传内联箭头，导致 `getItemKeyStable`、`estimateSize`、`measureElement` 每次渲染都换新，virtualizer 反复重绑测量逻辑。

**修改：**
1. 增加 `getItemKeyRef`，用 effect 同步最新 `getItemKey`。
2. `getScopedItemKey` 只依赖 `sessionKey`，内部读 `getItemKeyRef.current`。
3. 保留现有 `sessionKey` 前缀和测高缓存逻辑。
4. 在 prop 注释里写清：身份键语义变化不在本组件监听范围内。

**验证：**
- 父组件重渲染时三个回调引用保持不变。
- 切换会话仍清空测高缓存。
- 虚拟滚动、跳转、动态测高正常。

**验收：** 虚拟列表不再因内联 `getItemKey` 重建测量链。

---

### P0-5 避免 useMsgTypes 重复 JSON.parse

**文件：** `src/components/ActionPanel/useMsgTypes.ts`

**现状：** `getSearchList` 里先 `JSON.parse(resultText)`，随后 `isValidJSON(resultText)` 又完整解析一次；搜索类结果可能很大。

**修改：**
1. 用 `parsed` 布尔标记第一次解析是否成功。
2. 用 `parsed && list.length` 替代 `isValidJSON(resultText) && list.length`。
3. 保持解析失败时 `tool = {}` 的现有降级行为。

**验证：**
- `tool_result` 搜索 JSON、非法 JSON、空字符串三种输入结果与现在一致。
- 添加解析次数测试或断言输出不变。

**验收：** 同一段搜索 JSON 只解析一次。

---

### P0-6 未知扩展名 + opaque MIME 不再按文本读取

**文件：** `src/lib/filePreview/kinds.ts`

**现状：** 扩展名存在但未知时，如果 MIME 是 `application/octet-stream`、`binary/octet-stream` 或没有 MIME，最终返回 `text`，二进制文件会被整块读成字符串。

**修改：**
1. 增加 opaque MIME 判断（`application/octet-stream`、`binary/octet-stream`、`application/binary`）。
2. 在“扩展名未知且 MIME 未命中”的兜底前，如果 MIME 明确 opaque，返回 `binary`。
3. 没有 MIME 证据时保留现有 `text` 兜底，避免误伤后端未标 MIME 的文本文件。

**验证：**
- `archive.abc` + `application/octet-stream` → `binary`。
- `archive.abc` + 无 MIME → 仍为 `text`。
- 已知扩展名行为不变。

**验收：** 未知二进制不再进文本渲染链路。

---

### P0-7 usePromptInputDrop 监听不随渲染拆装

**文件：** `src/components/ai-elements/prompt-input/usePromptInputDrop.ts`

**现状：** 两个 effect 都依赖 `add`；调用方传入内联回调时 `add` 每次渲染都变，DOM 拖拽监听被反复移除/绑定，期间可能漏掉 drop。

**修改：**
1. 增加 `addRef`，用 effect 同步最新 `add`。
2. 两个 effect 内调用 `addRef.current`。
3. 依赖数组移除 `add`，保留 `formRef`、`globalDrop`。
4. 不改变 drop 的 preventDefault 和文件过滤逻辑。

**验证：**
- 父组件连续重渲染时监听不拆装。
- 表单内 drop 与全局 drop 仍只触发一次。
- 拖拽非文件时不拦截。

**验收：** 输入框高频渲染期间拖拽上传稳定。

---

### P0-8 useMotionConfig 缓存配置对象

**文件：** `src/lib/motion.ts`

**现状：** 每次渲染新建 config 和 `fade` variants，作为 `initial`/`animate`/`exit` 传入动画组件时引用不稳定，可能重复协调或重启动画。

**修改：**
1. 用 `useMemo` 按 `reduce` 缓存整个返回值。
2. reduced 时 `loop` 返回 `undefined`（当前无消费方，保持文档契约）。
3. 不改变 duration/ease/fade 的具体数值。

**验证：**
- 同一 `reduce` 下连续渲染返回同一对象引用。
- 减弱动态模式下的动画行为不变。
- 现有消息动画测试通过。

**验收：** 高频消息表面不再因动画配置引用变化重启动画。

---

### P0-9 hasCanvasDrawing 边界与扫描成本

**文件：** `src/pages/WorkspaceImageGeneration/utils.ts`

**现状：** `getImageData(0, 0, 0, 0)` 会抛 `IndexSizeError`；tainted canvas 会抛 `SecurityError`；4096×4096 每次扫描约 64MB。

**修改：**
1. `canvas.width <= 0 || canvas.height <= 0` 直接返回 `false`。
2. `getImageData` 包 try/catch；tainted canvas 记录 warning 并返回一个安全的兜底值（与调用方语义对齐）。
3. 大画布先按步长采样（例如每 4 像素取一个 alpha），发现非透明立即返回；全透明时再决定是否全量扫描。
4. 不改蒙版合成逻辑。

**验证：**
- 空画布返回 `false` 不抛错。
- 有绘制的普通画布返回 `true`。
- 大画布调用耗时明显下降。
- `useImageEditor` 现有测试通过。

**验收：** 空画布/异常画布不再中断保存流程，大图检查成本可控。

---

### P0-10 Markdown 预览加大小上限

**文件：** `src/components/ActionPanel/MarkdownFileRenderer.tsx`

**现状：** `fetch` 后直接 `response.text()`，没有 Content-Type 或体积检查；二进制/超大文件会整块进内存。

**修改：**
1. 定义文本预览上限（建议 2MB，和现有 Office 限制口径分开）。
2. 有 `Content-Length` 时在读 body 前拒绝超限。
3. 读取后按 UTF-8 字节数兜底校验。
4. 明确二进制 Content-Type 时给出友好错误；不强制要求 `text/*`，避免后端把 `.md` 标成 octet-stream 时误伤。
5. 错误复用现有 `resolveFetchError` 展示。

**验证：**
- 正常 Markdown 预览不变。
- 超限文件显示“文件过大”错误。
- 无 Content-Length 的大文件也能被读取后拦截。

**验收：** 文本预览不会再因超大响应卡死页面。

---

## P1：高频渲染和重复计算（10 项）

### P1-1 panelResolver 复用已解析结果

**文件：** `src/components/ActionPanel/panelResolver.ts`、`ActionPanel.tsx`、`useMsgTypes.ts`

**现状：** `ActionPanel` 已计算 `resultMap`、`toolResultText`，`useMsgTypes` 也解析过 `toolResult`，resolver 内部又调用 `resolveTaskResultMap` / `resolveTaskToolResult`，同一任务一次解析可走 3–4 遍嵌套。

**修改：**
1. 扩展 `ResolvePanelViewParams`，接收已解析的 `resultMap`、`toolResult`、`toolResultText`。
2. `ActionPanel` 把现有值传进去；`useMsgTypes` 提供 `toolResult`。
3. resolver 优先使用传入值，缺失时再回退解析，兼容测试和旧调用方。
4. 不改展示优先级。

**验证：**
- 现有 `fileContentRender.test.ts` 全部通过。
- 添加一个解析器 mock 计数测试，确认传入已解析值时不再重复调用。

**验收：** 每次面板解析的嵌套遍历次数下降。

---

### P1-2 清理 useConversationStream 的长期集合

**文件：** `src/components/ChatView/useConversationStream.ts`

**现状：** `releasedObservationsRef` 保存所有被释放的 AbortController；`turnSettledRefreshRef` 保存所有已结算 requestId，页面生命周期内不清理。

**修改：**
1. released controller 在 `handleError` / `handleClose` 确认属于已释放流后删除；或按 requestId 建表并在 `markFollowEnded` 清理。
2. `turnSettledRefreshRef` 按会话切换或运行结束清理；必要时设置容量上限，避免长会话无限增长。
3. 不改变去重和断线判断语义。

**验证：**
- 多次发送/切换会话后集合大小不持续增长。
- 重复 finished 仍只触发一次刷新。
- ChatView 现有测试通过。

**验收：** 长会话内存不再随运行次数线性增长。

---

### P1-3 App 只订阅 auth.status

**文件：** `src/App.tsx`

**现状：** `useAuth()` 返回 `status`、`accessToken`、`user`；根组件只用 `status`。token 刷新或 user 更新会让整个 `RouterProvider` 树重渲染。

**修改：**
1. 改用 `useAuthStore((state) => state.status)`。
2. 删除不再使用的 `useAuth` 导入。
3. 不动 `restoreAuthSession` 和骨架屏逻辑。

**验证：**
- 登录/初始化/匿名三态渲染不变。
- token 变化但 status 不变时根组件不重渲染。

**验收：** 根组件只跟登录状态变化。

---

### P1-4 useMragQuery 用 ref 读取问题文本

**文件：** `src/pages/WorkspaceMRag/useMragQuery.ts`

**现状：** `question` 在 `handleSubmitQuery` 依赖里，输入每个字符都会重建提交回调，影响下游 memo。

**修改：**
1. 增加 `questionRef`，用 effect 同步最新 `question`。
2. `handleSubmitQuery` 内用 `questionRef.current.trim()`。
3. 依赖数组移除 `question`，保留 `onCompleted`、`selectedKnowledgeBaseId`、`sessionId`、`toolBaseUrl`。
4. 不改提交校验和取消逻辑。

**验证：**
- 输入过程中回调引用稳定。
- 提交时使用最新输入内容。
- 空问题、未选知识库提示不变。

**验收：** 输入不再导致提交函数重建。

---

### P1-5 taskIdentity 只遍历一个任务来源

**文件：** `src/utils/chat/taskIdentity.ts`

**现状：** `walkChatTasks` 同时遍历 `chat.tasks` 和 `chat.multiAgent.tasks`。两者是同一批任务的派生副本和事实层，返回结果重复，遍历成本翻倍；`renderAgentTab` 还会按 chat 循环调用。

**修改：**
1. 优先遍历 `chat.multiAgent.tasks`（事实层）；为空时回退 `chat.tasks`。
2. 或保留双来源但按稳定身份去重，避免同一任务出现两次。
3. 不改 `findBestAgentTask` 的排序/优先级规则。

**验证：**
- 现有 taskIdentity 相关测试通过。
- 构造双来源相同任务的用例，确认返回无重复。
- 子 Agent 详情定位结果不变。

**验收：** 每个任务只遍历一次，查找结果不重复。

---

### P1-6 清理过期的 HITL resume 去重记录

**文件：** `src/utils/hitlResumeIntent.ts`

**现状：** `claimHitlResumeDispatch` 只写入不清理；每个不同的 `resumeRequestId` 永久驻留到页面卸载。

**修改：**
1. 在 claim 时顺手删除 `now - at >= RESUME_DISPATCH_TTL_MS` 的条目。
2. 或只在 Map 超过阈值时做一次全量清理，避免每次 claim 都全扫。
3. 保持 15 秒去重窗口和空 key 直接放行。

**验证：**
- TTL 内重复 claim 返回 false。
- 超过 TTL 后可再次 claim。
- 多次不同 key 后过期项被清理。

**验收：** 去重表大小有界。

---

### P1-7 homeState pending files 相同引用直接返回

**文件：** `src/pages/Home/homeState.ts`

**现状：** `setConversationPendingFiles` 无论文件是否变更都 `{ ...pendingFiles }`，相同引用也触发新 state。

**修改：**
1. `files` 非空且 `pendingFiles[sessionId] === files` 时返回原对象。
2. `files` 为空且 `sessionId` 不存在时也返回原对象。
3. 其他情况保持现有增删逻辑。

**验证：**
- 相同引用不触发新 state。
- 新增/清空/替换文件行为不变。

**验收：** 无变更时消费者不重渲染。

---

### P1-8 workspaceTabsModel 只规范化一次查询词

**文件：** `src/components/ActionView/workspaceTabsModel.ts`

**现状：** `rankTabSearch` 已 `trim`，但 `scoreTabSearch` 对每个条目再次 `trim().toLowerCase()`；每次按键 N 次重复。

**修改：**
1. 在 `rankTabSearch` 内计算一次 `normalizedQuery = query.trim().toLowerCase()`。
2. 新增内部 `scoreTabSearchNormalized(entry, normalizedQuery)`，或给 `scoreTabSearch` 增加可选已规范化参数。
3. 保留导出函数 `scoreTabSearch` 的现有行为，兼容测试。

**验证：**
- 现有搜索排序测试通过。
- 大小写、前后空格、空查询行为不变。

**验收：** 每个条目不再重复规范化查询词。

---

### P1-9 空白代码围栏不加载 shiki

**文件：** `src/components/Dialogue/markdown/codeHighlightPolicy.ts`

**现状：** `shouldTokenizeCode` 对空字符串/纯空白返回 true，消费方仍启动异步 tokenize 和 lazy import shiki。

**修改：**
1. 在流式检查后增加 `if (!code.trim()) return false;`。
2. 保持“已是 shiki HTML 不二次高亮”的规则。

**验证：**
- 空串、空格、换行返回 false。
- 正常代码、流式代码行为不变。
- 相关策略测试通过。

**验收：** 空白围栏不再进入高亮链路。

---

### P1-10 FileRenderer 去掉 forceSource 的重复请求

**文件：** `src/components/ActionPanel/FileRenderer.tsx`

**现状：** `forceSource` 不改变请求结果，却在 `refreshDeps` 里；切换源码/预览会重新 fetch 同一份文本。

**修改：**
1. `refreshDeps` 改为 `[fileUrl, missingReason]`。
2. `ready: shouldFetchText` 保持；切到源码模式仍能触发首次请求。
3. 不改 forceSource 下的渲染分支。

**验证：**
- 首次进入源码模式仍会请求内容。
- 在预览/源码之间切换不再重复请求。
- 文件 URL 变化仍重新请求。

**验收：** 模式切换不再产生多余网络请求。

---

## P2：低成本、值得顺手修（5 项）

### P2-1 ExecuteOutput 冻结只存长度

**文件：** `src/components/Dialogue/tools/ExecuteOutput.tsx`

**现状：** 用户上滚冻结时 `setFrozen(display)` 复制整段命令输出，大输出会双倍占用内存。

**修改：**
1. 把 `frozen: string | null` 改为 `frozenLength: number | null`。
2. `display = frozenLength === null ? text : text.slice(0, frozenLength)`。
3. 冻结时记录当前文本长度；文本被替换/变短时重置冻结，避免截取到错误内容。
4. 保持吸底、上滚冻结、回到底部恢复跟随三种行为。

**验证：**
- 上滚冻结后新输出不改变可见内容。
- 回到底部恢复跟随。
- 新输出替换旧内容时不会显示错误的前缀。

**验收：** 冻结行为不变，内存不再复制大文本。

---

### P2-2 CodeBlock 重新高亮时保留旧内容

**文件：** `src/components/ai-elements/code-block.tsx`

**现状：** effect 开始就 `setHtml("")`，每次 code/language 变化代码区先闪空。

**修改：**
1. 移除 effect 开头的 `setHtml("")`。
2. 首次高亮前保持空态；后续更新保留上一版 HTML，直到新结果返回。
3. 高亮失败时仍走纯文本 fallback。
4. 如需提示加载，可只加不占布局的淡入，不改变高度。

**验证：**
- 流式代码更新时不再闪空白。
- 首次渲染、错误 fallback 正常。
- 现有代码块测试通过。

**验收：** 高频代码更新视觉稳定。

---

### P2-3 ThinkingBlock 缓存摘要计算

**文件：** `src/components/Dialogue/ThinkingBlock.tsx`

**现状：** 折叠且流式时每次渲染都 `text.split("\n")` 反向扫描整段思考文本；时长文本也每次重算。

**修改：**
1. `durationText` 用 `useMemo`，依赖 `durationMs`、`durationLabel`、`streaming`。
2. `streamingSummary` 用 `useMemo`，依赖 `open`、`streaming`、`text`。
3. 不改变折叠/展开和流式动画。

**验证：**
- 现有 `ThinkingBlock.test.tsx` 全部通过。
- 长文本流式更新时摘要仍取最后一行。

**验收：** 非必要重渲染不再扫描整段思考文本。

---

### P2-4 GeneralInput 用 ref 绑定 textarea

**文件：** `src/components/GeneralInput/index.tsx`

**现状：** 无依赖数组的 effect 每次渲染都 `querySelector("textarea")` 刷新 ref。

**修改：**
1. 优先给 `PromptInputTextarea` 传 `ref={textareaRef}`（确认其底层 `Textarea` 透传 ref）。
2. 若底层不支持，改用 callback ref 或 `useLayoutEffect` 仅在挂载时查询一次。
3. 保留 `inputShellRef` 给其他查询使用。

**验证：**
- 首次挂载后 `textareaRef` 可用。
- 输入、聚焦、提交、prompt 插入行为不变。
- 现有 GeneralInput 测试通过。

**验收：** 每次按键不再做一次 DOM 查询。

---

### P2-5 reasoning Context value 缓存

**文件：** `src/components/ai-elements/reasoning.tsx`

**现状：** `ReasoningContext.Provider` 的 value 每次渲染新建对象，消费者即使 `memo` 也会全部重渲染。

**修改：**
1. `const contextValue = useMemo(() => ({ isStreaming, isOpen, setIsOpen, duration }), [isStreaming, isOpen, setIsOpen, duration]);`
2. Provider 使用 `contextValue`。
3. 不改变 Context 类型和消费者逻辑。

**验证：**
- 现有 Reasoning 测试通过。
- 流式更新时消费者仍能收到新状态。

**验收：** 无关字段变化不再导致 Context 消费者全部重渲染。

---

## 实施顺序与批次

| 批次 | 内容 | 预估 |
|------|------|------|
| P0 | 10 项，主链路卡顿/内存/网络 | 1 天 |
| P1 | 10 项，高频渲染/重复计算 | 0.5 天 |
| P2 | 5 项，低成本清理 | 0.5 天 |
| 验证 | 定向测试 + tsc + build + 手动场景 | 0.5 天 |

## 自动化验证

```bash
cd ui
pnpm exec vitest run \
  src/components/ActionPanel \
  src/components/ChatView \
  src/components/Dialogue \
  src/components/ai-elements \
  src/components/DataChat \
  src/lib/filePreview \
  src/lib/motion.ts \
  src/pages/WorkspaceImageGeneration \
  src/pages/WorkspaceMRag \
  src/pages/Home \
  src/utils
pnpm exec tsc --noEmit
pnpm build
pnpm test
```

基线：`pnpm test` 目前有 2 个与本轮无关的失败（GeneralInput“深度思考”文案、WorkspaceMRag 默认工具地址），不允许新增失败。

## 手动场景

1. 流式 HTML 预览不再每 token 闪烁；最终脚本、滚动、元素选择正常。
2. 拖动工作区分隔条时页面不卡顿，松手后宽度正确。
3. Mermaid 图和长代码块在父组件重渲染时不重复加载/闪空。
4. 虚拟列表滚动、跳转、切换会话时高度缓存正确。
5. 生图编辑器空画布、大画布保存不中断。
6. Markdown 预览打开超大/二进制文件时给出明确错误。
7. 输入框连续打字时拖拽上传仍稳定，提交使用最新问题。
8. 冻结命令输出后新输出不改变阅读位置，且内存不翻倍。

## 风险与缓解

| 风险 | 说明 | 缓解 |
|------|------|------|
| 拖拽宽度提交时机 | 改成松手提交可能影响折叠/沉浸切换 | 保留 ref 为唯一来源，提交前比较 state；手动回归三种模式 |
| HTML 节流 | 节流可能导致最后一帧丢失 | `isStreaming=false` 或卸载时强制 flush |
| Canvas 采样 | 步长采样可能漏掉极细线条 | 仅大画布启用；必要时回退全量扫描 |
| 冻结长度截取 | 文本被替换后长度语义失效 | 检测文本变短/替换时重置冻结 |
| Context/memo 改动 | 依赖遗漏会导致不更新 | 保留现有测试，补引用稳定性断言 |
| 解析器透传 | 旧调用方不传新参数 | 参数可选，缺失时保留原解析回退 |

## 完成标准

- [ ] 25 项全部实施并有对应测试或手动验证记录。
- [ ] 不新增依赖，不改变视觉 token。
- [ ] `tsc --noEmit`、`pnpm build` 通过。
- [ ] `pnpm test` 无新增失败（允许现有 2 个基线失败）。
- [ ] 手动场景通过，无交互/视觉回归。
