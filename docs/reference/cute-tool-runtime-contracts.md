---
title: cute-tool 运行时契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-02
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

本文说明 Java Agent 调用的 Python 工具服务内部边界：sandbox 路由、bash、E2B 会话复用、workspace 双向镜像、WebFetch 限制和统一错误中间件。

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
  - `cute-tool/cute_tool/tool/bash_sandbox.py`
  - `cute-tool/cute_tool/tool/e2b_session_sync.py`
  - `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `cute-tool/cute_tool/tool/web_fetcher.py`
  - `cute-tool/cute_tool/tool/document_fetch/`
  - `cute-tool/cute_tool/util/middleware_util.py`
- 保护测试：
  - `docs/dev-ops/observability.md` 登记的运行入口
  - `cute-tool` 目录下对应 Python 测试（按工具族维护，不逐文件列入）

## 字段 / 契约来源

- `/code_execution`、`/bash`、desktop session 路由来自 `sandbox_routes.py`。
- `/code_execution`、`/bash`、desktop session 的 HTTP status、`errorCode` 与 `requestId` 边界见 `docs/reference/cute-tool-sandbox-error-taxonomy.md`。
- bash 超时与本地 skill symlink 规则来自 `bash_sandbox.py`。
- `WorkspaceSyncError`、`SessionWorkspaceMirror`、reconcile、远端变更回写来自 `e2b_session_sync.py`。
- 沙箱按 owner 复用、session context gate、reaper 来自 `user_sandbox_manager.py`。
- WebFetch 默认 2MB、5 次重定向、HTML/Markdown/plain text 限制来自 `web_fetcher.py`；分块响应会循环读到 EOF 后再校验 2MB 上限，不能只读一次 `content.read()`。
- WebFetch API 路径按 URL 后缀/路径段/查询参数选择文档链：PDF 为 Exa Contents → Tavily Extract → Diffbot Extract → Firecrawl Scrape → Jina Reader（有/无 Key）；Office/CSV 为 Firecrawl Scrape → Jina Reader（有/无 Key）。带 `url_validator` 的 DeepSearch 路径不走第三方 Reader。
- HTML 页面下载成功但正文提取为空时，API WebFetch 继续走 Firecrawl Scrape → Jina Reader（有/无 Key）；403/Cloudflare 挑战不在该回退链内。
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
- 回传写本地统一走 `_write_local_atomic`（临时文件 + `os.replace`）；Windows 上
  目标文件被读取时按 `50/150/400/1000ms` 退避重试，而不是一次失败就放弃。
- 恢复下载、远端删除回写的瞬时 I/O 失败记为 `warnings` + `pending_retry`，
  `workspace_sync.status=partial`，不进入 `conflicts`，也不改变命令退出码。
  真正双向冲突（`WORKSPACE_WRITE_CONFLICT`、`WORKSPACE_DELETE_CONFLICT`、
  `WORKSPACE_PATH_REJECTED`）仍是失败终态。
- manifest 的读取-合并-保存由 `merge_manifest` 在 `mirror_lock` 内完成：
  进程内线程锁 + `.cute/e2b-sync.lock` 文件锁；新增/更新按 key 合并，删除用
  CAS（锁内当前值必须仍等于锁外读到的旧值）。
- WebFetch 默认最多 2MB、最多 5 次重定向。
- chunked 响应的 `responseBytes` 必须是完整解码正文，不能是首个 `StreamReader.read()` 片段。
- HTML Reader 回退全部失败时，`CONTENT_EXTRACTION_FAILED.details` 带 `readerProvidersTried` 和 `readerFallbackAttempts`；成功时 metadata 带 `readerFallback` 和 `readerProvider`。
- WebFetch 只在 API 路径按 URL 提示路由 PDF/Office；无提示的二进制文档继续返回 415。
- 统一错误中间件负责把内部异常转成稳定错误结构。
- cute-tool 是能力提供方，不是主 Agent 账本真相源。

## 修改检查清单

- 是否改变 sandbox 路由或错误码？
- 是否扩大 WebFetch 体积或重定向上限？
- 是否改变 PDF/Office URL 路由或 provider 错误码？
- 是否影响 owner 隔离？
- 是否影响 workspace 双向同步幂等？
- 是否同步配置字典中的环境变量？
