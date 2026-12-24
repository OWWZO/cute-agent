# 待修清单（审计发现，尚未修复）

> 由实现前的只读审计与实现中的自查发现。修复后请删除对应条目并写进 `research.md`。

## P0 — 阻塞端到端

1. **`src/page/bsk-browser-factory.ts:181` 用错会话方法**
   `await client.call('session.stop', ...)` — `session.stop` 是 daemon 级方法，
   扩展经 Java 中继访问时返回 `unknown_method`，会话永远不会释放。
   **应改为 `tool.session_stop`**。

2. **`src/page/bsk-browser-factory.ts` 的 daemon 级 `session.start` fallback 需隔离**
   经中继时 TS 必须自己生成 `session_id` 并调 `tool.session_start`。
   当前的 unknown-method 回退到 `session.start` 分支在中继场景下同样无效。

3. **`OPENCLI_RELAY_URL` 语义冲突** ✅ 已修
   - `src/reactor-relay.ts:9,21-23` 把它当 **HTTP** 地址（POST /internal/browser/rpc）
   - `src/bsk/endpoint.ts` 强制要求 `ws://` / `wss://`，拒绝 http(s)
   **已新增 `OPENCLI_BSK_RELAY_URL`**（见下方「CLI 侧网关」一节）；
   `OPENCLI_RELAY_URL` 保留给老 relay 的 HTTP 语义，bsk 模式**不再注入**它。

## P1 — 影响正确性

4. **`ReactorPage` 返回值结构未抹平**（28 个非测试适配器受影响）
   `click` / `fillText` / `typeText` / `screenshot` / `dblClick` 需合成
   `matches_n` / `match_level` / `filled` / `verified` / base64 字符串。
   契约 §8 已写明规则，需确认实现落地。

5. **`getCookies` 无 bsk RPC**（110 个非测试适配器使用）✅ 已修
   原先只能抛 `NotImplementedError`（`document.cookie` 读不到 httpOnly，不算实现）。
   现补 `tool.cookies`（扩展侧只读 `chrome.cookies.getAll`），`ReactorPage.getCookies`
   已接上，见下方「移植 OpenCLI 的三个原语」。

6. **`typeText` 必须用 `clearBefore:false`**
   bsk `fill` 默认清空，而 OpenCLI `typeText` 是追加式。

## P2 — 契约与实现偏差（需记录）

7. **`extension_disconnected` 不是协议错误码**
   `error.rs` 13 个码里没有它。daemon 实际用 `protocol_error` + `data.reason="extension_disconnected"`。
   TS 侧已当作 client-only 合成码，Java 侧必须对齐（否则对端解析失败）。

8. **串行 vs busy 语义相反**
   spec 验收要求"同 session 10 个 RPC 串行转发"，但 bsk daemon `queue.rs` 是
   **并发即拒绝**（`session_busy`）。Java 侧实现排队串行（符合 spec），需在代码注释中注明差异。

9. **`Mono<Void>` 契约不可落地**
   `SessionRouteService.dispatch` 的 Reactor 签名需要 WebFlux，而 case/trigger 均无该依赖。
   改用 `CompletableFuture<Void>` 或同步方法。

10. **daemon-only 命令在 CLI 上的行为**
    `browsers`（`browser.list`）、`session list`、`system.status/ping` 都依赖 daemon。
    经中继时只能由 Java 网关自行应答或由 TS 走环境变量。契约未定义，需补。

## 已完成

- ✅ **P0-1 / P0-2**：`bsk-browser-factory` 的 `close()` 改为优先 `tool.session_stop`，
  仅当对端确实不认识该方法（daemon 场景）才回退 `session.stop`；
  `connect()` 保持不变（已优先 `tool.session_start`）。诊断用 `lastCloseError` getter 暴露真实失败。
- ✅ **TS `evaluateCompat` 字符串相等 bug**：改用 `compareProtocol()` 判定 ok/skew，
  否则 `1.3.0` ≡ `1.3`、`01.0` ≡ `1.0`、`1.` ≡ `1.0` 会被误判为 skew（与 Rust 侧不一致）。
  同步修正了 `handshake.test.ts` 里 3 个写错的期望值（major 不同会先命中 major 分支）。
- ✅ `handshake.test.ts` 的 TS2352（HandshakeParams 无索引签名）→ 经 `unknown` 转换。

## 1006 断连根因与修复（2026-10-20，真实扩展接入阶段）

**症状**：Java 日志 `bsk connection opened: session=… user=…` 后 6ms 紧跟
`bsk connection closed: status=CloseStatus[code=1006, reason=null]`，服务端一个帧都没收到；
扩展侧反复重连。101 握手本身是成功的。

**根因（两条独立事实交汇）**：

1. bsk 扩展把凭证放在 `Sec-WebSocket-Protocol: bsk-auth.<token>` 头里。
   Rust bsk daemon **会回显**该子协议
   （`crates/bsk-cli/src/daemon/remote/server.rs:385`
   `upgrade_response.headers_mut().insert("sec-websocket-protocol", …)`，
   并由 `crates/bsk-cli/tests/remote_server.rs:461` 锁定）。
   —— 本文档上一版「daemon 本身也不回显」的记述是**错的**，据此实现的 Java 网关也不回显。
2. Chromium 的 `ValidateSubProtocol()`：客户端发了非空的 `Sec-WebSocket-Protocol`
   而服务端一个都没选，**握手判失败并当场 RST 连接**。
   —— 所以扩展在 101 之后被浏览器单方面掐断，Java 侧只看到 1006。

对照物：Reactor 老扩展（`browser-extension/src/background.ts:61-65`）把 token 放在
**URL 查询参数**里、**完全不发子协议**，所以从协商环节就不会踩到这条规则——它一直很稳。

**修复（两侧都改，双保险）**：

| 侧 | 改动 | 文件 |
|---|---|---|
| Java | 新增 `BskSubProtocolHandshakeHandler` 覆写 `selectProtocol`，**原样回显**客户端请求的 `bsk-auth.` / `bsk-auth64.` 子协议 | `trigger/http/browser/bsk/BskSubProtocolHandshakeHandler.java` |
| Java | `BskRelayWebSocketConfig` 注册时 `.setHandshakeHandler(new BskSubProtocolHandshakeHandler())` | `BskRelayWebSocketConfig.java` |
| Java | 握手拦截器在无子协议头时**回退读 `?token=`**（即老扩展那套鉴权方式） | `BskAuthSubProtocolInterceptor.java` |
| 扩展 | `remoteSocket()` 把 token **同时**放进查询串与子协议头 | `BrowserSkill/apps/extension/src/transport/remote-endpoint.ts` |

> 为什么 handler 级 `getSubProtocols()` 不够：凭证里的 token **每条连接都不同**，
> 而 `getSubProtocols()` 是 handler 级静态列表，无法表达「回显本次连接请求的那个值」，
> 只能覆写 `HandshakeHandler.selectProtocol`。

**实测验证**（真实起 app 实例 + 原始 socket 探针，观察 101 响应头）：

| 场景 | 结果 |
|---|---|
| 子协议 + `?token=`（扩展真实形态） | `101` + `Sec-WebSocket-Protocol: bsk-auth.<token>` ✅ 回显 |
| 仅 `?token=`（老扩展形态） | `101`，无子协议头 ✅ |
| 仅子协议 | `101` + 回显 ✅ |
| 非法 token | 不升级（`200`，空体）✅ |
| 6 位码 → `/authorize` → 新 token | `200` + `device_id`，新 token 可连 ✅ |
| 换发后**原 token 仍有效** | `101` ✅（老扩展共享同一 token，不能被牵连） |

握手帧闭环也通过：`{"result":{"server":"browser-skill-daemon","protocol_version":"1.3",…},"id":"hs-1"}`。

## 人工配对：复用前端 6 位配对码（2026-10-20，用户拍板）

用户明确要求：**不要第二套凭证**（原设计让用户去 Network 面板捞 64 位 hex），
**直接复用前端「连接浏览器」按钮生成的那个 6 位码**；并**沿用老扩展整套连接协议**。

| 改动 | 说明 |
|---|---|
| `BrowserPairingController.pairing()` | `bskPairingUrl` 改为 `<relay-url>#<6位码>`，不再嵌 64 位 token |
| 扩展 `parseRemoteEndpoint()` | 接受 6 位数字短码（`^\d{6}$`）或 32–256 位 base64url 长 token |
| `AuthenticationFilter` | 放行 `/api/agent/browser/bsk-relay/authorize`（设备授权端点，凭证在 Authorization 头，自行校验） |
| `BrowserRelayApplicationService.authorizeBrowser()` | 支持用 6 位码换发；**走码换发不得撤掉原 token**（老扩展共享它） |

