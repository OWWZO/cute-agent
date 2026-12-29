---
title: cute-tool 运行时契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-29
verified_commit: 86e17304
scope: fastapi sandbox + e2b sessions + workspace mirror + web fetch limits
source_zread:
supersedes:
superseded_by:
---

# cute-tool 运行时契约

## Code Interpreter 最终答案判定

`cute-tool/cute_tool/tool/final_answer_check.py` 用 LLM 判断当前执行步骤是否已经完成任务，避免 CIAgent 过早或过晚收口。它去掉 system 消息、追加当前 ActionStep、拼接 `final_answer` 模板，并用 `json_repair` 解析模型输出；只有 `is_final=true` 才返回 execution logs。

`cute-tool/cute_tool/tool/ci_agent.py` 在 CodeAgent 循环里接入该判定，同时负责高风险 import / eval / exec 扫描、运行时 I/O 守卫和流式步骤输出。修改终答模板或判定字段时，必须同时检查 CIAgent 的收口路径。

## 它解决什么问题

本文说明 Java Agent 调用的 Python 工具服务内部边界：sandbox 路由、shell session、E2B 会话复用、workspace 双向镜像、WebFetch 限制和统一错误中间件。

## 适用范围

- `cute-tool` FastAPI 服务。
- 本地 sandbox 与 E2B 用户沙箱。
- workspace 与远端沙箱文件同步。
- WebFetch 体积、重定向和格式限制。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/api/sandbox_routes.py`
  - `cute-tool/cute_tool/tool/shell_session.py`
  - `cute-tool/cute_tool/tool/shell_session_ledger.py`
  - `cute-tool/cute_tool/tool/shell_process_cleanup.py`
  - `cute-tool/cute_tool/api/shell_routes.py`
  - `cute-tool/cute_tool/tool/e2b_session_sync.py`
  - `cute-tool/cute_tool/tool/e2b_home_sync.py`
  - `cute-tool/cute_tool/tool/e2b_home_watcher.py`
  - `cute-tool/cute_tool/tool/e2b_skill_sync.py`
  - `cute-tool/cute_tool/home/store.py`
  - `cute-tool/cute_tool/home/sync_scope.py`
  - `cute-tool/cute_tool/tool/e2b_file_upload.py`
  - `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `cute-tool/cute_tool/tool/web_fetcher.py`
  - `cute-tool/cute_tool/tool/document_fetch/`
  - `cute-tool/cute_tool/util/middleware_util.py`
- 保护测试：
  - `docs/dev-ops/observability.md` 登记的运行入口
  - `cute-tool` 目录下对应 Python 测试（按工具族维护，不逐文件列入）

## 字段 / 契约来源

