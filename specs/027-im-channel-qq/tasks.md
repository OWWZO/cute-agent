# Tasks: QQ 渠道接入（多租户 SaaS 版）

**Input**: Design documents from `/specs/027-im-channel-qq/`
**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md), [research.md](./research.md), [data-model.md](./data-model.md), [contracts/](./contracts/), [quickstart.md](./quickstart.md)

**Tests**: 本特性不采用严格 TDD，但两类任务必须先于实现：
- **Phase 0 协议验证**（阻塞一切实现）——QQ 协议的实际行为决定后续设计
- **纯函数单测**（Phase 1）——`channel-domain` 零 Spring 依赖，测试成本极低，先写先跑

**Organization**: 按 `plan.md` 的 10 个 Phase 组织。Phase 0-3 是可独立验证的「单 bot 跑通」里程碑；Phase 5-8 才是 SaaS 化。每个任务列出真实文件路径与验证方式。

## Format: `[ID] [P?] [US?] Description`

- **[P]**: 可并行执行（不同文件、无未完成前置）
- **[US]**: 归属用户故事（US1-US6）
- 路径约定：
  - 渠道代码：各现有模块下的 `channel/` 子包（`Cute-agent-domain/.../domain/agent/channel/`、
    `Cute-agent-case/.../application/agent/channel/`、`Cute-agent-infrastructure/.../infrastructure/channel/`、
    `Cute-agent-trigger/.../trigger/http/channel/`、`Cute-agent-types/.../types/agent/config/ChannelProperties.java`）
  - 测试：与生产代码同模块同包（`domain/agent/channel/policy`、`application/agent/channel/`、
    `infrastructure/channel/qqbot`）
  - 前端：`ui/src/`
  - 迁移：`db/migrations/`

---

## Phase 0: 协议验证（Blocking，最高优先）

**Purpose**: 在写任何生产代码前，用最小脚本确认 QQ 协议的实际行为
**⚠️ CRITICAL**: 本阶段三个问题没有确定答案前，不开始 Phase 1 之后任何实现。Phase 1 的 schema 与纯函数可以并行（它们不依赖协议细节）。

**为什么阻塞**：R1 决定群聊是否要剥离 @ 前缀；R2 决定 `ReplyWindow` 默认值与降级策略；R4 决定扫码 URL 能否改 `source` 参数。三个都可能推翻设计。

- [ ] T000 [US2] 用 AppID/AppSecret 拿 access_token，验证凭证可用
  - 脚本：`scripts/qq-probe/token.sh`（新建，不入库则放 `~/.cute-agent/probe/`）
  - `curl -X POST https://bots.qq.com/app/getAppAccessToken -H "Content-Type: application/json" -d '{"appId":"...","clientSecret":"..."}'`
  - **验证**：返回 `access_token` 且 `expires_in` ≈ 7200

- [ ] T001 [P] [US2] 写最小 WS 客户端，验证能收到 `C2C_MESSAGE_CREATE`
  - 脚本：`scripts/qq-probe/ws_probe.py`（Python，参考 `hermes-agent/gateway/platforms/qqbot/adapter.py:761` 的 `_send_identify`）
  - 必须用 intents `(1<<25)|(1<<30)|(1<<12)|(1<<26)`
  - **验证**：私聊 bot 发消息，脚本打印出完整 `d` 字段 JSON

- [ ] T002 [US3] 确认 **R1**：`GROUP_AT_MESSAGE_CREATE` 的 `content` 是否含 @ 前缀
  - 在群里 @ bot 发「测试」，打印原始 `d.content`
  - **验证**：记录 `content` 原文。若含 `@机器人名` 或 `<@!xxx>`，则 Phase 3 必须实现剥离逻辑；若不含，跳过剥离
  - **产出**：把结论写回 `research.md` §11 的 R1 行

- [ ] T003 [US2] 确认 **R2**：被动回复窗口 TTL
  - 私聊 bot 发消息拿到 `msg_id` → 等待 N 分钟 → 用该 `msg_id` 发回复
  - 建议测 1 / 5 / 10 / 30 分钟四个点
  - **验证**：记录成功/失败的临界点。填进 `application-dev.yml` 的 `reply-window-seconds`
  - **产出**：把结论写回 `research.md` §11 的 R2 行

