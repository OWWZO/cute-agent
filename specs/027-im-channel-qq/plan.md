# Implementation Plan: QQ 渠道接入（多租户 SaaS 版）

**Branch**: `027-im-channel-qq` | **Date**: `2026-10-26` | **Spec**: [spec.md](./spec.md)
**Input**: Feature specification from `/specs/027-im-channel-qq/spec.md`

## Summary

为 Cute-agent 增加**多租户 QQ 渠道**：注册用户在 Web UI 扫码绑定自己的 QQ 机器人，机器人对**任何 QQ 用户**开放（公共助手形态），owner 可在 Web UI 查看自己 bot 的全部会话。

三个复用点：

1. **入站**：复用 `IGptQueryApplicationService.submitAgentQuery`，不重写编排
2. **出站**：复用 `AgentStreamProjection.addDownstream`，与 SSE 观察者并列
3. **兜底**：run 已结束时走 Execution Ledger

**必须破例改动的核心层**（用户已批准作废「零改动」约束）：
- `ai_agent_dialogue_session` 加 `binding_id` 列
- `ConversationSessionAuthorizationService` 加 owner 分支
- `IExecutionLedgerReadRepository` 加 binding 维度查询

**明确不做**：cron / 主动消息 / 限流 / 原生文件上传 / 文件入站 / 语音 / 其他平台。

## Technical Context

**Language/Version**: Java 21（root pom `maven.compiler.release=21`）
**Primary Dependencies**: Spring Boot 3、`spring-boot-starter-websocket`（已在 trigger 依赖中）、MyBatis-Plus、OkHttp、Jackson
**Storage**: MySQL 8；新增 `ai_agent_channel_binding` + `ai_agent_channel_identity`；`session_id` 相关列加宽至 `VARCHAR(128)`；`ai_agent_dialogue_session` 加 `binding_id`
**Testing**: `mvn test -pl Cute-agent-app -am -DskipTests=false`；`domain/agent/channel/policy` 纯单测无需 Spring；前端 `npx vitest`
**Target Platform**: Spring Boot 后端 + React 前端；QQ Bot API v2
**Project Type**: Maven multi-module brownfield（渠道落在各层 `channel/` 子包）+ 前端新页面
**Performance Goals**: 入站到 `submitAgentQuery` 返回 < 200ms；出站帧聚合不阻塞 projection 线程；绑定页轮询 2 秒/次
**Constraints**:
- 单实例部署（项目现状），用本地文件锁防同 appId 双连
- 不得修改 `AgentStreamProjection` / `AgentSessionStreamHub` / `GptQueryApplicationService`
- IM 观察者挂载失败不得影响 SSE 主链路
- `app_secret` 明文存储（用户决策，风险已知）

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

- [x] **分层遵守**：渠道规则在 `channel-domain`（零 Spring），编排在 `channel-case`，QQ 协议在 `channel-infrastructure`，连接生命周期在 `channel-trigger`，装配在 `app`，页面在 `ui`
- [x] **优先复用**：`submitAgentQuery`、`addDownstream`、`SessionProjectionRegistry`、`IExecutionLedgerReadRepository`、`UserRequestContext`、`IAuthApplicationService`、`sidebarViews` 枚举
- [x] **核心层改动已最小化**：只加 `binding_id` 列 + 授权服务的 owner 分支 + 仓储接口的一个查询方法，不改 `AgentStreamProjection` / `AgentSessionStreamHub` / `GptQueryApplicationService` / `AgentDispatchService`
- [x] **失败隔离**：IM 观察者异常不影响 SSE；IM 出站失败不回滚 ledger；单条绑定连接崩溃不影响其他绑定
- [x] **关键点有验证**：5 个纯函数单测 + 端到端手工验收 + 前端 vitest
- [x] **已拒绝更简单但错误的路径**：见 Complexity Tracking

## Project Structure

### Documentation (this feature)

