---
title: P1：file 事件不再生成时间线文件卡 + 截图预览自包含
type: plan
status: active
owner: wwz
created: 2026-12-12
last_reviewed: 2026-12-12
scope: ConversationRowMapper、CliArtifactMaterializer、ArtifactCard、workspace file tree
supersedes:
superseded_by:
---

# P1：file 事件不再生成时间线文件卡 + 截图预览自包含

> 2026-12-22 王确认免验收，直接归档。

## 1. 结论

这两个现象是同一个根因的两面：

1. `browser.command` 截图产生的 `file` 事件被投影成了时间线里的 `artifact` 行，
   于是 Bash 工具卡下面多出一张 `hw8-detail.png` 文件卡。
2. 这张 `artifact` 行没有把 `fileInfo` 里的 `domainUrl / ossUrl` 带进 payload，
   前端又把它当成一个“有 URL 的文件”打开，最终落到
   `FileList` / `FilePreviewSwitch` 的“引用资源不存在或已失效”。

根治方向不是给文件卡再补一个显示状态，而是回到契约：

> `file` 事件是文件索引同步，不是时间线展示行；只有自包含的正式产物才允许成为
> `artifact` 行。

本 P1 做三件事：

- CLI / browser / code_mode 产生的 `file` 事件显式标 `fileListOnly=true`，不再生成
  `artifact` 行；旧数据按工具身份兜底过滤。
- 仍然保留的文档产物 `artifact` 行必须从 `fileInfo` 读取预览/下载 URL，做到
  “行自包含”。
- 前端文件卡只接受有 URL 的文件；没有 URL 时显示缺失态，不再渲染一张点了必报错的卡。

不新建表、不改协议版本、不改变现有视觉语言。

> 本计划不包含 E2B workspace sync 的 P1。那部分见
> `docs/plans/active/2026-12-12-e2b-workspace-sync-p1-ledger-and-quarantine-plan.md`，
> 两条 P1 不要混在一起实施。

## 2. 现场与证据

### 2.1 截图文件卡

现场来自 `code_mode` 内的 `browser.command`：

```text
browser.command({ args: ["--session", "jmu-kt", "--json", "screenshot", "--out", "hw8-detail.png"] })
```

工具结果里有：

```json
{
  "artifacts": [
    {
      "relativePath": "hw8-detail.png",
      "fileName": "hw8-detail.png",
      "domainUrl": "...",
      "ossUrl": "...",
      "fileSize": 43305
    }
  ]
}
```

但前端时间线在 Bash 卡下面又画了一张 `hw8-detail.png` 文件卡；点开后显示
“文件不可读取 / 引用资源不存在或已失效”。

### 2.2 代码证据

