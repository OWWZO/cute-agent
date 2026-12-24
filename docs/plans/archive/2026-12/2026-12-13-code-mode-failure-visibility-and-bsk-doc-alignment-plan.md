---
title: Code Mode 失败可见性、bsk 文档对齐与 ToolCall 直连转发修复计划
type: plan
status: active
owner: wwz
created: 2026-12-13
last_reviewed: 2026-12-13
scope: code_mode 失败语义、browser.command 契约、bsk-browser skill、ToolCall 直连转发、Code Mode 工具描述与工具卡标签、OpenUI 组件目录渐进加载
supersedes:
superseded_by:
---

# Code Mode 失败可见性、bsk 文档对齐与 ToolCall 直连转发修复计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 结论

这次不推倒 Browser Tool，也不改 bsk CLI 的参数模型。要修的是六件事：

1. `code_mode` 内部 `browser.command` 失败被藏起来：脚本正常返回就算成功，失败既不计数也不展示。
2. `bsk-browser` skill 的 argv 文档过期：把全局参数 `--tab-id` 写成了 `tab select` 的子命令参数，模型照着写必然失败。
3. `ToolCall` 被模型当成“万能调用器”，但它实际只接受 deferred 工具；直连工具应该直接调用，或者由 `ToolCall` 自动转发。
4. observation 落在 `.cute/observations`，但 E2B 同步跳过所有点目录；模型用 `bash` 读必然失败。
5. 34KB 组件目录整包落盘：该改成渐进索引。
6. `code_mode` 工具卡标签显示成 "Bash"：它和 `code_execution` 共用 execute 卡，但标签必须区分。

约束（已确认）：

- 不改 bsk CLI 的 API 形状。
- 不新增表，不记录 `code_mode.browser` 等子调用；只保留外层 `code_mode` 一行。
- `code_mode` 只做 JavaScript 编排，不做真实脚本执行；执行 shell/Python 用 `bash` / `code_execution`。
- 不做 Python 运行时识别；只把工具定义和错误文案写清楚。
- `code_mode` 描述不展开 `--session` / `--tab-id` 的 CLI 细节，只指向 `bsk-browser` skill。
- 23KB HTML 一次 `workspace_write` 已确认成功，不改写入策略、不加 warning、不加“骨架 + edit”引导。
- 工具卡只改 `code_mode` 的标签文案，不动图标、颜色、布局和整体视觉语言。

## 2. 背景与证据

### 2.1 最新会话现场

- 会话：`session-1797137565189-9318`
- 关键 run：`4021`（抓小红书 + 写报告）、`4022`（OpenUI 图表）、`4024`（补抓评论）
- 工具调用失败：`4021` 5 次、`4022` 5 次、`4024` 2 次；另有 1 次实际失败被记成成功。

隐藏失败的具体证据：

- `4021` 第 2 步 `code_mode` 的 `tool_result` 含 `{"error":"opencli_execution_failed"}`，但 `ai_agent_tool_invocation.status=1`（成功），时间线也是成功。
- 同一 run 中 `tool_name like 'code_mode.%'` 的记录数为 0。`CodeModeInvocationRecorder` 设计上要记内部调用，但这次前置条件没满足，静默返回 null。

当前并非完全不检测失败：`ToolExecutionPipeline.toolFailureSignal` 会递归扫描结果里的 `ok:false`（`ToolExecutionPipeline.java:641`）。所以 `{ok:false}` 形状能被记成失败，`{error:...}` 形状会漏掉。问题是**靠结果形状猜，不是显式契约**。

### 2.2 bsk skill 与 CLI 的真实差异

`runtime/skills/bsk-browser/SKILL.md`：

- 第 39 行写 `tab select --tab-id <id>`。
- 第 46 行写“positional 不行，Use `--tab-id <id>`”。

实际 CLI：

- `--tab-id` 是根命令的全局参数，必须放在子命令前：
  `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:1574`
- `tab select [tab-id]` 接收位置参数：
  `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:2938`
- 测试明确接受 positional：
  `Cute-BrowserStack/adapter-host/src/bsk-cli.test.ts:961`

所以 `tab select --tab-id` 会被 commander 当成子命令的未知参数，报 `unknown option '--tab-id'`。这不是 select 不能用，是 skill 写错了位置。