- [ ] T004 [US1] 确认 **R4**：`connect.html?source=hermes` 是否被校验
  - 用 Hermes 的 `qr_register()` 或手写 `create_bind_task` + `poll_bind_result`，扫码走通一次
  - 然后改 `source=cute-agent` 再试一次
  - **验证**：两次都能扫码成功 → 可改；第二次失败 → 保持 `source=hermes`
  - **产出**：把结论写回 `research.md` §11 的 R4 行

- [ ] T005 [P] [US2] 确认 **R5**：纯文本消息的 `attachments` 字段是空数组还是缺失
  - 从 T001 的输出里看
  - **验证**：记录。Phase 3 的解析要防御性处理两种

**Checkpoint**: R1/R2/R4/R5 有确定答案，写进 `research.md`。**未完成不进入 Phase 3。**

---

## Phase 1: Schema + 模块骨架

**Purpose**: 数据库就绪 + 纯函数就绪，为后续所有实现打地基

### Schema

- [ ] T010 新建迁移脚本 `db/migrations/20261026_channel_qq.sql`
  - 内容见 `data-model.md` §4
  - 21 处 `session_id` 加宽 `VARCHAR(64) → VARCHAR(128)`
  - `ai_agent_dialogue_session` 加 `binding_id BIGINT NULL` + `idx_dialogue_session_binding`
  - 新建 `ai_agent_channel_binding` + `ai_agent_channel_identity`（DDL 见 `data-model.md` §1 / §2）
  - **验证**：在 dev 库执行成功；`SHOW COLUMNS FROM ai_agent_dialogue_session LIKE 'session_id'` 返回 `varchar(128)`

- [ ] T011 [P] 同步 `Cute-agent-app/src/main/resources/db/schema.sql`
  - 与 T010 的 DDL 保持一致（该文件是「派生快照」，见 `CLAUDE.md` 的 Persistence Architecture）
  - **验证**：`grep -c "session_id.*VARCHAR(128)" schema.sql` = 21

### 模块骨架

- [x] T012 ~~新建 `Cute-agent-channel` 五子模块~~ **已作废**（2026-10-27）
  - 改为在各现有模块下建 `channel/` 子包，无新增 pom、无新增 Maven 模块。
  - 唯一新增依赖：`Cute-agent-infrastructure/pom.xml` 加 `junit`（test scope），
    因为它的 `src/test` 此前为空，而渠道的 QQ 协议单测落在该模块。
  - **验证**：`mvn -q compile` 通过

- [x] T013 ~~在 root `pom.xml` 的 `<modules>` 加 `Cute-agent-channel`~~ **已作废**

- [x] T014 [P] ~~在 `Cute-agent-app/pom.xml` 加 `Cute-agent-channel` 依赖~~ **已作废**

### API 层（`channel-api`）

- [ ] T015 [P] `ChannelChatType.java`（enum：`C2C` / `GROUP` / `GUILD` / `DM`）
- [ ] T016 [P] `ChannelTarget.java`（record，含 `bindingId`，见 `contracts/channel-adapter-contract.md`）
- [ ] T017 [P] `ChannelInboundEvent.java`（record，含 `bindingId`）
- [ ] T018 [P] `ChannelAttachmentRef.java`（record：`fileName` + `clickableUrl`）
- [ ] T019 [P] `ChannelPushResult.java`（record：`success` / `messageId` / `error` / `retryable` + 两个静态工厂）
- [ ] T020 `ChannelAdapter.java`（接口：`platform()` + `pushText()`，**无 `pushMedia`**）

### Domain 层（`channel-domain`，零 Spring 依赖）

- [ ] T021 [P] [US2] `ChannelSessionKey.java` + `Cute-agent-app/src/test/java/org/wwz/ai/test/channel/ChannelSessionKeyTest.java`
  - `C2C` → `qq_c2c_{openid}`（39）
  - `GROUP` → `qq_group_{group_openid}_{openid}`（74）
  - `GUILD` → `qq_guild_{channel_id}`（42）
  - `DM` → `qq_dm_{guild_id}`（38）
  - **测试断言**：同一三元组两次调用结果相同；不同三元组结果不同；最长不超过 128
  - **验证**：`mvn -pl Cute-agent-app test -Dtest=ChannelSessionKeyTest -DskipTests=false` 全绿

- [ ] T022 [P] [US3] `ReplyWindow.java` + `ReplyWindowTest.java`
  - `isOpen(receivedAt, now)` / `age(receivedAt, now)`
  - **测试断言**：TTL 内为 true、TTL 外为 false、边界值（正好等于 TTL）行为明确
  - **注意**：TTL 默认值待 T003 结论填入

