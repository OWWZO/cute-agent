# 契约：IPage → BskClient / bsk 命令层 方法映射

> 本文是 Phase 2 / Phase 3 / Phase 4 的实现契约。实现 Agent 必须按本文的映射关系写代码，不得自行发挥。
>
> ## ⛔ 并存模式约束（本轮）
>
> - **不删除、不移动** OpenCLI 现有文件：`src/browser/**`、`src/daemon*.ts`、`src/types.ts` 的 `IPage` 原定义
> - `src/page/ipage.ts` 是**新增**的契约文件（从 `types.ts` 复制），不是移动
> - `OpenCliPage` 是**新增**的薄包装，指向现有 `src/browser/page.ts`，不修改后者
> - `browser-extension/` 保留不动
> - 默认后端 = `opencli`（未设 `BROWSER_BACKEND` 时行为与改造前完全一致）
>
> ## ⛔ bsk 重写范围约束
>
> - 只重写 Rust CLI 的"发请求的那一层"：命令层 + `ipc_client.rs`
> - **不重写** `crates/bsk-cli/src/daemon/**`、`skill_install/**`、`apps/extension/**`、`bsk-protocol/` 服务端
> - bsk 命令层必须**同时**提供 CLI 与库两种形态，二者到达**同一份实现**

## 一、pipeline 直接依赖的 8 个方法（必须实现）

来源：`adapter-host/src/pipeline/steps/browser.ts`

| IPage | bsk Method | 参数映射 | 返回值处理 |
|---|---|---|---|
| `goto(url, opts)` | `tool.navigate` | `{session_id, url, tab_id?}` | `{tab_id, url, final_url, reached}` |
| `evaluate(js)` | `tool.evaluate` | `{session_id, expression, await_promise:true, return_by_value:true}` | **返回 `result.value`**（抹平信封） |
| `snapshot(opts)` | `tool.snapshot` | `{session_id, tab_id?, max_depth?, max_tokens?}` | `{text, ref_count, tab_id, truncated}` |
| `click(ref, opts)` | `tool.click` | `{session_id, ref?|selector?, tab_id?}` | `{tab_id, used_ref, x, y}` |
| `fillText(ref, text, opts)` | `tool.fill` | `{session_id, ref?|selector?, value, tab_id?}` | `{tab_id, used_ref, value_length}` |
| `pressKey(key)` | `tool.press` | `{session_id, key, tab_id?}` | — |
| `typeText(ref, text, opts)` | `tool.fill` 或 `tool.press` 逐字 | 同上 | 同 fill |
| `wait(opts)` | **客户端 sleep + `tool.evaluate` 轮询** | 见下方 §1.1 | 超时抛结构化错误 |

### 1.1 wait 语义（已按协议修订）

**原契约写的 `tool.wait_for_element` 在协议中不存在，`tool.wait_ms` 是 daemon-only 方法**（扩展经 Java 中继访问时返回 `unknown_method`）。

因此 `ReactorPage.wait` 必须实现为：

```ts
async wait(options: number | WaitOptions): Promise<void> {
  // 纯时长：客户端 sleep，完全不发 RPC
  if (typeof options === 'number' || 'time' in options) {
    await sleep(seconds * 1000);
    return;
  }
  // 等待文本/选择器出现：evaluate 轮询
  const deadline = Date.now() + (options.timeout ?? 30_000);
  while (Date.now() < deadline) {
    const found = await this.evaluate<boolean>(/* 判定表达式 */);
    if (found) return;
    await sleep(200);
  }
  throw new WaitTimeoutError(options, { elapsed: ... });
}
```

**注意**：bsk 没有 `satisfied` / `attached` / `visible` 字段（那是原契约的臆测），错误信息里不得引用它们。

## 二、evaluate 返回值抹平（关键）

**问题**：`clis/` 下 94 个适配器文件调用 `unwrapEvaluateResult()` 剥离 OpenCLI 的 `{session, data}` 信封；bsk 返回 `{ok, value, error}`。

**契约**：`ReactorPage.evaluate` 返回 `result.value`，**不返回任何信封**。

```ts
// ReactorPage.evaluate 的正确形态
async evaluate<T>(js: string): Promise<T> {
  const r = await this.bsk.call('tool.evaluate', {
    session_id: this.sessionId,
    expression: js,
    await_promise: true,
    return_by_value: true,
  });
  if (!r.ok) throw new Error(r.error?.text ?? 'evaluate failed');
  return r.value as T;   // ← 直接返回值，适配器零改动
}
```

