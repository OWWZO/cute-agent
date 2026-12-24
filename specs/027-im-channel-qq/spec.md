# Feature Specification: QQ 渠道接入（多租户 SaaS 版）

**Feature Branch**: `027-im-channel-qq`
**Created**: 2026-10-26
**Status**: Draft
**Input**: User description: "按 Hermes 的平台集成设计，移植到 Cute-agent。先做 QQ。双向聊天。这是一个 Agent 的 SaaS 服务，每个用户能在前端注册并绑定属于自己的机器人，一对一模型。"

## Existing System Context *(mandatory for brownfield features)*

- **Affected Modules**: 渠道能力落在各现有模块的 `channel/` 子包——`Cute-agent-domain`（model / policy / port + **ledger 仓储接口加 binding 维度**）、`Cute-agent-case`（inbound / outbound / binding + **授权服务加 owner 分支**）、`Cute-agent-infrastructure`（QQ 协议 + 连接生命周期 + DAO + 仓储）、`Cute-agent-trigger`（HTTP 端点）、`Cute-agent-types`（`ChannelProperties`）；`Cute-agent-app`（装配、schema 迁移、配置）；`ui/`（**新增机器人管理页**）。
  > 最初设计为独立 `Cute-agent-channel` 五模块，2026-10-27 按用户要求合并回现有分层（见 `plan.md` Structure Decision）。
- **Existing Capabilities to Reuse**:
  - `IGptQueryApplicationService.submitAgentQuery` —— 入站编排的唯一 seam
  - `AgentStreamProjection.addDownstream(stream, lastEventSeq)` —— 公开观察者挂载点，与 SSE 并列
  - `SessionProjectionRegistry.listLive(sessionId)` —— 按会话取活投影
  - `IExecutionLedgerReadRepository.queryRunByRequestId` / `queryArtifactsByRunId` —— 终态与产物兜底
  - `UserRequestContext` + `AgentExecutorSupport.TaskContextSnapshot` —— 身份跨线程传递
  - `IAuthApplicationService` / `user_account` —— 已注册用户体系（JWT + refresh cookie）
  - `ui/src/pages/Home/sidebarViews.ts` 枚举驱动的侧边栏视图
  - `spring-boot-starter-websocket` 的 `StandardWebSocketClient`（客户端）
  - Hermes 的 QQ 扫码绑定协议（`gateway/platforms/qqbot/onboard.py` 220 行，纯协议逻辑可直接翻译）
- **Out of Scope**:
  - **定时任务（cron）与主动消息推送** —— 项目当前无任何调度器（`@Scheduled` 零命中，`AgentTaskJob` 已于 `1cb151f0` 删除）
  - **被动窗口的实测标定** —— TTL 作为配置项暴露，默认 300 秒待实测
  - **消息频次/额度限制** —— 用户决策：不限制，接受成本风险
  - **原生文件/图片消息上传** —— 产物只以「文件名 + 可点击链接」文本投递
  - **群聊里的非 owner 区分** —— 群里任何人 @ 都能用，不区分 owner
  - Telegram / 飞书 / 钉钉 / 企业微信
  - 文件入站、语音转写、guild（频道）完整能力
  - **访客列表页** —— 只显示会话列表，不单独列访客
  - `cute-tool/`、`adapter-host/` 改动
- **Current Constraints**:
  - DDD 分层：渠道规则在 `channel-domain`（零 Spring 依赖），编排在 `channel-case`，协议实现在 `channel-infrastructure`，生命周期在 `channel-trigger`
  - **项目是单实例内存架构**：`ActiveAgentRunRegistry` / `AgentRunLaunchGate` / `AgentSessionStreamHub` / `SessionProjectionRegistry` / `SessionEventClock` 全是 JVM 内 `ConcurrentHashMap`，无任何分布式锁
  - `session_id` 列为 `VARCHAR(64)`，QQ openid 32 位，群聊拼接后 74 字符 —— **必须加宽到 128**
  - `UserRequestContext` 是 ThreadLocal，IM 入站必须显式 bind
  - QQ 私聊收 `C2C_MESSAGE_CREATE`，群聊只收 `GROUP_AT_MESSAGE_CREATE`（必须 @ 机器人）
  - QQ 出站带 `msg_id` 才是被动回复；无 `msg_id` 是主动消息（需单独权限）
  - **`msg_type=2`（markdown）仅在频道可用**，C2C 与群聊只能用 `msg_type=0` 纯文本

