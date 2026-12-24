---
title: ZCode 工具卡片视觉与展示协议对齐计划
type: plan
status: active
owner: wwz
created: 2026-12-17
last_reviewed: 2026-12-19
scope: domain + case + ui + docs
supersedes:
superseded_by:
---

# ZCode 工具卡片视觉与展示协议对齐计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

日期：2026-12-17  
参考实现：`D:\zcode\zcode\ZCode-main`  
改造范围：`Cute-agent-domain`、`Cute-agent-case`、`ui`、`docs`

## 0. 一句话

把 ZCode 的“**共享卡片外壳 + 按工具专用渲染器 + 窄字段展示协议**”移植到 Cute：
后端 `ToolDisplayProjector` 按 ZCode 每个工具真正展示的字段裁剪并投影，前端按 ZCode
对应 renderer 重做工具卡片；不保留旧的通用参数/结果展开和旧字段读取链路。

> 2026-12-20 更新：终端族已从旧的 `bash / command` 拆为
> `exec_command / write_stdin / code_execution / code_mode / host_cli` 五个独立
> `display.kind`，由 `ToolDisplayProjector` 分别投影、前端 `TerminalToolCall` 共用外壳
> 并按 kind 区分标签与摘要；`code_execution` 保留原来的 Python 入参代码展示，
> 出参直接接 `ExecuteOutput` 只展示最终结果，不再增加标题/按钮，投影层同时剥离
> `host.exec` / `code_execution` 的 JSON 包装与元数据。下文涉及旧 `bash / command`
> 的描述属于历史方案记录，当前实现以本段和 `docs/architecture/timeline-render-contract.md` 为准。

对齐工具：`Bash`、`Glob`、`Grep`、`WebFetch`、`WebSearch`、`TodoWrite`、`TaskStop`、
`SendMessage`、`EnterPlanMode`、`ExitPlanMode`、`AskUserQuestion`、`Skill`、MCP 系列工具。

## 1. 先确认一个关键事实

ZCode 前端不是“所有工具都由一个 `display` 大对象驱动”，而是两层：

1. **共享外壳**：`packages/ui/src/ToolCallBlocks/ToolLayout.tsx`、
   `ToolSummaryRow.tsx`、`ToolCallBody.tsx`、`packages/ui/src/components/ai-elements/tool.tsx`。
   统一负责图标、类别标签、主文本、次级文本、diff 计数、状态词、展开/收起、失败 tooltip。
2. **工具专用 renderer**：`packages/ui/src/ToolCallBlocks/resolveRenderer.ts` 按
   `toolIdentity` 的 family 分流到 `renderers/*.tsx`；每个 renderer 决定摘要行显示什么、
   是否可展开、展开区展示入参还是出参、用什么组件排版。

ZCode 的 `ToolResultDisplayPayload`（`apps/zcode-cli/packages/contracts/src/tools/tool-result-metadata.ts`）
只是**少量特殊工具的窄补充**（`file_diff`、`local_agent_message`、`task_stop`、`task_output`、
`respond_to_coordinator`、`cua`、`node_repl_images`、`mcp_tool`、`create_workflow`、
`bash_output`），不是所有工具的统一展示协议。多数 renderer 直接读 `toolCall.input/output`，
再由 `packages/ui/src/lib/toolDisplay.ts` 的 `buildToolDisplayModel` 决定
`showInput / showOutput / inlinePreview / showKind`。

Cute 已经选定“**canonical 行 + `output.display` 单一展示契约**”的方向
（见 `docs/architecture/timeline-render-contract.md`），所以本次不照抄 ZCode 的双源读取，
而是把 ZCode renderer 实际需要的字段**收进 `ToolDisplay` 的专用 kind**，让前端 renderer
只读 `display`。这样既对齐 ZCode 的展示结果，也保持 Cute 单源投影的边界。

## 2. 当前基线

### 2.1 Cute 现有链路

