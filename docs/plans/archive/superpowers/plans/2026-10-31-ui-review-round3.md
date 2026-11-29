# UI 代码审查修复计划（第三轮，20 项候选）

> **For agentic workers:** 本文件是待用户审核的候选清单，审核通过后再执行。实现时按批次推进，每完成一项跑定向测试。

**Goal:** 从 Open Code Review（OCR）UI 会话剩余的 2066 条发现中，筛出 20 条**已核实、当前代码仍存在**的安全与正确性问题，给出可直接执行的修复方案；不包含上一轮性能计划的 20 项，也不重复已修复内容。

**来源:** `~/.opencodereview/sessions/D_Java Code-ai-agent-Cute-agent-ui/27df2d27-6254-45bf-920b-998b91176566.jsonl`

**筛选原则:**
1. 只取 `src/` 下仍在运行的 UI 代码；`.shadcn-backup/`、`scripts/`、构建配置类发现本轮不动。
2. 每条都对照当前源码核实过，排除已修复、误报和依赖升级类问题（见「已排除」）。
3. 优先安全（XSS / 凭据泄漏 / 协议校验）与会造成错误渲染、错误状态写入的正确性问题。
4. 不新增依赖；不改变现有视觉 token；不做推测性重构。

---

## 审核清单（20 项）

| # | 批次 | 位置 | 问题摘要 | 严重度 | 改动量 |
|---|------|------|---------|--------|--------|
| A1 | 安全 | `src/components/genui/genUiActionBus.ts` | `navigate` 未校验协议；`isSafeHref` 可被控制字符绕过；`patch_ui` 不校验 op/path | critical | 中 |
| A2 | 安全 | `HTMLRenderer.tsx` / `ActionPanel.tsx` / `DesktopPreviewPanel.tsx` | 模型 HTML 与桌面流 iframe 的 sandbox / URL 校验不足 | high | 中 |
| A3 | 安全 | `src/utils/utils.ts` / `SearchListRenderer.tsx` | `downloadFile` / `jumpUrl` 接受 `javascript:` 等任意协议 | high | 小 |
| A4 | 安全 | `src/components/DataChat/chartConfig.ts` | ECharts tooltip 字符串拼接后端字段，存在 HTML 注入 | high | 小 |
| A5 | 安全 | `src/lib/promptContexts/webElementContext.ts` | 页面标题/URL 未去换行，围栏内容可提前闭合围栏 | high | 小 |
| A6 | 安全 | `src/lib/webElementPicker/pickerScript.ts` | 克隆根节点自身未清理，input/textarea 值会写进 htmlExcerpt | high | 小 |
| A7 | 安全 | `src/utils/request.ts` | 错误日志打印完整 AxiosError，会带出 Authorization 头 | high | 小 |
| A8 | 安全 | `src/router/routes.ts` | `normalizeReturnUrl` 仅字符串前缀判断，存在开放重定向绕过 | high | 小 |
| B1 | 正确性 | `src/components/ChatView/streamState.ts` | `multiAgent?.tasks \|\| chat.tasks` 空数组为真，chat.tasks 中的 HITL 卡不可见 | high | 小 |
| B2 | 正确性 | `src/components/ChatView/streamState.ts` | `deep_search` 的 `extend` 阶段无条件视为进行中，结束后 spinner 不停 | high | 一行 |
| B3 | 正确性 | `src/components/ChatView/useConversationStream.ts` | `releaseLiveObservation` 未清 `activeRequestIdRef`，停止/注入可能指向已中止 run | high | 小 |
| B4 | 正确性 | `src/components/ChatView/index.tsx` | DataAgent SSE 无 AbortSignal、事件未校验会话，切会话后仍写旧草稿 | high | 中 |
| C1 | 正确性 | `src/components/DataChat/querySummary.ts` | 后端 key 直接 `new RegExp`，特殊字符会崩溃或误替换 | high | 小 |
| C2 | 正确性 | `src/components/ActionView/workspaceFiles.ts` | 注释说后写覆盖，实际先写保留，流式刷新拿到旧 task | high | 一行 |
| C3 | 正确性 | `src/components/DataChat/index.tsx` | 图表类型只初始化一次，流式数据到齐后仍停留在 table | high | 小 |
| C4 | 正确性 | `src/components/ActionPanel/TableRenderer.tsx` | 带 query 的 xlsx URL 扩展名识别失败，被当 CSV 读取 | high | 小 |
| D1 | 正确性 | `src/components/ActionPanel/MarkdownCodeBlock.tsx` | 单行无语言代码围栏被渲染成行内代码 | high | 小 |
| D2 | 正确性 | `src/components/ActionPanel/WordRenderer.tsx` | 切换文件时忽略 loading，旧文档/旧错误残留，且请求不可取消 | high | 中 |
| D3 | 正确性 | `src/components/ActionPanel/codeViewer/PatchViewer.tsx` | 缺错误边界；大 patch 截断标记原样显示给用户 | high | 小 |
| D4 | 正确性 | `src/components/ActionPanel/codeViewer/CodeViewer.tsx` | 切换文件后评论草稿不重置，会绑定到新文件错误行号 | high | 小 |