- [ ] T023 [P] [US2] `ChannelFrameFilter.java` + `ChannelFrameFilterTest.java`
  - `shouldDeliver(frame)`：`packageType == "result"` && `finished` && `responseAll` 非空
  - **测试断言**：`result+finished+非空` → true；`heartbeat` / `tool` / `plan` / `agent_stream` / `stream_settle` / `follow_idle` / `follow_pending` → false；`result` 但 `finished=false` → false；`result+finished` 但空串 → false

- [ ] T024 [P] [US5] `ChannelUrlPolicy.java` + `ChannelUrlPolicyTest.java`
  - `toClickableUrl(rawUrl, requestId, fileName)` + `isUnreachable(url)`
  - 规则见 `contracts/outbound-dispatch-contract.md` §9.3
  - **测试断言**：
    - 配了 `publicBaseUrl` + 参数齐全 → 重建为 `{base}/v1/file_tool/preview/{reqId}/{fileName}`
    - 配了 `publicBaseUrl` 但缺参数 → 回退
    - 未配 + 公网 URL → 原样透传
    - 未配 + `127.0.0.1` / `localhost` / `10.*` / `172.16.*` / `192.168.*` / `cute-tool` / 相对路径 → 返回空串
    - `https://example.com/127.0.0.1` → **可达**（不能误判）
    - 中文文件名 → URL 编码正确

- [ ] T025 [P] [US5] `ChannelAttachmentFormatter.java` + `ChannelAttachmentFormatterTest.java`
  - 规则见 `contracts/outbound-dispatch-contract.md` §9.2（F1-F7）
  - **测试断言**：有链接格式、无链接格式（「（当前环境文件链接不可用）」）、空列表不输出段落、文件名为空跳过

- [ ] T026 [P] [US2] `MarkdownToPlainText.java` + `MarkdownToPlainTextTest.java`
  - 规则见 `plan.md` D7
  - **测试断言**：`## 标题` 去掉井号加空行；`**粗体**` 去标记；`- 列表` 保留；表格转 `列: 值`；` ```代码块``` ` **原样保留**（含 `#` 和 `*`）；`[文字](url)` → `文字 url`

- [ ] T027 [P] [US2] `TextChunker.java` + `TextChunkerTest.java`
  - 4000 字符上限，按代码块边界切，每块带 `(n/N)`
  - **测试断言**：短文本不切；超长切多块且总长不丢内容；代码块内切分时正确闭合/重开 fence；序号格式正确

**Checkpoint**: `mvn -q compile` 通过；7 个纯函数测试全绿；迁移在 dev 库成功。**可以开始 Phase 2。**

---

## Phase 2: 单 bot 出站（不依赖 WS）

**Purpose**: 先打通「agent 输出 → QQ」这一半，用硬编码凭证验证协议正确性

- [ ] T030 [US2] `QqBotTokenService.java`（`channel-infrastructure/qqbot/`）
  - `POST https://bots.qq.com/app/getAppAccessToken`
  - 缓存 token，提前 60 秒刷新
  - **验证**：单测 mock HTTP，断言缓存命中时不重复请求

- [ ] T031 [US2] `QqBotRestClient.java`
  - `POST /v2/users/{openid}/messages`（C2C）
  - `POST /v2/groups/{group_openid}/messages`（GROUP）
  - `msg_seq` 用 `ConcurrentHashMap<String, AtomicInteger>` **递增**（修正 Hermes 的随机 XOR 缺陷）
  - 错误处理：401 清 token 重试一次；429 按 `Retry-After` 退避；4xx 不重试；5xx 退避重试 2 次
  - **验证**：单测覆盖 401/429/4xx/5xx 四条分支

- [ ] T032 [US2] `QqBotAdapter.java`（implements `ChannelAdapter`）
  - `pushText(target, text)`：调 `QqBotRestClient`
  - 内部按 `ReplyWindow` 决定是否带 `msg_id`
  - 内部调 `TextChunker` 切块（**adapter 负责切块，调用方不感知**）
  - 内部调 `MarkdownToPlainText` 转换
  - **契约不变量**：不抛异常（C1）、不阻塞超 10 秒（C2）、不截断（C3）
  - **验证**：单测 mock RestClient，断言超长文本被切成多块