```text
工具执行结果 / artifacts
  -> ToolDisplayProjector.project(...)                 (domain)
  -> ToolDisplay 判别联合 + output.text                (domain)
  -> ConversationRowMapper                             (case)
  -> ToolCallPayload.output.display                    (wire)
  -> toolCardModel.ts                                  (ui)
  -> toolRegistry.tsx -> 专用 / Generic 卡片组件
```

关键代码：

- 投影器：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjector.java`
- 展示协议：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplay.java`
- 行映射：`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java`
- wire 类型：`ui/src/conversation/protocol/rows.ts`
- 卡片模型：`ui/src/conversation/render/toolCardModel.ts`
- 卡片分发：`ui/src/components/Dialogue/tools/toolRegistry.tsx`
- 通用卡：`ui/src/components/Dialogue/tools/GenericToolCall.tsx`
- 共享外壳：`ui/src/components/Dialogue/tools/ToolRow.tsx`
- 旧样式：`ui/src/styles/global-legacy.css` 中的 `.kimi-tool-*`

当前 `ToolDisplay` 只有 9 种：`text / command / file_diff / read / browser / deep_search /
agent / artifacts / mcp`。本次列出的 12 类工具里，只有 `AskUserQuestion`、MCP 有相对接近
ZCode 的专用卡；`Bash` 只是 `GenericToolCall` 内部特判；其余多数落到通用卡，
展开后把 Parameters / Result 的 JSON 全摊出来。

### 2.2 ZCode 的展示规则总表

先列总规则，逐工具细节见第 3 节：

| 维度 | ZCode 规则 |
|---|---|
| 摘要行 | 图标（`size-4 shrink-0 text-foreground-subtle`）+ 类别标签 + 主文本 + 次级文本 + diff 计数 + 失败状态词 + 箭头；单一 `gap-2`，整行 `text-ui-base` |
| 展开/收起 | 大多数行可展开；`search` 类不可展开；箭头默认透明，hover / focus / 展开才显示 |
| 失败态 | 摘要行尾显示带虚线下划线的状态词，hover 弹出错误 tooltip；不再同时摊开 Parameters 和 Result JSON |
| 入参/出参 | 多数专用卡不展示原始入参/出参 JSON，只展示 renderer 抽取后的字段；MCP 是少数展示“调用详情（参数）”的工具，且收在二级折叠里 |
| 文件 URL | 工具卡不展示内部文件服务 URL；只展示文件名、路径、摘要等展示事实 |
| 详情容器 | 展开区整体 `pt-2`；卡片主体用 `rounded-xl border border-border bg-panel` 或左侧导轨 `ml-2 border-l pl-3.5` |

## 3. 逐工具对齐表

下表“目标 display”是 Cute 投影器要产出的新契约；字段之外的数据不再发送给工具卡。

