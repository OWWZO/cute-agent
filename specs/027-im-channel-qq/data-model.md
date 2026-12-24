# Data Model: QQ 渠道接入（多租户 SaaS 版）

## 1. 新表：`ai_agent_channel_binding`

用户与 QQ 机器人的绑定关系。**不属于 Execution Ledger**。

```sql
CREATE TABLE IF NOT EXISTS ai_agent_channel_binding (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    owner_user_id      VARCHAR(64)  NOT NULL COMMENT '绑定者 user_account.user_id',
    platform           VARCHAR(32)  NOT NULL DEFAULT 'qqbot' COMMENT '平台标识',
    app_id             VARCHAR(64)  NOT NULL COMMENT 'QQ 机器人 AppID',
    -- ⚠️ 明文存储（用户决策）。能读本表即可接管对应 bot。禁止在日志中打印。
    app_secret         VARCHAR(128) NOT NULL COMMENT 'QQ 机器人 AppSecret（明文）',
    bot_openid         VARCHAR(128) NULL COMMENT '扫码者 openid（仅用于展示，非授权依据）',
    status             VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/ACTIVE/ERROR/DISABLED',
    last_error         VARCHAR(512) NULL COMMENT '最近一次连接错误，供前端展示',
    connected_at       DATETIME(3)  NULL COMMENT '最近一次连接成功时间',
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            TINYINT(1)   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_channel_binding_app (platform, app_id, deleted),
    UNIQUE KEY uk_channel_binding_owner (owner_user_id, platform, deleted),
    KEY idx_channel_binding_status (status, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='QQ 机器人绑定。app_secret 明文存储，见列注释风险说明';
```

**唯一键设计**：
- `uk_channel_binding_owner (owner_user_id, platform, deleted)` —— 强制「一用户一平台一 bot」（Q16 一对一模型）
- `uk_channel_binding_app (platform, app_id, deleted)` —— 防止同一 bot 被两个用户绑定

**状态机**：

```
PENDING ──扫码成功──> ACTIVE ──解绑──> DISABLED
   │                    │
   │                    └──连接失败──> ERROR ──重试成功──> ACTIVE
   │
   └──超时/取消──> (记录删除，不落库)
```

## 2. 新表：`ai_agent_channel_identity`

QQ 用户到内部身份的映射，**按 binding 隔离**。

```sql
CREATE TABLE IF NOT EXISTS ai_agent_channel_identity (
    id                 BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    binding_id         BIGINT       NOT NULL COMMENT '所属 binding',
    platform           VARCHAR(32)  NOT NULL DEFAULT 'qqbot' COMMENT '平台标识',
    platform_user_id   VARCHAR(128) NOT NULL COMMENT 'QQ openid',
    user_id            VARCHAR(64)  NOT NULL COMMENT '内部身份 ch_{bindingId}_{hash}',
    display_name       VARCHAR(128) NULL COMMENT 'QQ 昵称，仅日志与排障',
    first_seen_at      DATETIME(3)  NOT NULL COMMENT '首次出现',
    last_seen_at       DATETIME(3)  NOT NULL COMMENT '最近出现',
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            TINYINT(1)   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_channel_identity (binding_id, platform, platform_user_id, deleted),
    KEY idx_channel_identity_user (user_id, deleted)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
  COMMENT='QQ 用户到内部身份的映射，按 binding 隔离';
```

**`user_id` 生成规则**（Q41 决策 A）：

```java
// ch_{bindingId}_{platformUserId 的 SHA-256 前 16 位 hex}
// 例：ch_42_a1b2c3d4e5f6g7h8  （共 3 + 2 + 1 + 16 = 22 字符）
String userId = "ch_" + bindingId + "_"
    + sha256(platformUserId).substring(0, 16);
```

**为什么确定性生成**：可反查（从 openid + bindingId 直接算出 userId，无需先查表），且长度可控。

## 3. 加宽列：`session_id` → `VARCHAR(128)`

### 3.1 需要改的表（21 处）