**语义区分（重要）**：
- 拿 **token** 换发 = 真轮换 → 旧 token 立即失效（bsk 扩展的周期性 renew 走这条）。
- 拿 **6 位码**换发 = 新增一路凭证 → 原 token **保留有效**，码仍指向原 token
  （老扩展弹窗输入同一个码要能领到原 token，两条链路互不干扰）。

## 遗留（本轮之后）

- ⚠️ token 同时出现在 URL 查询参数里 → 会落进网关 access log。
  这是为兼容老扩展连接方式而有意保留的；子协议单独走也已验证可用，
  若要彻底避免落日志，可去掉扩展侧的查询串（Java 侧两条路径都支持）。

## 前端「已连接」口径与 bsk 链路打通（2026-10-20）

**症状**：bsk 扩展已连上 bsk 网关、握手 accepted，但前端「连接浏览器」按钮一直显示未连接。

**根因**：前端按钮的「已连接」读 `/api/agent/browser/status`，
而该接口只看**老 relay** 的连接表（`BrowserRelaySocketPort.status(userId)`）。
bsk 扩展连的是 bsk 专用网关 `/api/agent/browser/bsk-relay`，
它的连接在老 relay 表里根本不存在——两条链路各记各的账，只差最后一层汇合。

**修复（新增一个「在线状态」端口，不混协议）**：

| 层 | 改动 |
|---|---|
| domain | 新增 `BrowserBskConnectionPort`（`isOnline(userId)` / `disconnect(userId)`）——只暴露在线与断开，不暴露 bsk 帧语义 |
| trigger | 新增 `BskConnectionRegistry implements BrowserBskConnectionPort`：按 userId → connectionId 记账，**已登记 + 已握手 + 会话仍打开**才算在线；`BskRelayWebSocketHandler` 在建连/握手/断连三处维护它 |
| case | `BrowserRelayApplicationService.status()` 改为两条链路**任一在线**即 connected（老 relay 在线时优先返回它，因为它带 tabUrl/tabTitle）；`disconnect` / `revokeUser` 同时断两条链路 |

**为什么不把 bsk 连接塞进老 relay 的连接表**：那张表里的通道是给**老协议帧**用的，
塞进去会让老 relay 的命令路由把 legacy 帧发给 bsk 扩展（bsk 扩展不认 legacy 帧）。
两条链路必须各自记账，只在「在线状态」这一层汇合。

**实测**（真实实例 + 原始 socket）：

| 时刻 | `/api/agent/browser/status` |
|---|---|
| 配对前 | `connected=false` |
| WS 握手完成后 | `connected=true` ✅ |
| 连接断开后 | `connected=false` ✅ |

前端**无需改动**——`BrowserRelayChip` 本来就轮询这个接口。

## 扩展侧 35 秒重连周期（2026-10-20，已定位为扩展自身行为）

**现象**：服务端日志 `bsk connection opened` → 约 35 秒后 `bsk connection closed (1000)`
→ 47ms 后 `bsk connection opened`，握手再次 accepted。功能正常，但日志噪音大。

**已排除服务端因素**：
- 静默连接 90 秒，服务端**不**主动断（无空闲超时）；
- 完全模拟扩展流量（握手 + 每 20s 心跳事件帧）跑 100 秒，连接**始终保持**；
- 帧路由对 `{"event":"system.heartbeat"}` 判为 BSK_EVENT，不会误判关闭。

**结论**：关闭由客户端发起（`teardown()` → `transport.disconnect()` → 1000 正常关闭，
随后 `requestConnect()` 立刻重连，47ms 与该路径吻合）。
触发点是 MV3 service worker 生命周期 / 连接配置键变化，属于 **bsk 扩展自身**的
MV3 service-worker 回收与重连设计，与本次 Java 网关改动无关。
待办：如需彻底消除，需要在扩展侧定位具体是哪个 `teardown` 触发点
（`reconfigureTransport` 的配置键变化 / `refreshLabel` / SW 回收）。

- ✅ `src/bsk/index.ts` barrel 已补齐，`BskBrowserFactory` 的懒加载依赖解除阻塞
  （已实测：连 mock server 完成 `tool.session_start` 往返）。
- ✅ **B1 收尾**：`reactor-page.ts` 完整实现（376→800+ 行）；`page.test.ts` 的
  NOT_IMPLEMENTED 列表与实现对齐（`evaluateWithArgs` 实际已实现，从列表移除）。
  src/page 3 文件 86 测试全过。
- ✅ **A3 完成**：`src/bsk-cli.ts`（1,009 行）— 31 个子命令复用命令层，
  `--json`/人类双输出、SIGINT→cancel、upload/download 明确报"remote 不支持"。
  CLI 与库双形态已实测一致（同一 `tool.navigate` 往返，同一结果结构）。

## TS 侧最终验收（2026-10-20）

| 项 | 结果 |
|---|---|
| `npx tsc --noEmit` | 0 错误 |
| 全量 unit 测试 | 10-11 失败（**全部在既有基线 18 个内**，零新增；波动为 flaky） |
| 受保护路径（browser/types/pipeline/daemon/clis） | 零改动 |
| `runtime.ts` 改动 | 仅 +2 行（BROWSER_BACKEND 分支） |
| `cli-manifest.json` | 1,366 ✅ |
| 端到端（mock server） | connect→goto→evaluate→snapshot→wait→close 全通；wait 零 RPC；close 走 `tool.session_stop` |
| CLI 双形态 | `bsk-cli.ts --json` 与库调用返回同一结构 ✅ |

## Java 侧最终验收（2026-10-20）

| 项 | 结果 |
|---|---|
| `mvn -pl Reactor-agent-trigger -am compile` | 0 错误 |
| bsk 包测试（6 个测试类） | **80 个全部通过** |
| 既有 BrowserRelay 文件 | 零改动（纯新增 bsk/ 包） |
| 边界约束（case/domain 无 fastjson、web.socket；Hub 无 SocketPort） | 全部通过 |
| 新增文件 | 12 个主类 + 6 个测试类 |

**注意**：根 pom 硬编码 `<skipTests>true</skipTests>`（字面量），`-DskipTests=false` 无法覆盖。
用 `bash run-junit.sh <module> <TestClassFqn>` 直接调 JUnitCore 运行。

### Java 侧完整验收补充（B2 终报后）

- 7 个测试类共 **89 个测试全部通过**（含 `BskRelayWebSocketHandlerTest` 8 个）
- **既有 `BrowserRelayBoundaryTest` / `BrowserRelayHubAllowlistTest` / `BrowserRelaySocketPortContractTest` → OK (14 tests)**，
  独立复跑确认（classpath 需含全部模块 target/classes + junit4/hamcrest jar，用法已写进 `run-junit.sh` 头注释）
- 既有 `BrowserRelay*` 生产代码一行未改（纯新增 bsk/ 包）

### B2 与契约的偏差（已确认合理）

1. `Mono<Void>` → 同步方法（trigger 无 WebFlux）
2. 断连错误码 `protocol_error` + `data.reason="extension_disconnected"`（协议无该独立 code，对齐 `daemon/browsers.rs`）
3. 串行队列按 spec 排队；`BskSessionQueue.newRejectingWhenBusy()` 提供对齐 bsk `session_busy` 的开关
4. ~~子协议不回显（bsk daemon 本身也不回显，扩展不强校验）~~ → **已推翻并修复，见下方「1006 断连根因与修复」**
5. `BskProperties` 放 trigger bsk 包（任务授权）

### 遗留（Phase 7 / C1 范围）

- mock bsk 扩展连 Java 网关的真实 WS 往返验证（状态机单测已覆盖）
- `BskRelayWebSocketConfig` 注册在 `/api/agent/browser/bsk-relay`，需应用启动后实测
- `bilibili.hot` 真实数据端到端 + 账本落库（依赖用户完成扩展打包）

## 方案 b 已回退（2026-10-20，用户澄清架构意图）

用户澄清：**opencli 只说 opencli 原有命令，bsk 只说 bsk 协议命令**——两条命令面各管各的，
不应给 `opencli browser *` 加"翻译成 bsk 帧"的模式（那是让 opencli 越界）。

已回退并删除：
- `src/bsk/daemon-bridge.ts` + 测试（DaemonCommand→bsk 翻译层）
- `src/browser/daemon-transport.ts` 的 `OPENCLI_BSK_MODE` 分支（已 git checkout 还原）
- README 的 `OPENCLI_BSK_*` 变量说明