---

## 全局约束

1. 只改上述问题相关代码；不顺手重构相邻逻辑，不调整视觉 token。
2. 不新增依赖；URL 校验、HTML 转义用语言原生能力实现。
3. 复用已有能力：错误边界用 `PreviewErrorBoundary`；URL 归一化优先用 `new URL`。
4. 新增公共小工具只做一件事；确认 3 处以上复用才抽模块（本轮 `safeUrl` 满足）。
5. 每项补最小回归测试；纯函数直接测，组件用现有 Vitest 环境。
6. 不修改 OCR 会话文件；本轮只改源码与测试。

---

## 批次 A：安全（8 项）

### A1. GenUI 动作分发校验

**Files:** `src/components/genui/genUiActionBus.ts`、`genUiActionBus.test.ts`、新增 `src/lib/safeUrl.ts`（若 A2/A3 共用则本项创建）

**问题证据（当前代码）:**
- `isSafeHref` 只 `trim().toLowerCase()` 后判断前缀；`"java\tscript:..."`、前导控制字符等可绕过。
- `navigate` 分支直接 `window.location.href = action.payload.route`，无任何协议/同源校验。
- `patch_ui` 只检查 `op`/`path` 键存在，未校验类型、op 白名单和危险路径。

**修复:**
1. 新增 `src/lib/safeUrl.ts`：
   ```ts
   const CONTROL_CHARS = /[\u0000-\u001f\u007f-\u009f]/;

   export function isSafeHttpUrl(value: unknown): value is string {
     if (typeof value !== "string") return false;
     const text = value.trim();
     if (!text || CONTROL_CHARS.test(text)) return false;
     try {
       const url = new URL(text, window.location.origin);
       return url.protocol === "http:" || url.protocol === "https:";
     } catch {
       return false;
     }
   }

   export function isSameOriginPath(value: unknown): value is string {
     if (typeof value !== "string") return false;
     const text = value.trim();
     if (!text || !text.startsWith("/") || CONTROL_CHARS.test(text)) return false;
     try {
       return new URL(text, window.location.origin).origin === window.location.origin;
     } catch {
       return false;
     }
   }
   ```
2. `open_url`：`isSafeHttpUrl(url)` 或 `mailto:` 显式放行；其余返回 `null`。
3. `navigate`：只接受 `isSameOriginPath(route)`，拒绝 `javascript:`/`data:`/协议相对 `//evil`。
4. `patch_ui`：op 限 `add|remove|replace|move|copy|test`；path 必须是字符串且以 `/` 开头，拒绝包含 `__proto__` / `constructor` / `prototype` 的段；不合法整条 action 返回 `null`。

