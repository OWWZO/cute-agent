---
title: 工具模型可见内容块重构计划
type: plan
status: active
owner: wwz
created: 2026-12-16
last_reviewed: 2026-12-16
verified_commit: working-tree
scope: tool result model content + working memory + execution ledger + LLM provider mapping
source_zread:
supersedes:
superseded_by:
---

# 工具模型可见内容块重构计划

## 1. 结论

本次不复刻 zCode 的 TypeScript 实现，而是采用它的核心模型：

> 工具返回给模型的不是“一个字符串 + 一张旁挂图片”，而是一段有序的模型内容。

最终状态：

1. 引入 `ModelContent` / `ModelContentBlock`，作为模型可见工具结果的唯一载体。
2. 删除 `llmObservation`、`base64Image`、`imageMimeType` 及其数据库列。
3. 保留 `ToolResultPayload.toolResult` 作为账本、前端、回放使用的完整业务 JSON。
4. 保留 Cute 现有的中央文本投影器，不把格式化逻辑分散到每个工具。
5. 文本工具行为不变；有媒体的工具支持多图、文件、视频、资源链接的有序表达。
6. 工作记忆保存完整内容块，保证刷新、恢复、压缩后模型仍能拿到同样的媒体。

## 2. 目标与非目标

### 2.1 目标

- 工具结果可以表达：`text`、`image`、`file`、`video`、`resource_link`。
- 同一个工具结果可以包含多个媒体块，并保持块顺序。
- OpenAI Chat、OpenAI Responses、Anthropic 等 Provider 按自身能力投影媒体。
- 模型不支持某类媒体时，必须降级成明确文本占位，不能静默丢失。
- 刷新会话后，图片等媒体仍能恢复，不依赖当前 JVM 内存。
- 新增有媒体的工具时，有测试能发现它没有正确产出内容块。

### 2.2 非目标

- 不照搬 zCode 的 `formatModelContent` 所有权模型；Cute 继续使用中央投影器。
- 不改变工具入参 schema，不改工具描述。
- 不把 `toolResult` 改成内容块；它仍然是完整业务 JSON。
- 不要求外部 MCP / Python / 动态工具静态声明内容块；没有声明时走文本回退。
- 不在本轮重写 `Message.content` 的全部消费方；`content` 继续作为通用文本字段，但不再是模型媒体的旁挂字段。

## 3. 最终契约

### 3.1 内容块类型

新增领域类型，建议放在：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/llm/content/`

```java
public sealed interface ModelContentBlock permits
        TextBlock, ImageBlock, FileBlock, VideoBlock, ResourceLinkBlock {

    String type();
}

public record TextBlock(String text) implements ModelContentBlock {
    public String type() { return "text"; }
}

public record ImageBlock(
        String mediaType,
        String dataUrl,
        String detail
) implements ModelContentBlock {
    public String type() { return "image"; }
}

public record FileBlock(
        String mediaType,
        String name,
        String uri,
        String dataUrl,
        String text
) implements ModelContentBlock {
    public String type() { return "file"; }
}

public record VideoBlock(
        String mediaType,
        String dataUrl
) implements ModelContentBlock {
    public String type() { return "video"; }
}

public record ResourceLinkBlock(
        String uri,
        String name,
        String title
) implements ModelContentBlock {
    public String type() { return "resource_link"; }
}
```

`ModelContent` 表示“有序内容块列表”，纯文本是只有一个 `TextBlock` 的特例：

```java
public final class ModelContent {
    private final List<ModelContentBlock> blocks;

    public static ModelContent text(String text);
    public static ModelContent of(ModelContentBlock... blocks);
    public static ModelContent of(List<ModelContentBlock> blocks);

