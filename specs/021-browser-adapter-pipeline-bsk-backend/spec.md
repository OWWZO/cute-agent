# Feature Specification: 浏览器适配器管线与 bsk 后端替换（云端浏览器版）

**Feature Branch**: `[021-browser-adapter-pipeline-bsk-backend]`
**Created**: 2026-10-19
**Revised**: 2026-10-19（v2：云端浏览器架构 + bsk CLI TS 重写范围确认）
**Status**: Draft
**Input**: User description:
> "基于已有 OpenCLI 增加 bsk 后端：OpenCLI 现有驱动层**不删除、保持可用**，新增一套 TypeScript 实现的 bsk CLI（BskClient + 命令层）与 `IPage` 实现（ReactorPage）；bsk 扩展装在云端浏览器里，通过 Java 后端 WS 网关驱动；pipeline 通过 `IPage` 接口编排，同时获得『可复用站点适配器』与『bsk 强原语』。两套后端并存、可切换。"

> **并存模式（本次执行范围）**：本轮**禁止删除** OpenCLI 的 `src/browser/**`、`src/daemon*.ts`、`browser-extension/`。所有改造以"新增文件 + 新增切换开关"的方式进行。

> **bsk 重写范围（用户已确认）**：**只重写 Rust CLI 的"发请求的那一层"**（命令层 `cli/` + IPC 客户端 `ipc_client.rs`），表现为 **CLI 与库双形态**。**不重写** bsk 的 `daemon/`（14,312 行）、`skill_install/`（3,291 行）、浏览器扩展（30,414 行 TS）、`bsk-protocol/` 的服务端逻辑。

> **扩展打包（Phase 4）：本次不做，用户后续自行实现。** 因此本轮所有验证走 **Phase 0 的本地 mock 扩展**路径，不依赖真实 bsk 扩展安装。

## Existing System Context *(mandatory for brownfield features)*

- **Affected Modules**:
  - `adapter-host/`（vendored OpenCLI v1.8.8，**保持现有功能可用**，本次新增 bsk 后端）
  - `browser-extension/`（Reactor Browser fork，**本次保留不动**，仅作为 OpenCLI 后端链路）
  - `Reactor-agent-trigger` / `Reactor-agent-case` / `Reactor-agent-infrastructure`（Java 侧扩展 bsk WS 网关）
- **Existing Capabilities to Reuse**:
  - OpenCLI `src/pipeline/`（executor + registry + template + steps，1,357 行）
  - OpenCLI `src/registry.ts`（`cli()` / `Strategy` 运行时注册机制）
  - OpenCLI `clis/`（1,366 个站点适配器 + `cli-manifest.json`）
  - **Java 侧已有 `BrowserRelayHub` WS 基础设施**（配对、握手拦截器、帧映射、边界测试齐备）——**本次扩展而非新建**
  - bsk 扩展 `apps/extension/src/`（30,414 行 TS，MIT，浏览器能力全量）
  - `crates/bsk-protocol/`（Rust 类型 + `dump-schema` 导出器）
- **Out of Scope**（本轮明确不做）:
  - **不删除** OpenCLI `src/browser/**`、`src/daemon*.ts`、`browser.test.ts`
  - **不删除** `browser-extension/`
  - **不重写 bsk 的 Rust daemon**（14,312 行）——其职责由 Java 中继 + 扩展直接承担
  - **不重写 bsk 的 `skill_install/`**（3,291 行）——那是往本地 agent harness 装 skill 文件，与浏览器链路无关
  - **Phase 4 扩展打包延后**（用户后续自行实现）
  - 不改 `ui/`、不改数据库表结构、不改现有 Agent 执行主链路
  - 不一次性迁移全部 1,366 个适配器（首期只验证 4 个站点）
  - **不修改任何现有适配器的业务代码**（零改动复用是硬约束）

## 术语表

