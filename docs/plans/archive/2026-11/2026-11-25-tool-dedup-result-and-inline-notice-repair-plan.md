---
title: 工具去重提示下沉到工具返回值 + Read 内联提示展示修复计划
status: done
owner: wwz
created: 2026-11-25
last_reviewed: 2026-11-25
scope: Cute-agent / 工具层去重结果 + 前端工具卡提示展示
supersedes:
superseded_by:
---

# 工具去重提示下沉到工具返回值 + Read 内联提示展示修复计划

> 2026-12-22 计划审计确认已完成，归档。

## 0. 实施状态（2026-11-25）

| 阶段 | 状态 | 落地内容 |
| --- | --- | --- |
| Phase 1 后端去重结果下沉 | 已完成 | `SkillViewTool.stubObservation` / `GetUiComponentsTool.stubPayload` 的 `toolResult` 改为提示常量；`WorkspaceReadTool.FILE_UNCHANGED_STUB` 改中文短句 |
| Phase 2 前端 Read 提示 | 已完成 | 新增 `extractReadNotice`；`ReadToolCall` 无正文但有提示时可展开并渲染提示块 |
| Phase 3 描述与契约 | 已完成 | 三个工具 `getDescription()` 补重复调用说明；新增「`llmObservation` 必须等于 `toolResult`」断言 |

验证：`ToolObservationFormatterTest` 58/58；`SkillToolTest` + `GetUiComponentsToolTest` + `WorkspaceReadDedupTest` + `WorkspaceReadStateCrossTurnTest` 30/30；
`ui` 工具目录 vitest 166/166；`eslint` 0 error。

> 注：`pnpm exec tsc -b` 当前有 11 个报错，全部位于 `ui/src/components/Dialogue/TurnNavigatorMarks.tsx`，
> 属于「会话轮次导航轨刻度跟手动效改造计划」的未完成改动，与本计划无关，本轮未触碰。

> 目标：让「重复调用被去重」这件事在**工具返回值**这一层就成立。触发去重时，工具返回的就是那句提示，
> 不再返回全文；落库、下发前端、发给模型三条链路消费同一份数据，中间不做二次改写。
>
> 结论先行：这不是投影阶段的 bug，也不是前端 bug。`workspace_read` 的做法是对的（去重时返回值就是
> stub），`skill_view` 与 `get_ui_components` 只改了一半——**只替换了模型可见文本，返回值仍是全文**。
> 前端拿的是返回值，于是把整份目录/全文又渲染一遍，看起来像"同一个东西读了两遍"。
>
> 本计划不新增任何字段、不新增数据结构、不新增 UI 组件。

## 1. 背景与问题

### 1.1 现象

同一会话内重复调用 `skill_view` / `get_ui_components` 时，前端时间线上出现两张内容几乎相同的工具卡：

- 模型侧：第二次调用看到的是「本会话已加载过」提示，不会重复消耗上下文。
- 前端侧：第二次调用仍然渲染完整 SKILL.md / 完整组件目录，看起来像"读了两遍"。

`workspace_read` 没有这个问题：跨轮重复读同一范围且内容未变时，它返回的是
`{type:"file_unchanged", ...}`，全文根本没有返回。

### 1.2 根因

去重逻辑只做了一半。三处代码对照：

| 工具 | 去重时返回什么 | 模型看到什么 | 前端看到什么 |
| --- | --- | --- | --- |
| `workspace_read` | `type=file_unchanged` 占位对象（无正文） | 同一句 stub | 同一句 stub（但前端丢弃了 `message`） |
| `skill_view` | **完整 SKILL.md** | 提示语 | **完整 SKILL.md** |
| `get_ui_components` | **完整组件目录** | 提示语 | **完整组件目录** |

证据：

- `SkillViewTool.java:246-254` 的 `stubObservation(...)` 只改了 `llmObservation`，
  仍然透传 `payload.getToolResult()` 与 `payload.getLlmData()`。
- `GetUiComponentsTool.java:90-97` 的 `stubPayload(catalog)` 只改了 `llmObservation`，
  `toolResult` 仍是 `catalog`。
- `ToolExecutionPipeline.normalizeToolResultPayload`（`:561-623`）对已预填的
  `llmObservation` 与已存在的 `toolResult` 都是原样保留，不会替工具纠正这种不一致。
- `ToolLedgerRecorder`（`:195` 附近）把 `outcome.getToolResult()` 原样落库；
  `BaseAgent.sendToolResult`（`:239-244`）把同一个字符串塞进 `ToolResultStreamPayload` 下发前端。

所以「模型看到提示、库里存全文、前端显示全文」三方不一致，是**工具自己返回了不一致的数据**，
不是下游谁改写错了。

### 1.3 为什么不该在投影阶段修

投影阶段（`ToolObservationFormatter`）的职责是把结构化数据压成模型可读的紧凑文本，
它不参与落库、也不参与前端下发。把去重判断挪到这里，等于让"返回值"和"模型文本"继续分叉，
只是把分叉点换了个位置。根本解只有一个：**让工具返回的 `toolResult` 就是那句提示**。

