---
title: 浏览器中继命令白名单与超时策略契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: browser relay application + infrastructure adapter
source_zread:
supersedes:
superseded_by:
---

# 浏览器中继命令白名单与超时策略契约

## 适用范围

`BrowserRelayCommandPolicy` 同时被应用层 `BrowserRelayApplicationService` 和 socket adapter 使用，定义浏览器命令的合法性检查与有效超时。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/browser/policy/BrowserRelayCommandPolicy.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/browser/BrowserRelayApplicationService.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/browser/BrowserRelayCommandPolicyTest.java`
- 已知漂移：
  - `docs/architecture/browser-relay.md` 写协议和 ownership，不展开 action 白名单与超时策略。

## 命令合法性

命令必须满足：

- command 非空，且 `action` 非空。
- `userId` 非空。
- lease release 动作绕过白名单检查，但仍属于已知动作语义。

允许 action：

- `exec`、`navigate`、`tabs`、`cookies`
- `screenshot`、`close-window`
- `set-file-input`、`insert-text`、`bind`
- `network-capture-start`、`network-capture-read`
- `wait-download`、`cdp`、`frames`

不在集合内的 action 返回 unsupported；缺少 userId 或 action 返回 invalid。

## 超时策略

| 场景 | 上限 |
|---|---|
| `screenshot` | 30 秒 |
| `wait-download` | 最大 180 秒 |
| 其他 action | 默认 60 秒 |

补充规则：

- request timeout 为空时，从 `parameters.timeoutMs` 推导；`wait-download` 只接受正数并换算为秒。
- 最终 timeout 先取请求值与 action 上限的较小值。
- `deadlineAt` 大于当前时间时，再取 `deadlineAt - nowMillis` 的较小值。
- 最终 timeout 至少 1 毫秒，不能为 0 或负数。
- command 或 action 为空时原样返回，让 `rejection()` 负责拒绝。

## 关键不变量

- 应用层与 socket adapter 必须使用同一份策略，不能各算一套。
- lease release 不受 action 白名单约束。
- `wait-download` 的 `timeoutMs` 只影响自身，不能抬高其他 action 上限。
- `deadlineAt` 是硬约束，不能超过调用方剩余时间。

## 变更记录

- 2026-11-29：根据第 31 轮只读审计新增。
