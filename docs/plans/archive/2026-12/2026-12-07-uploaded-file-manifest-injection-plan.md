---
title: 上传附件模型可见清单注入修复计划
type: plan
status: superseded
owner: wwz
created: 2026-12-07
last_reviewed: 2026-12-18
scope: domain + case + trigger + app + docs
supersedes:
superseded_by: docs/plans/active/2026-12-18-composer-asset-placeholder-protocol-plan.md
---

# 上传附件模型可见清单注入修复计划

> 此计划已被 `2026-12-18-composer-asset-placeholder-protocol-plan.md` 取代，
> 仅作历史记录。旧 `file_context` 平行清单链路、相关常量与测试已删除，
> 不可再作为当前实现依据。

> 目标：用户一轮消息携带附件时，在真正发给模型的 `messages[]` 中注入一条“仅模型可见”的附件清单，让模型知道本轮上传了什么、文件在工作区的相对路径、是否可读取。
>
> 原则：清单只描述事实，不指导模型用哪个工具，也不自动读取文件内容；用户可见聊天记录、LTM、session_search 都不得出现这条清单；system prompt 和用户 query 保持原样。

## 1. 背景与问题

### 1.1 用户现象

用户在输入框上传文件后发送消息，Agent 有时会回答“我这边没收到新的图片、文件或链接”。如果用户没有在文字里重复文件名，模型就像完全不知道有附件。

### 1.2 当前链路

1. 前端上传文件，拿到展示名、预览地址、下载地址等元数据。
2. 发送时把 `query` 和 `sessionFiles` 一起提交：
   `ui/src/utils/agentRequest.ts:46`、`ui/src/utils/agentRequest.ts:96`
3. Trigger 把 `sessionFiles` 映射为 `AgentExecutionFile`：
   `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/GptQueryRequestMapper.java:37`
4. Prepare 阶段把附件二进制物化到会话工作区：
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java:158`
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceSessionFileMaterializer.java:37`
5. 执行账本把附件登记为输入 artifact：
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/ExecutionLedgerRunSupport.java:177`
6. 但 Agent 启动时只把 `query` 写成 USER 消息：
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java:296`
   `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java:304`

### 1.3 根因

`sessionFiles` 目前只服务于两个下游：

- 文件物化到 workspace；
- 执行账本记录输入 artifact。

它没有进入 Prompt / LLM messages。模型没有“本轮有附件”这个事实，只能靠自己主动调用 `workspace_list` / `workspace_glob` 去猜工作区里有没有文件。模型不调用工具时，回答“没收到文件”是当前链路的必然结果。

这不是前端附件 chip 能解决的问题：chip 只是 UI，模型看不到。必须在后端组装 LLM 消息时注入。

## 2. 目标与非目标

### 2.1 目标

- 本轮存在上传附件时，在 LLM `messages[]` 中注入一条附件清单。
- 清单只包含事实：文件数量、展示名、工作区相对路径、MIME、大小、是否可读取。
- 清单只给模型看，不进入用户可见 transcript。
- 清单随 working memory 持久化，下一轮、刷新后继续对话、HITL / plan 续跑仍能 hydrate。
- 清单不进入 LTM、不进入 session_search。
- 清单不改变用户 `query`，不改变 system prompt，不新增数据库表或字段。
- 文件物化失败时，清单如实标注“未成功放入工作区”，不给出可读取的假路径。

### 2.2 非目标

- 不自动读取文件内容，不自动把图片 / PDF / 文本塞进模型上下文。
- 不在清单里写“请用 workspace_read”“PDF 用 pdf_reader”等工具指引。
- 不自动调用 `workspace_list` / `workspace_glob` 来制造一条工具调用。
- 不改变前端附件上传、展示、预览、下载逻辑。
- 不改变子 Agent 派发协议；子 Agent 需要文件路径时，仍由父 Agent 在派发 prompt 中显式写出。
- 不新增 `working_memory` 表字段；复用现有 `visibility` / `message_kind` 能力。
- 不在本计划内自动 commit 或 push。

## 3. 成功标准

1. 上传 `report.pdf` + `photo.png`，发送“看看这两个文件”。
   通过测试捕获的 `LlmRequest` 或后端请求日志可见：`messages[]` 中存在一条位于用户 query 之前的附件清单，包含两个文件名和对应工作区路径。