### 1.4 前端还有一个独立的丢弃

`read` 的去重返回值本身是对的，但 `extractReadSnippet`（`ui/.../toolPreviewSource.ts:126-141`）
遇到 `type === "file_unchanged"` 直接返回 `null`，`ReadToolCall` 因此判定"不可展开"，
结果连那句 `message` 也不显示，卡片变成一行没有内容的空壳。

## 2. 目标与非目标

### 2.1 目标

1. `skill_view` / `get_ui_components` 触发去重时，返回值本身就是提示语，不再携带全文。
2. 落库的 `tool_result`、下发前端的 `toolResult`、发给模型的 `llmObservation` 三者内容一致。
3. `read` 的 `file_unchanged` 在前端能显示提示文案，不再空白。
4. 三个工具的 `getDescription()` 说明"重复调用会返回提示"，让模型在调用前就知道这条规则。

### 2.2 非目标

- 不新增 `uiView` / `uiNotice` / `ui_observation` 之类的第三套字段或通道。
- 不做逐工具的字段白名单投影（前端只收渲染必需字段）。那是独立议题，另立计划。
- 不回填历史会话。已经落库的重复调用仍是全文，无法也不值得回补。
- 不改 `ToolObservationFormatter` 的投影语义。
- 不动 Edit / Write / Read 的内联面板与右侧展开逻辑。

## 3. 成功标准

| 编号 | 标准 | 判定方式 |
| --- | --- | --- |
| S1 | 同会话内第二次 `skill_view` 的 `toolResult` 等于提示语 | 单测断言 |
| S2 | 同会话内第二次 `get_ui_components` 的 `toolResult` 等于提示语 | 单测断言 |
| S3 | 上述两次调用的 `llmObservation` 与 `toolResult` 字符串相等 | 单测断言 |
| S4 | `read` 的 `file_unchanged` 卡片在前端显示 `message` 文案 | 组件测试 |
| S5 | 三个工具的 `getDescription()` 含重复调用说明 | 单测或代码评审 |
| S6 | 重复调用不再把整份目录/全文下发浏览器 | 网络面板或 SSE 帧体积对比 |

## 4. 实施步骤

### Phase 1：后端去重结果下沉

#### 4.1.1 `SkillViewTool`

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/skill/SkillViewTool.java`

- `stubObservation(ToolResultPayload payload)`（`:246-254`）：
  - `toolResult` 从 `payload.getToolResult()` 改为 `ALREADY_LOADED_OBSERVATION`。
  - `llmObservation` 保持 `ALREADY_LOADED_OBSERVATION`（与上一行同一个常量，一句话两用）。
  - `llmData` 保持原样：它既不落库也不下发前端，只作为内部结构化载荷；
    改它没有收益，反而会牵动并发单飞用例的断言。
- `getDescription()`（`:70`）补一句：重复调用同一 skill 时返回已加载提示，请复用之前的读取结果。

#### 4.1.2 `GetUiComponentsTool`

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/openui/GetUiComponentsTool.java`

- `stubPayload(String catalog)`（`:90-97`）：
  - `toolResult` 从 `catalog` 改为 `ALREADY_LOADED_OBSERVATION`。
  - `llmObservation` 保持 `ALREADY_LOADED_OBSERVATION`。
  - `llmData` 保持 `catalog`（理由同上）。
  - 方法签名不再需要 `catalog` 参数，可收成无参方法；这是本次改动造成的孤立参数，一并清理。
- `getDescription()`（`:43`）补一句：同一会话重复调用返回已加载提示。

