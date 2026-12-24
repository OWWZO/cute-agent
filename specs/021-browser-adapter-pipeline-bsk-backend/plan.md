# 实现计划：新增 bsk 浏览器后端（与 OpenCLI 并存）

> **并存模式（本轮执行范围）**
> 本轮**不删除** OpenCLI 任何现有代码。所有改造以"新增文件 + 新增切换开关"方式进行：
> - OpenCLI `src/browser/**`、`src/daemon*.ts` **保留原样、继续可用**
> - `browser-extension/`（Reactor Browser fork）**保留不动**
> - 新增 `src/bsk/**`（BskClient + bsk 命令层）与 `src/page/**`（IPage 契约 + 两个实现）
> - 默认后端仍为 `opencli`，保证未切换时行为与改造前完全一致

> **bsk 重写范围（用户已确认）**
> 只重写 Rust CLI 的"发请求的那一层"：命令层 `crates/bsk-cli/src/cli/**`（15,766 行）中约 5,000 行业务命令 + `ipc_client.rs`（379 行）。
> **不重写**：`daemon/`（14,312）、`skill_install/`（3,291）、扩展（30,414 TS）、`bsk-protocol/` 服务端。
> **形态**：CLI（`bsk <cmd>`）+ 库（`import { click }`）双形态，二者必须到达同一实现。

> **Phase 4（扩展打包）本轮不做**，用户后续自行实现。本轮所有端到端验证走 **mock 扩展**。

**Feature Branch**: `[021-browser-adapter-pipeline-bsk-backend]`
**Spec**: `specs/021-browser-adapter-pipeline-bsk-backend/spec.md`
**Created**: 2026-10-19
**Revised**: 2026-10-19（v2）

---

## 目标架构

```
┌────────────────────────────────────────┐
│ ① 用户对话 (ui/)                        │
└──────────────┬─────────────────────────┘
               ↓ SSE
┌────────────────────────────────────────┐
│ ② Java 后端 (Reactor-agent-case)        │
│    Agent 决策 → 调用 adapter 工具         │
└───────┬────────────────────┬───────────┘
        │ 进程内 import      │ WS 网关
        ↓                    │ (扩展现有 BrowserRelayHub)
┌────────────────────────┐   │
│ ③ TS 编排层             │   │
│  (adapter-host 改造后)  │   │
│  ├── pipeline 引擎(保留) │   │
│  ├── adapters (1366保留)│   │
│  ├── IPage 接口         │   │
│  ├── OpenCliPage (默认) │   │
│  ├── ReactorPage        │   │
│  │     └─ BskClient ────┼───┘
│  └── bsk 命令层(新)      │      ← click/fill/navigate... 双形态
│        └─ BskClient ────┼───┐
└────────────────────────┘   │
                             ↓ WS
                ┌────────────────────────┐
                │ ⑤ bsk 扩展 (云端浏览器)  │
                │   └── chrome.debugger   │
                └────────────┬───────────┘
                             ↓ CDP
                ┌────────────────────────┐
                │ ⑥ 真实浏览器            │
                └────────────────────────┘
```

**关键点**：`bsk 命令层` 与 `ReactorPage` 共用同一个 `BskClient` 实例池，不建重复连接。

---

## Phase 0：前置验证（最高优先级）

**目标**：在写任何代码前，确认四件事成立。任一不成立则整个方案要重新评估。

### 0.1 导出 bsk 协议 Schema

**位置**：`D:\Java Code\ai-agent\Reactor-agent\BrowserSkill`

```bash
cd crates/bsk-protocol
cargo run --bin dump-schema
# 产出 schema/*.json
```

**验收**：得到 `handshake` 与全部 `tool.*` 的 JSON Schema 文件。

**说明**：该二进制已存在（`crates/bsk-protocol/src/bin/dump-schema.rs`），用 `schemars::schema_for!` 导出。这些 Schema 是 TS 层类型定义的**唯一权威来源**，不要手写。产出文件清单记录到 `specs/021-.../research.md`。

### 0.2 确认 Rust CLI 命令清单与 TS 映射边界

**动作**：逐条读 `crates/bsk-cli/src/cli/mod.rs` 的 `Command` 枚举（243 行），对照 `spec.md` 的 FR-005 清单。

