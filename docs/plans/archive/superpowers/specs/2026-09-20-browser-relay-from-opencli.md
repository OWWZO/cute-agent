# Reactor 浏览器遥控：基于 OpenCLI Extension 改造

> **部分被取代（2026-09-22）：** 站点适配器、向扩展下发可信 `exec`、废弃自研插件与 Java `browser_*` 原语工具，见 [`2026-09-22-opencli-cloud-adapter-host.md`](./2026-09-22-opencli-cloud-adapter-host.md)。本文仅保留配对 / Hub / visitorId 的历史细节。

给后续实现 agent 的完整设计。只做「云端 Agent 遥控用户已登录的 Chrome/Edge」，不要做成 MCP，不要搬 OpenCLI CLI/daemon。

**源码许可：** OpenCLI 为 Apache-2.0。fork 的文件保留原版权头，并在 `NOTICE` 或扩展 README 注明来源 `jackwener/OpenCLI`。

---

## 0. 给实现 agent 的硬约束

MUST：

- 扩展出站连云端 `wss://.../api/agent/browser/relay?token=`，禁止再连 `ws://localhost:19825`。
- 云端只发结构化命令，禁止把 JS 源码当 payload（禁止对 LLM 暴露 `exec`）。
- 页面操作逻辑写死在扩展包内（CDP 白名单或 `scripting.executeScript({ files })`）。
- 工具是本地 `BaseTool`，仅当 `BrowserRelayPort.isOnline(visitorId)` 时挂进本轮 `ToolCollection`。
- 连接按 **visitorId** 索引，不是 sessionId。RPC 可附带 `sessionId` 以便观察帧打回当前聊天。
- `domain` 禁止依赖 `SseEmitter` / `WebSocketSession` / OkHttp。WebSocket 只允许在 `trigger`。
- 不新增 ledger 表，不改 ledger 语义。截图走现有 `FileArtifactPort`。
- 不把 `browser_*` 注册进 `McpRegistry`。
- 本期不改 `reactor-tool/`、不碰 E2B Playwright（无登录态沙箱继续独立）。
- 现有 `messageType=browser` + `BrowserList.tsx` 是搜索卡死代码，**不要复用**。新类型用 `browser_viewport`。

MUST NOT：

- 不要把 OpenCLI 的 `cookies` / `handleCookies` 接到云上。
- 不要让用户再装 OpenCLI daemon / Node sidecar。
- 不要默认劫持用户当前前台 Tab；默认独占 Agent Tab，登录场景用 `bind`（donate）。
- 不要把上架商店当 MVP。unpacked 加载即可。

---

## 1. 目标与非目标

### 目标（MVP）

用户在 Reactor 网页点「连接浏览器」→ 扩展连上 → 本轮 ReAct 出现 `browser_*` → 模型能打开用户已登录站点、snapshot 阅读、click/type、截图回传到右侧工作区。

典型：读已登录 Twitter 时间线、在 OA/淘宝已登录页点按钮填表。

### 非目标

- 站点适配器（OpenCLI `twitter search` 那种 Cookie/GraphQL CLI）。
- 给 LLM 的 `eval` / 任意 JS。
- Chrome/Edge 商店上架（后续单独收权限）。
- 多实例 Redis 路由（单机 `Map<visitorId, socket>` 足够）。

---

## 2. 现状对照

### OpenCLI（要借的）

```
本机 CLI --HTTP POST /command--> daemon :19825 --WS /ext--> 扩展 SW
```

关键文件（上游 `https://github.com/jackwener/OpenCLI`）：

| 路径 | 用途 |
|------|------|
| `extension/src/protocol.ts` | Command/Result；`DAEMON_WS_URL = ws://localhost:19825/ext` |
| `extension/src/background.ts` | WS 客户端、reconnect、tab lease、owned vs bind、handlers |
| `extension/src/cdp.ts` | debugger attach；`Runtime.evaluate`；CDP send |
| `extension/src/identity.ts` | CDP targetId ↔ tabId |
| `extension/manifest.json` | MV3；`debugger/tabs/cookies/downloads/<all_urls>` |
| `src/browser/page.ts` | CLI 侧：高层操作最终变成 `exec` 或 CDP |

扩展协议 action：`exec | navigate | tabs | cookies | screenshot | bind | cdp | insert-text | frames | ...`

CDP 白名单已含：`Accessibility.getFullAXTree`、`Input.dispatchMouseEvent`、`Input.insertText`、`Page.captureScreenshot`、`DOM.*`。

### Reactor（要接的）

