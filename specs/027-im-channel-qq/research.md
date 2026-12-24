# Research: QQ 渠道接入（多租户 SaaS 版）

记录设计决策的事实依据与待确认项。所有「已核实」条目均指向具体文件行号。

## 1. 出站挂载点选择

### 已核实事实

| 事实 | 依据 |
|---|---|
| `AgentSessionEventBus` 只有一个实现 `AgentSessionStreamHub` | `grep -rn "implements AgentSessionEventBus"` 仅 1 处 |
| Hub 的 `Conn` 内部字段强绑 `SseEmitter` | `AgentSessionStreamHub.java:181` |
| Hub 的 `publish` 对无连接 session 直接 return | `AgentSessionStreamHub.java:65-67` |
| case 层 5 处按接口注入 `AgentSessionEventBus` | `GptQueryApplicationService:71`、`AskUserResumeApplicationService:52`、`DesktopControlResumeApplicationService:49`、`PlanApprovalResumeApplicationService:52`、`SubAgentSessionStreamPortAdapter:32` |
| `AgentStreamProjection.addDownstream` 是 public | `AgentStreamProjection.java:103` |
| `addDownstream` 补发缓冲帧 | `AgentStreamProjection.java:119` |
| `addDownstream` 在投影已关闭时自动 `complete()` | `AgentStreamProjection.java:120-122` |
| `addDownstream` 通过 `onAbort` 自动摘除观察者 | `AgentStreamProjection.java:432-455` |

### 结论

用 `addDownstream`，不用复合 EventBus。

## 2. 项目是单实例内存架构（已核实）

### 事实

| 运行时状态 | 位置 | 存储 |
|---|---|---|
| `ActiveAgentRunRegistry` | `ActiveAgentRunRegistry.java:89,91` | `ConcurrentHashMap` |
| `AgentRunLaunchGate` | `AgentRunLaunchGate.java:23-24` | `ConcurrentHashMap` |
| `AgentSessionStreamHub` | `AgentSessionStreamHub.java:46-47` | `ConcurrentHashMap` |
| `SessionProjectionRegistry` | `SessionProjectionRegistry.java:18-19` | `ConcurrentHashMap` |
| `SessionEventClock` | `SessionEventClock.java:22` | `ConcurrentHashMap<String, AtomicLong>` |
| `BskFrameRelay` | `BskFrameRelay.java:108-137` | 5 个 `ConcurrentHashMap` |
| `BrowserRelayApplicationService` | `BrowserRelayApplicationService.java:32-33` | 2 个 `ConcurrentHashMap` |
| `SessionBackgroundTaskHub` | `SessionBackgroundTaskHub.java:16-17` | `static final ConcurrentHashMap` |

**全仓无任何分布式锁**：搜 `SchedulerLock|LeaderElection|Redisson|RLock|SETNX|setIfAbsent|ZooKeeper|Curator|distributedLock|FOR UPDATE` → 零命中（唯一命中 `ReentrantLock` 的是进程内锁，`AgentBrowserSessionAdapter.java:59,95`）。

**部署**：`docker-compose.yml:95-129` 的 `cute-backend` 无 `deploy:` / `replicas`；nginx upstream 单节点（`docker/nginx.conf:1-4`）。

**已有的单实例约束声明**：
- `BackgroundRunReconcileConfiguration.java:14-20`：「多实例 / 滚动发布部署必须把 `reconcile-on-start` 置为 false …… 当前 `SessionBackgroundTaskHub` 本就是单实例内存设计」
- `docs/superpowers/plans/2026-10-26-session-bootstrap-aggregate.md:102`：「多实例部署下需 WS 粘性或 Redis 广播层，成本远超收益」

### 结论

`QqBotConnectionManager` 用内存 `ConcurrentHashMap` 与项目架构一致。用**本地文件锁**防同 appId 双连（不需要 Redis）。

## 3. QQ 扫码绑定协议（来自 Hermes）

### 完整流程（`gateway/platforms/qqbot/onboard.py`）

| 步骤 | 位置 | 端点 | 参数 | 返回 |
|---|---|---|---|---|
| 1 | `onboard.py:84-108` | `POST https://{PORTAL_HOST}/lite/create_bind_task` | `{"key": <base64 32字节随机>}` | `data.task_id` |
| 2 | `onboard.py:144-146` | 无 HTTP | — | `QR_URL_TEMPLATE.format(task_id=quote(task_id))` |
| 3 | `onboard.py:62-76` | 无 HTTP | — | 终端渲染二维码（Web 场景不需要） |
| 4 | `onboard.py:111-141` | `POST https://{PORTAL_HOST}/lite/poll_bind_result` | `{"task_id": ...}` | `(BindStatus, bot_appid, encrypted_secret, user_openid)` |
| 5 | `onboard.py:196` | 无 HTTP | `decrypt_secret(encrypted_secret, aes_key)` | 明文 `client_secret` |

