---
title: cute-tool 有状态沙箱错误分类
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-02
verified_commit: 86e17304
scope: code_execution + shell session + desktop session sandbox routes
source_zread:
supersedes:
superseded_by:
---

# cute-tool 有状态沙箱错误分类

## 适用范围

本文补齐 `cute-tool` 有状态沙箱路由的结构化错误边界。
总体运行时边界见 `docs/reference/cute-tool-runtime-contracts.md`；
代码解释器权限与运行时守卫见 `docs/reference/code-interpreter-permission-and-runtime-guard-contract.md`。

## 错误响应结构

`sandbox_routes.py` 的 `_error_response` 统一返回：

```json
{
  "code": 400,
  "message": "...",
  "errorCode": "INVALID_CODE_EXECUTION_REQUEST",
  "requestId": "..."
}
```

`errorCode` 与 `requestId` 是可选字段：有明确业务错误码或请求 ID 时才写入。
排障时必须同时看 HTTP status、body.code、errorCode 和 requestId，不能只看 message。

## 路由错误矩阵

| 路由 | 场景 | HTTP status | errorCode |
|---|---|---:|---|
| `/code_execution` | 通用请求参数错误 | 400 | `INVALID_CODE_EXECUTION_REQUEST` |
| `/code_execution` | workspaceRoot 不在允许目录 | 403 | `WORKSPACE_ROOT_NOT_ALLOWED` |
| `/code_execution` | 已绑定沙箱 gone | 410 | `SANDBOX_BINDING_LOST` |
| `/code_execution` | 已绑定沙箱暂时不可连接 | 503 | `SANDBOX_BINDING_UNAVAILABLE` |
| `/code_execution` | 执行中沙箱被暂停 | 503（可重试，保留绑定） | `SANDBOX_BINDING_UNAVAILABLE` |
| `/code_execution` | 未归类异常 | 500 | `CODE_EXECUTION_FAILED` |
| `/v1/shell/sessions*` | 会话不存在 | 404 | `SHELL_SESSION_NOT_FOUND` |
| `/v1/shell/sessions*` | command_id 已不是当前逻辑命令 | 404 | `SHELL_COMMAND_NOT_FOUND` |
| `/v1/shell/sessions*` | owner/scope 不匹配 | 403 | `SHELL_SESSION_NOT_OWNED` |
| `/v1/shell/sessions*` | 已绑定沙箱 gone / 不可连接 | 410 / 503 | `SANDBOX_BINDING_LOST` / `SANDBOX_BINDING_UNAVAILABLE` |
| `/v1/shell/sessions*` | 活跃会话超限 | 429 | `SHELL_SESSION_LIMIT` |
| `/v1/shell/sessions*` | stdin 已关闭 | 409 | `SHELL_STDIN_CLOSED` |
| `/desktop_session/open` | 已绑定沙箱 gone / 不可连接 | 410 / 503 | `SANDBOX_BINDING_LOST` / `SANDBOX_BINDING_UNAVAILABLE` |
| `/desktop_session/open` | DesktopSessionError | 异常自带 | 无稳定 errorCode |
| `/desktop_session/close` | DesktopSessionError | 异常自带 | 无稳定 errorCode |
| 沙箱会话占用 | 同一会话已有命令执行 | 由调用链映射 | `SANDBOX_SESSION_BUSY` |

## 生命周期语义

- `/code_execution` 先设置 `RequestIdCtx.request_id`，再进入语法检查、沙箱执行和产物上传。
- `CodeExecutionRequestError` 是可预期的请求错误，默认 400；`WorkspaceRootNotAllowedError` 是 403 子类。
- `ValueError` 统一降级为 `INVALID_CODE_EXECUTION_REQUEST`，避免把参数错误报成工具故障。
- 未归类异常记录完整堆栈，但客户端只收到 `CODE_EXECUTION_FAILED` 和固定 message。
- 已绑定沙箱 gone 只有在 E2B `get_info` 明确 404 / `SandboxNotFoundException` 时才是 `410 SANDBOX_BINDING_LOST`，不是 500；系统必须保留绑定并停止自动重建。
- `SandboxNotRunningException` 不等于 gone：它可能只是 paused。必须先探测 `get_info`；暂停时清 stale handle 并按同一 ID 重连。
- 已绑定沙箱短时间内连不上、探测失败或执行中暂停都是 `503 SANDBOX_BINDING_UNAVAILABLE`，同样不能换新沙箱。
- readiness 第一次因暂停失败时，只允许同一 `sandbox_id` 重连并重试一次；第二次失败仍只能 410/503。
- shell 会话命令超时作为业务结果返回 `timed_out`；绑定丢失/不可用分别有稳定 errorCode；`syncing` 期间新命令排队，不返回 `SESSION_BUSY`。
- `UserSandboxManager` 的 `SessionBusyError` 表示同一会话并行命令被拒绝，不能重试成并发执行。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| errorCode 是稳定排障键 | message 和堆栈文案可变 |
| requestId 贯穿日志 | 跨 Java / Python / 沙箱链路要用它串联 |
| 参数错误与工具故障分开 | 400/403 不能报成 500 |
| 超时是业务结果 | shell 命令超时不伪装成通道 500 |
| session busy 是拒绝不是崩溃 | 客户端应等待或串行化 |
| 绑定丢失是拒绝不是自愈 | 410 后只能人工重置，不能自动创建替代沙箱 |
| 连接失败不改变绑定 | 503 只表示暂时不可用，原 sandbox_id 必须保留 |
| paused 不等于 lost | paused 必须原 ID 恢复；只有明确 404 才写 LOST |
| readiness 重试不换 ID | 重连和重试只能使用原 sandbox_id |
| `/tmp` 不是持久层 | 需要保留的文件写 `/home/user/workspace` |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/cute_tool/api/sandbox_routes.py`
  - `cute-tool/cute_tool/tool/direct_code_execution.py`
  - `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `docs/reference/cute-tool-runtime-contracts.md`
- 保护测试：
  - cute-tool 对应 Python 测试按工具族维护，具体见 `docs/reference/test-suite-map.md`
- 修改检查清单：
  - 是否新增或改变 errorCode？
  - 是否保持 requestId 透传？
  - 是否区分参数错误、权限错误、超时和内部故障？
  - 是否让 session busy 静默重试？

## 变更记录

- 2026-11-29：第 39 轮审计补充有状态沙箱路由与错误码。
- 2026-12-02：增加粘性绑定失败语义；沙箱 gone 返回 410，连接不可用返回 503，均禁止自动重建。
- 2026-12-02：补充 paused/404/网络错误分类、同 ID readiness 重试、timeout 续租顺序和 `/tmp` 文件契约。
- 2026-12-02：`/bash` 未归类异常补稳定 `BASH_SANDBOX_FAILED` 与 `requestId`，服务端继续保留完整堆栈。