| 事实 | 路径 |
|------|------|
| 工具是一次请求快照 | `AgentToolCollectionFactory.build` |
| 访客 cookie | `VisitorIdentityFilter` → `VisitorRequestContext` |
| `AgentRequest.visitorId` 已有 | `reactor/model/req/AgentRequest.java` |
| **`AgentContext` 目前没有 visitorId** | 必须从 request 灌进去 |
| SSE Hub 按 sessionId | `AgentSessionStreamHub`，不要复用当控制面 |
| Printer 已有 `browser` 分支 | `AgentSessionPrinter` 188 行；前端当搜索卡，改用新类型 |
| HITL | `AskUserQuestion` 已有，高风险提交复用它 |
| 无 WebSocket starter | `trigger/pom.xml` 需加 `spring-boot-starter-websocket` |
| 截图上传 | `FileArtifactPort` |

---

## 3. 目标架构

```
用户 Chrome/Edge                         云端 Reactor
┌──────────────────────────┐            ┌─────────────────────────────────────┐
│ reactor-browser-ext      │  outbound  │ trigger: BrowserRelayWebSocket      │
│  SW: WSS + 命令分发       │── WSS ───► │   handshake 验 pairing token         │
│  包内：snapshot/click/type│            │   Hub key = visitorId                │
│  popup: 配对 / 断开       │            │ case: BrowserRelayApplicationService │
│  1 个 Agent Tab 或 bind   │            │ domain: BrowserRelayPort             │
└──────────────────────────┘            │         browser_* BaseTool           │
                                        │ factory: isOnline 才 addTool         │
                                        │ SSE: browser_viewport 观察帧          │
                                        └─────────────────────────────────────┘
```

OpenCLI daemon 的职责（路由、lease、把命令转给扩展）由 **Java Relay** 承担。扩展仍是执行端。

---

## 4. 扩展改造（fork OpenCLI `extension/`）

建议落点：仓库根目录 `browser-extension/`（独立于 `ui/`，避免和 Vite 前端构建缠在一起）。

### 4.1 从上游复制

原样拷贝再改：

- `src/cdp.ts`、`src/identity.ts`
- `src/background.ts` 里的 tab lease / owned window / bind / navigate / tabs / screenshot / cdp / insert-text
- `src/protocol.ts` 的 `Command` / `Result` 类型（删掉 daemon 常量）

不要拷贝：OpenCLI CLI、`src/browser/*.ts`（那是本机编译 JS 的地方）。

### 4.2 必须改的点

**A. 运输层**

删：

```ts
export const DAEMON_HOST = 'localhost';
export const DAEMON_PORT = 19825;
export const DAEMON_WS_URL = `ws://${DAEMON_HOST}:${DAEMON_PORT}/ext`;
```

改 `connect()`：

1. 从 `chrome.storage.local` 读 `pairingToken`、`relayUrl`。
2. 没有 token 则不连，badge 灰。
3. `new WebSocket(`${relayUrl}?token=${pairingToken}`)`。
4. 连上先发 hello：`{ type: "hello", extensionVersion }`。
5. 复用现有 reconnect / keepalive。
6. popup：连接状态、6 位配对码输入、断开（清 token + close WS）。

配对第二种路径（推荐）：`manifest.externally_connectable.matches` 只允许 Reactor Web origin；页面 `chrome.runtime.sendMessage({ type: "pair", token, relayUrl })`。

**B. 命令面（云端允许的 action）**

扩展 SW 对来自 WSS 的帧只接受：

| action | 含义 |
|--------|------|
| `navigate` | 现有 `handleNavigate` |
| `tabs` | list / new / close / select；bind 用户 Tab 用现有 `handleBind` |
| `screenshot` | 现有，返回 base64 |
| `cdp` | **仅**现有 `CDP_ALLOWLIST` |
| `insert-text` | 现有 |
| `snapshot` | **新增**一等命令，内部走 `Accessibility.getFullAXTree`，格式化为带 `ref` 的文本 |
| `click` | **新增**一等命令，内部用 CDP `Input.dispatchMouseEvent`（可参考 `page.ts` 的 `clickWithQuads`，但逻辑放扩展内） |
| `type` | **新增**：focus ref + `insert-text` 或 `Input.insertText` |
| `scroll` | **新增**：包内脚本 `scrollIntoView` / `window.scrollBy` |
| `wait` | **新增**：等文本出现或 timeout |
| `ping` | 心跳 |

拒绝：`exec`、`cookies`、以及不在表内的 action。返回 `{ ok:false, errorCode: "action_forbidden" }`。

内部仍可用 CDP `Runtime.evaluate` 跑**扩展包里写死的**短函数（例如给节点打 `data-opencli-ref`）。禁止把 WSS 帧里的 `code` 字段送进 evaluate。

**C. manifest**

MVP unpacked：

```json
{
  "manifest_version": 3,
  "name": "Reactor Browser Bridge",
  "permissions": ["tabs", "activeTab", "storage", "alarms", "debugger", "scripting"],
  "host_permissions": ["<all_urls>"],
  "background": { "service_worker": "dist/background.js", "type": "module" },
  "action": { "default_popup": "popup.html" },
  "externally_connectable": {
    "matches": ["http://localhost:3000/*", "https://你的前端域名/*"]
  }
}
```

删除 `cookies`、`downloads`（MVP 不需要）。上架后再改 optional_host_permissions、评估去 debugger。

**D. Tab 策略（沿用 OpenCLI lease）**

- 默认 `owned`：扩展自己开/复用自动化窗口，打 overlay「Reactor 正在操作」。
- `bind`：把用户当前可调试 http(s) Tab 捐给 Agent（登录态场景）。
- 同一 visitor 同时只允许一个 in-flight 写操作；忙则 `{ errorCode: "browser_busy" }`。
- 拒绝 `chrome://`、`edge://`、扩展商店、常见银行/支付域（扩展本地硬拒绝）。