**正确的命令入口分工**（保持现状）：
| 入口 | 命令面 | 协议 |
|---|---|---|
| `opencli`（原有，不动） | `browser state/eval/click` + 1,366 适配器 | daemon `/command`（+ `BROWSER_BACKEND=bsk` 时 pipeline 的 IPage 后端走 ReactorPage，这是 IPage 层的切换，不改命令面） |
| `src/bsk-cli.ts`（新） | 31 个 bsk 原生命令（observe/emulate/request-help/...） | bsk 原生，直连网关 |

若要让 Agent 调 bsk 系列命令：给 Java 新注册一个 spawn `bsk-cli` 的工具（或把
`reactor.opencli.command` 指向 bsk-cli 包装脚本），不需要任何翻译层。

## Java 侧 BSK 模式接线（2026-10-20，用户拍板的最终形态）

**用户决策**：不注册独立的 `agent_bsk` 工具——同一个 `browser` 工具入口，
Java 在 env 里给模式开关，CLI 内部整条解析执行链路自动切到 bsk 后端。

**改动（最小闭环，3 处）**：
1. `OpenCliProperties`（types）新增 `backend`（默认空 = opencli）与 `bskRelayUrl` 两个配置项
2. `BrowserTool.executeCli`（domain）：
   - `backend=bsk` 时注入 `BROWSER_BACKEND=bsk`，并把 `OPENCLI_RELAY_URL`
     覆盖为 `bskRelayUrl`（wss://，语义是 bsk WS 网关而非 relay HTTP）；
     未配置 `bsk-relay-url` 时返回结构化失败 `bsk_relay_url_missing`
   - **跳过老 relay 的 `isOnline(userId)` 守卫**——bsk 模式下扩展连的是 bsk 网关，
     老 relay 必然离线；在线检查由 CLI 侧承担（endpoint/BskClient 抛结构化错误回给模型）
3. `application-dev.yml` 的 opencli 块补 `backend: ""` / `bsk-relay-url: ""` 注释样例

**配置方式**：
```yaml
reactor:
  opencli:
    backend: bsk
    bsk-relay-url: wss://host/api/agent/browser/bsk-relay
```
留空 `backend` = 默认 opencli 后端，行为与改造前一致。

**验证**：全项目 compile 0 错误；`BrowserRelayBoundaryTest` OK；
`BrowserToolTest` 的 5 个失败经 stash 对照确认为既有问题（master 上 test-compile 本就坏）。
domain 不依赖 trigger 的 bsk 类（在线检查下沉 CLI 侧正是为了不破坏 DDD 边界）。

- ✅ `BskHandshakeGateway` 的 int 截断 → 改用 long（major 上限 2^53-1）
- ✅ `"1."` 解析不对称 → 空 minor 段视为 0（对齐 Rust `Some("") => 0`）
- ✅ Ok/Skew 判定改用 `compare_protocol()` 而非字符串相等（`1.3.0` ≡ `1.3`）
- ✅ spec/plan/tasks 的 Method 数量 47 → 59
- ✅ spec 的适配器影响面 1 → 28
- ✅ contract 删除 `tool.wait_for_element` 与 `satisfied`/`attached`/`visible`
- ✅ contract §8 新增 IPage 返回值抹平表

## CLI 侧网关（2026-10-20，Java 侧补齐的最后一块）

**症状**：bsk 扩展握手成功、前端显示已连接，但 Agent 调 `browser` 工具仍然
「浏览器未连接」；真连 CLI 时报 `Unexpected server response: 200`。

**根因**：Java 侧只实现了**扩展侧**（`/api/agent/browser/bsk-relay`）。
bsk 协议里发请求的一端（CLI）和执行的一端（扩展）之间原本隔着 Rust daemon，
021 把 daemon 换成 Java 网关，就必须由 Java 补上 daemon 的两项职责：
把 CLI 的请求帧投给正确的浏览器、把扩展的应答帧送回 CLI。
CLI 侧端点此前**根本不存在**，`BskFrameRelay.dispatch()` 在生产代码里也没有调用方。

**修复：两种角色、两条路径、两套鉴权**

| | 扩展侧 | CLI 侧 |
|---|---|---|
| 路径 | `/api/agent/browser/bsk-relay` | `/api/agent/browser/bsk-cli` |
| 首帧 | 必须是 `system.handshake` | **不发握手**（对应 Rust CLI 的 IPC 客户端角色） |
| 鉴权 | 配对凭证（子协议 `bsk-auth.<token>` 或 `?token=`） | `X-Adapter-Secret` + `user_id` 查询参数 |
| 方向 | 网关发 `tool.*`，收应答 | CLI 发 `tool.*`，收应答 |

> 两种角色混在一条连接上会让首帧判定失去意义：扩展侧要求首帧是握手，
> 而 CLI 的第一帧恰恰是 `tool.*`。

**新增/改动的 Java 文件**

| 文件 | 职责 |
|---|---|
| `BskCliRelay` | CLI 请求的路由与转发：目标解析（`browser_id` → `user_id`）、原文转发、应答回送、在飞请求清理 |
| `BskCliConnection` | 一条 CLI 侧连接（connectionId / userId / browserId / sink） |
| `BskCliWebSocketHandler` | CLI 侧 WS 入口：请求帧排进 session 串行车道后转发 |
| `BskCliAuthInterceptor` | CLI 侧握手鉴权（密钥或回环 + `user_id` 必填） |
| `BskWebSocketSink` | 扩展侧与 CLI 侧共用的 WS 帧出口适配 |
| `BskFrameRelay` | 新增 `userId` 路由、原文 `dispatch` 重载、`failPending`、`isOnlineByUser`、`disconnectUser` |
| `BskConnectionRegistry` | 改为 `BskFrameRelay` 的薄端口适配（连接表只有一份，不再两处记账） |
| `BskRelayWebSocketConfig` | 注册 CLI 侧端点；路径取自 `reactor.opencli.bsk-cli-path` |
| `AuthenticationFilter` | 放行 `/api/agent/browser/bsk-*`（这些端点自带凭证校验） |
| `BrowserTool`（domain） | bsk 模式注入 `OPENCLI_BSK_RELAY_URL` / `OPENCLI_BSK_VISITOR_ID`，**不注入** `OPENCLI_RELAY_URL`；在线判定改看 bsk 连接状态 |
| `OpenCliProperties`（types） | 新增 `bsk-cli-path`（CLI 侧路径的唯一事实来源） |

**串行语义**：同 `session_id` 的请求进同一条 FIFO 车道，严格按提交顺序串行转发
（契约 T6.5）。车道任务要阻塞等扩展应答，所以用**可增长线程池**而不是
ForkJoinPool——阻塞公共池会拖住整个 JVM 的并行任务。

**端到端实测**（真实 app 实例 + 真实 TS `BskClient`）：

| 步骤 | 结果 |
|---|---|
| 扩展侧 WS 握手 | `101` + 握手应答 `{"result":{"server":"browser-skill-daemon",...}}` ✅ |
| `/api/agent/browser/status` | `connected=true` ✅ |
| CLI 侧 WS 握手 | `101` ✅ |
| CLI 发 `tool.navigate` | 扩展侧收到**原样**转发的帧 ✅ |
| 扩展回 `{id,result}` | CLI 侧收到同一 id 的应答帧 ✅ |
| 扩展断开后 CLI 再请求 | `{"error":{"code":"protocol_error","data":{"reason":"extension_disconnected"}}}` ✅ |
| `opencli bilibili hot`（BROWSER_BACKEND=bsk） | `tool.session_start` → `tool.navigate` → `tool.evaluate` → `tool.session_stop` 全链路 ✅ |

**顺带修掉的两个坑**

1. **TS rpc id 撞车**：TS `BskClient` 原来用进程内计数器 `bsk-1`、`bsk-2`……
   同一个网关可以同时挂着多个 CLI 进程（Java 每次调 `browser` 工具就拉起一个），
   它们的 id 会撞，导致两个请求的应答被搞混。已改成 `bsk-<进程标签>-<序号>`
   （对齐 Rust 的 `random_id()`）。
2. **`bsk-cli.ts --url` 默认值**：原来取 `OPENCLI_RELAY_URL`（bsk 模式下是老的
   HTTP 地址），已改为优先 `OPENCLI_BSK_RELAY_URL`。

**遗留**

- ⚠️ `user_id` 以明文查询参数传输（与老 relay 的 `OPENCLI_RELAY_VISITOR_ID` 一致）。
- ⚠️ 配对表在内存里：**Java 重启后扩展必须重新配对**（前端「连接浏览器」重新出码）。

