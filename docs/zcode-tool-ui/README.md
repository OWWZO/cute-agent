# ZCode 工具卡 UI 对齐（视觉 / 动效）

对照源码：`D:\zcode\zcode\ZCode-main\packages\ui\src\ToolCallBlocks`
落地位置：`ui/src/components/Dialogue/tools` + `ui/src/global.css`

> 交互演示页：同目录 `index.html`（自包含，直接浏览器打开；含 before/after 对照与四项动效实时演示）

---

## 一、ZCode 的工具卡体系（读源码结论）

### 1. 三层骨架

| 层 | 文件 | 职责 |
| --- | --- | --- |
| 分流 | `ToolCallBlocks/resolveRenderer.ts` | `tool identity → renderer`。先按 `kind`（changesGroup / executeGroup / cuaGroup）→ 再按工具名特例（workflow / models / escalate）→ 再按 family switch |
| 骨架 | `ToolCallBlocks/ToolLayout.tsx` | `Collapsible` + 展开态管理。`autoOpen` / `autoCollapseOnComplete` / `persistOpenKey`（模块级 Map 持久化展开态）/ 收起时延迟 300ms 卸载 children（保 Radix 高度动画） |
| 摘要行 | `ToolCallBlocks/ToolSummaryRow.tsx` | `[图标] [类别标签] [kindDetail] [来源标] [主文本] [次文本] [diffCount] [状态词] [箭头]` |

### 2. 摘要行的视觉契约（**这是本次对齐的核心**）

```
图标      size-4 (16px)          text-foreground-subtle
类别标签  font-medium nowrap     text-foreground-subtlest（最浅一档）
                                ↓ 运行中换成 animated-gradient-text 扫光
主文本    文件 chip              text-foreground-subtle，16px 文件类型图标 + 截断文件名
次文本    父目录路径             text-foreground-subtlest，容器 <360px 时隐藏
diffCount font-mono tabular-nums +A 绿 / −B 红，数字走 FlipMetricValue 逐字符翻页
状态词    仅失败态显示           虚线下划线 + tooltip（可复制错误），不占常态空间
箭头      ChevronRightIcon       opacity-0 → hover/focus/expanded 时 opacity-100，紧贴文字
```

**关键点：整行无边框、无底色、无圆角**，是一段左对齐内联文本（`inline-flex self-start`），
展开区才由内容自己带卡片。这与 Reactor-agent 原有的「带边框卡片 + 状态图标 + 右侧时间」是两套观感。

### 3. 动效清单

| 动效 | ZCode 实现 | 触发 |
| --- | --- | --- |
| 类别标签扫光 | `.animated-gradient-text`：300% 渐变 + `gradient-flow 4s linear infinite` | 工具运行中 |
| 数字翻页 | `FlipMetricValue`：逐字符槽位，`rotateX -90→0` / `0→90`，160ms `cubic-bezier(.4,0,.2,1)` | `+A −B` 数值变化 |
| 摘要滚动 | `QueuedSummaryContent`：`y: 0.8em → 0 → -0.8em`，300ms 过渡 + 500ms 停留，最多排队 2 条 | 新的工具卡出现 |
| 卡片入场 | `[data-zcode-tool-stream-animate="true"]` → `zcode-stream-text-in 900ms`，按 `toolId` 去重只播一次 | 流式新增工具 |
| 命令输出吸底 | `ExecuteOutput`：程序吸底 + 用户上滚即冻结，回到底部恢复跟随 | 终端输出流式增长 |

> 上表是 ZCode 侧的清单。**摘要滚动**与**卡片入场**在 Reactor 的落地见第九批（§9.2 / §9.4）——
> 这两个动效本批之前一直缺失（Reactor 是硬切 / 直接出现）。

---

## 二、第一批：摘要行对齐

范围限定为**视觉 / 动效对齐**：不改组件结构与 registry 分流。

### 改动文件

| 文件 | 改动 |
| --- | --- |
| `ui/src/global.css` | 重写 `.kimi-tool-row` 摘要行样式（去卡片化 / hover 箭头 / 扫光 / 箭头尺寸 / 字体）；新增 `.kimi-tool-diff*`；`.kimi-tool-row-body-pad` 去底色与顶部分隔线；新增 `--tool-sweep-strong/soft` 亮暗令牌；移动端媒体查询移除工具行的 `padding-inline` |
| `ui/src/components/Dialogue/tools/FlipMetricValue.tsx` | **新增**。逐字符 3D 翻页数字原语，移植自 ZCode `components/ui/flip-metric-value.tsx` |
| `ui/src/components/Dialogue/tools/ToolDiffCount.tsx` | **新增**。`+A −B` 计数节点，等价于 ZCode `renderers.tsx` 的 `renderDiffCount` |
| `ui/src/components/Dialogue/tools/ToolRow.tsx` | 新增 `is-running` 状态类；新增可选 `chipNode?: ReactNode`（富节点 chip，`chip` 字符串退为兜底） |
| `ui/src/components/Dialogue/tools/toolDiff.ts` | 抽出 `formatDiffStats()`，成为 `+A −B` 文案的**唯一**格式化入口 |
| `ui/src/components/Dialogue/tools/EditToolCall.tsx` | diff 统计只算一次（原先 `formatEditDiffChip` 内部会再跑一遍 O(n·m) LCS），chip 改走 `chipNode` |
| `ui/src/components/Dialogue/tools/GenericToolCall.tsx` | 同步接入 `chipNode`，保证 registry 分流变化时语义不退化 |

### 四项动效的落地位置

1. **去卡片化** — `.kimi-tool-row` 去掉 `background/border/border-radius`；`.kimi-tool-row-body-pad` 去掉底色与 `border-top`；悬停不再铺底色，只做文字提亮。失败态从「描红边框」改为「类别标签染红」。
2. **hover 箭头** — `.kimi-tool-row-toggle` 默认 `opacity: 0`，`:hover` / `:focus-within` / `.is-open` 三种状态浮出；同时把 `.kimi-tool-row-head-main` 从 `flex: 1` 改为 `flex: 0 1 auto`、去掉 `.kimi-tool-row-trailing` 的 `margin-left: auto`，让箭头与 `+A −B` 紧跟摘要文字而不是被推到右边缘。
3. **运行扫光** — `.kimi-tool-row.is-running .kimi-tool-row-name` 复用 ZCode 的 300% 渐变 + 4s 循环；亮暗两套 `--tool-sweep-strong/soft` 令牌保证 `background-clip: text` 不出色偏；`prefers-reduced-motion` 下回落为静态色。
4. **diff 翻页数字** — `ToolDiffCount` + `FlipMetricValue`，等宽 + `tabular-nums`，位数变化时行宽不抖。

### 刻意保留的偏差

- **成功态不显示任何状态图标**（已在后续批次完成对齐）。`StatusDot` 组件仍被
  Dock / AgentDetailPanel / Timeline 使用，只是从 `ToolRow` 摘除；**不要恢复 ✓/✗**。
- **`ToolGroup` 折叠组保留**。ZCode 用 `ml-2 border-l pl-3.5` 的左侧竖线表达嵌套，Reactor-agent 用折叠组 + 同组行之间的极淡分隔线；两者语义不同，未合并。

---

## 三、第二批：展开体（入参 / 出参）对齐

第一批只覆盖摘要行，展开体仍是另一套观感。本批把**展开体做到 1:1**。

### 根因：ZCode 有一层展示策略，Reactor 没有

ZCode 的 `lib/toolDisplay.ts` 按工具族（diffTool / read / write / genericImage /
execute / search / goal / nodeRepl + 默认）产出一组布尔值
`showInput` / `showOutput` / `showKind`，再由 `ToolCallBody.tsx` 按固定顺序排布：
`inlinePreview → planResult → Parameters → Result → kind`。

三条容易漏掉的规则：

- **有 `inlinePreview` 就把 `showInput` 关掉**（避免 `old_string`/`new_string` 整坨 JSON 顶上来）
- **任何错误态一律 `showInput: false`**，且 `showOutput: true` 只留错误文本
- `execute` / `search` / `goal` / `nodeRepl` 一律 `showInput: false`

Reactor 没有这一层，条件散在各卡里。本批把这套语义**内联**进每张卡（未引入策略层）。

### 新增原语