**测试:** 现有 `genUiActionBus.test.ts` 补：`java\tscript:`、前导空格+控制字符、`//evil.com`、`data:text/html`、`/ok` 通过；非法 op/path 被拒。

**验收:** 合法站内导航与 http(s) 外链行为不变；上述恶意输入全部变成 `invalid`。

---

### A2. iframe 沙箱与桌面预览 URL 收敛

**Files:** `src/components/ActionPanel/HTMLRenderer.tsx`、`src/components/ActionPanel/ActionPanel.tsx`、`src/components/ActionView/DesktopPreviewPanel.tsx`

**问题证据:**
- `HTMLRenderer` 对模型生成的 `srcDoc` 使用 `sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-popups-to-escape-sandbox"`：脚本 + 同源 + 弹窗可逃逸沙箱。
- `ActionPanel` 的 `desktop_control` 分支与 `DesktopPreviewPanel` 把工具返回的 `streamUrl` 直接作为 `iframe src` / `<a href>`，未校验协议，iframe 也没有 sandbox。

**修复:**
1. `HTMLRenderer`：移除 `allow-popups-to-escape-sandbox`（保留 `allow-popups`），防止新窗口脱离沙箱。`allow-same-origin` 暂时保留 —— 元素选择器依赖同源 `contentDocument` 注入，直接移除会破坏功能；在代码注释里写清这个取舍。
2. `ActionPanel` / `DesktopPreviewPanel`：用 `isSafeHttpUrl` 校验 `streamUrl`；非法时不渲染 iframe/anchor，降级为现有提示卡。
3. 两处桌面 iframe 补 `sandbox="allow-scripts allow-same-origin allow-forms allow-popups allow-downloads"`，保留 `allow="clipboard-read; clipboard-write"`。

**测试/验证:** 合法 http(s) 桌面流正常；`javascript:`/`data:` 流显示降级提示；HTML 预览的脚本与元素选择功能不变。

---

### A3. 下载与跳转统一 URL 校验

**Files:** `src/utils/utils.ts`、`src/components/ActionPanel/SearchListRenderer.tsx`、`src/utils/utils.test.ts`（已有则补）

**问题证据:** `downloadFile` 直接把 URL 赋给 `<a href>` 并 `click()`；`jumpUrl` 直接 `window.open`；`SearchListRenderer` 的搜索结果 URL 未校验。`javascript:` 值会被执行。

**修复:**
1. `downloadFile` 入口校验：仅允许 `http:` / `https:` / `blob:` / 站内相对路径；`data:` 仅在带 `download` 属性时允许（保持现有 data URL 下载不回归），拒绝 `javascript:` / `vbscript:` / `file:`。
2. `jumpUrl` 入口校验：仅允许 `http:` / `https:` / 站内相对路径。
3. `SearchListRenderer` 在渲染可点击态前用 `isSafeHttpUrl` 判断；非法 URL 退化为不可点击文本。
4. 其余 `DocumentFallback` / `MarkdownFileRenderer` / `PdfRenderer` / `SvgFileRenderer` / `WordRenderer` 无需逐处改，统一由 `downloadFile` 兜底。

**测试:** `downloadFile` 对 `javascript:` 不创建 anchor；`jumpUrl` 对 `javascript:` 不调用 `window.open`；合法相对路径与 https 保持可用。

**验收:** 正常下载/搜索跳转不变，恶意协议被静默拒绝。

---

### A4. ECharts tooltip 转义

**Files:** `src/components/DataChat/chartConfig.ts`

**问题证据:** `buildAxisTooltip` 与 pie formatter 用模板字符串拼接 `series.name`、`series.seriesName`、`series.data.showValue`、`series.percent`，ECharts 按 HTML 渲染 tooltip。

