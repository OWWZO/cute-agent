---
title: Composer 附件占位符与工作区资产引用协议计划
type: plan
status: active
owner: wwz
created: 2026-12-18
last_reviewed: 2026-12-18
scope: ui + trigger + case + domain + infrastructure + docs
supersedes:
superseded_by:
---

# Composer 附件占位符与工作区资产引用协议计划

> 2026-12-22 计划审计确认已完成，归档。

日期：2026-12-18
范围：`ui/`、`Cute-agent-trigger/`、`Cute-agent-case/`、`Cute-agent-domain/`、
`Cute-agent-infrastructure/`、`docs/`
参考对照：`D:/zcode/zcode/ZCode-main` 的 TUI 占位符锚点思路；不迁移 ZCode 桌面/Web 的多模态内联链路。

## 1. 一句话

把主对话输入框里的上传附件从“正文 + 平行附件列表”升级为：

```text
用户正文保留稳定占位符
  -> 上传附件提前物化到会话工作区
  -> 占位符绑定工作区相对路径和文件元信息
  -> 发送时把正文与附件绑定一起提交
  -> 后端构造模型可见 Prompt 时把占位符展开成机器可读 asset token
```

目标不是让模型直接看到图片本体，而是让模型同时知道：

1. 这个附件原本位于用户 Prompt 的哪一段文字之间；
2. 它对应工作区里的哪个具体文件；
3. 图片、PDF、Excel、Word 等附件都使用同一套占位符协议。

## 2. 背景与问题

### 2.1 当前行为

当前 Cute-agent 的 Composer 已经支持粘贴/选择文件并异步上传：

- `ui/src/components/ai-elements/prompt-input/index.tsx` 的 `handlePaste` 把剪贴板文件加入附件；
- `ui/src/components/GeneralInput/useAttachmentUploads.ts` 维护 `attachmentOrder` 和 `attachmentUploads`；
- `ui/src/components/GeneralInput/inputMode.ts` 把 `uploadedFiles` 放进提交 payload；
- `ui/src/utils/agentRequest.ts` 把附件映射成 `sessionFiles`；
- 后端通过 `GptQueryRequestMapper` 转成 `AgentExecutionFile`；
- `PrepareAgentContextAssembly.materializeSessionFiles` 在请求执行阶段物化到工作区；
- `SessionFileContextFormatter` 生成模型可见附件清单；
- `BaseAgent.appendTurnFileContextMessage` 把清单作为 model-only 消息插到用户正文前。

这条链路能保留“附件之间的上传顺序”，但不能保留“附件在正文中的位置”。

### 2.2 用户期望

用户会这样输入：

```text
这个首页风格 [Image #1] 改成苹果风。
下面这个弹窗 [Image #2] 的按钮再放大一点。
```

用户随后可能说“这个弹窗”“第一张图”“第二个文件”。当前系统给模型的只是：

```text
一段合并后的正文 + 一份附件清单
```

模型知道“本轮有两个附件”，但不知道哪个附件对应哪句话。

### 2.3 根因

根因不是模型理解能力，而是输入协议把同一件事拆成了两条平行数据：

```text
query: 一段纯文本
sessionFiles: 一个附件列表
```

正文里没有稳定锚点，附件列表也没有 `slot`。一旦进入后端，位置关系已经丢失。

## 3. 参考设计：ZCode 的借鉴边界

### 3.1 ZCode TUI 可借鉴点

ZCode 终端 TUI 在粘贴图片时插入 `[image #N]`：

- `apps/zcode-cli/packages/tui/src/app-clipboard-image.ts`
- `apps/zcode-cli/packages/tui/src/app-input.ts`

它的价值是：把附件锚点写回正文，让附件不再只是列表项。

### 3.2 不照搬 ZCode 桌面/Web 的多模态路线

ZCode 桌面/Web 主要是附件引用，必要时把图片转成多模态内容块。
本计划明确不照搬这一点：