**事件侧**

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactMaterializer.java:222`
  的 `emitFileEvent()` 发送了 `fileInfo`，但没有写 `fileListOnly`。
- `WorkspaceFileRegistration.buildFileEvent()` 会写 `fileListOnly=true`；
  两条文件事件路径的语义不一致。

**行映射侧**

- `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:255`
  只过滤 `isFileListOnly(eventData)` 为 true 的 `artifact` 行。
- `ConversationRowMapper.java:187` 的 `dropWorkspaceFileArtifacts()` 只覆盖
  `run_sql / workspace_write / workspace_edit / code_interpreter / code_execution /
  data_analysis`，没有 `browser / agent_browser / code_mode / code_mode.browser /
  host_cli / bash`。
- `code_mode` 内部调用登记为 `code_mode.browser`，它的 `toolCallId` 不一定对应一张
  真实的时间线工具行，所以只按 `parentRowId` 找不到父工具。

**payload 侧**

- `ConversationRowMapper.java:546` 的 `case ARTIFACT` 只读
  `artifactRefs` 和顶层 `previewUrl / downloadUrl`。
- `CliArtifactMaterializer.emitFileEvent()` 和
  `AbstractDocRemoteTool.emitFileMessage()` 都把文件放在 `fileInfo` 数组里。
- 结果是：`path / title` 能读到，`previewUrl / downloadUrl` 读不到。

**前端侧**

- `ui/src/conversation/render/ConversationRowView.tsx:58` 的 `ArtifactCard`
  直接用 `payload.downloadUrl || payload.previewUrl` 组 `CHAT.TFile`，没有 URL 时
  仍然渲染成可点击卡。
- `ui/src/components/ActionView/FileList.tsx:185` 的 `missing` 只认文件对象上的
  `missing` 标记；`ArtifactCard` 没有设置这个标记。
- `FilePreviewSwitch` 拿到空 URL 后抛“引用资源不存在或已失效”。

### 2.3 为什么旧逻辑只修了一半

`docs/architecture/timeline-render-contract.md` 已经写明：

> 文件类工具的 `fileListOnly` 文件事件不生成 `artifact` 行；冷回放只剩目录行时
> 按父工具身份兜底过滤。

但 CLI 物化路径没有遵守这条契约：

- 新事件没有 `fileListOnly`；
- 旧事件没有可匹配的父工具行；
- `artifact` payload 又没有自包含 URL。

所以这不是“某个组件显示错了”，而是文件事件、行投影、文件卡三层语义没有对齐。

## 3. ZCode 对照

### 3.1 ZCode 的 `artifact` 行是正式产物，不是文件索引

`D:\zcode\zcode\ZCode-main\packages\shared\src\zcode-protocol-v4\rows.ts`
的 `artifactRowSchema` 要求：

```text
artifactVersionId / logicalArtifactKey / displayName / artifactType /
mimeType / sizeBytes / sha256 / ref / state
```

这是一条自包含的正式产物行，有版本、哈希和读取引用。
它不是“某个工具刚写了一个文件”的索引事件。

### 3.2 ZCode 的文件预览卡来自助手正文引用，并做存在性校验

`packages/ui/src/lib/assistantPreviewCards.ts` 从助手正文里的文件引用构建预览卡；
`packages/ui/src/lib/assistantPreviewCardValidation.ts` 在渲染前调用
`fileService.checkFilesExist({ paths })`，文件不存在就不展示。

也就是说：

- 文件卡不是每个工具调用的默认产物；
- 文件卡必须能解析到真实文件；
- 不存在的文件不会变成一张可点击的死卡。

### 3.3 ZCode 的工具行自己承载工具结果

ZCode 的 `toolCallRowSchema` 自带 `inputText / output / display / error`，
工具产生的文件不会自动再生成一条独立的 `artifact` 行。
文件展示由文件树、助手正文引用卡和工具自己的 display 承担。

### 3.4 我们的差距

我们的 `artifact` 行同时承担了两种职责：

- CLI / workspace 写文件的索引同步；
- 文档生成等用户可见产物的展示。

但 wire 上没有区分，payload 又不自包含，所以出现：

- 截图这种中间文件被画成正式产物卡；
- 正式产物卡反而没有 URL；
- 前端只能靠“有没有 URL”猜，猜错就报“引用资源不存在”。

## 4. 设计决定

### 4.1 `file` 事件的语义

`file` 事件只做两件事：

1. 同步左侧 workspace 文件树（通过 `workspace_file` 控制帧触发重新读取磁盘树）；
2. 把产物登记进 Execution Ledger，供回放和文件服务使用。

它默认**不**生成时间线 `artifact` 行。

### 4.2 什么时候允许 `artifact` 行

只有满足以下条件的文件事件才允许成为 `artifact` 行：

- 它是用户可见的正式交付物（例如文档生成结果）；
- payload 自包含 `previewUrl / downloadUrl / fileName / relativePath / fileSize`；
- 前端能直接打开，不依赖再回查别的行或 `chat.tasks`。

当前系统里符合条件的是文档生成类工具；CLI / browser / code_mode / workspace
write/edit 都属于索引型文件事件，不生成行。

### 4.3 文件展示的三个入口

索引型文件不进入时间线后，用户仍然有三个入口：

1. 左侧 workspace 文件树（磁盘事实源）；
2. 助手终答 Markdown 里的 `$$$` 文件卡 / 相对路径链接；
3. 工具卡自己的预览入口（如果该工具有一等公民视图）。

这比“每个工具结果下面再挂一张文件卡”更接近 ZCode 的职责划分。

### 4.4 不引入正式 artifact 版本表

ZCode 的 `artifactVersionId + sha256 + ref` 需要独立的产物版本事实。
当前 P1 不新建 `ai_agent_conversation_row` 或 artifact version 表；
只把现有 `file` 事件的语义收紧，避免为了对齐而制造第二套业务真相。

## 5. 变更清单

### 5.1 后端：文件事件语义

**文件：**
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactMaterializer.java`