**已知分类**（已实测行数）：

| 分类 | 文件 | 行数 | 本轮 |
|---|---|---|---|
| 业务命令（要重写） | `interaction.rs` 789 / `session.rs` 877 / `emulate.rs` 728 / `screenshot.rs` 439 / `navigate.rs` 417 / `tab.rs` 370 / `business_rpc.rs` 251 / `wheel.rs` 213 / `waits.rs` 203 / `upload.rs` 202 / `observe.rs` 152 / `download.rs` 140 / `network.rs` 134 / `evaluate.rs` 132 / `console.rs` 131 / `browsers.rs` 129 / `scroll.rs` 100 / `get_html.rs` 96 / `snapshot.rs` 81 / `dialogs.rs` 69 / `human_loop.rs` 188 / `window.rs` 103 / `error.rs` 612 | ~6,200 | ✅ |
| 传输层（要重写） | `ipc_client.rs` 379 | 379 | ✅ 改为 WS 长连接 |
| 命令定义（要重写） | `mod.rs` 243 | 243 | ✅ 改为 TS 注册表 |
| 本地运维（**不重写**） | `update.rs` 2207 / `update/windows.rs` 471 / `update/state.rs` 466 / `doctor.rs` 1332 / `install_skill.rs` 283 / `logs.rs` 124 / `daemon.rs` 306 / `status.rs` 153 | 5,342 | ❌ |
| 录制（后置） | `record.rs` 552 / `record/export.rs` 976 / `record_state.rs` 193 / `record_recovery.rs` 112 / `render_error.rs` 1012 | 2,845 | ❌ 本轮 |

**验收**：产出 `research.md` 中的"Rust 命令 → TS 函数"对照表，每条标注 `Method` 枚举值与 params/result 类型出处。

### 0.3 验证 pipeline 引擎可执行纯数据流程

**不删除任何文件**，直接写最小脚本验证：

```js
import { executePipeline } from './src/pipeline/executor.js';
const r = await executePipeline(null, [
  { map: { i: '${{ index }}', x: '${{ item.a }}' } },
  { limit: 2 },
], { args: {}, data: [{a:1},{a:2},{a:3}] });
// 期望: [{i:0,x:1},{i:1,x:2}]
```

**验收**：结果正确，且**既有 OpenCLI 命令仍可用**。

> **风险点**：`pipeline/steps/*.ts` 目前 import 了 `../../types.js`（拿 `IPage`）与 `../../capabilityRouting.js`、`../browser/errors.js`。抽 `IPage` 到独立文件时必须保证这些引用不破坏。**做法是新增文件而非移动**。

### 0.4 检查 pipeline 的隐式依赖

逐个检查 `src/pipeline/**` 的 import：

- `../../types.js`（IPage 类型，纯类型，OK）
- `../../capabilityRouting.js`（`BROWSER_ONLY_STEPS`，需确认是否牵入浏览器实现）
- `../browser/errors.js`（`isTransientBrowserError`，需确认）

**验收**：给出这三个模块的依赖结论。**本轮不修改这些文件**，只做记录。

### 0.5 盘点 Java 侧现有 WS 基础设施（本轮不新建）

**动作**：读以下文件，记录其职责与可复用点：

```
Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/
├── BrowserRelayHub.java                  ← register(userId, session) / onText / isOnline
├── BrowserRelayHandshakeInterceptor.java ← 握手 + 配对校验
├── BrowserRelayWebSocketConfig.java      ← 端点注册，maxSessionIdleTimeout(0)
├── BrowserRelayWebSocketHandler.java
├── BrowserRelayFrameMapper.java          ← 帧编解码
└── BrowserPairingController.java
```

**验收**：`research.md` 记录"哪些能直接复用、哪些要新增 bsk 旁路"。
已知：`BrowserRelayHub` 当前是 `userId → 单连接` 路由，bsk 需要 `browserInstanceId → 连接`（一个用户可能有多台云端浏览器）。

**Phase 0 门禁**：T0.1~T0.5 全部通过才继续。

---

## Phase 1：抽出 IPage 契约（**保留原实现，不删除**）

### 1.1 新增契约文件（不动现有文件）

**新建**：`adapter-host/src/page/ipage.ts`