| 术语 | 含义 |
|---|---|
| **TS 编排层** | 改造后的 `adapter-host`，含 pipeline + adapters + bsk 命令层 |
| **BskClient** | TS 实现的 bsk wire protocol 客户端（WS 长连接 + id 关联 + cancel） |
| **bsk 命令层** | TS 重写的 `bsk click` / `bsk fill` 等命令，**双形态**：CLI 子命令 + 可 import 的函数 |
| **ReactorPage** | `IPage` 的 bsk 后端实现 |
| **Java WS 网关** | 扩展现有 `BrowserRelayHub`，新增 bsk 协议握手与多浏览器实例路由 |
| **browserInstanceId** | 一台云端浏览器的稳定身份，来自 bsk 扩展握手帧 |

---

## User Scenarios & Testing *(mandatory)*

### User Story 1 - 复用站点适配器而摆脱 OpenCLI 弱原语 (Priority: P1)

作为 Reactor 的开发者，我希望保留 OpenCLI 的 pipeline 站点适配机制（1,366 个适配器 + 声明式编排），同时把执行后端换成 bsk 的浏览器原语，这样我既能复用现成的站点逻辑，又不必忍受 OpenCLI 点击"假成功"与 state 信息贫乏的问题。

**Why this priority**: pipeline 是 OpenCLI 唯一架构上不可替代的资产；bsk 架构上永远长不出这一层（`clap` 编译期固定命令、零插件机制）。两者的价值正好互补。

**Independent Test**: 在不改动 OpenCLI 现有代码的前提下，新增 bsk 后端目录并跑通一个纯数据 pipeline。

**Acceptance Scenarios**:

1. **Given** OpenCLI 现有文件（`src/browser/**`、`src/daemon*.ts`）保持原样未被删除，**When** 新增 `src/bsk/**` 与 `src/page/**`，**Then** `npx tsc --noEmit` 必须无新增报错
2. **Given** 一个仅含 `map`/`limit`/模板表达式的 pipeline，**When** 传入 `page = null` 执行，**Then** 必须返回正确的结构化结果
3. **Given** 1,366 个适配器定义，**When** 重新生成 manifest，**Then** 条目数必须与改造前一致（1,366）
4. **Given** 既有 OpenCLI 浏览器命令（`browser state` / `browser eval` 等），**When** 改造完成后执行，**Then** 必须仍然可用（并存回归）

---

### User Story 2 - bsk 命令层 TS 重写（CLI + 库双形态） (Priority: P1)

作为使用者，我希望有一套 TypeScript 实现的 bsk 命令层，既能当 CLI 用（`bsk click @e3 --browser xxx`），又能当库用（`import { click } from './bsk'`），这样 AI 编排可以直接进程内调用，不必 fork 进程。

**Why this priority**: 原 Rust CLI 只能靠 spawn 进程 + stdout 传值，TS 化后可直接 `import`，且能跑进 pipeline 引擎。这是用户明确要求"两者都要"的核心价值。

**Independent Test**: 从 TS 命令层调用 `click()` 与从 CLI 执行 `bsk click`，二者到达同一份实现，返回同一结构。

**Acceptance Scenarios**:

1. **Given** bsk 命令层已实现，**When** 执行 `node dist/src/bsk-cli.js click @e3 --browser b1 --session s1`，**Then** 必须发出 `tool.click` 帧并拿到 `ClickResult`
2. **Given** bsk 命令层已实现，**When** 在代码里 `import { click } from '../bsk/index.js'` 并调用，**Then** 必须返回同一 `ClickResult` 对象（不是 JSON 字符串）
3. **Given** 用户按 Ctrl-C 取消，**When** 命令正在等待响应，**Then** 必须发送 `cancel {rpc_id}` 并在 2s 内返回结构化取消错误（不挂起到 35s 超时）
4. **Given** 底层连接断开，**When** 命令正在飞行中，**Then** 必须立即返回 `extension_disconnected` 错误，而非静默等超时

---

### User Story 3 - 通过 Java WS 网关驱动云端浏览器上的 bsk 扩展 (Priority: P1)