```text
specs/027-im-channel-qq/
├── spec.md
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── channel-adapter-contract.md
│   ├── qqbot-transport-contract.md
│   ├── outbound-dispatch-contract.md
│   └── binding-api-contract.md
└── tasks.md             # 由 /speckit.tasks 生成
```

### Source Code

> **2026-10-27 更新**：本节最初设计为独立 `Cute-agent-channel` 五模块。实现完成后按用户要求
> 合并回现有分层（49 个文件撑不起 5 个 Maven 模块），模块边界改为「现有层内的 `channel/` 子包」。
> 下面的树是**当前实际布局**。

```text
Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/channel/
├── model/
│   ├── ChannelAdapter.java                  # 已移至 port/（见下）
│   ├── ChannelTarget.java
│   ├── ChannelInboundEvent.java
│   ├── ChannelChatType.java
│   ├── ChannelAttachmentRef.java
│   ├── ChannelPushResult.java
│   ├── ChannelBinding.java
│   └── ChannelIdentity.java
├── policy/
│   ├── ChannelSessionKey.java               # 纯函数：三元组 → sessionId
│   ├── ReplyWindow.java                     # 被动窗口判定
│   ├── ChannelFrameFilter.java              # packageType/finished 过滤
│   ├── ChannelUrlPolicy.java                # 产物链接策略 + 不可达判定
│   ├── ChannelAttachmentFormatter.java      # 附件段落拼装
│   ├── MarkdownToPlainText.java             # Markdown → QQ 纯文本
│   ├── TextChunker.java                     # 4000 字符切块 + (n/N)
│   └── ChannelUserId.java                   # 确定性平台身份 ch_{binding}_{sha16}
└── port/
    ├── ChannelAdapter.java                  # platform() / pushText()
    ├── ChannelBindingRepository.java
    ├── ChannelIdentityRepository.java
    ├── ChannelConnectionPort.java           # 起停连接
    ├── ChannelQrGateway.java                # 扫码协议（含 PollOutcome / Status）
    ├── ChannelActivationListener.java       # 扫码完成 → 起连接
    ├── ChannelInboundPort.java              # WS 层 → case 编排
    └── ChannelBindingOwnershipPort.java     # 会话授权的 owner 判定

Cute-agent-case/src/main/java/org/wwz/ai/application/agent/channel/
├── inbound/
│   ├── ChannelInboundDispatchService.java   # 入站编排（实现 ChannelInboundPort）
│   └── ChannelSessionBinder.java            # submit 之后回写 binding_id
├── outbound/
│   ├── ChannelObserverAttacher.java         # addDownstream + ledger 兜底
│   ├── ChannelObserverStream.java           # AgentSessionStream 实现
│   ├── ChannelFrameAggregator.java          # 终答帧聚合 + 幂等
│   └── ChannelArtifactResolver.java         # 产物 → AttachmentRef
└── binding/
    ├── ChannelBindingApplicationService.java # 绑定/解绑/重试/上限
    ├── ChannelBindingQrService.java         # 扫码任务状态机
    └── ChannelOwnerQueryService.java        # owner 查自己 binding 下的会话

Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/channel/
├── qqbot/
│   ├── QqBotTokenService.java               # access_token 缓存
│   ├── QqBotRestClient.java                 # /v2/users|groups/{id}/messages
│   ├── QqBotWsClient.java                   # Hello/Identify/Heartbeat/Resume
│   ├── QqBotAdapter.java                    # implements ChannelAdapter
│   ├── QqBotBoundAdapter.java               # 绑定凭证的适配器实例
│   ├── QqBotOnboardClient.java              # create_bind_task / poll_bind_result
│   ├── QqBotCrypto.java                     # AES-256-GCM 解密扫码返回的 secret
│   └── QqBotConstants.java
├── QqBotConnectionManager.java              # 动态起停连接（Map<bindingId, client>）
├── QqBotQrGateway.java                      # 实现 ChannelQrGateway
├── ChannelAppIdLock.java                    # 本地文件锁
├── ChannelBindingOwnershipAdapter.java      # 实现 ChannelBindingOwnershipPort
├── dao/{IAiAgentChannelBindingDao,IAiAgentChannelIdentityDao}.java
├── dao/po/{AiAgentChannelBindingPO,AiAgentChannelIdentityPO}.java
└── adapter/repository/channel/{MyBatisChannelBindingRepository,MyBatisChannelIdentityRepository}.java

Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/channel/
├── ChannelBindingController.java            # 绑定/解绑/列表/QR 端点
└── ChannelBindingExceptionHandler.java      # 业务拒绝 → 200 + 0002

Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/
└── ChannelProperties.java                   # cute.channel.*

Cute-agent-app/
├── src/main/java/org/wwz/ai/config/channel/
│   └── ChannelAutoConfiguration.java        # 条件装配 + @MapperScan
├── src/main/resources/application-dev.yml   # cute.channel.* 配置
└── src/main/resources/db/schema.sql         # 加宽列 + 新表 + binding_id

db/migrations/
└── 20261026_channel_qq.sql                  # 一次迁移：加宽 + 新表 + binding_id

ui/src/
├── pages/Home/sidebarViews.ts               # 加 'channels' 枚举
├── pages/Home/index.tsx                     # 加渲染分支
├── pages/ChannelAdmin/                      # 新页面
│   ├── index.tsx                            # 绑定列表 + 扫码弹层 + 会话列表
│   ├── QrBindDialog.tsx                     # 二维码 + 轮询
│   └── useChannelBindings.ts                # 状态管理
└── services/channel.ts                      # API 封装
```