**`BindStatus`**（`onboard.py:43-49`）：`NONE=0` / `PENDING=1` / `COMPLETED=2` / `EXPIRED=3`

**二维码 URL**（`constants.py:28-31`）：
```
https://q.qq.com/qqbot/openclaw/connect.html?task_id={task_id}&_wv=2&source=hermes
```

**轮询参数**（`constants.py:47-48`、`onboard.py:153,156`）：
- 间隔 2 秒
- 单次 HTTP 超时 10 秒
- 总超时 600 秒
- EXPIRED 重建最多 3 次

### 加密（`gateway/platforms/qqbot/crypto.py`）

- `generate_bind_key`：`base64.b64encode(os.urandom(32))` = 256-bit AES key
- `decrypt_secret`：**AES-256-GCM**，密文布局 `IV(12B) ‖ ciphertext ‖ AuthTag(16B)`，AAD = None，最后 UTF-8 解码

### 关键限制

**Hermes 没有 Web 端点**。扫码流程纯 CLI（`hermes_cli/gateway.py:6050-6052` → `qr_register()`）。`web_server.py` 里 QQ 只有元数据（`:7793-7799`），**没有** onboarding HTTP 端点。

**所以本特性的绑定 API 与前端流程要从零写**，只有协议逻辑可翻译。

### 待确认

- `source=hermes` 参数是否被 QQ 校验？**保持原值不改**，Phase 0 实测。

## 4. QQ 协议事实

| 事实 | 依据（Hermes 行号） |
|---|---|
| intents 必须含 `1<<25 \| 1<<30 \| 1<<12 \| 1<<26` | `adapter.py:775-778` |
| `MAX_MESSAGE_LENGTH = 4000` | `qqbot/constants.py:54` |
| 去重窗口 300 秒 / 容量 1000 | `qqbot/constants.py:55-56` |
| `msg_type=0` 文本 / `msg_type=7` 媒体 | `qqbot/constants.py:64-71` |
| 被动回复带 `msg_id`，主动不带 | `adapter.py:2569`、`keyboards.py:367` |
| 群消息可能带 @ 前缀，需剥离 | `adapter.py:3189` `_strip_at_mention` |
| 群聊只收 `GROUP_AT_MESSAGE_CREATE` | `adapter.py:981` |

### Hermes 的实现缺陷（本实现应修正）

| 缺陷 | Hermes 位置 | 本实现做法 |
|---|---|---|
| `_next_msg_seq` 用随机 XOR，**不保证递增** | `adapter.py:945-950` | `ConcurrentHashMap<msgId, AtomicInteger>` 递增 |
| 未处理被动窗口超时 | 全文件无相关逻辑 | `ReplyWindow` + WARN 日志 + 降级提示 |
| 未声明 `splits_long_messages = True` | `qqbot/adapter.py` 无该属性 | `TextChunker` 统一切块 |
| standalone 路径丢弃 `media_files` | `send_message_tool.py:1997` | 只有一条出站路径，无此问题 |
| `_chat_type_map` 仅在收到入站后填充 | `adapter.py:3182-3186` | `ChannelTarget.chatType` 由入站事件显式携带 |

## 5. 帧过滤

| 事实 | 依据 |
|---|---|
| `responseAll` 只在 `messageType == "result"` 时被赋值 | `BaseAgentStreamEventHandler.java:78-81` |
| `packageType` 来自 `AgentStreamResult.frameType`，默认 `"result"` | `AgentStreamResult.java:38` |

**packageType 全集**：`plan` / `tool_result` / `agent_stream` / `stream_settle` / `result` / `tool` / `heartbeat` / `follow_idle` / `follow_pending`

IM 只处理 `result`。

## 6. HITL 与 Web UI 专属工具

### 事实

| 能力 | 相关类 | 在 IM 下的问题 |
|---|---|---|
| `AskUserQuestion` | `AskUserQuestionApplicationService` | agent 反问后永久挂起 |
| Plan Mode | `PlanApprovalApplicationService` | 等审批永久挂起 |
| `desktop_control` | `DesktopControlResumeApplicationService` | 需要桌面交互 |
| 执行审批 | `_format_exec_approval`（base.py） | 等确认永久挂起 |
| `browser`（opencli/bsk） | `BrowserRelaySocketAdapter` | 依赖前端浏览器扩展 |
| `canvas_publish` | — | 产物发到 Web UI 画布 |
| `emit_ui_*`（GenUI） | — | 渲染到前端界面 |