## Clarifications

### Session 2026-10-26

- Q: 会话键超长如何处理？ → A: 加宽 `session_id` 列到 `VARCHAR(128)`，不做哈希压缩。
- Q: 出站挂载点？ → A: **`AgentStreamProjection.addDownstream`**，不用复合 EventBus（Hub 的 `Conn` 强绑 `SseEmitter`，IM 帧会被静默丢弃；且会影响 case 层 5 处注入解析）。
- Q: run 在 IM 挂载前已结束？ → A: 走 ledger 兜底（`queryRunByRequestId` + `queryArtifactsByRunId`），对齐 Hermes 的 live-adapter / standalone 双路径。
- Q: 产物链接如何保证可点？ → A: **默认透传**。生产环境 `FILE_SERVER_URL` 已是公网域名（`docker-compose.yml:37`），DB 里的 `preview_url` 直接可点；仅配置 `public-base-url` 时按 `requestId + fileName` 重建。
- Q: 本地开发产物链接不可达？ → A: 降级为只显示文件名，**不贴死链**。
- Q: 谁能用机器人？ → A: **任何 QQ 用户都能用**，自动建内部身份（bot 是公共助手）。
- Q: 群聊要不要？ → A: **要**，群里任何人 @ 都能用，不区分 owner。
- Q: 要不要限流？ → A: **不限制**，接受成本风险。
- Q: owner 能否看别人的会话？ → A: **能**，完整实现（列表 + 内容），为此**破例改动 ledger 表与授权服务**。
- Q: `AppSecret` 怎么存？ → A: **明文**。风险已知：能读该表即可接管对应用户的 bot。
- Q: 绑定入口在哪？ → A: 前端**独立的「机器人管理」页面**（侧边栏新入口），不是对话中的 HITL。
- Q: 绑定方式？ → A: **QQ 扫码创建**（复用 Hermes 的 `create_bind_task` / `poll_bind_result` 协议）。
- Q: 全局连接上限？ → A: **10**，配置项 `max-bindings`。
- Q: agent 运行时 HITL？ → A: **全砍**（askuser / plan / desktop / 执行审批），IM 里等待用户输入会永久挂起。
- Q: agent 遇歧义怎么办？ → A: 回复「请提供更多信息」，不执行。
- Q: Web UI 专属工具？ → A: **全部禁用**（browser / canvas_publish / emit_ui_*），用 toolset 配置裁剪。
- Q: 身份 `user_id` 规则？ → A: `ch_{bindingId}_{platformUserId 的哈希}`，确定性可反查。
- Q: 解绑后旧会话？ → A: 保留 + 提示「历史会话仍可在 Web UI 查看，但 QQ 侧接不上」。
- Q: 身份表清理？ → A: 永久保留（一行几十字节，项目无调度器）。

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 用户绑定自己的 QQ 机器人（Priority: P1）🎯 MVP 前置

注册用户在 Web UI 的「机器人管理」页扫码创建并绑定一个 QQ 机器人。绑定成功后该 bot 上线，可接收 QQ 消息。

**Why this priority**: 没有绑定就没有一切。这是多租户形态的入口。

**Independent Test**: 注册一个新账号 → 打开机器人管理页 → 点「扫码绑定」→ 用手机 QQ 扫码 → 页面显示「已连接」→ 在 QQ 里私聊该 bot 发「你好」能收到回复。

**Acceptance Scenarios**:

1. **Given** 用户已登录且未绑定任何 bot，**When** 点击「扫码绑定」，**Then** 页面显示二维码，后台开始轮询绑定结果。
2. **Given** 二维码已展示，**When** 用户用 QQ 扫码并确认，**Then** 系统拿到 `app_id` + 解密后的 `client_secret`，落库，启动 WS 连接，页面状态变为「已连接」。
3. **Given** 用户已绑定一个 bot，**When** 再次点击绑定，**Then** 提示「已绑定，请先解绑」。
4. **Given** 二维码展示后 600 秒无操作，**When** 超时，**Then** 页面提示「二维码已过期，请刷新」，可重新生成。
5. **Given** 绑定成功但 WS 连接失败，**When** 页面刷新，**Then** 状态显示「连接失败」并给出重试按钮。