**Structure Decision**（2026-10-27 修订）：**合并回现有分层**，不新建模块。

最初的理由是「塞进现有模块会让 `case` 长出新 catch-all（`CLAUDE.md` 明确禁止）」——这条读错了：
`CLAUDE.md` 的原文禁止的是往**遗留目录**（`cute/service/**`、`service/{execute,armory,runtime}/**`）
继续加东西，而 `Cute-agent-case` 已有 16 个 feature 子包，新增 `channel/` 恰好是既有模式。
「`infrastructure` 只管 DAO / HTTP / MCP 网关」也不成立——`infrastructure/browserrelay/`
本身就是 WS 长连接 + transport 子包。

数据上也不成比例：整个渠道能力 49 个 Java 文件，却建了 5 个 Maven 模块。

最终布局：渠道按现有 DDD 分层落在各层的 `channel/` 子包。**唯一被硬约束改动的一处**是
连接生命周期：`DddArchitectureGuardTest.triggerMustNotImportInfrastructure` 禁止 trigger 依赖
infrastructure，而 WS/REST 客户端只能是 infrastructure，所以 `QqBotConnectionManager` 放在
`infrastructure/channel/`（与 `browserrelay/` 同一模式），trigger 只留 Controller。为此
`ChannelConnectionPort` / `ChannelQrGateway` / `ChannelActivationListener` / `ChannelInboundPort`
四个端口下沉到 `domain/agent/channel/port/`——infrastructure 不能反向依赖 case。

## Module Impact Matrix

| Module | Change Type | Why |
|--------|-------------|-----|
| `Cute-agent-app` | modify | `ChannelAutoConfiguration`、yml、schema |
| `db/migrations` | new file | 加宽 21 列 + 2 张新表 + `binding_id` |
| `Cute-agent-case` | **modify** | `channel/` 子包（inbound / outbound / binding）+ `ConversationSessionAuthorizationService` 加 owner 分支 |
| `Cute-agent-domain` | **modify** | `channel/` 子域（model / policy / port）+ `IExecutionLedgerReadRepository` 加 binding 查询 |
| `Cute-agent-infrastructure` | **modify** | `channel/`（qqbot 协议 + 连接生命周期 + DAO + 仓储）+ Mapper XML |
| `Cute-agent-trigger` | **modify** | `http/channel/` 端点 |
| `Cute-agent-types` | **modify** | `ChannelProperties` |
| `ui/` | **modify** | 新页面 + 侧边栏枚举 + service |

## Design Decisions