| 文件 | 职责 |
| --- | --- |
| `ui/src/lib/patchPreview.ts` | unified diff → 轻量预览行：剥协议头、分类增删、超 800 行插截断 marker |
| `ui/src/lib/shikiTokens.ts` | `tokenizeCode` + `tokenStyle`，从 `KimiCodeFence` 抽出共用 |
| `ui/src/lib/subagentColors.ts` | 子代理名字散列着色，**算法必须与 ZCode 一致** |
| `ui/src/components/ui/ScrollFadeViewport.tsx` | 滚动渐隐视口（`mask-image`，24px 带） |
| `tools/LightweightDiffPreview.tsx` | 行级 diff 渲染：底色 + 3px 状态条 + 行号 gutter |
| `tools/EditInlineDiffContent.tsx` | 首帧纯文本 + 异步补 shiki token |
| `tools/ToolParametersBlock.tsx` | `Parameters` 段（对齐 `ToolInput`） |

### 展开体视觉契约（**改这些前先读**）

```
段标题      Parameters / Result / Error
            14px 大写 + tracking-wide + --color-foreground-subtle（UI sans）
段容器      max-h 240px · overflow auto · radius 8px · **无描边**
            底色 color-mix(--color-muted 50%, --color-surface)  ← ZCode 的 bg-muted/50
失败态      只渲染错误文本，**不渲染结构化输出**（UI sans，不是等宽）
无输出      **整段不渲染**（不是「暂无输出」占位）
内联 diff   外层 max-h 240px + 描边 12px 圆角 + --color-surface-raised
            内层 --color-surface；增删只靠 行底色 14% / 3px 状态条 / 行号着色
            **不渲染 +/- 协议 marker**；非换行模式由内层统一算 max-content 宽度
原始 JSON   仅在卡片为空时出现，`<pre>` + radius 12px + --color-surface-raised + 11px
execute 空态 一行等宽次浅色文本，**不套卡片**
```

⚠️ `.kimi-tool-row-body-pad` 的 `font` 是等宽。段标题 / MCP 标题 / 错误文本 /
MCP compact 结果在 ZCode 那边都是 UI sans，必须显式 `font-family: var(--font-ui)` 拉回来。

### 各卡展开体的最终形态

| 卡 | 展开体 |
| --- | --- |
| Read | **空**。`canToggle=false` + `content=null`，失败态也不给展开入口 |
| Edit 单文件 | 有 patch → **只有内联 diff**（Parameters 被关掉）；无 patch → Parameters + Result；失败 → 只有 Error |
| Edit 多文件 | 主行只做总览（文件 chips 与总 diffCount 在折叠/展开态均常驻），逐文件子卡挂在 `border-l` 导轨下，各自带自己的 diff |
| Write | 合成「整文件新增」patch（`buildWriteDiffCode`）走内联 diff |
| Bash | `$ 命令` + `ScrollFadeViewport` 吸底输出；无输出时一行文本 |
| MCP | **结果一级**（compact / 错误 / 空态三分支）+ **「调用详情」二级折叠**装参数 |
| Agent | **空**。`canToggle=false`，整行可点 → 打开右侧 `AgentDetailPanel` |
| AskUser | 只有**题干 + 答案文本**（`.kimi-au-list` 左导轨），**不渲染选项列表**（第四批改） |
| 兜底 | 卡片为空时才铺 `<pre>` 原始 JSON，**无段标题** |

### 两处刻意的偏离

- **入参流式预览保留**（`.kimi-tool-arg-stream`）。ZCode 流式期间只显示摘要行，
  没有逐字铺开参数的形态；本项目保留它，因为它只在参数未成形时出现，不影响完成态视觉。
- **兜底原始 JSON 的触发条件折算过**。ZCode 的判据是「有没有 inlinePreview」——
  那边 Glob/Grep/WebFetch 都有专用 renderer 不会走到 fallback；本项目这些工具共用
  `GenericToolCall`，照抄字面判据会给每张搜索卡挂一份原始 JSON 转储，
  因此按「卡片是否为空」等价折算。

---

## 四、ZCode 独立工具卡 renderer 清单（37 个）

**先纠正一个数**：`ToolCallBlocks/renderers/` 目录共 **62 个文件**，但其中只有 **37 个**是「能被独立分流的工具卡」，
其余 25 个是私有子组件 / 纯函数（见本节末）。上一版本写的「60 个」是把目录文件数当成了卡片数。

- **35 个** 走聊天主路径：`ToolCallBlocks/resolveRenderer.ts` 直接 import 并返回。
- **2 个** 走旁路：`cron-create.tsx` / `offpeak-create.tsx` 由 `v4/ConversationTurnGroup.tsx` 渲染。

「本次」列 = 该形态在 Reactor-agent 里有对应工具且本次做了视觉对齐；「—」= ZCode 专有能力，Reactor-agent 暂无。

### 3.1 文件 / 终端 / 搜索

| 触发工具 | renderer | 摘要行形态 | 展开区 | 本次 |
| --- | --- | --- | --- | --- |
| `Read` | `read.tsx` | SearchIcon +「读取 / 正在读取」+ 文件 chip（按后缀着色图标 + 截断文件名）+ 父目录；chip 可点开代码查看器 | 无（`canToggle: false`） | 已对齐 |
| `Write` / `Edit` / `ApplyPatch` | `edit.tsx` | PencilIcon +「写入 / 编辑 / 删除 / 已编辑…」+ 文件 chip + `+A −B`；多文件时主行显示「N 个文件」 | 内联 diff 预览（`EditInlineDiffContent`，首帧纯文本 + 异步补 Shiki token）；多文件时每文件拆一个子卡 | 已对齐 |
| `Bash` | `execute.tsx` | SquareTerminalIcon +「终端 / 正在执行」+ 等宽命令（收起态用 sans） | 边框卡片：`$ 命令` + `ExecuteOutput`（`max-h-[5lh]`，程序吸底 + 用户上滚即冻结） | 已对齐 |
| `Glob` / `Grep` | `search.tsx` | SearchIcon +「搜索」+ 一整句「在 X 中查找 Y」/「列出 X」 | 无（`canToggle: false`） | 已对齐 |
| `WebSearch` | 独立 `web_search` 卡 | SearchIcon +「聚合检索「query」」+ 右侧耗时 | 站点 favicon、标题链接与域名列表（可展开） | 已对齐 |
| `WebFetch` | 独立 `web_fetch` 卡 | 外链图标 +「阅读 `<domain>`」+ 外链图标 + 右侧耗时 | 无；整段可点击新标签打开抓取 URL | 已对齐 |
| —（复合 `kind: executeGroup`） | `execute-group.tsx` | SquareTerminalIcon +「终端」+「N 个命令 / N 个失败 / N 个已停止」 | 列各条命令 | — |
| —（复合 `kind: changesGroup`） | `changes-group.tsx` | PencilIcon +「更改」+「N 个文件 / N 个工具」 | 列各文件变更（`QueuedSummaryContent` 摘要滚动的主用例） | — |

本项目终端族适配（2026-12-20）：`exec_command` / `write_stdin` / `code_execution` /
`code_mode` / `host_cli` 各自拥有独立 `display.kind`，前端共用 `TerminalToolCall`
但分别显示「执行命令 / 终端写入 / 运行 Python / 运行 JS / 主机 CLI」，不再共用旧的
`bash / command` 展示类型。摘要主文本优先展示模型填写的 `intent`（调用目的），
摘要主文本在折叠和展开都常驻显示，不会在展开后收回（有 `intent` 显示 `intent`，
缺失时回退到命令 / 源码首行）；所有工具卡的头部摘要、次级文本、文件 chips 与 diff
计数都遵循同一规则；展开后的命令 / 代码与输出统一使用 `text-ui-caption`
（13px，输出 `leading-5`），比摘要行小一档，贴近 ZCode 终端卡的阅读密度。
`code_execution` 保留原来的 Python 入参代码展示，只把出参
收敛为最终输出正文：代码/命令下方直接接 `ExecuteOutput`，不再增加「结果」标题或
额外操作按钮，也不展示状态、截断或同步等附加字段。投影层会从 `code_mode` /
`code_execution` 的结构化结果中提取 `stdout`、`stderr`、`result`、`preview` 等
最终文本，剥离 `exit_code`、`duration_ms`、`truncated`、`hostExec*` 等包装字段，
避免把 JSON 信封直接展示给用户；`code_mode` 有主输出字段时只展示该字段，不再铺开
外层诊断字段。

Browser / 产物卡适配（2026-12-20）：`browser` 把 `args` 按 shell 引号规则拼成一条 CLI
命令，摘要同样在折叠与展开态常驻显示，展开后显示 `$ 命令` 与 `ExecuteOutput`（字号
与终端卡一致）；失败时从 `detail.stderr` 的 JSON 中取
具体 `error.message`，并让失败卡保持可展开。图片生成卡只保留图片文件引用，在工具行
下方显示缩略图小窗，不再渲染“图片生成完成”文本；OCR 只显示识别文本，调用详情只保留
`file_path`。旧 `Bash` 历史记录也映射为执行命令卡，避免直接展示 JSON 信封。