- 不把图片 base64 直接塞进 Agent 首轮模型请求；
- 不在前端或后端生成 `image` content block；
- 不让图片绕过工作区文件链路；
- 不额外提醒模型“必须先调用 workspace_read”。

模型只看机器可读 asset token 和工作区相对路径。是否读取文件，由 Agent 根据现有
`workspace_read` 工具描述自行决定。

## 4. 目标与非目标

### 4.1 目标

1. 粘贴图片/文件时，在光标位置插入稳定占位符。
2. 上传完成后，前端拿到后端返回的**工作区相对路径**，并绑定到占位符 `slot`。
3. 发送请求时，`query` 与 `sessionFiles` 都携带 `slot`。
4. 后端物化/校验附件后，生成模型可见的机器可读 asset token。
5. 模型可见 Prompt 保留附件在正文中的位置关系。
6. 图片、PDF、Excel、Word、代码文件等统一走 `asset` 协议。
7. 用户可见聊天记录保持简洁，只展示占位符或 chip，不展示原始路径。
8. 历史回放、续跑、会话刷新后仍能还原占位符与文件的绑定。

### 4.2 非目标

- 不改变 Agent 的执行策略、ReAct 循环或工具调度语义。
- 不新增 `ai_agent_message*` 或 transcript 第二套主链路。
- 不新增模型多模态图片块。
- 不做富文本编辑器重写；当前阶段仍以 textarea + token 解析为主。
- 不改变文件服务上传 API 的鉴权和 owner 边界。
- 不自动替用户决定“这个/那个”指哪张图；歧义时仍由模型判断或反问。

## 5. 成功标准

1. 用户在输入框中依次输入：

   ```text
   首页参考 [Image #1]，弹窗参考 [Image #2]，按这个改。
   ```

   发送后，模型可见用户消息中 `[Image #1]`、`[Image #2]` 都展开成机器可读 token，
   且分别出现在原文字位置。

2. 每个 token 都包含稳定编号、文件展示名、工作区相对路径、MIME、大小。

3. 模型 Prompt 中不出现图片 base64，也不出现 `image` content block。

4. 删除正文中的 `[Image #1]` 后，对应附件不会发送；删除附件 chip 后，正文中的占位符
   被移除或明确标记为失效。

5. 上传失败、路径越界、slot 重复、正文占位符无对应附件时，请求必须 fail closed，
   不能静默发送错误映射。

6. 刷新页面、续跑、历史回放后，模型仍能从保存的绑定中还原 asset token。

7. 新增测试覆盖前端 token 插入/同步、请求映射、后端校验、Prompt 展开、历史恢复。

## 6. 总体协议

### 6.1 用户可见格式

用户可见正文使用简洁占位符：

```text
[Image #1]
[File #2]
[Asset #3]
```

前端可以把它们渲染成 chip 或缩略图，但底层字符串保持文本 token，便于协议稳定。

### 6.2 模型可见格式

后端展开为机器可读 token：

```text
[asset:1 kind=image name="home.png" path="attachments/home.png" mime="image/png" size=327680]
```

多附件示例：

```text
按这个首页风格 [asset:1 kind=image name="home.png" path="attachments/home.png" mime="image/png" size=327680] 改布局。
参考这个弹窗 [asset:2 kind=image name="dialog.png" path="attachments/dialog.png" mime="image/png" size=184320] 调整按钮。
结合 [asset:3 kind=file name="report.pdf" path="attachments/report.pdf" mime="application/pdf" size=91823] 写摘要。
```

### 6.3 编号规则

- `slot` 是正整数，从 1 开始。
- 用户可见 token 的前端前缀按类型显示：`Image`、`File`、`Asset`。
- 模型可见 token 统一使用 `asset:<slot>`，避免多种同义词。
- 同一条消息内 `slot` 必须唯一。
- 一旦发送，历史中的 `slot` 不再变更；未发送草稿允许重排，但重排时必须同步正文 token
  与附件绑定。

### 6.4 字段定义