- 在 `emitFileEvent()` 的事件里增加：

```java
event.put("fileListOnly", true);
```

- 保留 `toolCallId / toolName / fileInfo`，因为文件树失效通知和账本仍需要它们。
- 不删除 `file` 事件本身；删除它会让 workspace 文件树失去实时失效信号。

**文件：**
`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/doc/AbstractDocRemoteTool.java`

- 文档生成类 `file` 事件保持“可展示产物”语义，不写 `fileListOnly`。
- 确认 `fileInfo` 里的 `fileName / relativePath / domainUrl / ossUrl / fileSize`
  完整；这是后端 payload 自包含的来源。

**可选收敛：**

如果不想让每个调用方各自记 `fileListOnly`，可以抽一个
`FileUiEventFactory.indexOnly(...)` / `deliverable(...)`。
但本 P1 不强制做这层抽象，避免为了两个调用点引入新框架。

### 5.2 后端：行过滤

**文件：**
`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java`

1. `mapItem()` 保留现有 `isFileListOnly(eventData)` 过滤。
2. 增加旧数据兜底：

```text
if kind == ARTIFACT && isLegacyIndexOnlyFileEvent(eventData) -> return null
```

`isLegacyIndexOnlyFileEvent` 的判定：

- `toolName` 属于索引型工具集合：
  `run_sql / workspace_write / workspace_edit / code_interpreter /
  code_execution / data_analysis / browser / agent_browser / host_cli / bash /
  code_mode`；
- 或 `toolName` 以 `code_mode.` 开头；
- 或事件没有 `fileListOnly`，但 `fileInfo` 存在且父工具属于上述集合。

这是旧数据兼容，不是新契约。新事件必须显式带 `fileListOnly`。

3. 把 `dropWorkspaceFileArtifacts()` 改名为 `dropIndexOnlyFileArtifacts()`，
   或保留方法名但把集合扩展到上述工具。
   对 `code_mode.browser` 这类没有父工具行的事件，按 `eventData.toolName` 兜底，
   不能只按 `parentRowId`。

4. 不要在这里删掉所有 `ARTIFACT` 行。
   文档生成类产物仍然需要文件卡；它们是有 URL 的正式交付物。

### 5.3 后端：artifact payload 自包含

**文件：**
`Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java`

`payloadOf(ARTIFACT)` 改为三级读取：

1. `fileInfo[0]`：
   - `path` ← `relativePath`
   - `title` ← `fileName`
   - `previewUrl` ← `domainUrl`
   - `downloadUrl` ← `ossUrl`
   - `size` ← `fileSize`
   - `mime` ← `mimeType`（如果有）
2. `artifactRefs[0]`：兼容已有引用结构。
3. 顶层字段：兼容旧事件。

同时把 `toolName` 写进 payload，供旧数据过滤和前端诊断使用。

验收标准：一条文档生成 `artifact` 行只靠自己就能回答：

```text
文件名是什么、相对路径是什么、预览 URL 是什么、下载 URL 是什么、多大。
```

### 5.4 前端：文件卡不再接受空 URL

**文件：**
`ui/src/conversation/render/ConversationRowView.tsx`

- `ArtifactCard` 改用统一的 `normalizeTaskFile`（或同等的 payload→TFile 映射），
  不再手写 `url: text(payload.downloadUrl) || text(payload.previewUrl)`。
- 如果归一化后 `missing === true` 或 `!url && !downloadUrl`：
  - 不渲染可点击卡；
  - 或渲染与 `FileList` 一致的“文件不可读取”静态态。
- 不允许把空 URL 的 `CHAT.TFile` 传给 `onChangeFile`。

**文件：**
`ui/src/conversation/render/rowsToChatItems.ts`

- `artifactRowToTask` 在 `url / downloadUrl` 都为空时返回 `null`，
  不把死文件注入 `chat.tasks`。
