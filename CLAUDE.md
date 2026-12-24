# CLAUDE.md

This file provides guidance to Claude Code (claude.ai/code) when working with code in this repository.

> Agent 文档入口：开始任务前先阅读 [`docs/AGENT-DOC-ENTRY.md`](./docs/AGENT-DOC-ENTRY.md)。
> 它定义了“先读哪些项目文档、改完代码后由本次修改代码的 Agent 顺手同步文档并自查，不额外派发只读审计子 Agent”。
> 本文件继续作为代码与工程规则真相源；`docs/README.md` 是正式文档总入口。

---

## Project Overview

AI Agent 智能体工作站 - 一个支持多策略（AutoAgent、FlowAgent、ReAct）的智能 Agent 调度平台，提供对话管理、任务编排、工具调用（MCP）和知识库 RAG 能力。

**Tech Stack:**
- Backend: Java 21 + Spring Boot 3.4.3 + Spring AI 1.1.4 + MyBatis-Plus 3.5.14
- Frontend: React 19 + TypeScript 5.7 + Vite 6 + Ant Design 5.26 + Tailwind CSS 4.1
- Python Tools: FastAPI + Pydantic v2 (`cute-tool/`, `cute-client/`)
- Databases: MySQL 8（主库）；向量检索当前主链路以 Qdrant 为主
- Build: Maven 3.8+

---

## Common Commands

### Backend (Java)

```bash
# Start the application
mvn -pl Cute-agent-app spring-boot:run

# Run all tests (note: skipTests=true by default in root pom)
mvn test -pl Cute-agent-app -DskipTests=false

# Run domain-layer regression tests only
mvn test -pl Cute-agent-domain -am -DskipTests=false

# Run a single test class
mvn test -pl Cute-agent-app -Dtest=ClassName -DskipTests=false

# Run boundary-guard tests only (019/020 acceptance gate)
mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false

# Compile a single module + its upstream deps (skip tests, fast feedback)
mvn -pl Cute-agent-domain -am compile -DskipTests

# Compile the full project
mvn clean compile

# Package
mvn clean package -DskipTests
```

### Frontend (React)

```bash
cd ui
pnpm install
pnpm dev          # Dev server at http://localhost:3000
pnpm build        # Production build
pnpm lint         # ESLint check
pnpm fix          # Auto-fix lint issues
```

### Python Tools

```bash
# cute-tool (FastAPI server with MCP tools)
cd cute-tool
uv sync
.\start.ps1       # Windows (recommended - isolates VIRTUAL_ENV)
./start.sh        # Linux/Mac

# cute-client (Python MCP client)
cd cute-client
uv run python server.py
```

### MCP Server (CSDN)

```bash
cd mcp-server-csdn/mcp-server-csdn
mvn spring-boot:run
```

> 注：`mcp-server-csdn/` 是独立 Spring Boot 子工程，仅当 Maven profile `with-mcp-server-csdn` 激活（root `pom.xml` 通过 `<file><exists>` 条件激活）时才会被纳入聚合构建。日常根级 `mvn` 命令默认不会触发它，工作区缺该模块也不会让根构建失败。

---

## High-Level Architecture

### DDD Layered Modules

The project follows DDD layered architecture (inspired by 扳手工程 `xfg-wrench-bom`):

```
                     ┌─────────────────┐
                     │  trigger        │  HTTP Controllers, Jobs, VO
                     │  (入口适配层)    │
                     └────────┬────────┘
                              │ depends on
                     ┌────────▼────────┐
                     │  api            │  DTO contracts, service interfaces
                     │  (接口契约层)    │
                     └────────┬────────┘
                              │ depends on
                     ┌────────▼────────┐
                     │  case           │  Application orchestration,
                     │  (应用编排层)    │  dispatch/execute/armory/task
                     └────────┬────────┘
                              │ depends on
                     ┌────────▼────────┐
                     │  domain         │  Core business logic, entities,
                     │  (领域层)        │  value objects, domain services,
                     │                 │  runtime / ledger / memory / rag
                     └────────┬────────┘
                              │ depends on
                     ┌────────▼────────┐
                     │  infrastructure │  DAO, repository impl, gateways
                     │  (基础设施层)    │  MyBatis-Plus, external APIs
                     └────────┬────────┘
                              │ depends on
                     ┌────────▼────────┐
                     │  types          │  Constants, enums, exceptions,
                     │  (基础类型层)    │  task scheduling interfaces
                     └─────────────────┘
                              ▲
                              │ (all modules depend on types)
```