2. 用户可见聊天记录里只出现用户原文和附件 chip，不出现附件清单。
3. 下一轮继续问“刚才那个 PDF”，附件清单仍能从 working memory hydrate，不要求用户重复上传。
4. 刷新页面、HITL 续跑、plan 续跑后，附件清单不丢失。
5. 上传一个下载失败或超限文件，清单显示“未成功放入工作区（原因）”，不出现“可读取”假状态。
6. 没有附件时，不注入任何附件清单消息。
7. 任务复盘 / trace 中该消息的 `messageKind` 为 `file_context`，不再误标为 `background_notification`。
8. LTM flush / session_search 不包含附件清单。
9. 相关单测、集成测试、文档检查全部通过。

## 4. 目标模型与不变量

### 4.1 消息顺序

每个带附件的用户回合，`Memory` 中的顺序应为：

```text
[working memory 历史] 或 [session_env]
USER  modelOnly=true  kind=file_context    ← 本轮附件清单
USER  用户原文 query
ASSISTANT ...
```

LLM `messages[]` 与上述顺序一致。清单不是 query 的一部分，也不是 system prompt 的一部分。

### 4.2 清单格式

消息正文只保留以下内容；`<system-reminder>` 仅作为模型上下文包裹，不追加任何读取指令：

```text
<system-reminder>
本轮用户随消息上传了 2 个文件，系统已尝试放入会话工作区。
以下只是附件清单，不代表内容已经被读取：

- report.pdf → 工作区路径 `report.pdf`（application/pdf，1.2 MB，可读取）
- photo.png → 工作区路径 `photo.png`（image/png，320 KB，可读取）
</system-reminder>
```

失败文件示例：

```text
- broken.xlsx → 未成功放入工作区（下载失败）
```

约束：

- 不出现“请用 workspace_read / pdf_reader / code_execution”等工具指引。
- 不出现“不要凭空猜测”等行为指导。
- 不出现签名 URL、绝对路径、文件内容。
- 文件名和路径中的 `<`、`>`、`&` 必须转义；换行归一为空格。
- 单文件展示名截断到 120 字符；单轮最多列出 20 个文件，超出部分只写“另有 N 个文件未列出”。

### 4.3 消息元数据

| 层 | 值 |
|---|---|
| `Message.role` | `RoleType.USER` |
| `Message.modelOnly` | `true` |
| `Message.modelOnlyKind` | `file_context`（新增） |
| `Message.content` | 上述 `<system-reminder>` 文本 |
| `working_memory.visibility` | `MODEL_ONLY` |
| `working_memory.message_kind` | `file_context` |

注意：`modelOnly` 不是角色，只是后端可见性标记；LLM 请求中不会发送该字段，模型实际看到的是一条普通的 `user` 消息。

### 4.4 不变量

1. 只有本轮 `sessionFiles` 非空时才注入清单。
2. 每个带附件回合最多注入一条清单消息，不按文件逐条注入。
3. 清单必须位于该回合用户 query 之前，不能位于 query 之后。
4. 清单不改变 `query` 字符串，不改变 system prompt。
5. 清单不进入用户可见 transcript、LTM、session_search。
6. 清单只描述“上传时的事实”，后续文件被删除或替换时以工作区实际状态为准，不追求永久准确。
7. 所有工作区路径必须是相对路径，禁止把宿主绝对路径写入模型上下文。
8. 文件物化失败不能阻断主请求；失败只体现在清单状态里。

## 5. 方案设计

### 5.1 物化结果从“成功路径列表”升级为“逐文件报告”

当前 `WorkspaceSessionFileMaterializer.materialize(...)` 返回 `List<String>`，只包含写成功的相对路径。清单需要知道每个上传文件的真实状态，因此改为逐文件报告。

新增领域内记录（建议放在 materializer 同包）：

```java
public record MaterializedSessionFile(
        String displayName,
        String relativePath,
        String mimeType,
        Long fileSize,
        Status status,
        String reason
) {
    public enum Status {
        READY,
        NO_SOURCE_URL,
        DOWNLOAD_FAILED,
        EMPTY_CONTENT,
        OVERSIZED,
        INVALID_PATH,
        DUPLICATE_PATH,
        WRITE_FAILED,
        WORKSPACE_UNAVAILABLE
    }
}
```

约束：

- `sessionFiles` 中每个非空条目都要在报告中出现一次，不能因为失败就静默消失。
- `READY` 才允许在清单里写“可读取”和工作区路径。
- 失败只记录稳定原因码，不把异常堆栈或原始 URL 传给模型。
- workspace 关闭、workspace root 为空、文件无 URL、下载失败、空内容、超限、非法路径、同名路径冲突、写入失败都要有对应状态。
- 现有日志保留；新增报告不改变“物化失败不阻断主链路”的语义。