### D1. 出站挂载点：`addDownstream`，不是复合 EventBus

`@Primary` 复合 `AgentSessionEventBus` 有两个实质问题：
- `AgentSessionStreamHub.Conn` 内部字段是 `SseEmitter`（`AgentSessionStreamHub.java:181`），IM 帧喂进 `publish()` 会被静默丢弃
- case 层 5 处按接口注入，`@Primary` 会改变全部解析结果

用 `AgentStreamProjection.addDownstream(stream, lastEventSeq)`（`AgentStreamProjection.java:103`），已内建补发缓冲帧、投影关闭时自动 complete、onAbort 自动摘除。

### D2. 会话键：加宽列，不做哈希

```
qq_c2c_{openid}                     = 39
qq_group_{group_openid}_{openid}    = 74   ← 超 64
```

加宽到 `VARCHAR(128)`。**不加租户前缀**——QQ 的 openid 按 bot 隔离，同一人在不同 bot 下 openid 不同，天然唯一。

### D3. 动态连接管理（SaaS 化的核心复杂度）

`QqBotConnectionManager` 维护 `ConcurrentHashMap<Long bindingId, QqBotWsClient>`：

| 事件 | 动作 |
|---|---|
| 绑定成功 | 异步起连接 → 成功置 `ACTIVE`，失败置 `ERROR` |
| 解绑 | 优雅关闭 → 置 `DISABLED` |
| 应用启动 | 查所有 `ACTIVE` 绑定，并发起连接（`ApplicationReadyEvent`） |
| 连接崩溃 | 退避重连（1/2/5/10/30s），N 次失败置 `ERROR` |
| 手动重试 | `ERROR` 状态下点重试 → 重新起连接 |

**文件锁**：每个 `app_id` 在 `~/.cute-agent/locks/qq_{app_id}.lock` 上拿 `FileLock`，拿不到说明另一个进程在用，直接置 `ERROR`。

### D4. 帧过滤与出站

只处理 `packageType=result` + `finished=true` + `responseAll` 非空。用 `AtomicBoolean` 保证同一 requestId 只发一次。

### D5. HITL 与 Web UI 专属工具裁剪

用 toolset 配置（`cron/scheduler.py:169` 的 `_resolve_cron_disabled_toolsets` 同一模式），不动代码：

```java
disabled = ["askuser", "plan", "desktop_control", "browser", "canvas", "genui"]
```

**关键**：`GptQueryCommand.deepThink` 固定 `0`（→ REACT），从源头不产生 plan approval。

### D6. owner 查看权限（破例改动）

三层改动：

1. **表**：`ai_agent_dialogue_session` 加 `binding_id BIGINT NULL` + 索引
2. **仓储**：`IExecutionLedgerReadRepository` 加 `querySessionsByBindingId(Long bindingId, int limit)`
3. **授权**：`ConversationSessionAuthorizationService` 加 owner 分支——当 `session.bindingId != null` 时，若 `binding.ownerUserId == currentUserId` 则放行

**不改变现有行为**：`binding_id` 为 null 的会话（Web UI 原生会话）走原路径。

### D7. Markdown 转纯文本

`MarkdownToPlainText`（`channel-domain`，纯函数）：

| 输入 | 输出 |
|---|---|
| `## 标题` | 空行 + `标题` + 空行 |
| `**粗体**` / `*斜体*` | 去掉标记 |
| `` `code` `` | 去掉反引号 |
| `- 列表项` | 保留 `- ` |
| `\| a \| b \|` 表格 | `a: x, b: y`（每行一条） |
| ` ```代码块``` ` | **原样保留**（含 `#`、`*`） |
| `[文字](url)` | `文字 url` |

### D8. 产物链接

透传优先 / 配置后重建 / 不可达降级。详见 `contracts/outbound-dispatch-contract.md` §9。

## Implementation Phases

### Phase 0 — 协议验证（1-2 天，最高优先）

**目的**：在写任何 SaaS 代码前，确认 QQ 协议可用。