**Dependency direction:** `app` -> `trigger` -> `case` -> `domain` -> `infrastructure`; `api` and `types` are shared across layers. `app` is the assembly module that pulls everything together and contains the Spring Boot main class.

### Module Startup Class

- `org.wwz.ai.Application` in `Cute-agent-app`

### Agent Execution Engine

Agent 主链路已收敛为：

1. `trigger` 负责 HTTP / SSE / Job 协议适配
2. `case` 负责 dispatch / execute / armory / task / query / dataagent 应用编排
3. `domain` 负责 `runtime / ledger / memory / rag` 四类子域语义，以及少量明确延期的 legacy contract
4. `infrastructure` 承接 HTTP、流式远端调用、JDBC/dataquery、文件产物与持久化适配

仍保留的执行策略工厂主要位于 `domain/agent/service/execute/**`，但它们不再是 Trigger 入口可直接依赖的应用编排边界。
`cute/config/data/**`、`cute/model/{req,response,multi,dto,imagegeneration}/**`、`cute/service/**`、`service/{execute,armory,runtime}/**` 目前被界定为明确延期的 legacy contract；可以继续被登记的主链路消费，但禁止扩张为新的 bridge 或 catch-all 目录。

**Stop / settlement contract:**
- 用户 stop 与父 Agent 的 `TaskStop` 共用 `RunCanceller.cancel(scope, reason)`；两者只有 scope / 原因码不同（`USER_STOP` / `TASK_STOP`），不再各自实现一套。
- 停止是“喊话 + 关火 + 记账”，不是 `future.cancel(true)`：取消信号让 ReAct 循环在检查点退出，资源 abort 唤醒阻塞中的 LLM/工具，`RunSettlementService` 在独立线程池里写 run 终态、关闭未终态 llm/tool 行、释放 inbox claim、通知父任务。
- Agent 逻辑线程不得被外部中断，否则收尾 JDBC 写入会一起被打断，run 会永久停在 `RUNNING`。
- `STOPPED` 必须带原因码（`TASK_STOP` / `USER_STOP` / `PARENT_CANCELLED` / `SERVER_RESTART`）；前端和树形图读 `error_code`，不能只显示笼统的“已暂停”。
- 立即停止路径不做工作记忆重放（worker 可能还在追加）；只有看门狗/历史修复这类“执行体已确认不在”的路径才重放。
- 孤儿收敛只由窄看门狗负责：扫描“后台任务已终态但 run 仍 RUNNING”。`ai_agent_dialogue_run.boot_id` 区分同进程漏结算与跨进程死亡；同 bootId 按任务终态补结算，跨 bootId 才标 `SERVER_RESTART`。

### Persistence Architecture

**Single source of truth: Execution Ledger (013/014/017).**

Conversation write path, history list, history replay projection, and session context memory all read/write through the ledger.
The live `ai-agent-station` MySQL schema is authoritative. `Cute-agent-app/src/main/resources/db/schema.sql` is a derived initialization/reference snapshot and may lag behind the database.

**Ledger core tables:**
- `ai_agent_dialogue_session` — session head (title, counts, latest activity)
- `ai_agent_dialogue_run` — one user request / execution run
- `ai_agent_llm_invocation` — LLM call records
- `ai_agent_tool_invocation` — tool call records
- `ai_agent_artifact` — file artifacts (input/output)
- `ai_agent_tool_output_*` — per-tool structured outputs (`deep_search`, `code_interpreter`, `data_analysis`, `multimodal_agent`, `image_generation`, `canvas_publish`, `emit_ui_*`)
- `ai_agent_visitor_identity` — anonymous visitor identity
- `ai_agent_featured_conversation` — published featured sessions