**验收**：`clis/weibo/hot.js` 等使用 `unwrapEvaluateResult` 的适配器**无需修改**即可运行。

## 三、bsk 帧结构

来源：`BrowserSkill/crates/bsk-protocol/src/frame.rs`

```rust
pub enum Frame {
    Request { id, method, params },
    Response { id, result },
    Event(...),
}
```

TS 侧：

```ts
type Frame =
  | { kind: 'request';  id: string; method: Method; params: unknown }
  | { kind: 'response'; id: string; result?: unknown; error?: RpcError }
  | { kind: 'event';    event: EventKind; payload: unknown };
```

**要求**：`BskClient.call()` 必须只消费 `response` 帧，`event` 帧走单独的事件流（`on('event')`），不得混入请求-响应关联。

## 四、MethodEffect 分类（TS 实现）

来源：`BrowserSkill/crates/bsk-protocol/src/method.rs` 的 `Method::effect()`

```ts
type MethodEffect = 'PassiveRead' | 'TransientInput' | 'BrowserMutation' | 'ControlPlane';

// 用 Record + 类型断言强制全覆盖（TS 无编译期穷举 match）
const METHOD_EFFECT: Record<Method, MethodEffect> = {
  // BrowserMutation —— 用户中断时应拦截
  'tool.navigate': 'BrowserMutation',
  'tool.click': 'BrowserMutation',
  'tool.fill': 'BrowserMutation',
  'tool.press': 'BrowserMutation',
  // TransientInput
  'tool.hover': 'TransientInput',
  'tool.observe': 'TransientInput',
  'tool.screenshot_full_page': 'TransientInput',
  // PassiveRead
  'tool.snapshot': 'PassiveRead',
  'tool.get_html': 'PassiveRead',
  'tool.evaluate': 'BrowserMutation',   // ← bsk 也判为 mutation，无法静态区分读写
  // ControlPlane
  'session.start': 'ControlPlane',
  'session.stop': 'ControlPlane',
  'system.handshake': 'ControlPlane',
  'cancel': 'ControlPlane',
};

// 编译期强制：新增 Method 必须补分类
type _AllCovered = Expect<Equal<keyof typeof METHOD_EFFECT, Method>>;
```

**用途**：用户点了"停止"时，只拦 `BrowserMutation` 与 `TransientInput`，放行读取与控制面（否则 agent 无法优雅退出）。

## 五、bsk 命令层契约（**CLI + 库双形态**）

### 5.1 单一实现原则

库形态是**唯一实现**，CLI 形态只做参数解析与输出，**不得复制逻辑**。

```ts
// src/bsk/commands/interaction.ts —— 唯一实现
export async function click(client: BskClient, args: ClickArgs): Promise<ClickResult> { ... }
```

```ts
// src/bsk/cli.ts —— CLI 形态：只解析与输出
.action(async (target, opts) => {
  const client = await getClient();
  const result = await click(client, { ...opts, target });
  if (opts.json) console.log(JSON.stringify(result, null, 2));
  else console.log(`click ok tab=${result.tab_id} at=(${result.x}, ${result.y})`);
});
```

**验收**：
- `node dist/src/bsk-cli.js click @e3 --session s1` 与 `import { click }` 返回**同一结构**
- 库形态**不产生任何 stdout 输出**

### 5.2 参数解析辅助函数（对齐 Rust 侧）

| 函数 | Rust 来源 | 行为 |
|---|---|---|
| `splitTarget(positional, ref, selector)` | `interaction.rs:76` | `@e3` / `e3` → ref；其余 → CSS selector；三者互斥 |
| `parseModifiers(input)` | `interaction.rs:55` | `"alt,ctrl,shift,meta"` → 枚举数组；未知值报错 |
| `looksLikeRef(target)` | `interaction.rs:44` | 剥 `@` 后是 `e` + 纯数字 |
| `parseTimeoutMs(input)` | `navigate.rs` | 字符串 → 毫秒数 |

**commander 不支持 `requires_all` / `conflicts_with`** —— 需手写校验并给出明确错误。
例：`--capture` 需要 `--image-x` 与 `--image-y`，且与 `--selector` 冲突（`interaction.rs:105`）。

### 5.3 取消语义（对齐 `business_rpc.rs`）

Rust 侧常量：

```rust
pub const CANCEL_RESPONSE_GRACE: Duration = Duration::from_secs(2);
const CANCEL_FRAME_TIMEOUT: Duration = Duration::from_secs(2);
```

TS 契约：