### 5.2 新增纯函数格式化器

新增 `SessionFileContextFormatter`（建议放在 `domain/agent/runtime/tool/workspace` 或 `domain/agent/runtime/prompt`），输入 `List<MaterializedSessionFile>`，输出清单字符串或 `null`。

职责：

- 生成固定头部和空行结构；
- 按 `READY` / 失败状态生成每个文件行；
- 格式化 MIME 和人类可读大小；
- 转义 XML 特殊字符；
- 限制单文件展示名长度和单轮文件数；
- 不做任何工具选择、读取建议或行为指导。

该格式化器是纯函数，不依赖 Spring，便于单测。

### 5.3 `AgentContext` 暂存本轮清单

在 `AgentContext` 第 4 区“提示词与文件上下文”新增：

```java
String turnFileContext;
```

并提供白名单 setter：

```java
public void setTurnFileContext(String turnFileContext) {
    this.turnFileContext = turnFileContext;
}
```

`PrepareAgentContextAssembly.assemble(...)` 在 `materializeSessionFiles(...)` 之后：

```java
List<MaterializedSessionFile> materialized =
        workspaceSessionFileMaterializer.materialize(agentContext, request.getSessionFiles());
agentContext.setTurnFileContext(SessionFileContextFormatter.format(materialized));
```

如果 materializer 为 `null`、`sessionFiles` 为空或格式化结果为空，则不设置或保持 `null`。

### 5.4 `BaseAgent.run` 在 query 前插入

在 `BaseAgent.run` 完成 working memory 替换 / `session_env` 初始化之后、追加用户 query 之前插入：

```java
appendTurnFileContextMessage();
if (query != null && !query.isEmpty()) {
    updateMemory(RoleType.USER, userContent, null);
}
```

新增 protected 方法：

```java
protected void appendTurnFileContextMessage() {
    if (context == null || memory == null) {
        return;
    }
    String hint = StringUtils.trimToNull(context.getTurnFileContext());
    if (hint == null) {
        return;
    }
    memory.addMessage(Message.modelOnlyUserMessage(
            hint,
            Message.MODEL_ONLY_KIND_FILE_CONTEXT
    ));
}
```

顺序必须是“先替换历史 / seed env，再插入清单，最后追加 query”。不能在 `replaceMessages` 之前插入，否则会被历史替换掉。

### 5.5 `Message` 增加 modelOnly 分类

当前 `WorkingMemoryProjector.resolveMessageKind(...)` 把所有 `modelOnly` 消息都标成 `background_notification`。如果不改，附件清单在 trace / 复盘中会被误标。

建议改动：

- `Message` 新增 `String modelOnlyKind;`；
- `Message.copyOf(...)` 保留该字段；
- 新增常量：

```java
public static final String MODEL_ONLY_KIND_BACKGROUND_NOTIFICATION = "background_notification";
public static final String MODEL_ONLY_KIND_FILE_CONTEXT = "file_context";
```

- 保留现有 `modelOnlyUserMessage(String content)`，默认 kind 为 `background_notification`，保证后台任务通知行为不变；
- 新增 `modelOnlyUserMessage(String content, String kind)`。

`WorkingMemoryProjector`：

- `resolveMessageKind(...)` 对 `modelOnly` 消息优先返回 `message.getModelOnlyKind()`，为空时回退 `background_notification`；
- `hydrate(...)` 在 `visibility=MODEL_ONLY` 时同时恢复 `modelOnly=true` 和 `modelOnlyKind=row.messageKind`。

### 5.6 明确否决的方案

| 方案 | 为什么不选 |
|---|---|
| 把清单拼进用户 `query` | 污染用户可见历史、LTM、session_search；用户会看到系统文案；`query` 不再等于用户原文 |
| 把清单塞进 system prompt | system prompt 会话级冻结，动态文件列表破坏 prompt cache；语义也不属于系统身份 |
| 自动调用 `workspace_list` 再注入 tool 结果 | 制造假工具调用和时间线噪音，多一轮成本；清单只是事实，不需要工具执行 |
| 自动读取文件内容 / 自动多模态注入 | token、隐私、大小和解析成本不可控；本计划只解决“模型不知道有文件” |
| 把清单做成 user-visible 消息 | 用户已经看到附件 chip；重复展示没有价值，还会污染历史 |

## 6. 实施步骤

### Step 1：物化报告

- 修改 `WorkspaceSessionFileMaterializer`，返回逐文件报告。
- 定义 `MaterializedSessionFile` / `Status`。
- 覆盖 workspace 关闭、无 URL、下载失败、空内容、超限、非法路径、重复路径、写入失败。