| 工具（Cute 名 / ZCode 名） | ZCode renderer | 摘要行 | 展开区展示内容 | Cute 当前差距 | 目标 display kind |
|---|---|---|---|---|---|
| `bash` / `Bash` | `renderers/execute.tsx` | 终端图标；类别“终端 / 正在执行”；次级文本是命令；无主文本 | `$ 命令` + 输出（`ExecuteOutput`：等宽、最多 5 行高、运行中自动吸底）；无输出显示“没有输出。”；不展示 Parameters/Result JSON、exit_code、produced_files | `GenericToolCall` 里特判 bash；命令取 `inputText`，输出取 `output.text`（清理后的 JSON），不是 stdout；`ToolDisplay.Command` 还带 exitCode/stdoutTail/stderrTail 等未使用字段 | `bash`：`command?`、`output?`、`truncated?` |
| `workspace_glob` / `Glob` | `renderers/search.tsx` | 搜索图标；类别“搜索 / 正在搜索”；主文本“查找 {pattern}”或“列出 {path}” | **不可展开**，不展示入参/出参；失败只在摘要行显示状态词 + tooltip | 走通用卡，可展开 Parameters/Result JSON | `search`：`mode: "list" \| "find"`、`query?`、`path?` |
| `workspace_grep` / `Grep` | `renderers/search.tsx` | 同上；主文本优先 pattern/query/path | 同上，不可展开 | 同上 | `search`：`mode: "find"`、`query?`、`path?` |
| `WebSearch` / `WebSearch` | `renderers/search.tsx` | 搜索图标；主文本“查找 {query}”（优先级 `search_query/searchQuery/query`） | 不可展开，不展示结果列表或 JSON | 走通用卡，展开参数和整段结果 | `search`：`mode: "find"`、`query?` |
| `WebFetch` / `WebFetch` | `renderers/search.tsx` | 搜索图标；主文本“查找 {url}”（`url` 优先于 `prompt`） | 不可展开，不展示网页正文/JSON | 走通用卡，展开参数和正文 | `search`：`mode: "find"`、`query?`（放 URL） |
| `TodoWrite` / `TodoWrite` | `renderers/todo.tsx` | 待办图标；类别“待办”；主文本是当前步骤标题（优先 `in_progress`）；次级文本 `已完成数/总数` | 步骤列表：每行状态图标（完成：绿色 CircleCheck；进行中：ArrowRight；待办：Circle）+ 标题；完成项删除线；**不展示 Parameters/Result JSON** | 走通用卡，展示原始 JSON | `todo`：`steps: [{ id, title, status }]` |
| `TaskStop` / `TaskStop` | `renderers/task-stop.tsx` | 停止图标；类别“停止任务 / 正在停止任务”；主文本 `taskId`（等宽） | 详情 `dl`：任务类型、任务描述（local_agent）或命令、结果文案；截断时提示“部分任务详情已截断。”；不展示原始 JSON | 走通用文本卡 | `task_stop`：`taskId?`、`taskType?`、`command?`、`message?`、`truncated?` |
| `SendMessage` / `SendMessage` | `renderers/send-message.tsx` | 发送图标；类别“消息 / 正在发送消息”；主文本 `summary`；次级文本“给 {to}” | 详情 `dl`：目标子智能体、摘要、消息正文；失败显示状态词 + tooltip；不展示原始 JSON | `resumed_background` 会变 Agent 卡，其余走通用文本卡 | `message`：`to?`、`summary?`、`message?`、`status?`、`error?`、`resultMessage?` |
| `EnterPlanMode` / `EnterPlanMode` | `renderers/plan-guidance.tsx` | 记事本图标；类别“已开启 Plan Mode”；无主文本 | 左侧导轨内的 markdown 指引（优先 output，再 input）；无 markdown 时只显示错误/输出；不展示 Parameters/Result JSON | 走通用卡 | `plan_guidance`：`markdown?` |
| `ExitPlanMode` / `ExitPlanMode` | `renderers/switch-mode.tsx` | 计划预览卡（不是摘要行）：标题“计划”、可选计划文件名、复制按钮、markdown 预览（最多 64 高 + 底部渐隐）、“查看完整计划”按钮打开侧栏 | 有 markdown 时显示计划预览卡；无 markdown 时只显示最小输出块；不展示 Parameters/Result JSON | 走通用卡；计划审批另有 HITL 行 | `plan`：`markdown?`、`planFilePath?` |
| `AskUserQuestion` / `AskUserQuestion` | `renderers/ask-question.tsx` | 问号图标；类别“正在询问 / 已询问”；无主文本；次级文本“N 个问题”或“未回答，已自动继续 / 未提供回答” | 左侧导轨：每题题干 + 答案文本；**不展示选项列表**；不展示原始 JSON | 已有 `AskUserToolCall`，但数据仍来自 HITL 模型/旧解析 | `ask_user`：`questions`、`answers?`、`autoContinued?` |
| `skill_view` / `Skill` | `renderers/skill.tsx` | 魔杖图标；类别“技能 / 正在运行技能”；主文本技能名（等宽）；次级文本参数 | 面板：`技能` + 技能名 chip、`参数` + 参数文本、输出文本或“没有输出。”；不展示 Parameters/Result JSON | 走通用卡 | `skill`：`name?`、`args?`、`output?`、`truncated?` |
| `mcp__{server}__{tool}` / MCP 工具 | `renderers/mcp.tsx` | 插头图标；类别固定“MCP”，`kindDetail` 是 server，`·` 分隔；主文本是格式化后的工具名 | **结果一级展示**：错误 / 短结果（单行 ≤160 字符非 JSON，直接一行）/ 长结果（代码块 + “结果”标题 + 换行/复制按钮）/ pending / 空态；**“查看调用详情”二级折叠**里才是工具说明 + 调用参数；pending/stopped 只显示摘要不可展开 | 已有 `McpToolCall` 接近 ZCode，但仍从 `inputText` / `output.text` 解析，且保留旧名字解析兜底 | `mcp`：`serverName`、`toolName`、`description?`、`parameters?`、`result?`、`progressText?`、`progressPercent?`、`truncated?` |

