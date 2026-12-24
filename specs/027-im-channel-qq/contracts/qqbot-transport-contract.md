# Contract: QqBot Transport

**位置**：`Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/qqbot/`
**参考实现**：`hermes-agent/gateway/platforms/qqbot/adapter.py`（本契约的事实来源）

## 1. 鉴权

```
POST https://bots.qq.com/app/getAppAccessToken
Body: {"appId": "<QQ_APP_ID>", "clientSecret": "<QQ_CLIENT_SECRET>"}
Resp: {"access_token": "...", "expires_in": 7200}
```

- Token 缓存，**提前 60 秒**刷新（`QqBotTokenService`）
- 所有业务请求头：`Authorization: QQBot <access_token>`

## 2. WebSocket 生命周期

```
1. GET https://api.sgroup.qq.com/gateway  → {"url": "wss://api.sgroup.qq.com/websocket/"}
2. 建立 WS 连接
3. 收到 op=10 Hello { heartbeat_interval: 30000 }
4. 发送 op=2 Identify
5. 收到 op=0 READY { session_id, ... }
6. 每 (heartbeat_interval * 0.8) 毫秒发送 op=1 Heartbeat { d: last_seq }
7. 收到 op=11 HeartbeatACK → 重置 ACK 超时计时
```

### 2.1 Identify 载荷

```json
{
  "op": 2,
  "d": {
    "token": "QQBot <access_token>",
    "intents": 3373547776,
    "shard": [0, 1],
    "properties": {
      "$os": "linux",
      "$browser": "cute-agent",
      "$device": "cute-agent"
    }
  }
}
```

**`intents` 位必须包含**（对应 `adapter.py:775-778`）：

| 位 | 值 | 事件 |
|---|---|---|
| `1 << 25` | `33554432` | `C2C_GROUP_AT_MESSAGES`（私聊 + 群 @） |
| `1 << 30` | `1073741824` | `PUBLIC_GUILD_MESSAGES` |
| `1 << 12` | `4096` | `DIRECT_MESSAGE` |
| `1 << 26` | `67108864` | `INTERACTION`（按钮回调，本期不用但保留） |

合计 `3373547776`。**漏任何一位都会导致对应事件收不到。**

### 2.2 Resume（断线重连）

```
收到 op=7 Reconnect，或连接异常
  → 关闭当前 WS
  → 用原 wss url 重连
  → 发送 op=6 Resume { token, session_id, seq: last_seq }
  → 收到 op=0 RESUMED 表示恢复成功
  → 若 Resume 失败（如 session 过期），退回完整 Identify 流程
```

**注意**：QQ 没有服务端消息补发队列。Resume 成功也只恢复心跳，**断线期间的用户消息会永久丢失**。这是平台限制，需在文档中说明。

## 3. 入站事件

| 事件类型 | 来源 | 是否处理 |
|---|---|---|
| `C2C_MESSAGE_CREATE` | 私聊 | ✅ |
| `GROUP_AT_MESSAGE_CREATE` | 群内 @ | ✅ |
| `GUILD_MESSAGE_CREATE` | 频道（未 @） | ❌ 本期忽略 |
| `GUILD_AT_MESSAGE_CREATE` | 频道 @ | ❌ 本期忽略 |
| `DIRECT_MESSAGE_CREATE` | 频道私信 | ❌ 本期忽略 |
| `INTERACTION_CREATE` | 按钮回调 | ❌ 本期忽略 |

### 3.1 载荷结构

```json
{
  "op": 0,
  "t": "C2C_MESSAGE_CREATE",
  "s": 42,
  "d": {
    "id": "ROBOT1.0_xxx",
    "content": "你好",
    "timestamp": "2026-10-26T10:00:00+08:00",
    "author": { "user_openid": "A1B2C3..." },
    "attachments": []
  }
}
```

群聊事件把 `author.user_openid` 换成 `author.member_openid`，`d` 里多一个 `group_openid`。

### 3.2 字段映射到 ChannelInboundEvent

| QQ 字段 | ChannelInboundEvent |
|---|---|
| `t == "C2C_MESSAGE_CREATE"` | `chatType = C2C` |
| `t == "GROUP_AT_MESSAGE_CREATE"` | `chatType = GROUP` |
| `d.author.user_openid`（C2C） | `targetId` + `platformUserId` |
| `d.group_openid`（GROUP） | `targetId` |
| `d.author.member_openid`（GROUP） | `platformUserId` |
| `d.content` | `text` |
| `d.id` | `messageId` |
| 接收时刻 | `receivedAt` |

### 3.3 @ 前缀剥离（待 Phase 0 确认）

Hermes 有 `_strip_at_mention`（`adapter.py:3189`）：

```python
re.sub(r"^@\S+\s*", "", content.strip())
```

说明 QQ 群消息的 `content` **可能带 @ 前缀**。本实现需要：

1. Phase 0 实测确认 `GROUP_AT_MESSAGE_CREATE` 的 `content` 是否含 `<@!bot_id>` 之类标记
2. 若含，在 adapter 侧剥离后再构造 `ChannelInboundEvent`

## 4. 出站 REST

### 4.1 端点选择

| chatType | 端点 |
|---|---|
| `C2C` | `POST /v2/users/{user_openid}/messages` |
| `GROUP` | `POST /v2/groups/{group_openid}/messages` |
| `GUILD` / `DM` | 本期不实现 |

### 4.2 文本消息体

```json
{
  "content": "回复正文",
  "msg_type": 0,
  "msg_id": "ROBOT1.0_xxx",
  "msg_seq": 12345
}
```

