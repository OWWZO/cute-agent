# 031 — 编辑工具 diff 对齐 ZCode：后端产出 patch + 右侧换 PatchDiff

> **状态：已执行完毕（T1–T5 全部落地）**
>
> 用户未逐条答复 §6 的 6 个决策，按文档内的推荐默认值执行：
> ① unified diff **字符串** ② 只做 `workspace_edit`（write 留 follow-up）
> ③ 内联行号**不跟**真实行号 ④ 上下文 **3 行** ⑤ `diff` 照旧进 LLM 上下文
> ⑥ 「查看源码」不做，拆独立计划。
>
> 验证：`tsc -b` exit 0；后端 `UnifiedDiffBuilderTest` 9/9、`WorkspaceEditToolTest` 6/6；
> 前端全量 **791 passed / 2 failed**（失败的两个是既有基线 `GeneralInput`、`WorkspaceMRag utils`）；
> `vite build` 通过（1m41s）；eslint 逐文件对照 HEAD 判定增量 **净增 0**。
>
> 执行期发现并处理的两个额外问题：
> - **截断说明行不能裸挂在 hunk 之外** —— `@pierre/diffs` 的 `parsePatchFiles` 会报
>   `hunk line count mismatch` 并把整个 hunk 丢掉（已实测）。改为挂在最后一条 hunk 内部的
>   context 行并同步加计数。
> - **裸 `@@` 的 patch 不能喂给 `PatchDiff`** —— 前端 LCS 回退（历史会话）产出的是没有行号区间的
>   `@@`，`parsePatchFiles` 会得到 `hunks: 0`。因此 `ToolPreviewPanel` 先用
>   `isPatchDiffCompatible()` 判定，不兼容时退回原 `DiffCodeFence`。

---

## 0. 问题：截图里的「上下文 + 真实行号」，本仓库拿不到

用户贴的 ZCode 截图（50 行文件，第 47/48 行被改）：

| 截图元素 | 含义 |
|---|---|
| 44 / 45 / 46 灰底 | hunk 的**上文 3 行上下文** |
| 47 / 48 红底 | 被删除的旧内容 |
| 47 / 48 绿底 | 新增的内容 |
| 49 / 50 灰底 | 下文上下文（文件只有 50 行，所以只剩 2 行） |
| 行号 44–50 | **文件真实行号**，不是渲染序号 |
| 右上「查看源码」 | 打开该文件的**完整源码**（`codeViewer.openSourcePreview`） |
| 底部横向滚动条 | 非换行模式下的横向滚动 |

### 0.1 ZCode 的上下文与行号从哪来

`ToolCallBlocks/fileSummaries.ts:40` `readDisplayStructuredPatch()`：

```ts
const structuredPatch = display.structuredPatch;   // 来自 rawOutput.display
// 读 { oldStart, oldLines, newStart, newLines, lines }
hunks.push(`@@ -${oldStart},${oldLines} +${newStart},${newLines} @@`);
hunks.push(...lines);
```

→ **后端 agent 直接给的结构化 patch**，前端只是重建成 unified diff 字符串。
所以 `@@ -44,7 +44,7 @@` 里的行号是文件真实行号，上下文行是后端给的。

右侧 diff 视图 = `@pierre/diffs` 的 `PatchDiff`（unified，非 side-by-side）。

### 0.2 本仓库的缺口

| 层 | ZCode | 本仓库 |
|---|---|---|
| 后端 edit 返回 | `rawOutput.display.structuredPatch`（hunk 行号 + 上下文） | `{path, replacements, charsBefore, charsAfter}` —— **无 diff / 无行号 / 无上下文** |
| patch 来源 | 后端 | 前端 `toolDiff.ts` `buildEditDiffCode()` 用 `old_string`/`new_string` 做 LCS |
| 上下文行 | 3 行（标准 unified diff） | **通常为 0**（只有两个片段内部恰好相同的行） |
| 行号 | 文件真实行号 | 渲染序号 `index + 1` |
| 右侧渲染 | `@pierre/diffs` `PatchDiff` | `DiffCodeFence`（markdown 代码围栏样式，带 `+/-` 记号列） |

后端现状（`WorkspaceEditTool.java:140-145`）：

```java
Map<String, Object> data = new LinkedHashMap<>();
data.put("path", toAgentPath(filePath));
data.put("replacements", replaceAll ? occurrences : 1);
data.put("charsBefore", original.length());
data.put("charsAfter", updated.length());
return okResult(data);
```

对照 `WorkspaceReadTool.java:118-124`（返回 `type / startLine / endLine / numLines / totalLines / content / truncated`），edit 这边明显缺一层。

