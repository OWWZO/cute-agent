---
title: 渠道终答直推与产物附件推送契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: channel outbound terminal push + artifact attachment formatting
source_zread:
supersedes:
superseded_by:
---

# 渠道终答直推与产物附件推送契约

## 它解决什么问题

现有渠道文档覆盖绑定、入站、文本分片和回复窗口，但没有写清“主 Agent 终答产生的那一刻，如何主动把结果推回 IM”。这条路径不走投影订阅，也不依赖渠道水位；它直接读取会话绑定、选择适配器、拼装产物附件，并把异步失败与 Agent 主流程隔离。

## 适用范围

- 顶层 Agent 的 `result` 事件与执行失败收口。
- `autobots.agent.channel.terminal-push` 开关。
- QQ Bot 等渠道的被动回复 / 主动消息降级。
- `ai_agent_artifact` 中可见输出产物的附件段落。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/outbound/ChannelTerminalPushService.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/outbound/ChannelArtifactResolver.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/ChannelUrlPolicy.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/ChannelAttachmentFormatter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/cute/config/CuteConfig.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/channel/ChannelTerminalPushReplyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelUrlPolicyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelAttachmentFormatterTest.java`

## 触发点

- 成功：顶层 `AgentSessionPrinter` 发送 `result` 时调用 `pushSuccess`；`nestedSubAgent` 不触发，避免把子 Agent 终答推给用户。
- 失败：`AgentExecuteStrategy` 在真正执行失败时调用 `pushFailure`；用户主动停止走 `USER_STOP` 分支并提前返回，不推“任务失败”。
- 空终答：`pushSuccess` 遇到空白文本直接返回，避免只发一条没有正文、只有附件的消息。
- 总开关：`CuteConfig.channelTerminalPush` 来自 `autobots.agent.channel.terminal-push`，缺省 `true`；关闭后等于“IM 不推送，仅 Web 可用”。

## 幂等与异步

- 成功和失败共用同一个幂等键：`sessionId + ":" + requestId`。
- 进程内 `LinkedHashMap` 最多保留 `2048` 个键，超过后淘汰最早条目；命中过的 run 不再推送。
- 实际 `adapter.pushText` 在固定 `2` 线程的虚拟线程池执行，线程名前缀为 `channel-terminal-push`。
- 推送异常、失败结果、适配器离线、目标缺失都只记日志，不改变 Agent 的终态或收口流程。

## 目标选择与被动回复

推送从 `IExecutionLedgerReadRepository.querySessionEntity(sessionId)` 读取会话绑定：

- 没有 session、没有 `bindingId`、渠道类型不可解析、目标 ID 为空：跳过推送。
- 通过 `ChannelConnectionPort.findAdapter(bindingId)` 找适配器；适配器不存在时跳过。
- 有 `channelLastMsgId` 和 `channelLastReceivedAt` 时，构造带这两个字段的 `ChannelTarget`，走被动回复。
- 缺 `msgId` 或 `receivedAt` 时清空两者，降级为主动消息，并写 warn 日志说明原因：`no bound inbound msgId` 或 `no bound inbound receivedAt`。

测试 `ChannelTerminalPushReplyTest` 锁定三种行为：有绑定信息时使用被动回复、缺 `msgId` 时降级并告警、缺 `receivedAt` 时降级并告警。

## 产物附件拼装

`ChannelArtifactResolver` 不解析终答正文，而是从结构化账本取附件：

1. 用 `queryRunByRequestId(requestId)` 找 run。
2. 用 `queryArtifactsByRunId(runId)` 找产物。
3. 只保留 `artifactRole = output` 且 `visibility = visible` 的产物。
4. `ChannelUrlPolicy.toClickableUrl(previewUrl, requestId, fileName)` 生成可点击地址：
   - 配了公开基础地址且有 `requestId` 时，按预览路径、编码后的 requestId 和文件名重建链接。
   - 否则透传原始公网地址；相对路径、非 http/https、私网或本机地址返回空串。
5. `ChannelAttachmentFormatter` 以 `📎 附件` 开头拼段落；无链接时标注“当前环境文件链接不可用”，仍保留文件名。

附件解析失败只返回空列表，正文仍然投递；URL 私有地址判定复用 `OutboundUrlGuard`，避免渠道链接策略和出站安全策略各自漂移。

## 关键不变量

- 终答直推不订阅投影，不依赖渠道水位。
- 子 Agent 终答不推给外部渠道。
- 同一 run 的成功与失败只推一次。
- IM 推送失败不能影响 Agent 收口。
- 本地或私网链接不能作为可点击地址发给外部用户。
- 附件缺失不能阻塞正文。

## 修改检查清单

- 是否改变触发点或 `nestedSubAgent` 过滤？
- 是否改变幂等键、缓存容量或线程池？
- 是否改变被动回复降级条件？
- 是否改变产物筛选角色或可见性？
- 是否同步 `ChannelTerminalPushReplyTest`、`ChannelUrlPolicyTest` 与 `ChannelAttachmentFormatterTest`？

## 相关文档

- `docs/reference/channel-integration.md`
- `docs/reference/artifact-card-contract.md`
- `docs/reference/file-service-artifact-publishing-contract.md`