**修复:**
1. 增加本文件内 `escapeHtml(value: unknown)`：`String(value).replace(/[&<>"']/g, ...)`。
2. 所有进入 tooltip HTML 的动态文本（含 `series.color` 插入 style 的部分）先转义。
3. 不动数值格式化逻辑。

**测试:** 构造 `seriesName: '<img src=x onerror=alert(1)>'`，断言 formatter 输出包含 `&lt;img` 且不含原始 `<img`。

**验收:** 正常 tooltip 文案不变；标签/数值中的 HTML 被当文本显示。

---

### A5. 网页元素上下文提示注入加固

**Files:** `src/lib/promptContexts/webElementContext.ts`、对应测试

**问题证据:** `buildWebElementMarkdown` 中 `URL: ${payload.pageUrl}`、`Title: ${payload.pageTitle}`、`Tag: ${payload.tagName}` 未处理换行；`text` / `nearbyText` / `htmlExcerpt` 用固定三反引号围栏，内容含 ``` 会提前闭合，后续文本可伪造 `## Element` 段。

**修复:**
1. `URL` / `Title` / `Tag` 走统一的 `singleLine(value)`：把 `\r?\n` 换成空格并截断。
2. 围栏改为动态长度：取内容中最长连续反引号 run，围栏长度 `Math.max(3, longest + 1)`。
3. 保持现有字段顺序与文案。

**测试:** 标题含换行不产生第二段；`text` 含 ``` 时围栏不闭合；最长反引号 run 计算正确。

---

### A6. 元素选择器根节点脱敏

**Files:** `src/lib/webElementPicker/pickerScript.ts`

**问题证据:** `getHtmlExcerpt` 只对 `clone.querySelectorAll("input, textarea")` 清理；当选中的元素本身就是 `<input>` / `<textarea>`（尤其密码框），值仍会出现在 `outerHTML`。

**修复:**
1. 抽出 `sanitizeFormControl(node: Element)`，先对 `clone` 自身调用，再对后代调用。
2. `<input>` 去 `value`；`<textarea>` 清空 textContent；`<script>/<style>/<noscript>/<template>` 根节点整体替换为空（或返回空 excerpt）。
3. 不改变选择器命中逻辑。

**测试:** 选中 `<input type="password" value="secret">` 时 excerpt 不含 `secret`；选中 textarea 时不含原文本。

---

### A7. 请求错误日志脱敏

**Files:** `src/utils/request.ts`

**问题证据:** `console.error('请求错误:', error)` / `console.error('响应错误:', error)` 打印整个 AxiosError；`error.config.headers` 内含 `Authorization: Bearer ...`，`error.response.data` 可能含用户数据。

**修复:**
1. 只记录 `method`、`url`、`status`、`error.message`；不打印 config/headers/response body。
2. 保留现有 toast 与 401 重试逻辑不变。

**测试:** 无现成测试则手动构造失败请求，确认控制台无 token。

---

### A8. 登录 returnUrl 同源校验

**Files:** `src/router/routes.ts`、`routes.test.ts`（新建）

**问题证据:** `normalizeReturnUrl` 只拒绝字面 `//` 与反斜杠；`/%09/evil.com`、`/%0A/evil.com` 等控制字符变体可通过，浏览器解析后可能变成 `//evil.com`。

**修复:**
```ts
export function normalizeReturnUrl(value: string | null | undefined) {
  if (!value || CONTROL_CHARS.test(value)) return ROUTES.HOME;
  try {
    const url = new URL(value, window.location.origin);
    if (url.origin !== window.location.origin) return ROUTES.HOME;
    return `${url.pathname}${url.search}${url.hash}` || ROUTES.HOME;
  } catch {
    return ROUTES.HOME;
  }
}
```
- 同时拒绝 `javascript:` 等非 http(s) 协议（`new URL` 解析后 origin 为 `null`）。
- 保持 `buildLoginPath` 输出格式不变。

**测试:** `/%09/evil.com`、`/%0A/evil.com`、`//evil.com`、`https://evil.com` 都回首页；`/session/1?x=1` 原样保留。