| 字段 | 类型 | 含义 |
|---|---|---|
| `slot` | number | 稳定占位符编号 |
| `kind` | `image` \| `file` | 资产类型 |
| `name` | string | 原始展示文件名 |
| `path` | string | 工作区相对路径，禁止绝对路径和签名 URL |
| `mimeType` | string | MIME 类型 |
| `size` | number | 文件字节数 |
| `sourceRef` | string | 上传返回的 resourceKey 或等价稳定引用 |

## 7. 前端设计

### 7.1 模块边界

| 模块 | 新增职责 |
|---|---|
| `ui/src/components/GeneralInput/assetTokens.ts` | token 生成、解析、查找、移除、重排 |
| `ui/src/components/GeneralInput/useAssetAttachments.ts` | 统一附件状态，替代图片专用顺序列表 |
| `ui/src/components/GeneralInput/AssetAttachmentChip.tsx` | 附件 chip 展示与删除 |
| `ui/src/components/ai-elements/prompt-input/index.tsx` | 粘贴时在光标位置插入 token |
| `ui/src/components/GeneralInput/index.tsx` | 正文与附件双向同步、提交门禁 |
| `ui/src/components/GeneralInput/inputMode.ts` | 提交 payload 带 `assetSlots` |
| `ui/src/utils/agentRequest.ts` | 把附件绑定映射为 `sessionFiles[].slot` |

### 7.2 粘贴流程

```text
onPaste
  -> 读取 clipboardData.files
  -> 为每个文件分配 slot
  -> 在 textarea 当前光标位置插入 [Image #N] 或 [File #N]
  -> 创建 pending 附件项
  -> 异步上传
  -> 成功后写回 path / mime / size / sourceRef
```

必须保证：

- 只拦截文件型剪贴板内容；普通文本继续走浏览器默认粘贴。
- 插入位置是用户当前光标，不是正文末尾。
- 多文件粘贴时按剪贴板顺序连续插入。
- 上传期间 token 可见但附件状态为 `uploading`，发送按钮禁用。

### 7.3 上传返回

沿用现有上传接口，但需要确保后端返回或可解析出：

- `resourceKey`
- `originFileName`
- `mimeType`
- `size`
- 工作区相对路径

如果现有上传接口只返回 URL/resourceKey，不返回工作区路径，则新增归一化步骤：

```text
上传成功 -> 调用工作区物化/查询接口 -> 得到 relativePath
```

前端不允许自行拼接绝对路径或伪造相对路径。

### 7.4 正文与附件同步

维护一个纯函数：

```ts
syncAssetsWithText(text, assets): SyncResult
```

规则：

- 正文中不存在的 token：附件标记为 `unused`，不得发送。
- 附件中不存在的 token：正文中标记失效或自动移除，不能保留孤儿 token。
- 删除 chip：删除正文中对应 token。
- 用户手动删除 token：对应附件从待发送集合移除。
- 重复 token：保留第一个，后续标记冲突并阻止发送。

### 7.5 提交门禁

发送前必须全部通过：

1. 正文非空或存在有效附件；
2. 所有 token 都有唯一 slot；
3. 所有 token 都有对应附件；
4. 所有附件上传成功；
5. 所有附件都有合法工作区相对路径；
6. 不存在 `unused`、`conflict`、`failed` 状态的附件。

任一项失败时，展示具体错误，不允许半发送。

## 8. 请求协议设计

### 8.1 前端请求体

建议扩展 `GptQueryRequestVO.FileReferenceVO`：

```json
{
  "query": "这个首页风格 [Image #1] 改成苹果风。",
  "sessionFiles": [
    {
      "slot": 1,
      "kind": "image",
      "fileName": "home.png",
      "mimeType": "image/png",
      "fileSize": 327680,
      "relativePath": "attachments/home.png",
      "resourceKey": "session:home.png:hash",
      "originFileName": "home.png"
    }
  ]
}
```

### 8.2 兼容策略

本计划属于协议行为变更，不保留新旧双链路。