把 `src/types.ts` 中现有的 `IPage` 定义（50 方法 / 26 可选）**复制**到新文件作为独立契约源。

```ts
// src/page/ipage.ts  —— 独立契约，不依赖任何浏览器实现
export interface IPage { /* 50 个方法原样保留 */ }
```

**原 `src/types.ts` 的 `IPage` 保留不动**，暂以 re-export 指向新文件（或先复制、后续再收敛）。

> **并存原则**：本轮只做"新增"，不做"移动/删除"。

### 1.2 保留清单（**以下全部不得删除**）

```
adapter-host/src/daemon.ts
adapter-host/src/daemon-utils.ts
adapter-host/src/browser/**            (34 个非测试文件 + 28 个测试)
adapter-host/src/browser.test.ts
browser-extension/                     (Reactor Browser fork)
```

**新增**（本轮产出）：

```
adapter-host/src/page/ipage.ts         # IPage 契约
adapter-host/src/page/opencli-page.ts  # 后端 A：包装现有实现
adapter-host/src/page/reactor-page.ts  # 后端 B：bsk 实现
adapter-host/src/page/index.ts         # 工厂 + BROWSER_BACKEND 切换
adapter-host/src/bsk/**                # BskClient + bsk 命令层
```

### 1.3 IPage 规模（**已实测**）

**关键数据**：`IPage` 共 **50 个方法**，其中 **26 个可选**。

**pipeline 直接依赖的 8 个**（`steps/browser.ts` 实测）：
```
click  evaluate  fillText  goto  pressKey  snapshot  typeText  wait
```

**其余 42 个**可由 `ReactorPage` 抛 `NotImplemented` 或基于 `evaluate` 组合实现。

### 1.4 验收

- `src/browser/**` **仍存在**
- `browser state` / `browser eval` 等原有命令**仍可用**
- pipeline 纯数据测试通过
- `cli-manifest.json` 重生成后条目数 = **1,366**
- `npx tsc --noEmit` 无**新增**报错

---

## Phase 2：实现 BskClient（TS）

**新建**：`adapter-host/src/bsk/`

```
src/bsk/
├── protocol.ts      # 从 Phase 0.1 的 Schema 生成类型
├── client.ts        # BskClient：WS 长连接 + 请求-响应关联
├── methods.ts       # Method 枚举（对齐 crates/bsk-protocol/src/method.rs）
├── errors.ts        # ErrorCode 映射
└── endpoint.ts      # 连接目标解析（替代 Rust 的 ensure_daemon）
```

### 2.1 Method 枚举

从 `crates/bsk-protocol/src/method.rs` 完整搬运（serde rename 值）。**实测共 59 个**（含 tool.record_*、transfer.*，此前 47 的清单漏计）：

```
system.handshake / system.ping / system.status
session.start / session.start_tracked / session.request / session.stop / session.stop_all / session.list
browser.list
tool.session_start / tool.session_stop / tool.window_resize / tool.emulate
tool.tab_list / tool.tab_create / tool.tab_close / tool.tab_borrow / tool.tab_return / tool.tab_select
tool.navigate / tool.navigate_back / tool.navigate_forward / tool.reload
tool.click / tool.hover / tool.wheel / tool.scroll_to / tool.focus / tool.blur
tool.fill / tool.press / tool.select / tool.upload / tool.download
tool.snapshot / tool.observe / tool.get_html
tool.screenshot / tool.screenshot_full_page / tool.screenshot_read / tool.screenshot_release
tool.console / tool.debug / tool.network / tool.evaluate
tool.wait_for_navigation / tool.wait_ms / tool.request_help
tool.record_start / tool.record_stop / tool.record_await
transfer.begin / transfer.chunk / transfer.finish / transfer.read / transfer.release
cancel / audit.request
```

**验收**：枚举值与 Rust 侧逐字一致（写一个对照测试，直接读 `method.rs` 文本比对）。

### 2.2 客户端核心

```ts
export class BskClient {
  private ws: WebSocket;
  private pending = new Map<string, { resolve; reject; timer }>();

  async connect(url: string): Promise<void>;
  async call<T>(method: string, params: unknown, timeoutMs = 30000): Promise<T>;
  async cancel(rpcId: string): Promise<void>;
  on(event: 'disconnect' | 'error', cb): void;
  close(): void;
}
```

