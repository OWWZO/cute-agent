# Kernel Browser Per-User Session 开发计划

> 给实现 Agent 的完整开发计划。先读本文件，再改代码；按任务顺序实现并逐项验证。
> 架构决策已确认：Java 管理每用户一个持久 Kernel browser session；OpenCLI 使用现有 browser 命令与 `IPage`，通过 `CDPBridge` 连接 Kernel CDP WebSocket。

**Goal:** 为每个 Reactor 用户建立一个可跨 Agent run 复用的 Kernel 云端浏览器。每次工具调用结束时只关闭 OpenCLI 的 CDP WebSocket，不删除云端浏览器；显式断开、账号生命周期结束或 Kernel idle timeout 到期时才删除/失效。

**Out of scope:** 本机 BrowserTool / Browser Relay 改造、E2B DesktopControl、OpenCLI JS-only codegen、Kernel Browser Profile、对话 Execution Ledger 变更。

---

## 0. 给实现 Agent 的硬约束

- 开始实现前读取根 `AGENTS.md`、根 `CLAUDE.md`，以及实际涉及的 `domain`、`infrastructure`、`app`、`trigger`、`types` 模块 `CLAUDE.md`。
- 数据库或部署配置变更前加载 `reactor-deployment-config-sync` skill。Live MySQL 是 schema 真相源；`schema.sql` 是同步快照。
- 当前 worktree 有大量未提交改动，包括 `RequestDesktopControl` / E2B DesktopControl 相关代码。不要覆盖、整理或顺手修改这些改动。Kernel Browser 是独立能力。
- **每用户一条映射**：浏览器 owner 使用 Reactor 当前稳定身份键；v1 优先使用 Agent 上下文中的 `visitorId`，不能使用 `requestId`、`sessionId` 或 run ID。
- **run 结束不删除浏览器**：OpenCLI 进程退出只断开 CDP WebSocket。Java 不在 Agent run 的 `finally` 中删除 Kernel browser。
- Java 负责 Kernel API、session 映射持久化和显式删除；OpenCLI 负责通过 `IPage` 执行 browser 命令并连接 CDP WebSocket。
- `KERNEL_API_KEY` 只存在 Java 服务端。OpenCLI 子进程只收到当前 session 的 `OPENCLI_CDP_ENDPOINT`，不得记录或返回该 endpoint（它含 session 访问凭据）。
- 不新增 Kernel Profile、不保存 cookie/state 文件、不将浏览器 session 写入 Execution Ledger，也不引入第二套 Agent 执行账本。
- 第一阶段必须先验证 Kernel `cdp_ws_url` 与现有 OpenCLI `CDPBridge` 的协议兼容性。若要改造，只在 OpenCLI CDP 连接适配内完成，不能转成 Java 自己实现 CDP WebSocket。

---

## 1. 已敲定决策

| 决策 | 结论 |
|---|---|
| Agent 工具 | 新增独立 `KernelBrowserTool`；不替换或合并现有 `BrowserTool` |
| OpenCLI 职责 | 复用现有 browser 命令解析、`IPage` 操作和错误/结果语义；不新增 JS 文件生成模式 |
| 浏览器连接 | OpenCLI 进程使用 `OPENCLI_CDP_ENDPOINT=<cdp_ws_url>`；`runtime.ts` 选择 `CDPBridge` |
| Kernel API 职责 | Java 创建、查询、持久化和显式删除 Kernel browser session |
| session 所有者 | 每个稳定用户身份一条 Kernel browser；跨 Agent run 复用 |
| WebSocket 生命周期 | 每次 OpenCLI browser 命令连接并执行；命令结束关闭 WebSocket；不删除 Kernel browser |
| idle timeout | 创建时设为 Kernel 最大值 259200 秒（72 小时）；到期前 standby 保留状态，超时后 Kernel 删除 |
| Profile | 本期不使用。Kernel browser session 存活时页面状态随原 browser 保留；session 过期后状态丢失 |
| 本机 Browser Relay | 不参与 Kernel 工具；现有本机 `BrowserTool` 行为保持不变 |
| E2B DesktopControl | 不复用、不改写；它仍是另一种用户桌面控制能力 |
| 账本 | 不新增或修改 Execution Ledger / tool-output 表语义；新增的仅是外部 browser 资源映射元数据 |