### 2.3 Code Mode 实际支持的能力

`CodeModeJsBindings.bind` 只注入以下对象：

| JS 对象 | 方法 | 底层 | 说明 |
|---|---|---|---|
| `browser` | `command({ args, timeoutMs })` | `BrowserTool` | argv 语法见 `bsk-browser` skill；失败会被记录但不中止脚本 |
| `host` | `exec({ tool, args, timeoutMs })` | `HostCliTool` | 只接受白名单 CLI 的 argv，不接受 shell 字符串 |
| `workspace` | `readText` / `readBytes` / `readCsv` / `writeText` / `writeBytes` / `writeCsv` | `WorkspaceCodeCapability` | 只是文件读写 API，不是 `workspace_*` 工具 |
| `input` | 对象 | 请求 `inputs` | 只读 |
| `console` | `log` / `info` / `warn` / `error` / `debug` | 执行日志 | 受预算截断 |

明确不支持在 `code_mode` 里编排：

- `workspace_read`
- `workspace_glob`
- `workspace_grep`
- `workspace_edit`
- `bash`
- `code_execution`
- `skill_view`
- `canvas_publish`
- 其他普通工具

需要这些工具时，直接在 `code_mode` 外面调用；不要写成 `workspace.readText` 以外的 `workspace.*`，也不要以为 `workspace_read` 能在 JS 里用。

## 3. 设计决策

### 3.1 失败可见性：外层一行带失败摘要，不落子行

不新增 `code_mode.browser` 子记录，也不新增表。每次 `code_mode` 执行持有一个**内存失败收集器**：

- 外层 `ok` 只看**脚本本身**：语法错、脚本抛异常、超时、预算耗尽 → `ok=false`，卡片红。
- `browser.command` / `host.exec` 返回 `ok:false` 时**不抛异常、不改变外层状态**；只把这条失败记进收集器，脚本照常往下跑。
- 一条命令失败不会让整张卡变红。卡片颜色表达的是“这次 `code_mode` 执行有没有跑完”，不是“内部每条命令是否都成功”。
- 脚本希望“必须成功的命令失败就中止”，自己检查 `r.ok` 并 `throw`；工具不强制中止。
- 执行结束时，外层 `code_mode` 结果带：

```json
{
  "ok": true,
  "duration_ms": 1234,
  "tool_calls": 7,
  "failed_calls": 2,
  "failures": [
    {
      "capability": "browser",
      "args": ["tab", "list"],
      "error": "opencli_execution_failed"
    }
  ]
}
```

- `ok` 与 `failed_calls` 相互独立：`ok=true` 且 `failed_calls=2` 是合法结果。
- `failures` 落库/UI 最多保留 20 条；喂给模型的 observation 最多 5 条，避免把长错误列表塞回上下文。
- 不引入 `allowFailure` 参数：它原本只用于“要不要翻红”，既然不翻红就没有行为差异，只留一个会误导的开关。

这样：

- 只记录 `code_mode` 一行，符合“子调用不存盘”。
- 失败不再被 `try/catch` 或正常 `return` 隐藏——它固定出现在 `failed_calls` 和 `failures` 里。
- 卡片不会因为一条探测命令失败就变红。
- 不需要给 `workspace_*` 或 `code_mode.browser` 建子表。

#### 3.1.1 失败原因在哪里可见

每条失败至少包含：

- `capability`：`browser` / `host` / `workspace`
- `args`：命令或参数摘要，最多 200 字符
- `error`：原始错误，最多 500 字符

三个出口：

1. **模型**：`code_mode` 的 tool result 里带 `failures`（最多 5 条，每条 error 最多 300 字符）。模型能看到具体是哪条命令、什么错误，再决定重试还是换命令。
2. **用户**：`code_mode` 走现有 `GenericToolCall` 的 execute 卡。把可读摘要写进外层 `tool_result`，展开卡片就能看到“2 条命令失败”和每条 `browser tab list — opencli_execution_failed`。不新增前端组件，也不新增红/黄状态：卡片颜色仍只由脚本执行结果决定。结构化 `failures` 保留在 payload，后续要做更细的 UI 再消费。
3. **账本**：外层 `ai_agent_tool_invocation.tool_result` 里保存 `failed_calls` 和 `failures` 列表；`error_msg` 只在脚本本身失败时写，成功行不占 `error_msg`。仍然不写子行。