- `/code_execution`、desktop session 路由来自 `sandbox_routes.py`；shell 会话控制面来自 `shell_routes.py`。
- `/code_execution`、shell session、desktop session 的 HTTP status、`errorCode` 与 `requestId` 边界见 `docs/reference/cute-tool-sandbox-error-taxonomy.md`。
- shell 会话状态机、pipe/PTY 后端、观察窗口、跨进程恢复与命令级同步来自 `shell_session.py`；会话薄元数据账本来自 `shell_session_ledger.py`；进程树核对与保守清理来自 `shell_process_cleanup.py`；skill 推送/回写辅助函数仍复用 `bash_sandbox.py`。
- `WorkspaceSyncError` 与同步共享原语（snapshot/fingerprint/远端读写）来自 `e2b_session_sync.py`；旧 `SessionWorkspaceMirror` 与 visitor/无 Home 身份回退已于阶段 6 删除，无 Home 身份的 E2B 执行入口直接拒绝（`require_home_identity`）。
- 共享 Home 增量同步（阶段 4）来自 `e2b_home_sync.py` / `e2b_home_watcher.py`：登录用户 workspace_root 为 `home-data/<userId>/home[/...]` 时，bash / code_execution / shell 三处执行前 `ensure_watcher` + `HomeMirror.push`、执行后 `pull`、settle push+pull；远端根固定 `<E2B_WORKDIR>/home`、cwd 默认 `home/workspace`（shell cwd 按 Home 逻辑路径解析并限定 Home 内）；路径 owner 与 owner_key 双路校验，不一致报错不猜。同步范围为全 Home 黑名单（依赖/编译产物/密钥/`.cute/tmp|trash|worktrees` 不同步，`.cute/artifacts` 同步），命令引用的 `.cute/tmp/<sessionId>/...` 经 `extra_paths` 按需带入，单文件超 100MB 跳过并明说。
- Home push 按 `home_change` 水位线增量、pull 按沙箱 watcher journal 增量（push/pull 前 flush journal 消去抖竞态）；overflow/journal 缺失转 stat-first 对账兜底（本地剪枝扫描 vs `home_file`、远端 snapshot、候选 hash 确认），收敛清 overflow；`home_change` 裁剪须所有副本水位线越过且过保留期（`CUTE_HOME_CHANGE_RETENTION_DAYS`，默认 30 天）。同 owner 并发删除同步只最后一家 settle 真删（owner 级 inflight）。
- 性能实测（2026-12-29，本地模拟沙箱 `cute-tool/scripts/home_sync_perf.py --files 50000`，含黑名单目录）：基线 push 22.6s 传 50010 个；改 3 个增量 push 0.72s 只传 3 个、远端改 3 个增量 pull 0.60s 只下 3 个；对照旧链路一轮 `snapshot_local_files` 全扫 7.8s + `snapshot_remote_files` 全扫 11.7s（旧镜像一次执行要多轮此类全扫）。未真连 E2B，真机数字待阶段 4 点验。
- 沙箱按 owner 复用、session context gate、reaper 来自 `user_sandbox_manager.py`。
- WebFetch 默认 2MB、5 次重定向、HTML/Markdown/plain text 限制来自 `web_fetcher.py`；分块响应会循环读到 EOF 后再校验 2MB 上限，不能只读一次 `content.read()`。
- 普通 WebFetch 与 DeepSearch 的 URL 抓取统一走 `WebFetcher.fetch()`。搜索侧抓取后端按搜索 auto 优先级排序：Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP；Jina Reader（有/无 Key）固定在最后兜底。按 URL 后缀/路径段/查询参数选择文档链：PDF 使用完整链；Office 使用 Exa Contents → Firecrawl Scrape → Exa MCP → Jina Reader；CSV/TSV 使用 Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader。DeepSearch 带 `url_validator` 时，初始 URL 在交给第三方 provider 前先做公网地址校验，直连下载继续逐跳校验重定向。
- DeepSearch 搜索结果先复用 provider 返回的正文；`content_truncated=true`、正文为空或低于 `DEEPSEARCH_PROVIDER_CONTENT_MIN_CHARS`（默认 `1200`）时，所有对应 URL 都经 `UrlFetchCache → WebFetcher.fetch()` 补抓，不设置 top-N 上限；不再使用 `SearchBase.parser`。
- DeepSearch 把 `Doc` 交给章节摘要前会按模型上下文预算调用 `truncate_files()` 截断正文。重建 `Doc` 时只能传 `Doc` 自身字段，`publishedDate / author / faviconUrl` 必须从 `to_dict()` 的顶层投影回填到 `data`，不能把顶层投影字段当作 `Doc` 构造参数，否则会出现 `Doc.__init__() got an unexpected keyword argument 'publishedDate'`。
- HTML 直连优先；下载阶段失败（403/404/401/402/5xx、超时、连接失败等，`image`/`xml_rss` 的 415 除外）或正文提取为空时，继续走 Exa Contents → Tavily Extract → Firecrawl Scrape → AnySearch Extract → Diffbot Article → Tavily keyless → Exa MCP → Parallel MCP → Jina Reader（有/无 Key）。全部失败时下载类错误保留原始错误码和 `upstreamStatus`，正文提取继续返回 `422 CONTENT_EXTRACTION_FAILED`。
- `application/json`、`text/json` 和 `application/*+json` 按文本读取；415 只用于非 HTML/Markdown/纯文本/JSON 的内容类型。
- `CONTENT_TYPE_UNSUPPORTED` 会返回 `contentType/detectedType/finalUrl`；`detectedType` 额外区分 `image`（图片）与 `xml_rss`（Atom/RSS/XML），Java 侧按类型提示改用图片工具或脚本解析。文档 provider 失败返回 `DOCUMENT_PROVIDER_FAILED` 或 `DOCUMENT_PROVIDER_NOT_CONFIGURED`。
- 统一异常、请求路由和耗时中间件来自 `middleware_util.py`。

## 默认值与不变量