**请求-响应关联**：bsk 帧结构见 `crates/bsk-protocol/src/frame.rs`：

```rust
pub enum Frame {
    Request { id, method, params },
    Response { id, result },
    Event(...),
}
```

用 `id` 关联。必须处理：超时、断连、服务端推的事件（非响应帧）。

**与 Rust 版的关键差异（必须改）**：

```rust
// ipc_client.rs:5
//! Each [`Client::call`] is a fresh connection (cheap: UDS is local).
```

Rust 版每次调用新建连接（UDS 本地很便宜）。**TS 版必须用 WS 长连接**——跨网络新建 WS 的成本完全不同量级，且 `session_id` 需要跨调用连续。

### 2.3 MethodEffect 分类（对齐 bsk）

bsk 用编译期穷举给每个方法标注副作用类别。TS 无编译期穷举，改用：

```ts
const METHOD_EFFECT: Record<Method, MethodEffect> = { /* 必须全覆盖 */ };
type _Assert = Expect<Equal<keyof typeof METHOD_EFFECT, Method>>;  // 类型层强制
```

用途：用户中断时，只拦 `BrowserMutation` 与 `TransientInput`，放行 `PassiveRead` 与 `ControlPlane`。

### 2.4 连接目标解析（替代 `ensure_daemon`）

Rust 版每个业务命令都调 `ensure_daemon()`（`ensure_daemon.rs:40`），逻辑是"探测本地 daemon → 没有就 spawn"。

**TS 版必须替换为"连远端网关"**：

```ts
// src/bsk/endpoint.ts
export function resolveEndpoint(): { wsUrl: string; browserId?: string } {
  const wsUrl = process.env.OPENCLI_RELAY_URL;      // 已有约定
  const browserId = process.env.OPENCLI_RELAY_BROWSER_ID;
  if (!wsUrl) throw new Error('OPENCLI_RELAY_URL not set');
  return { wsUrl, browserId };
}
```

**禁止**在 TS 侧 spawn 任何 daemon 进程。

### 2.5 验收

- 能连上 Java 网关
- `system.handshake` 返回成功
- `session.start` 拿到 `session_id`
- 断连时飞行中的请求立即 reject `extension_disconnected`

---

## Phase 3：bsk 命令层 TS 重写（**CLI + 库双形态**）

**新建**：`adapter-host/src/bsk/commands/`

```
src/bsk/commands/
├── interaction.ts   # click / hover / focus / blur / fill / press / select
├── navigate.ts      # navigate / navigate-back / navigate-forward / reload
├── observe.ts       # snapshot / observe / get-html
├── evaluate.ts      # evaluate
├── screenshot.ts    # screenshot
├── scroll.ts        # wheel / scroll-to
├── waits.ts         # wait-for-navigation / wait-ms
├── files.ts         # upload / download
├── network.ts       # network / console
├── session.ts       # session start/stop/list
├── tab.ts           # tab list/create/close/select
├── browser.ts       # browsers / window / emulate
├── human.ts         # request-help
├── types.ts         # 各命令的 Args 类型（对齐 Rust 的 clap Args）
└── index.ts         # 统一导出
```

### 3.1 双形态的实现范式

**核心要求**：CLI 与库必须到达**同一份实现**。

```ts
// src/bsk/commands/interaction.ts
export interface ClickArgs {
  target?: string;
  ref?: string;
  selector?: string;
  session: string;
  tabId?: number;
  button?: 'left' | 'middle' | 'right';
  clickCount?: number;
  modifiers?: string;
  timeout?: number;
}

/** 库形态：直接返回结构化结果 */
export async function click(client: BskClient, args: ClickArgs): Promise<ClickResult> {
  const { ref_, selector } = splitTarget(args);
  const modifiers = parseModifiers(args.modifiers ?? '');
  const reply = await client.call<ClickResult>('tool.click', {
    session_id: args.session,
    ref: ref_, selector,
    tab_id: args.tabId,
    button: args.button ?? 'left',
    click_count: args.clickCount ?? 1,
    modifiers: modifiers.length ? modifiers : undefined,
    timeout_ms: args.timeout ?? 30_000,
  });
  return reply;
}
```