关键点：失败原因在 `browser.command` 返回 `ok:false` 的那一刻就进入 collector，**不依赖脚本是否把它写进返回值**。所以脚本 catch 住、忽略 `r.ok`、或者只返回一个空对象，原因都不会丢。

### 3.2 bsk 文档：修 skill，不动 CLI

只改文档，不改 `bsk-cli.ts` 的参数模型。需要修正：

- `tab select` 使用位置参数：`tab select <id>`。
- `--session` 是每条工具命令的必需全局参数，必须放在子命令前。
- `tab create` 使用 `--url <url>`，不是位置 URL；skill 里“只能先建空 tab 再 navigate”的旧说法要更新。
- 所有 JS 示例都带 `--session`，并展示全局参数的位置。
- 删除“catch 住失败后正常 return 且不检查 `r.ok`”的示例；改成“必须成功的命令检查 `!r.ok` 后 throw；可选探测直接继续跑，失败会被外层记录在 `failed_calls` 里，不会让整张卡变红”。

### 3.3 ToolCall：直连工具自动转发

`ToolCall` 保持“延迟工具桥”的定位，但增加一条：

- 名字是直连工具（已在 `tools[]` 中，且不是桥工具）→ 直接转发执行。
- 名字是 deferred 工具 → 走现有 deferred 解析。
- 名字是 `ToolCall` / `ToolDescribe` 等桥工具 → 继续拒绝。

要求：转发后账本和时间线显示**真实工具名**（如 `workspace_read`），不能显示成 `ToolCall`。否则用户看到的是“ToolCall 成功”，实际是别的工具成功，仍然误导。

代价：`ToolCall` 变成通用入口，deferred/直连的边界变弱。这个代价可接受，因为它消除了一整类“模型把直连工具包一层”的失败。

### 3.4 Code Mode 描述：按真实能力写

不写“替代本地 Bash”，不写 `workspace.*` 这种模糊说法，不展开 `--session` / `--tab-id`。

建议描述：

```text
用 JavaScript（GraalJS）把多次工具调用编排成一次执行。
入口固定为 async function main({ browser, host, workspace, input })。
只接受 JavaScript；不用于在真实电脑上执行脚本。执行 shell/Python 请用 bash / code_execution。

支持：
- browser.command({ args, timeoutMs })
- host.exec({ tool, args, timeoutMs })
- workspace.readText / readBytes / readCsv / writeText / writeBytes / writeCsv

不支持在 code_mode 内调用 workspace_read / workspace_glob / workspace_grep / workspace_edit 等 workspace_* 工具；需要时直接调用这些工具。

browser.command 的 argv 语法见 bsk-browser skill；本工具不展开 CLI 参数细节。
不要在这里写 Python（import/def 会直接语法错误）；Python 用 code_execution。
```

错误文案补充：GraalJS 报 `SyntaxError ... import` 时，追加“code_mode 只接受 JavaScript；Python 请用 code_execution”。这不是 Python 识别，只是把错误说人话。

## 4. 详细改动

### P0-1：`code_mode` 失败收集与外层状态

涉及文件：

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/BrowserCodeCapability.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/CodeModeJsBindings.java`
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/GraalJsCodeModeExecutor.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeResult.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeTool.java`

改动：

1. 新增 `CodeModeFailureCollector`（执行级、内存对象）：
   - `record(capability, args, error)`
   - `count()`
   - `snapshot()`（最多 20 条；模型侧再截 5 条）
2. `CodeModeJsBindings.bind` 接收 collector，`guarded` 包装器在捕获 `CodeModeExecutionException` 时记录一条失败（脚本仍中止，因为异常本身没被脚本处理）。
3. `BrowserCodeCapability` 接收 collector：`command` 返回 `ok:false` 时记录一条失败并返回原 map，不抛异常、不改外层状态。
4. `CodeModeResult` 增加 `failedCalls`、`failures`。
5. `CodeModeTool.toPayload` 把这些字段放进外层结果；`ok` 仍由脚本执行结果决定，`failedCalls` 只作附加事实，不参与 `ok`。
6. `CodeModeTool` 在 `tool_result` 里写人类可读摘要（如 `2 internal calls failed: browser tab list: ...`）和结构化 `failures`；`error_msg` 只在脚本本身失败时写，成功执行即使有内部失败也不占 `error_msg`，避免账本把成功行读成失败行。现有 `GenericToolCall` 展开即可显示，不需要新组件。
7. 从 `BrowserCodeCapability`、`HostCodeCapability`、`WorkspaceCodeCapability` 移除 `CodeModeInvocationRecorder.begin/end` 调用；`CodeModeInvocationRecorder` 若不再被引用则删除，相关测试同步删除。
8. `host.exec` 的 `ok:false` 接入同一个 collector，记录失败但不改外层状态；与 `browser.command` 同一套规则。