    public List<ModelContentBlock> blocks();
    public String text();                 // 只拼接 text 块，用于展示与摘要
    public boolean hasMedia();
    public ModelContent withoutBinary();  // 账本/压缩用：媒体换成描述文本
}
```

### 3.2 关键不变量

1. `ToolResultPayload` 不再有 `llmObservation`、`base64Image`、`imageMimeType`。
2. `ToolExecutionOutcome` 不再有 `llmObservation`、`base64Image`、`imageMimeType`。
3. `Message` / `LlmMessage` 不再有 `base64Image`。
4. `WorkingMemoryMessage` 不再有 `base64Image`。
5. `ToolInvocation` / `ToolInvocationView` 不再有 `llmObservation`。
6. 工具结果进入模型前，必须归一到 `ModelContent`；不再存在第二套“模型观察文本”字段。
7. `toolResult` 仍是完整业务 JSON，不能为了模型裁剪而丢字段。
8. 文本预算只作用于 `TextBlock`；媒体按字节数、数量和 MIME 类型单独限制。
9. `end` 状态：仓库主代码中搜索 `llmObservation`、`base64Image`、`imageMimeType` 必须为零（迁移脚本中的历史列名除外）。

### 3.3 关于 `Message.content`

`Message.content` 保留，但它的定位是“通用文本内容 / UI 展示文本”，不是 `llmObservation` 的替代兼容字段。

- 纯文本消息：`content` 是正文，`modelContent == null`。
- 含媒体的消息：`modelContent` 是权威模型内容；`content` 由 `modelContent.text()` 派生，供 UI、日志、历史摘要使用。
- 工厂方法统一派生，禁止业务代码同时手写两份不一致的文本。

如果后续要把 `Message.content` 也替换成 `ModelContent`，那是另一轮更大的改造，不在本计划内。

## 4. 现状删除面

### 4.1 运行时

| 当前字段 / 位置 | 处理 |
|---|---|
| `ToolResultPayload.llmObservation` | 删除，改为 `modelContent` |
| `ToolResultPayload.base64Image` | 删除，改为 `ImageBlock` |
| `ToolResultPayload.imageMimeType` | 删除，MIME 进入 `ImageBlock.mediaType` |
| `ToolExecutionOutcome.llmObservation` | 删除，改为 `modelContent` |
| `ToolExecutionOutcome.base64Image` | 删除 |
| `ToolExecutionOutcome.imageMimeType` | 删除 |
| `ToolExecutionPipeline` 中的 observation 字符串拼接 | 改为 `ModelContent` 归一、预算、传递 |
| `ToolObservationFormatter` 返回 `String` | 改为返回 `ModelContent` |
| `ToolObservationBudget` 接收/返回 `String` | 改为接收/返回 `ModelContent` |

### 4.2 消息与 LLM 请求

| 当前字段 / 位置 | 处理 |
|---|---|
| `Message.base64Image` | 删除，改为 `Message.modelContent` |
| `LlmMessage.base64Image` | 删除，改为 `LlmMessage.modelContent` |
| `LlmRequestAssembler` 复制 `base64Image` | 改为复制 `modelContent` |
| `SpringAiMessageMapper` 读取 `getBase64Image()` | 改为读取内容块 |

### 4.3 工作记忆

| 当前字段 / 位置 | 处理 |
|---|---|
| `WorkingMemoryMessage.base64Image` | 删除，改为 `contentBlocksJson` |
| `ai_agent_working_memory_message.base64_image` | 迁移后删除 |
| `WorkingMemoryProjector` 写/读 `base64Image` | 改为 JSON 内容块 |
| `WorkingMemoryCompactor` 置空 `base64Image` | 改为 `modelContent.withoutBinary()` |
| `SessionContextCompactionServiceImpl` 处理 `base64Image` | 改为处理内容块 |

### 4.4 账本与回放

| 当前字段 / 位置 | 处理 |
|---|---|
| `ToolInvocation.llmObservation` | 删除，改为 `modelContentJson` |
| `ToolInvocationView.llmObservation` | 删除，改为 `modelContent` |
| `ToolInvocationFinishRecord.llmObservation` | 删除，改为 `modelContent` |
| `ToolCallMemory.llmObservation` | 删除，改为 `modelContent` |
| `ai_agent_tool_invocation.llm_oberserve` | 迁移后删除 |
| `tool_invocation_ledger_mapper.xml` | 改列、改映射、改插入/更新 SQL |
| 回放投影器里的 `resolveResultText()` | 保留方法名，内部改为 `toolResult` 优先，否则 `modelContent.text()` |
| `TaskReviewTraceExportService`、Eval/WorkBuddy 导出 | `llmObservation` 字段改为 `modelContent` 或 `modelContentText` |
| `ui/src/services/taskReview.ts` 的 `source: "llmObservation"` | 改为 `"modelContent"` |

### 4.5 工具

| 工具 | 处理 |
|---|---|
| `workspace_read` | 文本文件 → `TextBlock`；图片 → `TextBlock` 元数据 + `ImageBlock` |
| `browser` / `agent_browser` viewport | 截图 base64 同时产出 `ImageBlock`，不再只给 `artifactRef` |
| `image_generation_tool` / `image_generation` | 有图片字节时产出 `ImageBlock`；只有 URL 时产出 `ResourceLinkBlock` |
| 其他文本工具 | 继续走中央文本投影器，自动包成单个 `TextBlock` |

## 5. 设计细节

### 5.1 工具结果组装

`ToolResultPayload` 新结构：

```java
public class ToolResultPayload {
    private String toolResult;              // 完整业务 JSON，账本/前端用
    private ModelContent modelContent;      // 模型可见内容，唯一来源
    private Object llmData;                 // 结构化业务数据
    private ToolStructuredOutput structuredOutput;
    private String childSessionId;
    private String childRequestId;
    private Boolean failed;
    private Boolean enveloped;
    private String errorMsg;
    private Boolean outputSchemaValidated;
}
```

工厂方法：

```java
public static ToolResultPayload text(String resultText) {
    return ToolResultPayload.builder()
            .toolResult(resultText)
            .modelContent(ModelContent.text(resultText))
            .llmData(resultText)
            .failed(false)
            .build();
}