Web 搜索卡适配（2026-12-20）：`WebSearch` 从通用 `search` 拆出独立 `web_search`
展示卡。折叠态为 SearchIcon +「聚合检索「query」」+ 右侧耗时（`14.0s`）；展开后
按 `ml-2 border-l pl-3.5` 左侧竖线列出结果，每行是站点 favicon（优先用搜索源返回的
`faviconUrl`，源未提供或加载失败时由后端 `/api/agent/favicon?domain=...` 解析首页声明与常见路径，
同域名并发合并并落盘缓存；仍失败回退域名首字母圆标）、
带下划线的标题链接和灰色域名，不展示 `snippet` / `provider` / `reminder` 等原始字段。
有有效 `publishedDate` 时显示短日期标签；`imageUrls` 非空时最多展示 3 张缩略图，
点击新标签打开原图，默认无图时不显示图片墙。箭头在该卡上常显，页面内其它普通搜索卡
保持原有不可展开单行摘要。DeepSearch 来源卡片（`SearchListRenderer`）复用同一个
`SearchSiteIcon` 图标回退与短日期标签，不展示 `author` / `timeFilter`。

Web 抓取卡适配（2026-12-20）：`WebFetch` 从通用 `search` 拆出独立 `web_fetch`
展示卡。折叠态为外链图标 +「阅读 `<domain>`」+ 外链图标，右侧显示耗时（`5.8s`）；
有 URL 时整段渲染为 `<a target="_blank" rel="noopener noreferrer">`，点击直接跳转
模型实际抓取的页面。不展示 `content` / `prompt` 等原始字段，失败时保留具体错误原因。

### 3.2 待办 / 提问 / 计划 / 模式 / 上下文 / 技能

| 触发工具 | renderer | 摘要行形态 | 展开区 | 本次 |
| --- | --- | --- | --- | --- |
| `TodoRead` / `TodoWrite` | `todo.tsx` | ListTodoIcon +「待办」 | 逐项 `CircleIcon`（未完成）/ `CircleCheckIcon`（完成）状态行 | — |
| `AskUserQuestion` | `ask-question.tsx` | CircleHelpIcon +「正在询问 / 已询问」+「N 个问题」 | **只有题干 + 答案文本**（左导轨），不渲染选项列表 | 已对齐 |
| plan-guidance | `plan-guidance.tsx` | NotepadText + 计划标题 | 计划文本块（走 `ToolCallBody` 的 `planResult` 分支） | — |
| 模式切换 | `switch-mode.tsx` | ArrowRightIcon + NotepadTextIcon +「切换模式」+ 目标模式 | 无（不可展开）；带 CopyIcon 复制按钮 | — |
| `ReadSessionContext` | `read-session-context.tsx` | BookOpenTextIcon +「会话上下文」+ 查询串 | 条目列表 / 空态「无结果」 | — |
| `Skill` | `skill.tsx` | WandSparkles +「技能」+ 技能名（未知技能降级文案） | 技能参数 + 输出 / 无输出 | — |

### 3.3 消息 / 任务控制 / 子代理 / 代码执行 / MCP

| 触发工具 | renderer | 摘要行形态 | 展开区 | 本次 |
| --- | --- | --- | --- | --- |
| `SendMessage` | `send-message.tsx` | SendIcon +「消息 / 正在发送 / 已发送 / 发送失败 / 已拒绝 / 已停止」+「给 {目标}」+ 摘要 | 消息正文 | — |
| `RespondToCoordinator` | `respond-to-coordinator.tsx` | ReplyIcon +「回复 / 正在回复 / 已排队」 | 无 | — |
| `TaskOutput` | `task-output.tsx` | FileOutputIcon +「任务输出 / 运行中 / 超时 / 任务失败」 | 输出正文 | — |
| `TaskStop` | `task-stop.tsx` | CircleStopIcon +「停止任务 / 正在停止」+ 目标任务类型 | 详情 | — |
| `Agent` / `Task` | `agent.tsx` | BotIcon + 子代理名 + 提示词段落；后台运行时追加活动流（启动中 / 已启动 / 启动失败 / 运行中等待 / 收到活动） | 子工具轨迹；**运行中自动展开、`running → completed` 边沿自动收起一次** | — |
| `js` / `js_reset` / `js_add_node_module_dir` / `mcp__node_repl__*` | `node-repl.tsx` | SquareMousePointerIcon +「Node.js / 正在执行代码 / 已重置操作环境 / 正在配置运行目录 / 操作失败」 | 结果 + `nodeReplImageGrid` 图片网格 + 执行细节抽屉 + 完整结果外链 | — |
| 任意 MCP 工具 | `mcp.tsx` | PlugIcon + 工具名 +「工具说明」 | 调用参数 + 结果；可折叠 / 复制结果 / 切换自动换行 | — |

### 3.4 CUA 电脑操作 / Goal / 模型目录

| 触发工具 | renderer | 摘要行形态 | 展开区 | 本次 |
| --- | --- | --- | --- | --- |
| CUA 单动作 | `cua.tsx` | MousePointerClick + 动作描述 + 元素目标 / 坐标目标 + app 名 | 详情（`cuaDetails`）+ `CuaScreenshotSection` 截图区；失败走 `cuaErrorDetails` | — |
| CUA 分组（`kind: cuaGroup`） | `cua-group.tsx` | MousePointerClick +「N 个事件 / N 条消息」+ 完成标签；标签走 `cua-group-gradient-text`（1s 循环，比常规扫光快 4 倍） | 渲染成一段带助手消息与推理的过程流 | — |
| `GoalRead` | `goal.tsx` | GoalIcon +「Goal」 | Goal 条目列表 | — |
| `ListModels` | `list-models.tsx` | Cpu + 模型目录摘要 | provider 分组的模型清单 | — |

### 3.5 工作流族（10 个）

| 触发工具 | renderer | 摘要行形态 | 本次 |
| --- | --- | --- | --- |
| `CreateWorkflow` / `AmendWorkflow` | `create-workflow.tsx` | ChevronRightIcon + RotateCcwIcon + 工作流名 +「已编译」+ 脚本 / 图（超限截断） | — |
| `submit_result` | `submit-result.tsx` | ClipboardCheckIcon +「提交中 / 已提交 / 被拒绝 / 已停止」+ 结果标题 | — |
| 保存工作流 | `save-workflow.tsx` | Save +「保存中 / 已保存」+ 工作流名 + 覆盖标记 + 作用域（全局 / 项目） | — |
| 列出工作流 | `list-saved-workflows.tsx` | Library +「列出中 / 已列出」+ 计数 / 空态 + 作用域 | — |
| 列出运行记录 | `list-workflow-runs.tsx` | History +「列出中 / 已列出」+ 计数 / 空态 / 截断提示 | — |
| 查看运行 | `get-workflow-run.tsx` | Gauge +「获取中 / 已获取」+ 工作流名 + 步骤 + token 用量 | — |
| 恢复运行 | `resume-workflow-run.tsx` | RotateCcw + Workflow +「正在恢复」+ 前台 / 后台 + 提示 | — |
| 求值片段 | `eval-workflow-snippet.tsx` | FlaskConical +「校验中 / 已运行」+ 代码段 + 响应段 | — |
| 子代理提问 `escalate` | `escalate.tsx` | MessageCircleQuestion +「提问中 / 已提问」+ 问题 + 上下文 + 答案 | — |
| 主代理作答 `ResolveWorkflowQuestion` | `resolve-workflow-question.tsx` | MessageCircleReply +「正在回复 / 已回复」+ 问题 id + 答案 + 结果 | — |

### 3.6 自动化旁路（2 个，不走 `resolveRenderer.ts`）

| 触发工具 | renderer | 形态 | 本次 |
| --- | --- | --- | --- |
| 创建定时任务 | `cron-create.tsx` | `CronCreateAutomationCard`：ClockIcon + 调度表达式 + 任务名；由 `v4/ConversationTurnGroup.tsx` 渲染，不可展开 | — |
| 创建低峰任务 | `offpeak-create.tsx` | `OffPeakCreateTaskCard`：MoonIcon + 低峰窗口配置；同上 | — |

### 3.7 兜底

| 触发条件 | renderer | 形态 | 本次 |
| --- | --- | --- | --- |
| identity 无法识别 | `fallback.tsx` | WrenchIcon + `kind` 首字母大写 + `title`；展开出 `ToolCallBody` + **原始 JSON** `<pre>`（未命中 `inlinePreview` 时才显示） | 已对齐 |

### 3.8 其余 25 个文件（不独立分流）