```ts
// src/bsk/cli.ts  —— CLI 形态，只做参数解析与输出
const program = new Command();
program
  .command('click')
  .argument('[target]')
  .option('--ref <ref>')
  .option('--selector <css>')
  .option('--session <id>')
  .option('--tab-id <n>')
  .option('--button <b>')
  .option('--click-count <n>')
  .option('--modifiers <m>')
  .option('--timeout <ms>')
  .option('--json')
  .action(async (target, opts) => {
    const client = await getClient();
    const result = await click(client, { ...opts, target });
    if (opts.json) console.log(JSON.stringify(result, null, 2));
    else console.log(`click ok tab=${result.tab_id} at=(${result.x}, ${result.y})`);
  });
```

**验收**：
- `node dist/src/bsk-cli.js click @e3 --session s1` 与 `import { click }` 返回**同一结构**
- 库形态不经过任何 stdout 序列化

### 3.2 参数解析差异（Rust → TS）

Rust 用 `clap` 的 `#[derive(Args)]` + `ValueEnum`。TS 侧用 `commander`（OpenCLI 已依赖）：

| Rust | TS |
|---|---|
| `#[arg(long, default_value = "30s", value_parser = parse_timeout_ms)]` | `.option('--timeout <ms>', '...', '30000')` + 自写 `parseTimeoutMs` |
| `#[arg(long, value_enum)]` | `.option('--button <b>', '...', 'left')` + 自写 enum 校验 |
| `#[arg(long, requires_all = [...], conflicts_with = "...")]` | **commander 不支持**，需手写校验并给出明确错误 |
| `#[arg(long, alias = "count")]` | `.option('--click-count <n>', '...').option('--count <n>')` 或自写 alias |

**注意**：`ClickArgs` 里的 `requires_all` / `conflicts_with`（`--capture` 需要 `--image-x`/`--image-y`，且与 `--selector` 冲突）在 commander 里要手写。

### 3.3 取消语义（对齐 `business_rpc.rs`）

Rust 版行为：
1. Ctrl-C → 发 `cancel { rpc_id }` 到 daemon
2. 等 `CANCEL_RESPONSE_GRACE = 2s`
3. daemon 不回 → 本地合成 `RpcError { code: Cancelled }`

**TS 版必须保留**（AI 编排场景更重要——用户点"停止"时 agent 不能卡 35 秒）：

```ts
const CANCEL_RESPONSE_GRACE = 2_000;
const CANCEL_FRAME_TIMEOUT = 2_000;
```

TS 的 `AbortSignal` 是天然载体：CLI 侧监听 `SIGINT` → `controller.abort()` → `BskClient` 捕获后发 `cancel`。

### 3.4 `--json` 输出

Rust 版 `--json` 直接 `serde_json::to_string_pretty(&reply)`。TS 版保持一致，但**库形态必须不打印**。

### 3.5 验收

- 上述 12 个文件全部实现
- 每个命令有单元测试（mock BskClient）
- CLI 形态与库形态对同一命令返回一致结构
- 取消路径有测试：mock 延迟响应 → 2s 内返回 `Cancelled` 错误

---

## Phase 4：实现 ReactorPage implements IPage

**新建**：`adapter-host/src/page/reactor-page.ts`

### 4.1 方法映射表

| IPage 方法 | bsk RPC |
|---|---|
| `goto(url)` | `tool.navigate` |
| `evaluate(js)` | `tool.evaluate`（`awaitPromise=true`），返回 `result.value`；`ok:false` 时抛错 |
| `snapshot(opts)` | `tool.snapshot`（优先）/ `tool.observe` |
| `click(ref)` | `tool.click`（`ref` 或 `selector`） |
| `fillText(ref, text)` | `tool.fill` |
| `pressKey(key)` | `tool.press` |
| `wait(opts)` | `tool.wait_ms` / `tool.wait_for_element` |
| `fetchJson(url)` | 内部转 `evaluate` 里的 `fetch` |
| `tabs()` | `tool.tab_list` |
| `screenshot()` | `tool.screenshot` |
| `waitForDownload()` | `tool.download` |
| 其余 38 个 | 抛 `NotImplementedError` 或用 `evaluate` 兜底 |

