---
title: BSK 设备授权与 Token 续期端点契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: trigger BSK authorize endpoint
source_zread:
supersedes:
superseded_by:
---

# BSK 设备授权与 Token 续期端点契约

## 适用范围

BSK 的 `/authorize` 端点负责设备配对与 token 续期。它不同于普通 Web 登录会话，也不同于内部 RPC 调用；扩展会严格校验响应形状。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthorizeController.java`
- 保护测试：
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskAuthSubProtocolInterceptorTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGatewayTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskSubProtocolHandshakeHandlerTest.java`
- 已知漂移：
  - `docs/reference/browser-pairing-and-internal-rpc-contract.md` 覆盖普通配对和内部 RPC，不展开该端点的字段级契约。

## 请求契约

`action` 只接受：

- `pair`：设备配对。
- `renew`：使用已有 token 续期。

`next_token` 长度必须在 32 到 256 个字符之间。越界 token 不能进入配对或续期流程。

Bearer token 缺失、body 非法、action 不支持使用不同拒绝路径；不能把所有失败都折叠成同一个业务错误，否则扩展无法判断是重新授权还是修正请求。

## 响应契约

成功响应必须返回：

- `device_id`：32 位 hex，重复配对同一设备时应保持稳定。
- `expires_at`：token 到期时间。
- `renew_after`：允许续期的时间点。

响应字段形状不能漂移。扩展会依据这些字段判断授权响应是否有效；缺字段或类型变化会直接失败。

## 关键不变量

- `pair` 与 `renew` 是仅有的合法 action。
- `next_token` 有明确长度边界。
- 认证失败、参数错误、action 不支持要区分处理。
- `device_id` 稳定，不能每次配对随机变化。
- 成功响应字段集合固定。

## 变更记录

- 2026-11-29：根据第 32 轮只读审计新增。