**Derived / projection tables (not a second execution ledger):**
- Cross-turn **working memory hydrate** uses row tables `ai_agent_working_memory_turn` + `ai_agent_working_memory_message` (self-contained messages for `Memory.preload`). Prefer these for next-turn LLM context; they are append-only projections written at **every ReAct step boundary** (idempotent by `turn_id + seq_no`), with one final idempotent append at run close. A mid-run stop therefore loses at most the in-flight step, not the whole turn. Phase-1 does not rebuild from ledger when rows are missing.
- Legacy `SessionContextMemoryService.buildHistoryDialogue` remains for debug/`legacy-system-prompt` mode only; default mode is hydrate into `Memory` (prompt-cache friendly).
- Frontend history replay still projects from ledger via `ConversationHistoryReplayService` + tool projectors — **do not** read working_memory tables for UI replay.

**Deprecated / do not reconnect to main paths:**
- Old message ledger: `ai_agent_conversation`, `ai_agent_message`, `ai_agent_message_event`
- Planned-but-not-landed transcript model (012): `ai_agent_turn`, `ai_agent_transcript_block`, `ai_agent_display_event`, `ai_agent_session_memory`
- Historical design docs under `docs/plans/archive/superpowers/**` that still describe dual systems are archive context only; they are **not** the current runtime contract

### Frontend Architecture

The React frontend (`ui/`) communicates with the backend via SSE (Server-Sent Events) for streaming responses:

- `ChatView` manages SSE connection and message state
- `Dialogue` renders conversation messages
- `ActionView` shows tool execution details (files, browsing, task status)
- `ActionPanel` selects renderers based on message type (Markdown, HTML, Table, Search, File)

---

## Code Conventions

- **Package naming:** `org.wwz.ai.{module}.{feature}`
- **Maven coordinates vs package:** Maven `groupId=cn.bugstack.ai`（POM 坐标，沿用扳手工程模板）但 Java 包根为 `org.wwz.ai.*`；查找类用包名，找依赖用 groupId，不要混用。
- **DDD boundaries:**
  - `domain` does NOT directly depend on Controllers, Mapper XML, or HTTP details
  - `case` owns dispatch / execute / armory / task orchestration and stream protocol adaptation
  - `infrastructure` handles DAO, gateways, and MCP external integrations
  - `trigger` should not accumulate business logic; delegate to `case`
- **Agent DDD convergence (019):**
  - `SseEmitter` only stays in `Cute-agent-trigger`
  - `domain` must not directly create `OkHttpClient`, use `JdbcDataProvider`, or call `SpringContextHolder` / `applicationContext.getBean(...)`
  - `RemoteHttpPort` / `RemoteStreamPort` / `FileArtifactPort` and `DataQuery*Port` are the stable seam from `domain` to `infrastructure`
  - GPT query / dataagent bridge (`IGptProcessService` / `IMultiAgentService` / `DataAgentService` / `Nl2SqlService`) has been removed; new mainline orchestration must stay on `runtime` / `rag` seams
  - orphan handler bridges (`AgentHandlerService` / `AgentHandlerFactory` / `PlanSolveHandlerImpl` / `ReactHandlerImpl`) have been removed
  - `domain/agent/service` and `domain/agent/cute` still contain deferred legacy contracts and strategy nodes; do not add new mainline orchestration there
- **Cute Phase 1 boundaries:**
  - legacy `/1/**` 与 `/data/**` HTTP 入口现在归属 `trigger`，后续不要再把 controller 放回 `domain`
  - `ReplayProjectorAutoConfiguration`、`DataAgentInitRunner`、`Es7HighLevelClientConfig` 这类低风险装配归属 `app`
  - execution ledger 领域服务必须通过 `IExecutionLedgerReadRepository` / `IExecutionLedgerWriteRepository` 访问持久化能力，不能重新注入 ledger `*Dao`
  - `CuteConfig` 仍是 Phase 1 明确延后的过渡态共享配置，除非后续 change 明确授权，否则不要物理迁移或改写装配语义
