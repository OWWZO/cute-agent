---
title: 工具模型可见内容块与输出预算契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-21
verified_commit: working-tree
scope: tool observation formatter budget serializer
source_zread:
supersedes:
superseded_by:
---

# 工具模型可见内容块与输出预算契约

## 适用范围

本文说明工具结果如何分成模型可见内容块、账本/前端完整结果与落盘续读信封三路，以及大输出如何有界展示。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationBudget.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolObservationSerializer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/content/ModelContent.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolResultPayload.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/mcp/registry/McpToolResultFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolResultBudgetPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/contract/ToolContractRegistry.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationBudgetTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ToolObservationSerializerTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolObservationEnvelopeStripTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolObservationCoverageTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/factory/ToolOutputSchemaTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolOutputSchemaPipelineTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ToolLlmObservationRuntimeTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ReactTruncatedToolCallTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/SpringAiMessageMapperMediaTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/mcp/registry/McpToolResultFormatterTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/memory/WorkingMemoryContentBlocksTest.java`
  - `ui/src/components/Dialogue/tools/toolOutputLimit.ts`
- 已知漂移：
  - 无（MCP 内容块与展示文本分工见 `docs/architecture/mcp-tool-runtime.md`）。

## 三通道

- `model_content_json`：给模型的有序内容块，优先控制 token；纯文本工具就是单个 `TextBlock`。
- `tool_result`：账本与前端保留的完整结果，不因模型预算而丢事实。
- `<persisted-output>`：超限正文写入 `.cute/observations` 后返回的可续读信封。

### 内容块模型

模型可见结果统一为 `ModelContent`，由有序 `ModelContentBlock` 组成：

| 块类型 | 用途 |
|---|---|
| `text` | 正文、文件元数据、失败原因、占位说明 |
| `image` | 截图、读取到的图片；带 `mediaType` 与 data URL |
| `file` | 文件引用或内联文件；可带 `name` / `uri` / `dataUrl` / `text` |
| `video` | 视频二进制；当前 Provider 尚未声明视频能力时降级为文本占位 |
| `resource_link` | 图片生成等远程资源引用，不占二进制媒体配额 |

工具可以只登记文本投影器（`ToolObservationFormatter.PROJECTORS`），
也可以在 `ToolResultPayload.modelContent` 中显式构造多块结果。
`workspace_read`、`browser` / `agent_browser`、`image_generation`、
`get_ui_components`、`skill_view` 属于显式构造内容块的路径。
外部 MCP 工具由 `McpToolResultFormatter` 在调用返回处显式构造 `ToolResultPayload.modelContent`：
文本、图片、音频占位、嵌入资源、`ResourceLink` 与 `structuredContent` 都进入内容块，
`toolResult` 只保留展示文本。

### 媒体预算

- 最多 8 个二进制媒体块。
- 单个二进制媒体最大 10MB。
- 单次工具结果的二进制媒体总量上限 `maxMediaBytes=40MB`（`ToolResultBudgetPolicy`）；
  超出后剩余媒体转 `[image omitted: ... total media budget]` 文本占位，模型知道有图但不会撑爆上下文。
- 只接受常见图片 / 视频 / 文件 MIME；不支持或超限时转明确文本占位。
- 资源链接不占二进制媒体配额。
- 失败结果禁止携带二进制媒体，统一转文本失败投影。
- 工作记忆保存完整媒体；账本保存 `ModelContent.withoutBinary()` 审计投影，
  图片/视频以 `[image omitted: ...]` / `[video omitted: ...]` 文本代替。

预算不再写在 `ToolObservationBudget` 的硬编码表里，而是由 `ToolContract.resultBudget` 声明：
默认 30,000 **UTF-8 字节**；当前声明值为：

| 工具 | `maxInlineBytes` | `maxModelBytes` | 策略 |
|---|---|---|---|
| `workspace_read` | 256KB | 256KB | `TRUNCATE` |
| `workspace_write` / `workspace_edit` | 1MB | 100KB | `TRUNCATE` |
| `workspace_glob` | 100KB | 100KB | `ARTIFACT` |
| `workspace_grep` / `workspace_list` / `web_search` | 20,000 | 20,000 | `ARTIFACT` |

`maxModelBytes` 按 UTF-8 编码后的真实字节数计量（中文 3 字节/字，约 10,000 字），
截断不会切碎多字节字符，续读信封里的 KB 也按真实字节计算。
超过 `maxModelBytes` 且 `strategy=ARTIFACT`、`artifactEnabled=true` 时，序列化器先把文本落盘，
再返回续读信封；落盘失败或工具声明截断策略时退回普通截断，不能让工具执行整体失败。
预览长度取 `previewChars`（默认 2,000）。

`workspace_read` 图片分支另有输入侧限制：原图最大 20MB、base64 最大 5MB、仅 PNG/JPEG/GIF/WebP；预算内原图字节透传，不缩放、不压缩、不重编码，模型只看到 `ImageBlock` 媒体块（元数据留在 `tool_result` 给 UI/调试）。`supportsImage=false` 时直接失败，不产生“工具成功但模型看不到图”的假成功。PDF/视频能力后置到 P7。

## 工作区五工具模型投影（2026-12-21）

- `workspace_read` 文本：`content` 不带行号，模型文本按 `${lineNumber}\t${line}` 输出；被 token cap 截断时前置 `<system-reminder>` 提醒包含下一 `offset` / `limit`；空文件或 offset 超出总行数给出提醒；重复读未变返回固定 unchanged stub；图片只输出媒体块，不拼元数据文本。
- `workspace_write` / `workspace_edit`：模型文本是简洁的成功/失败说明，不输出 diff；diff 只在 `structuredPatch` → `display.patch` 的展示链路消费。
- `workspace_glob`：无结果 `No files found`；有结果先给 `Found N file(s)...` 再逐行列路径；截断时追加 `(Results are truncated. Consider using a more specific path or pattern.)`。
- `workspace_grep`：content 输出匹配行/上下文并按分页追加 `[Showing results with pagination = ...]`；count 输出 `path:count` 与 `Found N total occurrences across M files.`；files_with_matches 输出 `Found N file(s)...` 与路径列表。

## 安全与失败投影

- 工具名写入落盘路径前必须清洗，防止路径逃逸。
- 状态感知工具即使 `ok=false`，也走专用失败投影，不能被普通失败文本吞掉。
- 截断必须可识别，模型与前端都要知道结果不完整。

## 信封剥离（L0）

成功载荷还会按契约 `outputSchema` 做形状校验，结果记在 `ToolResultPayload.outputSchemaValidated`。
校验失败只记告警并打标记，不修改 `llmData`、`tool_result` 与 `modelContent`；失败载荷不参与校验。
完整模型见 `docs/reference/tool-contract.md`。

`ToolResultPayload.okData(...)` / `softFailData(...)` 会注入 `tool + ok` 两个传输字段，它们只服务本系统的失败判定与排障，不是业务数据。

- `ToolResultPayload.enveloped=true` 标记“这份 `llmData` 带系统信封”。
- 模型通道使用 `ToolObservationSerializer.serializeModelPayload(...)`：仅当 `enveloped=true` 且 `llmData` 是 Map 时，复制一份并移除顶层 `tool`、`ok`。
- 账本 / 前端通道继续使用 `serializePayload(...)`，`llmData` 与 `tool_result` 原样保留，禁止为了模型整洁删业务字段。
- 只在 `enveloped=true` 时剥离：外部 MCP 工具可能自带同名业务字段，不能按 key 名盲删。
- `toolFailureSignal` 在剥离之前执行，`ok=false` 的软失败语义不受影响。

## 投影器全覆盖契约

1. 每个本地工具必须登记模型可见投影器（`ToolObservationFormatter.PROJECTORS`）。
2. 投影器只影响模型文本，不得修改 `llmData` 与 `tool_result`。
3. 新增工具时，“注册工具”与“登记投影器”必须在同一次提交完成。
4. 外部 MCP 工具由 `McpToolResultFormatter` 显式构造 `ModelContent`，不要求登记静态投影器；Python / 动态注入工具不受第 1 条约束：它们由 L0 信封剥离兜底，其原始 JSON 保留是已知边界，不算遗漏。
5. `AgentToolCollectionFactory` 装配结束只做非致命自检（`log.warn`）；强制约束由 `ToolObservationCoverageTest` 承担：它从真实装配结果枚举 `ToolCollection.toolNames()`，任何本地工具没有投影器即测试失败。

字段裁剪标准：保留失败原因、正文、路径、计数、分页游标、行号与可执行下一步；丢弃 `tool`、`ok`、`duration_ms`、`requestId`、`sessionId`、`toolCallId`、毫秒时间戳、恒为 `false` 的标记、空数组与空对象。

`web_search` 投影（`ToolObservationFormatter.projectWebSearch`）：整次搜索开头最多出现一次 `Time filter: <start>..<end> (<applied by provider | query hint only | not applied>)` 与 `Image results: returned as URLs | not supported by provider`；每条 hit 只输出标题、URL、截断到 300 字符的 snippet、`Published`（缺失写 `unknown`）、有值时的 `Author`、最多 6 条图片 URL；`timeFilter` / `imageResult` 不在每条 hit 重复，`faviconUrl` / `canonicalUrl` / `normalizedUrl` 不进入模型文本。DeepSearch observation 的 `## Sources` 在来源标题后只附有效短年份（`unknown` 不附）；报告正文后若存在 `reportFileName`，追加 `## Output File`：`reportSaved=true`（报告已写入当前会话工作区并完成产物登记）时提示“报告已保存到工作区：<name>。直接引用该文件，无需重复写入。”，否则提示“报告文件：<name>（上传状态未确认，请勿声称已落盘）。”，避免模型在已落盘后重复写入或把未确认上传说成已保存。