- 用户沙箱按 owner 复用，不能跨 owner 泄漏 session context。
- 用户沙箱绑定是粘性的；已绑定 sandbox gone 时只报 `SANDBOX_BINDING_LOST`，不得自动创建替代沙箱。
- paused 是 E2B 的正常状态，不等于 gone；疑似丢失必须先 `get_info`，只有明确 404 才标记 `LOST`。
- 连接/探测暂时失败和执行中暂停返回 `SANDBOX_BINDING_UNAVAILABLE`，保留原 `sandbox_id`。
- 每次 acquire 在 readiness 前续租 TTL，下限 300 秒，短命令不能缩短已有 floor。
- `/tmp` 是 tmpfs，不保证跨 pause/resume；持久中间文件写 `/home/user/workspace`。
- 本地模式下 skills 通过 symlink 进入 workspace，仍受 workspace root 约束。
- E2B workspace 镜像是双向的，但冲突和失败必须显式 reconcile。
- 回传写本地统一走 `download_remote_file_to_path`：`files.read(format="stream")` 逐块写入目标目录临时文件，同时统计大小和 SHA-256，校验 `expected_size` / `expected_hash` 后原子 `os.replace`；失败清理临时文件且不覆盖旧文件。Windows 上目标文件被读取时按 `50/150/400/1000ms` 退避重试，而不是一次失败就放弃。
- 大文件上传不再整文件 `read_bytes()`：超过 `E2B_FILE_UPLOAD_MAX_BYTES` 的文件单独成批，使用可重复迭代的 `FileChunkStream` 交给 E2B SDK 流式上传；小文件仍批量走 `write_files`。
- shell 的 `yield_time_ms` 是观察窗口而不是完成判据：有输出但仍在运行时会继续观察到窗口到期，只有进程/命令终态或窗口到期才返回；Java `ok` 只在终态成功时为 true。窗口内完成的前台会话不写 completion，只有转后台的会话结束才写 completion 并回调 Java。
- shell 会话重启后按账本尝试 `pty.connect` / `commands.connect` 恢复，校验 owner/scope/sandbox/generation；失败标记 `lost` 并返回 `SHELL_SESSION_LOST`。
- 孤儿进程清理以环境标记、owner、scope、cwd 和进程树关系共同确认；无法确认时只记录 `orphan_unconfirmed`，不自动 kill；确认后按最深后代优先执行 TERM → 等待 → 复查 → KILL。
- 恢复下载、远端删除回写的瞬时 I/O 失败记为 `warnings` + `pending_retry`，
  `workspace_sync.status=partial`，不进入 `conflicts`，也不改变命令退出码。
  真正双向冲突（`WORKSPACE_WRITE_CONFLICT`、`WORKSPACE_DELETE_CONFLICT`、
  `WORKSPACE_PATH_REJECTED`）仍是失败终态。
- manifest 的读取-合并-保存由 `merge_manifest` 在 `mirror_lock` 内完成：
  进程内线程锁 + `.cute/e2b-sync.lock` 文件锁；新增/更新按 key 合并，删除用
  CAS（锁内当前值必须仍等于锁外读到的旧值）。
- WebFetch 默认最多 2MB、最多 5 次重定向。
- chunked 响应的 `responseBytes` 必须是完整解码正文，不能是首个 `StreamReader.read()` 片段。
- Reader 回退全部失败时，下载类错误在 `details` 带 `readerProvidersTried` 和 `readerFallbackAttempts` 并保留原始错误；正文提取仍返回 `CONTENT_EXTRACTION_FAILED`。成功时 metadata 带 `readerFallback` 和 `readerProvider`，下载失败兜底成功还带 `originalError`。
- WebFetch 与 DeepSearch 都按 URL 提示路由 PDF/Office；无提示的二进制文档由直连返回 415，其中 `image` 与 `xml_rss` 立即终止，其他二进制尝试兜底链后仍失败时保留原 415。
- 搜索侧抓取链必须是搜索 auto 顺序的子序列；顺序变化时同步 `URL_FETCH_PROVIDER_ORDER`，避免搜索与 WebFetch 优先级漂移。
- 统一错误中间件负责把内部异常转成稳定错误结构。
- cute-tool 是能力提供方，不是主 Agent 账本真相源。

## 修改检查清单

- 是否改变 sandbox 路由或错误码？
- 是否扩大 WebFetch 体积或重定向上限？
- 是否改变 PDF/Office URL 路由或 provider 错误码？
- 是否影响 owner 隔离？
- 是否影响 workspace 双向同步幂等？
- 是否同步配置字典中的环境变量？