- **Cute Phase 2A boundaries:**
  - Cute ledger、tool-output、chat-model DAO / Mapper 统一归属 `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/cute`
  - `Cute-agent-app/src/main/resources/mybatis/mapper/` 中的 Cute XML namespace 必须绑定到 `org.wwz.ai.infrastructure.dao.cute.*`
  - `ChatModelInfoService`、`ChatModelSchemaService` 只能通过 `IChatModelMetadataRepository` 访问持久化
  - `SessionContextMemoryServiceImpl`、`WorkspaceImageGenerationServiceImpl` 已下沉到 `infrastructure`，当前仍是允许直接协作 DAO 的过渡态技术执行器
- **Database:** MyBatis-Plus with Mapper XML in `resources/mybatis/mapper/`
- **Configuration:** Environment-specific configs in `application-{profile}.yml`
- **Naming:** English semantics; complex logic and boundary conditions use Chinese comments
- **Agent/Tool extensions:** Prefer configurable capabilities via model config, tool registration, strategy factories, and metadata assembly over hardcoding

---

## Working Agreements (from AGENTS.md)

- Before implementing, identify affected modules first; default to minimal closed-loop changes, avoid spreading across modules unnecessarily.
- When working on the Java main path, read root `CLAUDE.md` and the relevant module `CLAUDE.md` first.
- For new interfaces, Agent types, MCP tools, or RAG capabilities: add specs and acceptance criteria before implementation.
- **Database changes require synchronized updates to:** PO classes, DAO interfaces, Mapper XML, `schema.sql`, test data, and related admin interfaces.
- **Streaming, message events, and task orchestration** must include persistence, event logging, error handling, and observability — no "main path only" half-implementations.
- **Persistence hard rule:** running code paths must only use Execution Ledger tables (`ai_agent_dialogue_session` / `ai_agent_dialogue_run` / `ai_agent_llm_invocation` / `ai_agent_tool_invocation` / `ai_agent_artifact` / `ai_agent_tool_output_*` and related visitor/featured tables) plus the delivery-only `ai_agent_session_inbox` queue. `ai_agent_session_inbox` 只负责用户中途输入与后台通知的可靠投递，不是 Execution Ledger 内容源。Do **not** reconnect `ai_agent_message*`, and do **not** introduce `ai_agent_turn` / `ai_agent_transcript_block` / `ai_agent_display_event` / `ai_agent_session_memory` as a second main path.
- Do not modify executable files, cookie files, or runtime artifacts in `cute-tool/` without explicit need.
- The repo may have uncommitted changes; verify file state before modifying to avoid overwriting.

---

## Test Strategy

Tests are in `Cute-agent-app/src/test/java/org/wwz/ai/test/`.

The `maven-surefire-plugin` in `Cute-agent-app/pom.xml` excludes tests that depend on external models, MCP, or standalone services. These are skipped by default:
- `*Test.java` in `spring/ai/` (external AI model tests)
- `AgentTest.java`, `AutoAgentTest.java`, `FlowAgentExecuteTest.java` (domain integration tests)
- `ElkBlacklistDataTest.java`, `DynamicAutoAgentTest.java`, `TraePromptTest.java`, etc.

To run excluded tests individually, use `-Dtest=ClassName` with `-DskipTests=false`.

---

## Key Configuration Files

| File | Purpose |
|------|---------|
| `Cute-agent-app/src/main/resources/application-dev.yml` | Dev env config (DB, AI models, Agent configs) |
| `Cute-agent-app/src/main/resources/db/schema.sql` | Derived snapshot of the live database schema |
| `ui/.env` | Frontend API base URL |
| `cute-tool/.env` | Python tool environment variables |
| `pom.xml` | Root Maven config (note: `skipTests=true` by default) |

---

## Module-Level Docs

进入具体模块改动前，先读对应 `{module}/CLAUDE.md`：