**结论：这三条纯前端补不了**（前端没有按绝对路径读文件的接口，见 `toolPreviewSource.ts` 注释「决策点 B」）。必须后端补数据。

---

## 1. 目标一：后端产出 unified diff（T1）

### 1.1 字段设计

在 `WorkspaceEditTool` 的返回 `data` 里新增一个字段：

```json
{
  "path": "skills/.../tool-demo-50-lines.txt",
  "replacements": 1,
  "charsBefore": 1234,
  "charsAfter": 1240,
  "diff": "--- a/tool-demo-50-lines.txt\n+++ b/tool-demo-50-lines.txt\n@@ -44,7 +44,7 @@\n 第44行…\n 第45行…\n 第46行…\n-第47行…\n-第48行…\n+第47行…\n+第48行…\n 第49行…\n 第50行…\n"
}
```

**为什么给字符串而不是结构化数组**（ZCode 给的是数组）：

- 前端两个消费点都只要字符串：`getPlainTextPatchPreviewLines()` 吃 unified diff，
  `@pierre/diffs` 的 `PatchDiff` 也只吃 `patch: string`。
- ZCode 那边拿到数组后也是**立刻重建成字符串**（`readDisplayStructuredPatch`），
  中间结构在前端没有被二次消费。
- 协议面更小：一个字符串字段，不改任何已有 schema。

> 备选：照抄 ZCode 的 `structuredPatch` 数组形态（`[{oldStart, oldLines, newStart, newLines, lines}]`）。
> 见 §6 决策 1。

### 1.2 算法（**不要做全文件 diff**）

后端在替换点已经知道一切，不需要通用 diff：

```java
int index = original.indexOf(oldString);          // 已有逻辑（countOccurrences 已算过）
String prefix = original.substring(0, index);
String suffix = original.substring(index + oldString.length());
// updated = prefix + newString + suffix
```

步骤：

1. **定位行边界**：把替换区间向两侧扩到整行边界
   - `lineStart = lastIndexOf('\n', index - 1) + 1`
   - `oldLineEnd = indexOf('\n', index + oldString.length() - 1) + 1`（找不到则 `original.length()`）
   - `newLineEnd = indexOf('\n', prefix.length() + newString.length() - 1) + 1`（在 `updated` 上找）
   - `oldBlock = original[lineStart, oldLineEnd)`、`newBlock = updated[lineStart, newLineEnd)`
   - ⚠️ `old_string` 不一定对齐行边界，**必须扩到整行**，否则 hunk 首尾行会截断
2. **片段内行级 LCS**：只对 `oldBlock` / `newBlock` 做（片段很短，O(n·m) 无压力）。
   与前端 `buildEditDiffCode` 的 LCS 同构，可以直接翻译。
3. **取上下文**：`contextBefore` = `original[0, lineStart)` 的最后 **3** 行；
   `contextAfter` = `original[oldLineEnd, end)` 的前 **3** 行
4. **拼 hunk**：
   - `oldStart = newStart = （contextBefore 起始行号，1-based）`
   - `oldLines = contextBefore.size() + oldBlock 行数 + contextAfter.size()`
   - `newLines = contextBefore.size() + newBlock 行数 + contextAfter.size()`
   - `lines` = `contextBefore` 每行前加 `" "` → `-` 行 → `+` 行 → `contextAfter` 每行前加 `" "`
5. **`replace_all`**：`occurrences` 已算过，逐个 occurrence 各出一个 hunk。
   注意每处替换后偏移会变，**从后往前处理**或按累计位移修正。
6. **上限保护**：hunk 数或总字符超阈值时**截断并标注**（参考前端
   `patchPreview.ts` 的 800 行截断思路），不要让一个 `replace_all` 把 toolResult 撑爆。

### 1.3 落点

| 文件 | 改动 |
|---|---|
| `Reactor-agent-domain/.../tool/workspace/WorkspaceEditTool.java` | `data.put("diff", ...)` |
| **新建** `Reactor-agent-domain/.../tool/workspace/UnifiedDiffBuilder.java` | 上面的算法；纯函数、无 Spring 依赖，便于单测 |
| `Reactor-agent-domain/.../tool/workspace/WorkspaceWriteTool.java`（可选） | write 产出「整文件新增」的 diff（见 §6 决策 2） |

`okResult(fields)` → `ToolResultPayload.okData()` → 中央 `serialize_for_llm` 输出 JSON，
前端从 `toolResult` 读 JSON 字符串（`toolPreviewSource.ts` 已有同款解析），**不需要改协议层**。