---

## 批次 B：流式与会话状态（4 项）

### B1. HITL 待办卡来源合并

**Files:** `src/components/ChatView/streamState.ts`、`streamState.test.ts`

**问题证据:**
```ts
const groups = chat.multiAgent?.tasks || chat.tasks || [];
```
`multiAgent.tasks` 是必填数组，空数组为真，导致只存在于 `chat.tasks` 的 pending HITL 卡不可见；且只遍历直接 group，不递归 `children`。

**修复:**
1. 合并两个来源：`const groups = [...(chat.multiAgent?.tasks || []), ...(chat.tasks || [])]`。
2. 遍历时同时检查 `tool.children`（递归），与 `hitlDockModel.flattenCandidateTasks` 的覆盖范围对齐。
3. 不改 `applyWaitingUserInputState` 的对外行为。

**测试:** 构造 `multiAgent.tasks = []`、`chat.tasks` 内含 pending `plan_approval` → `true`；嵌套 children 中的 pending 卡 → `true`。

---

### B2. DeepSearch extend 阶段收口

**Files:** `src/components/ChatView/streamState.ts`、`streamState.test.ts`

**问题证据:** `isTimelineToolActive` 中 `if (stage === "extend") return true;` 早于任何 finality 判断。

**修复:** 改为 `return !isTaskFinal(tool);`，与 search/report 分支一致。

**测试:** `deep_search` + `messageType: "extend"` + `finish: true` → `false`；未 finish → `true`。

---

### B3. 释放观察流时清理 activeRequestId

**Files:** `src/components/ChatView/useConversationStream.ts`

**问题证据:** `releaseLiveObservation` 删除 live 条目并清 `streamAbortControllerRef`，但不清 `activeRequestIdRef`；`resolveActiveRequestId` 会优先返回这个过期 id，导致 `stopActiveRun` / `injectActiveRun` 打到已中止的 run。

**修复:** 在 `releaseLiveObservation` 中，当 `conversationRef.current.id === conversationId` 且 `activeRequestIdRef.current === entry.requestId` 时置 `null`（与 `unbindLiveStream` 一致）。

**验证:** 定向跑 ChatView 相关测试；手动场景：运行中停止 → 再停止/注入应提示无活动 run，而不是请求旧 run。

---

### B4. DataAgent SSE 可取消 + 会话隔离

**Files:** `src/components/ChatView/index.tsx`

**问题证据:** `sendDataMessage` 调用 `querySSE` 未传 `signal`；`handleMessage` 未校验 `conversationId`，切会话后旧流继续 `commit` 旧草稿。

**修复:**
1. 组件内新增 `dataStreamAbortRef = useRef<AbortController | null>(null)`。
2. `sendDataMessage` 开头 abort 上一个流并创建新 `AbortController`，把 `signal` 传给 `querySSE`。
3. `handleMessage` 开头加 `if (conversationRef.current.id !== conversationId) return;`。
4. `useEffect(() => () => dataStreamAbortRef.current?.abort(), [])`；并在 `conversation.id` 变化时 abort（可并入现有 `[conversation.id]` effect）。

**验证:** 切换会话后 Network 面板旧 SSE 请求进入 cancelled；旧流不再写当前会话。

---

## 批次 C：数据与工作区模型（4 项）

### C1. 查询摘要正则转义

**Files:** `src/components/DataChat/querySummary.ts`、新增 `querySummary.test.ts`

**问题证据:** `const regExp = new RegExp(key, "g")`，key 来自后端 `overwriteSource`；`a.b`、`(` 等会误匹配或抛 `SyntaxError`；替换串里的 `$&` 会被解释。

**修复:**
1. `const safeKey = key.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")`。
2. 用替换函数：`formula.replace(new RegExp(safeKey, "g"), () => ` ${overwriteSource[key]} `)`，避免 `$` 语义。
3. 空 key 直接跳过。