产物类工具（`code_execution` / `data_analysis` / `image_generation`）的 `files:` 只保留相对路径，不再进入模型观察文本，避免把文件服务 URL 塞回上下文。其中 `image_generation` 更进一步：`produced_files` 不再带 `url`、`ResourceLinkBlock.uri` 只放 Home 相对路径、hint 只教 `produced_files.relative_path`，签名 previewUrl 只留在账本通道（`structuredOutput.fileRefs`、artifact 登记、SSE file 事件）给前端/回放使用，模型通道（llmData/modelContent）不含 `ticket=`。

## 前端展示

`toolOutputLimit.ts` 默认按 200 行做 head + tail 截断，避免长输出把工具卡撑爆。前端截断只影响展示，不修改账本中的完整结果。

工具卡不再直接消费 `tool_result` 原文。`ConversationRowMapper` 调用
`ToolDisplayProjector` 生成 `payload.output.display`，前端按 `display.kind`
渲染；`payload.output.text` 只是受限预览，完整结果仍在账本。文件类 display
只保留 name/path/mime/size，内部文件服务 URL 不进入工具卡摘要。

## 关键不变量

- 模型预算不能破坏账本事实。
- `maxModelBytes` / `maxInlineBytes` 是 UTF-8 字节，不是字符数；媒体还有 `maxMediaBytes` 总量上限。
- 大输出落盘失败要有截断兜底。
- 路径必须由工具名安全构造。
- 状态感知失败要保留结构。
- 前端展示截断与模型可见内容块是不同层。
- 模型文本不出现 `tool` / `ok` 信封；账本仍保留完整信封。
- 新增本地工具必须同时登记投影器，否则覆盖契约测试失败。
- 模型结果必须是有序内容块，不再使用旁挂的 `base64Image` / `imageMimeType` 字段。
- 失败结果不能把二进制媒体带回模型；账本也不能保存完整二进制。

## 变更记录

- 2026-11-29：根据第 36 轮只读审计新增。
- 2026-12-15：新增信封剥离（L0）、投影器全覆盖契约与覆盖测试说明。
- 2026-12-16：产物类工具模型观察文本不再输出 `produced_files[].url`。
- 2026-12-16：模型可见结果切换为 `ModelContent` 有序内容块，删除 `llmObservation` / `base64Image` / `imageMimeType`。
- 2026-12-20：MCP 结果由 `McpToolResultFormatter` 显式构造内容块，保留文本/图片/资源与 `structuredContent`，展示文本不含图片 base64。
- 2026-12-21：预算改为 UTF-8 字节语义，新增 40MB 媒体总量上限与超限占位；截断不再切碎多字节字符。
- 2026-12-21：工作区五工具对齐 ZCode 投影；`workspace_read` 增加原图透传与 `supportsImage` 门控；预算表更新为 Read 256KB / Write/Edit 1MB·100KB / Glob 100KB / Grep 20KB。
