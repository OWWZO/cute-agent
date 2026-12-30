---
title: Agent 级工具重载状态隔离契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: workspace_read + OpenUI catalog + skill_view cross-turn sidecars
source_zread:
supersedes:
superseded_by:
---

# Agent 级工具重载状态隔离契约

## 它解决什么问题

说明三类跨轮工具状态怎样按 Agent / session 落到 sidecar 文件，怎样在轮首恢复、轮末保存、压缩后清理，并保证父子 Agent 不共享状态。

## 适用范围

- `SessionStatePort`（session_state）
- `WorkspaceReadStateStore` / read-state sidecar
- `CuteUiCatalogLoadStateStore` / cuteui catalog load-state sidecar
- `SkillViewLoadStateStore` / skill-view load-state sidecar
- 轮首 hydrate 与轮末 persist。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/SessionStatePort.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/workspace/WorkspaceReadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/cuteui/CuteUiCatalogLoadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/state/SkillViewLoadStateStore.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/PrepareAgentContextAssembly.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/support/ReactTurnCloseSupport.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentStateIsolationTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/spring/ai/WorkspaceReadStateCrossTurnTest.java`

## 字段 / 契约来源

状态目录是 `{workspaceRoot}/.cute/agent-state/{safeSessionId}/`。sessionId 经 `WorkspacePaths.sanitizePathSegment` 归一化，`.` / `..` 会被替换，避免路径逃逸。

read-state sidecar 只保存文件绝对路径、mtime、读取范围、lineCount 和 contentHash，不保存文件正文。skill-view load-state sidecar 只保存 skill 名或 `skill名#路径` 到内容 hash 的映射。OpenUI catalog load-state sidecar 只保存 catalog version 与 loadedAt。

轮首 `PrepareAgentContextAssembly` 依次 hydrate read-state、OpenUI catalog、skill view；轮末 `ReactTurnCloseSupport` 依次 persist。运行中压缩成功后只清当前 Agent 的状态；pre-run 压缩没有 AgentContext 时，按 `(workspaceRoot, sessionId)` 删除 sidecar。

## 默认值与不变量

- 父 Agent 与子 Agent 不共享 sidecar；身份是 sessionId。
- workspaceRoot 或 sessionId 为空时只保留内存状态，不落盘。
- 空快照必须删除旧 JSON，避免下一轮 hydrate 读回已 clear 的状态。
- hydrate / persist / clear 失败只记 warning 并降级，不阻断主链路。
- sidecar 不进入 MySQL、Execution Ledger 或 artifact registry。
- 压缩后必须清理，避免正文已离开上下文但仍被“已读/已加载”围栏挡住。

## 修改检查清单

- 是否改变状态目录或 sessionId 归一化？
- 是否让父/子 Agent 共享状态文件？
- 是否把文件正文或 skill 正文写进 sidecar？
- 是否遗漏空快照删除？
- 是否改变 hydrate / persist / clear 时机？
- 是否同步隔离测试？

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL。**预览读票不过期**（王指令，2026-12-30）：`preview`/`file_preview` 票不写 `exp`、Python 验票跳过 `exp` 校验，历史已过期的预览链接同样放行；签名、kind、owner 与路径绑定照旧校验，无票/错票仍拒绝，无票无登录返回 401。上传票（一次性消费）与 `file_download` 票保持 900s 过期。`POST /api/agent/file/transfer/preview-url` 仍保留，给无票相对路径换带票 URL。安全口径：预览链接泄露即长期可读所绑文件（只读、只绑单个 owner+homePath 或 requestId+fileName），撤销只能轮换共享密钥（全部票据失效、需重启双端）或删/移文件。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