---

## browser 工具的命令面开关（2026-10-20，surface=bsk）

### 问题

`browser` 工具永远跑 `opencli <argv>`，所以模型在工具描述里看到的是 opencli 的
词汇（`list`、`<site> <command> --help`），写出来的也是 opencli 命令；想用 bsk
就只能写 `browser bsk ...`，而 opencli 根本没有 `bsk` 这个子命令
（`error: unknown command 'bsk'`）。`opencli external register bsk` 也走不通——
包装层会强制追加 `-f json`，而 `register` 不接受该参数。

即：**`BROWSER_BACKEND=bsk` 只是把「opencli 的站点适配器」换了个执行后端，
命令面还是 opencli 的**，两套词汇在同一个工具里串台。

### 设计

两个**正交**的开关：

| 开关 | 作用 | 取值 |
|---|---|---|
| `reactor.opencli.backend` | opencli 的站点适配器跑在哪个后端上 | `""`（BrowserBridge）\| `bsk`（ReactorPage） |
| `reactor.opencli.surface` | `browser` 工具暴露哪套命令 | `""`（opencli 站点适配器）\| `bsk`（bsk 原生命令） |

`surface=bsk` 时：

- 工具描述只列 bsk 命令（`navigate` / `click` / `observe` / `fill` / `press` …），
  并明确写出「只使用上面这些命令」。描述里不出现 `list` / `<site>` / `--help`——
  两套词汇同时出现正是串台的根源。
- 进程换成 `bsk-command` + `bsk-prefix-args`（默认 `node` + `dist/src/bsk-cli.js`），
  argv 是 `[bsk-cli.js, --json, <命令...>]`；**不追加** opencli 的 `-f json`。
- 在线判定、网关地址、`user_id` 全部走 bsk 那一套；`BROWSER_BACKEND` 不再注入
  （opencli 进程根本不参与）。
- 会话由 Java 按 `requestId` 定（`OPENCLI_BSK_SESSION_ID`），模型不传 `--session`；
  同一轮里的 `observe` → `click @e3` 共享同一个会话，`@eN` 引用才连得上。
- `bsk-prefix-args` 没配时**直接报错**（`bsk_surface_unavailable`），
  绝不悄悄退回 opencli——那正是要避免的事。

### 顺带补上的三个 bsk 事实

1. **`browser.list` 必须由网关回答**。它是 daemon 层方法，扩展没实现；转发过去
   只会得到 `unknown_method`。`BskFrameRelay.browserStatusEntries()` 用握手帧里的
   `browser` / `label` / `instance_id` 拼出 `BrowserStatusEntry`，按 `connected_at_ms` 排序
   （对齐 `daemon/ipc.rs` 的 `handle_browser_list`）。
2. **`session start|stop` 走扩展层**。原来映射到 daemon 层的 `session.start` /
   `session.stop`（扩展不实现）；已改为 `tool.session_start` / `tool.session_stop`，
   并自己生成会话 id（扩展层的 id 由客户端定）。
3. **会话丢失自愈**。扩展的 `SessionManager` 在内存里，transport 断开时会被整体清掉；
   命令报 `not_found` + `session <id> unknown` 时，`bsk-cli` 补一次
   `tool.session_start` 再重试原命令。用错误码+消息判定，不靠 `already exists` 字符串。

### 端到端实测（真实 app 实例 + 真实 `bsk-cli` + 带会话语义的 mock 扩展）

| 步骤 | 结果 |
|---|---|
| `bsk-cli --json click @e3`（会话不存在） | `tool.click` → `not_found` → `tool.session_start` → `tool.click` ✅ |
| `bsk-cli --json observe`（会话已存在） | `tool.observe` 直接返回 ✅ |
| `bsk-cli --json click @e5 --session bsk-req-2`（根选项写在子命令后） | 前移后正常解析 ✅ |
| `bsk-cli --json bilibili hot` / `list` | `unknown command`（opencli 词汇在 bsk 面不可用）✅ |
| `browser.list` | 网关直接应答，扩展侧未收到该帧 ✅ |

### 改动文件

| 文件 | 改动 |
|---|---|
| `OpenCliProperties`（types） | 新增 `surface` / `bsk-command` / `bsk-prefix-args` |
| `BrowserTool`（domain） | 命令面分支：描述、argv、环境变量、会话 id |
| `application-dev.yml` | `surface: "bsk"` + `bsk-command` / `bsk-prefix-args` |
| `bsk-cli.ts` | `--session` 默认取 `OPENCLI_BSK_SESSION_ID`；`hoistRootOptions`；会话自愈；`session start/stop` 改走扩展层 |
| `BskFrameRelay`（trigger） | 记录握手参数与连接时间；新增 `browserStatusEntries()` |
| `BskCliRelay`（trigger） | `browser.list` 就地应答，不转发 |
| 测试 | `BrowserToolBskSurfaceTest`（5）、`BskCliRelayTest` +1、`bsk-cli.test.ts` +6 |

### 遗留

- ⚠️ `surface=bsk` 下没有站点适配器（`bilibili hot` 这类命令不可用），
  这是刻意的：要站点适配器就把 `surface` 置空，用 `backend=bsk` 让它们在 bsk 上跑。
- ⚠️ 会话 id 按 `requestId` 定，跨轮不共享。跨轮复用同一浏览器上下文需要另行设计
  （扩展侧会话本身也不耐久）。

---

## bsk 原语命令实测不符合项的第一轮修复（2026-10-21）

全量实测 47 个 bsk 原语后，把不符合预期的项分成三类：**A 我们这侧的 bug**、
**B 上游既有设计/文档缺失**、**C Agent 调用方式错误**。本轮只修 A 类。

### 判定要点

| 现象 | 判定依据 |
|---|---|
| `wait-ms` / `session list` → `unknown_method` | A：Rust 里这两个是 **daemon 层**（`daemon/ipc.rs:311` `Method::ToolWaitMs`、`handle_session_list`），扩展 `dispatcher.ts` 的 switch 里根本没有这两个 case。021 把 daemon 换成 Java 网关时只接管了 `browser.list`。 |
| `tab create --url <https>` → `relay URL must use ws://` | A：根级 `--url` 与子命令 `--url` 撞名，commander 让 program 层先吃掉。Rust 版根级没有 `--url`（relay 走 daemon socket），是移植时加的。 |
| `tab select/close <id>` → `requires a tab id` | A：commander 位置参数是字符串，`requiredTabId` 只认 `number`；Rust 的 `i64` 由 clap 转。 |
| `click --button up` → `cdp_failed: Invalid mouse button` | A：Rust 用 `ValueEnum` 在客户端拒绝，我们透传到 CDP 才报错。 |
| `session start`（重复 id）→ `already exists` | A：Java 按一次 run 注入固定 session id，重复 start 是常态；自愈只认 `not_found`。 |
| `screenshot` 约 50% 超时 | A：CLI 35s vs 网关 60s 预算错位；`--full-page` 120s+5s 更必然被 60s 掐断。 |
| `press Alt/Return/Insert/F13+` → `unknown key` | B：扩展 `SPECIAL_KEYMAP` 只有 13 键 + F1–F12（`interaction.ts:1356`）。修饰键用 `--modifiers`。 |
| `network --include-stack` | C：该选项只属于 `console`（`console.rs:38`），`NetworkArgs` 与 schema 都没有。 |
| `emulate --accept-language` 需 `--ua` 等 | B：与 Rust `emulate.rs:326-344` 逐行一致（连文案都相同），改它等于偏离上游。 |

### 本轮改动

| 文件 | 改动 |
|---|---|
| `BskCliRelay`（trigger） | 新增 `session.list` / `tool.wait_ms` 就地应答；等待预算固定为 ≥240s（必须大于 CLI 侧最长命令预算，否则 CLI 先走、请求成孤儿） |
| `bsk-cli.ts` | 根级 `--url` → `--relay`；`requiredTabId` 接受字符串；`--button` 加 `choices()`；`session start` 遇 `already exists` 先 stop 再重建 |
| 测试 | `BskCliRelayTest` +4（session.list / wait_ms ×3）；`bsk-cli.test.ts` +5（--relay 前移 / tab create --url / 位置 tab id / 非法 button / 重复 session start） |

### E2E（真实网关 + 会话感知 mock 扩展）