1. 手写一个最小 Python/curl 脚本，用你的 AppID/Secret 走通：取 token → 连 WS → 收一条私聊 → 发一条回复
2. 实测 `GROUP_AT_MESSAGE_CREATE` 的 `content` 是否含 @ 标记
3. 实测被动回复窗口 TTL（发消息后等 N 分钟再回，看是否失败）

**Verify**：三个问题有确定答案。**这一步失败则整个特性重估。**

### Phase 1 — Schema + 代码骨架（2 天）

1. 迁移脚本：21 处列加宽 + 2 张新表 + `binding_id`
2. 各层 `channel/` 子包骨架（domain 的 model / policy / port，case 的 inbound / outbound / binding，
   infrastructure 的 qqbot / dao，trigger 的 http/channel）
3. domain 端口定义
4. `domain/agent/channel/policy` 七个纯函数 + 单测

**Verify**: `mvn -q compile` 通过；7 个纯函数测试全绿；迁移在 dev 库成功。

### Phase 2 — 单 bot 出站（2 天）

1. `QqBotTokenService` + `QqBotRestClient`
2. `QqBotAdapter`（只 `pushText`）
3. `ChannelFrameAggregator` + `ChannelObserverAttacher`

**Verify**: 用硬编码的 appId/secret/openid，从 Web UI 发起对话并手动 attach，QQ 收到回复。**不需要 WS 入站。**

### Phase 3 — 单 bot 入站（2 天）

1. `QqBotWsClient`（Hello → Identify → Heartbeat → Dispatch）
2. `ChannelIdentityService` + 仓储
3. `ChannelInboundDispatchService`（bind → sessionKey → track → submit → launch → attach）
4. `msg_id` 去重
5. HITL toolset 裁剪

**Verify**: QQ 私聊发「你好」→ 收到回复；连发 3 条 → 同 sessionId；群内两人 → 两个 sessionId。**此时仍用硬编码单 bot，不做绑定 UI。**

### Phase 4 — 产物链接 + Markdown（1 天）

1. `ChannelUrlPolicy` + `ChannelAttachmentFormatter`
2. `ChannelArtifactResolver`
3. `MarkdownToPlainText` + `TextChunker` 接入

**Verify**: agent 生成 md 报告，QQ 消息含可点链接；本地开发时降级为「链接不可用」；长回复切块带 `(1/3)`。

### Phase 5 — 绑定 API + 扫码（3 天）

1. `QqBotOnboardClient`（create_bind_task / poll_bind_result）+ `QqBotCrypto`（AES-256-GCM）
2. `ChannelBindingApplicationService` + `ChannelBindingQrService`
3. `ChannelBindingController`（4 个端点）
4. `ChannelAppIdLock`（本地文件锁）

**Verify**: 用 curl 走完 生成二维码 → 扫码 → 状态变 ACTIVE。

### Phase 6 — 动态连接管理（2 天）

1. `QqBotConnectionManager`（起停/重连/启动恢复）
2. 绑定成功 → 起连接；解绑 → 停连接
3. 把 Phase 2-3 的硬编码配置改为从 binding 读取

**Verify**: 绑定后 bot 上线；重启应用后自动恢复；解绑后 bot 下线。

### Phase 7 — owner 查看权限（2 天）

1. `ai_agent_dialogue_session.binding_id` 写入（`submitAgentQuery` 前由 channel 侧设置）
2. `IExecutionLedgerReadRepository.querySessionsByBindingId`
3. `ConversationSessionAuthorizationService` owner 分支
4. `ChannelOwnerQueryService`

**Verify**: A 绑 bot → B 私聊 → A 在 Web UI 看到该会话并能点进去看内容；C 看不到。

### Phase 8 — 前端（3 天）

1. `sidebarViews.ts` 加 `channels` + `Home/index.tsx` 渲染分支
2. `pages/ChannelAdmin/`（绑定卡片 + 扫码弹层 + 会话列表）
3. `services/channel.ts`

**Verify**: 浏览器走完完整流程；`npx vitest run` 全绿。