不做：

- 不新增表。
- 不写 `code_mode.browser` 子行。
- 不改 `CodeModeInvocationRecorder` 的旧数据。

### P0-2：`bsk-browser` skill 修正

涉及文件：

- `runtime/skills/bsk-browser/SKILL.md`
- `runtime/skills/opencli-browser/SKILL.md`（只更新 `browser.command` 失败示例）

改动：

1. 在开头增加“全局参数”小节：

```text
--session <name> 是每条工具命令的必需全局参数，必须放在子命令前。
--tab-id <n> 也是全局参数；tab 命令优先用位置参数。

正确：
  bsk --session xhs-report tab list
  bsk --session xhs-report tab select 580758928
  bsk --session xhs-report tab borrow 580758928

错误：
  bsk tab list --session xhs-report
  bsk tab select --tab-id 580758928
```

2. 修正命令表：
   - `tab select <id>` 使用位置参数。
   - `tab create --url <url>`，不是位置 URL。
   - `tab list` 示例带 `--session`。
3. 替换 JS 示例：

```js
const SESSION = "xhs-report";

// 必须成功的命令：自己检查 !ok 后 throw；不检查也会继续跑，但外层最终会记失败
const list = await ctx.browser.command({
  args: ["--session", SESSION, "tab", "list"],
});
if (!list.ok) {
  throw new Error(`tab list failed: ${list.error || list.stderr}`);
}

// 可选探测：失败也继续跑；外层会记 failed_calls，但卡片不变红
const optional = await ctx.browser.command({
  args: ["--session", SESSION, "tab", "select", tabId],
});
if (!optional.ok) {
  out.select = { ok: false, error: optional.error || optional.stderr };
}
```

4. 删除“catch 住失败后正常 return”的写法；明确“catch 只能控制流程，失败仍会被外层收集”。
5. 增加“验证基线”小节，写明本 skill 已按 `bsk-cli.test.ts:961` 和 `bsk-cli.ts:1574/2938` 校验。

### P0-3：`ToolCall` 直连转发

涉及文件：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java`
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- 相关测试

改动：

1. `DeferredToolCall.resolve` 在桥工具检查之后、deferred catalog 检查之前，增加直连工具判断：
   - 如果 `collection` 中存在同名直连工具，返回 `Result.ok(name, args)`。
2. 保留“桥不能调桥”的限制。
3. 确认 pipeline 解包后使用 resolved name 写账本/时间线；如果仍用 `ToolCall`，改为 resolved name。
4. 增加测试：
   - `ToolCall(workspace_read)` 成功，账本工具名为 `workspace_read`。
   - `ToolCall(ToolDescribe)` 仍拒绝。
   - deferred 工具仍走原路径。
   - 未知工具仍报错。

### P0-4：Code Mode 描述重写

涉及文件：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeTool.java`
- 相关描述快照测试

改动：

1. 用第 3.4 节的描述替换现有 `getDescription()`。
2. 删除“用 JavaScript 来替代本地 Bash 的执行能力”这类容易误解的句子。
3. 明确列出 `workspace` 的 6 个方法，并声明不支持 `workspace_*` 工具。
4. 不写 `--session` / `--tab-id` 细节，只指向 `bsk-browser` skill。
5. 在 GraalJS 语法错误文案里补“Python 用 code_execution”。

### P0-5：observation 信封与 bash 预检

现状：

- `ToolObservationBudget` 把超大工具结果写到本地 `.cute/observations`。
- E2B 同步的 `should_skip_rel` 会跳过任何点开头的路径（`cute-tool/cute_tool/tool/e2b_session_sync.py:383`），所以 `.cute/observations` **不会上传到云端沙箱**。
- 信封只写 `Full output saved to: ...`，没写“用 `workspace_read`；bash 看不到”。
- 结果：模型用 `bash sed` 去读，必然 `No such file or directory`，浪费一轮。