**新增单测**：`Reactor-agent-app/src/test/java/org/wwz/ai/test/spring/ai/UnifiedDiffBuilderTest.java`
（同目录已有 `WorkspaceEditToolTest.java` 可参照）

覆盖：
- 单行替换 → hunk 行号正确、上下文 3 行
- 文件头部/尾部替换 → 上下文被截断到可用行数
- `old_string` 不对齐行边界 → 扩到整行后内容正确
- `replace_all` 多处 → 多 hunk，行号随位移修正
- 超大文件 / 超多 hunk → 截断且不抛异常

---

## 2. 目标二：前端优先消费后端 diff（T2）

### 2.1 回退链（**必须保留 LCS 回退**）

```
① toolResult.diff（后端 unified diff）   ← 新增，首选
② buildEditDiffCode() 的前端 LCS          ← 现状，历史数据/旧会话靠它
③ null → 退化到「参数 + 结果」两段
```

⚠️ **历史会话里已经落库的 toolResult 没有 `diff` 字段**，②必须保留，否则旧对话的 edit 卡会全部退化成参数 JSON。

### 2.2 改动

**`ui/src/components/Dialogue/tools/toolTaskAdapter.ts`** — 新增：

```ts
/** 读后端产出的 unified diff。拿不到（历史数据 / 非 edit 工具）返回 null。 */
export function resolveTaskToolPatch(tool: CHAT.Task): string | null
```

解析方式与 `toolPreviewSource.ts` 的 `extractReadResult` 同款：
`resolveTaskToolResult(tool)?.toolResult` → `JSON.parse` → 读 `diff` 字段。
必须校验是字符串且含 `@@`，否则视为无效。

**`ui/src/components/Dialogue/tools/toolDiff.ts`** — 保持纯函数（不引 `CHAT.Task`）：

```ts
export function buildEditDiffCode(tool: {
  name: string;
  arg: string;
  /** 后端 unified diff（优先）；缺失时回退 LCS */
  backendPatch?: string | null;
}): string | null
```

**调用点**（都要补 `backendPatch`）：

| 文件 | 位置 |
|---|---|
| `tools/EditToolCall.tsx` | `editDiffStats` / `extractEditFileSummaries` / `singlePatch` |
| `tools/GenericToolCall.tsx` | `editDiffStats(name, arg)` |
| `tools/toolPreviewSource.ts` | `buildEditDiffCode({name, arg})`（第 218 行） |

⚠️ `editDiffStats()` 与 `extractEditFileSummaries()` 内部都调 `buildEditDiffCode`，签名要一起改。
`editDiffStats` 的计数逻辑**不用改**：上下文行以空格开头、`@@` 以 `@` 开头，都不会被计入 `+`/`-`。
`+++`/`---` 已被显式跳过。

### 2.3 自动获得的效果

- **内联 diff**：`getPlainTextPatchPreviewLines()` 剥掉 `---`/`+++`/`@@` 后保留上下文行
  → 展开体立刻出现 44–46 / 49–50 这些灰行
- **`+A −B` 计数**：与后端 patch 一致（不受上下文影响）
- 行号仍是 `index + 1` —— **这是与 ZCode 一致的**（ZCode 的内联
  `LightweightDiffPreview` 也用 `index + 1`），不要改，见 §6 决策 3

**新增单测**：`toolDiff.test.ts` 补
- 传 `backendPatch` 时原样使用（不被 LCS 覆盖）
- 不传时回退 LCS（现有用例保持不变）
- `backendPatch` 为无效字符串时回退 LCS

---

## 3. 目标三：右侧换 `PatchDiff`（T3）

### 3.1 现状

`ToolPreviewPanel.tsx:122-126`：

```tsx
if (source.type === "patch") {
  const showDiff = Boolean(source.patch) && status !== "error";
  if (showDiff) return <DiffCodeFence code={source.patch} />;
```

`DiffCodeFence` 是 **markdown 代码围栏**样式（`KimiCodeFence.tsx`）：`.kimi-diff-sign` 14px 记号列、
`--color-success-soft/danger-soft` 底色、保留 `@@` 行。它和 ZCode 截图里的
`@pierre/diffs` `PatchDiff`（真实行号 gutter、红/绿行、3px 状态条）**不是一套**。

### 3.2 依赖已就位

```
@pierre/diffs@1.5.2  →  dist/react/PatchDiff.d.ts
  PatchDiffProps = { patch: string; options?: FileDiffOptions; ... }
```