**15 个组件**（随宿主 renderer 出现）：
`CuaScreenshotSection`、`EditInlineDiffContent`、`ExecuteOutput`、`WorkflowCardMetaLine`、
`agentPromptSection`、`cuaAppSummaryIcon`、`cuaDetails`、`cuaIcon`、`cuaListDetails`、
`get-workflow-run-roster`、`get-workflow-run-situation`、`nodeReplImageGrid`、
`workflow-diagnostics`、`workflow-draft-row`、`workflow-run-compact-card`

**10 个纯函数 / 常量**（无 UI）：
`agentHelpers`、`createWorkflowDisplay`、`createWorkflowInput`、`cuaAccessDetails`、`cuaActionDetail`、
`cuaErrorDetails`、`cuaResultState`、`cuaScreenshotDetails`、`cuaSummaryMessages`、`workflow-snippet-presentation`

> 另有 12 个顶层文件属于通用骨架而非 renderer：
> `ToolLayout.tsx`、`ToolSummaryRow.tsx`、`ToolCallBody.tsx`、`QueuedSummaryContent.tsx`、
> `ToolSnapshotFieldNotice.tsx`、`resolveRenderer.ts`、`renderers.tsx`、`shared.tsx`、
> `fileSummaries.ts`、`fileSummaryHeuristics.ts`、`fileSummaryTypes.ts`、`toolResultDisplay.ts`

---

## 五、第三批：编辑工具 diff 的上下文与真实行号

> 计划书：`plans/031-edit-diff-context-and-patch-renderer.md`

### 根因：上下文和行号是**后端给的**，前端算不出来

ZCode 的 `@@ -44,7 +44,7 @@` 里，`44` 是**文件真实行号**，前后 3 行上下文也是后端给的
（`ToolCallBlocks/fileSummaries.ts:40` 读 `rawOutput.display.structuredPatch`）。

Reactor 的 `workspace_edit` 原本只返回 `{path, replacements, charsBefore, charsAfter}`，
前端只能拿 `old_string` / `new_string` 两个**片段**做 LCS。2026-12-21 对齐 ZCode 后，
`workspace_write` / `workspace_edit` 后端直接返回结构化 `structuredPatch`（`DiffHunk[]`），
使用 `java-diff-utils` 对完整文件求差，固定 3 行上下文；展示投影再转成 unified diff：

| 维度 | 旧行为 | 现在 |
| --- | --- | --- |
| 上下文行 | 通常 0 行 | 前后各 3 行 |
| 行号 | 渲染序号 `index + 1` | hunk 头里的文件真实行号 |
| `replace_all` | 构造不出 diff → 退化成参数 JSON | 逐处替换各出一个 hunk |

### 数据流（**改这条链前先读**）

```
WorkspaceEditTool
  └─ WorkspaceStructuredPatch.create(originalFile, newContent)
       ├─ java-diff-utils 对完整文件按行求差
       ├─ 每个 delta 扩前后各 3 行上下文；相邻区间相接/重叠则并入同一 hunk
       └─ 超 1000 万字符 / 5 秒 → 返回空数组
  → data.structuredPatch（DiffHunk[]，每项 oldStart/oldLines/newStart/newLines/lines）
  → toolResult JSON
  → ToolDisplayProjector.fileDiff → WorkspaceStructuredPatch.toUnifiedDiff
  → display.patch（unified diff 字符串）
  → 前端 EditToolCall 取 model.display.patch 作为 backendPatch
  → buildEditDiffCode({ name, arg, backendPatch })  三级回退
       ① 后端 patch → ② 片段 LCS（缺失/无效投影）→ ③ null（参数 + 结果两段）
  → 展开体内联 diff / 右侧 PatchViewer
```

### 三条硬约定

1. **账本存结构化数组，投影给字符串**。`structuredPatch` 是 `DiffHunk[]`，与 ZCode 对齐；
   前端两个消费点只吃 unified diff 字符串（`getPlainTextPatchPreviewLines()` 与
   `@pierre/diffs` 的 `PatchDiff`），由 `ToolDisplayProjector.fileDiff` 统一转换。
2. **旧历史工具结果不迁移、不做运行时旧字段兼容**。新运行直接写入
   `filePath` / `structuredPatch`；旧会话的旧 `diff` 不保证按新结构完整展示。
   当前运行中 `backendPatch` 缺失或无效时，前端才回退到 `old_string/new_string` 片段 LCS。
3. **hunk 行号与计数必须和写盘内容一致**。截断说明行必须挂在最后一条 hunk 内部并同步加计数；
   裸挂在 hunk 之外会让 `@pierre/diffs` 报 `hunk line count mismatch` 并把整个 hunk 丢掉。

### 右侧渲染分两种 patch

| patch 形态 | 来源 | 渲染 |
| --- | --- | --- |
| 带 `@@ -44,7 +44,7 @@` | 后端 `structuredPatch` 经投影转为 `display.patch` | `PatchViewer`（`@pierre/diffs` 的 `PatchDiff`，真实行号 gutter + 红绿行） |
| 裸 `@@`（无行号区间） | 前端 LCS 回退（后端 patch 不可用时） | `DiffCodeFence`（原 markdown 围栏样式） |

判定入口是 `lib/patchPreview.ts` 的 `isPatchDiffCompatible()`。
**裸 `@@` 不能喂给 `PatchDiff`** —— `parsePatchFiles` 会得到 `hunks: 0`，面板一片空白。

`DiffCodeFence` **不要删**：markdown 的 ` ```diff ` 代码围栏还在用它，那是另一条链路。

### 大 patch 保护

`PatchViewer` 内超过 **1200 行 / 18 万字符**（与 ZCode `patchDiffPreview.ts` 同值）
退化成纯文本，不再跑 Shiki —— `PatchDiff` 是同步解析 + 高亮的，千行级会卡死主线程。

### 连带修掉的：成功态 edit 卡不再渲染 Result

ZCode 的 `diffToolStrategy` / `writeToolStrategy` 都是 **`showOutput: Boolean(errorText)`**：
成功态不渲染结构化结果，变更内容全部由 diff 承担。

Reactor 的 `EditToolCall` 原本无条件渲染 `<ToolOutputBlock>`，于是成功态会在内联 diff
下面再摊一份 toolResult 的 JSON。以前那份 JSON 只有 `{path, replacements, charsBefore, charsAfter}`
（噪音但不致命），**加了 `diff` 字段后就是一坨完整的 patch** —— 所以这条必须一起改。
现在只在 `status === "error"` 时渲染 `Error` 段。

---

## 六、第四批：AskUserQuestion 展开体对齐 + 移除轮次状态卡

### 6.1 删掉自造的「等待回答」卡片

Reactor 原先有一个 `ActionView/RunStatus.tsx`，在**对话流**（`Dialogue/index.tsx`）和
**右侧文件预览**（`ActionView/FilePreview.tsx`）各渲染一处，按轮次终态画一张大圆角彩色卡
（`SUCCESS` / `FAILED` / `STOPPED` / `TIMEOUT` / `WAITING_INPUT`）。

**ZCode 没有这个组件** —— 「等待用户回答」在 ZCode 里完全由 `AskUserQuestion` 工具卡承担
（摘要行 `正在询问`）。所以把 `WAITING_INPUT` 从 `STATUS_META` 移除，该状态返回 `null`，
黄色卡片不再出现。

⚠️ **只动了 UI 映射表**。状态机里的 `WAITING_INPUT`（`streamState.ts` /
`useConversationStream.ts` / `askUserRestore.ts` / `planApprovalRestore.ts`）
以及会话列表和过程折叠的「等待回答」文案（`pages/Home/RecentSessionList.tsx` /
`Dialogue/ReplayDisclosure.tsx`）**都不受影响**，不要顺手改。

`FAILED` / `STOPPED` / `TIMEOUT` 三种异常态**保留**：它们是错误反馈，
不属于「问用户问题的工具」，删掉会让失败轮次彻底没有可见信号。

### 6.2 展开体改成「题干 + 答案」

ZCode `renderers/ask-question.tsx` 的 `renderContent`：

```tsx
<div className="ml-2 space-y-2 border-l border-border pl-3.5">
  {data.questions.map((question) => (
    <div key={question.id} className="space-y-1">
      <p className="text-ui-base font-medium leading-5 text-foreground">{question.question}</p>
      <p className="text-ui-base leading-5 text-foreground-subtle">
        {getAskUserQuestionAnswerText(question, answers, noAnswerText)}
      </p>
    </div>
  ))}
  {data.questions.length === 0 ? <p>{noAnswerText}</p> : null}