---

### User Story 2 - QQ 私聊双向对话（Priority: P1）

任何 QQ 用户私聊该 bot 发消息，agent 执行后把最终答复发回。同一用户再次发言接续同一会话上下文。

**Why this priority**: 这是「双向聊天」的核心价值。

**Independent Test**: 用 QQ 私聊 bot 发「你好」→ 收到回复 → 再发「我叫小明」→ 再发「我叫什么」→ 第三轮回复能说出「小明」。

**Acceptance Scenarios**:

1. **Given** bot 已上线，**When** 陌生 QQ 用户首次私聊，**Then** 系统自动创建内部身份（`ch_{bindingId}_{hash}`）并正常回复。
2. **Given** 同一用户已完成一轮，**When** 再次发送，**Then** 复用同一 `session_id`（`qq_c2c_{openid}`），agent 能看到上一轮上下文。
3. **Given** 两个不同 QQ 用户私聊同一 bot，**When** 各自提问，**Then** 产生两个不同 `session_id`，上下文零串扰。
4. **Given** 用户发送消息时该会话存在未回答的 AskUserQuestion（历史遗留），**When** 新消息到达，**Then** 系统不抛异常，正常走新 query（HITL 已全砍）。

---

### User Story 3 - QQ 群聊 @ 机器人（Priority: P2）

群内任何成员 @ 机器人提问，机器人在群内回复。群内不同成员的会话互相隔离。

**Why this priority**: 群聊是 QQ 的主要使用场景，但受限于「必须 @」。

**Independent Test**: 两个不同 QQ 用户在同一个群先后 @ 机器人，验证产生两个不同 `session_id`，且各自回复只包含自己的上下文。

**Acceptance Scenarios**:

1. **Given** bot 在某个群，**When** 用户 A @ bot 问「我叫什么」，**Then** bot 在群内回复，`session_id` 为 `qq_group_{group_openid}_{userA_openid}`。
2. **Given** 用户 A 已完成一轮，**When** 用户 B 在同一群 @ bot 问同样问题，**Then** B 的 `session_id` 与 A 不同，B 看不到 A 的上下文。
3. **Given** 群里有人不 @ bot 发言，**When** 消息到达，**Then** 系统收不到（QQ 平台不推送），符合预期。

---

### User Story 4 - owner 查看自己 bot 的会话（Priority: P2）

绑定者在 Web UI 能看到「我的 bot」下所有会话列表，并能点进去看完整内容（包括陌生人发起的）。

**Why this priority**: SaaS 形态下 owner 需要知道自己的 bot 被怎么用；否则等于把 bot 交出去后完全失明。

**Independent Test**: 用户 A 绑 bot → 用户 B 私聊该 bot 聊两句 → A 在 Web UI 的机器人管理页看到该会话，点进去能看到 B 与 agent 的完整对话。

**Acceptance Scenarios**:

1. **Given** A 绑定了 bot 且 B 已与它对话，**When** A 打开机器人管理页，**Then** 看到 B 的会话（显示标题与时间，不显示 B 的 QQ 身份）。
2. **Given** A 点击该会话，**When** 加载详情，**Then** 能看到完整的用户消息与 agent 回复。
3. **Given** 用户 C 没有绑定任何 bot，**When** 打开机器人管理页，**Then** 看到空状态与「扫码绑定」按钮，不显示他人会话。

---

### User Story 5 - 产物以可点击链接投递（Priority: P2）

agent 生成文件时，QQ 消息正文里附上文件名与可点击的预览链接，点开即在浏览器查看（与 Web UI 点击文件名跳转同一个页面）。

**Independent Test**: 让 agent 生成一个 md 报告，验证 QQ 消息含 `https://.../tool/v1/file_tool/preview/{requestId}/{fileName}`，点击能打开预览页。

**Acceptance Scenarios**:

1. **Given** 生产环境（`preview_url` 已公网），**When** run 结束且存在 `output` + `visible` 产物，**Then** 消息正文附「📎 附件」段落，含文件名与可点击 URL。
2. **Given** 配置了 `public-base-url` 且 DB 中是内网地址，**When** 投递，**Then** 按 `requestId + fileName` 重建后投递。
3. **Given** 未配置 `public-base-url` 且地址命中私网/回环，**When** 投递，**Then** 只输出文件名与「链接不可用」提示，**不输出死链**。
4. **Given** 无产物，**When** 文本已投递，**Then** 不追加附件段落。

---

### User Story 6 - 解绑与重新绑定（Priority: P3）

用户解绑自己的 bot，或解绑后绑定另一个。

**Acceptance Scenarios**:

1. **Given** 用户已绑定，**When** 点击解绑并确认，**Then** WS 连接优雅关闭，绑定状态置 `DISABLED`，旧会话保留。
2. **Given** 解绑完成，**When** 查看提示，**Then** 明确告知「历史会话仍可在 Web UI 查看，但 QQ 侧接不上」。
3. **Given** 用户解绑后绑定新 bot，**When** 新 bot 收到消息，**Then** 从空会话开始（新 openid 对应新 session_id）。
4. **Given** 全局已绑定数达到 `max-bindings`（10），**When** 新用户尝试绑定，**Then** 硬拒绝并提示「已达上限」。

---

### Edge Cases

- **QQ WS 断线**：`op 7 Reconnect` 或连接异常按退避重连，带 `session_id` + `last_seq` 走 Resume；断线期间入站消息永久丢失（QQ 无补发队列）。
- **重复消息**：按 `msg_id` 去重（窗口 5 分钟，容量 1000）。
- **空回复**：agent 返回空字符串时不发送，run 仍正常落库。
- **并发同会话**：`activeAgentRunRegistry.begin` 抛 `AgentConcurrentRunException` 时回「上一条还在处理中」，不排队。
- **超长回复**：QQ 单条 4000 字符，按代码块边界切块分条发送，每条带 `(1/3)` 指示，**不截断**。
- **Markdown**：QQ 纯文本不渲染，转成简化纯文本（标题加空行、保留 `-` 列表、表格转对齐文本、去掉 `**` 与反引号），**代码块内容原样保留**。
- **多实例部署**：项目本就是单实例内存架构；`QqBotConnectionManager` 用本地文件锁防止两个进程用同一 appId 双连。
- **应用重启**：从 DB 加载所有 `ACTIVE` 绑定，并发起连接。

## Requirements *(mandatory)*

### Functional Requirements