为什么不上传 `.cute`：

- `.cute` 是本地控制目录，里面还有 `e2b-sync.json` 这类同步状态；把整个 `.cute` 上传会把控制状态混进工作区。
- `.cute/observations` 是模型上下文缓存，不是用户产物；上传会让每次大工具输出多传几十 KB。
- 正确分工是：observation 用 `workspace_read`（本地）读；bash 只操作云端沙箱里的真实工作区文件。
- 如果以后确实需要 bash 读 observation，另开计划把 observation 移到普通同步目录，或给 `.cute/observations/**` 做定向例外；本计划不改同步规则。

改动：

1. `ToolObservationBudget.envelope` 增加两句：
   - `Read it with workspace_read({ path: "<relative>" }).`
   - `bash/E2B cannot see .cute/ because the sandbox sync skips dot-directories.`
2. `BashTool.execute` 入口预检：命令里出现 `.cute/` 或 `.cute\` 时，直接返回失败提示，不请求 cute-tool/E2B：
   - `This path is a local observation file under .cute/. Use workspace_read instead; the E2B sandbox does not sync dot-directories.`
   - 提示里带一条可复制的 `workspace_read` 示例。
3. 不修改 `.cute` 同步策略；不上传 observations。

测试：

- `bash` 命令含 `.cute/observations/...` → 立即返回提示，cute-tool 未收到请求。
- `workspace_read` 读同一路径 → 成功。
- 信封文案包含 `workspace_read` 和 `bash cannot see`。

### P0-6：`code_mode` 工具卡标签

现状：`ui/src/components/Dialogue/tools/toolMeta.ts` 把 `code_mode` 归一成 `bash`，标签取 `TOOL_LABELS.bash`，所以卡片显示 "Bash"。

改动：

1. `toolLabel()` 先看原始名：`code_mode` → `Code Mode`；其余仍按 `NAME_ALIASES` 取标签。
2. `normalizeToolName()` 不变，`code_mode` 仍走 execute 卡渲染（源码预览、右侧面板都不动）。
3. 只改标签文案，不改图标、颜色、布局。

测试：

- `toolLabel("code_mode") === "Code Mode"`。
- `toolLabel("code_execution") === "Bash"`（Python 解释器仍显示 Bash）。

### P1-5：`get_ui_components` 渐进式索引

现状：

- 扩展目录 34.7KB / 250 行，超过 30KB observation cap，被落盘。
- 模型只拿到 2KB 预览，再用 `workspace_read` 读了 3 次，合计约 70KB。
- 目录由 `ui/scripts/openui-generate.mjs` 从 `library.ts` 生成，已经按 `### Group` 分组。

设计：两级渐进式加载，不是整包放宽。

resident prompt 不纳入渐进加载：它是协议、核心语法、核心组件、规则和示例；扩展目录才是索引/详情。生成器已经用 `CORE_COMPONENTS` 把核心组件从扩展目录排除，保持这个边界。

1. 生成一个索引产物：
   - `components-index.txt`：按组列出组件名 + 一行签名（去掉描述，超长联合类型折叠成 `(…)`），实测 15,231 B / 约 3.8k tokens，仍 < 30KB，不触发落盘。
   - 完整定义仍留在 `components-extended.txt`，运行时按 `names/query/category` 过滤，不再拆成每组分文件（一份 36KB 源文件在内存里过滤更简单，也避免产物重复）。
2. `get_ui_components` 参数：
   - 无参数：返回 index，不落盘，直接进上下文。
   - `{ query: "heatmap" }`：返回匹配组件的完整定义。
   - `{ category: "Charts" }`：返回该组完整定义。
   - `{ names: ["HeatmapChart", "Tabs"] }`：返回指定组件完整定义。
3. “已加载”状态按 index/query 记录，不按整包记录。
4. 40KB 只作为兜底：如果某个 query 的结果仍超过 30KB，再单独放宽该工具 cap；不要把整包 34KB 作为默认返回。

流程：