| 字段 | 必填 | 说明 |
|---|---|---|
| `content` | 是 | 正文，上限 4000 字符 |
| `msg_type` | 是 | `0` = 文本 |
| `msg_id` | **被动回复必填** | 入站消息 ID。**缺失 = 主动消息，需单独权限** |
| `msg_seq` | 被动回复必填 | 同一 `msg_id` 的回复序号，用于去重。同一 `msg_id` 多次回复必须递增 |

**`msg_seq` 生成**（对应 `adapter.py:945`）：

```java
private static int nextMsgSeq(String msgId) {
    int timePart = (int) (System.currentTimeMillis() / 1000 % 100000000);
    int rand = ThreadLocalRandom.current().nextInt(0x10000);
    return (timePart ^ rand) % 65536;
}
```

> Hermes 的实现是纯随机 XOR，**不保证递增**。QQ 文档要求同一 `msg_id` 的 `msg_seq` 递增以避免重复。本实现应改为：`ConcurrentHashMap<msgId, AtomicInteger>` 维护递增序号，超 65535 归零。

### 4.3 媒体消息（本期不实现）

`msg_type=7` + `/v2/{users|groups}/{id}/files` 两步上传**不在本期范围**。产物以文本链接形式投递（见 `outbound-dispatch-contract.md` §9）。

保留此节仅作为未来扩展的记录：

```
1. POST /v2/users/{openid}/files
   Body: {"file_type": 1, "url": "<download_url>", "srv_send_msg": false}
   Resp: {"file_info": "..."}

2. POST /v2/users/{openid}/messages
   Body: {"msg_type": 7, "media": {"file_info": "..."}, "msg_seq": N, "msg_id": "...", "content": "<caption>"}
```

`file_type`：`1` = 图片，`2` = 视频，`3` = 语音，`4` = 文件。

### 4.4 错误处理

| HTTP / biz_code | 含义 | 处理 |
|---|---|---|
| 401 | token 失效 | 清缓存 → 重新取 token → 重试一次 |
| 429 | 频率限制 | 按 `Retry-After` 退避，重试 1 次 |
| 40093002 | 日上传配额耗尽 | 不重试，返回 `retryable=false` |
| 4xx 其他 | 参数错误 | 不重试 |
| 5xx | 服务端错误 | 退避重试 2 次（1s / 3s） |

## 5. 去重

QQ 可能重投同一 `d.id`。需要 LRU 去重：

```java
// 窗口 5 分钟（DEDUP_WINDOW_SECONDS = 300），容量 1000
private final Map<String, Instant> seenMessageIds = Collections.synchronizedMap(
    new LinkedHashMap<>(1000, 0.75f, true) {
        @Override protected boolean removeEldestEntry(Map.Entry<String, Instant> e) {
            return size() > 1000;
        }
    }
);
```

（对应 `adapter.py:55` 的 `DEDUP_WINDOW_SECONDS = 300` / `DEDUP_MAX_SIZE = 1000`）

## 6. 配置项

```yaml
cute:
  channel:
    enabled: true
    # 全局绑定上限（一个绑定 = 一条 WS 连接）
    max-bindings: 10
    qqbot:
      # 被动回复窗口（秒）。QQ 官方未公开确切值，默认 300 待实测校准。
      reply-window-seconds: 300
      # WS 重连退避（秒）
      reconnect-backoff-seconds: [1, 2, 5, 10, 30]
      # 连续重连失败次数达到后标记 binding 为 ERROR
      max-reconnect-attempts: 10
```

> **凭证不再来自环境变量**。多租户形态下，每个用户的 `app_id` / `app_secret` 由扫码绑定获得，存 `ai_agent_channel_binding` 表。`QQ_APP_ID` / `QQ_CLIENT_SECRET` 环境变量**不再使用**。

## 7. 多租户连接管理

`QqBotConnectionManager`（`channel-trigger`）维护：

```java
ConcurrentHashMap<Long bindingId, QqBotWsClient> connections;
```

| 事件 | 动作 |
|---|---|
| 绑定成功 | 异步起连接 → 成功置 `ACTIVE`，失败置 `ERROR` |
| 解绑 | 优雅关闭（5 秒超时）→ 置 `DISABLED` |
| 应用启动（`ApplicationReadyEvent`） | 查所有 `ACTIVE` 绑定，并发起连接 |
| 连接崩溃 | 退避重连（`reconnect-backoff-seconds`），达 `max-reconnect-attempts` 置 `ERROR` |
| 手动重试 | `ERROR` → `PENDING` → 重新起连接 |

### 7.1 本地文件锁

同一 `app_id` 在 `~/.cute-agent/locks/qq_{app_id}.lock` 上拿 `FileLock`：

```java
FileChannel channel = FileChannel.open(lockPath, CREATE, WRITE);
FileLock lock = channel.tryLock();
if (lock == null) {
    // 另一个进程在用同一个 bot
    binding.setStatus("ERROR");
    binding.setLastError("appId 已被另一个进程占用");
    return;
}
```

**为什么需要**：项目是单实例内存架构，但开发时可能同时跑 IDE 和 `mvn spring-boot:run`，两个进程用同一 `app_id` 连 QQ 会导致消息双投或连接被踢。

### 7.2 启动恢复时序

```
ApplicationReadyEvent
  → SELECT * FROM ai_agent_channel_binding WHERE status='ACTIVE' AND deleted=0
  → 对每个 binding 并发起连接（不阻塞启动）
  → 单个失败不影响其他（各自置 ERROR）
```

**必须异步**：10 个绑定各需 1-2 秒建连，串行会拖慢启动。
