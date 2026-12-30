---
title: CLI 产物捕获与物化契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: host_cli + browser + agent_browser artifact capture
source_zread:
supersedes:
superseded_by:
---

# CLI 产物捕获与物化契约

## 它解决什么问题

说明 host_cli、browser、agent_browser 产生文件时，Java 侧怎样规划 capture root、加锁、校验路径、登记 artifact、发文件事件，并向模型返回不泄露绝对路径的结果。

## 适用范围

- 已知下载命令的 capture root 注入与目录级 lease。
- 文件产物物化、上限、部分成功和失败原因。
- workspace diff 兜底与符号链接防护。
- 前端 `file` 事件和 artifact 绑定。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactCaptureCoordinator.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/CliArtifactMaterializer.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/cli/HostCliTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactCaptureCoordinatorTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/CliArtifactMaterializerTest.java`

## 字段 / 契约来源

`CliArtifactCaptureCoordinator.plan` 只把已知下载命令识别为 artifact command。普通 browser 原语创建 ordinary plan，不创建 lease。

下载命令如果没有显式 output，会注入 `.cute-artifacts/<tool>/<captureId>`；如果有 output，必须是 workspace 内相对路径。词法路径和真实路径都要落在 workspace 内，符号链接逃逸会被拒绝。

`CliArtifactCaptureCoordinator.acquire` 用规范化后的绝对 capture root 作为锁键，因此同一个逻辑目录下的两种相对写法会共享同一把锁。历史 workspace diff fallback 使用 workspace 级 lease。

`CliArtifactMaterializer` 是物化唯一入口。默认上限是 20 个文件、单文件 64MB、总量 256MB；快照遍历深度最多 4，diff 候选最多 200。成功项一定有 downloadUrl；失败项不进 registry。

## 默认值与不变量

- 只有下载命令进入 capture 流程，浏览器状态查询不能被串行化。
- capture root 必须在 workspace 内，且不能通过符号链接逃逸。
- 同一 capture root 并发调用互斥，不同 root 可并行。
- 单个文件失败不中断其它文件。
- 绝对路径、`..` 逃逸、符号链接、文件过大、总数超限都会产生结构化失败。
- artifact 绑定到当前 toolCallId，并通过一次 `file` 事件广播给前端。
- 事件和 LLM 结果都不能泄露宿主机绝对路径。

## 修改检查清单

- 是否改变下载命令识别规则？
- 是否改变 capture root 注入或 workspace 边界？
- 是否改变锁粒度导致误串行或竞态？
- 是否保持部分成功语义？
- 是否仍不泄露绝对路径？
- 是否同步前端 file 事件解析？

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL。**预览读票不过期**（王指令，2026-12-30）：`preview`/`file_preview` 票不写 `exp`、Python 验票跳过 `exp` 校验，历史已过期的预览链接同样放行；签名、kind、owner 与路径绑定照旧校验，无票/错票仍拒绝，无票无登录返回 401。上传票（一次性消费）与 `file_download` 票保持 900s 过期。`POST /api/agent/file/transfer/preview-url` 仍保留，给无票相对路径换带票 URL。安全口径：预览链接泄露即长期可读所绑文件（只读、只绑单个 owner+homePath 或 requestId+fileName），撤销只能轮换共享密钥（全部票据失效、需重启双端）或删/移文件。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