- 新前端必须发送 `slot`。
- 后端发现图片/文件附件缺少 `slot` 时 fail closed，返回明确参数错误。
- 旧历史回放只读已有数据，不反向要求旧行补 `slot`。
- 不新增兼容字段别名，不引入 `imageSlot` / `fileSlot` 两套字段。

## 9. 后端设计

### 9.1 Trigger 层

文件：

- `Cute-agent-trigger/.../vo/GptQueryRequestVO.FileReferenceVO`
- `Cute-agent-trigger/.../mapper/GptQueryRequestMapper`

新增字段：

- `Integer slot`
- `String kind`

Mapper 透传到 `AgentExecutionFile`。

### 9.2 Domain 契约

文件：

- `Cute-agent-domain/.../runtime/command/AgentExecutionFile.java`
- `Cute-agent-domain/.../runtime/tool/workspace/MaterializedSessionFile.java`

新增字段：

- `Integer slot`
- `String assetKind`

`MaterializedSessionFile` 必须保留前端已给出的工作区相对路径；如果后端重新物化导致
路径变化，必须以最终路径为准重建 token。

### 9.3 物化层

文件：

- `Cute-agent-domain/.../runtime/tool/workspace/WorkspaceSessionFileMaterializer.java`

调整：

1. 接收带 `slot` 的附件列表。
2. 下载/写入工作区时保留 `slot`。
3. 校验 `relativePath` 必须位于当前会话工作区内。
4. 文件名冲突时增加稳定后缀，但 `slot` 不变。
5. 返回 `MaterializedSessionFile` 时带 `slot` 和最终相对路径。

### 9.4 Prompt 展开器

新增：

- `AssetPlaceholderExpander`（建议放在 domain runtime helper）

职责：

输入：

```text
用户 query + MaterializedSessionFile 列表
```

输出：

```text
模型可见 user query
```

规则：

- 找到 `[Image #N]`、`[File #N]`、`[Asset #N]`，统一展开为
  `[asset:N kind=... name="..." path="..." mime="..." size=...]`。
- 只展开 READY 状态的附件。
- 失败附件不生成 path token，而是保留用户可见 token 并追加最小失败标记；如果失败附件
  仍被正文引用，则本轮 fail closed，不允许模型误以为文件存在。
- 正文里引用了不存在的 slot：fail closed。
- 附件列表里有未被正文引用的 slot：不进入模型 Prompt，但仍可保留为 artifact 事实。

### 9.5 替换现有 file_context

本计划落地后，删除或退役当前 `SessionFileContextFormatter` 生成的“附件清单”模型消息：

- 不再在用户正文前插入一份平行文件清单；
- 模型可见唯一事实是正文中的 asset token；
- `BaseAgent.appendTurnFileContextMessage` 不再注入旧清单；
- 旧方法若短期仍需存在，只能作为历史回放只读兼容，不能在新 run 中写入。

这点是本计划的关键：不能让模型同时看到“正文 token”和“附件清单”两份信息，否则会产生
新的双事实源。

## 10. 持久化与回放

### 10.1 用户可见文本

聊天记录继续保存用户可见 `query`，即带 `[Image #N]` 的简洁正文。

### 10.2 模型可见文本

每次 LLM 调用需要保存展开后的模型可见文本，至少满足：

- `ai_agent_llm_invocation` 或工作记忆消息中可追溯；
- 刷新后 replay/续跑能重建同样的 token；
- 不把签名 URL 或 base64 写入账本。

### 10.3 续跑

续跑时：

- 用户可见 token 保持原编号；
- 工作区路径从持久化绑定恢复；
- 不重新上传、不重新分配 slot；
- 不把 token 退化成普通附件清单。

## 11. 工具链约束

- 不修改 `workspace_read` 的工具描述，不新增“看到 token 必须读取”的硬提醒。
- `workspace_read` 继续作为通用图片/文件读取能力存在。
- 模型是否读取 asset 由当前 ReAct 决策决定。
- 若后续评测发现模型经常不读图，再单独做工具描述或评测门禁；本计划不夹带该需求。

