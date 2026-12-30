---
title: Composer 附件上传队列状态机契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-18
verified_commit: 86e17304
scope: composer attachment upload queue + placeholder binding + file normalization
source_zread:
supersedes:
superseded_by:
---

# Composer 附件上传队列状态机契约

## 它解决什么问题

输入区附件上传是一个小型但容易出错的状态机：`pending`、`uploading`、`success`、`error` 四个状态要稳定显示，异步回调不能创建幽灵附件，会话切换要清空旧附件，重试必须读取最新 File。附件还必须绑定正文中的稳定占位符，保证模型知道图片/文件位于用户 Prompt 的哪一段。

## 适用范围

- `uploadQueue.ts` 的纯状态更新。
- `useAttachmentUploads.ts` 的 React hook。
- `agentFile.ts` 的上传响应归一化。
- `assetTokens.ts` 的占位符插入、解析、整块删除与发送门禁。
- `GeneralInput/index.tsx` 的正文与附件双向同步。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-12-18
- 主要代码入口：
  - `ui/src/components/GeneralInput/assetTokens.ts`
  - `ui/src/components/GeneralInput/uploadQueue.ts`
  - `ui/src/components/GeneralInput/useAttachmentUploads.ts`
  - `ui/src/components/GeneralInput/index.tsx`
  - `ui/src/components/GeneralInput/UploadAttachmentChip.tsx`
  - `ui/src/services/agentFile.ts`
  - `ui/src/utils/agentRequest.ts`
- 保护测试：
  - `ui/src/components/GeneralInput/assetTokens.test.ts`
  - `ui/src/components/GeneralInput/uploadQueue.test.ts`
  - `ui/src/utils/agentRequest.test.ts`
  - `ui/src/components/GeneralInput/index.test.tsx`
- 已知漂移：
  - `docs/reference/file-service-artifact-publishing-contract.md` 覆盖文件服务与 URL 归一化，但不覆盖输入区队列状态机。

## 状态机

| 状态 | 含义 | 进入方式 |
|---|---|---|
| `pending` | 已入队，尚未开始上传 | `addAttachmentUploads` |
| `uploading` | 正在上传 | `uploadAttachment` 开始 |
| `success` | 上传成功，带 `uploadedFile` | `markUploadSuccess` |
| `error` | 上传失败，带 error 文案 | `markUploadError` |

`updateUpload` 对所有状态更新返回新 queue；未知 id 原样返回，防止异步回调在附件已删除后重新创建条目。

## 队列与顺序

- `attachmentUploads` 用 id 索引状态。
- `attachmentOrder` 单独维护用户看到的稳定顺序。
- 同一 id 只入队一次，不会重复新增。
- 删除附件同时移除 state 和 order 中的 id。
- 会话切换时同时清空 queue 和 order，避免旧会话附件出现在新会话。

`attachmentUploadsRef` 只用于 retry 等异步回调读取最新 File；渲染仍以 React state 为准。

## 占位符与附件绑定

粘贴或选择文件时，前端在 textarea 当前光标位置插入用户可见占位符：

```text
[Image #1]
[File #2]
[Asset #3]
```

规则：

- 图片按 MIME 或扩展名识别为 `image`，其余为 `file`；编号 `slot` 从 1 开始，同一条消息内唯一。
- 多文件按剪贴板/选择器顺序连续插入，上传状态仍由上面的四态队列维护。
- 附件项同时保存 `slot`、`kind`、`relativePath`；`relativePath` 只接受后端上传响应返回值，前端不拼接绝对路径或伪造路径。
- 删除正文中的占位符会移除对应附件；删除附件 chip 会同步移除正文中同编号占位符。
- 发送前 `validateAssetBindings` 校验：占位符唯一、附件存在、类型一致、上传成功、工作区相对路径合法。
- 任一校验失败时 fail closed，不发送半绑定请求；运行中也不允许把附件或占位符文本降级成 guidance 注入。

正文保留用户可见占位符，模型可见展开由后端完成，见
`docs/architecture/workspace-and-artifacts.md`。

## 上传与归一化

上传调用 `agentFileApi.uploadConversationFile(sessionId, file)`，POST 到 `/api/agent/file/upload`，form data 带 `sessionId`。

成功后 `normalizeUploadedFile` 统一：

- `previewUrl`：`previewUrl || url || downloadUrl`，再走 `normalizeFileUrlForBrowser`。
- `downloadUrl`：`downloadUrl || url`，再归一化。
- `type`：`file.type` 或按文件名扩展名 / mimeType 推断。
- `size`：`Number(file.size) || 0`。
- 保留 `resourceKey`、`mimeType`、`originFileName`、`relativePath`。

上传响应缺失 `relativePath` 时，附件不能进入可发送状态；前端不做路径兜底。

失败时优先用 Error.message，否则显示“上传失败，请稍后重试”。

## 关键不变量

- 状态更新不可变，未知 id 不产生幽灵附件。
- 顺序数组与状态表同步维护。
- 多文件可并行上传，结果按 id 合并。
- sessionId 变化时清空全部本地附件状态。
- retry 读取 ref 中的最新 File。
- 后端不同字段优先级统一在归一化层消化。

## 修改检查清单

- 是否新增状态或改变状态名？
- 是否让未知 id 重新创建附件？
- 是否改变 order 去重 / 删除逻辑？
- 是否漏掉 session 切换清理？
- 是否改变 URL 字段优先级？
- 是否同步 `uploadQueue.test.ts`？

## 相关文档

- `docs/reference/file-service-artifact-publishing-contract.md`
- `docs/architecture/frontend-architecture.md`
- `docs/reference/api-reference.md`

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`（Python verify：落位登记的 size/mtime_ns 与磁盘 stat 全等时信任登记哈希免全量回读，任一不等回落全量哈希；confirm 仍绑 fileId/record 落点，回报哈希须与登记哈希一致）。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **前端落地**：唯一封装在 `ui/src/services/homeTransfer.ts` 的 `uploadFile(file, purpose, opts?)`，复用现有 `request` 拦截器解包/鉴权，直传 `fetch` 不带 Authorization（票据即凭证），任一步失败抛后端 info/message。`agentFileApi.uploadConversationFile`（attachment，`relativePath=homePath`）、`skillAdminApi.parsePackage/upload` 与 `catalogApi.parseSkillPackage/uploadSkill` 均已切直连，前端再无旧 multipart 上传入口。`purpose=skill-parse` 直传即预览、不 confirm（无落点可核实，pending 由对账过期）；后端预览不回 `contentPreview/nameTaken`，`nameTaken` 由前端用现有技能/能力列表补判。Skill 安装无 replace 字段、同名覆盖安装，`skillAdminApi.upload` 的 `replace` 参数仅保留签名兼容。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL。**预览读票不过期**（王指令，2026-12-30）：`preview`/`file_preview` 票不写 `exp`、Python 验票跳过 `exp` 校验，历史已过期的预览链接同样放行；签名、kind、owner 与路径绑定照旧校验，无票/错票仍拒绝，无票无登录返回 401。上传票（一次性消费）与 `file_download` 票保持 900s 过期。`POST /api/agent/file/transfer/preview-url` 仍保留，给无票相对路径换带票 URL。安全口径：预览链接泄露即长期可读所绑文件（只读、只绑单个 owner+homePath 或 requestId+fileName），撤销只能轮换共享密钥（全部票据失效、需重启双端）或删/移文件。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