- [ ] T033 [US2] `ChannelReplyRegistry.java`（`channel-case/`）
  - `ConcurrentHashMap<String, Entry>`，`Entry = (ChannelTarget, Instant expiresAt)`
  - `track(requestId, target)` / `lookup(requestId)`
  - TTL = `ReplyWindow.ttl * 2`，定时清理（`ScheduledExecutorService`，60 秒一次）
  - 上限 10000，超限按 `expiresAt` 最旧淘汰
  - **验证**：单测断言过期项被清理、超限淘汰最旧

- [ ] T034 [US2] `ChannelFrameAggregator.java`（implements `AgentSessionStream`）
  - `send(payload)`：过滤 → `AtomicBoolean` 保证只发一次 → 组装 → `adapter.pushText`
  - `complete()`：空实现
  - `completeWithError(t)`：发「处理失败：xxx」
  - `isAborted()`：**恒返回 false**（否则会被 projection 摘除，见 `contracts/outbound-dispatch-contract.md` §3.1）
  - **验证**：单测断言重复帧只发一次、`isAborted` 恒 false、错误帧会出站

- [ ] T035 [US2] `ChannelObserverAttacher.java`（`channel-case/`）
  - `attach(sessionId, requestId, target)`
  - `sessionProjectionRegistry.listLive(sessionId)` 非空 → `addDownstream(aggregator, 0L)`
  - 为空 → `ledgerFallback(requestId, target)`
  - 挂载异常 catch → 降级 ledger，**不向上抛**
  - **验证**：单测 mock registry 返回空/非空，断言走对分支

- [ ] T036 [US2] `ledgerFallback` 实现（在 T035 内）
  - `queryRunByRequestId` → 非终态则 return
  - `finalSummaryText` 非空 → `pushText`
  - `queryArtifactsByRunId` → 筛 `output` + `visible` → 拼附件段落
  - **验证**：单测 mock ledger，断言终态 run 会出站、非终态不出站

**Checkpoint（Phase 2 验收）**：
1. 在 `application-dev.yml` 临时硬编码 `appId` / `appSecret` / 目标 `openid`
2. 在 Web UI 发起一轮对话
3. 手动构造 `ChannelTarget` 并调 `ChannelObserverAttacher.attach(...)`
4. **QQ 收到与 Web UI 同款的回复**

---

## Phase 3: 单 bot 入站

**Purpose**: 打通「QQ → agent」，完成双向聊天闭环

- [ ] T040 [US2] `QqBotWsClient.java`（`channel-infrastructure/qqbot/`）
  - 用 `StandardWebSocketClient`（`spring-boot-starter-websocket` 已依赖）
  - 流程：`GET /gateway` → 建连 → `op 10 Hello` → `op 2 Identify`（intents `3373547776`）→ `op 0 READY` → 心跳（interval × 0.8）
  - `op 7 Reconnect` / 连接异常 → 退避重连（`reconnect-backoff-seconds`）
  - `op 6 Resume` 带 `session_id` + `last_seq`
  - **验证**：日志出现 `Identify sent` → `Ready` → `Connected`

- [ ] T041 [US2] `QqBotWsClient` 事件分发
  - `C2C_MESSAGE_CREATE` → `chatType=C2C`，`targetId=author.user_openid`
  - `GROUP_AT_MESSAGE_CREATE` → `chatType=GROUP`，`targetId=d.group_openid`，`platformUserId=author.member_openid`
  - 其他事件类型忽略
  - **若 T002 确认 content 含 @ 前缀**：在此剥离
  - **验证**：单测喂原始 payload，断言构造出正确的 `ChannelInboundEvent`

- [ ] T042 [US2] `msg_id` 去重
  - `LinkedHashMap` LRU，窗口 300 秒 / 容量 1000
  - **验证**：单测同一 `msg_id` 第二次到达时被丢弃

- [ ] T043 [US1] `ChannelIdentityRepository.java`（`channel-infrastructure/`）
  - `findOrCreate(bindingId, platform, platformUserId)`
  - `user_id` 生成：`ch_{bindingId}_{sha256(platformUserId) 前 16 位}`
  - **验证**：单测断言同一输入两次调用返回同一 userId

- [ ] T044 [US1] `IAiAgentChannelIdentityDao` + `AiAgentChannelIdentityPO` + Mapper XML
  - XML 放 `Cute-agent-app/src/main/resources/mybatis/mapper/`
  - **验证**：`mvn -pl Cute-agent-app test -Dtest=...` 或手工 SQL 验证