```ts
const CANCEL_RESPONSE_GRACE = 2_000;
const CANCEL_FRAME_TIMEOUT = 2_000;
```

流程：
1. 收到取消信号（CLI 的 `SIGINT` / 库的 `AbortSignal`）
2. 发 `cancel { rpc_id }` 帧
3. 等 `CANCEL_RESPONSE_GRACE`；对端无响应则本地合成 `RpcError { code: 'cancelled' }`
4. **不得**挂起等原 35s 超时

### 5.4 连接目标解析（**替代 `ensure_daemon`**）

Rust 侧每个业务命令都调 `ensure_daemon()`（`ensure_daemon.rs:40`），逻辑是"探测本地 daemon → 没有就 spawn"。

**TS 版必须改为连远端网关**：

```ts
// src/bsk/endpoint.ts
export function resolveEndpoint(): { wsUrl: string; browserId?: string; visitorId?: string; secret?: string } {
  // 优先 OPENCLI_BSK_RELAY_URL；回退 OPENCLI_RELAY_URL，但只接受 ws(s)://
  const wsUrl = process.env.OPENCLI_BSK_RELAY_URL
    ?? (isWebSocketUrl(process.env.OPENCLI_RELAY_URL) ? process.env.OPENCLI_RELAY_URL : undefined);
  if (!wsUrl) throw new Error('OPENCLI_BSK_RELAY_URL is not set');
  return {
    wsUrl,
    browserId: process.env.OPENCLI_RELAY_BROWSER_ID,
    visitorId: process.env.OPENCLI_BSK_VISITOR_ID,
    secret: process.env.OPENCLI_RELAY_SECRET,
  };
}
```

> **为什么新增 `OPENCLI_BSK_RELAY_URL`**：`OPENCLI_RELAY_URL` 在 opencli 侧是
> **HTTP** 语义（`POST /internal/browser/rpc`），在 bsk 侧却要求 `ws(s)://`——
> 同一变量两套语义，部署时会互相打断。两个变量各管各的。

**禁止**在 TS 侧 spawn 任何 daemon 进程。

### 5.5 WS 长连接（**与 Rust 版的关键差异**）

```rust
// ipc_client.rs:5
//! Each [`Client::call`] is a fresh connection (cheap: UDS is local).
```

Rust 版每次调用新建连接（UDS 本地才便宜）。**TS 版必须用 WS 长连接**：
- 跨网络新建 WS 的成本与 UDS 不是一个量级
- `session_id` 需要跨调用连续

### 5.6 `--json` 输出

Rust 侧 `--json` 直接 `serde_json::to_string_pretty(&reply)`。TS 保持一致，**但库形态不打印**。

## 六、Java 中继契约

### 6.1 路由

```java
// trigger 层（bsk 包）：连接表只有这一份
class BskFrameRelay {
    /** 扩展连接时注册（userId 进路由表，握手后补 instanceId） */
    void registerSession(String connectionId, String instanceId, String userId, BskSink sink);

    /** 按 browserInstanceId 找连接 */
    String connectionIdForInstance(String browserInstanceId);

    /** 按 userId 找连接（CLI 侧只带 user_id） */
    String connectionIdForUser(String userId);

    /** 串行队列：每 sessionId 一条 FIFO 车道 */
    void dispatch(String connectionId, String rpcId, String rawJson);
}
```

> **注意**：现有 `BrowserRelayHub` 是 `userId → 单连接`。bsk 需要 `browserInstanceId → 连接`，因为一个用户可能有多台云端浏览器。
>
> **落地偏差**：`Mono<Void>` 契约不可落地（trigger 无 WebFlux 依赖），
> 改用同步方法 + `CompletableFuture`；路由实现在 **trigger**（协议适配），
> case 层只暴露「是否在线」端口（`BrowserBskConnectionPort`）。

### 6.2 握手网关（**新增**）

来源：`BrowserSkill/crates/bsk-protocol/src/system.rs` 的 `evaluate_handshake_compat()`

```
protocol 无法解析 或 major 不同     → Reject
peer_protocol < our_min_compatible  → Reject
our_protocol < peer_min_compatible  → Reject（peer 未提供 floor 时跳过）
同 major 但 minor 不同               → Skew（允许，但记录警告）
其他                                 → Ok
```

**应用版本号不参与判定。**

握手是**扩展主动发来的第一帧**（`apps/extension/src/transport/handshake.ts:58` — "the mandatory first frame on a fresh connection"）。网关必须回应它，之后才允许 `tool.*` RPC。

