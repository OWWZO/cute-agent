---
title: QQ Bot 渠道身份与连接安全契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: qqbot channel identity connection and message policy
source_zread:
supersedes:
superseded_by:
---

# QQ Bot 渠道身份与连接安全契约

## 适用范围

本文覆盖 QQ Bot 的本地身份派生、appId 文件锁、扫码密钥、token 缓存、消息过滤和 Markdown 降级。集成总览见 `docs/reference/channel-integration.md`。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/ChannelAppIdLock.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/QqBotConnectionManager.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/qqbot/QqBotCrypto.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/qqbot/QqBotOnboardClient.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/qqbot/QqBotTokenService.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/ChannelUserId.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/ChannelSessionKey.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/ChannelFrameFilter.java`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/policy/MarkdownToPlainText.java`
- 保护测试：
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/channel/ChannelAppIdLockTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/channel/QqBotConnectionManagerStopLockTest.java`
  - `Cute-agent-infrastructure/src/test/java/org/wwz/ai/infrastructure/channel/qqbot/QqBotCryptoTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelUserIdTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/ChannelSessionKeyTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/channel/policy/MarkdownToPlainTextTest.java`
- 已知漂移：
  - `docs/reference/channel-terminal-push-contract.md` 只覆盖终答直推。

## 身份派生

内部 userId 格式：`ch_{bindingId}_{sha256(openid) 前 16 位}`。同一 QQ 用户在不同 bot 下 bindingId 不同，因此身份天然隔离；匿名展示只取 hash 前 4 位，不暴露 openid 或完整 userId。

session key 把会话形态、目标和发送者映射成稳定 sessionId，前缀 `qq_`。长度必须与 `ai_agent_dialogue_session.session_id` 列宽一致，防止 DB 截断导致会话碰撞。

## 连接与文件锁

- 同一 appId 使用文件锁防双进程同时连接和双投消息。
- 同一 binding 的 start / stop 用 monitor 串行，避免锁归还与建连交错。
- 锁必须在所有退出路径归还，否则该 appId 只能重启进程才能重连。

## 扫码与 token

- 扫码绑定使用本地生成的 32 字节 AES key，base64 传给 `create_bind_task`。
- `bot_encrypt_secret` 用 AES-256-GCM 解密，密文布局是 `IV(12B) ‖ ciphertext ‖ AuthTag(16B)`。
- token 按 appId 缓存，有效期约 2 小时，提前 60 秒刷新；401 时 invalidate 后重试一次。
- 64 个分段锁避免字符串常量池随 appId 无限增长。

## 消息投递

- 只投递 `result` 终答帧；中间工具、心跳、stream_settle、follow 帧全部丢弃。
- Markdown 降级为 QQ 纯文本，代码块原样保留，因为代码里的 `#`、`*` 是内容不是标记。

## 关键不变量

- 身份确定可重算，但不能暴露 openid。
- appId 锁不能被跨进程绕过。
- 扫码密钥是 256 位随机值。
- token 不能临界过期。
- 渠道只发终答，不发中间噪声。

owner 查询会话列表时只返回会话元信息；openid 与昵称不通过该接口暴露。

## 变更记录

- 2026-11-29：根据第 37 轮只读审计新增。