| 模块 | 文档 | 关注重点 |
|------|------|---------|
| `Cute-agent-app` | `Cute-agent-app/CLAUDE.md` | 启动类、装配、`application-{profile}.yml`、边界守卫测试 |
| `Cute-agent-trigger` | `Cute-agent-trigger/CLAUDE.md` | Controller / SSE / Job 入口，VO 与 Admin 接口 |
| `Cute-agent-case` | `Cute-agent-case/CLAUDE.md` | 应用编排层：dispatch / execute / armory / query / rag / dataquery / task / visitor |
| `Cute-agent-domain` | `Cute-agent-domain/CLAUDE.md` | runtime / ledger / memory / rag 四子域 + 延期 contract |
| `Cute-agent-infrastructure` | `Cute-agent-infrastructure/CLAUDE.md` | DAO、Mapper、远端 port 适配（HTTP / JDBC / 文件产物） |
| `Cute-agent-api` | `Cute-agent-api/CLAUDE.md` | DTO 契约与服务接口 |
| `Cute-agent-types` | `Cute-agent-types/CLAUDE.md` | 常量、枚举、异常、任务调度接口 |
| `ui` | `ui/CLAUDE.md` | React 前端结构与渲染链 |
| `mcp-server-csdn` | 暂无稳定 `CLAUDE.md` | 独立 MCP Server 子工程；以 `mcp-server-csdn/mcp-server-csdn/` 源码为准 |

---

## Specs and Plans

- Feature specifications and design documents live in `specs/{change-id}/` (e.g., `specs/017-conversation-history-projector-replay/`)
- Active development plans live in `docs/plans/active/`; completed or superseded plans live in `docs/plans/archive/`
- Formal documentation starts at `docs/README.md`; before starting a task, follow `docs/AGENT-DOC-ENTRY.md`

### specs/ 与 openspec/ 分工（两套都留、一起用，2026-12-24 架构降熵 P1 入库）

- `specs/`：spec-kit 编号功能规格（`NNN-短横线描述/`，编号只增不改、不复用，索引见 `specs/README.md`），承载历史与新功能的完整规格（spec/plan/tasks/contracts 等），是已落地特性契约的真相源。
- `openspec/`：变更提案流程，`openspec/changes/` 放未完成变更的提案（proposal/design/tasks，归档在 `changes/archive/`），`openspec/specs/` 为归档后的能力规格（当前为空，归档时填充）；`openspec/config.yaml` 为其配置。
- 判据一句话：新需求若是独立功能、需要编号规格全套文档走 `specs/`，若是对已有能力的增量变更提案先走 `openspec/changes/`、落地归档后再沉淀为规格；两者不合并、不互相替代。

---

## Current Active Work

- **Branch:** `master`（功能分支按需切出；最近完成 `019-agent-ddd-convergence` 与 `020-prune-agent-bridges` 两轮 Agent 边界收敛）
- **Latest convergence focus:**
  - `019` 锁定 Trigger → Case → Domain ← Infrastructure 边界，确立 `runtime / ledger / memory / rag` 四子域（`role` 子域在同轮规划中列出，但角色库代码于 `22f14428` 整体删除后未再落地，目录已不存在）
  - `020` 实质删除 `IGptProcessService / IMultiAgentService / DataAgentService / Nl2SqlService` 等 legacy bridge；新主链路必须只走 case + 四子域 seam，不再保留兼容壳
- **Specs:** `specs/019-agent-ddd-convergence/`、`specs/020-prune-agent-bridges/`

### 021 — adapter-host 双浏览器后端（进行中，分支 `021-browser-adapter-pipeline-bsk-backend`）

`adapter-host`（vendored OpenCLI）新增 bsk 浏览器后端，与 OpenCLI 原链路**并存、可切换、默认不变**：

- `BROWSER_BACKEND=bsk` → `src/page/cute-page.ts`（经 `src/bsk/BskClient` WS 长连接 → Java bsk 网关 → bsk 扩展 → `chrome.debugger`）；未设 → 原 `BrowserBridge`/`CDPBridge`，行为与改造前一致（`src/runtime.ts` 仅 +2 行）
- bsk 命令层提供**库 + CLI 双形态**：`import { click, ... } from './src/bsk/index.js'` 或 `npx tsx src/bsk-cli.ts`（31 个子命令），二者到达同一实现（`src/bsk/commands/`）
- Java 侧新增 `Cute-agent-trigger/.../browser/bsk/`（握手网关 + 帧路由），扩展现有 BrowserRelay 基础设施而非重建
- **bsk 网关有两种角色、两条路径、两套鉴权**（这是 Java 侧替代 Rust daemon 的关键）：
  - 扩展侧 `/api/agent/browser/bsk-relay`：首帧必须是 `system.handshake`，凭证是配对 token（子协议 `bsk-auth.<token>` 或 `?token=`）；**必须原样回显子协议**，否则 Chromium 判握手失败当场 RST（101 后立刻 1006）
  - CLI 侧 `/api/agent/browser/bsk-cli`：**不发握手**（对应 Rust CLI 的 IPC 客户端角色），凭证是 `X-Adapter-Secret` 头 + `user_id` 查询参数；网关把 CLI 的 `tool.*` 投给该用户的扩展、把扩展的应答送回 CLI，同 `session_id` 串行转发
  - CLI 侧连接地址走**新变量** `OPENCLI_BSK_RELAY_URL`（`OPENCLI_RELAY_URL` 是老 relay 的 HTTP 语义，同一变量两套语义会互相打断）