public static ToolResultPayload fromData(Object data) {
    return ToolResultPayload.builder()
            .llmData(data)
            .failed(false)
            .build(); // modelContent 由 pipeline 投影
}
```

### 5.2 中央投影器

`ToolObservationFormatter` 保留现有 43 个文本投影器，不重写。

```java
private static final Map<String, Function<Map<?, ?>, String>> TEXT_PROJECTORS = ...;

public static ModelContent format(String toolName, Object llmData, boolean failed) {
    Function<Map<?, ?>, String> projector = TEXT_PROJECTORS.get(toolName);
    if (projector != null) {
        String text = projector.apply(asMap(llmData));
        return text == null ? null : ModelContent.text(text);
    }
    return null;
}
```

有媒体的工具自己产出 `modelContent`，因为投影器只看 `llmData`，看不到图片字节。

- `WorkspaceReadTool` 直接构造 `[TextBlock, ImageBlock]`。
- `BrowserTool` 从 viewport 的 base64 构造 `ImageBlock`。
- `ImageGenerationTool` 根据可用结果构造 `ImageBlock` 或 `ResourceLinkBlock`。

### 5.3 管线归一

`ToolExecutionPipeline.normalizeToolResultPayload`：

1. 如果 `payload.modelContent != null`，以它为准。
2. 否则尝试中央投影器，得到 `ModelContent.text(...)`。
3. 否则走回退：把 `llmData` 序列化成 JSON，剥离 `tool` / `ok` 信封，再包成 `TextBlock`。
4. 通过 `ToolObservationBudget` 裁剪文本块和媒体块。
5. 写入 `ToolExecutionOutcome.modelContent`。
6. `toolResult` 仍写入完整 JSON，不参与模型裁剪。

失败路径：

- 失败结果仍允许 `modelContent` 携带文本错误和可执行建议。
- 失败结果不携带图片/视频二进制；媒体改为文本占位。
- 现有 `toolFailureSignal` 判定逻辑不变，仍在信封剥离之前执行。

### 5.4 预算

`ToolObservationBudget.apply(context, toolName, ModelContent)`：

1. 先计算文本预算，只截断 `TextBlock`。
2. 媒体块单独限制：
   - 单块最大字节数；
   - 总媒体块数量；
   - 允许的 MIME 类型。
3. 超限媒体替换成 `TextBlock`：

```text
[image omitted: image/png, 2.4 MB, max 1.0 MB]
```

4. 不允许对 base64 做字符截断；截断后的 base64 是不可用数据。

### 5.5 工作记忆

新增列：

```sql
ALTER TABLE ai_agent_working_memory_message
    ADD COLUMN content_blocks_json LONGTEXT NULL
    COMMENT '模型可见内容块 JSON；完整媒体用于下一轮 prompt hydrate'
    AFTER tool_calls_json;