### 3.1 关键取舍

1. **Search 四件套完全折叠掉**：ZCode 认为搜索/抓取的入参只是查询条件、输出列表很长，
   卡片只保留一行“查找 X / 列出 X”，用户真正要读的内容让模型在正文里总结。
   Cute 现有“展开参数 + 整段结果”会制造大量噪音，本次直接对齐为不可展开。
2. **Bash 不显示 exit_code、stderr 分栏、duration、produced_files**：ZCode 只显示命令和
   输出正文；失败时用错误文案替换输出区。Cute 的账本和模型 observation 仍保留这些事实，
   只是工具卡不再展示。
3. **Todo / TaskStop / SendMessage / Skill / Plan 不再展示原始 JSON**：这些工具都有明确的
   业务字段，直接按 ZCode 的结构排版。
4. **EnterPlanMode 与 ExitPlanMode 分开**：前者是轻量指引卡，后者是计划预览卡；
   `ExitPlanMode` 的审批交互仍由 Cute 现有 HITL 行承载，本次只改工具卡本身。
5. **MCP 保持“结果优先、参数二级折叠”**：这是 ZCode 里唯一明确保留入参 JSON 的通用工具，
   但顺序必须是结果在前、调用详情在后。

## 4. 目标展示协议

### 4.1 `ToolDisplay` 判别联合（ui + Java 同步）

保留已有且仍需要的 kind：`text`、`file_diff`、`read`、`browser`、`deep_search`、`agent`、
`artifacts`、`command`（给未在本次范围的 `host_cli` / `code_execution` / `code_mode` 用）、
`mcp`（扩展字段）。

新增 / 调整：