**测试:** key `a.b` 只替换字面量；key `(` 不抛错；替换值含 `$&` 原样输出。

---

### C2. 工作区文件保留较新 task

**Files:** `src/components/ActionView/workspaceFiles.ts`、`workspaceFiles.test.ts`

**问题证据:** `collectWorkspaceFiles` 注释写「后写覆盖」，但循环里 `if (!key || seen.has(key)) continue;` 先写者获胜；会话历史旧的 task 会挡住实时刷新。

**修复:** 去掉 `seen.has(key)` 判断，保留 `if (!key) continue;`，始终 `seen.set(key, ...)`；`Map` 保持首次插入顺序，值更新为较新 task。

**测试:** 同一文件先旧 task、后新 task → 结果 `task`/`messageTime` 为新值；顺序不变。

---

### C3. 图表类型跟随数据

**Files:** `src/components/DataChat/index.tsx`

**问题证据:** `useState(resolveChartType(chartCfg))` 只在首次渲染求值；流式第一帧通常无 `dimCols`/`measureCols`，得到 `"table"` 后永久传回 `chartSuggest`，数据到齐也不切图。

**修复:**
```ts
const [typeOverride, setTypeOverride] = useState<string | null>(null);
const currentType = typeOverride ?? resolveChartType(chartCfg);
```
`TypeBar.onChange` 改为 `setTypeOverride`；传给 `buildChartConfig` 的 `chartSuggest` 仍用 `currentType`。用户手动选择后保持其选择。

**测试:** 首帧空配置 → `table`；补全数据后未手动选择 → 自动变图；手动选择后再更新数据 → 保持用户选择。

---

### C4. 表格扩展名识别

**Files:** `src/components/ActionPanel/TableRenderer.tsx`、新增纯函数测试（可放 `TableRenderer.helpers.test.ts` 或在文件内导出）

**问题证据:** `const ext = (fileName || fileUrl).split(".").pop()`；`report.xlsx?token=abc` 得到 `xlsx?token=abc`，不在 `EXCEL_EXTENSIONS`，按 CSV 读取。

**修复:**
1. 抽 `resolveTableExtension(fileName, fileUrl): string`：优先用 fileName，否则取 URL 的 pathname（`new URL` 或去掉 `?#` 后取 basename）；只取最后一个 `.` 后的段；无扩展名返回 `""`。
2. `fileType` 逻辑改为 `mode || (ext && EXCEL_EXTENSIONS.has(ext) ? "excel" : "csv")` 不变。

**测试:** `report.xlsx?token=1`、`/api/download/123` + fileName `report.xlsx`、无扩展名 URL 三种情况。

---

## 批次 D：预览与代码评论（4 项）

### D1. 单行无语言代码围栏

**Files:** `src/components/ActionPanel/MarkdownCodeBlock.tsx`、新增测试

**问题证据:** 无 language 时只有 `trimmed.includes("\n")` 才走代码块；` ```\nnpm install\n``` ` 被渲染成 `kimi-inline-code`。

**修复:** `isBlock` 为真且没有 language 时，直接 `<KimiCodeFence code={trimmed} language="text" />`，不再用换行判断。

**测试:** 单行无语言 fence 渲染 `KimiCodeFence`；行内 `<code>` 仍走 inline chip；空 fence 不崩。

---

### D2. Word 预览加载态与取消

**Files:** `src/components/ActionPanel/WordRenderer.tsx`

**问题证据:** `useRequest` 解构只取 `data`/`error`；`refreshDeps` 切换 URL 时旧 `buffer` 仍渲染，且 fetch 无 AbortController。

**修复:**
1. 解构 `loading`；`loading` 时优先渲染 Loading（与 PdfRenderer 一致）。
2. 增加 `abortRef`，service 开头 abort 上一个、创建新 controller、`fetch(url, { signal })`；卸载时 abort。
3. 保持 `refreshDeps: [resolvedUrl, missingReason]` 不变。