### 6.3 透明原则

Java **不得**做的事：
- ❌ 解析 `method` 字段做业务分支（**握手除外**，握手是协议级要求）
- ❌ 修改 `params`
- ❌ 缓存响应内容

Java **只做**：
- ✅ 按路由键转发
- ✅ 保证同 sessionId 串行转发
- ✅ 断连时把错误回给 TS 层

**原因**：bsk 协议改动时 Java 零改动。

### 6.4 断连契约

扩展断开时，对每个在飞行中的请求回：

```json
{
  "id": "<原请求id>",
  "error": {
    "code": "protocol_error",
    "message": "extension disconnected before response arrived",
    "data": { "reason": "extension_disconnected" }
  }
}
```

> **协议事实**：bsk 协议的 13 个 `ErrorCode` 里**没有** `extension_disconnected`；
> Rust daemon 的做法是 `protocol_error` + `data.reason="extension_disconnected"`
> （`daemon/browsers.rs` 的 `extension_disconnected_data()`）。响应帧是**扁平的**
> `{id, result}` / `{id, error}`，**没有 `kind` 字段**。

**不得**让请求静默挂起直至超时。

### 6.5 认证

扩展的 token 通过 **WebSocket 子协议头**传递（不是 URL 参数，避免进日志）：

```ts
// apps/extension/src/transport/remote-endpoint.ts:84
new WebSocket(url, [REMOTE_AUTH_PROTOCOL_PREFIX + endpoint.token])
```

Java 网关必须校验子协议头里的 token，拒绝无 token 连接，并按用户隔离（`userId → token → browserInstanceId`）。

> **回显要求**：客户端发了非空的 `Sec-WebSocket-Protocol` 而服务端一个都没选时，
> Chromium 会在握手判失败后当场 RST 连接（表现为 `101` 成功后立刻 `1006`）。
> 网关必须**原样回显**客户端请求的认证子协议——Rust daemon 同样回显
> （`daemon/remote/server.rs:385`）。因为 token 每条连接都不同，
> handler 级的 `getSubProtocols()` 静态列表表达不了，必须覆写
> `HandshakeHandler.selectProtocol`。

### 6.6 CLI 侧鉴权（**新增**）

CLI 侧端点（`/api/agent/browser/bsk-cli`）与扩展侧**分路径、分鉴权**：

| | 扩展侧 | CLI 侧 |
|---|---|---|
| 路径 | `/api/agent/browser/bsk-relay` | `/api/agent/browser/bsk-cli` |
| 首帧 | 必须是 `system.handshake` | **不发握手** |
| 鉴权 | 配对凭证（子协议 `bsk-auth.<token>` 或 `?token=`） | `X-Adapter-Secret` 头 + `user_id` 查询参数 |

- 密钥与老 relay 的 internal RPC 共用 `reactor.browser-relay.internal-rpc-secret`；
  未配置密钥时只允许回环地址（CLI 由 Java 本机拉起）。
- `user_id` 只决定「请求投给哪个用户的浏览器」；路由表里的扩展连接都由配对凭证
  绑定到具体用户，伪造 `user_id` 够不到别的浏览器。
- 两个角色**不能**混在一条连接上：扩展侧要求首帧是握手，而 CLI 的第一帧是 `tool.*`。

## 七、会话生命周期

```
TS: session.start            → {session_id}
TS: tool.navigate            → 复用 session_id
TS: tool.snapshot            → 复用 session_id
TS: session.stop(session_id) → 释放
```

**契约**：
- 一个任务 = 一个 `session_id`
- 并发任务必须用不同 `session_id`
- `ReactorPage.close()` 必须调用 `session.stop`
- 异常路径也必须 stop（用 try/finally）

## 七·2、等待语义差异（必须处理）

| | OpenCLI | bsk | ReactorPage 要求 |
|---|---|---|---|
| 超时行为 | 抛 `Error: Selector not found`，**退出码仍是 0** | 无 `wait_for_element`；`wait_ms` 被扩展拒绝 | 客户端 sleep + `evaluate` 轮询；超时抛结构化错误 |
| 可见性信息 | 无 | **bsk 无 `satisfied`/`attached`/`visible` 字段** | 错误信息里不得引用这些字段 |

**实现**：纯时长走客户端 sleep（零 RPC）；等待文本/选择器用 `evaluate` 轮询（间隔 200ms），超时抛 `WaitTimeoutError`。