```ts
export type ToolDisplay =
  | { kind: "text"; summary?: string; text?: string }
  | { kind: "command"; command?: string; exitCode?: number; summary?: string; stdoutTail?: string; stderrTail?: string; truncated?: boolean }
  | { kind: "bash"; command?: string; output?: string; truncated?: boolean }
  | { kind: "search"; mode: "list" | "find"; query?: string; path?: string }
  | { kind: "todo"; steps: Array<{ id: string; title: string; status: "pending" | "in_progress" | "completed" }> }
  | { kind: "task_stop"; taskId?: string; taskType?: string; command?: string; message?: string; truncated?: boolean }
  | { kind: "message"; to?: string; summary?: string; message?: string; status?: string; error?: string; resultMessage?: string }
  | { kind: "plan_guidance"; markdown?: string }
  | { kind: "plan"; markdown?: string; planFilePath?: string }
  | { kind: "ask_user"; questions: Array<{ id: string; question: string; answer?: string }>; autoContinued?: boolean }
  | { kind: "skill"; name?: string; args?: string; output?: string; truncated?: boolean }
  | { kind: "mcp"; serverName: string; toolName: string; description?: string; parameters?: unknown; result?: string; progressText?: string; progressPercent?: number; truncated?: boolean }
  | { kind: "file_diff"; path?: string; additions?: number; deletions?: number; patch?: string; truncated?: boolean }
  | { kind: "read"; path?: string; snippet?: string; notice?: string }
  | { kind: "browser"; url?: string; title?: string; summary?: string; steps?: BrowserStep[] }
  | { kind: "deep_search"; query?: string; stage?: "extend" | "search" | "chapter_summary" | "report"; queries?: string[]; chapters?: DeepSearchChapter[]; sources?: DeepSearchSource[]; answer?: string }
  | { kind: "agent"; agentId?: string; childSessionId?: string; status?: string; summary?: string; activity?: string[]; totalTokens?: number }
  | { kind: "artifacts"; summary?: string; files?: ToolDisplayFile[] };
```

约束：

- 每个新 kind 的字段都是封闭集合；投影器不塞原始 `toolResult`、`llmObservation`、内部 URL。
- `output.text` 对本次范围内的工具只作为兜底纯文本保留（复制/导出/未知回退），
  对应卡片 renderer **不得**读取 `inputText`、`output.text`、`input`、`artifacts` 来展示业务字段。
- `status`、`error.message` 继续留在 `ToolCallPayload` 行级，供摘要状态词和失败 tooltip 使用。
- 旧会话无需数据迁移：`ConversationRowMapper` 每次从账本事实重新调用
  `ToolDisplayProjector.project(...)`，旧行会自动得到新 display。

### 4.2 投影字段提取规则

| kind | 入参字段来源 | 出参字段来源 | 边界 / 备注 |
|---|---|---|---|
| `bash` | `input.command/cmd/script` | `result.stdout`，缺失回退 `result.output`；失败取错误文本 | 输出上限沿用 `MAX_TEXT`；`result.truncated` / `timed_out` 置 `truncated` |
| `search` | 按 ZCode 优先级：`search_query/searchQuery/query/pattern/path/url/prompt/target/name` | 不取结果 | `workspace_glob`/`workspace_grep` → `find`；列表工具 → `list` + `path`；WebFetch 取 `url` 优先于 `prompt` |
| `todo` | 优先 `result`，再 `input`；集合键 `todos/plan/steps/items`；步骤字段 `content/step/title/text/activeForm` + `status` | 同左 | 状态归一化 `pending / in_progress / completed`（兼容 `in-progress` 写法）；与 ZCode `packages/shared/src/tool-plan-adapter.ts` 同规则 |
| `task_stop` | `input.agent_id/task_id/shell_id` | `result.task_id/task_type/command/message` | 标准成功文案可压缩掉重复 command；message 上限 16KB |
| `message` | `input.to/summary/message` | `result.status/error/message` | 失败判定：`status=failed` 或行状态 error；字段上限 4KB |
| `plan_guidance` | `result` 的 `text/content/output`，缺失再取 `input` | 同左 | 只保留 markdown 文本；失败走行级 error |
| `plan` | `input.plan/text/content` + `input.planFilePath` | `result` 同名字段兜底 | 与 ZCode `lib/planToolCall.ts` 的提取顺序一致（ExitPlanMode 先 input 后 output） |
| `ask_user` | `input.questions`（题干/选项/多选） | 结果或 HITL 回答映射 | 只投影题干与答案文本；选项列表不进入工具卡 |
| `skill` | `input.skill/name`；参数 `args/arg/path/prompt/input` | 依次取 `output/text/content/message/rawOutput/result` | 只保留文本，不塞结构 JSON |
| `mcp` | 工具名拆 `mcp__{server}__{tool}`；参数取 `input`；说明来自 MCP 工具元数据 | 结果文本化；优先 `output.text` 或结果内容 | 结果与参数都要限长；参数放 `parameters` 供二级折叠 |