```

规则：

- 纯文本消息：`content` 保留，`content_blocks_json` 可为 `NULL`。
- 含媒体消息：`content_blocks_json` 必填，`content` 为 `modelContent.text()`。
- hydrate 时优先读 `content_blocks_json`；为空则使用 `content` 构造文本消息。

压缩规则：

- 文本块正常保留或摘要。
- 图片/视频/文件二进制替换为 `TextBlock` 占位。
- 资源链接保留，因为它是可重新获取的 URI。

### 5.6 账本

新增列：

```sql
ALTER TABLE ai_agent_tool_invocation
    ADD COLUMN model_content_json LONGTEXT NULL
    COMMENT '模型可见内容块的审计投影；二进制以媒体描述代替'
    AFTER tool_result;
```

原则：

- 工作记忆是“模型回放源”，保存完整媒体。
- 账本是“审计与 UI 源”，保存文本 + 媒体描述，不重复保存 base64。
- `toolResult` 继续保存完整业务 JSON。
- `ToolInvocationView.resolveResultText()` 保留，内部改为：

```java
return StringUtils.defaultIfBlank(toolResult, modelContent == null ? null : modelContent.text());
```

### 5.7 Provider 投影

`SpringAiMessageMapper` 改造：

1. `USER`：
   - `text = modelContent.text()`
   - `media = modelContent 中的 image/video/file 块`
   - 使用 `UserMessage.builder().text(text).media(mediaList)`。
2. `ASSISTANT`：
   - 文本写 `content`
   - 媒体写 `media`
   - 工具调用继续走现有 `ToolCallPart` 合并逻辑。
3. `TOOL`：
   - `ToolResponseMessage` 只放文本。
   - 如果存在媒体，追加一条合成 `UserMessage`：

```text
Tool result media from <toolName>:
```

   后面跟媒体列表。

4. 媒体顺序：
   - 媒体块之间保持顺序。
   - Spring AI 的 `UserMessage` 是“文本 + media 列表”，不能严格表达 `text → image → text → file` 的交错；本计划接受“文本在前、媒体按顺序在后”。
   - 如果后续必须严格交错，需要走 Provider 原生 payload，不在本轮实现。
5. 能力过滤：
   - 复用模型目录已有能力字段；没有能力字段时，默认 `image=true`，`video=false`，`file=false`，保持当前单图行为。
   - 不支持的媒体降级为文本占位。

### 5.8 工具迁移

#### `workspace_read`

```java
List<ModelContentBlock> blocks = new ArrayList<>();
blocks.add(new TextBlock("type=image, path=" + path + ", mimeType=" + mime + ", size=" + size));
blocks.add(new ImageBlock(mime, dataUrl, null));
return ToolResultPayload.builder()
        .llmData(data)
        .modelContent(ModelContent.of(blocks))
        .failed(false)
        .build();