- 如果保留 `fileListOnly` 判断，继续保留；它是第二道防线。

**文件：**
`ui/src/components/ActionView/FileList.tsx`

- `missing` 判定增加“没有 URL”：

```text
missing = Boolean(fileItem) &&
  (Boolean(fileItem.missing) || (!fileItem.url && !fileItem.downloadUrl))
```

- 这样即使上游漏标 `missing`，也只会显示“文件不可读取”，
  不会让 `FilePreviewSwitch` 抛“引用资源不存在或已失效”。

### 5.5 测试

**后端**

- `CliArtifactMaterializerTest`（或现有 CLI artifact 测试）：
  - 文件事件包含 `fileListOnly=true`；
  - `ConversationRowMapper` 不再为它生成 `ARTIFACT` 行；
  - 文件仍进入账本 artifact 列表。
- `ConversationRowMapperTest`：
  - `browser / code_mode.browser / host_cli` 的 `file` 事件不生成行；
  - 文档生成 `file` 事件生成一行，且 payload 带 `previewUrl / downloadUrl`；
  - 旧数据没有 `fileListOnly` 时，按 `toolName` 兜底过滤；
  - `workspace_write/edit` 现有行为不回归。
- `ConversationRowPayloadWireTest`：
  - `artifact` payload 的 `previewUrl / downloadUrl / path / title` 可序列化并回读。

**前端**

- `ConversationRowView.test.tsx`：
  - 有 URL 的 `artifact` 行渲染文件卡；
  - 无 URL 的 `artifact` 行不渲染可点击卡 / 渲染缺失态。
- `rowsToChatItems.test.ts`：
  - 无 URL 的 `artifact` 行不进入 `tasks`；
  - 有 URL 的文档产物行仍进入 `tasks`。
- `fileContentRender.test.ts` / `FileList` 相关测试：
  - 空 URL 显示“文件不可读取”；
  - 不再出现“引用资源不存在或已失效”的渲染器异常路径。

**E2E**

- `browser.command screenshot --out hw8-detail.png`：
  - 时间线不再出现 `hw8-detail.png` 独立文件卡；
  - 左侧 workspace 文件树出现该文件；
  - 点击文件树中的图片能正常预览；
  - 页面不出现“引用资源不存在或已失效”。
- 文档生成：
  - 文件卡只出现一次；
  - 点击能预览；
  - 刷新后仍能预览。
- 旧会话：
  - 含旧 `artifact` 行的会话刷新后不再出现截图类文件卡；
  - 文档产物卡仍可见且可打开。

### 5.6 文档同步

- `docs/architecture/timeline-render-contract.md`：
  - 把“文件类工具的 `fileListOnly` 文件事件不生成 `artifact` 行”扩展为
    “CLI / browser / code_mode / workspace write/edit 都是索引型文件事件”；
  - 增加“保留的 `artifact` 行必须自包含 URL”的不变量。
- `docs/reference/file-service-artifact-publishing-contract.md`：
  - 明确 `fileListOnly` 的语义和适用工具。
- `docs/reference/artifact-card-contract.md`：
  - 文件卡只消费自包含产物；空 URL 不渲染可点击卡。
- `docs/reference/test-suite-map.md`：
  - 增加本计划的保护测试。
- `docs/README.md`：
  - 登记本计划。

## 6. 实施顺序

1. **后端事件标志**
   - `CliArtifactMaterializer.emitFileEvent()` 增加 `fileListOnly=true`。
2. **后端旧数据兜底**
   - `ConversationRowMapper` 扩展索引型工具集；
   - `code_mode.*` 按 `toolName` 兜底。
3. **后端 payload 自包含**
   - `payloadOf(ARTIFACT)` 读取 `fileInfo[0]`。
4. **前端防线**
   - `ArtifactCard` / `rowsToChatItems` / `FileList` 处理空 URL。
5. **测试**
   - 先补后端行映射测试，再补前端组件测试，最后跑 E2E。
6. **文档**
   - 同步上述四份文档和索引。

每一步都独立可回滚；不要在一次提交里同时改事件、行映射和视觉组件。

## 7. 风险与回滚