### Phase 9 — Polish（1 天）

1. 解绑提示文案
2. `ERROR` 状态重试按钮
3. 配置项注释
4. 全量回归

## Verification Plan

| 阶段 | 验证 | 通过标准 |
|---|---|---|
| Phase 0 | 手工脚本 | 三个协议问题有答案 |
| Phase 1 | 单测 + 迁移 | 7 个纯函数测试全绿；21 列加宽无报错 |
| Phase 2 | 硬编码出站 | QQ 收到 Web UI 同款回复 |
| Phase 3 | 硬编码入站 | SC-002 / SC-003 / SC-004 |
| Phase 4 | 产物 + Markdown | SC-008 / SC-009；切块不丢内容 |
| Phase 5 | 扫码 API | 二维码生成 → 扫码 → ACTIVE |
| Phase 6 | 动态连接 | SC-011；解绑后下线 |
| Phase 7 | owner 权限 | SC-010 |
| Phase 8 | 前端 | SC-001 |
| Phase 9 | 全量 | SC-005 / SC-012 |

## Risks

| 风险 | 影响 | 缓解 |
|---|---|---|
| **加宽 21 处列** | 大表 DDL 锁表 | `VARCHAR(64)→(128)` 在 utf8mb4 下**不是 INPLACE**，走 COPY。`ai_agent_dialogue_run` / `ai_agent_working_memory_message` 需低峰执行或 `pt-online-schema-change` |
| **QQ 被动窗口未标定** | 长任务可能发不出 | Phase 0 实测；配置项可调 |
| **`app_secret` 明文** | 库被拖 = bot 被接管 | 用户决策。建表注释标注风险；日志禁止打印 secret |
| **动态连接管理** | 最容易出 bug 的部分 | 单独 Phase 6；绑定状态机 + 文件锁 + 启动恢复三项单测 |
| **公开 bot 成本** | 无限制，任何人可用 | 用户决策。文档标注；后续可加限流 |
| **单实例约束** | 多实例会双连 | 文件锁 + 文档说明；项目本就是单实例架构 |
| **改核心授权层** | 可能影响 Web UI 会话 | `binding_id` 为 null 时走原路径，零行为变化；回归测试覆盖 |
| **`_strip_at_mention` 缺失** | 群聊 prompt 污染 | Phase 0 确认 |
| 投影在 attach 前已关闭 | 回复丢失 | ledger 兜底已覆盖 |

## Complexity Tracking

| 被拒绝的方案 | 为什么拒绝 |
|---|---|
| `@Primary` 复合 `AgentSessionEventBus` | 影响 case 层 5 处注入；Hub 的 `Conn` 强绑 `SseEmitter`，IM 帧被静默丢弃 |
| 直接调 `AgentDispatchService.dispatch` | 绕过会话建/授权/run 注册/launch gate/LTM 边界 |
| 用 `attachSession` 回放出站 | 只回放历史帧，不挂 live observer |
| 学 Hermes 用 `MEDIA:` 文本标签传文件 | 产物是结构化的（`ai_agent_artifact`），用表查更可靠 |
| 原生文件上传（`msg_type=7`） | QQ 原生文件点击是「下载」而非「预览」，无法满足「点开看内容」 |
| URL 前缀替换 | 前后端 URL 段数不一致（`FILE_SERVER_URL` 无 `/tool` 段），替换易错 |
| 把 adapter 塞进 `trigger` + `infrastructure` | 会让 `case` 长出新 catch-all（`CLAUDE.md` 禁止） |
| 哈希压缩 sessionId | 日志与账本不可读 |
| SSE 做绑定状态推送 | 项目硬约束「`SseEmitter` 只能停在 trigger」；2 秒轮询成本可忽略 |
| 为身份表加清理定时任务 | 项目无调度器（`@Scheduled` 零命中），一行几十字节不值得 |
| 每用户额度限制 | 用户决策不限制 |
| 群聊区分 owner | 用户决策：群里任何人 @ 都能用 |