**测试:** 现有 Word 相关测试通过；手动切两个 docx 不闪旧文档。

---

### D3. Patch 预览错误边界与截断标记

**Files:** `src/components/ActionPanel/codeViewer/PatchViewer.tsx`

**问题证据:**
- `Suspense` 只处理 pending，不捕获 `LazyPatchDiff` 加载失败或解析异常。
- `PatchPlainTextFallback` 用 `getLightweightDiffLineParts` 逐行渲染，超过 800 行时内部的 `\ __CUTE_DIFF_TRUNCATED__:N` 会原样显示。

**修复:**
1. 用 `PreviewErrorBoundary` 包住 `Suspense`，`fallback` 指向 `PatchPlainTextFallback`，`resetKey` 用 patch 的稳定标识（长度 + 前后片段即可）。
2. `PatchPlainTextFallback` 改用 `parseLightweightDiffRows`，`kind === "omitted"` 渲染「已省略 N 行」（复用 `kimi-diff-omitted` 样式）。
3. 不改动高亮路径。

**测试:** 大 patch 降级视图不出现 `__CUTE_DIFF_TRUNCATED__`；模拟 `LazyPatchDiff` 抛错时降级为纯文本而非整面板崩溃。

---

### D4. 代码评论草稿跨文件重置

**Files:** `src/components/ActionPanel/codeViewer/CodeViewer.tsx`

**问题证据:** `activeDraftRange` / `draftText` 存在 `CodeViewer` 内，内部 `File` 用 `key={file.cacheKey}` 重挂，但草稿 state 不会随文件切换清空。

**修复:** 增加 effect：
```ts
useEffect(() => {
  setActiveDraftRange(null);
  setDraftText("");
}, [file.cacheKey]);
```
放在现有 effects 之后，保持 hook 顺序稳定。

**测试:** 切文件后草稿区为空；同文件内容更新（cacheKey 不变）不清草稿。

---

## 已排除（核实后不处理）

| 发现 | 排除原因 |
|------|---------|
| `ImageRenderer` 的 `max-w-[calc(100%-24px)]` | 误报：Tailwind 会把 `100%-24px` 规范化为 `calc(100% - 24px)`，构建产物已确认有效 |
| `GenerationConfig` 持久化 API key | 已修复：类型已无 `apiKey`/`baseUrl`，`loadStoredConfig` 显式挑字段 |
| `chartConfig` 的 `new Function` 注入 | 误报为安全注入：`dataFormat` 来自仓库内静态 `chartPresets.ts`，非后端输入；仅剩性能问题，本轮不动 |
| `XlsxSheetTabs` 的 `item().focus()` | 误报：tab 全部由同一 `tabs` 数组渲染，`nextTabIndex` 必然存在 |
| `workspaceTabKey` 的 file tab 无 key | 当前没有调用方创建 `kind: "file"` 的 tab，属潜在类型问题，暂不动 |
| `.shadcn-backup/**`、`scripts/**`、`vite.config.ts` | 备份/开发工具/构建配置，不在本轮运行时代码范围 |
| `xlsx@0.18.5` CVE | 需要更换依赖发行渠道，属依赖升级，不在本轮 |
| `HTMLRenderer` 完全移除 `allow-same-origin` | 会破坏「选择网页元素」功能；本轮只移除 `allow-popups-to-escape-sandbox`，彻底隔离需单独立项 |
| `openui` 生成组件、`map` 组件 | 由 openui 生成脚本维护，手改会被覆盖，不在本轮 |

## 备选（如想替换上面某项）