验证：

- 更新 `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceSessionFileMaterializerTest.java`；
- 新增失败状态断言；
- 确认原有二进制写入、嵌套路径、同名文件、路径穿越测试仍通过。

### Step 2：清单格式化器

- 新增 `SessionFileContextFormatter`。
- 严格按 4.2 的格式输出，不增加工具指引。
- 处理大小、MIME、转义、截断、20 文件上限。

验证：

- 新增 `SessionFileContextFormatterTest`；
- 覆盖空列表、单文件、多文件、READY / 失败状态、特殊字符、超长文件名、超过 20 个文件。

### Step 3：接入 `AgentContext` 与 Prepare

- `AgentContext` 新增 `turnFileContext` 和 setter。
- `PrepareAgentContextAssembly` 在物化后生成并写入。
- materializer 为空或没有附件时保持 `null`。

验证：

- 更新 `PrepareAgentContextAssemblyTest`；
- 断言有附件时 `turnFileContext` 含文件名和路径；
- 断言无附件时为 `null`；
- 断言物化失败时清单包含失败状态。

### Step 4：持久化分类

- `Message` 新增 `modelOnlyKind`、常量和重载工厂。
- `Message.copyOf` 保留字段。
- `WorkingMemoryProjector` 写入 / 恢复 `file_context`。

验证：

- 更新 `MessageCopyOfTest`；
- 更新 `BackgroundTaskNotificationTest`，确认后台通知仍为 `background_notification`；
- 新增 `FileContextProjectionTest`，确认 `file_context` 投影后 visibility 为 `MODEL_ONLY`，hydrate 后 `modelOnly=true` 且 kind 恢复。

### Step 5：BaseAgent 注入

- 新增 `appendTurnFileContextMessage()`。
- 在 `BaseAgent.run` 的历史替换 / env 初始化之后、query 追加之前调用。

验证：

- 新增 `BaseAgentTurnFileContextTest`；
- 用 `TestAgent` 覆盖 `step()` 立即结束；
- 断言消息顺序为 `[file_context] -> [query]`；
- 断言 `role=USER`、`modelOnly=true`、`modelOnlyKind=file_context`；
- 断言无附件时不插入。
- 补一条 `LlmRequestAssembler` 同包测试，断言 `file_context` 消息按 USER 进入 `LlmRequest.messages`，且顺序不变。

### Step 6：集成验证与文档

- 启动后端，走一次真实上传 + 发送。
- 通过测试捕获的 `LlmRequest` / Spring AI 消息适配层断言 `messages[]` 顺序；如环境有请求日志，再用日志复核。
- 确认用户可见聊天记录没有清单。
- 下一轮追问文件，确认清单仍在 working memory。
- 更新文档并跑文档检查。

## 7. 验证方式

### 7.1 自动化测试

Domain 层：

```powershell
mvn test -pl Cute-agent-domain -am -DskipTests=false -Dtest=SessionFileContextFormatterTest,BaseAgentTurnFileContextTest,BackgroundTaskNotificationTest,FileContextProjectionTest,PrepareAgentContextAssemblyTest
```

App 层：

```powershell
mvn test -pl Cute-agent-app -DskipTests=false -Dtest=WorkspaceSessionFileMaterializerTest,MessageCopyOfTest
```

文档检查：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：

- 测试全绿；
- `failures: 0`；
- `broken links: 0`；
- `broken code anchors: 0`；
- 已知 diagram revision / active plan frontmatter warning 不阻塞，但要在结果里说明。

### 7.2 手工 E2E

1. 上传 `report.pdf` + `photo.png`，发送“看看这两个文件”。
2. 通过测试捕获的 `LlmRequest` 或后端请求日志，确认 `messages[]` 中存在：
   - `USER modelOnly` 的附件清单；
   - 清单位于用户 query 之前；
   - 清单含两个文件名和工作区相对路径；
   - 清单没有工具指引和行为指导。
3. 查看用户聊天记录：只有用户原文和附件 chip，没有附件清单。
4. 下一轮发送“刚才那个 PDF 呢”，确认清单仍能从 working memory 恢复。
5. 刷新页面并继续对话，确认清单不丢失。
6. 用超限或下载失败的文件测试，确认清单显示失败状态，模型不会得到“可读取”的假路径。
7. 无附件发送，确认不插入任何附件清单消息。

### 7.3 回归检查

- `workspace_list` / `workspace_read` 行为不变；
- 后台任务通知仍以 `background_notification` 持久化；
- LTM flush 输入不包含附件清单；
- session_search 不返回附件清单；
- 任务复盘 trace 中附件清单的 `messageKind` 为 `file_context`。

