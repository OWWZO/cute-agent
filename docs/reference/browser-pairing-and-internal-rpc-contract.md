---
title: 浏览器配对与内部 RPC 安全边界契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: browser pairing endpoints, BSK URL credential and internal RPC authorization
source_zread:
supersedes:
superseded_by:
---

# 浏览器配对与内部 RPC 安全边界契约

## 它解决什么问题

浏览器中继总览覆盖 WebSocket / BSK 分层，但没有写清配对接口返回什么、BSK 为什么用 `url#code`、短配对码和长 token 如何分工，以及 `/internal/browser/rpc` 怎样做双授权。本文补齐这些字段级安全边界。

## 适用范围

- 配对、领取、状态、断开四类浏览器接口。
- 普通 relay URL 与 BSK `url#code`。
- `/internal/browser/rpc` 的授权、解析和错误信封。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserPairingController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayRpcMapper.java`
- 保护测试：
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthSubProtocolInterceptorTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGatewayTest.java`

## 配对接口

配对端点是 `BrowserPairingController` 中的 pairing 接口（路径为 API 根下的 agent/browser/pairing）。它使用 `UserRequestContext.requireUserId()`，返回 `BrowserPairingView`：

- `token`：后端长 token。
- `code`：6 位短配对码，给人阅读和输入。
- `relayUrl`：普通扩展的 WebSocket relay 地址。
- `expiresAt`：过期时间。
- `bskPairingUrl`：BSK 开启时为 relay URL + `#` + 短码；未开启时为 null。

relay URL 根据 `X-Forwarded-Proto` / `X-Forwarded-Host` 或当前请求构造，`https` 对应 `wss`，否则 `ws`。

`POST /api/agent/browser/claim` 用短码换取配对视图；异常统一返回 `ILLEGAL_PARAMETER`。`GET /status` 与 `POST /disconnect` 都依赖当前用户身份，disconnect 撤销该用户连接。

前端输入框的浏览器 chip 默认自动连接：挂载时先查 `/status`，未连接就自动创建一次 pairing 并通过 `window.postMessage` 交给扩展。老 Cute 扩展与 bsk 扩展在 content script 注入完成时分别发送 `browser-extension-ready` / `bsk-extension-ready`；前端收到 ready 后会把当前 pairing 再补发一次，避免扩展晚于页面注入而错过首次配对消息。用户手动断开后，同一页面生命周期内不会自动重连；刷新页面恢复默认自动连接。

## 短码与长 token

两条浏览器扩展链路共用同一张配对表。扩展在 `/authorize` 阶段把 6 位短码换成自己生成的长 token，后续 WebSocket 连接使用长 token。BSK 的凭证写在 URL fragment 中，fragment 不进入 HTTP 请求 URL；实际凭证通过 WS 子协议头发送，避免落进普通请求日志。

## 内部 RPC 授权

`/internal/browser/rpc` 仅在 `cute.browser-relay.enabled=true`（缺省 true）时注册。授权顺序：

1. 配了 `internalRpcSecret` 时，请求头 `X-Adapter-Secret` 必须严格相等；否则返回 `unauthorized`。
2. 没有配置 secret 时，必须是 loopback：`127.0.0.1`、`::1`、`localhost`，或代码中列出的特殊回环地址；否则返回 `unauthorized`。

Controller 显式标注 Spring 使用的构造器，避免多构造器时回落到无参构造。

## RPC 信封

`BrowserRelayRpcMapper.read(raw)` 解析 JSON：

- `id` 作为 requestId。
- `userId`，缺失时回退 `visitorId`。
- `action`。
- 其余字段作为 parameters，移除 id / userId / visitorId / action / deadlineAt 后构造 `BrowserCommand`。
- deadlineAt 为数字时转成 long。

缺 userId 或 action、非法 JSON、非法命令都返回 `invalid_body` 错误信封。成功响应包含 `id`、`ok`、`error`、`errorCode`、`page`、`data`；无结果返回 `rpc_failed`。错误信封统一包含 `id`、`ok=false`、`errorCode`、`error`。

## 关键不变量

- 短码只用于配对，长期连接使用扩展自己的长 token。
- BSK 凭证放在 fragment / WS 子协议，不放在普通 HTTP 请求 URL。
- 内部 RPC 必须有 secret 或 loopback 双重路径之一。
- RPC 错误不能泄漏原始异常栈。

## 修改检查清单

- 是否改变配对字段、短码长度或过期语义？
- 是否改变 BSK URL 形式或凭证传输方式？
- 是否改变内部 RPC 授权条件？
- 是否改变 RPC 信封字段或错误码？
- 是否同步 BSK auth / handshake 测试？

## 相关文档

- `docs/architecture/browser-relay.md`
- `docs/reference/event-catalog.md`
- `docs/reference/channel-integration.md`