## 5. 后端改造清单

1. `ToolDisplay.java`：新增 `Bash`、`Search`、`Todo`、`TaskStop`、`Message`、`PlanGuidance`、
   `Plan`、`AskUser`、`Skill` record；扩展 `Mcp`（`description`、`parameters`、`result`、`truncated`）。
   所有 record 继续用 `@JsonInclude(NON_NULL)`，字段封闭。
2. `ToolDisplayProjector.java`：
   - 新增工具名集合与分支：`bash`、`workspace_glob/workspace_grep/WebSearch/WebFetch`、
     `TodoWrite`、`TaskStop`、`SendMessage`、`EnterPlanMode`、`ExitPlanMode`、
     `AskUserQuestion`、`skill_view`、`mcp__*`。
   - 每个分支只读取本工具需要的 input/result 字段，写入对应 display；
     不把完整 `resultMap` 或 `output.text` 塞进 display。
   - 复用现有 `cleanOutput` 仅作为 `output.text` 的兜底文本；卡片字段不再依赖它。
   - 保留 `sanitize` 对内部文件 URL 的剥离；`WebFetch` 的目标 URL 是用户需要确认的查询条件，
     属于 `search.query`，不是文件服务 URL。
3. `ConversationRowMapper.java`：确认 `ToolDisplayProjector.project(...)` 拿到 MCP 工具说明
   所需的元数据（若当前签名没有，扩展为显式传参，不在前端补查）。
4. `ToolObservationFormatter` / `ToolObservationBudget`：**本次不改模型面**；
   仅当某个新 display 需要的字段在 result 中不存在时，先核对账本原始输出，必要时只补投影读取。
5. 测试：
   - 扩写 `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/conversation/display/ToolDisplayProjectorTest.java`，
     每个新 kind 至少覆盖：正常、运行中、失败、截断、缺失字段。
   - 扩写 `ConversationRowPayloadWireTest`，确认新 kind 序列化字段封闭且不泄漏 URL。
   - 补 `ConversationRowMapperTest`：确认 canonical 行 `output.display.kind` 正确分流。

## 6. 前端改造清单

### 6.1 共享外壳

对齐 ZCode `ToolLayout` / `ToolSummaryRow` / `ToolCallBody`：

- 图标、类别标签、主文本、次级文本、`kindDetail`、`separator`、diff 计数、状态词的顺序与间距。
- 类别标签常态 `text-foreground-subtlest`，运行中走扫光渐变；成功/运行中不显示状态词，
  失败/停止才显示带虚线下划线的状态词 + 错误 tooltip（含复制按钮）。
- 箭头默认隐藏，hover / focus / 展开时显示；展开内容延迟 300ms 卸载，避免收起动画闪空白。
- 卡片主体样式统一到组件内 Tailwind 类（对齐 ZCode `rounded-xl border border-border bg-panel`
  与左侧导轨样式）；迁移完成后删除 `ui/src/styles/global-legacy.css` 中不再引用的 `.kimi-tool-*` 规则。

### 6.2 新增 / 重写专用 renderer

目录：`ui/src/components/Dialogue/tools/`

- `BashToolCall.tsx`：对齐 `renderers/execute.tsx`，只读 `display.kind=bash`。
- `SearchToolCall.tsx`：对齐 `renderers/search.tsx`，不可展开，只读 `display.kind=search`。
- `TodoToolCall.tsx`：对齐 `renderers/todo.tsx`，只读 `display.kind=todo`。
- `TaskStopToolCall.tsx`：对齐 `renderers/task-stop.tsx`，只读 `display.kind=task_stop`。
- `SendMessageToolCall.tsx`：对齐 `renderers/send-message.tsx`，只读 `display.kind=message`。
- `EnterPlanModeToolCall.tsx`：对齐 `renderers/plan-guidance.tsx`，只读 `display.kind=plan_guidance`。
- `ExitPlanModeToolCall.tsx`：对齐 `renderers/switch-mode.tsx`，只读 `display.kind=plan`；
  复用现有“打开计划侧栏”回调。