| 命令 | 修复前 | 修复后 |
|---|---|---|
| `wait-ms 300` | `unknown_method` | `{waited_ms: 300}` ✅ |
| `session list` | `unknown_method` | `{sessions:[{browser_instance_id, created_at_ms}]}` ✅ |
| `tab create --url https://example.com` | `relay URL must use ws://` | `tool.tab_create` 收到 url ✅ |
| `tab select 123456` | `requires a tab id` | `tool.tab_select {tab_id:123456}` ✅ |
| `click --button up` | `cdp_failed: Invalid mouse button` | 客户端拒绝（choices）✅ |
| `session start` ×2（同一 id） | `already exists` | stop → start，幂等成功 ✅ |

### `session.list` 与 `session_count`（同日补充实现）

初版是占位（按在线扩展生成、`session_id` 为空、`session_count` 硬编码 0）。已改为
**网关记账**，与 Rust daemon 的 `SessionRegistry` 同构：

| 时机 | 动作 |
|---|---|
| `tool.session_start` **成功应答** | 登记 `sessionId → (connectionId, agent_window_id, interaction, created_at_ms)` |
| `tool.session_stop` 成功应答 | 删除 |
| 任意 `tool.*` 回 `not_found` | 删除（扩展 SW 重启后它那边的会话已消失） |
| 扩展连接断开 | 该连接的全部会话整批删除 |

`browser.list` 的 `session_count` 也改为从这张表实时统计，不再是硬编码 0。

**精度边界**（与 Rust 相同，不是缺陷）：扩展 service worker 重启但 WS 未断时，
网关会短暂保留已失效的条目，直到该会话上的下一次调用返回 `not_found` 触发清理。
Rust 的 `sessions.rs` 里有同样的注释（"leaving an orphan row visible to
`bsk session list`"）。

E2E 验证：start 后 `session list` 有 1 条且 `session_count=1`；stop 后归零；
杀掉扩展进程后归零。
- ⚠️ B 类（press 键白名单、ref 导航后失效、console/network 跨导航不清）未改：
  属上游实现，改了就与 Rust 版本分叉。建议改为补进 `BSK_ARGS_DESCRIPTION` 的提示词。
- ⚠️ `observe --cursor` 立即过期与 `wheel` 无 selector 不滚动需**带日志复现**后再定性，
  本轮未凭代码推断改动。


---

## cancel 转发（2026-10-21 补充）

### 问题

Rust daemon 有 `cancel_forward.rs`，把 CLI 的 `cancel {rpc_id}` 转成发给扩展的
`cancel` 帧。Java 网关**没有这个分支**，`cancel` 被当普通 `tool.*` 转发 —— 而
扩展的 `dispatch()` 对 `cancel` 走的是**快路径**（`dispatcher.ts:276`），不是
switch 里的 case，所以网关转发过去其实也能工作，但**网关自己不知道在飞请求
属于哪条扩展连接**，无法可靠投递。

更严重的是：网关没有 `cancel` 分支时，`cancel` 会被 `resolveTarget(cli)` 按
「当前 CLI 的默认目标」投递，而不是「承载该请求的那条连接」—— 多浏览器时会
取消错对象。

### 实现

`BskCliRelay` 新增 `cancelFrame()`，语义对齐 Rust `handle_cancel`（`ipc.rs:753`）：

1. 查本地在飞表 `inFlight: rpcId → InFlightCall(cliConnectionId, extensionConnectionId)`
2. 命中 → 用 `frameRelay.sendRaw()` 把 `cancel` 帧**直接写进原来那条扩展连接**
3. 未命中 → 如实回 `{cancelled:false}`，不编造成功
4. 缺 `rpc_id` → `invalid_params`

`InFlightCall` 从原来的 `Map<String,String>`（只记 CLI 连接）扩成两个字段，
因为取消必须打到原连接，不能走当前 CLI 的默认路由。

`BskFrameRelay` 新增 `sendRaw(connectionId, rawJson)`：fire-and-forget 写帧，
不注册等待者（Rust 的 `forward_cancel_to_browser` 也是直接 `sink.send`）。

### 扩展侧确认

之前我判断「扩展没实现 cancel，补了也没用」是**错的**。扩展在
`dispatcher.ts:276` 实现了：

```ts
if (req.method === "cancel") {
  const ac = this.inflightAbortControllers.get(params.rpc_id);
  if (ac) ac.abort();
  this.transport.send({ id: req.id, result: { cancelled: ac !== undefined } });
  return;   // 快路径，不进 switch
}
```

### E2E

用支持 cancel 的 mock 扩展（`observe` 变成 10 秒可中断命令）：

```
aborting at 1016 ms
result: cancelled elapsed: 3018 ms     ← 3 秒返回，不是等满 30 秒超时
mock 收到 6 条 cancel 帧
```

3 秒 = `CANCEL_RESPONSE_GRACE`（2s）+ 握手开销。

### 仍未移植的 daemon 职责

| 缺口 | 影响 | 说明 |
|---|---|---|
| 心跳 / `unresponsive` | 扩展假死时白等 240s | `BrowserStatusEntry.unresponsive` 未填 |
| `system.ping` / `system.status` | 无 | 我们的 CLI 不暴露这两个命令 |
| `session.stop_all` | `session stop --all` 会得到 `unknown_method` | 可用会话表逐个 stop 补 |
| `transfer.*`（5 个） | 无 | upload/download 本就禁用，有意不做 |
| `session.start` / `start_tracked` / `session.request` | 无 | 我们改走扩展层 `tool.session_start` |
| `audit.rs` 审计 | 无 | 纯可观测性 |
| 进程生命周期（`start.rs`/`probe`/`lockfile`/`info`） | 无 | 由 Spring Boot 容器管 |
| `session.user_interrupt` 事件 | 用户在浏览器点「打断」不生效 | `BSK_EVENT` 目前只打 debug 日志 |
| 多浏览器歧义选择 | 单浏览器无感 | `resolveTarget` 只做精确→最近连接 |


---

## session start 幂等 + 默认不关窗口（2026-10-21 修正）

### 问题

上一轮把「`session start` 撞到已有 id」改成 **stop → start**。这在 agent 反复调用的
场景下是错的：

- `handleSessionStop` 会关掉 Agent Window 及其标签页 → **用户正在看的那一页被关掉**
- 反复调用会反复关开，窗口闪烁
- stop 失败时（borrowed tab 归还失败）start 也跟着失败，会话半死

### 实现

改成**幂等**：`already exists` 时直接返回成功，不动现有会话。

```json
// 第 1 次
{ "agent_window_id": 1, "interaction": {...}, "session_id": "bsk-idem-1" }
// 第 2+ 次
{ "session_id": "bsk-idem-1", "reused": true }
```

**代价**：幂等路径拿不到 `agent_window_id`（扩展的 `already exists` 错误里没有）。
agent 后续命令只用 `session_id`，不依赖 window id；需要时用 `session list` 查。

E2E：连调 3 次，mock 收到 `session_start: 3 | session_stop: 0`，窗口未被关闭。

### 生命周期约定（与原版 BSK 的差异）

原版 `SKILL.md` 要求 agent 任务结束**必须** `bsk session stop <id>`。我们反过来：

> **任务完成后不要关闭会话或浏览器窗口**：保留窗口，用户才能回看这次操作打开了
> 哪些页面。只有用户明确要求关闭浏览器时，才调用 `session stop`。

理由：本工程的使用者是「让 agent 代操作，然后自己去看看它干了什么」。窗口是产物，
不是需要回收的资源。

`session stop` 命令**保留**（用户显式要求关闭时用），只是不再作为默认收尾动作。

### 已知遗留：跨任务窗口累积

每次 agent run 是新的 `requestId` → 新 session id → 新 Agent Window。旧的不会被
自动清理。这是上面「保留窗口」约定的必然代价，暂不处理。

若将来需要，可参考 OpenCLI 的空闲回收（`IDLE_TIMEOUT_DEFAULT = 30s` /
`IDLE_TIMEOUT_INTERACTIVE = 10min` + `chrome.alarms` 做 MV3 恢复），但那要改
`BrowserSkill/apps/extension` 第三方源码。


---

## 会话改由 agent 自己管（2026-10-21）

### 问题

Java 侧按 `requestId` 注入 `OPENCLI_BSK_SESSION_ID`，导致：

- agent 无法主动开第二个会话（`session start` 永远复用注入的那个 id）
- 提示词还明确写着「不要自己传 --session」，把这个能力堵死了
- 跨任务窗口累积：每次 run 新 requestId → 新会话 → 新窗口，旧的没人清理

### 实现

**id 选择规则**（`bsk-cli.ts`）：

| 场景 | 行为 |
|---|---|
| agent 显式 `--session <名字>` | 复用它；重复 start 幂等（`reused: true`），不 stop 不重建 |
| 没传（含只有 Java 注入的默认值） | **生成新 id**，开新会话 |