- [ ] T045 [US2] `ChannelInboundDispatchService.java`（`channel-case/`）
  - 顺序：`resetSessionVars` → `identityService.resolve` → `UserRequestContext.bind` → `ChannelSessionKey.of` → `replyRegistry.track` → `submitAgentQuery` → `launchBySession` → `observerAttacher.attach` → `finally` 恢复 ThreadLocal
  - `GptQueryCommand`：`deepThink=0`（**强制 REACT，杜绝 plan approval**）、`requestId = "im-" + UUID`
  - 捕获 `AgentConcurrentRunException` → 回「上一条还在处理中」
  - **验证**：单测 mock 全部依赖，断言调用顺序与 `UserRequestContext` 的 bind/restore

- [ ] T046 [US2] HITL 与 Web UI 专属工具裁剪
  - 在 `ChannelInboundDispatchService` 构造 `GptQueryCommand` 时传入 disabled toolsets
  - 列表：`askuser` / `plan` / `desktop_control` / `browser` / `canvas` / `genui`
  - **参考**：`cron/scheduler.py:169` 的 `_resolve_cron_disabled_toolsets` 模式
  - **验证**：让 agent 做「删除 /tmp 下所有文件」，确认不挂起等待确认

- [ ] T047 [US2] `ChannelAutoConfiguration.java`（`Cute-agent-app/src/main/java/org/wwz/ai/config/channel/`）
  - `@ConditionalOnProperty(prefix = "cute.channel", name = "enabled", havingValue = "true")`
  - **必须加** `@MapperScan("org.wwz.ai.infrastructure.channel.dao")`（`Application.java:18` 只扫 `org.wwz.ai.infrastructure.dao`）
  - **验证**：启动日志出现 channel bean 注册；`cute.channel.enabled=false` 时全部不注册

- [ ] T048 [US2] `application-dev.yml` 加配置块
  - 见 `quickstart.md` §2
  - **验证**：启动不报错

**Checkpoint（Phase 3 验收 = 里程碑 1）**：
1. QQ 私聊发「你好」→ 收到回复（SC-002）
2. 连发 3 条 → 同一 `session_id`，第 3 条能引用第 1 条（SC-003）
3. 群内两个用户 @ → 两个 `session_id`，上下文不串（SC-004）
4. 数据库：`SELECT session_id, user_id FROM ai_agent_dialogue_session WHERE session_id LIKE 'qq_%'`

---

## Phase 4: 产物链接 + Markdown

- [ ] T050 [P] [US5] `ChannelArtifactResolver.java`（`channel-case/`）
  - `resolve(requestId)` → `List<ChannelAttachmentRef>`
  - 筛 `artifactRole=output` + `visibility=visible`
  - 用 `ChannelUrlPolicy.toClickableUrl(previewUrl, requestId, fileName)`
  - **不过滤** `clickableUrl` 为空的行（要展示文件名）
  - **验证**：单测 mock ledger，断言筛对字段、调对 policy

- [ ] T051 [US5] `ChannelFrameAggregator` 接入附件
  - 文本投递成功后追加附件段落（FR-016）
  - 同步查一次；查不到则 500ms 后异步补发（只发附件段落）
  - **验证**：单测断言文本失败时不发附件

- [ ] T052 [US2] `QqBotAdapter` 接入 `MarkdownToPlainText` + `TextChunker`
  - 顺序：Markdown 转换 → 切块 → 逐块发送
  - **验证**：单测断言转换后再切块（不是先切再转）

**Checkpoint（Phase 4 验收）**：
1. agent 生成 md 报告 → QQ 消息含可点链接（SC-008）
2. 本地开发 → 不出现 `127.0.0.1` 链接（SC-009）
3. 超长回复 → 多条 + `(1/3)` 序号，内容完整
4. Markdown 转换正确（代码块原样）

---

## Phase 5: 绑定 API + 扫码

- [ ] T060 [US1] `QqBotCrypto.java`（`channel-infrastructure/qqbot/`）
  - `generateBindKey()`：`base64(random 32 bytes)`
  - `decryptSecret(encrypted, key)`：AES-256-GCM，密文布局 `IV(12B) ‖ ciphertext ‖ Tag(16B)`
  - **参考**：`hermes-agent/gateway/platforms/qqbot/crypto.py:19-45`
  - **验证**：单测用已知 IV/密文/密钥断言解密结果