- `SkillToolCall.tsx`：对齐 `renderers/skill.tsx`，只读 `display.kind=skill`。
- `AskUserToolCall.tsx`：改为只读 `display.kind=ask_user`，保持 HITL 交互行不变。
- `McpToolCall.tsx`：改为只读 `display.kind=mcp`（含 `description/parameters/result`），
  删除从 `inputText`/`output.text` 解析和旧工具名兜底分支；保留紧凑结果 / 代码块 / 复制 / 换行 /
  二级“查看调用详情”结构。

### 6.3 模型与分发

- `ui/src/conversation/protocol/rows.ts`：同步 `ToolDisplay` 新 kind。
- `ui/src/conversation/render/toolCardModel.ts`：`presentation` 新增 `bash / search / todo /
  task_stop / message / plan_guidance / plan / ask_user / skill`；`switch (display.kind)`
  直接映射，不再对本次范围工具走 generic。
- `ui/src/components/Dialogue/tools/toolRegistry.tsx`：注册新 renderer。
- `GenericToolCall.tsx`：删除 bash 特判和不再使用的参数/结果分支；只保留给未知工具 /
  非本次范围工具的通用兜底。
- `toolMeta.ts`：删除只为旧分支服务的别名与摘要猜测；保留 fallback 所需的最小归一化。

### 6.4 删除清单（不留兼容）

- 删除本次范围工具走通用卡时的“参数 + 结果 JSON 全展开”路径。
- 删除 `GenericToolCall` 里的 bash 特判、`toolPreviewSource` / `toolStreamPreview` 中
  只为旧路径服务的分支（确认无其他引用后删除）。
- 删除 `McpToolCall` 的 `inputText` 解析、旧 `parseMcpToolName` 兜底（若投影器已保证
  `serverName/toolName`）。
- 删除迁移后无引用的 `.kimi-tool-*` 旧样式块和对应旧测试。

## 7. 分阶段实施与验证

### 阶段 0：契约与样例固定

1. 用当前账本 / 真实运行收集 12 类工具 + MCP 的 input/result 样例（含成功、失败、运行中、截断）。
2. 先写投影器目标样例测试（红），明确每个 kind 的字段。

验证：`mvn -pl Cute-agent-domain test -Dtest=ToolDisplayProjectorTest -DskipTests=false` 先失败（预期）。

### 阶段 1：后端投影器 + wire

1. 扩展 `ToolDisplay.java`、`ToolDisplayProjector.java`、`ConversationRowPayload` 相关序列化。
2. 更新 `ConversationRowMapper` 调用与 MCP 元数据传参。
3. 补齐 domain/case 测试。

验证：

```powershell
mvn -pl Cute-agent-domain -am test -Dtest=ToolDisplayProjectorTest -DskipTests=false
mvn -pl Cute-agent-case -am test -Dtest=ConversationRowMapperTest -DskipTests=false
```

### 阶段 2：共享外壳 + 专用 renderer

1. 先做 `ToolRow` / 展开动画 / 失败 tooltip 对齐。
2. 按工具逐个替换 renderer，并同步 `toolCardModel.ts`、`toolRegistry.tsx`。
3. 删除对应旧通用分支与旧样式。
4. 补组件测试：`toolCardModel.test.ts`、`toolRegistry.test.ts`、新组件 DOM 断言。

验证：

```powershell
cd ui
pnpm exec tsc -b --pretty false
pnpm exec eslint src/conversation src/components/Dialogue/tools
pnpm exec vitest run src/conversation src/components/Dialogue/tools
```

### 阶段 3：MCP / AskUser 收口与清理