- **FR-001**: 系统 MUST 通过 QQ 官方 Bot API v2 WebSocket 长连接接收 `C2C_MESSAGE_CREATE` 与 `GROUP_AT_MESSAGE_CREATE`。
- **FR-002**: 系统 MUST 用确定性规则从 `(chatType, targetId, userOpenid)` 生成 `session_id`，同一三元组永远映射到同一会话。
- **FR-003**: 系统 MUST 在调用 `submitAgentQuery` 前 `UserRequestContext.bind(userId)`，结束后恢复。
- **FR-004**: 系统 MUST 支持用户在 Web UI 通过扫码创建并绑定自己的 QQ 机器人；绑定数据落 `ai_agent_channel_binding`。
- **FR-005**: 系统 MUST 为首次出现的 QQ 用户自动创建内部身份（`ch_{bindingId}_{hash}`），无需人工审批。
- **FR-006**: 系统 MUST 在 `submitAgentQuery` 后通过 `SessionProjectionRegistry` 取活投影并 `addDownstream` 挂载 IM 观察者。
- **FR-007**: 系统 MUST 在投影已关闭时走 ledger 兜底（读 `finalSummaryText`）。
- **FR-008**: 系统 MUST 只把 `packageType=result` 且 `finished=true` 的帧转为出站消息。
- **FR-009**: 系统 MUST 在出站时优先带 `msg_id`（被动回复）；超窗口时记录 WARN 并仍尝试发送。
- **FR-010**: 系统 MUST 按平台上限切块长回复，不得截断；每块带 `(n/N)` 序号。
- **FR-011**: 系统 MUST 把 Markdown 转为简化纯文本（保留代码块原样、保留列表符号、表格转对齐文本、去掉强调符号）。
- **FR-012**: 系统 MUST 按 `msg_id` 去重入站消息。
- **FR-013**: 系统 MUST 把 `session_id` 列加宽至 `VARCHAR(128)`，覆盖所有承载 agent session 的表。
- **FR-014**: 系统 MUST 在投递产物时应用「透传优先 / 配置后重建」规则。
- **FR-015**: 系统 MUST NOT 投递指向回环/私网地址的产物链接；命中时降级为「文件名 + 链接不可用」。
- **FR-016**: 系统 MUST 在文本投递成功后才追加产物段落。
- **FR-017**: 系统 MUST 在 IM 渠道禁用全部 HITL 工具（askuser / plan / desktop / 执行审批）与 Web UI 专属工具（browser / canvas_publish / emit_ui_*），通过 toolset 配置裁剪。
- **FR-018**: 系统 MUST 维护 `ai_agent_channel_binding` 的绑定状态机：`PENDING` → `ACTIVE` / `ERROR` → `DISABLED`。
- **FR-019**: 系统 MUST 在全局绑定数达 `max-bindings` 时拒绝新绑定。
- **FR-020**: 系统 MUST 支持 owner 在 Web UI 查看自己 binding 下所有会话列表与详情（含陌生人的会话）。
- **FR-021**: 系统 MUST 在 `ai_agent_dialogue_session` 增加 `binding_id` 列，使会话可归属到具体 bot。
- **FR-022**: 系统 MUST 支持解绑，解绑时优雅关闭 WS 连接并保留历史会话。
- **FR-023**: 系统 MUST 在应用启动时从 DB 加载所有 `ACTIVE` 绑定并发起连接。
- **FR-024**: 系统 MUST 用本地文件锁防止两个进程用同一 `app_id` 同时连接。

### Key Entities

- **ChannelBinding**：用户与 bot 的绑定关系（`owner_user_id` / `app_id` / `app_secret` 明文 / `status`）
- **ChannelIdentity**：QQ 用户到内部身份的映射（`binding_id` / `platform_user_id` / `user_id`）
- **ChannelInboundEvent**：归一化入站消息
- **ChannelTarget**：出站目标（`chatType` / `targetId` / `lastMsgId` / `receivedAt`）
- **ChannelSessionKey**：确定性会话键生成器（纯函数）
- **ReplyWindow**：被动回复窗口判定
- **ChannelUrlPolicy**：产物链接对外地址策略（纯函数）
- **ChannelAttachmentRef**：出站附件引用（`fileName` + `clickableUrl`）

## Success Criteria *(mandatory)*

- **SC-001**: 扫码绑定全流程（点按钮 → 扫码 → 显示已连接）在 30 秒内完成（不含用户扫码耗时）。
- **SC-002**: QQ 私聊发一句话到收到回复，端到端 p50 < 5 秒（不含 agent 的 LLM 耗时）。
- **SC-003**: 同一用户连续 10 轮对话，`session_id` 稳定，第 10 轮能引用第 1 轮内容。
- **SC-004**: 两个不同 QQ 用户在同一群 @ 机器人，产生 2 个不同 `session_id`，上下文零串扰。
- **SC-005**: 加宽列迁移在现有数据上零失败，`mvn test -pl Cute-agent-app -am -DskipTests=false` 全绿。
- **SC-006**: QQ 侧回复与 Web UI 侧看到的内容一致。
- **SC-007**: WS 断线后 60 秒内自动重连并恢复收发。
- **SC-008**: 生产环境下产物链接点击后能直接打开浏览器预览页，不出现死链。
- **SC-009**: 本地开发环境下不出现 `127.0.0.1` / `localhost` 形式的产物链接。
- **SC-010**: owner 能在 Web UI 看到陌生人与其 bot 的完整对话，且陌生人看不到 owner 的其他会话。
- **SC-011**: 应用重启后所有 `ACTIVE` 绑定在 60 秒内恢复连接。
- **SC-012**: IM 渠道的 agent 不出现「等待用户确认」的挂起状态（HITL 工具已裁剪）。