- [ ] T061 [US1] `QqBotOnboardClient.java`
  - `POST https://q.qq.com/lite/create_bind_task` → `task_id`
  - `POST https://q.qq.com/lite/poll_bind_result` → `(status, appId, encryptedSecret, userOpenid)`
  - `buildQrUrl(taskId)` → `https://q.qq.com/qqbot/openclaw/connect.html?task_id={}&_wv=2&source={}`（`source` 值按 T004 结论）
  - **验证**：单测 mock HTTP

- [ ] T062 [US1] `ChannelBindingQrService.java`（`channel-case/`）
  - 内存任务表 `ConcurrentHashMap<taskId, QrTask>`
  - 每 2 秒轮询，总超时 600 秒，`EXPIRED` 重建最多 3 次
  - 任务内存保留 10 分钟后清理
  - 幂等：已有进行中的任务时返回同一 `taskId`
  - **验证**：单测 mock onboard client，断言状态流转与超时

- [ ] T063 [US1] `ChannelBindingApplicationService.java`（`channel-case/`）
  - `mine(ownerUserId)` / `createQr(ownerUserId)` / `pollQr(taskId)` / `retry(bindingId, ownerUserId)` / `unbind(bindingId, ownerUserId)` / `listSessions(bindingId, ownerUserId)`
  - 前置校验：已绑定拒绝、全局上限拒绝、owner 校验
  - **验证**：单测覆盖全部拒绝分支

- [ ] T064 [US1] `IAiAgentChannelBindingDao` + `AiAgentChannelBindingPO` + Mapper XML
  - **验证**：手工 SQL 验证增删改查

- [ ] T065 [US1] `ChannelBindingController.java`（`channel-trigger/`）
  - 6 个端点，见 `contracts/binding-api-contract.md` §1
  - 全部从 `UserRequestContext.currentUserId()` 取身份（**不信任请求体**）
  - 响应体**不含 `app_secret`**
  - **验证**：`curl` 逐个打，断言响应结构与契约一致

- [ ] T066 [US1] `ChannelAppIdLock.java`（`channel-trigger/`）
  - `~/.cute-agent/locks/qq_{app_id}.lock` 上 `FileLock.tryLock()`
  - 拿不到 → 绑定置 `ERROR`，`last_error = "appId 已被另一个进程占用"`
  - **验证**：单测同一进程内两次获取，第二次失败

**Checkpoint（Phase 5 验收）**：用 `curl` 走完 生成二维码 → 扫码 → 状态变 `ACTIVE`（此时连接还没起，`ACTIVE` 由 Phase 6 负责）

---

## Phase 6: 动态连接管理

**Purpose**: 把 Phase 2-3 的硬编码单 bot 改成从 binding 动态起停

- [ ] T070 [US1] `QqBotConnectionManager.java`（`channel-trigger/`）
  - `ConcurrentHashMap<Long bindingId, QqBotWsClient>`
  - `startConnection(binding)` / `stopConnection(bindingId)` / `retry(bindingId)`
  - 每个连接的 `QqBotAdapter` 用该 binding 的 `appId`/`appSecret`
  - **验证**：单测 mock WS client，断言起停与 map 状态

- [ ] T071 [US1] 绑定成功 → 起连接
  - `ChannelBindingApplicationService.pollQr` 在 `COMPLETED` 后异步调 `connectionManager.startConnection`
  - 成功 → `status=ACTIVE` + `connected_at`
  - 失败 → `status=ERROR` + `last_error`
  - **验证**：手工走一遍扫码，观察状态流转

- [ ] T072 [US1] 解绑 → 停连接
  - `unbind` 先 `stopConnection`（5 秒超时）再置 `DISABLED`
  - **验证**：解绑后 QQ 发消息无回复

- [ ] T073 [US1] 启动恢复
  - `@EventListener(ApplicationReadyEvent.class)` → 查所有 `ACTIVE` 绑定 → **并发**起连接
  - **必须异步**（10 个绑定串行会拖慢启动）
  - **验证**：重启应用，60 秒内日志出现 `loaded N active bindings` + `binding N → ACTIVE`（SC-011）

- [ ] T074 [US1] 把 Phase 2-3 的硬编码配置改为从 binding 读取
  - `QqBotWsClient` 构造参数改为 `(bindingId, appId, appSecret)`
  - `ChannelInboundDispatchService` 从 `ChannelInboundEvent.bindingId` 取 binding
  - **验证**：删掉 `application-dev.yml` 里的硬编码 appId，功能仍正常