`PatchDiff` 直接吃 unified diff 字符串 —— 与 T1 的产出天然对接。
项目目前只用了它的 `File`（`ActionPanel/codeViewer/CodeViewer.tsx`），**没引入过 patch 渲染**。

### 3.3 改动

**新建** `ui/src/components/ActionPanel/codeViewer/PatchViewer.tsx`：

- 复用 `CodeViewer.tsx:291-333` 的 options 配方（**必须照抄**，这些都是踩过坑的）：
  - `preferredHighlighter: "shiki-wasm"`（shiki 默认 JS 正则会编译出巨型 RegExp 并永久持有）
  - 显式 `colorScheme: isDark ? "dark" : "light"`（否则暗色下渲染成浅色主题的深色文字）
  - `--diffs-bg` / `--diffs-light-bg` / `--diffs-dark-bg` → `var(--chat-surface)`
  - `--diffs-font-family: var(--font-mono)`（库在 Shadow DOM 内的 fallback 在 Windows 中文下会落宋体）
  - `--diffs-font-size`
  - 换行偏好接 `useCodePreviewWrap()`
- options 类型从 `FileOptions` 换成 `FileDiffOptions`
- 外层套 `ViewerPanelShell` 的既有约定（参考其他 renderer）

**`ToolPreviewPanel.tsx`**：patch 分支 `<DiffCodeFence>` → `<PatchViewer patch={source.patch} />`。

⚠️ `DiffCodeFence` **不要删** —— 它还被 markdown 围栏的 ` ```diff ` 使用（`Dialogue/markdown/`），
那是另一条链路。

### 3.4 大 patch 的性能

`PatchDiff` 内部会跑 Shiki 高亮 + 解析。`patchDiffPreview.ts`（ZCode）之所以有一堆降级规则，
就是因为大 patch 会同步卡死主线程。本仓库需要等价保护：

- patch 行数 / 字符超阈值 → 退化成纯文本 `<pre>`（复用 `getPlainTextPatchPreviewLines`）
- 参考 ZCode 的阈值：`MAX_PATCH_DIFF_SAFE_LINE_COUNT = 1200`、
  `MAX_PATCH_DIFF_SAFE_CHAR_COUNT = 180_000`

---

## 4. 目标四（可选）：右侧「查看源码」按钮（T4）

截图右上那个按钮。ZCode 的实现：

```ts
// PreviewPane.tsx:581
const diffFilePreviewSource = source?.type === "patch"
  ? createDiffSourceFilePreviewSource(source, sourceWorkspacePath) : null;