**关键：`ReactorPage` 必须复用 Phase 3 的命令层函数**，不重新实现一遍：

```ts
import { click, fill, navigate, evaluate, snapshot } from '../bsk/commands/index.js';

export class ReactorPage implements IPage {
  constructor(private client: BskClient, private sessionId: string) {}

  async goto(url: string) {
    return navigate(this.client, { url, session: this.sessionId });
  }
  async click(ref: string) {
    return click(this.client, { ref, session: this.sessionId });
  }
  // ...
}
```

### 4.2 关键适配点

**A. `evaluate` 返回值差异**

- OpenCLI 某些适配器用 `unwrapEvaluateResult()` 剥 `{session, data}` 信封（`clis/` 中 94 个文件使用）
- bsk 返回 `{ok, value, error}`

**决策**：**在 driver 层抹平**。`ReactorPage.evaluate` 直接返回 `result.value`，适配器零改动。

```ts
async evaluate<T>(js: string): Promise<T> {
  const r = await this.client.call('tool.evaluate', {
    session_id: this.sessionId,
    expression: js,
    await_promise: true,
    return_by_value: true,
  });
  if (!r.ok) throw new Error(r.error?.text ?? 'evaluate failed');
  return r.value as T;
}
```

**B. cookie 会话生命周期**

`cookie` strategy 适配器 pattern：`navigate(站点首页) → evaluate(fetch 内部 API)`。需要同一 tab 保持 —— 用 `session_id` 保证。

**C. 等待语义**

bsk `wait_for_element` 超时返回 `satisfied:false` + 退出码 0（结构化）。
`ReactorPage.wait` 必须**抛错或返回结构化结果**，不能像 OpenCLI 那样"抛错但退出码 0"。

### 4.3 验收

- 8 个核心方法全部可用
- 用一个真实页面跑通 goto + evaluate + snapshot

---

## Phase 5：实现 OpenCliPage（默认后端，包装现有实现）

**新建**：`adapter-host/src/page/opencli-page.ts`

**方式**：**不修改、不删除**现有 `src/browser/page.ts`。新建 `OpenCliPage` 作为薄包装：

```ts
import { Page } from '../browser/page.js';   // 现有代码，保持不动

export class OpenCliPage implements IPage {
  constructor(private inner: Page) {}
  async goto(url, opts) { return this.inner.goto(url, opts); }
  // ... 其余方法同理转发
}
```

### 5.1 后端工厂与切换

**新建**：`adapter-host/src/page/index.ts`

```ts
export function createPage(backend = process.env.BROWSER_BACKEND ?? 'opencli'): IPage {
  if (backend === 'bsk') return new ReactorPage(...);
  if (backend === 'opencli') return new OpenCliPage(...);
  throw new Error(`unknown backend: ${backend}`);
}
```

**默认值为 `opencli`** —— 未显式配置时行为与改造前完全一致。

**验收**：
- 同一 pipeline 在两种后端下均返回结果
- 切换无需改任何适配器
- 未设 `BROWSER_BACKEND` 时走 opencli，原命令行为不变

---

## Phase 6：Java 侧 WS 网关（**扩展现有 BrowserRelayHub，不新建**）

> **与 v1 计划的关键差异**：v1 说"新建 Java WS 服务端"，那是重复建设。Java 侧已有完整 WS 基础设施，本 Phase 改为**扩展**。

### 6.1 现有设施（Phase 0.5 已盘点）

```
Reactor-agent-trigger/.../browser/
├── BrowserRelayHub.java                  ← WS 入口
├── BrowserRelayHandshakeInterceptor.java ← 握手 + 配对
├── BrowserRelayWebSocketConfig.java      ← 端点注册
├── BrowserRelayFrameMapper.java          ← 帧编解码
└── BrowserPairingController.java         ← 配对
```

`BrowserRelayWebSocketConfig` 已设 `maxSessionIdleTimeout(0L)`（永不断线，正适合长连）。

### 6.2 新增能力