作为系统架构师，我希望 Java 后端作为 WS 网关，把 TS 层的 RPC 帧转发给云端浏览器上的 bsk 扩展，这样浏览器在容器里、编排在服务器上，且容器零入站端口。

**Why this priority**: 这是整套架构的连通前提。

**Independent Test**: mock 扩展连上 Java WS → 发 `system.handshake` → 通过握手 → `session.start` 拿到 `session_id` → `tool.navigate` 成功。

**Acceptance Scenarios**:

1. **Given** mock bsk 扩展已连上 Java 网关，**When** 发送 `system.handshake`，**Then** 必须按 `evaluate_handshake_compat` 规则回应（major 不符必须 Reject）
2. **Given** 网关已注册 `browserInstanceId → WS 连接`，**When** TS 层发来带 `session_id` 的 `tool.navigate`，**Then** 必须路由到正确的浏览器实例并原样转发，**不得解析协议内容**
3. **Given** 用户浏览器关闭或扩展断开，**When** TS 层继续发 RPC，**Then** 必须返回结构化错误（而非静默超时）
4. **Given** 同一 sessionId 并发 10 个 RPC，**When** 全部到达网关，**Then** 必须串行转发（对齐 bsk daemon `queue.rs` 语义）

---

### User Story 4 - 用 bsk 原语实现一个可运行的站点适配器 (Priority: P1)

作为使用者，我希望 `bilibili.hot` 这类适配器能通过 bsk 后端跑通，这样我能确认整条链路（pipeline → IPage → BskClient → Java → 扩展 → CDP）真实可用。

**Independent Test**: 执行 `bilibili.hot --limit 3`，返回 3 条真实热榜数据（含 title/author/bvid）。

**Acceptance Scenarios**:

1. **Given** 会话已建立，**When** 执行 `navigate` step，**Then** 必须打开目标 URL 并等待 `load`
2. **Given** 页面已加载，**When** 执行 `evaluate` step 发起带 `credentials:'include'` 的 fetch，**Then** 必须拿到真实 JSON 数据（`ok:true` + `value`）
3. **Given** 拿到原始数据，**When** 执行 `map`/`limit` step，**Then** 必须输出符合 `columns` 声明的结构化行
4. **Given** 适配器执行完毕，**When** 回传 Java，**Then** 结果必须落 `ai_agent_tool_invocation` 与对应 `ai_agent_tool_output_*` 表

---

### User Story 5 - 保留 OpenCLI 原后端作为可切换的第二实现 (Priority: P2)

作为开发者，我希望 OpenCLI 原语后端与 bsk 后端以两套 `IPage` 实现并存，这样在 bsk 链路出问题时可回退，也便于对比两者差异。

**Independent Test**: 同一 pipeline 分别用 `OpenCliPage` 与 `ReactorPage` 执行，均返回结果；切换后端无需修改任何适配器。

**Acceptance Scenarios**:

1. **Given** `IPage` 接口已抽出为独立契约，**When** 实现两个 driver，**Then** 二者必须都能通过同一份 pipeline 测试
2. **Given** 环境变量 `BROWSER_BACKEND=bsk|opencli`，**When** 启动编排层，**Then** 必须能切换且无需修改任何适配器代码
3. **Given** 默认未配置 `BROWSER_BACKEND`，**When** 执行原有命令，**Then** 必须走 OpenCLI 原链路（**向后兼容，行为不变**）

---

### User Story 6 - 清理废弃资产 (Priority: P3，**本次不做**)

本轮只需确认 OpenCLI 链路仍完整可用，且新增代码与旧代码无命名/模块冲突。删除动作需用户另立变更。

---

## Requirements

### Functional Requirements