</div>
```

**没有选项列表。** Reactor 原来铺的是完整选项（`○ ● □ ■` + label + description +
自定义文本 + 「已回答」），现在收敛成同一形态：

- 容器 `.kimi-au-list`：`gap 8px` + `margin-left 8px` + `padding-left 14px` + `border-left`
- 每题 `.kimi-au-block`：`gap 4px`
- 题干 `.kimi-au-qtext`：`font-medium` + `--color-text` + `leading-5`
- 答案 `.kimi-au-answer`：`--color-foreground-subtle` + `leading-5`

新增 `askUserToolParse.ts` 的 `askAnswerText()`，语义对齐 ZCode
`getAskUserQuestionAnswerText`：

| 答案值 | 输出 |
| --- | --- |
| `undefined` | `noAnswerText`（`未回答，已自动继续` / `未提供回答`） |
| `true`（Reactor 特有：后端只回了「已答」这个事实） | `已回答` |
| label 整体命中 | 该 label |
| `opt_i_j` 形式 id | 还原成对应 option 的 label |
| 逗号拼接多项 | 全角顿号 `，` 连接 |

### 6.3 作废的样式

`.kimi-au-q` / `.kimi-au-hdr` / `.kimi-au-opts` / `.kimi-au-opt` / `.kimi-au-glyph` /
`.kimi-au-desc` / `.kimi-au-dismissed` 随选项列表一起删除。
`.kimi-au-raw`（未识别输出时的兜底）保留。


---

## 七、第六批：对话流的渲染单位从 run 改为 turn

### 根因：yield 工具会把一次问答切成两个 run

`AskUserQuestion` / `ExitPlanMode` 这类 yield 工具会**结束当前 run**，用户回答后由
continuation run 继续。后端给 continuation 的 requestId 加 `resume_` 前缀
（`AskUserQuestionApplicationService` → `"resume_" + UUID`），
于是前端拿到的 chatList 是「一个提问 → 两个 run」，按 run 逐个渲染就会出现**两条「已工作 X」**。

ZCode 那边不会：`v4/conversationTurnWorkSegments.ts` 的 `splitVisualWorkSegments()`
**只在 `row.guided === true` 时切段**，而 `guided` 是「已引导对话」（用户在 Agent 运行中
插话引导），**不是 HITL 回答** —— 所以「提问 → 回答 → 继续」在 ZCode 里是一条「已工作」。

### 落地

新建 `ui/src/lib/turnGroups.ts`（纯函数，可 node 直测）：

- `isContinuationRun(chat)` —— 主判据 `requestId.startsWith("resume_")`，兜底 `query` 为空。
  ⚠️ **不能反过来只看 `query`**：历史数据里首个 run 的 query 也可能被覆盖成空。
- `groupChatsIntoTurns(chats)` —— 非续跑 run 开新 turn，其后的续跑 run 归入当前 turn。
- `mergeTurnChats(turn)` —— 单 run 原样返回；多 run 合并成 virtual chat：
  `tasks` / `timeline` / `multiAgent.tasks` 按序拼接，`runDurationMs` 求和（为 0 时写 `undefined`，
  免得渲染成「已工作 0 秒」），`loading` / `forceStop` 取任一，终态字段取最后一个 run，
  **`requestId` 取最后一个 run**（`streamingThoughtMap` / `replayLoadingIds` / `onUndo`
  都按最新 run 索引），`query` / `files` 取首个 run。

`ChatView/index.tsx`：`deferredChatList` → `chatTurns` → `chatTurns.map(({key, chat}) =>
<Dialogue key={key} chat={chat} ... />)`。

⚠️ **两个必须点**：
1. 合并结果**必须 useMemo** —— `Dialogue` 是 memo 组件，靠 `chat` 引用相等判断重渲染，
   每次 render 新建对象会让 memo 全失效。
2. `ConversationTurnNavigator` 要传合并后的 turn 列表 —— 它的活跃项靠 DOM 锚点
   （`data-request-id`）测量，传原始 chatList 会让刻度与 DOM 错位。

### AskUser 答案行显示选项内容 —— **这是刻意偏离**

ZCode 的 `getAskUserQuestionAnswerText` 只回 answers 值本身。而 Reactor 的交互卡片
`AskUserQuestionCard.selectOption(current, opt.label)` 提交的正是 **`opt.label`**，
label 又常常只是「选项 B」这类短标签 —— 光看它不知道选了什么。

因此 `askAnswerText()` 命中 option 时输出 **`label — description`**（description 为空才只回 label）。
这与 ZCode 的字面行为不一致，是用户明确要求的改进。

---

## 八、第七批：历史回放按 **turn** 补齐（修「提问前的工具卡整段消失」）

### 现象

一轮「写文件 → AskUserQuestion → 改文件」跑完，**刷新页面**后过程区里只剩
AskUserQuestion 那张卡，**它前面所有 run 的工具卡（含 Write）全部消失**。

### 根因（不是分段逻辑，是数据没加载）

历史接口 `GET /api/agent/conversation/sessions/{sessionId}` **只返回轻量摘要壳**（`tasks: []`），
真正的过程数据必须**按 run** 单独拉回放
（`GET /api/agent/conversation/runs/{requestId}/replay`）。而：

1. 首屏只补**一个** RUNNING run 的回放（原 `hydrateSessionWithRunningReplay`）；
2. 状态条点击也只用**合并后 chat 的 `requestId`**（= turn 的最后一个 run）。

⇒ turn 内其它 run 的回放**永远加载不到**。恰好 AskUserQuestion 那张卡是
`askUserRestore.ts` 从 `/ask-user/pending` **另外注入**的（`payload.requestId` = 提问那个 run），
于是视觉上「只有提问卡，前面的工具全没了」。

### 落地

`lib/turnGroups.ts` 新增纯函数 `collectPendingReplayIds(chats)` —— turn 内仍需补回放的 run
（`replayLoaded === true` 或 `replayAvailable === false` 的跳过）。

- `ChatView/index.tsx`：`chatTurns` 每项额外带 `requestIds`（整轮）与 `pendingReplayIds`；
  `requestReplay(requestId)` 先按 requestId 找到所属 turn，再**依次补齐该 turn 内所有 run**；
  `replayLoading` 也按整轮判定（`requestIds.some(id => replayLoadingIds.has(id))`）。
- `pages/Home/sessionBootstrap.ts`：`hydrateSessionWithRunningReplay` 改为按 **turn** 补 ——
  优先「含 RUNNING run 的 turn」，**没有则退化为最后一个 turn**（刷新后用户看的就是它）。

⚠️ **两条硬约定**：
1. 任何按 requestId 触发的回放补齐，都必须先解析到 **turn** 再补，只补传入的 requestId
   会漏掉 turn 内其它 run（这正是本 bug）。
2. 合并 chat 的 `replayLoaded` 取 `every`、`replayAvailable` 取 `some` —— 别改成 `last`，
   否则 `ReplayDisclosure` 的「补一次」判据会误判成已加载而不再请求。

---

## 九、第八批：折叠行为 / 摘要上滚 / 失败富提示 / 进场淡入 / 全局滚动条

### 9.1 折叠行为（对齐 ZCode `ToolLayout.tsx:107-210`）

**① 未展开不渲染展开体。** ZCode 的 `shouldRenderContent` 初值就是 `isExpanded`，
收起态下 `children` 根本不在 DOM 里。Reactor 之前是「永远渲染、只靠
`grid-template-rows: 0fr` 折叠」，长会话里每张卡都背着一份 diff / 输出。

现在 `ToolRow` 引入 `shouldRenderContent`，**初值 = `open`**，收起态渲染 `null`。

> ⚠️ **这条改了可观测行为**：收起态下 `Parameters` / `Result` / 内联 diff 都不在 DOM 里。
> `toolRegistry.test.ts` 里四条「收起态断言展开体内容」的用例已改为 `defaultExpanded: true`。
> 任何新的 DOM 断言都要先展开，别再假设「折叠 = 只是视觉隐藏」。

**② 300ms 延迟卸载。** 收起时不能立刻卸载 `children` —— 高度动画还在跑，
子内容先消失会让 `0fr` 目标瞬间落地，详情区闪出一块空白。
`open → false` 后延迟 `TOOL_CONTENT_COLLAPSE_UNMOUNT_DELAY_MS = 300` 再卸载；
期间若重新展开则取消定时器。

**③ 开合状态持久化（模块级 Map）。** `tools/toolCardOpenState.ts` 按 toolId 记住开合，
`tools/useToolCardOpen.ts` 是唯一读写入口。解决「切 turn / 虚拟列表重挂 / 子代理详情往返
后，用户刚展开的卡又被重置」。

- 与 ZCode 的差异：ZCode 那张表只增不减；这里加了 **2000 条上限 + FIFO 淘汰**
  （`set` 时先删后写，重复交互的卡会被挪到队尾，淘汰最久没碰的）。
- `resolveToolKey(tool)`（`toolTaskAdapter.ts`）按 `taskId → messageId → id → toolCallId → toolUseId`
  取第一个非空值；**返回空串时退化成普通 `useState`**，否则所有匿名卡会共用一条状态。
- ⚠️ 单测里所有工具共用 `id: "t1"`，必须在 `beforeEach` 调 `resetToolCardOpenState()`，
  否则前一条用例的展开态会漏进下一条。

**④ `autoOpen` / `autoCollapseOnComplete` —— Reactor 不接。**
ZCode 这两个边沿只给 **agent renderer** 用（`renderers/agent.tsx:382`）：
子代理运行中自动展开、完成时自动收起。Reactor 的子代理子工具**不在卡内渲染**，
由 `Timeline.tsx` 的 `SubAgentTimelineCard` 独立承载，且那里**刻意「完成后保持展开」**
（注释写明「避免历史回放/完成后折叠导致看不了子工具」）。所以这两个开关在 Reactor
没有落点，**不要为了「凑齐三件套」硬塞**。（`autoOpen` 在 ZCode 侧也只被显式传 `false`。）

**⑤ 默认折叠（2026-10-17 定稿）。** 工具卡一律从收起态开始，入参/出参点开才进 DOM：

- 时间线（`AgentStepTimeline.tsx` 三处 + `Timeline.tsx` 子代理嵌套子卡）**不再传**
  `defaultExpanded={step.active}`。此前「运行中的卡自动展开、结束后不会自己收起」，
  是用户看到满屏摊开的入参/出参的直接原因。
- `GenericToolCall` / `EditToolCall` 的 `useToolCardOpen` 种子**只认 `defaultExpanded`**，
  不再 `|| showArgStream`。入参流分支提前 return 自己的预览面板、根本不读 `open`，
  旧写法却把 `open=true` 写进持久表，参数流结束切回常规卡片时就带着 diff/输出摊开。
- `defaultExpanded` 这个 prop 保留（测试与将来显式展开用），只是**生产调用点不传**。
- 回归用例：`toolRegistry.test.ts`「默认折叠」两条（generic / write）。

### 9.2 摘要文案上滚（`tools/QueuedSummaryContent.tsx`）

移植 ZCode 同名组件：**300ms 过渡 + 500ms 停留**，旧文案上移 `0.8em` 淡出、
新文案自下方 `0.8em` 升起（`ease [0.4, 0, 0.2, 1]`）。

- 滚动总共只有三格：当前显示 + 下一条 + 可插队条；`queuedContentRef` 只存后两格，
  新摘要只能替换第三格，不会堆成一条长队列。
- **主线程繁忙时 `setTimeout` 会晚到**：漂移 > `250ms` 且队列 > 1 条时直接跳到最新一条
  （`resolveQueuedSummaryPlaybackQueue`），否则卡顿恢复后用户会看到一串过期状态排队滚过。
- 同一 `contentKey` 的变化**不重播整条摘要**，只原位刷新。
- 接入点：`ToolRow` 的 `animateSummary` prop。各 renderer 传
  `status === "running"`（运行中才滚；历史卡不滚）。展开态不播
  （ZCode `enabled={animateContent && !isExpanded}`）。
- 未启用动画时组件返回 `fragment`，**不留额外包裹层**，摘要行布局与改动前逐像素一致。

### 9.3 失败原因富提示（`tools/ToolFailureTip.tsx`）

之前失败状态词用原生 `title`（无法换行、无法复制、长报错被系统裁成一行）。
现在对齐 ZCode `ToolLayout.tsx:240-293`：虚线状态词作 `TooltipTrigger`，
浮层 `max-w-24rem` + 错误原文 `-webkit-line-clamp: 3` + 复制按钮（1.5s 后回退成 copy 图标）。

- ⚠️ Reactor 的 `TooltipContent` 默认是**深色气泡**（`bg-foreground text-background`）。
  `.kimi-tool-fail-tip` 整块覆写成浅色内容卡，并 `> svg { display: none }` 隐藏默认箭头
  （ZCode 的 tooltip 没有箭头）。这些规则必须保持**不在 `@layer` 里** ——
  Tailwind v4 的 utilities 在 layer 内，unlayered 规则才能压过它们。
- 复制走 `copyText`（`@/utils`），与 MCP 结果段的复制同源。

### 9.4 卡片进场淡入 900ms（`tools/useToolEntranceAnimation.ts`）

`ToolCallView` 外层包一层 `div.w-full`，命中时挂
`data-zcode-tool-stream-animate="true"`，CSS 播一次
`900ms cubic-bezier(0.16, 1, 0.3, 1)` 的纯 opacity 淡入（对齐 ZCode `styles.css:984-988`）。

- **去重表上限 800 条**（按时间淘汰）。没有它，历史重放 / 虚拟列表重挂会让整屏工具卡一起闪。
- 记录动作延迟到 effect 里执行（`setTimeout(0)`），避免 React 开发态重挂把第一次动画误吞。
- 触发条件是 `ToolCallView` 的 `streaming` prop = `chat.loading`，
  由 `AgentStepTimeline`（3 处）与 `Timeline.tsx` 的 `SubAgentTimelineCard` 透传。
  **历史卡（非流式）不播**。
- 挂在 `ToolCallView` 而不是 `ToolRow`：ZCode 也包在最外层 `div.w-full`，
  且 `ToolItem` 那条富交互路径不经过 `ToolCallView`，本来就不该有进场动画。

### 9.5 全局滚动条与 `scrollbar-gutter`（`global.css`）

ZCode 的滚动条是**全局**的（`styles.css:757-782`，选择器是 `*`），不是逐面板定制：

```
轨道 14px（宽/高）· thumb 3px 透明 border 内缩 → 视觉 8px 实色胶囊
border-radius 9999px · min-height/min-width 32px · 色 var(--chat-border)
```

- ⚠️ **基础态必须 `scrollbar-width: auto`**：Chrome 121+ 只要它不是 `auto`，
  `::-webkit-scrollbar` 全部失效（回落到不可定制的原生 thin）。
- `.scrollbar-thin` 保留为「显式声明 + 非 webkit 内核兜底」，与全局同规格。
- `.no-scrollbar` / xterm / pptx 表面的 `display: none` 是 class 选择器，
  特异性高于 `*`，不受影响。
- 对话区滚动容器（`components/ui/message-scroller.tsx`）本来就用
  `scrollbar-thin scrollbar-gutter-stable`，与 ZCode `ConversationTimeline.tsx:1749` 一致。

### 9.6 MCP 结果优先与参数折叠（`tools/McpToolCall.tsx`）

MCP 卡按 ZCode 的层级组织，不再把调用元数据铺在结果前面：

- **结果一级**：compact 短文本直接显示；失败态只显示错误正文；其余结果进入 ZCode 风格
  `CodeBlock`（`components/ai-elements/code-block.tsx`，使用 `shikiTokens` 原地着色）：
  限高 `max-h-72` 滚动，JSON 开启语法高亮，非 JSON 走日志文本；标题栏提供“自动换行”
  和“复制结果”，不再按前 8 行截断，也不再出现“展开完整结果”按钮。首帧先渲染与高亮
  同布局的完整纯文本，token 到位只原地换色，不经过懒加载 Suspense / Shadow DOM 的
  空白切换，避免展开工具卡时闪一下。
- **调用详情二级**：description 与参数收进共享 `ToolParametersView`，参数按字段展示；
  结果缺失的 pending / running 状态显示“调用中…”，完成态无内容时不留下死行。
- 错误正文仍使用 UI sans 的浅色提示块，失败状态词带
  `statusTitle` 原文提示。


## 十、第九批：子智能体统一（时间线卡 / 右上角面板 / 工作区 tab）

这一批解决的是「同步子 Agent 与后台子 Agent 是两套东西」的割裂：后台卡另起一套
「后台 Agent 过程」盒子、面板只收 `run_in_background`、详情是独占面板（顶掉文件预览）。

### 10.1 时间线：同步与后台**同一张卡**

- 删掉 `tools/BackgroundAgentProcessCard.tsx`（自造的「启动 / 活动 / 输出文件」三行盒子）。
- 后台子 Agent 只保留 `SubAgentToolCall` 单行摘要，多一个 `后台` chip 做区分；
  失败原因走 `ToolRow` 的富提示卡（悬停「执行失败」看原文），不再往时间线塞错误行。
- 判据：`isRunInBackgroundAgent()` 只用来决定 chip 与「不进工具组」，
  不再决定「渲染哪一套 UI」。

### 10.2 名册：`projectSubAgentItems`（**改这条链前先读**）

- `utils/chat/agentRuntimeProjector.ts` 的 `projectDockTasks` 更名为
  `projectSubAgentItems`：**收集全部子 Agent**（同步 + 后台）。
  `runInBackground` 降级为条目属性，不再是过滤条件。
- `utils/chat/subAgentRoster.ts` 是跨会话聚合的唯一入口
  （`collectSubAgentRoster` / `selectRunningSubAgents` / `selectEndedSubAgents`
  / `resolveRosterAgentTool`）。右上角面板、工作区目录 tab、输入框徽标三处共用，
  **不要各自 walk 一遍 chatList**，否则会出现「面板里有、目录里没有」。
- `DockTaskItem` 补 `endedAtMs` / `summary`：目录行的相对时间与第二行描述用它。

### 10.3 右上角「智能体」面板（`ChatView/SubAgentsPanel.tsx`）

当前形态（有意偏离 ZCode 的「只放运行中 + 页脚已结束」）：正文按名册顺序并列展示
**全部**子智能体，运行中 / 已完成 / 失败只用状态点与文字颜色区分，不再把已结束条目
藏进页脚。头部胶囊显示「N 运行」或「N 个智能体」，旁边的会话树按钮直接打开右侧目录。

第二行计时只有两种口径：

- **运行中**：`now - startedAtMs`，由 `useNowTicker` 每秒推进；
- **已结束**：`endedAtMs - startedAtMs`，静态的最终耗时，缺任一端就不显示。

⚠️ 不能用 `now - endedAtMs` 计算已结束条目 —— 那算的是「结束之后又过了多久」，
会表现为任务完成后面板仍在计时且数值持续增长（历史 bug，见 `resolveSubAgentTimingLabel`）。

### 10.4 工作区：子智能体详情 / 目录都是 **tab**

- `ActionView/workspaceFiles.ts` 的 `WorkspaceTab` 扩到五种：
  `file` / `source` / `agent` / `agent-directory` / `task`（`task` 见第十二批）；
  身份键 `agentTabKey(toolCallId)`、`AGENT_DIRECTORY_TAB_KEY`（目录单例），
  与文件 tab 共用一条 tab 栏与 `workspaceTabKey()`。
- **`agent` tab 只存身份**（`toolCallId` + 兜底快照），实时父卡由宿主在渲染时
  按 `toolCallId` 从最新 chatList 回找（`renderAgentTab` render prop）。
  把 tool 快照存进 tab 会让详情面板停在打开那一刻。
- 挂载走与文件预览同一条 pending 通道：`pendingAgentTab` /
  `pendingAgentDirectoryTab` → ActionView 挂载后消费一次。
- `AgentDetailPanel` 新增 `embedded`：tab 条已有标题与关闭按钮，嵌入态不再画自己的 X。
- ⚠️ **独占面板改成了覆盖层**（`reactor-workspace-panel relative` + 覆盖层
  `absolute inset-0 z-20`）：ActionView 必须常驻，否则从子智能体详情里点思考块
  （`openThinkingPanel`）会把承载它的 tab 一起卸载掉。
- 工具 diff 的「返回子 Agent」回退路径（`workspaceBackTarget` /
  `returnToAgentDetail` / `ToolPreviewPanel` 独占分支）整条删除 ——
  详情已经是 tab，点文件再开一个 tab 即可，不需要回退。

## 十一、第十批：工作区 tab 条的 ZCode 交互对齐

范围（**刻意裁剪**，理由见 11.4）：标签页列表浮层 + 标题 tooltip + diff 徽章 + 批量关闭菜单。

### 11.1 标签页列表浮层（`ActionView/WorkspaceTabOverview.tsx`）

解决的问题：tab 条一溢出，条上只剩图标 + 渐隐成 `pre…` 的标题，用户认不出是哪个 tab。

- 触发：tab 条**最左固定位**的 `ChevronsDown` 按钮，在滚动容器**之外**
  （ZCode `AnimatedSidePanePanel.tsx:957-960` 的 `p-2` 固定槽）。
- 浮层：`PopoverContent align="start" w-72` + `Command`（cmdk）。
- **搜索是自研 ranking**（`workspaceTabsModel.rankTabSearch`，权重
  标题 120 / 词首 90 / 包含 70 / 副标题 40 / 类型词 20），所以 `shouldFilter={false}`；
  cmdk 内置过滤只按 value 匹配，搜不到「补丁」「子智能体」这类**类型词**。
- 行：图标（比条上大一号，`size-5`）→ 标题 → diff 徽章 → 相对时间 → 关闭按钮。
- 三条必须保留的细节：① 行内关闭按钮 `onPointerDown` + `onClick` **双 stopPropagation**
  （否则连带触发整行激活），且**关完浮层不关**；② 打开期间每 60s 刷新相对时间；
  ③ `onOpenAutoFocus` 要 `preventDefault`，否则 Radix 会把焦点从输入框收走。
- 行内容用 **cmdk 的 Item 原语**而不是 `ui/command` 的 `CommandItem`：后者硬编码了
  一个 `ml-auto` 的尾部 CheckIcon（16px 隐形占位），会把「时间 + 关闭」从右缘顶开。

### 11.2 展示解析单点（`workspaceTabDisplay.ts` + `WorkspaceTabIcon.tsx`）

- tab 条与浮层**共用** `resolveWorkspaceTabDisplay()`，加 tab 类型时不会漏改一处。
- 解析只出**纯数据**（图标出 `spec`，不渲染 JSX），渲染在 `WorkspaceTabIcon`：
  同一个文件既导出组件又导出普通函数会让 react-refresh 失效。
- patch tab 的图标按**被改文件的类型**取（`a.ts` 的补丁显示 `</>`），
  变更量单独走 `diffBadge` —— 对齐 ZCode `SidePaneTabTrigger.tsx:250-254`。
  变更量复用 `toolDiff.patchDiffStats()`，与 `editDiffStats` 同一套计数规则
  （`+++` / `---` 文件头不计入），**不要各写一份**。

### 11.3 其它

- **标题 tooltip**（`TabTitleTooltip.tsx`）：`delayDuration={1500}` +
  `skipDelayDuration={0}` + `side="bottom"`。标题会截断，不悬停看不到全名，
  所以提示不能太急；横扫一排 tab 时不该连续弹。
  （截断方式后来从「渐隐裁切」改成 `text-overflow: ellipsis`，见第十二批 12.4。）
- **批量关闭菜单**：tab 条最右的 `…`，三项里的两项「关闭其他标签 / 关闭所有标签」。
- `openedAt` 存在 **tab 对象上**（`WorkspaceTabMeta`），重新激活已存在的 tab
  **不刷新** —— 时间语义是「什么时候开的」。取用走 `workspaceTabOpenedAt()`。
- `closeOtherTabs(keepKey)` 关完必须把选中项钉回 `keepKey`：`closeTab` 的
  「右邻优先」落点会把被保留的那个自己顶掉。

### 11.4 刻意不移植的（Web 端判断，不是漏做）

- **拖拽排序**（ZCode dnd-kit）：要装 3 个依赖，而本场景同时开 3~8 个 tab、
  找 tab 靠浮层搜索而不是记位置，性价比最差。
- **`Cmd/Ctrl+W` 关 tab**：Chrome 里 `Ctrl+W` 的 `preventDefault` 不可靠，
  注册了会变成「有时关工作区 tab、有时关浏览器标签页」的随机行为。
- **tab 右键菜单**：Web 上右键无视觉提示、且用户预期是浏览器原生菜单，
  换成同款三项的可见 `…` 入口（见 11.3）。
- **最近关闭的标签页**：tab 重开成本本来就低（点一下工具卡就回来了）。
- **跨刷新恢复**：与 ZCode 一致，明确不做。
- **tab 最小宽 60px**：ZCode 是 `min-w-15`，但 Reactor 的 tab 内容是
  「类型角标 + 标题 + 关闭按钮」，压到 60px 会把标题挤到完全看不见，故保留 110px。

## 十二、第十一批：删掉工作区「动态」伪模式，改成真实的任务预览 tab

起因：工作区在**没有真实预览内容**时也常驻一个「动态」tab，选中它是「动态 / 任务
执行过程将在这里实时展示」的空态卡。它没有任何信息量，还让右侧面板无法收起。

### 12.1 做了什么

- **删掉「动态」这个伪模式**：`panelMode: "follow"` / `ActionViewRef.changeActionView()`
  / tab 条最左的动态按钮 / 内容区的 `FilePreview` 兜底分支全部删除；
  `ActionViewItemEnum`（含 `follow`）与 `actionViewOptions`、`defaultActiveActionView`
  一并删除（全仓已无消费者）。内容区现在**只由选中的 tab 决定**：
  `resolveWorkspacePaneMode(tab?)` 返回 `empty` 只表示瞬时没有选中 tab，
  ActionView 会渲染工作区首页兜底，不再交给宿主据此收起工作区。
- **点工具卡 → 开一个真实的任务预览 tab**（`kind: "task"`）：与文件 / source /
  子智能体详情**同一套挂载机制**，身份键 `taskTabKey(getStableTaskIdentity(task))`，
  重复点同一个任务只激活原 tab（复用 `openedAt`）。
- 任务 tab 标题统一使用 `toolLabel(toolName)`（生图显示“生成图片”），不再直接暴露
  内部工具名。任务预览主文件优先查会话文件目录；目录尚未刷新时 `artifacts` 展示回退到
  `display.files[].url`，生图任务打开即是图片而不是文件名文本。
- **tab 只存身份 + 兜底快照**：`taskKey` / `title` / `fallbackTask`。实时任务由宿主
  在渲染时按 `taskKey` 回找（`ChatView.renderTaskTab`，倒序遍历 `chatList` →
  流式 `taskList`/`workspaceStreamTask` → 兜底快照），**不能**把打开瞬间的快照
  当渲染数据 —— 流式任务的 `resultMap`/`artifactRefs` 每秒都在补全。
- **内容复用既有 `FilePreview`**（carousel + `ActionPanel` 路由），没有另写一套
  工具预览。`FilePreview` 的空任务分支改为 `return null`：空态卡必须不存在。
- **最后一个预览标签关闭 → 工作区首页兜底**：`removeWorkspaceTab()` 在列表将被
  清空时补上单例 `workspace-home`（标题「工作区」）并选中它；`closeAllTabs()`
  同样保留首页。只有用户点右上角「关闭工作区」、或首页本身作为唯一标签被关闭时
  才收起面板；`onTabsChange(count)` 只同步宿主快照，不再有 `>0 → 0` 自动收起。
- **原来的「自动跟随」保留下来，但落成真实 tab**：`showAction`（流里出现了值得看的
  任务）不再单独展开工作区 —— 工作区「有 tab 才有内容」，只展开不给 tab 就是空白面板。
  改由 `shouldAutoFollowWorkspaceTask()` 决定：**收起状态 + 有流式可渲染任务 + 本轮
  用户没手动关过 + 还没有任何 tab** 时，才展开并为它开一个真实 tab。
  工作区一旦可见就一概不动：不抢用户正在看的 tab，也不会每个工具事件堆一个新 tab。
  开哪种 tab 由 `resolveAutoFollowTabKind()` 决定 —— **跟随的是「这个任务在展示什么」**：
  有可预览主产物（工具写出的文件）就开**文件 tab**（tab 上是文件名 + 文件类型角标，
  也正是用户点「打开文件」会得到的那一个，身份键一致所以天然不重复；开成任务 tab 的话
  tab 上会是工具名如 `bash`，用户会以为名字错了）；没有产物才退回任务 tab。
  例外：`deep_search` 阶段有自己的过程面板，即便带文件也保持任务 tab。
- **同一个文件只留一个预览 tab**（`upsertWorkspaceTab`）：任务 tab 与文件 tab 的
  身份键不同（`task:<任务身份>` vs 产物 key），但渲染的是**同一份内容** —— 任务 tab 的
  ActionPanel 就是拿该任务的主产物去渲染的，文件 tab 的 `task` 也来自同一个来源任务。
  于是「打开会话 → 自动跟随开出任务 tab」+「用户点『打开文件』」会叠出两个标题相同、
  内容一样的预览 tab。规则：谁最后被显式打开谁占位 —— 身份键命中就原地更新，已有
  另一个 kind 的 tab 正预览同一文件就**就地顶替**它（位置不变），否则追加。
  source tab（补丁 / 内联文本）不参与去重，它是另一种视图，允许与文件 tab 并存。

### 12.2 状态不变量（`workspaceFiles.ts` / `ActionView.tsx`）

1. **可见工作区不允许空白**：`active && openTabs.length === 0` 且没有 pending tab
   时补上工作区首页；关闭最后一个预览 tab 也在同一批状态更新里补首页，不经过空白
   渲染帧。
2. **`empty` 不是收起信号**：`resolveWorkspacePaneMode(undefined)` 仍返回 `empty`
   作为瞬时模型值，ActionView 用 `WorkspaceHomePanel` 兜底；ChatView 不再根据
   tab 计数归零调用 `collapseWorkspace()`。
3. **收起只由显式关闭触发**：右上角「关闭工作区」调用 `onClose()`；工作区首页是
   唯一 tab 时关闭标签（或关闭全部）同样走 `onClose()`。收起保留 tab 缓存，
   再次展开时恢复。

`hasWorkspaceContent` 只认「有内容」的信号：`workspaceOpenRequested` /
`workspaceHasTabs` / 覆盖层（thinking、桌面预览）/ 各种 pending 意图。
**不要再把 `showAction` 加回去** —— 那正是空白面板的来源。

### 12.3 其它

- 展示解析补 `kind: "task"` 分支（`workspaceTabDisplay`）：activity 字形图标、
  类型词「任务」、工具名进 `hint` 供浮层搜索。**不能**落进文件分支被当成无扩展名文件。
- 文件 tab 的「无产物即清理」effect 保留 `agent` / `agent-directory` / `task`
  —— 后三者的生命周期跟会话与用户操作走，与「这轮有没有产物文件」无关。
- 手动关闭工作区（`closeActionView` / `closeMobileWorkspace`）必须清 `pendingTaskTab`，
  否则下次 ActionView 挂载会把旧意图再消费一遍，工作区「自己」弹回来。
- 新一轮开始（`onPrepareStreamingWorkspace`）只清 pending，**不**动已开着的 tab；
  「用户已关闭工作区」的记忆与自动跟随去重键按轮复位。
- 刻意不做：拖拽排序、`Ctrl/Cmd+W`、最近关闭、跨刷新恢复（理由同 11.4）。

### 12.4 tab 标题截断：渐隐 → 省略号

照搬 ZCode 的**渐隐裁切**（`mask-image` + `--tab-fade-offset`）在窄 tab 上会把最后一个
字符削掉一半（`个人主页.html` 显示成 `个人主页.h`，末尾还有个残影），读起来像渲染坏了。
改成常规 `text-overflow: ellipsis`：

- 截断点是稳定的，不会因为 hover 时关闭按钮浮出而重新截断（渐隐方案要靠
  `--tab-fade-offset` 在 hover 时改值，截断点会跳）。
- 关闭按钮是 `absolute`，所以 tab 容器用固定 `pr-5` 给它留位 —— 省略号不会压到 X 上。

### 12.5 预览区浮动按钮去重

`ActionPanel/HTMLRenderer.tsx` 的预览右上角浮动条原本有三个按钮：
「选择网页元素」「在新窗口打开」「下载」。后两个与工作区头部**完全重复**
（头部第一行的 `⧉` 打的是同一个 previewUrl，第二行的 `⬇` 打的是同一个 downloadUrl），
同一个文件在一个面板里出现两组一样的按钮，用户只会觉得冗余。

现在浮动条**只留「选择网页元素」** —— 它是 HTML 预览独有的能力（要挂 iframe 内的
picker），只能留在这里；外链 / 下载交给常驻的头部 chrome（对所有文件类型都成立）。

### 12.6 「选择网页元素」按钮移进文件头部那一行

上一版把浮层胶囊留在了预览右上角，但它是**预览操作**，飘在内容区上既挡内容、又和头部
那排按钮不像一类东西。现在它和工作区文件头部的 `预览 | 源码 | 🔗 | ↻ | ⬇` **同一行**
（插在「预览 / 源码」之后、文件操作图标之前 —— 语义上它是模式开关，和 `预览/源码` 同族）。

实现是一个最小插槽契约（`ActionPanel/filePreviewHeaderSlot.tsx`）：

- picker 要挂 iframe 内部的 DOM，ref 与逻辑只能在 `HTMLRenderer` 里，**不能**把按钮
  直接写进 ActionView；
- 于是 ActionView 在文件头部放一个空节点并通过 Context 暴露，`HTMLRenderer` 用
  `createPortal` 把按钮渲染进那一行 —— DOM 在头部（共享布局与样式），状态留在 renderer；
- 插槽节点用 `useState` 承载（不是 ref）：节点挂上/卸载要让消费方重渲染一次；
- 两种「没有插槽」要分清：**没有 Provider**（对话区文件卡）→ 回落浮层胶囊；
  **有 Provider 但节点未就绪** → 这一帧不渲染（否则按钮会先飘一下再跳进头部）；
- 空插槽用 `empty:hidden`，不占位也不多吃一个 `gap`。