## 12. 分阶段实施步骤

### Phase 1：前端 token 状态机

- 新增 `assetTokens.ts` 和纯函数测试。
- 粘贴时插入 token。
- 上传结果绑定 slot。
- token 与附件双向同步。
- 提交门禁 fail closed。

verify：

- `ui/` 下相关 vitest 全部通过；
- 手工验证文字-图片-文字-图片顺序输入；
- 删除 token/附件时状态一致。

### Phase 2：请求契约与 Trigger 映射

- 扩展前端 `sessionFiles`。
- 扩展 `FileReferenceVO` 和 `AgentExecutionFile`。
- Mapper 透传 `slot` / `kind`。

verify：

- 前端请求测试断言 `slot` 存在；
- Java mapper 单测断言字段不丢失。

### Phase 3：后端物化与校验

- `WorkspaceSessionFileMaterializer` 保留 slot。
- 校验路径边界。
- `MaterializedSessionFile` 带最终路径和 slot。

verify：

- 正常路径测试；
- 重复 slot 测试；
- 路径越界测试；
- 文件名冲突测试。

### Phase 4：Prompt 展开与旧清单退役

- 新增 `AssetPlaceholderExpander`。
- 构造模型可见用户消息时展开 token。
- 停止向新 run 注入旧 `file_context` 清单。

verify：

- 展开器单测；
- BaseAgent 消息顺序测试；
- 新 run 不再出现旧清单断言。

### Phase 5：持久化、回放、续跑

- 模型可见文本写入工作记忆或 invocation 记录。
- 历史回放恢复 token 绑定。
- 续跑不重新分配 slot。

verify：

- 刷新后 token 仍可展开；
- 续跑不重复上传；
- 回放不显示签名 URL/base64。

### Phase 6：端到端验收

场景 A：文字-图片-文字-图片

```text
这个首页 [Image #1] 改成苹果风。
这个弹窗 [Image #2] 按钮放大。
```

模型可见 Prompt 中两个 token 分别位于原文字位置，且带正确工作区路径。

场景 B：图片 + PDF

```text
根据 [File #1] 总结要点，并参考 [Image #2] 做封面。
```

两种 kind 都能展开。

场景 C：失败与歧义

- 上传失败不能发送；
- 用户删除一个 token 后，该附件不进入模型；
- 用户只说“那个图”且上下文有两个候选时，不要求协议强行消歧，由模型判断或反问。

## 13. 测试计划

### 13.1 前端测试

- `assetTokens.test.ts`
  - 插入 `[Image #1]`；
  - 多文件连续插入；
  - 解析 slot；
  - 删除 token；
  - 重复 token 检测；
  - 路径未就绪时禁止发送。
- `useAssetAttachments.test.tsx`
  - 上传成功绑定路径；
  - 上传失败状态；
  - 删除 chip 同步删除正文 token；
  - 删除正文 token 后附件不再发送。
- `inputMode.test.ts`
  - payload 带 `slot` 和 `kind`。
- `agentRequest.test.ts`
  - `sessionFiles` 字段完整且不泄漏 URL 到 `query`。

### 13.2 后端测试

- `GptQueryRequestMapperTest`
- `WorkspaceSessionFileMaterializerTest`
- `AssetPlaceholderExpanderTest`
- `BaseAgentAssetPromptTest`
- `ConversationHistoryAssetTokenRestoreTest`

### 13.3 文档检查

运行：

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。

## 14. 文档影响

- 新增/更新：
  - 本计划；
  - `docs/reference/composer-attachment-upload-contract.md`；
  - `docs/reference/composer-prompt-context-contract.md`；
  - `docs/architecture/workspace-and-artifacts.md`；
  - `docs/architecture/request-flow.md`；
  - `docs/product/feature-matrix.md`；
  - `docs/reference/api-catalog.md` / `api-reference.md`（若请求字段正式扩展）；
  - `docs/COVERAGE-MATRIX.md`。