| 风险 | 影响 | 处理 |
|---|---|---|
| CLI / browser 的独立文件卡消失 | 用户少了一个“在时间线里直接点文件”的入口 | 文件仍在左侧 workspace 树；终答 Markdown 仍可用 `$$$` 文件卡；这是本 P1 的预期行为 |
| 旧会话过滤过度 | 文档产物卡被误删 | 只过滤索引型工具；文档生成工具不在集合内；用 `ConversationRowMapperTest` 锁定 |
| `code_mode.browser` 没有父工具行 | 只按 `parentRowId` 过滤不到 | 增加 `eventData.toolName` 兜底；新事件用 `fileListOnly` 不依赖父行 |
| `fileInfo` 字段名不一致 | payload 仍可能缺 URL | 统一按 `relativePath / fileName / domainUrl / ossUrl / fileSize` 读取，并保留 `artifactRefs` / 顶层兜底 |
| 前端仍有其他入口构造空 URL 文件 | 仍可能报“引用资源不存在” | `FileList.missing` 增加空 URL 判定；`ArtifactCard` 不再手写 URL |

回滚方式：

- 本 P1 不改表、不改协议版本，回滚只需回退代码。
- 如果只想临时恢复截图卡，可回退 `CliArtifactMaterializer` 的
  `fileListOnly` 一行；但“引用资源不存在”仍需 payload 修复。

## 8. 验收标准

- [ ] `browser.command screenshot --out ...` 不再在时间线生成独立文件卡。
- [ ] 截图文件出现在左侧 workspace 文件树，点击能正常预览。
- [ ] 页面不再出现“引用资源不存在或已失效”。
- [ ] 文档生成文件卡只出现一次，点击可预览，刷新后仍可预览。
- [ ] 旧会话刷新后不再出现截图类 `artifact` 行。
- [ ] `ConversationRowMapperTest`、`CliArtifactMaterializerTest`、
      `ConversationRowView.test.tsx`、`rowsToChatItems.test.ts` 通过。
- [ ] `docs/architecture/timeline-render-contract.md` 等文档已同步。
- [ ] `scripts/check-docs.ps1` 无 broken link / broken code anchor。

## 9. 不在本计划范围

- E2B workspace sync 的逐文件记账、partial 账本与 quarantine；
- 正式 artifact 版本表 / `artifactVersionId` / `sha256` 持久化；
- ZCode 的 `artifactVersionId + ref` 分享产物协议；
- 浏览器截图的内联大图预览（如果后续需要，应作为工具卡的一等公民视图单独设计，
  而不是重新把它变成 `artifact` 行）。

## 10. 实施记录（2026-12-13）

已完成：

- `CliArtifactMaterializer#emitFileEvent` 增加 `fileListOnly=true`。
- `ConversationRowMapper` 增加索引型工具集合与 `code_mode.*` 前缀兜底；
  `dropIndexOnlyFileArtifacts` 同时按 payload `fileListOnly`、`toolName` 和父工具行过滤。
- `ConversationRowMapper#payloadOf(ARTIFACT)` 从 `fileInfo[0]` 读取
  `fileName / relativePath / domainUrl / ossUrl / fileSize`，并兼容实时链路里的
  `File` / `CodeInterpreterResponse.FileInfo` 值对象。
- `ArtifactCard` 改用 `normalizeTaskFile`，空 URL / `missing` 不渲染可点击卡。
- `rowsToChatItems.artifactRowToTask` 不再把空 URL 的 artifact 注入任务树。
- `FileList` 的缺失判定增加“空 URL”。
- 文档已同步：`timeline-render-contract.md`、`artifact-card-contract.md`、
  `file-service-artifact-publishing-contract.md`、`test-suite-map.md`。

验证：

- `npx vitest run`：`256` 个测试文件、`2148` 个测试全部通过。
- `npx tsc -b`：通过。
- 改动文件 ESLint：`0` error（2 条既有 react-refresh warning）。
- `ConversationRowMapperTest`：`33/33` 通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、
  `broken code anchors: 0`。
- `CliArtifactMaterializerTest` 已补 `fileListOnly=true` 断言，但 `Cute-agent-app`
  测试编译仍被既有无关错误 `ToolSchemaNormalizerTest.java` 找不到
  `PdfReaderTool` 挡住，未能单独跑通。