**E. snapshot 格式（给 LLM）**

```
[tab] X / 首页
url: https://x.com/home
heading "For you" ref=e1
article "推文正文..." ref=e14
button "Reply" ref=e15
button "Repost" ref=e16
```

click/type 只收 `ref`（`e14`），禁止 CSS/xpath。

### 4.3 扩展 ↔ Relay 帧

请求（Relay → 扩展）：

```json
{
  "id": "rpc-1",
  "action": "snapshot",
  "sessionId": "session-...",
  "requestId": "req-...",
  "page": "<optional targetId>"
}
```

响应（扩展 → Relay）：

```json
{
  "id": "rpc-1",
  "ok": true,
  "data": { "title": "...", "url": "...", "tree": "..." },
  "page": "<targetId>"
}
```

扩展主动事件：

```json
{ "type": "hello" }
{ "type": "pong" }
{ "type": "tab.changed", "url": "...", "title": "..." }
{ "type": "user.takeover" }
```

超时：Relay 侧 15s。截图不要把巨大 base64 再塞进 SSE；Relay/工具上传 `FileArtifactPort` 后只传 `artifactRef`。

---

## 5. 后端设计（DDD）

### 5.1 分层

```
trigger
  BrowserRelayWebSocketHandler     # Spring TextWebSocketHandler
  BrowserRelayHandshakeInterceptor # query token → visitorId
  BrowserPairingController         # POST /api/agent/browser/pairing
                                   # POST /api/agent/browser/disconnect
                                   # GET  /api/agent/browser/status

case
  BrowserRelayApplicationService   # 发码、验 token、在线状态、把 viewport 打进 Printer
  复用 AnonymousVisitor + cookie

domain
  adapter.port.BrowserRelayPort
      boolean isOnline(String visitorId)
      BrowserRpcResult call(String visitorId, String action, Map params, Duration timeout)
  runtime.tool.browser.*           # BaseTool
  不持有 WebSocket 对象

infrastructure
  InMemoryBrowserRelayRegistry     # Map<visitorId, TriggerCallback>
                                   # 或 trigger 里的 Hub 实现 Port（见下）

app
  ReactorRuntimeDependencies 增加 optional BrowserRelayPort
  trigger pom 增加 spring-boot-starter-websocket
```

Port 的实现可以放在 **trigger**（真正持有 WS）通过 app 装配注入 domain——和 SSE 一样：协议对象不出 trigger。做法：trigger 里 `BrowserRelayHub` 实现一个 **case 层接口** `BrowserRelayGateway`，app 把 gateway 适配成 `BrowserRelayPort` 给 `ReactorRuntimeDependencies`。不要让 domain 直接 import trigger。

更简单的落地（推荐 MVP）：

- `domain` 只定义 `BrowserRelayPort`
- `infrastructure` 提供 `BrowserRelayPortImpl`，内部委托一个 `BrowserRelaySocketBridge` 接口
- `trigger` 的 Hub `@Component` 实现 `BrowserRelaySocketBridge`

### 5.2 visitorId 灌入上下文

`AgentContext` **今天没有 visitorId**。必须：