## 8. 风险与回滚

### 8.1 风险

- **连续 USER 消息**：首轮已有 `session_env`（USER）+ query（USER），本次再加一条 USER。现有 `SpringAiMessageMapper` 不合并同角色消息；若个别供应商不接受，可将清单 role 改为 SYSTEM，其他设计不变。
- **额外 token**：每个带附件回合多一条短清单。通过 20 文件上限、120 字符文件名上限控制。
- **提示过期**：文件后续被删除或替换时，清单仍描述上传时状态；清单头部写“本轮”，并接受“以工作区实际文件为准”的边界。
- **文件名隐私**：文件名和相对路径会进入模型上下文；这是让模型知道附件存在的必要信息。不发送签名 URL、绝对路径和文件内容。
- **物化失败**：清单会显示失败状态，但不会阻止主请求；模型可能尝试读取不存在的文件，属于可接受的一次失败工具调用。

### 8.2 回滚

- 本计划不新增数据库表或字段，回滚不需要迁移。
- 回滚时移除 `appendTurnFileContextMessage()` 调用和 `turnFileContext` 写入即可；旧 `working_memory` 行仍可正常 hydrate。
- 新增的 `modelOnlyKind` 是向后兼容字段：旧行没有该值时回退 `background_notification`。

## 9. 文档影响面

- `docs/architecture/runtime/README.md`
  - 修正 `sessionFiles` 行当前已过时的“转 `productFiles`”描述；
  - 新增“上传附件模型可见清单”契约和消息顺序。
- `docs/architecture/workspace-and-artifacts.md`
  - 增加“上传附件物化与模型可见清单”小节，说明物化 best-effort、清单不含内容、失败状态。
- `docs/reference/test-suite-map.md`
  - 登记新增测试和保护关系。
- `docs/product/feature-matrix.md`
  - 如果产品视角认为“模型知道本轮上传了哪些文件”属于用户可感知能力，补一条能力说明和代码入口。
- 不提升 `docs/DOCS-VERSION.md` 的全局基线；本计划不是完整文档审计。

## 10. 结论与遗留项

本计划只做一件事：让模型在本轮消息中看到“用户上传了哪些文件、工作区路径是什么、是否可读取”。它不负责教模型怎么读文件，也不自动读取内容。

已确定的产品选择：

- 清单保留 `<system-reminder>` 包裹；
- 清单只保留事实，不保留工具指引和行为指导；
- 清单持久化到 working memory，下一轮仍可见；
- 不新增数据库表 / 字段；
- 不改前端、不改 system prompt、不改用户 query。

遗留项：

- 如果实测模型仍然不读取文件，优先增强工具 description 或单独的系统提示，不把读取指令重新塞回附件清单。
- 如果后续需要“自动把图片作为多模态内容直接发给模型”，另开计划，不混入本修复。
- 如果后续需要“文件被删除后自动更新清单”，需要额外的 workspace 文件事件模型，本计划不覆盖。

## 11. 实施结果（2026-12-08）

### 11.1 已完成代码

- `WorkspaceSessionFileMaterializer` 已改为逐文件返回 `MaterializedSessionFile`，覆盖 READY、无下载地址、下载失败、空内容、超限、非法路径、路径重复、写入失败和工作区不可用。
- 新增纯函数 `SessionFileContextFormatter`，只输出附件事实清单，包含 XML 转义、文件名截断和 20 文件上限。
- `AgentContext.turnFileContext` 由 `PrepareAgentContextAssembly` 在物化后写入。
- `BaseAgent.run` 在 working memory / `session_env` 初始化之后、用户 query 之前调用 `appendTurnFileContextMessage()`。
- `Message` 新增 `modelOnlyKind` 与 `file_context` / `background_notification` 常量；`WorkingMemoryProjector` 负责投影和 hydrate。
- 未新增数据库表或字段；未改前端、system prompt、用户 query 或自动文件读取。

### 11.2 验证结果

- Domain 定向测试：27 个测试，0 失败。
- Domain 全量测试：1430 个测试，0 失败，2 跳过。
- App 定向测试：17 个测试，0 失败（`WorkspaceSessionFileMaterializerTest`、`MessageCopyOfTest`）。
- 已覆盖消息顺序 `[历史/session_env] → file_context → query`、LLM 出站顺序、working memory 分类与失败状态。
- 真实服务上传 E2E 未执行：本轮环境没有启动后端、文件服务与可用模型；该项仍需在联调环境复核。