1. 系统提示词常驻：协议 + 核心语法 + 核心组件 + 规则 + 示例；末尾提示“超出核心集用 `get_ui_components`”。
2. 模型需要扩展组件 → 调 `get_ui_components()` 无参数。
3. 返回 < 8KB 索引（按组，组件名 + 一行签名），直接进上下文，不落盘。
4. 模型在索引里找到目标；如果一行签名够用，直接写程序。
5. 需要完整签名 → `get_ui_components({ names/query/category })`，只返回子集。
6. 子集 < 30KB 直接进上下文；> 30KB 才走 observation 落盘。
7. 同一 query 第二次返回 already-loaded stub，不重复塞。

为什么不是直接 40KB：

- 34KB 约 10K tokens；模型通常只需要 1–3 个组件。
- 索引 + 按需取详情更省 token，也更容易命中缓存。
- 40KB 会让每次 `get_ui_components` 都把整包塞进上下文，回到“读一次全量”的老问题。

测试：

- 无参数返回 index，< 30KB，不产生 `.cute/observations` 文件。
- `query` / `category` / `names` 返回子集，包含完整签名。
- 同一 query 第二次返回 already-loaded stub。

### P1-6：大文件写入（不做）

结论：**这一项从计划移除，不改任何代码和描述。**

依据（4021 账本事实）：

- 23KB HTML 一次 `workspace_write`：`status=1`（成功）、`duration=69ms`、`chars=23109`。
- 写入上限是 `max-write-chars: 200000`（`Cute-agent-app/src/main/resources/application.yml:121`），23KB 远未触顶。
- 慢的不是写盘，是模型把 23KB HTML 当工具参数流式生成：TTFT 184s + 62s 流式。这是模型侧生成耗时，不是写入失败。

因此不做：

- 不加“content > 12,000 字符”warning。
- 不改 `WorkspaceWriteTool` 描述，不加“骨架 + edit / code_execution”引导。
- 不加 append 模式。
- 不新增相关测试。

保留现状：`WorkspaceWriteTool` 描述里已有的 12,000 字符建议原样不动（它不是本次改动引入的，也不影响正确性）。若将来真的出现“参数被 max tokens 截断、文件写了一半”，按新证据另开计划，不在本轮顺手改。

## 5. 测试计划

### 5.1 单元测试

- `BrowserCodeCapabilityTest`：
  - `ok:false` → 返回原 map，collector 计数 +1，外层 `ok=true` + `failed_calls=1`。
  - 脚本忽略 `r.ok` 继续跑 → 外层仍 `ok=true`，`failed_calls` 为 1。
  - 脚本检查 `!r.ok` 后主动 throw → 外层 `ok=false`，`failed_calls` 为 1，`failures` 同时包含命令失败和脚本异常。
- `CodeModeResultTest`：
  - `ok` 与 `failedCalls` 独立：`ok=true` + `failedCalls=2` 合法。
  - 脚本异常时 `ok=false`。
  - `failures` 落库/UI 最多 20 条，模型侧最多 5 条。
- `DeferredToolCallTest`：
  - 直连工具转发。
  - 桥工具拒绝。
  - deferred 工具解析不变。
- `CodeModeToolDescriptionTest`：
  - 包含 `code_execution`。
  - 不包含“替代本地 Bash”。
  - 不包含 `workspace_read` 作为可编排项。
  - 不包含 `--session` / `--tab-id`。
- `toolMeta.test.ts`：
  - `toolLabel("code_mode")` 为 `Code Mode`。
  - `toolLabel("code_execution")` 仍为 `Bash`。

### 5.2 Skill 内容检查