判定依据是 commander 的 `getOptionValueSource('session')`：`'cli'` 才算显式，
env 注入的默认值不算。

**自愈收窄**（`runWithSessionRecovery`）：只对 Java 注入的默认会话补建。
agent 显式指定的 id 不存在时原样抛 `not_found`——悄悄建一个会让它以为自己
还在操作原会话。

**输出带 session_id**（`humanLine`）：结果里没有 `session_id` 时补上实际用的
那个，agent 同时开多个会话时每条输出都能核对。

**提示词**（`BSK_ARGS_DESCRIPTION`）：删掉「不要自己传 --session」，改为说明
可以新建/切换/切回多个会话，并保留「任务完成不要关窗口」。

### E2E

```
A) 不传 --session        → session_id: bsk-mvhsznkz-968nz5   （新生成）
B) 再 start              → session_id: bsk-mvhsznti-811f2p   （又一个新的）
C) --session 小红书       → session_id: 小红书               （语义化名字）
D) --session 小红书 再来   → reused: true                    （幂等）
E) --session 小红书 navigate → navigate ok session_id=小红书 url=https://x.com
```

### 遗留

- 会话名就是任意字符串，`小红书` 这类中文名可用。
  （标签绑定已补齐，见本文「移植 OpenCLI 的会话标签绑定」。）
- 窗口仍会累积（每次 `session start` 一个新 Chrome 窗口，同一 profile、共享 cookie）。
  这是「保留窗口让用户回看」的代价，暂不回收。


---

## 对齐 OpenCLI 的会话交互模型（2026-10-21）

### 变更

**Java 侧不再注入任何 session id。** 删掉 `BrowserTool` 里的
`env.put("OPENCLI_BSK_SESSION_ID", resolveBskSessionId(agentContext))` 与
`resolveBskSessionId()` 方法本身。

会话身份完全由 agent 用 `--session <名字>` 指定，与 OpenCLI 的 `<session>`
位置参数语义一致：

| | OpenCLI | 我们（改后） |
|---|---|---|
| 会话从哪来 | `opencli browser <name> <cmd>`，名字即身份 | `bsk --session <name> <cmd>` |
| 名字不存在 | 扩展 `createOwnedTabLease()` 自动建租约 | CLI `runWithSessionRecovery` 自动 `tool.session_start` |
| 必填吗 | 是（位置参数） | 是（无默认值，缺了报 `requires --session`） |
| 谁决定名字 | 调用方 | 调用方 |

### 自愈的重新定位

`runWithSessionRecovery` 之前是"补丁"，现在它就是我们的
`createOwnedTabLease`：**名字不存在就建，用的还是 agent 给的那个名字**，
agent 侧看到的身份不变。

之前曾改成"只对 Java 注入的默认会话补建、显式指定的不自愈"——那个方向是错的，
已回退。按 OpenCLI 模型，显式名字一样要自动建。

### 提示词（`BSK_ARGS_DESCRIPTION`）

> 每一条浏览器命令都必须带 `--session <名字>`：这个名字就是你要操作的那个浏览器
> 上下文的身份，同一批操作要始终传同一个名字，`@eN` 引用才连得上。名字由你自己取，
> 建议用有意义的词；名字不存在时会自动创建一个新会话，不用先调 `session start`。
> 用不同的名字就能开多个互不干扰的会话；用之前的名字就能切回那个会话继续操作。

### E2E（不设 `OPENCLI_BSK_SESSION_ID`，模拟 Java 不注入）

```
1) bsk navigate https://x.com
   → Error: navigate requires --session <name>; pick a stable name ...
2) bsk --session 小红书 navigate https://x.com
   → tool.navigate → not_found → tool.session_start(小红书) → tool.navigate
   → navigate ok session_id=小红书 url=https://x.com
3) bsk --session 小红书 observe
   → tool.observe  （命中已有会话，不再建）
   → observe ok session_id=小红书
4) bsk --session 微博 navigate https://weibo.com
   → tool.navigate → not_found → tool.session_start(微博) → tool.navigate
   → navigate ok session_id=微博 url=https://weibo.com
```

### 与 OpenCLI 仍存的两个差异

1. **窗口模型**：OpenCLI 用共享容器 + tab group，多会话共用 2 个窗口；
   BSK 每个 session 一个 Agent Window。所以名字开多了仍是多窗口
   （同一 Chrome profile、共享 cookie、不是新进程）。
2. ~~**标签绑定**~~：已在 2026-10-23 移植，见下一节。

---

## 移植 OpenCLI 的会话标签绑定（2026-10-23）

### 问题

BSK 在命令没有 `tab_id` 时取 **Agent Window 的 active tab**，所以用户在
Agent Window 里自己新开/切换标签，agent 后续命令就打到那个标签上。
OpenCLI 不会这样：`TargetLease.preferredTabId` 是会话级强绑定，
`resolveTab()` 完全不看 active tab。

### 落点（只改扩展）

| 文件 | 变更 |
|---|---|
| `session-manager/manager.ts` | `SessionContext` 新增 `boundTabId` / `homeTabId`；`start()` 绑定首页标签；`forgetClosedTab()` 清绑定 |
| `tools/shared.ts` | `resolveVisibleTargetTab()` 默认分支改读 `ctx.boundTabId`，不再 `query({active:true})`；无绑定 → `not_found`；受限标签回退候选收窄到 `isAgentControlledTab` |
| `tools/tabs.ts` | `tab_select` / `tab_borrow` 写绑定；`tab_return` 回落到 `homeTabId`；`tab_close` 关闭绑定标签时清空 |
| `tools/audit-context.ts`、`debug/manager.ts` | 审计与调试面板同样读绑定，避免"观测的标签 ≠ 操作的标签" |
| `docs/scroll-to.md`、`docs/wheel.md` | 默认目标说明改为"会话当前标签" |
| `BrowserTool.java`（`BSK_ARGS_DESCRIPTION`） | 告诉 agent：`tab select` 固定目标、`tab create` 不改目标、绑定标签被关会报错 |

`adapter-host` / `bsk-cli` / Java 网关都不用改：页面命令本来就不传 `tab_id`。

### 语义决策

- `tab create` **不**改变绑定（与 OpenCLI 的 `tabs new` 一致）；要操作新标签需 `tab select` 或 `--tab-id`
- 显式 `--tab-id` 只影响本条命令，不更新绑定
- 绑定标签被关闭 → 直接 `not_found` 并提示重新选择，**不**自动顶替到别的标签

### 验证

`cd BrowserSkill/apps/extension && npx vitest run`（2577 项，122 skipped）与
`npx tsc --noEmit` 全绿。核心回归用例在 `tools/__tests__/shared.test.ts`
（"keeps the bound tab when the user switches to another tab"）。

---

## 移植 OpenCLI 的三个原语（cookies / frames / cdp）

OpenCLI 扩展里有、bsk 协议没有的三个原语，已补到 **TS 侧**（我们实际运行的链路：
`adapter-host` → Java 网关 → BSK 扩展）。**没有动 `BrowserSkill/crates/**`**——
那是上游原版 Rust CLI，我们不运行它，且本机无 `cargo` 无法验证。

### 落点

| 原语 | 扩展 handler | 命令层 | 说明 |
|---|---|---|---|
| `tool.cookies` | `apps/extension/src/tools/cookies.ts` | `adapter-host/src/bsk/commands/primitives.ts` | 只读 |
| `tool.frames` | `apps/extension/src/tools/frames.ts` | 同上 | 诊断用 |
| `tool.cdp` | `apps/extension/src/tools/cdp.ts` | 同上 | 25 项 allowlist |

CLI：`bsk cookies [--domain|--url]`、`bsk frames`、`bsk cdp <method> [--params <json>]`。

### 为什么 Java 网关不用改

`BskCliRelay.forward()` 只对 `browser.list` / `session.list` / `session.stop_all` /
`tool.wait_ms` / `cancel` 做特殊分支，**其余 `tool.*` 原样转发给扩展**。
所以扩展加了 handler 就通，网关零改动。

### 为什么 `METHODS` 表里没有它们

`adapter-host/src/bsk/methods.test.ts` 用正则扫 `method.rs`，要求 `METHODS` 与 Rust
的 `#[serde(rename)]` **逐字且同序**一致。这三个方法上游没有，混进去会让漂移测试
失去意义。因此单列 `EXTENSION_METHODS`，`Method` 类型取并集，`effects.ts` 里的
`Record<UpstreamMethod, …>` 仍只镜像上游。

### 三个安全决策（勿改）