- **FR-001**: 系统必须保留 OpenCLI 的 pipeline 引擎与现有驱动层，**新增代码不得破坏既有链路**
- **FR-002**: 系统必须将 `IPage` 接口抽为独立契约文件（50 个方法，26 个可选）；**现有实现继续保留不得删除**
- **FR-003**: 系统必须新增 `ReactorPage implements IPage`，通过 `BskClient` 驱动 bsk 扩展
- **FR-004**: **bsk 命令层必须重写为 TypeScript，且同时提供 CLI 与库两种形态**：
  - CLI 形态：`bsk <subcommand> [args]` 可独立执行，支持 `--json`
  - 库形态：`import { click, fill, navigate } from './bsk'` 可进程内调用，直接返回结构化对象
  - 两种形态**必须到达同一份实现**，不得复制逻辑
- **FR-005**: TS 命令层覆盖的 bsk 子命令（**至少**）：
  `navigate` `navigate-back` `navigate-forward` `reload` `click` `hover` `wheel` `scroll-to` `focus` `blur` `fill` `press` `select` `upload` `download` `snapshot` `observe` `get-html` `evaluate` `screenshot` `console` `network` `wait-for-navigation` `wait-ms` `request-help` `session` `tab` `browsers` `emulate` `window`
  **不覆盖**（本地机器专属，本轮不做）：`daemon` `doctor` `status` `logs` `update` `install-skill` `record` `debug`
- **FR-006**: `BskClient` 必须实现 **WS 长连接**（非每次调用新建连接），并支持：`id` 关联、超时、断连、`cancel {rpc_id}`
- **FR-007**: `BskClient` 必须实现 bsk wire protocol 的最小可用子集：`system.handshake`、`session.start_tracked`、`session.stop`、`session.list` 及 FR-005 列出的全部 `tool.*`
- **FR-008**: Java 后端必须**扩展现有** `BrowserRelayHub`（不新建 WS 服务端），新增：bsk 协议握手网关、`browserInstanceId` 路由、按 sessionId 串行队列
- **FR-009**: Java 网关**不得解析协议体**，只按路由键转发。bsk 协议升级时 Java 零改动
- **FR-010**: bsk 扩展的 WS 地址配置（Phase 4）**本轮不做**，用户后续自行实现。本轮验证走 mock 扩展
- **FR-011**: 适配器执行结果必须落入 Execution Ledger（`ai_agent_tool_invocation` + `ai_agent_tool_output_*`）
- **FR-012**: 系统必须提供 `OpenCliPage` 作为第二后端实现（复用现有 `src/browser/page.ts`，**不删除原文件**），可通过 `BROWSER_BACKEND` 切换
- **FR-013**: 重新生成的 `cli-manifest.json` 条目数必须与改造前一致（1,366）
- **FR-014**: **禁止修改 `clis/` 下任何适配器的业务代码**；OpenCLI 与 bsk 的返回值差异一律在 driver 层抹平
- **FR-015**: 默认后端必须是 `opencli`，保证未显式切换时行为与改造前完全一致

### Key Entities

- **IPage**：编排层与浏览器后端的唯一契约（50 方法）
- **BskClient**：bsk wire protocol 的 TS 客户端，持有 WS 长连接与请求-响应关联
- **bsk 命令层**：TS 化的 `bsk` 命令集合，双形态（CLI + 库）
- **ReactorPage / OpenCliPage**：`IPage` 的两个实现
- **SessionRoute**：Java 侧的 `sessionId / browserInstanceId → WS 连接` 映射
- **Command**：pipeline 注册表里的一个声明式适配器

---

## Success Criteria

| 指标 | 目标 |
|---|---|
| **OpenCLI 链路不回归**（最高优先） | `src/browser/**`、`src/daemon.ts` 仍存在；`browser state` / `browser eval` 等原有命令仍可用 |
| pipeline 可独立执行 | 新增代码后，纯数据 pipeline（`page=null`）仍返回正确结果 |
| 适配器定义完整性 | `cli-manifest.json` 条目数 = 1,366；`clis/` 零改动 |
| **bsk 命令层双形态** | CLI 与库调用到达同一实现，返回同一结构 |
| **握手成功** | mock 扩展经 `system.handshake` 通过兼容性校验 |
| 端到端跑通（bsk） | `bilibili.hot --limit 3` 经 bsk 后端返回 3 条真实数据 |
| 双后端可用 | 同一 pipeline 在 `ReactorPage` 与 `OpenCliPage` 下均返回结果 |
| 取消语义 | Ctrl-C 后 2s 内返回结构化取消错误 |
| 断连语义 | 连接断开后 RPC 立即失败，非静默超时 |
| 会话隔离 | 两个并发 session 互不干扰 |
| 账本落库 | 每次适配器执行产生 `ai_agent_tool_invocation` 记录 |