```ts
async wait(options: number | WaitOptions): Promise<void> {
  const ms = typeof options === 'number' ? options * 1000 : (options.time ?? 0) * 1000;
  if (ms > 0) { await sleep(ms); return; }
  // ... evaluate 轮询
}
```

## 八、IPage 返回值抹平表（**必须逐项实现，否则 28 个适配器无法零改动**）

`IPage` 声明的返回结构比 bsk 丰富。`ReactorPage` 必须**合成**缺失字段，不能直接返回 bsk 原始结构。

| IPage 方法 | IPage 声明（`src/types.ts`） | bsk 实际返回 | 合成规则 |
|---|---|---|---|
| `click` | `{matches_n, match_level, click_method?, hit?, retargeted?}` | `{tab_id, used_ref, used_selector, x, y, dialogs}` | `matches_n: 1`；`match_level: 'exact'`；`click_method: 'cdp'`；`hit: used_ref ? 'target' : 'ancestor'` |
| `fillText` | `{filled, verified, expected, actual, length, matches_n, match_level, mode?}` | `{tab_id, used_ref, value_length}` | `filled: true`；`verified: true`；`expected`=入参 text；`actual`=入参 text；`length: value_length`；`matches_n: 1`；`match_level: 'exact'` |
| `typeText` | `{matches_n, match_level}` | 同 fill | 同上，**且必须用 `clearBefore:false`**（OpenCLI typeText 是追加式） |
| `screenshot` | **base64 字符串** | `{image_base64, width, height, ...}` | **返回 `result.image_base64` 字符串** |
| `dblClick` | `{matches_n, match_level}` | click 的 `click_count=2` | 同 click 合成规则 |
| `getCookies` | `BrowserCookie[]`（**110 个非测试适配器使用**） | **bsk 无对应 RPC** | 抛 `NotImplementedError`。httpOnly cookie 无法用 `document.cookie` 替代，**禁止伪造** |
| `evaluate` | 函数重载 + 参数（11 个非测试文件 / 71 处调用） | 仅字符串表达式 | 见 §2；函数重载形式需把函数体序列化为表达式 |
| `goto` | `{waitUntil?: 'load'\|'none', settleMs?}` | `tool.navigate` 始终等 lifecycle | `waitUntil:'none'` 无法表达——按 load 处理并在注释中标注差异 |

**禁止**：返回 bsk 原始结构让调用方自行适配；静默返回空对象。

## 九、不可实现方法

`IPage` 50 个方法中，以下 bsk **无直接对应**，`ReactorPage` 应抛 `NotImplementedError` 并在消息中给出替代方案：

| IPage 方法 | 替代方案 |
|---|---|
| `installInterceptor` | 用 `tool.network` 捕获后过滤 |
| `getInterceptedRequests` | 用 `tool.network` 读取缓冲 |
| `waitForCapture` | `tool.wait_ms` + `tool.network`（daemon 场景） |
| `annotatedScreenshot` | `tool.screenshot` + `observe` 的 ref 自行叠加 |
| **`getCookies`** | **无**（httpOnly 无法用 `document.cookie` 替代）——110 个适配器受影响 |
| **`waitForDownload`** | **无**（扩展对 remote 会话拒绝 `tool.download`） |
| **`uploadFiles`** | **无**（扩展对 remote 会话拒绝 `tool.upload`；文件 staging 属 daemon 本地能力） |

**禁止**：静默返回空数组 / `false`。必须抛错，否则 agent 会误以为没有拦截到数据。

## 十、ref 语义体系差异（**已知缺口，需在 Phase 4 处理**）

| | OpenCLI ref | bsk ref |
|---|---|---|
| 形态 | `[N]` 索引 / 自然语言描述 | VOM handle（`@eN`），来自 `tool.snapshot` / `tool.observe` |
| 解析 | `src/browser/target-resolver.ts` 的 `resolveTargetJs` | 扩展侧 `semantic-graph/` |
| 语义定位 | 有（自然语言） | 有（VOM） |

**`ReactorPage.click(ref)` 不能把 OpenCLI 的 ref 直接扔给 bsk**，需维护 `OpenCLI ref → bsk ref` 映射表。

**实际影响极小**（已实测）：`clis/` 下非测试文件中用到 `click`/`fill`/`type`/`press` 的只有 **1 个**（`clis/nowcoder/notifications.js`），其余 1,365 个只用 `navigate + evaluate`，**不碰 ref 体系**。

首期可在 `ReactorPage` 内部维护"最近一次 `snapshot`/`observe` 的 ref 映射表"；映射缺失时抛明确错误并提示先执行 `snapshot`。