#### 4.1.3 `WorkspaceReadTool` 文案统一

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadTool.java`

- `FILE_UNCHANGED_STUB`（`:26-28`）改为简短中文，例如
  `该文件自上次读取后未变化，请复用之前的读取结果。`
  理由：这条文案现在同时给模型和用户看，原文是一段带 `tool_result` 术语的英文长句，
  在工具卡里显示不合适；而"压缩后要重读"这件事已由 `BaseAgent.clearReloadGuardsAfterCompaction()`
  自动兜住（见 §4.4），不需要写进文案。
- 去重分支（`:104-111`）结构不变，仍返回 `type=file_unchanged` + `message`。

> 决策 D-1：三处提示语采用中文短句，`llmObservation` 与 `toolResult` 共用同一个常量。
> 备选方案是保留英文原文只用于模型侧，但那会重新引入"模型看到 A、前端看到 B"的分叉，与本计划目标冲突。

### Phase 2：前端展示 Read 提示

文件：`ui/src/components/Dialogue/tools/ReadToolCall.tsx`

- 新增一个从结果里取提示的解析：`type === "file_unchanged"`（或 `content` 为空但 `message` 非空）时取 `message`。
  解析放在 `toolPreviewSource.ts` 里与 `extractReadSnippet` 相邻，保持"工具卡 → 预览内容判定"这一层职责不变。
- `expandable` 从 `Boolean(snippet)` 改为 `Boolean(snippet || notice)`。
- 展开体：有 `snippet` 走现有 `ReadInlineContent`；只有 `notice` 时渲染一段纯文本，
  复用现有 `kimi-tool-detail` / `kimi-tool-section-text` 样式，不新增组件、不新增样式类。
- `onExpand`（右侧展开按钮）只在有 `snippet` 时挂载；纯提示没有可展开的片段，不给按钮。
- 文件名为 chip 的行为不变（仍打开整文件）。

`skill_view` / `get_ui_components` 前端**不需要改**：它们走 `GenericToolCall`，
结果块通过 `resolveTaskToolOutput` 读 `toolResult`，返回值变成提示语后自然显示。

### Phase 3：描述与契约

- 三个工具的 `getDescription()` 增加重复调用说明（Phase 1 已含）。
- 补一条断言：去重分支的 `llmObservation` 与 `toolResult` 必须相等。
  这是防回归的关键——将来任何人再"只改一半"都会被这条断言挡住。

### 4.4 为什么不需要在文案里写"压缩后重读"

`BaseAgent.clearReloadGuardsAfterCompaction()`（`:993-1019`，调用点 `:984`）在 mid-run 压缩成功后，
会同时清空 workspace read 状态、OpenUI 目录加载标记、skill 加载标记。
压缩后下一次调用本来就会重新返回全文，模型不需要自己记住这件事。

## 5. 验证方式

### 5.1 后端

```powershell
mvn -o -pl Cute-agent-app -am test -Dtest=SkillToolTest,GetUiComponentsToolTest,WorkspaceReadDedupTest,WorkspaceReadStateCrossTurnTest
```

需要同步修改的既有断言：

| 文件:行 | 现有断言 | 改为 |
| --- | --- | --- |
| `SkillToolTest.java:143` | `first.getToolResult() == second.getToolResult()` | `second.getToolResult() == ALREADY_LOADED_OBSERVATION` |
| `GetUiComponentsToolTest.java:77` | `catalog == second.getToolResult()` | `second.getToolResult() == ALREADY_LOADED_OBSERVATION` |
| `WorkspaceReadDedupTest.java:64` | 含 `File unchanged since last read` | 含新的中文提示 |
| `WorkspaceReadStateCrossTurnTest.java:73` | 同上 | 同上 |
| `ToolObservationFormatterTest.java:158-167` | 断言英文 stub 原样透出 | 改为断言新文案 |

新增断言（对应 S3）：去重分支的 `llmObservation` 与 `toolResult` 相等。

### 5.2 前端

```powershell
pnpm exec vitest run src/components/Dialogue/tools/toolRegistry.test.ts src/components/Dialogue/tools/toolPreviewSource.test.ts
pnpm exec tsc -b
```

需要同步修改的既有用例：

- `toolRegistry.test.ts:804`「read 的 file_unchanged 占位结果不提供展开入口」
  → 改为「提供展开入口，且展开体渲染提示文案」。
- `toolPreviewSource.test.ts:372`「file_unchanged 占位结果 → 回退到 file source 并给降级原因」
  → 保持降级逻辑，补充提示解析的断言。

### 5.3 端到端人工核对

1. 新建会话，连续两次调用同一 `skill_view`。
2. 确认第二张工具卡只显示一句提示，没有正文。
3. 查 `ai_agent_tool_invocation` 对应行，`tool_result` 应为提示语而非全文。
4. 刷新页面，回放结果与实时一致。
5. 对 `workspace_read` 重复读同一范围，确认卡片显示提示而非空白。

## 6. 风险与回滚

| 风险 | 影响 | 处置 |
| --- | --- | --- |
| 模型在压缩后不再重读 | 上下文里没有全文，却拿到"已加载"提示 | 已有 `clearReloadGuardsAfterCompaction()` 兜底；压缩后标记被清，下一次调用返回全文 |
| 前端有地方依赖 `skill_view` 返回正文 | 卡片内容变短 | 已核查：前端只通过 `GenericToolCall` 渲染结果块，无正文依赖 |
| 历史会话显示不一致 | 老会话重复调用仍是全文 | 接受。不改历史数据，新会话即生效 |
| 文案改动影响既有测试 | 断言失败 | 已在上表列出全部受影响断言 |

回滚方式：三处工具返回值各回退一行即可，无 schema 变更、无迁移脚本。

## 7. 待确认

- Q-1：空文件场景（`content: ""`）是否也补一句 `message`（如"文件为空"），让前端同样有提示可显示？
  改动很小、走同一条路，但属于独立场景，默认**本轮不做**。

## 8. 结论与遗留项

三个工具现在在去重时返回的就是那句提示，落库、下发前端、喂给模型消费同一份数据；
`read` 的提示在前端不再被丢弃。本轮无新增字段、无数据迁移。

- 遗留项 1：逐工具的前端字段白名单投影（只下发渲染必需字段），建议单独成文。
- 遗留项 2：空文件场景（Q-1）本轮未做，仍显示空白卡片。
- 遗留项 3：历史会话中的重复调用仍显示全文，不回填。