- 是否需要更新能力地图：是，用户可见能力变化。
- 是否需要更新架构文档：是，Prompt 构造链变化。
- 是否需要更新参考文档：是，新协议和请求字段变化。
- 是否需要写决策记录：建议后续补 ADR，记录“占位符 token 优于平行附件清单”的取舍。
- 是否需要更新 known-drift：是，旧 `file_context` 清单退役后要登记旧文档漂移。
- 是否需要重跑 zread：否。
- 验证人 / 日期：wwz / 2026-12-18。

## 15. 风险与取舍

| 风险 | 处理 |
|---|---|
| token 被用户手动改坏 | 解析失败则阻止发送并提示，不静默纠正 |
| 用户删除正文但附件还在 | 附件标记 unused，不进入模型和 artifact 事实 |
| 工作区路径上传后变化 | 以最终物化路径为准重建 token 映射，slot 不变 |
| 多文件顺序与 slot 不一致 | 发送前校验 token 出现顺序，允许非连续但必须唯一 |
| 模型不主动读文件 | 本计划不处理；后续用评测验证，不在 prompt 中堆提醒 |
| 旧历史缺 slot | 只读兼容，不反向补数据；新 run 必须 fail closed |

## 16. 验收清单

- [x] 前端可以在光标位置插入 `[Image #N]` / `[File #N]`
- [x] 附件异步上传后返回工作区相对路径并绑定 slot
- [x] 正文 token 与附件 chip 双向同步
- [x] 请求体携带 slot/kind/path/mime/size/sourceRef
- [x] 后端校验 slot 唯一、路径合法、正文引用完整
- [x] 模型可见 Prompt 中原位置展开 `[asset:N ...]`
- [x] 新 run 不再注入旧附件清单
- [x] 图片不转多模态块、不写 base64 到 Prompt
- [x] 刷新、续跑、回放均可还原绑定
- [x] 文档同步并 `check-docs.ps1` 通过

### 16.1 实施记录（2026-12-18）

- 前端占位符与门禁：`ui/src/components/GeneralInput/assetTokens.ts`。
- 上传返回工作区相对路径：`CuteFileGateway` 生成
  `attachments/<12位token>/<安全文件名>`，经 DTO / VO / 端口适配返回前端。
- 后端准入与展开：`AssetPlaceholderExpander`、`GptQueryApplicationService`、
  `PrepareAgentContextAssembly`、`AgentContext.modelQuery`。
- 旧链路退役：删除 `SessionFileContextFormatter` 及其测试，`BaseAgent` 不再注入
  `file_context` 清单。
- 兼容逻辑清理：删除 `Message.MODEL_ONLY_KIND_FILE_CONTEXT` 常量与旧测试；
  `WorkspaceSessionFileMaterializer` 不再从 `originFileName` / `fileName` 推断路径，
  缺少 `relativePath` 直接返回 `INVALID_PATH` / `missing_relative_path`。
- 回放恢复：Execution Ledger input artifact 元数据保存 `slot` / `assetKind` /
  `relativePath`，`WorkingMemoryReplayService` 可重建 asset token。
- 保护测试：`assetTokens.test.ts`、`agentRequest.test.ts`、
  `AssetPlaceholderExpanderTest`、`PrepareAgentContextAssemblyTest`、
  `BaseAgentModelQueryTest`、`WorkingMemoryReplayServiceTest`、
  `WorkspaceSessionFileMaterializerTest`、`AgentStreamContractTest`、
  `CuteFileGatewayUploadPathTest`。

## 17. 结论与遗留项

本计划选择的是“正文内机器可读资产 token + 工作区相对路径”的路线。
它解决了当前“附件位置和正文分离”的根因，同时避免 ZCode 桌面/Web 那种图片直接进
多模态内容块的请求体成本。

落地后如果评测发现模型仍然无法正确判断“这个/那个”的指代，后续应单独做指代消歧评测
或 prompt 规则，不应在本协议里混入额外行为指导。