1. **cookies 只读**。OpenCLI 本身也只调 `getAll`；写入是"铸造凭证"的原语，
   不应顺手带进来。
2. **必须给 scope**。`url` > `domain` > 目标标签的 origin，三者都推不出时
   **拒绝**而不是 dump 整个 profile 的 cookie。
3. **cdp 走 allowlist**。照抄 OpenCLI `CDP_ALLOWLIST`（去掉 `Runtime.enable`——
   bsk 有自己的 attach 流程）。有测试钉住 `Runtime.evaluate` **不在**名单里，
   否则 `tool.evaluate` 的沙箱检查会被绕过。

### 效果分类

- `tool.cookies` / `tool.frames` → `PassiveRead`（不派发页面输入，可读未借用的用户标签）
- `tool.cdp` → `BrowserMutation`（与 `tool.evaluate` 同理：调用方选命令，daemon 无法
  静态区分读写）。**实测**：`browser_mutation` 会无条件走 `enforceAgentWindow`，
  连本地会话也会拒绝 Agent Window 之外的标签；`passive_read` 才放宽。

---

## 不是缺口的：`frameIndex`

复盘时曾把 OpenCLI 的 `exec` / `cdp` 的 `frameIndex` 参数列为"bsk 协议无 frame 参数"。
**这个结论是错的**，不要再当缺口修。

OpenCLI 的做法：`frames` action 返回一份**位置索引**清单
（`background.ts:1577` `enumerateCrossOriginFrames`，同源子 frame 不占编号），
之后带 `frameIndex: N` 让 `Runtime.evaluate` 跑在那个跨域 iframe 里。

bsk 的做法：`observe` / `snapshot` 产出 `@eN` 时，**ref 已经带上了它所属的 frame 身份**
（`resolveBackendNode` 返回 `cdpTarget.sessionId` + `frameId`），后续
`click @e3` / `fill @e3` 自动路由到正确的 CDP target。

所以：

- **不需要 `frameIndex`**，也不需要给 `tool.evaluate` 加 frame 参数。
- bsk 的**身份绑定**比 OpenCLI 的**位置索引**更稳——页面 DOM 一变
  （iframe 卸载 / 新加载），`index: 1` 可能指向完全不同的 frame。
- 操作跨域 iframe 的正确姿势是 **`observe` 拿 ref 再操作**，不是手动选 frame。
- `tool.frames` 的定位是**诊断**（"这页有哪几个跨域 iframe"、"为什么这个 ref 点不到"），
  不是操作入口。**不要给它加 `frame_index` / `frame_id` 参数**——那等于把
  OpenCLI 的位置索引模型重新引进来，和 ref 身份绑定形成两套寻址，反而更容易出错。

---

## 待修：`navigate` 没有 URL scheme 校验（安全缺口，已确认未修）

**状态：已确认，用户决定暂不修。**

### 证据

`apps/extension/src/tools/navigation.ts:785`：

```ts
if (!params || typeof params.url !== "string" || params.url.length === 0) {
  return { code: "invalid_params", message: "navigate requires a url" };
}
```

只有类型和长度检查，**没有 scheme 校验**，随后把 `params.url` 直接交给
`chrome.tabs.update`（`navigation.ts:807`）和 `Page.navigate`（`navigation.ts:840`）。
`handleTabCreate` 同样没有等价校验。

### 影响

| URL | 现状 | 后果 |
|---|---|---|
| `javascript:...` | 通过 | **在当前页执行任意 JS**，绕过 `tool.evaluate` 的 `enforceAgentWindow` 沙箱 |
| `file:///...` | 通过 | 读取本地文件 |
| `data:text/html,...` | 通过 | 在无 origin 上下文执行 |

`javascript:` 这条最关键：`tools/evaluate.ts` 开头的设计红线明确写着
"`evaluate` must not be useful as a token-exfil window against arbitrary user
tabs"，但 `navigate` 可以完全绕过——`javascript:` URL 在当前页面上下文里执行。

### 修法（~10 行，两个文件）

```ts
// 对齐 OpenCLI `isSafeNavigationUrl`
function isSafeNavigationUrl(url: string): boolean {
  return url.startsWith("http://") || url.startsWith("https://");
}
```

在 `handleNavigate` / `handleTabCreate` 入口拒绝非 http(s)。

**修之前必须先 grep `adapter-host/clis/`**，确认没有适配器依赖 `about:blank` /
`data:` / `javascript:` 导航——加严会打断它们。

### 另外两项核实结论（不是 bug）

- **redirect body 覆盖**：不适用。BSK 的 `NetworkEntry`（`transport/types.ts:238`）
  不含任何 body 字段，`grep postData chromium-cdp.ts` 零命中——BSK 从不抓 body，
  所以 OpenCLI 那个"30x 重发 requestWillBeSent 会抹掉原始 POST body"的问题不存在。
- **network body 捕获**：是**功能缺口**不是 bug。BSK `tool.network` 只做元数据
  （url/method/status/timing），看不到请求体和响应体。OpenCLI 有 8MB response /
  1MB request 的 body 捕获。要不要补取决于场景。

## `tab borrow` / `tab return`：CLI 补齐 + 帧超时按方法算（2026-10-21）

**起因**：实测远程链路上 `--tab-id <用户标签页>` 被 `permission_denied` 拦下，
但 CLI 里根本没有 `borrow` 子命令，agent 无法主动发起借用。

### 拦截点（精确位置）

| 报错 | 位置 | 触发者 |
|---|---|---|
| `Authorize this tab with tab_borrow before reading or operating it` | `apps/extension/src/tools/shared.ts:201-206` | `resolveTargetTab`——读与写工具**全部**共用 |
| `<tool>: borrow this tab before controlling it remotely` | `apps/extension/src/tools/tabs.ts:536-541` | `authoriseAgentTab`——只有 `tab_select` / `tab_close` |

判定函数是 `isAgentControlledTab`（`session-manager/manager.ts:23-29`）：
`agentCreatedTabs ∪ borrowedTabs ∪ observedTabs`。`observedTabs` 只有
`task-popups.ts:71` 会写（click/press 观察窗口内的 popup）。

**只在远程模式生效**：`background.ts:83` 的 `remote: () => remoteEndpoint !== null`。
本地 daemon 连接时 `remote=false`，两道门都不触发。

> 纠正一处流传的错误说法：「读操作不需要 borrow 是有意为之的设计」在**当前代码
> 版本不成立**。只有 `tab list` 免检（不走 `resolveTargetTab`）。文档
> `docs/remote-extension-connection.md:194` 与代码一致：reads / screenshots /
> page operations 全部要求 tab 是 create 或 borrow 来的。

### 修复内容

1. **CLI 补两个子命令**（`bsk-cli.ts`）：
   - `tab borrow [tab-id] [--timeout <duration>]` → `tool.tab_borrow`
   - `tab return [tab-id]` → `tool.tab_return`
   - 命令层 `tabBorrow()` / `tabReturn()` 早已存在（`commands/tab.ts:56,73`），
     协议常量与 effect 分类也齐了，**只是没挂到 commander 上**——是 TS 重写时的
     遗漏，不是上游设计如此（Rust `cli/tab.rs:36-40` 有 `Borrow` / `Return`）。
   - `--no-confirm` 保留为 legacy 但**会打 warning**：扩展直接忽略这个参数
     （`tabs.ts:89-90`），静默吞掉会让人以为「我关掉确认了」。
   - `borrow_confirmation: "always"` 改不了：那是扩展设置里的 `confirmTabBorrow`
     （`lib/interaction-preferences.ts:11`），只能用户在扩展弹窗里关。

2. **帧超时按方法算**（`BskFrameRelay.timeoutSecondsFor`）：
   - 原本**所有帧一律 60s**，`BskProperties.sessionTimeoutSeconds = 60`。
   - borrow 默认要等用户确认 60s 再移动标签 → 必然被提前判死。同类问题还有
     `request-help` 300s、整页截图 120s。
   - 对齐 Rust `daemon/ipc.rs` 的 `tool_dispatch_transport_timeout`：
     borrow 用 `confirmation_timeout_ms`（默认 60s）+ 15s 移动；整页截图无
     `timeout_ms` 时按 120s；`upload/download/request_help/navigate*/reload/
     wait_for_navigation` 在自身预算上加 2s grace（传输层不能覆盖扩展已产出的
     结果，如 `reached:"timeout"`）。
   - **超过** `session-timeout-seconds` 的预算额外 +25s 网关余量。方向必须让
     网关比客户端更耐等（客户端 borrow 是 60+15+2+5=82s），否则客户端先放弃、
     网关后到点，请求挂成孤儿。
   - 不超配置值时不加余量：`session-timeout-seconds` 是运维权威开关，不能凭空
     抬高（否则「配 60s」实际变 85s，配 1s 的测试也失去意义）。