1. `src/components/DataChat/Chart.tsx`：`option` 变空时只把状态置 idle，旧 ECharts 实例仍渲染旧图；应 `clear()/dispose()`。
2. `src/components/ActionView/FilePreview.tsx`：reset effect 依赖 task 对象引用，流式更新会重置用户翻页；应依赖稳定任务身份。
3. `src/components/ActionView/ActionView.tsx`：`closeTab` 在 `setOpenTabs` updater 内调用 `setSelectedKey`，StrictMode 下可能重复执行；应把计算提到 updater 外。
4. `src/components/ChatView/PlanComposerBar.tsx`：清空编辑框后 `canApprove` 回退到原计划，仍可提交空计划；应按 `editedPlan` 自身是否为空校验。
5. `src/components/ChatView/useConversationStream.ts`：`resumeHitlRun` 缺 `readOnly` 保护且用前台会话绑定 resume 事件；后台会话的恢复事件可能写错会话。

---

## 验证计划

### 自动化

```bash
cd ui
pnpm exec vitest run src/lib/safeUrl.test.ts \
  src/components/genui/genUiActionBus.test.ts \
  src/components/DataChat \
  src/lib/promptContexts \
  src/lib/webElementPicker \
  src/components/ChatView \
  src/components/ActionView \
  src/components/ActionPanel \
  src/router
pnpm exec tsc --noEmit
pnpm build
pnpm test
```

- 新增纯函数测试全绿。
- `pnpm test` 现有基线：2 个与本轮无关的失败（GeneralInput 思考按钮文案、WorkspaceMRag 默认工具地址），不允许新增失败。

### 手动场景

1. GenUI 卡片点击 `navigate` 到站内路由正常；构造 `javascript:` 路线被拒绝。
2. 打开 HTML 文件预览，脚本与元素选择正常；桌面预览正常，非法 streamUrl 显示降级提示。
3. 搜索结果正常打开；下载按钮正常，`javascript:` 链接不执行。
4. 数据对话 tooltip 中带尖括号的字段按文本显示。
5. 选择含密码框/文本域的网页元素，加入聊天的 HTML 摘要不含输入值。
6. 断网/切会话时 DataAgent 旧请求进入 cancelled，新会话不出现旧答案。
7. 流式数据从空到齐后图表类型自动从表格切到图形；手动切类型后保持。
8. 打开大 patch 预览，截断提示为「已省略 N 行」；切换文件后代码评论草稿清空。

## 风险与回滚

| 风险 | 说明 | 缓解 |
|------|------|------|
| URL 白名单误伤 | 现有合法 `mailto:`/`blob:`/相对路径被拦截 | 按用途分别允许：外链 http(s)/mailto，下载 http(s)/blob/相对，跳转 http(s)/相对 |
| HTML 沙箱取舍 | 移除 `allow-same-origin` 会破坏取色器，本轮只移除弹窗逃逸 | 保留同源并注释说明；彻底隔离另立项 |
| 流清理改动 | B3/B4 涉及流生命周期 | 只加 abort/清理，不改事件合并逻辑；定向跑 ChatView 测试 |
| 图表类型派生 | C3 会让流式中途切换图表 | 保留用户手动覆盖；仅未选择时跟随数据 |
| 正则转义 | 含正则语法的 key 行为改变（从误匹配变字面量） | 属修复目标；补测试锁定 |

回滚粒度：每个 Task 独立 commit；出现回归只回滚对应 Task。

## 执行顺序与预估

| 批次 | 内容 | 预估 |
|------|------|------|
| A | 安全 8 项 | 1 天 |
| B | 流式/会话 4 项 | 0.5 天 |
| C | 数据模型 4 项 | 0.5 天 |
| D | 预览/评论 4 项 | 0.5 天 |
| 验证 | 自动化 + 手动 | 0.5 天 |

## 完成标准

- [ ] 用户从 20 项中确认最终处理范围（可替换为备选项）。
- [ ] 确认项全部修复并有回归测试。
- [ ] `tsc --noEmit`、`pnpm build` 通过。
- [ ] `pnpm test` 无新增失败。
- [ ] 手动场景通过，无视觉/交互回归，无新增依赖。