| 能力 | 说明 |
|---|---|
| **bsk 协议旁路** | 识别 bsk 帧格式（`{id, method, params}`），走 bsk 路由；现有 Reactor 帧走原路径 |
| **`system.handshake` 网关** | 回应握手帧，按 `evaluate_handshake_compat()` 规则判定 Ok/Skew/Reject |
| **多浏览器实例路由** | 当前是 `userId → 单连接`，需扩为 `browserInstanceId → 连接`（一个用户可能有多台云端浏览器） |
| **按 sessionId 串行队列** | 替代 bsk daemon `queue.rs`（1,631 行）的语义，保证同 session 不并发踩踏 |

### 6.3 握手规则（**必须严格实现**）

来源：`crates/bsk-protocol/src/system.rs` 的 `evaluate_handshake_compat()`：

```
protocol 无法解析 或 major 不同        → Reject
peer_protocol < our_min_compatible     → Reject
our_protocol < peer_min_compatible     → Reject（peer 未提供 floor 时跳过）
同 major 但 minor 不同                  → Skew（允许，但记录警告）
其他                                    → Ok
```

**应用版本号不参与判定。**

**注意**：握手是**扩展主动发来的第一帧**（`apps/extension/src/transport/handshake.ts:58` — "the mandatory first frame on a fresh connection"）。网关必须回应它，之后才允许 `tool.*` RPC。

### 6.4 职责边界（严格遵守 DDD）

- `trigger`：WS 协议适配（`BrowserRelayHub` / `BrowserRelayWebSocketConfig` 同类定位）
- `case`：会话路由编排（`SessionRouteService`）
- `infrastructure`：连接存储
- `domain`：**不得**直接碰 WS 或 Spring 上下文

### 6.5 透明原则

Java **不得**做的事：
- ❌ 解析 `method` 字段做业务分支（**握手除外**，握手是协议级要求）
- ❌ 修改 `params`
- ❌ 缓存响应内容

Java **只做**：
- ✅ 按路由键转发
- ✅ 保证同 sessionId 串行转发
- ✅ 断连时把错误回给 TS 层

### 6.6 断连契约

```java
// 扩展断开时，对每个在飞行中的请求回：
{
  "kind": "response",
  "id": "<原请求id>",
  "error": { "code": "extension_disconnected", "message": "..." }
}
```

**不得**让请求静默挂起直至超时。

### 6.7 验收

- mock 扩展连上 → 握手通过 → `session.start` → `tool.navigate` 成功
- 两个 sessionId 并发时串行执行
- 杀掉连接后 RPC 立即失败

---

## Phase 7：端到端跑通适配器

### 7.1 首期目标

站点：`bilibili`（`hot`）、`zhihu`（`hot`）、`xiaohongshu`（`feed`/`note`）、`weibo`（`hot`）

均为 `cookie` strategy，只用 `navigate + evaluate + map + limit`。

**已实测依据**：`clis/` 下非测试文件中用到 `click`/`fill`/`type`/`press` 的只有 **1 个**（`clis/nowcoder/notifications.js`），其余 1,365 个只用 `navigate + evaluate`，**不碰 ref 体系**，规避 OpenCLI 已知 click 缺陷的影响面。

### 7.2 执行路径

```
Java: Agent 决策 → 调用 adapter 工具 {site, cmd, args}
  ↓
TS: registry.get(site, cmd) → 拿到 Command
  ↓
TS: new ReactorPage(bskClient, sessionId)
  ↓
TS: executePipeline(page, command.pipeline, {args})
  ↓
Java: 接收 rows[] → 落 ai_agent_tool_invocation + ai_agent_tool_output_*
  ↓
Java: 喂给 LLM 生成回答 → SSE 推前端
```

### 7.3 验收

`bilibili.hot --limit 3` 返回 3 条真实数据（title / author / bvid）。

---

## Phase 8：文档

- **不删除** `browser-extension/`；仅在需要时于 README 加一句"本轮与 bsk 后端并存"的说明
- 更新 `adapter-host/README.md`：说明新增了 bsk 后端与 bsk CLI，OpenCLI 原链路保留且为默认
- 更新根 `CLAUDE.md`：补充双后端架构说明
- **明确记录**：Phase 4（扩展打包）延后，条件见 `spec.md` 的「Out of Scope」

---

## 风险与对策