由 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/skill/BskBrowserSkillContractTest.java`
检查 `runtime/skills/bsk-browser/SKILL.md`：

- 不把 `tab select --tab-id` 当成正确写法（允许标注为 wrong 的反例）。
- 不含 `allowFailure`（该参数已取消）。
- 含 `--session <name>`、`tab create --url`、`tab select <id>`。

### 5.3 集成/E2E

1. 复现 `4021` 的接管流程：
   - `tab list`
   - `tab select <id>`
   - `tab borrow <id>`
   - `observe`
   - 验证 0 次 `unknown option`，外层 `code_mode` 成功。
2. 故意执行一条失败的浏览器命令：
   - 验证外层 `code_mode` `ok=true`、`failed_calls>=1`、卡片不是红的，展开能看到失败摘要。
3. 让脚本主动 `throw`：
   - 验证外层 `ok=false`、卡片为失败。
4. 执行 `ToolCall(workspace_read)`：
   - 验证成功，账本工具名为 `workspace_read`。
5. 验证 `ai_agent_tool_invocation` 中没有 `code_mode.%` 子行。

### 5.4 observation 与 bash 预检

- `bash` 命令含 `.cute/observations/...` → 立即返回提示，cute-tool 未收到请求。
- `workspace_read` 读同一路径 → 成功。
- `ToolObservationBudget` 信封包含 `workspace_read` 和 `bash cannot see`。

### 5.5 `get_ui_components` 索引

- 无参数返回 index，< 30KB，不产生 `.cute/observations` 文件。
- `{ query }` / `{ category }` / `{ names }` 返回子集，包含完整签名。
- 同一 query 第二次返回 already-loaded stub。

### 5.6 大文件写入（不新增测试）

本轮不改写入路径，不新增测试。现有 `WorkspaceWriteTool` 的覆盖保持原样。

## 6. 文档同步

必须更新：

- `docs/code-mode.md`：能力矩阵、失败契约（`failed_calls`/`failures`，不改 `ok`）、observation 与 bash 预检、组件索引、工具卡标签。
- `docs/reference/tool-catalog.md`：`code_mode` 描述、`ToolCall` 语义、`get_ui_components` 参数。
- `docs/architecture/mcp-tool-runtime.md`：`ToolCall` 直连转发与账本命名。
- `docs/reference/test-suite-map.md`：新增测试保护。
- `docs/architecture/known-drift.md`：登记 bsk skill 曾经过期。
- `docs/README.md`：加入本计划索引。

不更新：

- `docs/DOCS-VERSION.md`（本计划不是集中同步任务）。
- 数据库 schema 文档（不新增表/字段）。

## 7. 验收标准

- `bsk-browser` skill 不再出现 `tab select --tab-id`。
- `4021` 类接管流程 0 次 `unknown option`。
- `browser.command` 失败只让外层 `code_mode` 带 `failed_calls>=1`，不改变 `ok`、不把卡片变红；只有脚本抛异常/超时/语法错才 `ok=false`。
- `ai_agent_tool_invocation` 中没有 `code_mode.%` 子行。
- `ToolCall(workspace_read)` 成功，账本/时间线显示 `workspace_read`。
- `CodeModeTool` 描述快照测试通过。
- `code_mode` 工具卡标签为 `Code Mode`，`code_execution` 仍为 `Bash`。
- `bash` 命令含 `.cute/` 时立即返回提示，不请求 E2B。
- `get_ui_components` 无参数返回 < 30KB 的索引，不落盘；`query/category/names` 能取到完整子集。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 8. 风险与回滚

风险：

- `browser.command` 默认不 throw，控制流与旧行为一致；变化只在“结果里多了 `failed_calls`/`failures`”。
- 残留风险：卡片不变红时，失败只出现在展开文本和模型 observation 里；如果模型忽略、用户又不展开，就会漏看。这是“不因一条命令失败就翻红”的代价，接受。
- 删除 `CodeModeInvocationRecorder` 可能影响现有测试；按测试失败逐项清理。
- `ToolCall` 自动转发会改变账本工具名；必须确认 pipeline 使用 resolved name。

回滚：

- 本计划不改表、不改 wire 协议、不改 bsk CLI API；回滚只需 revert 对应代码和 skill 文档。
- 如果新的失败摘要让卡片文本变长，可只保留“N 条命令失败”这一行，明细仍留在 `failures`；不要改回“既不计数也不展示”。

## 9. 实施顺序

1. 修 `bsk-browser` skill（最便宜，直接消掉 4021 的 4 次失败）。
2. 加 `CodeModeFailureCollector`，让 `browser.command` / `host.exec` 的失败进计数但不改 `ok`。
3. 改 observation 信封和 `bash` 的 `.cute/` 预检。
4. 移除 `CodeModeInvocationRecorder` 子调用记录。
5. 改 `ToolCall` 直连转发，并确认账本工具名。
6. 重写 `CodeModeTool` 描述和错误文案。
7. 改 `code_mode` 工具卡标签为 `Code Mode`。
8. 做 `get_ui_components` 索引 + 按需取详情。
9. 补测试、同步文档、跑 `scripts/check-docs.ps1`。
10. 真实浏览器回归：接管、`tab list/select/borrow`、滚动、失败可见性、observation 预检。

## 10. 实施记录

| 阶段 | 提交 | 验证 | 备注 |
|---|---|---|---|
| P0-2 skill | 已完成 | `BskBrowserSkillContractTest` 保护 argv 写法 | 未提交 |
| P0-1 失败收集 | 已完成 | 新增 `CodeModeFailureCollectorTest`、`CodeModeToolIntentTest`、`ToolObservationFormatterTest` 用例 | 不落子行、不翻红；`allowFailure` 已删除 |
| P0-3 ToolCall | 已完成 | `DeferredLocalToolCallTest` 覆盖直连转发、桥拒绝、未知工具 | 账本用真实工具名 |
| P0-4 描述 | 已完成 | `CodeModeToolIntentTest` 保护 workspace 对象语法 | 只写 JS，Python 指向 `code_execution` |
| P0-5 observation | 已完成 | `ToolObservationBudgetTest`、`BashToolExitStatusTest` 覆盖信封与 `.cute/` 预检 | 不上传 .cute |
| P0-6 卡片标签 | 已完成 | `toolMeta.test.ts` 23 passed | `code_mode` → Code Mode |
| P1-5 UI 索引 | 已完成 | `GetUiComponentsToolTest` 覆盖索引/names/category/未知查询 | 索引 15,231 B；按需过滤，不拆分组文件 |
| P1-6 大文件 | 不做 | — | 23KB 写入已成功，不改 |

已知偏差：

- “已加载”去重只覆盖无参索引（沿用 `OpenUiCatalogLoadStateStore` 的单版本字段）；
  `names/query/category` 子集不单独记 key。子集很小，重复调用不构成上下文压力。
- `ToolObservationBudget` 的 30KB 上限不变；索引实测 15.2KB，直接进上下文，不落盘。

## 11. 证据附录

### 11.1 代码位置

- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/CodeModeJsBindings.java:84`：只注入 `browser` / `host` / `workspace` / `input`。
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/BrowserCodeCapability.java:49`：`browser.command` 入口。
- `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/codemode/BrowserCodeCapability.java:85`：内部失败只记录，不抛。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/codemode/CodeModeTool.java:140`：外层 payload 由 `result.isSuccess()` 决定。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationBudget.java:147`：observation 信封只写保存路径。
- `cute-tool/cute_tool/tool/e2b_session_sync.py:383`：`should_skip_rel` 跳过所有点开头路径，`.cute` 不上传。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceWriteTool.java:32`：描述已建议单次不超过 12,000 字符。
- `ui/scripts/openui-generate.mjs:138`：组件目录已按 `### Group` 分组，可生成索引。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java:32`：桥不能调桥。
- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/deferred/DeferredToolCall.java:36`：直连工具不在 deferred catalog 时拒绝。
- `runtime/skills/bsk-browser/SKILL.md:39`：错误的 `tab select --tab-id`。
- `runtime/skills/bsk-browser/SKILL.md:46`：错误的“positional 不行”。
- `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:1574`：`--tab-id` 是全局参数。
- `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:2938`：`tab select [tab-id]` 收位置参数。
- `Cute-BrowserStack/adapter-host/src/bsk-cli.test.ts:961`：测试接受 positional。

### 11.2 数据库现场

```sql
-- 4021 第 2 步：实际失败但外层成功
select step_no, tool_name, status, left(tool_result, 120)
from ai_agent_tool_invocation
where run_id = 4021 and step_no = 2;

-- 内部子调用记录为 0
select count(*)
from ai_agent_tool_invocation
where tool_name like 'code_mode.%';
```

### 11.3 失败分布

| run | 任务 | 失败工具 | 次数 |
|---|---|---|---:|
| 4021 | 抓评论 + 写报告 | `code_mode`（浏览器接管 / Python 塞进 JS） | 5 |
| 4022 | OpenUI 图表 | `bash`（observation 路径）、`ToolCall`（直连工具） | 5 |
| 4024 | 补抓评论 | `code_execution`（KeyError）、`workspace_edit`（old_string） | 2 |