- [ ] T075 [US1] 连接失败达上限 → `ERROR`
  - `max-reconnect-attempts` 后停止重连并置 `ERROR`
  - **验证**：用错误 secret 绑定，观察最终状态

**Checkpoint（Phase 6 验收）**：
1. 绑定后 bot 上线，QQ 能收到回复
2. 重启应用后自动恢复（SC-011）
3. 解绑后 bot 下线
4. 两个进程跑同一 appId → 第二个置 `ERROR`

---

## Phase 7: owner 查看权限

**Purpose**: 破例改核心层，让 owner 能看到自己 bot 下的所有会话

- [ ] T080 [US4] `binding_id` 写入会话
  - 在 `ChannelInboundDispatchService` 调 `submitAgentQuery` 前，把 `bindingId` 传给下游
  - **实现方式待定**（这是本 Phase 最大的技术风险）：
    - 选项 1：`GptQueryCommand` 加 `bindingId` 字段 → `AgentExecutionCommandMapper` 透传 → `AgentExecutionCommand` 加字段 → `ensureSessionAccessible` 里写
    - 选项 2：channel 侧在 `submitAgentQuery` **之前**直接调 `executionLedgerWriteRepository.upsertSession(...)` 写入 `binding_id`
  - **建议选项 2**：不侵入 case/domain 的 command 链路，channel 侧直接写库
  - **验证**：QQ 发消息后，`SELECT binding_id FROM ai_agent_dialogue_session WHERE session_id='qq_c2c_xxx'` 非空

- [ ] T081 [US4] `DialogueSession` 实体加 `bindingId` 字段
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/entity/DialogueSession.java`
  - **验证**：`mvn -q compile` 通过

- [ ] T082 [US4] `IExecutionLedgerReadRepository` 加 `querySessionsByBindingId(Long, int)`
  - `Cute-agent-domain/.../ledger/IExecutionLedgerReadRepository.java`
  - 实现：`ExecutionLedgerReadRepository` + Mapper XML
  - **验证**：手工 SQL 验证返回正确

- [ ] T083 [US4] `ConversationSessionAuthorizationService` 加 owner 分支
  - `Cute-agent-case/.../authorization/ConversationSessionAuthorizationService.java`
  - 逻辑见 `contracts/binding-api-contract.md` §8
  - **不变量**：`binding_id == null` 时走原路径，**零行为变化**
  - **验证**：
    - 单测：`binding_id=null` 的会话行为与改动前一致
    - 单测：owner 访问自己 binding 的会话放行
    - 单测：非 owner 访问被拒
    - **回归**：现有 `ConversationSessionAuthorizationService` 相关测试全绿

- [ ] T084 [US4] `ChannelOwnerQueryService.java`（`channel-case/`）
  - `listSessions(bindingId, ownerUserId, limit)`
  - 校验 owner → 调 `querySessionsByBindingId`
  - **不返回** openid / 昵称（`binding-api-contract.md` §7）
  - **验证**：单测 mock 仓储

**Checkpoint（Phase 7 验收 = SC-010）**：
1. A 绑 bot → B 私聊 → A 在 Web UI 看到该会话
2. A 点进去能看到完整对话
3. C（未绑定）看不到任何会话
4. **回归**：Web UI 原生会话的授权行为不变

---

## Phase 8: 前端

- [ ] T090 [US1] `ui/src/services/channel.ts`
  - 6 个方法，见 `binding-api-contract.md` §9
  - **验证**：`npx tsc --noEmit` 通过

- [ ] T091 [US1] `ui/src/pages/Home/sidebarViews.ts` 加 `'channels'`
  - 枚举加一项 + 显示名「机器人管理」
  - **验证**：侧边栏出现新入口

- [ ] T092 [US1] `ui/src/pages/Home/index.tsx` 加渲染分支
  - `:1276` 的 switch 加 `case 'channels': return <ChannelAdmin />`
  - **验证**：点击侧边栏能切换

- [ ] T093 [US1] `ui/src/pages/ChannelAdmin/QrBindDialog.tsx`
  - 展示二维码（用 `qrcode` 或 `<img>` 加载 QR 服务）
  - 轮询 `pollQr`，**三种情况必须停止**：`COMPLETED` / `EXPIRED` / 客户端超时 600s / 弹层关闭
  - **验证**：手动测试轮询停止时机

- [ ] T094 [US1] `ui/src/pages/ChannelAdmin/useChannelBindings.ts`
  - 状态管理（绑定信息、扫码任务、会话列表）
  - **验证**：`npx vitest run` 覆盖状态转换

- [ ] T095 [US4] `ui/src/pages/ChannelAdmin/index.tsx`
  - 布局见 `binding-api-contract.md` §9
  - 状态色：`ACTIVE` 绿 / `ERROR` 红 / `PENDING` 黄 / `DISABLED` 灰
  - 「查看会话」展开会话列表
  - **验证**：浏览器走完整流程

- [ ] T096 [US1] 解绑提示文案
  - 「历史会话仍可在 Web UI 查看，但 QQ 侧无法再接续之前的对话（openid 随 bot 变化）」
  - **验证**：文案出现

**Checkpoint（Phase 8 验收 = SC-001）**：浏览器走完 点绑定 → 扫码 → 显示已连接，30 秒内完成

---

## Phase 9: Polish

- [ ] T100 [US1] `ERROR` 状态的重试按钮接入 `POST /api/channel/binding/{id}/retry`
- [ ] T101 [US1] 绑定上限提示（`globalBindingCount` / `maxBindings`）
- [ ] T102 [P] 配置项注释（`application-dev.yml` 每个键加说明）
- [ ] T103 [P] 日志脱敏检查：全仓搜 `app_secret` / `appSecret`，确认无打印
- [ ] T104 全量回归：`mvn test -pl Cute-agent-app -am -DskipTests=false`
- [ ] T105 [P] 前端回归：`cd ui && npx vitest run`
- [ ] T106 更新 `Cute-agent-trigger/CLAUDE.md` 的过期引用（`:67` 的 `AgentTaskJob` 已删除，与本次无关但顺手修）
- [ ] T107 [P] 更新 `Cute-agent-app/CLAUDE.md` 加 channel 模块说明

**Checkpoint（最终验收）**：SC-001 到 SC-012 全部通过

---

## 依赖关系图

```
Phase 0 (协议验证) ──阻塞──> Phase 3 (入站)
                            Phase 5 (扫码)