| # | 表 | 列 |
|---|---|---|
| 1 | `ai_agent_dialogue_session` | `session_id` |
| 2 | `ai_agent_dialogue_session` | `parent_session_id` |
| 3 | `ai_agent_dialogue_run` | `session_id` |
| 4 | `ai_agent_user_question` | `session_id` |
| 5 | `ai_agent_desktop_control` | `session_id` |
| 6 | `ai_agent_plan_approval` | `session_id` |
| 7 | `ai_agent_tool_output_deep_search` | `session_id` |
| 8 | `ai_agent_tool_output_code_interpreter` | `session_id` |
| 9 | `ai_agent_tool_output_data_analysis` | `session_id` |
| 10 | `ai_agent_tool_output_multimodal_agent` | `session_id` |
| 11 | `ai_agent_tool_output_image_generation` | `session_id` |
| 12 | `ai_agent_tool_output_canvas_publish` | `session_id` |
| 13 | `ai_agent_working_memory_turn` | `session_id` |
| 14 | `ai_agent_working_memory_message` | `session_id` |
| 15 | `ai_agent_working_memory_compaction` | `session_id` |
| 16 | `ai_agent_ltm_fork_execution` | `session_id` |
| 17 | `ai_agent_session_todo` | `session_id` |
| 18 | `ai_agent_background_task` | `session_id` |
| 19 | `ai_agent_ltm_curated_entry` | `source_session_id` |
| 20 | `ai_agent_session_capability` | `session_id` |
| 21 | `ai_agent_featured_conversation` | `session_id` |

### 3.2 明确不改

| 表.列 | 理由 |
|---|---|
| `user_auth_session.session_id` | `CHAR(36)`，JWT refresh UUID，与 agent 会话无关 |
| `ai_agent_kernel_browser_session.kernel_session_id` | 第三方 kernel 分配的 ID |
| `ai_agent_artifact.request_id` | 是 requestId 不是 sessionId；格式固定 35 字符 |

### 3.3 新增列：`ai_agent_dialogue_session.binding_id`

```sql
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN binding_id BIGINT NULL COMMENT '所属 QQ 绑定（NULL = Web UI 原生会话）'
    AFTER user_id;

ALTER TABLE ai_agent_dialogue_session
    ADD KEY idx_dialogue_session_binding (binding_id, deleted, last_active_at DESC);
```

**为什么加在 session 而不是 run**：owner 查看以会话为单位（列表 → 详情），加在 session 上只需一次查询；加在 run 上要聚合。

## 4. 迁移脚本

`db/migrations/20261026_channel_qq.sql`：

```sql
-- ============================================================
-- 027-im-channel-qq：QQ 多租户渠道
-- 1) session_id 加宽 64 -> 128（21 处）
-- 2) ai_agent_dialogue_session 加 binding_id
-- 3) 新建 ai_agent_channel_binding / ai_agent_channel_identity
-- ============================================================
-- ⚠️ VARCHAR(64) -> VARCHAR(128) 在 utf8mb4 下长度前缀 1B -> 2B，
--    跨过 256 字节边界，MySQL 8 走 COPY 算法（非 INPLACE）。
--    ai_agent_dialogue_run / ai_agent_working_memory_message 数据量大时
--    需低峰执行或使用 pt-online-schema-change。
-- ============================================================

-- 1) 加宽（逐条列出，便于失败时定位）
ALTER TABLE ai_agent_dialogue_session              MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_dialogue_session              MODIFY COLUMN parent_session_id VARCHAR(128) NULL COMMENT '父会话ID（仅审计与授权穿透；子会话不继承父工作记忆）';
ALTER TABLE ai_agent_dialogue_run                  MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_user_question                 MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_desktop_control               MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_plan_approval                 MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_deep_search       MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_code_interpreter  MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_data_analysis     MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_multimodal_agent  MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_image_generation  MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_tool_output_canvas_publish    MODIFY COLUMN session_id VARCHAR(128) NULL COMMENT '会话ID';
ALTER TABLE ai_agent_working_memory_turn           MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_working_memory_message        MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_working_memory_compaction     MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_ltm_fork_execution            MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_session_todo                  MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_background_task               MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话ID';
ALTER TABLE ai_agent_ltm_curated_entry             MODIFY COLUMN source_session_id VARCHAR(128) NULL COMMENT '写入来源 session';
ALTER TABLE ai_agent_session_capability            MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '会话 ID';
ALTER TABLE ai_agent_featured_conversation         MODIFY COLUMN session_id VARCHAR(128) NOT NULL COMMENT '原会话ID';

-- 2) binding_id
ALTER TABLE ai_agent_dialogue_session
    ADD COLUMN binding_id BIGINT NULL COMMENT '所属 QQ 绑定（NULL = Web UI 原生会话）' AFTER user_id,
    ADD KEY idx_dialogue_session_binding (binding_id, deleted, last_active_at DESC);

-- 3) 新表（DDL 见 §1 / §2）
CREATE TABLE IF NOT EXISTS ai_agent_channel_binding ( ... );
CREATE TABLE IF NOT EXISTS ai_agent_channel_identity ( ... );
```