- **协议事实**（已核实 Rust 源码，勿凭记忆改）：Method 共 59 个；`tool.wait_ms`/`tool.upload`/`tool.download` 是 daemon-only（扩展经中继访问返回 `unknown_method`）；`session.start` 是 daemon 层，会话级是 `tool.session_start/stop`；响应帧是扁平 `{id, result|error}` 无 `kind`；`extension_disconnected` 不是错误码，是 `protocol_error` + `data.reason`
- **`browser` 工具有两个正交开关**：`cute.opencli.backend` 决定 opencli 的站点适配器跑在哪个后端（`""`/`bsk`）；`cute.opencli.surface` 决定工具暴露哪套命令（`""`=opencli 站点适配器，`bsk`=bsk 原生命令）。`surface=bsk` 时进程换成 `bsk-cli.js`、描述只讲 bsk 命令、`-f json` 不再追加，且 `bsk-prefix-args` 未配置时直接报错而不是退回 opencli
- `browser.list` / `session.list` 这类 daemon 层方法**由 Java 网关自己答**（扩展没实现，转发只会得到 `unknown_method`）；`bsk-cli` 的 `session start|stop` 走扩展层 `tool.session_start/stop`，会话丢失（`not_found: session <id> unknown`）时补建一次再重试
- 详见 `specs/021-browser-adapter-pipeline-bsk-backend/`（spec/plan/tasks/contracts/KNOWN-FIXES）

### 022 — 后台子 Agent 结果自动回传（已实施）

后台子 Agent 完成时不再依赖模型主动调用 `TaskOutput`：

- 完成路径把结果格式化为 `<task-notification>`，入 `SessionNotificationHub`，由 `BaseAgent` 步进边界 drain 成 **model-only USER 消息**（`visibility=MODEL_ONLY`），随工作记忆持久化；成功收口后才 `markNotified`，失败/崩溃由 `notified=0` 下轮补投（at-least-once）
- 用户中途输入与后台通知统一持久化到 `ai_agent_session_inbox`；数据库是唯一事实源，内存队列只作即时唤醒提示。消息先入队再判活，Run 必须先删除 ActiveRun 再做收尾复查，覆盖终答窗口内的并发到达。迁移脚本 `db/migrations/20261106_session_inbox.sql`
- 主 run 存活 → 下一步注入（A）；HITL 挂起 → resume 轮捎带（B）；完全空闲 → 500ms 合并窗口后由 `BackgroundTaskAutoContinuationApplicationService` 开唤醒轮（C），前端靠 `run_wake` / `run_wake_failed` 控制帧建占位 chat
- `AgentSessionPrinter` 在根终答产生点直接推送 IM（成功带附件，失败推「任务失败：原因」，用户停止不推）；旧 `ChannelObserver*` 已删除
- `TaskOutput` 工具已删除；`TaskToolNames.TASK_OUTPUT` 与 `ToolObservationFormatter.projectTaskOutput` 仅为旧历史回放保留
- 开关：`autobots.agent.background.auto-continuation`（默认 true）、`autobots.agent.channel.terminal-push`（默认 true）；迁移脚本 `db/migrations/20261103_async_subagent_result.sql`
- 详见 `docs/plans/archive/2026-11/async-subagent-result-auto-continuation-plan.md`（本地规划文档；当前 `docs/` 已通过 `git add -f` 纳入 Git）