// :1509  → onOpenCodeViewer({ type: "file", title, path, workspacePath })
```

即**另开一个该文件的 file source**（不是原地切换）。

本仓库缺的是**按绝对路径读文件**的能力：`toolPreviewSource.ts` 的 read 分支只有在
工具结果里自带 `content` 时才能预览，否则提示「该文件不在会话产物中，无法预览」。

要做的话需要后端补一个按路径读文件的接口（`WorkspaceReadTool` 已有能力，缺的是
一个不依赖「必须先 read 过」的只读入口）。**建议拆成独立计划**，不要混进本计划。

---

## 5. 关键技术风险

| # | 风险 | 说明 | 应对 |
|---|---|---|---|
| **R1** | 历史数据没有 `diff` 字段 | 已落库的旧会话 toolResult 只有 `path/replacements/charsBefore/charsAfter` | **LCS 回退必须保留**（T2 §2.1）；不要写成「有 diff 才显示」 |
| **R2** | 前后端行号基准不一致 | Java 侧 0-based 索引、显示 1-based；off-by-one 会整体错一行 | `UnifiedDiffBuilder` 单测必须断言具体行号（用 50 行 fixture，改 47/48，断言 `@@ -44,7 +44,7 @@`） |
| **R3** | `old_string` 不对齐行边界 | 模型可能只选了一行中间的一段 | §1.2 步骤 1 的「扩到整行」；单测覆盖 |
| **R4** | `replace_all` 行号漂移 | 每处替换后后续 offset 变化 | 从后往前处理，或累计位移修正；单测覆盖 3 处替换 |
| **R5** | 大 patch 卡死主线程 | `PatchDiff` 同步解析 + Shiki | §3.4 阈值降级 |
| **R6** | `--diffs-*` 变量与聊天主题 | 项目有「全局明暗」和「聊天主题」两套 | 照抄 `CodeViewer` 的配方（它已解决过）；**不要**用 `--color-card` |
| **R7** | 现有测试断言 patch 字符串格式 | `toolDiff.test.ts` 断言 `buildEditDiffCode` 产出 `--- a/hello.ts` 等 | 保持 `buildEditDiffCode` 的 LCS 输出格式**逐字节不变**，只新增优先分支 |
| **R8** | `diff` 字段撑大 toolResult | toolResult 会进 LLM 上下文 | 截断上限（§1.2 步骤 6）；考虑只回前端可见、不进 LLM 的通道（见 §6 决策 5） |

---

## 6. 待拍板决策

1. **后端 patch 的形态？**
   - **建议**：unified diff **字符串**（`"diff"` 字段）。前端两个消费点都只要字符串，协议面最小。
   - 备选：照抄 ZCode 的 `structuredPatch` 数组。好处是未来做「逐 hunk 折叠/接受」时更灵活。

2. **要不要同时覆盖 `workspace_write`？**
   `WorkspaceWriteTool` 现在返回什么需要先确认。前端已有 `buildWriteDiffCode()` 合成
   「整文件新增」patch，所以**不做也能用**。
   - **建议**：本计划先只做 `workspace_edit`（含 `replace_all`）；write 留作 follow-up。

3. **内联 diff 要不要也用真实行号？**
   ZCode 的内联 `LightweightDiffPreview` 用的是 `index + 1`（渲染序号），只有侧栏才是真实行号。
   - **建议**：**不跟**。保持与 ZCode 一致，也避免为内联 diff 引入 hunk 解析。

4. **上下文行数取几行？**
   - **建议**：**3 行**（git / ZCode 默认，截图里也是 3 行）。

5. **`diff` 字段要不要进 LLM 上下文？**
   toolResult 会被 `serialize_for_llm` 送进模型。多一份 diff 会让每轮 edit 的 token 上涨。
   - **建议**：先按现状（进 LLM）—— 它其实对模型有用（能看到自己的改动落在哪一行）；
     若实测 token 压力大，再改成分离通道（只回前端）。

6. **右侧是否同时保留「查看源码」入口？**
   - **建议**：本计划**不做**，拆成独立计划（依赖新的后端只读接口）。

---

## 7. 任务分解与验收

| # | 任务 | 产出 | 验收 |
|---|---|---|---|
| **T1** | 后端产出 unified diff | `UnifiedDiffBuilder.java` + `WorkspaceEditTool` 返回加 `diff` | 单测覆盖：单行替换 / 首尾行 / 不对齐行边界 / `replace_all` 多 hunk / 超大截断；断言 `@@ -44,7 +44,7 @@` 这种**具体行号** |
| **T2** | 前端优先消费后端 diff | `resolveTaskToolPatch()` + `buildEditDiffCode({name, arg, backendPatch})` | 传 patch 时原样使用；不传/无效时回退 LCS；**现有 `toolDiff.test.ts` 用例全部保持绿** |
| **T3** | 右侧换 `PatchDiff` | `PatchViewer.tsx` + `ToolPreviewPanel` 分派 | 截图形态：真实行号 gutter + 3 行上下文 + 红绿行；`DiffCodeFence` 未被破坏（markdown ` ```diff ` 仍可用） |
| **T4** | 大 patch 降级 | `PatchViewer` 内阈值分支 | 超 1200 行 / 180k 字符时退化为纯文本，不卡顿 |
| **T5** | 验证 | — | `tsc -b` exit 0；`vitest run` 无新增失败（基线：`GeneralInput`、`WorkspaceMRag utils` 两个既有失败）；`mvn -pl Reactor-agent-domain test` 通过；`vite build` 成功 |

**建议执行顺序**：T1 → T2 →（此时内联 diff 已经有上下文了，可以先看效果）→ T3 → T4 → T5

---

## 附：依赖核对

| 库 / 能力 | 需要 | 现状 |
|---|---|---|
| `@pierre/diffs` 的 `PatchDiff` | 右侧 patch 渲染 | ✅ `1.5.2`，`dist/react/PatchDiff.d.ts` 存在（**首次使用**） |
| `@pierre/diffs` 的 `FileOptions` 配方 | 高亮 / 主题 / 字体 | ✅ `CodeViewer.tsx:291-333` 已有可照抄的配方 |
| Java 行级 diff 工具 | 生成 hunk | ❌ 无（`pom.xml` 无 `java-diff-utils`）→ **手写片段内 LCS**（片段很短，且前端已有同款实现可翻译） |
| `patchDiffPreview` 式的降级阈值 | 大 patch 保护 | ❌ 需新写（阈值参考 ZCode） |
| 按路径读文件接口 | 「查看源码」 | ❌ 缺（拆独立计划） |