```

#### `browser` viewport

当前 `BrowserCliSupport.publishViewport` 只上传截图并写入 `artifactRef`，模型通道没有图片。

改为：

- 保留 `artifactRef` 给 UI。
- 同时把原始 `imageBase64` 转成 `ImageBlock` 返回给调用工具。
- `BrowserTool` / `AgentBrowserTool` 将 `ImageBlock` 放进 `ToolResultPayload.modelContent`。

#### `image_generation_tool`

- 能从结果文件读到字节：产出 `ImageBlock`。
- 只有 URL：产出 `ResourceLinkBlock`。
- 不为了“凑多模态”强行下载远程图片。

## 6. 数据迁移

本计划不保留代码级兼容字段，但数据库允许两阶段迁移。

### 阶段 A：扩展

1. 新增 `ai_agent_working_memory_message.content_blocks_json`。
2. 新增 `ai_agent_tool_invocation.model_content_json`。
3. 代码只写新列，不读旧列。

最终采用破坏性重置迁移：
`db/migrations/20261216_tool_model_content_reset.sql` 直接删除并重建两张表，
历史会话数据不保留，不做大表回填，也不做旧列兼容。

旧列随重建直接删除：

- `WorkingMemoryMessage.base64Image`
- `ToolInvocation.llmObservation`
- `ToolInvocationView.llmObservation`
- `ToolInvocationFinishRecord.llmObservation`
- `ToolCallMemory.llmObservation`

### 回滚

- 破坏性重置会清空 `ai_agent_working_memory_message`、`ai_agent_tool_invocation`；
  执行前必须确认历史会话数据无需保留。
- 重置后不可直接回滚；必须在发布前完成全量验证。

## 7. 任务分解

| 编号 | 任务 | 主要文件 | 验收 |
|---|---|---|---|
| T1 | 新增 `ModelContent` / `ModelContentBlock` 与 JSON 编解码 | `runtime/llm/content/*` | 序列化 round-trip；五种块类型都有用例 |
| T2 | 删除 `ToolResultPayload` 三个旧字段，改为 `modelContent` | `ToolResultPayload.java` | 编译通过；工厂方法测试 |
| T3 | 删除 `ToolExecutionOutcome` 三个旧字段，改为 `modelContent` | `ToolExecutionOutcome.java`、`ToolExecutionPipeline.java` | 文本、失败、图片三条路径测试 |
| T4 | `ToolObservationFormatter` 返回 `ModelContent`；文本投影器自动包 `TextBlock` | `ToolObservationFormatter.java` | 现有投影器测试全过 |
| T5 | `ToolObservationBudget` 支持内容块预算 | `ToolObservationBudget.java` | 文本截断、媒体超限、空输出用例 |
| T6 | `Message` / `LlmMessage` 删除 `base64Image`，增加 `modelContent` | `Message.java`、`LlmMessage.java`、`LlmRequestAssembler.java` | 消息 copy/hydrate/组装测试 |
| T7 | 工作记忆新增 `content_blocks_json`，删除 `base64_image` | `WorkingMemoryMessage.java`、`WorkingMemoryProjector.java`、mapper、schema | 写入、hydrate、压缩测试 |
| T8 | 账本新增 `model_content_json`，删除 `llm_oberserve` | `ToolInvocation.java`、`ToolInvocationView.java`、mapper、回放投影器 | 回放、查询、导出测试 |
| T9 | Provider mapper 支持内容块媒体 | `SpringAiMessageMapper.java` | 单图、多图、文件、视频、不支持模型用例 |
| T10 | 迁移 `workspace_read`、browser viewport、image generation | 对应 Tool 类 | 端到端请求中出现媒体块 |
| T11 | 压缩、历史摘要、Eval/WorkBuddy 导出改用 `modelContent` | `SessionContext*`、`TaskReviewTraceExportService`、CLI | 文本摘要含媒体描述，不含 base64 |
| T12 | 破坏性重置迁移 | `db/migrations/20261216_tool_model_content_reset.sql` | 旧列删除；新列存在；无回填 |
| T13 | UI `taskReview` 的 source 枚举更新 | `ui/src/services/taskReview.ts` | 前端类型与后端响应一致 |
| T14 | 全量契约测试、rg 清零、文档同步 | 测试与 `docs/` | 见第 9 节 |

实施顺序：

T1 → T2/T3 → T4/T5 → T6/T9 → T7/T8 → T10 → T11/T13 → T12 → T14。

## 8. 测试计划

### 8.1 新增测试

- `ModelContentCodecTest`
  - 五种块类型 JSON round-trip。
  - 空内容、纯文本、文本 + 多图、资源链接。
- `ModelContentBudgetTest`
  - 文本块截断。
  - 媒体超限替换占位。
  - 多图数量限制。
- `ToolModelContentPipelineTest`
  - 工具显式 `modelContent` 优先。
  - 文本投影器回退。
  - 未注册工具 JSON 回退并剥离信封。
- `WorkingMemoryContentBlocksTest`
  - 写入、hydrate、压缩、刷新恢复。
- `ToolInvocationModelContentTest`
  - 账本写入、查询、回放、破坏性重置后的新列契约。
- `SpringAiMessageMapperMediaTest`
  - 用户图片、助手图片、工具单图、工具多图、视频、文件、不支持模型。
- `ToolMediaCoverageTest`
  - `workspace_read` 图片结果必须含 `ImageBlock`。
  - `browser` viewport 必须含 `ImageBlock`。
  - `image_generation` 有图必须含 `ImageBlock` 或 `ResourceLinkBlock`。

### 8.2 回归测试

- `ToolObservationFormatterTest`
- `ToolObservationBudgetTest`
- `ToolObservationSerializerTest`
- `ToolExecutionPipelineObservationTest`
- `ToolLlmObservationRuntimeTest`
- `DomainMessageConverterTest`
- `ReplayProjectorTest`
- `SessionContextMemoryServiceTest`
- `SessionWorkingMemoryReplaceAtomicityTest`
- `WorkingMemoryMapperBindingTest`
- `WorkingMemoryConversationMapperIntegrationTest`
- `MessageCopyOfTest`
- `SensitiveToStringTest`

### 8.3 命令

```powershell
mvn -q -pl Cute-agent-domain -am "-Dtest=ModelContent*Test,ToolObservation*Test,ToolExecutionPipeline*Test,WorkingMemory*Test,ReplayProjectorTest" "-Dsurefire.failIfNoSpecifiedTests=false" test

mvn -q -pl Cute-agent-app -am "-Dtest=ToolInvocation*Test,SessionContext*Test,DomainMessageConverterTest,MessageCopyOfTest" "-Dsurefire.failIfNoSpecifiedTests=false" test

mvn -q -pl Cute-agent-infrastructure -am "-Dtest=SpringAiMessageMapper*Test" "-Dsurefire.failIfNoSpecifiedTests=false" test
```

## 9. 验收标准

1. 纯文本工具：模型可见文本与改造前一致。
2. `workspace_read` 图片：模型仍能收到图片，且支持多图。
3. `browser` viewport：模型收到截图，不再只有 `artifactRef`。
4. 刷新会话后图片仍能恢复。
5. 压缩后媒体变成明确占位，不丢消息、不产生坏 base64。
6. 账本、UI、回放继续拿到完整 `toolResult`。
7. 模型不支持媒体时，收到可读占位而不是空结果。
8. 主代码搜索清零：

```powershell
rg -n "llmObservation|base64Image|imageMimeType" --glob "*.java" --glob "*.xml" -g "!**/target/**"
rg -n "llm_oberserve|base64_image" Cute-agent-app/src/main/resources db --glob "*.xml" --glob "*.sql"
```

   允许的例外只有一次性迁移脚本和已归档历史文档。

9. 文档检查通过：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

## 10. 风险与处置

| 风险 | 影响 | 处置 |
|---|---|---|
| Spring AI 不能表达严格图文交错 | 模型看到的顺序与 zCode 不完全一致 | 第一版接受“文本 + 媒体列表”；严格交错另立 Provider 原生改造 |
| 删除 `base64Image` 影响用户上传图片 | 用户消息无法带图 | 用户消息也改用 `ModelContent`；`SpringAiMessageMapper` 统一处理 |
| 账本不存 base64 导致 UI 看不到历史图 | 回放缺图 | 账本存媒体描述/URI；工作记忆存完整媒体；UI 优先用 artifact/URI |
| 旧数据没有内容块 | 刷新后历史消息异常 | 历史会话数据不保留；破坏性重置后只验证新数据链路 |
| 外部 MCP 工具不会产出内容块 | 图片型 MCP 结果只能文本化 | 明确边界：外部工具走 JSON/文本回退；后续可加 MCP 媒体归一 |
| 删除字段导致编译面很大 | 改造周期长 | 按 T1–T14 顺序小步编译；每步都有测试 |
| 迁移脚本重复执行 | 表被重复重建 | 迁移使用 `DROP TABLE IF EXISTS` + `CREATE TABLE`，重复执行结果一致 |

## 11. 文档同步

代码落地时必须同步：

- `docs/reference/tool-observation-and-output-budget-contract.md`
  - 模型可见内容从“文本投影”升级为“内容块”。
  - 删除 `llmObservation` / `base64Image` 的契约描述。
- `docs/reference/tool-catalog.md`
  - 标注哪些工具产出媒体块。
- `docs/reference/data-dictionary.md`
  - 新增 `content_blocks_json`、`model_content_json`，删除旧列说明。
- `docs/reference/database-schema.md`
  - 同步表结构。
- `docs/reference/test-suite-map.md`
  - 新增内容块、媒体、迁移测试映射。
- `docs/architecture/known-drift.md`
  - 如有旧文档仍描述 `llmObservation` / `base64Image`，登记并修正。
- `ui/src/services/taskReview.ts`
  - `source` 枚举从 `llmObservation` 改为 `modelContent`。

## 12. 分批交付建议

### 第一批：文本 + 图片 + 多图

完成 T1–T10、T12、T14 中与图片相关的部分。

这一批解决当前真实差距：

- 不再有 `llmObservation` / `base64Image`。
- 图片可以多张、可刷新恢复。
- browser viewport 真正进入模型通道。

### 第二批：文件 / 视频 / 资源链接

完成 `FileBlock`、`VideoBlock`、`ResourceLinkBlock` 的 Provider 投影。

触发条件：

- 有真实工具稳定产出这些类型；
- 目标模型明确支持对应输入；
- 有端到端用例证明不会在 wire 边界丢失。

第二批不阻塞第一批上线。

## 13. 实施状态（2026-12-16）

已完成：

- T1–T11、T13 已落地；主代码不再有 `llmObservation` / `base64Image` / `imageMimeType`。
  - 工作记忆 `content_blocks_json` 保存完整媒体；账本 `model_content_json` 保存
    `withoutBinary()` 审计投影。
- `workspace_read`、`browser` / `agent_browser`、`image_generation_tool` 已产出媒体块；
  Provider 图片直传，视频/文件/资源链接按当前能力降级为明确文本占位。
- Eval Python 已改用 `modelContent`，task review / process view / trajectory quality
  定向测试通过。
- 迁移脚本已落地为破坏性重置版：不回填、不兼容、直接删除旧列；历史会话数据不保留。

验证结果：

- `mvn -q test-compile -DskipTests`：通过。
- `mvn -q -pl Cute-agent-domain -am test`：通过。
- `mvn -q -pl Cute-agent-app -am "-DskipTests=false" test`：1218 个测试全部通过。
- 全仓 `mvn -q -DskipTests=false test`：仅 `BoundedVirtualThreadExecutorTest`
  一个既存并发抖动错误，单测重跑 6 个用例全部通过。
- Eval Python 全量有 5 个既存环境/用例问题（`inspect_ai` 未安装、agentevals 可选依赖缺失、
  一个 compaction 测试的 fake runner 签名未跟上 `env_overrides`）；本改造相关的
  task review / process view / trajectory quality 定向测试全部通过。

后续可做：

- 第二批文件 / 视频 / 资源链接 Provider 原生投影，取决于目标模型能力与真实工具产出。
- 修正与本改造无关的 Eval Python 既存失败。