1. `AgentContext` 增加 `String visitorId`
2. `PrepareAgentContextNode`（以及 PlanSolve 对应 Prepare 节点）`builder.visitorId(request.getVisitorId())`
3. 工具用 `agentContext.getVisitorId()` 调 Port

确认主链路提交时 `AgentRequest.visitorId` 已从 `VisitorRequestContext` 写入（已有字段，核对 `GptQueryAgentRequestFactory` / case query 装配）。若空，工具返回 failure「缺少访客身份」。

### 5.3 工具

包：`org.wwz.ai.domain.agent.runtime.tool.browser`

| 工具名 | 扩展 action | 入参 |
|--------|-------------|------|
| `browser_tabs` | `tabs` / `bind` | `{ op: list\|new\|close\|select\|bind, url?, index? }` |
| `browser_navigate` | `navigate` | `{ url }` |
| `browser_snapshot` | `snapshot` | `{ }` 或 `{ ref }` 子树 |
| `browser_click` | `click` | `{ ref }` |
| `browser_type` | `type` | `{ ref, text, submit?: boolean }` |
| `browser_scroll` | `scroll` | `{ ref?, direction?: "down"\|"up", amount? }` |
| `browser_screenshot` | `screenshot` | `{ fullPage?: boolean }` |
| `browser_wait` | `wait` | `{ text?, ms? }` |

实现模式对齐 `CodeExecutionTool`：

- `execute` 里 `BrowserRelayPort.call(visitorId, action, params, 15s)`
- 成功：`ToolResultPayload.okData(name, fields)`，fields 含 `url/title/tree` 等
- 离线/超时：`ToolResultPayload.failure(...)`，**不要**把异常打成 Agent 崩溃
- 成功的 mutate（click/navigate/type）后扩展或工具自动再 snapshot，减少一轮

`browser_screenshot`：扩展回 base64 → 工具侧写临时文件或直接 `FileArtifactPort.upload` → observation 只留 `artifactRef` + 短描述。同时 `printer.send(toolCallId, "browser_viewport", payload, true)`。

`AgentSessionPrinter` 的 switch 增加 `browser_viewport`（与 `file`/`html` 同类嵌套 resultMap）。**不要**往现有 `browser` 里塞视口数据。

### 5.4 工厂挂载

在 `AgentToolCollectionFactory.build` 的普通 Agent 分支（非 dataAgent），workspace 工具附近：

```
if (runtimeDependencies.getOptionalBrowserRelayPort() != null
        && StringUtils.isNotBlank(request.getVisitorId())
        && runtimeDependencies.getOptionalBrowserRelayPort().isOnline(request.getVisitorId())) {
    registerBrowserTools(toolCollection, agentContext);
}
```

`dataAgent` 不挂。配置白名单可后续加 `browser` 到 `multiAgentToolListMap.default`，MVP 用在线检测即可。

### 5.5 配对 HTTP

`POST /api/agent/browser/pairing`（走 `VisitorIdentityFilter`）

- 生成 32 字节 token + 6 位码，TTL 5 分钟，绑定 `visitorId`
- 内存 `ConcurrentHashMap` 即可，不建表
- 返回 `{ token, code, relayUrl, expiresAt }`

`GET /api/agent/browser/status` → `{ connected, tabUrl?, tabTitle? }`

`POST /api/agent/browser/disconnect` → Hub 踢掉该 visitor 的 socket，扩展侧清 token

WSS handshake：query `token` → 查表 → 绑定 visitorId → 同一 visitor 新连接踢旧连接。

Filter 的 `shouldNotFilter` 要放行 `/api/agent/browser/**`，否则配对接口没有 visitor。

### 5.6 高风险 HITL

密码框、submit、支付域：扩展拒绝或工具改抛 `UserInputRequiredException`（复用 `AskUserQuestion`）。MVP 可先做扩展侧硬拒绝支付/银行域；submit 确认放到第二期。

---

## 6. 前端（最小）

- 顶栏/输入区芯片：未连接 / 已连接 / 断开。连 `GET /api/agent/browser/status`（cookie）。
- 「连接」：`POST pairing`，`chrome.runtime.sendMessage` 把 token 给扩展；失败则展示 6 位码。
- `combineData` / `useMsgTypes` / `panelResolver` 增加 `browser_viewport`：右侧工作区显示截图 + URL + 最近 tree 摘要。
- 不要改 `BrowserList.tsx`。
- `ask_user_question` 继续走底部 Dock。

扩展探测：`window.chrome?.runtime` 对 unpacked 扩展需页面知道 extension id。MVP 可用用户在 popup 贴码，避免 web 与扩展 id 耦合；`externally_connectable` 作为第二期。