Phase 1 (Schema+纯函数) ──> Phase 2 (出站) ──> Phase 3 (入站) ──> 【里程碑 1】
                                                                    │
Phase 4 (产物+Markdown) ───────────────────────────────────────────┤
                                                                    ▼
                                              Phase 5 (绑定API) ──> Phase 6 (动态连接)
                                                                    │
                                              Phase 7 (owner权限) ──┤
                                                                    ▼
                                                          Phase 8 (前端) ──> Phase 9 (Polish)
```

**可并行的分支**：
- Phase 1 与 Phase 0 并行（纯函数不依赖协议）
- Phase 4 可在 Phase 3 之后与 Phase 5 并行
- Phase 7 可在 Phase 6 之后与 Phase 8 并行（前端不依赖 owner 权限）

**建议的提交粒度**：
| 提交 | 内容 |
|---|---|
| 1 | Phase 1（schema + 模块骨架 + 7 个纯函数） |
| 2 | Phase 2（出站，硬编码凭证） |
| 3 | Phase 3（入站，硬编码凭证）← **里程碑 1，可发布** |
| 4 | Phase 4（产物 + Markdown） |
| 5 | Phase 5 + 6（绑定 API + 动态连接） |
| 6 | Phase 7（owner 权限，含核心层改动） |
| 7 | Phase 8 + 9（前端 + Polish） |

---

## 风险最高的三个任务

| 任务 | 风险 | 缓解 |
|---|---|---|
| **T080**（`binding_id` 写入方式） | 侵入 case/domain 的 command 链路 | 优先用「channel 侧直接写库」（选项 2），不改 `AgentExecutionCommand` |
| **T083**（授权服务 owner 分支） | 可能影响 Web UI 会话访问 | `binding_id=null` 走原路径；改前先跑现有授权测试记录基线 |
| **T073**（启动恢复并发） | 10 个绑定串行会拖慢启动 | 用 `CompletableFuture.allOf` + 独立线程池；单个失败不影响其他 |

---

## Phase 0 之后必须回填的内容

T002 / T003 / T004 / T005 的结论必须写回：
- `research.md` §11 的 R1 / R2 / R4 / R5 行（把「待确认」改成实际结论）
- `application-dev.yml` 的 `reply-window-seconds`（按 T003 结论填）
- `QqBotOnboardClient.buildQrUrl` 的 `source` 参数（按 T004 结论决定）
- `QqBotWsClient` 是否实现 @ 前缀剥离（按 T002 结论决定）