## 5. 领域值对象（`channel-domain`，不落库）

### 5.1 `ChannelSessionKey`

```java
public final class ChannelSessionKey {
    public static String of(ChannelChatType type, String targetId, String userOpenid) { ... }
}
```

| chatType | 格式 | 最长 |
|---|---|---|
| `C2C` | `qq_c2c_{openid}` | 39 |
| `GROUP` | `qq_group_{group_openid}_{openid}` | 74 |
| `GUILD` | `qq_guild_{channel_id}` | 42 |
| `DM` | `qq_dm_{guild_id}` | 38 |

**不加租户前缀**：QQ 的 openid 按 bot 隔离，同一人在不同 bot 下 openid 不同，天然唯一。

### 5.2 `ReplyWindow`

```java
public record ReplyWindow(Duration ttl) {
    public boolean isOpen(Instant receivedAt, Instant now) { ... }
    public Duration age(Instant receivedAt, Instant now) { ... }
}
```

配置项 `cute.channel.qqbot.reply-window-seconds`，默认 `300`，**待 Phase 0 实测校准**。

### 5.3 `ChannelTarget`

```java
public record ChannelTarget(
    String platform,
    ChannelChatType chatType,
    String targetId,
    String lastMsgId,
    Instant receivedAt
) {}
```

存 `ChannelReplyRegistry`（`ConcurrentHashMap<requestId, ChannelTarget>`），TTL = `ReplyWindow.ttl * 2`。

### 5.4 `ChannelUrlPolicy`

```java
public record ChannelUrlPolicy(String publicBaseUrl) {
    public boolean hasPublicBase();
    public String toClickableUrl(String rawUrl, String requestId, String fileName);
    public static boolean isUnreachable(String url);
}
```

决策规则见 `contracts/outbound-dispatch-contract.md` §9.3。

### 5.5 `ChannelAttachmentRef`

```java
public record ChannelAttachmentRef(String fileName, String clickableUrl) {}
```

`clickableUrl` 空串 = 链接不可用，仅展示文件名。

## 6. 产物链接的三层地址

```
① cute-tool 落库（ai_agent_artifact.preview_url）
   get_file_preview_url() = f"{FILE_SERVER_URL}/preview/{requestId}/{fileName}"
   （cute-tool/cute_tool/db/file_table_op.py:233）

   本地开发：http://127.0.0.1:1601/v1/file_tool/preview/im-xxx/a.md
   生产部署：https://域名/tool/v1/file_tool/preview/im-xxx/a.md
             ↑ docker-compose.yml:37  FILE_SERVER_URL=${PUBLIC_TOOL_URL}/v1/file_tool

② 前端渲染（ui/src/utils/fileUrl.ts）
   normalizeFileUrlForBrowser() 把各种历史 host 统一改写为
   `${window.location.origin}/tool/v1/file_tool/preview/...`

③ QQ 出站（本特性新增）
   ChannelUrlPolicy.toClickableUrl()：
     - 生产：① 已是公网 → 直接透传
     - 本地：① 是 127.0.0.1 → 判定不可达 → 只给文件名
     - 本地+隧道：配 publicBaseUrl → 按 requestId+fileName 重建
```