---

## Assumptions

1. bsk 扩展（MIT）可重新打包并分发——**但本轮不做，由用户后续实现**
2. 用户浏览器为 Chromium >= 125（bsk 的 `minimum_chrome_version`）
3. bsk wire protocol 可从 `crates/bsk-protocol/` 的 Rust 类型完整逆向
4. Java 后端**已有** `BrowserRelayHub` WS 基础设施（配对/握手/帧映射/边界测试），本轮做扩展而非新建
5. 首期只需跑通 `cookie` strategy 适配器。**已实测影响面（修正版）**：`clis/` 下 1,959 个文件中 976 个用 `evaluate`，其中仅 94 个依赖 `unwrapEvaluateResult` 的返回值信封（driver 层抹平即可）；
   **28 个非测试文件**调用 `page.click` / `page.fillText` / `page.typeText` / `page.pressKey`，需 `ReactorPage` 正确合成 IPage 返回值结构（`matches_n` / `match_level` / `filled` / `verified` 等）才能零改动复用
6. **`tool.wait_ms` 是 daemon-only 方法**：扩展经 Java 中继访问时返回 `unknown_method`。`ReactorPage.wait` 必须改为「客户端 sleep + `tool.evaluate` 轮询」
7. **`tool.upload` / `tool.download` 在 remote 会话下被扩展拒绝**：文件 staging 属 daemon 本地能力，本轮不支持，`ReactorPage` 抛 `NotImplementedError`
8. **扩展与 CLI 职责不同**：扩展在 WS 新连接上发 `system.handshake` 作第一帧；TS CLI 客户端**不发**握手（它对应 Rust CLI 的 IPC 客户端角色）
9. Linux 容器（滚动更新问题：#13）

## Dependencies

- bsk 源码（本地副本：`D:\Java Code\ai-agent\Reactor-agent\BrowserSkill`）
  - `crates/bsk-protocol/` ← 类型与 Schema 权威来源
  - `crates/bsk-cli/src/cli/**` + `ipc_client.rs` ← 命令层重写来源
  - `apps/extension/**` ← 不改
- OpenCLI v1.8.8（`adapter-host/`）
- Node >= 20.18.1
- Chromium >= 125

## Out of Scope（再次强调）

- **不删除 OpenCLI 任何现有文件**（`src/browser/**`、`src/daemon*.ts`、`browser-extension/`）
- **不重写** bsk `daemon/`（14,312 行）、`skill_install/`（3,291 行）、扩展（30,414 行 TS）
- **Phase 4 扩展打包**（用户后续自行实现）
- 不重写 bsk 的 Rust CLI 的本地运维面：`daemon` `doctor` `status` `logs` `update` `install-skill`
- 不迁移全部 1,366 个适配器，首期 4 个站点（bilibili / zhihu / xiaohongshu / weibo）
- 不改前端 `ui/`

## 后续清理（**本次不执行**）

以下条件**全部满足**后，才可考虑删除：

1. bsk 链路已端到端跑通至少 4 个站点适配器
2. 双后端切换验证通过，且 `BROWSER_BACKEND=bsk` 稳定运行一段时间
3. 用户明确确认不再需要 OpenCLI 原链路

届时清理项：
```
adapter-host/src/daemon.ts
adapter-host/src/daemon-utils.ts
adapter-host/src/browser/**          (含 OpenCliPage)
browser-extension/                   (Reactor Browser fork)
```

**在这之前，任何 Agent 不得删除上述文件。**