1. 对齐 MCP 的结果优先、参数二级折叠。
2. AskUser 工具卡只读 `display.kind=ask_user`，HITL 交互行不动。
3. 清理旧 CSS、旧解析函数、旧测试与无用导入。

验证：全量 `tsc`、`eslint`、`vitest` 通过；`rg "kimi-tool-"` 确认无残留引用。

### 阶段 4：真实浏览器验收

用 Orca 一键启动脚本启动项目，用 Ego 浏览器逐项验收：

1. 触发 `Bash`：运行中自动吸底、完成显示输出、失败显示错误 tooltip、无 exit_code/文件列表。
2. 触发 `Glob` / `Grep` / `WebSearch` / `WebFetch`：只有一行“查找/列出”，不可展开。
3. 触发 `TodoWrite`：步骤列表、当前项、完成计数、完成项删除线。
4. 触发 `TaskStop` / `SendMessage`：摘要与详情字段正确，无原始 JSON。
5. 触发 `EnterPlanMode` / `ExitPlanMode`：指引卡与计划预览卡；计划按钮能打开侧栏。
6. 触发 `AskUserQuestion`：题干+答案，不显示选项列表；HITL 行仍可作答。
7. 触发 `skill_view`：技能名、参数、输出文本。
8. 触发 MCP 工具：短结果/长结果/错误态；参数在“查看调用详情”二级折叠。
9. 刷新会话与回放：同一工具卡展示一致，无旧样式回退。

记录截图到 `C:\Users\WWZ\ego\cute-tool-card-alignment-20261217`。

## 8. 文档同步

代码修改同轮更新：

- `docs/architecture/timeline-render-contract.md`：新的 `ToolDisplay` 判别联合与逐工具展示契约。
- `docs/architecture/frontend-architecture.md`：renderer 分发与“只读 display”约束。
- `docs/reference/tool-catalog.md`：工具卡展示归类更新（`TodoWrite`、`TaskStop`、`SendMessage` 等）。
- `docs/reference/test-suite-map.md`：新增保护测试映射。
- `docs/product/feature-matrix.md`：用户可见的工具卡变化。

收尾运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 9. 边界与风险

1. **不改模型面**：`ToolObservationFormatter` / `ToolObservationBudget` 不在本次范围，
   工具返回值给 Agent 看的内容保持不变；本次只改前端展示投影器。
2. **不改 HITL 交互协议**：`AskUserQuestion` 和 `ExitPlanMode` 的审批/回答仍走现有 HITL 行与续跑链路，
   只对齐工具卡展示。
3. **Read / Edit / Agent / Browser / DeepSearch 不在逐工具移植清单内**：共享外壳样式变化会覆盖它们，
   但不改它们的业务字段；若共享外壳改动影响现有测试，按对齐后的 ZCode 规则更新断言。
4. **MCP 说明字段来源**：如果当前 `ConversationRowMapper` 没有 MCP 工具描述，
   需要在投影器调用处补传 MCP 注册表元数据，不能在前端二次请求。
5. **旧会话**：读取时重新投影即可得到新 display；不做旧 kind 的兼容 renderer，
   未知/无结构化事实的行继续落到最小 `text` 兜底。

## 10. 验收标准

- 12 类工具 + MCP 的摘要行、是否可展开、展开区字段、失败态均与 ZCode 对应 renderer 一致。
- 后端 `ToolDisplayProjector` 输出的新 display 只含上表字段；卡片不再读原始 input/output JSON。
- 工具卡不再展示内部文件 URL、原始 Parameters/Result JSON、无关 envelope 字段。
- 前端无旧 `.kimi-tool-*` 工具卡样式和旧通用分支残留。
- `tsc`、`eslint`、目标 `vitest`、domain/case Maven 测试、`check-docs.ps1` 全部通过。
- Ego 浏览器完成第 7 阶段验收并保留截图证据。
