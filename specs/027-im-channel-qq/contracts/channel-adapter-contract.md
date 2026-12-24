# Contract: ChannelAdapter

**位置**：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/`
**职责**：平台无关的出站契约。每个 IM 平台实现一份，`channel-case` 只依赖此接口。

## ChannelAdapter

```java
public interface ChannelAdapter {

    /** 平台标识，与 ai_agent_channel_identity.platform 一致。 */
    String platform();

    /** 推纯文本。实现方负责按平台上限切块与格式转换。 */
    ChannelPushResult pushText(ChannelTarget target, String text);
}
```

> **本期只有 `pushText`**。产物以「文件名 + 可点击链接」的文本形式随正文投递（策略 A），不实现原生文件/图片消息上传。未来若需要 `pushMedia`，作为新增方法而非本期预留空实现。

### 契约不变量

| # | 不变量 | 违反后果 |
|---|---|---|
| C1 | `pushText` MUST NOT 抛异常；所有失败以 `ChannelPushResult.success=false` 返回 | 出站异常会冒泡到 projection 观察者循环，虽然 `forwardIfLive` 有 catch，但会污染日志并可能中断后续观察者 |
| C2 | 实现 MUST NOT 阻塞超过 10 秒 | 出站由 projection 的 `send` 同步调用，长时间阻塞会拖慢 agent 主链路 |
| C3 | 超长文本 MUST 切块分条发送，MUST NOT 截断 | 内容丢失 |
| C4 | `target` 为 null 时 MUST 立即返回失败，不重试 | 无目标可发 |
| C5 | 实现 SHOULD 内部重试瞬时错误（网络/5xx），但 MUST NOT 重试 4xx | 4xx 重试无意义且可能触发风控 |

## ChannelTarget

```java
public record ChannelTarget(
    String platform,
    Long bindingId,          // 用哪个绑定的凭证发送
    ChannelChatType chatType,
    String targetId,
    String lastMsgId,
    Instant receivedAt
) {}
```

| 字段 | 说明 |
|---|---|
| `platform` | 与 `ChannelAdapter.platform()` 一致 |
| `bindingId` | 决定用哪套 `app_id` / `app_secret` 与哪条 WS 连接 |
| `chatType` | `C2C` / `GROUP` / `GUILD` / `DM`，决定 REST 端点 |
| `targetId` | C2C → `user_openid`；GROUP → `group_openid`；GUILD → `channel_id`；DM → `guild_id` |
| `lastMsgId` | 最近入站消息 ID。非空时用于被动回复（QQ 的 `msg_id` 字段）；为空表示主动消息 |
| `receivedAt` | 入站时刻，用于 `ReplyWindow` 判定 |

## ChannelChatType

```java
public enum ChannelChatType {
    C2C,    // 私聊
    GROUP,  // 群聊（QQ 需 @ 机器人）
    GUILD,  // 频道
    DM      // 频道私信
}
```

## ChannelInboundEvent

```java
public record ChannelInboundEvent(
    String platform,
    Long bindingId,              // 属于哪个绑定（多租户）
    ChannelChatType chatType,
    String targetId,
    String platformUserId,
    String text,
    String messageId,
    Instant receivedAt
) {}
```

> 本期不含 `media` 字段：文件入站 Out of Scope。
> `bindingId` 是多租户的关键——身份、会话、连接都按它隔离。

## ChannelAttachmentRef

```java
public record ChannelAttachmentRef(
    String fileName,
    String clickableUrl     // 空串 = 链接不可用（本地开发 / 私网地址），仅展示文件名
) {}
```

由 `channel-case` 的 `ChannelArtifactResolver` 构造，`channel-domain` 的 `ChannelAttachmentFormatter` 消费。

## ChannelPushResult

```java
public record ChannelPushResult(
    boolean success,
    String messageId,     // 平台返回的消息 ID，失败时可为 null
    String error,         // 失败原因，成功时为 null
    boolean retryable
) {
    public static ChannelPushResult ok(String messageId) { ... }
    public static ChannelPushResult fail(String error, boolean retryable) { ... }
}
```

## 实现清单（本期）

| 平台 | 类 | 状态 |
|---|---|---|
| qqbot | `QqBotAdapter` | 本期实现 |
| feishu | — | 未来 |
| telegram | — | 未来 |

## 新增平台的接入步骤

1. 在 `channel-api` 无改动（接口已足够）
2. 在 `channel-infrastructure/<platform>/` 实现 `ChannelAdapter`
3. 在 `channel-trigger/` 加生命周期类（连/断）
4. 在 `app` 的 `ChannelAutoConfiguration` 注册 bean
5. 在 `ChannelSessionKey` 加该平台的 key 格式 + 单测