### 裁剪方式

用 toolset 配置，不动代码。参考 `cron/scheduler.py:169` 的 `_resolve_cron_disabled_toolsets`：

```python
disabled = ["cronjob", "messaging", "clarify", "memory"]
```

本特性对应：`["askuser", "plan", "desktop_control", "browser", "canvas", "genui"]`

**额外措施**：`GptQueryCommand.deepThink` 固定 `0`（→ REACT），从源头不产生 plan approval。

## 7. AskUserQuestion 契约（记录，本期不用）

虽然本期砍掉 askuser，但记录事实以备未来：

- `answers` map 的 **key 是问题全文**，不是 questionId（`AskUserAnswerReqVO.java:17` 注释、`AskUserQuestionCard.tsx:117`）
- 多选时用 `", "` 拼接 label（`AskUserQuestionCard.tsx:100-110`）
- 提交两步：`POST /api/agent/ask-user/answer` 拿 `resumeRequestId` → `POST /api/agent/ask-user/resume`

## 8. 前端结构

| 事实 | 依据 |
|---|---|
| 路由 `createBrowserRouter` | `ui/src/router/index.tsx:42-139` |
| 路径常量 | `ui/src/router/routes.ts:1-16` |
| 侧边栏视图枚举 | `ui/src/pages/Home/sidebarViews.ts:8-16` |
| 视图渲染分支 | `ui/src/pages/Home/index.tsx:1276-1302` |
| axios 实例 | `ui/src/utils/request.ts:24-30` |
| `baseURL` 来源 | vite `define` 注入 `SERVICE_BASE_URL`（`vite.config.ts:137`） |
| 响应解包 | `ui/src/utils/request.ts:148-218` |
| access token 只存内存 | `ui/src/stores/auth.ts:37-65` |
| refresh token 走 HttpOnly Cookie | `AuthController.java:163-166` |
| **没有设置页** | `ui/src/lib/codePreviewSettings.ts:6` 注释明写「本项目没有设置页」 |

### 结论

侧边栏是枚举驱动的，新增「机器人管理」视图只需：
1. `sidebarViews.ts` 加 `'channels'`
2. `Home/index.tsx:1276` 加渲染分支
3. 新建 `pages/ChannelAdmin/`

## 9. 产物 URL 的三层地址

| 事实 | 依据 |
|---|---|
| `preview_url` 拼 `{FILE_SERVER_URL}/preview/{requestId}/{fileName}` | `cute-tool/cute_tool/db/file_table_op.py:233` |
| 本地 `.env` 是内网地址 | `cute-tool/.env:21` = `http://127.0.0.1:1601/v1/file_tool` |
| 生产 docker-compose 用公网基地址 | `docker-compose.yml:37` |
| 前端按 `requestId + fileName` 重建 | `ui/src/utils/fileUrl.ts:26-38` |
| nginx `location /tool/` 剥离前缀 | `docker/nginx.conf:22-23` |

**结论**：生产环境不需要重写；本地必然不可达。规则是「透传优先，配置后才重建」。

## 10. 定时任务能力

**项目当前完全没有**：
- `@Scheduled` / `@EnableScheduling` / `xxl-job` / `quartz` → 零命中
- `AgentTaskJob` 已于 `1cb151f0` 删除（`git log --diff-filter=D`）
- `xfg-wrench-starter-task-job` 依赖已注释（`Cute-agent-app/pom.xml:116-119`）
- `Cute-agent-trigger/CLAUDE.md:67` 仍引用它 → **文档已过期**

**影响**：cron 划出范围；身份表清理不做（无调度器）。

## 11. 待确认项（Phase 0）

| # | 问题 | 影响 | 确认方式 |
|---|---|---|---|
| R1 | `GROUP_AT_MESSAGE_CREATE` 的 `content` 是否含 @ 标记 | 群聊 prompt 污染 | 实测打印原始 payload |
| R2 | 被动回复窗口 TTL 与条数上限 | 长任务投递成功率 | 实测（发消息后等 N 分钟再回） |
| R3 | 同一 `msg_id` 的 `msg_seq` 是否真要求递增 | 去重失败风险 | 保守实现为递增 |
| R4 | `connect.html?source=hermes` 是否被校验 | 扫码是否成功 | 保持原值，实测后再定 |
| R5 | `attachments` 字段在纯文本消息中是空数组还是缺失 | 解析健壮性 | 防御性处理（null 与空数组同等） |