## 7. 数据流图

```
┌──────────────┐
│  QQ 用户 B   │（任意陌生人）
└──────┬───────┘
       │ C2C_MESSAGE_CREATE { id, author.user_openid, content }
       ▼
┌──────────────────────────────────────────────────────────┐
│ QqBotConnectionManager (channel-trigger)                 │
│  Map<bindingId, QqBotWsClient>，动态起停                  │
└──────┬───────────────────────────────────────────────────┘
       │ ChannelInboundEvent + bindingId
       ▼
┌──────────────────────────────────────────────────────────┐
│ ChannelInboundDispatchService (channel-case)             │
│  1. ChannelIdentityService.resolve(bindingId, openid)    │
│       → 自动建 ch_{bindingId}_{hash}                      │
│  2. UserRequestContext.bind(userId)                      │
│  3. ChannelSessionKey.of → qq_c2c_{openid}               │
│  4. ChannelReplyRegistry.track(requestId, target)        │
│  5. gptQueryApplicationService.submitAgentQuery          │◄── 复用现有 seam
│       (deepThink=0, binding_id 由 channel 侧写入)         │
│  6. agentRunLaunchGate.launchBySession(sessionId)        │
│  7. ChannelObserverAttacher.attach(sessionId, reqId)     │
└──────┬───────────────────────────────────────────────────┘
       │
       ▼
┌──────────────────────────────────────────────────────────┐
│ 现有主链路（仅加 binding_id 写入 + 授权 owner 分支）      │
│  AgentDispatchService → ReActAgent → Printer             │
│    → AgentStreamProjection.sendRuntimeEvent              │
│       → addDownstream 观察者列表                          │
└──────┬───────────────────────────────────────────────────┘
       │ AgentSessionStreamFrame (result + finished)
       ▼
┌──────────────────────────────────────────────────────────┐
│ ChannelFrameAggregator (channel-case)                    │
│  ChannelFrameFilter → 只留 result+finished+非空          │
│  MarkdownToPlainText → 简化纯文本                        │
│  TextChunker → 4000 字符切块 + (n/N)                     │
│  ChannelArtifactResolver + ChannelUrlPolicy              │
│    → ChannelAttachmentFormatter 拼「📎 附件」             │
└──────┬───────────────────────────────────────────────────┘
       │ ChannelTarget + text
       ▼
┌──────────────────────────────────────────────────────────┐
│ QqBotAdapter (channel-infrastructure)                    │
│  ReplyWindow 判定 → 带 msg_id 或主动                     │
│  QqBotRestClient → POST /v2/users/{openid}/messages      │
└──────┬───────────────────────────────────────────────────┘
       │
       ▼
┌──────────────┐
│  QQ 用户 B   │
└──────────────┘
```

## 8. owner 查看权限的数据流

```
A（owner）打开 Web UI 机器人管理页
  ↓
GET /api/channel/binding/mine
  → ChannelBindingApplicationService.listByOwner(A.userId)
  → 返回 [{bindingId, appId, status, connectedAt}]
  ↓
A 点击「查看会话」
  ↓
GET /api/channel/binding/{bindingId}/sessions
  → ChannelOwnerQueryService
     1. 校验 binding.ownerUserId == currentUserId
     2. ledgerReadRepo.querySessionsByBindingId(bindingId, limit)
  → 返回会话列表（不含 QQ 用户身份）
  ↓
A 点击某会话
  ↓
GET /api/agent/session/{sessionId}/stream（现有端点）
  → ConversationSessionAuthorizationService.ensureExistingSessionAccessible
     新 owner 分支：session.bindingId != null
                  && binding.ownerUserId == currentUserId
                  → 放行
  ↓
A 看到完整对话内容
```

**陌生人 B 看不到 A 的其他会话**：B 的 `user_id` 是 `ch_{bindingId}_{hash}`，与 A 的 `user_account.user_id` 不同，`ensureSessionAccessible` 走原有归属检查会拒绝。