| 风险 | 影响 | 对策 |
|---|---|---|
| bsk 协议逆向不完整 | 阻塞 Phase 2 | Phase 0.1 先导出全部 Schema；`method.rs` 实测 59 个 Method（不是 47），逐个搬 |
| **ref 语义体系不兼容** | 中 | OpenCLI ref = `[N]` 索引 + 自然语言；bsk ref = VOM handle。`ReactorPage` 需映射。**实测仅 1 个非测试适配器受影响** |
| `capabilityRouting.ts` / `browser/errors.ts` 牵入浏览器实现 | 抽 IPage 时可能破坏 | **不移动原文件**；新增 `src/page/ipage.ts` 复制契约 |
| **扩展打包未做** | 阻塞真实云端浏览器验证 | 本轮用 mock 扩展验证协议链路；Phase 4 用户后续实现 |
| **Java 侧路由维度变化** | 中 | 现有 `userId → 单连接`，需扩为 `browserInstanceId → 连接` |
| 握手兼容性判定实现错 | 高 | 严格照 `evaluate_handshake_compat()` 的四条规则 |
| 取消语义丢失 | 中 | 保留 `cancel {rpc_id}` + 2s grace；`Method::Cancel` 已在协议里 |
| 每次 RPC 一次 WS 往返延迟 | 性能 | **用长连接**（Rust 版是每次新建，跨网络不可接受）；pipeline 里 `map`/`limit` 本地执行 |
| 并发 session 互相踩踏 | 正确性 | Java 侧按 sessionId 串行队列（对齐 bsk `queue.rs`） |
| 站点改版导致适配器失效 | 长期维护 | 接受该成本；首期只维护 4 个站点 |
| **双扩展同时连接导致用户困惑** | 用户体验 | 本轮两套并存；文档说明默认走 opencli，bsk 需显式切换 |

---

## 执行顺序（建议交给 Agent 的顺序）

```
Phase 0 (验证)  → 任一失败则停止并上报
   ↓
Phase 1 (新增契约 + 回归)  → 只增不删；先确认 OpenCLI 原链路仍可用
   ↓
Phase 5 (OpenCliPage 包装)  → 提前做，建立可回退基线 ★
   ↓
Phase 2 (BskClient)  → 可与 3 并行
   ↓
Phase 3 (bsk 命令层 TS 重写)  → 依赖 2
   ↓
Phase 4 (ReactorPage)  → 依赖 2+3
   ↓
Phase 6 (Java 网关扩展)  → 可与 2/3 并行
   ↓
Phase 7 (端到端)  → 依赖 4+6
   ↓
Phase 8 (文档)
```

**为什么 Phase 5 提前**：先把 `OpenCliPage` 包装好并跑通，等于建立一条"改造前行为"的基线。后续任何阶段出问题都能立刻切回 `BROWSER_BACKEND=opencli` 确认是新增代码的问题还是既有问题。

---

## 关键参考文件

| 用途 | 路径（相对 `D:\Java Code\ai-agent\Reactor-agent`） |
|---|---|
| bsk 协议定义 | `BrowserSkill/crates/bsk-protocol/src/method.rs`、`tools/*.rs`、`frame.rs` |
| bsk 握手规则 | `BrowserSkill/crates/bsk-protocol/src/system.rs`（`evaluate_handshake_compat`） |
| bsk Schema 导出器 | `BrowserSkill/crates/bsk-protocol/src/bin/dump-schema.rs` |
| **bsk CLI 命令定义（重写来源）** | `BrowserSkill/crates/bsk-cli/src/cli/mod.rs` |
| **bsk CLI 传输层（重写来源）** | `BrowserSkill/crates/bsk-cli/src/ipc_client.rs` |
| bsk 扩展握手 | `BrowserSkill/apps/extension/src/transport/handshake.ts` |
| bsk 扩展连接配置 | `BrowserSkill/apps/extension/src/transport/daemon-endpoint.ts` |
| **Java WS 网关（要扩展）** | `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/` |
| OpenCLI pipeline | `adapter-host/src/pipeline/**` |
| OpenCLI IPage | `adapter-host/src/types.ts:72` |
| OpenCLI 后端工厂 | `adapter-host/src/runtime.ts:14` |
| 适配器示例 | `adapter-host/clis/bilibili/hot.js`、`clis/xiaohongshu/feed.js` |