---

## 2. Kernel 生命周期与约束

Kernel 文档确认：

- CDP / WebDriver / Live View 连接全部断开后，browser 约 5 秒进入 standby；browser state 保留，standby 不收 browser usage 费用。
- `timeout_seconds` 倒计时从进入 standby 后开始；默认 60 秒，最大 259200 秒（72 小时）。
- standby browser 仍占用 organization 的 concurrent browser 配额。
- `GET /browsers/{id_or_name}` 可查询 session 并取得当前 `cdp_ws_url`；若返回 404，说明 session 已被删除或不可用。

官方文档：

- [Standby Mode](https://www.kernel.sh/docs/browsers/standby)
- [Termination & Timeouts](https://www.kernel.sh/docs/browsers/termination)
- [Get Browser Session Details](https://www.kernel.sh/docs/api-reference/browsers/get-browser-session-details)
- [Pricing & Limits](https://www.kernel.sh/docs/info/pricing)

**产品边界：** 不用 Profile 时，只能复用尚未被 Kernel 删除的同一个 browser session。超过 72 小时无活动后，Java 可以重建 browser，但无法恢复已删除 browser 中的页面状态或登录状态。持久登录态超出这一生命周期时，必须另行评审是否引入 Profile。

**容量边界：** 每个用户一个 standby browser 会占一个并发额度，即使 standby 不计 usage 费用。上线前按实际用户数核对 Kernel 套餐额度；不能把“standby 免费”解释为“standby 不占资源”。

---

## 3. 当前实现与复用点

当前本机 `BrowserTool`：

```text
Agent -> BrowserTool (Java)
      -> Java 启动 OpenCLI
      -> OpenCLI BrowserBridge/daemon relay
      -> Java BrowserRelayHub WebSocket
      -> 用户浏览器扩展 -> 本机 Chrome/Edge
```

代码事实：

| 路径 | 现状 / 复用点 |
|---|---|
| `Reactor-agent-domain/.../runtime/tool/browser/BrowserTool.java` | Java 通过 `CliExecutionPort` 启动 OpenCLI；强依赖 Browser Relay 在线；注入 `OPENCLI_RELAY_URL`。新工具可参考进程调用和结果封装，不复用 relay 分支 |
| `Reactor-agent-domain/.../runtime/tool/factory/AgentToolCollectionFactory.java` | 现有 `registerBrowserTool` 在本机扩展在线时注册。新增独立 `registerKernelBrowserTool`，不得增加或改写本机工具的注册条件 |
| `adapter-host/src/runtime.ts` | `OPENCLI_CDP_ENDPOINT` 非空时选择 `CDPBridge`，这是目标执行路径 |
| `adapter-host/src/browser/cdp.ts` | 现有 CDP `IPage` 实现；会直接连接 WebSocket 并初始化页面 domain。需先验证是否兼容 Kernel browser-level `cdp_ws_url` |
| `adapter-host/src/execution.ts` | OpenCLI browser 命令执行和 `browserSession` 生命周期；CLI 命令结束会调用 BrowserFactory `close()` |
| `adapter-host/src/cli.ts`、`adapter-host/src/browser/**` | 现有 browser 命令、`IPage` 操作、DOM refs、结构化结果与错误语义，Kernel 工具应复用 |
| `Reactor-agent-infrastructure/.../HostProcessCliAdapter.java` | 实际 `ProcessBuilder` 执行端；Java 通过现有 `CliInvocation.env` 向 OpenCLI 注入 endpoint |

目标链路：

```text
Agent
  -> KernelBrowserTool
  -> Java KernelBrowserSessionService
       -> MySQL owner/session 映射
       -> Kernel HTTP API: create / get / delete
  -> Java 启动 OpenCLI，注入 OPENCLI_CDP_ENDPOINT
  -> OpenCLI browser command -> IPage -> CDPBridge
  -> WSS Kernel browser
  <- OpenCLI stdout -> Java ToolResultPayload -> Agent
```

OpenCLI 的 `CDPBridge.close()` 只负责断开本次 CDP WebSocket，不应调用 Kernel 删除 API。Kernel browser 是否进入 standby / 到期删除由 Kernel 管理；显式删除由 Java session service 执行。

---

## 4. 持久化与 session API 契约

### 4.1 Owner key

- v1 使用 `AgentContext` / 请求上下文已有的稳定 `visitorId` 作为 `owner_key`。
- 不用 `sessionId`（对话 session）、`requestId`（单次请求）或 OpenCLI browser 命令里的 CLI session 名作为 owner key。
- owner key 应是不可猜测的内部身份值；Kernel browser 名称使用 owner key 的稳定 hash，避免将身份值放进第三方资源名。
- 如系统已有稳定登录用户 ID 且匿名 visitor 迁移语义明确，可以在实现前调整 owner-key resolver；不得直接把两种 ID 混用导致同一用户多浏览器。

### 4.2 建议的附属资源映射表

新增 `ai_agent_kernel_browser_session`，仅记录 Reactor owner 与 Kernel 外部 browser 资源的关系，不记录消息、工具调用或对话执行事实。

建议字段：

| 字段 | 语义 |
|---|---|
| `id` | 本地主键 |
| `owner_key` | 稳定 owner identity，唯一 |
| `kernel_session_id` | Kernel browser session ID，唯一 |
| `kernel_browser_name` | 基于 owner hash 的稳定名称，用于并发创建冲突后的恢复 |
| `last_used_at` | 最近一次成功取得 CDP endpoint / 执行 browser 命令的时间 |
| `created_at` / `updated_at` | 标准审计时间 |

不要保存 `cdp_ws_url`：该 URL 带短期/会话访问凭据，应从 Kernel `GET /browsers/{id}` 按需获取。不要保存 API key、cookie 或浏览器页面内容。

### 4.3 Java 侧 session service 行为

`resolveForOwner(ownerKey)`：

1. 校验 owner key，按 owner 查询映射行，并取得该 owner 的并发锁。
2. 若存在 `kernel_session_id`，调用 Kernel `GET /browsers/{session_id}` 获取最新 session 信息和 `cdp_ws_url`。
3. GET 成功：更新 `last_used_at`，返回 session ID、当前 endpoint，以及创建时返回的 `browser_live_view_url`（若 UI/工具需要）。
4. GET 404：session 已被 Kernel idle timeout 删除。尝试按稳定 `kernel_browser_name` 查询；不存在时创建新 browser 并更新映射。此分支必须标记为“browser 已重建、原页面状态不再保留”。
5. 首次创建：`POST /browsers`，设置稳定 `name` 和 `timeout_seconds=259200`；不附加 Profile。持久化返回的 `session_id` 后再向调用方返回 endpoint。
6. 首次创建发生并发冲突时，使用稳定名称读取已创建的 browser 并写入映射，不能创建两个 browser 后丢弃其中一个。

显式删除：通过 owner-scoped service 删除 Kernel browser，再删除本地映射。删除操作应幂等；Kernel 已返回 404 时仍清除本地映射。

---

## 5. 分步实现

按顺序执行。每一步先补契约测试，再实现。CDP 兼容性 POC 未通过前，不开始大范围工具接线。

### Step 1 — Kernel CDPBridge POC

**Files:**

- 新增或扩展：`adapter-host/src/browser/cdp.test.ts`
- 如需适配：`adapter-host/src/browser/cdp.ts`、`adapter-host/src/runtime.ts`
- 参考：`adapter-host/src/execution.ts`、`adapter-host/src/runtime.test.ts`

- [ ] 创建一条短生命周期 Kernel browser，读取 `cdp_ws_url`。
- [ ] 单独运行 OpenCLI 现有命令，设置 `OPENCLI_CDP_ENDPOINT`，验证 `browser state` / `browser get title` / 一个写操作。
- [ ] 验证 Kernel endpoint 的协议层级。若它是 browser-level endpoint，确定 `Target.attachToTarget` / CDP session routing 的实现位置；需要改造时只改 OpenCLI 的 CDP transport/`IPage` 适配。
- [ ] 验证 OpenCLI 退出后 WebSocket 已关闭，但 Kernel `session_id` 仍可 GET，并能重新连接同一 browser。
- [ ] 验证重连后的 active tab 和 DOM refs 行为；若页面 target 选择不稳定，固定 target 解析/选择策略并测试。
- [ ] 删除 POC browser，避免留下计费资源。

**Gate:** 只有 `IPage` 命令能通过 Kernel CDP endpoint 实际读写页面，且断开 WebSocket 不删除 session，才进入 Step 2。

### Step 2 — Session mapping persistence

**Files:**

- Create: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/po/AiAgentKernelBrowserSession.java`
- Create: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/dao/IAiAgentKernelBrowserSessionDao.java`
- Create: `Reactor-agent-infrastructure/src/main/resources/mybatis/mapper/kernel_browser_session_mapper.xml`
- Create: `db/migrations/20260929_ai_agent_kernel_browser_session.sql`
- Modify: `Reactor-agent-app/src/main/resources/db/schema.sql` (sync snapshot only after live DDL)
- Add relevant DAO/repository tests under `Reactor-agent-app/src/test/java/org/wwz/ai/test/`

- [ ] Implement the owner-to-Kernel-session mapping with unique owner and Kernel session constraints.
- [ ] Do not add any run ID, tool invocation, user message, or response content to this table.
- [ ] Ensure concurrent first use for one owner cannot persist competing browser sessions. Use stable Kernel browser names as a recovery/idempotency aid; use the repository's existing multi-instance lock approach if one exists.
- [ ] Add an explicit owner-scoped delete operation for user reset/account cleanup.
- [ ] Apply DDL to the authoritative live MySQL before synchronizing the initialization snapshot; document migration/rollback behavior.

### Step 3 — Kernel API session manager

**Files:**

- Create domain port: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/adapter/port/KernelBrowserSessionPort.java`
- Create infrastructure adapter/service for Kernel REST API and mapping repository
- Create config: `Reactor-agent-types/src/main/java/org/wwz/ai/types/agent/config/KernelBrowserProperties.java`
- Modify: `Reactor-agent-domain/.../runtime/ReactorRuntimeDependencies.java`
- Modify: `Reactor-agent-app/.../config/reactor/ReactorRuntimeAutoConfiguration.java`

- [ ] Keep Kernel REST details in infrastructure. The domain/tool sees a narrow port that resolves an owner to current browser session metadata and can delete that owner's browser.
- [ ] Use existing infrastructure HTTP client patterns; do not add a Kernel SDK dependency unless the current HTTP abstractions cannot express the required calls.
- [ ] Configure `KERNEL_API_KEY` server-side. Never put it in OpenCLI args/env, logs, `ToolResultPayload`, or ledger observations.
- [ ] Call `GET /browsers/{id}` on reuse to obtain a fresh `cdp_ws_url`; do not persist signed endpoint URLs.
- [ ] On 404, reconcile by stable name if possible; otherwise create a replacement and report state loss. Do not silently claim the old browser was resumed.
- [ ] On create, set maximum supported idle timeout (72 hours) for the agreed v1 policy and omit Profile configuration.
- [ ] Redact `cdp_ws_url` query credentials from all exception messages and structured errors.

### Step 4 — New Agent tool using OpenCLI `CDPBridge`

**Files:**

- Create: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/KernelBrowserTool.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/factory/AgentToolCollectionFactory.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/ReactorRuntimeDependencies.java`
- Modify relevant factory/tool tests under `Reactor-agent-app/src/test/java/org/wwz/ai/test/`

- [ ] Register a separate tool name (for example `kernel_browser`) with the existing OpenCLI browser argv and timeout shape.
- [ ] Reuse `CliExecutionPort`, `CliInvocation`, OpenCLI command/prefix/output settings, and standard `ToolResultPayload` mapping.
- [ ] Resolve the current owner through the agreed stable identity key and call the Kernel session port before starting OpenCLI.
- [ ] Inject only `OPENCLI_CDP_ENDPOINT` and required non-secret OpenCLI settings into the child process. Do not set `OPENCLI_RELAY_URL`, `OPENCLI_RELAY_SECRET`, or local visitor Relay routing variables.
- [ ] `HostProcessCliAdapter` currently inherits the Java process environment before applying `CliInvocation.env`; omitting `KERNEL_API_KEY` from `env` is therefore insufficient. Add a narrow child-environment exclusion/allowlist mechanism and ensure the Kernel invocation removes `KERNEL_API_KEY` before starting OpenCLI. Test the actual child environment.
- [ ] Do not check `BrowserRelayPort.isOnline()` when registering or executing this tool.
- [ ] Use OpenCLI's normal browser command parser and `IPage` operations. Do not add a JS-only emit mode or a second browser command implementation.
- [ ] Preserve current sensitive-output redaction and artifact behavior where applicable; never return/log `cdp_ws_url`.
- [ ] Serialize writes to one owner's browser across overlapping tool calls. Verify deployment replica count; an in-process lock alone is insufficient if multiple backend replicas can receive the same owner concurrently.

### Step 5 — Owner-scoped lifecycle API and user controls

**Files:**

- Create an application service in `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/kernelbrowser/` for ensure/status/reset operations.
- Create owner-scoped endpoints under `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/`, for example:
  - `POST /api/agent/kernel-browser/ensure` — create or resolve the current owner's browser and return a short-lived `browser_live_view_url` for human login/inspection.
  - `GET /api/agent/kernel-browser/status` — report whether a Kernel session currently exists and its last-used time; do not return the CDP endpoint.
  - `DELETE /api/agent/kernel-browser/session` — explicitly delete the current owner's browser and mapping; idempotent.
- Create a separate `KernelBrowserChip` / service in `ui/src/components/GeneralInput/` and `ui/src/services/` for opening the remote Live View and explicitly resetting the Kernel browser. Do not reuse or relabel `BrowserRelayChip`.
- Integrate account/visitor revocation with the owner-scoped delete operation where the existing identity lifecycle provides a stable hook.

- [ ] Confirm there is no delete call in the Agent run success/failure/stop `finally` path.
- [ ] OpenCLI `BrowserFactory.close()` must close only the CDP WebSocket; assert it never invokes Kernel `DELETE /browsers/{id}`.
- [ ] Explicit reset calls Kernel delete and clears the owner mapping idempotently.
- [ ] Return `browser_live_view_url` only to a request carrying the same Reactor owner identity; never put it in the Agent tool result, LLM observation, ledger, or logs. Do not persist signed Live View URLs; fetch a fresh one from Kernel when requested.
- [ ] Set `Cache-Control: no-store` on responses carrying a signed Live View URL.
- [ ] Closing the Live View and OpenCLI CDP connections returns the browser to standby; it does not delete the browser or clear its page state.
- [ ] Do not add Profile or cross-run cookie export in this phase.

### Step 6 — Configuration and deployment sync

**Files:**

- `Reactor-agent-app/src/main/resources/application-dev.yml`
- `Reactor-agent-app/src/main/resources/application-prod.yml`
- `docker-compose.yml`
- `ui/src/components/GeneralInput/KernelBrowserChip.tsx` and `ui/src/services/kernelBrowser.ts`
- deployment docs / secret examples as appropriate
- Database migration and schema snapshot from Step 2

- [ ] Add `KERNEL_API_KEY` as a backend secret; no default usable key and no frontend exposure.
- [ ] Document Kernel project/API-key setup, allowed egress to `api.onkernel.com` and Kernel browser proxy hosts, and the owner-session timeout policy.
- [ ] Explain that 72-hour standby sessions are unbilled for browser usage but count toward Kernel concurrency quota.
- [ ] Ensure the OpenCLI process can connect to the returned WSS host/port in local and container deployments.

---

## 6. Tests and acceptance criteria

### Java session manager tests

- [ ] First call for owner A creates one Kernel browser and persists its session ID/name.
- [ ] A second call for owner A reuses the same Kernel session ID and fetches a fresh CDP endpoint.
- [ ] Owner B gets a different Kernel browser.
- [ ] The management API returns Live View only to the owning identity and never returns `cdp_ws_url`.
- [ ] Kernel GET 404 triggers deterministic-name reconciliation or replacement creation, updates the mapping, and marks the browser state as reset/lost.
- [ ] Concurrent first calls for one owner do not create/persist duplicate active browsers.
- [ ] Explicit delete is idempotent and removes only the requesting owner's browser/mapping.
- [ ] API key, `cdp_ws_url`, and its JWT query value never appear in logs or returned tool payloads.

### Tool / OpenCLI tests

- [ ] Kernel tool registers when Kernel + CLI are configured even with Browser Relay offline.
- [ ] Existing `BrowserTool` still requires Relay online and its tests remain unchanged/passing.
- [ ] Kernel tool launches the configured OpenCLI process with the same browser command grammar and `OPENCLI_CDP_ENDPOINT`.
- [ ] OpenCLI selects `CDPBridge`, executes `IPage` commands, and closes the WebSocket after command completion.
- [ ] OpenCLI disconnect does not delete the Kernel browser; the next run can reconnect to the same browser.
- [ ] No `OPENCLI_RELAY_URL` is injected for the Kernel path.
- [ ] Kernel browser state survives Agent run completion and is reused by a later run before idle expiry.
- [ ] Reset deletes the browser; Kernel idle expiration is detected and reconciled.

### Real Kernel acceptance

- [ ] Use one non-production Kernel project and one test owner.
- [ ] Create the browser once, open a page with OpenCLI `browser state`, navigate/click, and end the Agent run.
- [ ] Confirm OpenCLI's WebSocket is closed, the Kernel session remains, and Kernel reports standby after the documented idle delay.
- [ ] Start a new Agent run for the same owner and confirm the same `session_id`/page state is reused after reconnect.
- [ ] Confirm standby stops browser usage billing; observe that the session still consumes one concurrency slot.
- [ ] Explicitly reset and verify Kernel session deletion plus local mapping cleanup.
- [ ] Open Live View through the owner-scoped API, close it, then verify the same browser session can be reattached.
- [ ] Validate the 72-hour expiry/recreation path with a mocked clock/API test; do not wait 72 hours in manual testing.

### Build / test commands

```bash
cd adapter-host
npm test
npm run typecheck
npm run build
```

```bash
mvn -pl Reactor-agent-app -Dtest=KernelBrowserToolTest,KernelBrowserSessionServiceTest -DskipTests=false test
mvn -pl Reactor-agent-app -am compile -DskipTests
```

```bash
cd ui
pnpm lint
pnpm build
```

Use actual test class names once created. Run focused tests first, then the relevant domain boundary tests. Tests must not require a real Kernel API key; keep live Kernel acceptance manual/opt-in.

---

## 7. Rollout risks and explicit limits

1. **CDP endpoint compatibility:** Kernel's documented endpoint is a browser CDP WebSocket. Existing OpenCLI `CDPBridge` must be proven to attach to the correct page target and route commands. This is the first implementation gate.
2. **72-hour maximum without Profile:** idle browser sessions are not indefinite. After Kernel deletes one, recreation loses the old tab/cookies/page state. Do not promise otherwise.
3. **Concurrency capacity:** standby sessions count toward organization concurrent browser limits. One browser per active owner can exhaust quota even though standby usage is free. Validate expected user count and configure Kernel plan/rollout limits before enabling broadly.
4. **Multi-instance races:** persist owner mapping in MySQL and serialize per-owner operations across replicas. Do not rely on a Java-local map/lock unless deployment is guaranteed single-replica and that assumption is documented.
5. **Credentials:** `KERNEL_API_KEY` is Java-only; the signed `cdp_ws_url` is passed only to the OpenCLI child environment and must be redacted from process diagnostics.

---

## 8. Non-goals / keep separate

- Do not alter current `BrowserTool`, `BrowserRelayHub`, `BrowserRelayWebSocketHandler`, browser pairing flow, or browser extension behavior.
- Do not connect this work to the in-progress E2B `RequestDesktopControl` / DesktopControl session flow or its `reactor-tool` sandbox lifecycle.
- Do not add Kernel MCP, Kernel Playwright HTTP execution, or JS-only code generation as an alternate browser path.
- Do not add Kernel Profile in v1.
- Do not persist browser screenshots, cookies, or page state in MySQL/Execution Ledger.
- Do not modify old message/transcript persistence paths.