### 验收

- `BskFrameRelayTest` +4（borrow 预算 / 网关必须比客户端耐等 / self-deadline grace /
  配置为 0 时任何方法都不造截止时间）；bsk 网关共 124 项全绿。
- `bsk-cli.test.ts` +3（borrow/return 接线 / `--timeout` 透传 / `--no-confirm` 告警）；
  bsk 子树 233 项全绿。
- 既有失败（**与本次无关**，已用移除改动后的 baseline 复跑确认）：
  `plugin.test.ts` ×9（Windows 无开发者模式，`EPERM: symlink`）、
  `extension-manifest-regression.test.ts`（`adapter-host/extension/manifest.json` 未纳入版本控制）。

## 两处上线阻塞修复（2026-10-21）

### 1. 关掉 `reactor.browser-bsk.enabled` 会让整个应用启动失败

`BskProperties` 只被 bsk 包内**两个带 `@ConditionalOnProperty` 的** `@Configuration`
（`BskRelayWebSocketConfig` / `BskRelayBeansConfig`）用 `@EnableConfigurationProperties`
注册。开关一关，条件失效 → bean 不存在。而 `BrowserPairingController` 是**无条件**
注册的、构造器里就要它 —— 于是「关掉 bsk」反而让整个应用起不来。

**修法**：新增 `trigger/config/BskPropertiesConfig`（无条件，沿用仓库既有的
`BrowserRelayPropertiesConfig` 模式）。原则：**开关决定要不要注册 WS 端点，不决定
配置对象本身在不在。**

`BskProperties` 是唯一被无条件消费的 bsk bean（其余 `BskFrameRelay` 等只被带条件的
配置引用），补这一个就够。

### 2. `session.list` / `session.stop_all` 未按 user_id 过滤（跨用户泄露 + 破坏）

这两个是 daemon 层方法，由网关替 Rust daemon 回答。Rust daemon 是**单机单用户**的，
`SessionRegistry` 天然只有自己的会话；我们这台网关**同时服务所有用户**，不过滤就等于：

- **泄露**：A 用户的 session id / Agent Window id / 交互策略暴露给 B 用户；
- **破坏**：B 一个 `session.stop_all` 就能停掉 A 浏览器上正在跑的会话。

**修法**：会话挂在扩展连接上，而连接带 `userId`（`RegisteredConnection.userId`），
所以按连接归属过滤即可 —— `sessionStatusEntries(userId)`，会话本身不需要记 userId。

保留 `sessionStatusEntries()` 无参重载（= 不过滤）供内部维护用（`browser.list` 的
`session_count`）。连接已断开（`connection == null`）的残留条目按可见处理：
断开即不可路由，任何 CLI 都转发不过去，留着只是清单里有僵尸条目，不构成泄露。

### 验收

- `BskCliRelayTest` +2：`sessionListOnlyReportsTheCallingUsersSessions`、
  `sessionStopAllLeavesOtherUsersSessionsRunning`。
- `BskPropertiesAvailabilityTest` +2：只注册 `BskPropertiesConfig`（不带任何 bsk
  端点配置）时 bean 仍存在；`enabled=false` 能正确读入。
- bsk 共 128 项全绿；`*BoundaryTest` 27 项全绿；全工程 `mvn clean compile` 通过。

---

## 移植 OpenCLI 的两个能力：evaluate 指定 frame + screenshot 尺寸控制（2026-10-23）

### 背景

对照 OpenCLI 扩展（`browser-extension/src/cdp.ts`）做了一次能力盘点。结论是
OpenCLI 的 15 个 action 是 BSK 42 个 tool 的**子集**，协议层不需要合并；
`identity.ts` 的 targetId 映射、`discoverOwnedSessionTabs` 的 opener 链递归、
windowRole/tab group 四层发现都**不该移植**——前者因为我们的 CLI 每条命令都是
独立进程、零状态，后者因为 `agentWindowId` 比那套补偿 MV3 状态丢失的机制更简单。

真正缺的只有两个**会造成实际卡住**的能力。

### 1. `tool.evaluate` 指定 frame

**问题**：BSK 操作跨域 iframe 走不通。`tool.frames` 能拿到 `frame_id`，但
`Runtime.evaluate` 刻意不在 `tool.cdp` 白名单里（防止绕过 `tool.evaluate` 的沙箱），
所以 agent 拿到 frameId 后没有合法路径可用。

**做法**：没有移植 OpenCLI 的 `evaluateInFrame()`（它靠 `Target.getTargets` 轮询
+ `Runtime.executionContextCreated` 事件缓存 frameId→contextId）。BSK 的
`ChromiumCdp` 已经有更完善的基础设施：

- `frameDiscovery` 里已有 `frameIds: Map<sessionId, frameId>` 反向映射
- `CdpFrameGraph.frames[].target` 已经带 OOPIF 的 `sessionId`
- `CdpRunner.sendToTarget` 已能按 target 派发

所以只需 `resolveFrameTarget()`：调 `getFrameGraph()` 找 frame → 取其 target →
有 `sessionId` 就走 `sendToTarget`。**不需要新的发现机制。**

**语义决策**：
- frame 不在图里 → `not_found`，**不**静默回退主文档（OpenCLI 也没有回退）
- 沙箱边界仍是 tab 级：`enforceAgentWindow` 在 frame 解析**之前**跑，
  frame 不可能用来够到 Agent Window 外的 tab
- 空 `frame_id` → `invalid_params`
- 结果回显 `frame_id`，让 agent 能核对自己请求的帧

### 2. `tool.screenshot` 尺寸控制

**问题**：`ScreenshotParams` 只有 `session_id`/`tab_id`/`ref`。想截移动端宽度
做不到；`window_resize` 改真实窗口会打扰用户。

**做法**：新增 `tools/sized-capture.ts`，移植 OpenCLI 的
`Emulation.setDeviceMetricsOverride` → 截图 → 还原 模式。

**关键设计**：`tool.emulate` 持有**每 tab 的持久 profile**（`sessionEmulationStates`）。
如果截图拍完直接 `clearDeviceMetricsOverride`，就会毁掉 agent 显式设置的设备 profile。
所以给 emulate 加了只读的 `liveEmulationOverrides()`，截图据此**还原**而非清除；
没有 profile 时才清除。

**其它约束**：
- 指定尺寸时**必须走 CDP**：`chrome.tabs.captureVisibleTab` 只能拍真实窗口，
  无法响应 Emulation override
- 尺寸不能与 `ref` 同时给（元素截图本身带裁剪）
- 尺寸 1..=30000 的整数，宽高必须成对
- 还原是 best-effort：截图已出图就不能因为清理撞上导航而报失败

### 落点

| 文件 | 变更 |
|---|---|
| `apps/extension/src/tools/evaluate.ts` | `resolveFrameTarget()` + `sendEvaluate()`，`frame_id` 解析与派发 |
| `apps/extension/src/tools/sized-capture.ts` | 新增：`validateCaptureSize()` + `withTemporaryViewport()` |
| `apps/extension/src/tools/observation.ts` | screenshot 接尺寸校验与临时 override |
| `apps/extension/src/tools/emulate.ts` | 新增只读 `liveEmulationOverrides()` |
| `apps/extension/src/transport/types.ts` | `EvaluateParams.frame_id`、`ScreenshotParams.width/height`、`EvaluateResult.frame_id` |
| `adapter-host/src/bsk/commands/{evaluate,screenshot}.ts` | 透传新字段 |
| `adapter-host/src/bsk-cli.ts` | `evaluate --frame-id`、`screenshot --width/--height` |
| `BrowserTool.java` | 提示词补 frames / --frame-id / --width --height，命令清单补 `frames` |
| `BrowserSkill/docs/architecture.md` | 新增 "Target tab and frame scope" 一节 |

### 验证

- 扩展：`npx vitest run` → **2471 通过 / 122 跳过 / 0 失败**；`npx tsc --noEmit` 通过
- adapter-host：`npx tsc --noEmit` 通过；`npx tsx src/bsk-cli.ts --help` /
  `evaluate --help` / `screenshot --help` 确认新选项已暴露
- 新增测试：`__tests__/sized-capture.test.ts`（10 项）、`evaluate.test.ts` 的
  frame targeting 组（6 项）。其中 `puts back the profile tool.emulate had applied`
  是本次最关键的回归用例——它锁住"截图不污染 emulate 状态机"这个设计决策
