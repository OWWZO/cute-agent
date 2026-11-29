---
title: cute-tool 有状态沙箱错误分类
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: code_execution + bash + desktop session sandbox routes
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
| `/code_execution` | 未归类异常 | 500 | `CODE_EXECUTION_FAILED` |
| `/bash` | 沙箱执行超时 | 504 | `SANDBOX_EXEC_TIMEOUT` |
| `/bash` | 未归类异常 | 500 | 无稳定 errorCode |
| `/desktop_session/open` | DesktopSessionError | 异常自带 | 无稳定 errorCode |
| `/desktop_session/close` | DesktopSessionError | 异常自带 | 无稳定 errorCode |
| 沙箱会话占用 | 同一会话已有命令执行 | 由调用链映射 | `SANDBOX_SESSION_BUSY` |

## 生命周期语义

- `/code_execution` 先设置 `RequestIdCtx.request_id`，再进入语法检查、沙箱执行和产物上传。
- `CodeExecutionRequestError` 是可预期的请求错误，默认 400；`WorkspaceRootNotAllowedError` 是 403 子类。
- `ValueError` 统一降级为 `INVALID_CODE_EXECUTION_REQUEST`，避免把参数错误报成工具故障。
- 未归类异常记录完整堆栈，但客户端只收到 `CODE_EXECUTION_FAILED` 和固定 message。
- `/bash` 超时单独报 504；普通失败报 500，当前没有稳定业务 errorCode。
- `UserSandboxManager` 的 `SessionBusyError` 表示同一会话并行命令被拒绝，不能重试成并发执行。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| errorCode 是稳定排障键 | message 和堆栈文案可变 |
| requestId 贯穿日志 | 跨 Java / Python / 沙箱链路要用它串联 |
| 参数错误与工具故障分开 | 400/403 不能报成 500 |
| 超时是独立错误类 | `/bash` 504 不等于执行失败 500 |
| session busy 是拒绝不是崩溃 | 客户端应等待或串行化 |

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
