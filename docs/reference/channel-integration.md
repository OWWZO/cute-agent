---
title: 渠道与 QQ Bot 集成
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: channel binding + qqbot + inbound/outbound
source_zread:
supersedes:
superseded_by:
---

# 渠道与 QQ Bot 集成

## 它解决什么问题

本文说明外部渠道消息如何绑定用户、进入 Agent、限制回复窗口并推送回渠道。当前主要渠道实现是 QQ Bot。

## 适用范围

- 渠道绑定与 owner 校验。
- QQ Bot 扫码绑定、token、WebSocket、Rest 推送。
- 渠道绑定页二维码轮询状态机。
- 入站事件、消息去重、文本分片和回复窗口。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/model/ChannelInboundEvent.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/qqbot/QqBotAdapter.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/channel/ChannelBindingController.java`
  - `Cute-agent-app/src/main/java/org/wwz/ai/config/channel/ChannelAutoConfiguration.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/inbound/ChannelInboundDispatchService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/binding/ChannelOwnerQueryService.java`
  - `ui/src/pages/ChannelAdmin/useChannelBindings.ts`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/QqBotQrGatewaySecurityTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ReplyWindowTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/ChannelBindingOwnershipAdapterTest.java`

## 字段 / 契约来源

入站事件来自 `ChannelInboundEvent`，渠道身份和绑定来自 `AiAgentChannelIdentityPO` / `AiAgentChannelBindingPO`，QQ Bot 常量在 `QqBotConstants`，包括 API base、gateway path、intents、消息长度、去重窗口、token refresh skew。

## 默认值与不变量

- 渠道绑定只能由 owner 操作。
- QQ Bot token 需要提前刷新，刷新偏移由 `TOKEN_REFRESH_SKEW_SECONDS` 控制。
- 消息有去重窗口和最大去重集合。
- 被动回复受回复窗口约束，过期不能继续回复。
- 长文本需要按渠道上限分片。
- encrypted secret 只能通过绑定密钥解密，不能写回日志。

## 装配开关与会话查询边界

整个渠道模块由 `cute.channel.enabled=true` 控制。关闭时 `ChannelAutoConfiguration`
不会注册渠道 Bean，也不会扫描渠道 Mapper；这不是只关 QQ Bot 连接，而是整块装配边界。

`GET /{bindingId}/sessions` 由 `ChannelOwnerQueryService` 返回 owner 可见的会话元信息，
不包含对方 openid 或昵称。owner 能看到对话内容这一事实，不等于可以导出渠道身份资料。

## 二维码绑定轮询

`ChannelBindingController` 提供 `POST /qr`、`GET /qr/{taskId}`、`POST /{bindingId}/retry`、
`GET /{bindingId}/sessions` 等入口。前端 `useChannelBindings` 用固定状态机消费这些接口：

- `QrPhase` 依次可能为 `idle`、`loading`、`waiting`、`done`、`expired`。
- 客户端轮询上限是 610 秒，比后端 600 秒任务 TTL 多 10 秒余量；轮询间隔为 2 秒。
- `COMPLETED` 停止轮询并刷新绑定列表；`EXPIRED`、客户端超时、请求异常或弹层关闭也必须停止轮询。
- 组件卸载时清理 timer，避免对已卸载组件 setState。
- `retry` 与 `unbind` 都基于当前 bindingId 调用后端；没有 bindingId 时不发请求。

这条状态机属于渠道绑定正确性的一部分：漏停轮询会持续打后端，误把超时当成功会显示错误绑定状态。

## 主链路

1. 用户通过二维码或绑定流程创建 channel binding。
2. `QqBotConnectionManager` 启动或恢复连接。
3. `QqBotWsClient` 接收入站消息，形成 `ChannelInboundEvent`。
4. 事件路由到 Agent session，执行结果通过 `QqBotRestClient` 推送。
5. 连接异常、owner 变化或服务停止时解除或重建连接。

## 修改检查清单

- 是否影响 owner 校验？
- 是否改变去重窗口或回复窗口？
- 是否影响二维码绑定安全？
- 是否把 secret 写入日志？
- 是否同步更新渠道策略测试？