---

## 7. 读页面（含 Twitter）

- 读可见内容：`navigate` 到已登录 Twitter → `snapshot`。更多内容：`scroll` 再 snapshot。
- 不要导出 Cookie 在云端调 Twitter API。
- 网络拦截（OpenCLI `network-capture-*`）作为 **第二期**，不是 MVP。
- 公开、无需登录的页继续 `web_fetch` / E2B，不要走用户浏览器。

---

## 8. 实现顺序（给 agent 拆任务）

每步都有验收。未完成不要进入下一步。

### P0 — 管道

1. 新建 `browser-extension/`，fork 上述 OpenCLI 文件，改 WSS URL + token。
2. `trigger` 加 websocket starter + `BrowserRelayHub`：echo/ping 即可。
3. unpacked 加载扩展，popup 填 `ws://localhost:8090/...`（或后端端口）+ 临时 token，hello 通。

验收：扩展 badge 绿；服务端日志看到 visitor 在线。

### P1 — 配对

4. `POST /api/agent/browser/pairing` + Filter 放行。
5. 网页芯片 + popup 输码。
6. `AgentContext.visitorId` 打通。

验收：同一浏览器刷新后仍能凭 storage 里的 token 重连。

### P2 — 读

7. 扩展 `snapshot` + 后端 `browser_navigate` / `browser_snapshot`。
8. 工厂按 `isOnline` 挂工具。
9. 对话：「打开 https://example.com 告诉我标题」能跑通。

验收：模型 observation 里有 a11y 树；扩展离线时工具不出现。

### P3 — 写 + 视口

10. `click` / `type` / `screenshot`。
11. `browser_viewport` SSE + 右侧面板。
12. 敏感域拒绝 + popup 断开。

验收：已登录测试页能点一个按钮；断开后本轮若已装配工具则 call 返回 failure，下一轮工具消失。

### P4（可选）

bind 当前 Tab、AskUserQuestion 确认提交、network capture、去 debugger、上架 Hidden。

---

## 9. 测试

- 扩展：保留/改编 OpenCLI 的 `background.test.ts` 命令白名单（forbidden exec/cookies）。
- Java：`BrowserRelayPort` 假实现；工厂在 offline 时不注册工具；online 时名称含 `browser_`。
- 手工：unpacked + 本地后端 + example.com snapshot。

不要为「扩展连云」写 E2B 测试。

---

## 10. 配置

`application-dev.yml` 示例：

```yaml
reactor:
  browser-relay:
    enabled: true
    path: /api/agent/browser/relay
    pairing-ttl-seconds: 300
    rpc-timeout-seconds: 15
```

生产 Nginx 需 `Upgrade` / `Connection` 头。不改 MySQL schema。若新增 yml 项，按仓库 `reactor-deployment-config-sync` skill 同步部署文档。

---

## 11. 明确不要做的捷径

- 把 `@playwright/mcp` 或 OpenCLI 配进 `McpRegistry`。
- 只改 OpenCLI 扩展的 URL 却保留 `exec` 给 Java 拼 JS。
- 复用 `AgentSessionStreamHub` 当 RPC。
- 把 snapshot 算法写在 Java 里再 `exec` 到页面。

---

## 12. 建议的实现入口文件

新建（名称可微调，职责不要散）：

- `browser-extension/src/background.ts`（从 OpenCLI fork）
- `browser-extension/src/actions/snapshot.ts` 等包内动作
- `Reactor-agent-domain/.../adapter/port/BrowserRelayPort.java`
- `Reactor-agent-domain/.../runtime/tool/browser/BrowserNavigateTool.java` 等
- `Reactor-agent-trigger/.../browser/BrowserRelayWebSocketHandler.java`
- `Reactor-agent-trigger/.../browser/BrowserPairingController.java`
- `Reactor-agent-case/.../browser/BrowserRelayApplicationService.java`
- `ui/src` 芯片 + `browser_viewport` 面板（P3）

改现有：

- `AgentContext.java`、`PrepareAgentContextNode.java`（及 PlanSolve Prepare）
- `AgentToolCollectionFactory.java`
- `ReactorRuntimeDependencies.java` + `ReactorRuntimeAutoConfiguration.java`
- `VisitorIdentityFilter.java`
- `AgentSessionPrinter.java`（加 `browser_viewport`）
- `trigger/pom.xml`
- 前端 `useMsgTypes.ts` / `panelResolver.ts` / `chat.ts`（P3）
