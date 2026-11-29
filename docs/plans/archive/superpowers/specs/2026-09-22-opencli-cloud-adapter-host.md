# 云端 OpenCLI：Java Hub 传话 + adapter-host 执行

> **部分被取代（2026-09-24）：** HTTP adapter-host、`browser`/`browser_site` 工具、命令白名单、模型不可 eval/bind/cookies、19826 长驻服务，见 [`2026-09-24-opencli-native-cli-tools.md`](./2026-09-24-opencli-native-cli-tools.md)。本文仅保留配对 / Hub / visitorId / 扩展 WSS 的历史细节。

给实现 agent 的完整设计。本文覆盖并修正 `2026-09-20-browser-relay-from-opencli.md` 中「站点适配器为非目标」「禁止向扩展下发 JS」两条。配对、visitorId、WSS、不暴露 LLM `exec`、不改 ledger 仍然有效。

**源码许可：** OpenCLI 为 Apache-2.0。拷入 `adapter-host/` 与 fork 的扩展文件保留原版权头，根目录 `NOTICE` 注明来源 `jackwener/OpenCLI`。

---

## 0. 已敲定决策

| 决策 | 结论 |
|---|---|
| 传话层 | 复用现有 Java `BrowserRelayHub`，**不** fork OpenCLI `daemon.ts` 上公网 |
| 脑子 | 云端 Node `adapter-host`：OpenCLI `execution.ts` + `clis/` + `cli-manifest.json` 拷进仓库 |
| 手 | 官方 OpenCLI 扩展。Reactor 自研插件废弃，不再维护 offscreen / `sites/clis` |
| Java 工具 | 废弃全部 `browser_click` 等原语工具类。只留两个 LLM 工具，同一个 adapter-host |
| 给模型的工具 | `browser_site`（站点）+ `browser`（原语） |
| P0 站点白名单 | `bilibili/search`、`bilibili/hot` |
| P0 原语白名单 | `open` `snapshot` `click` `type` `fill` `scroll` `wait` `screenshot` `tabs` `back` |
| 明确关闭 | `eval`、`upload`、`download`、HMAC 发布类；模型看不见 |
| `snapshot` | 对外名 `snapshot`，内部映射 OpenCLI `browser state`（`[N]` 索引） |
| 画面 | 仅 `snapshot` / `screenshot` 时经 `FileArtifactPort` 推 `browser_viewport` |
| Tab | 按 **visitorId** 共用一个 Agent 标签页（跨聊天）；默认新开，不抢前台 |
| bind | **用户**在扩展里点「把当前页交给 Agent」，模型不能 `bind` |
| 配对 | 网页 6 位码流程不动；扩展只加填码 + 连 `relayUrl?token=` |
| 工具 schema | 只列出白名单，不把 91 站写进描述 |
| URL | `browser open` 只允许 `http/https`；拒 `file://` `chrome://` `javascript:` |
| tabs 可见范围 | 仅 Agent 页 + 用户已 donate 的页 |
| 白名单存放 | 写死在 adapter-host，不做运营配置 |
| 超时 | 站点 60s；原语 15s；Hub 单次 `exec` ≤15s |
| 部署 | adapter-host 与 Java 同 compose，听内网（如 `127.0.0.1:19826`）；nginx 不暴露 Node |
| Cookie | P0 不出浏览器。页面内 `fetch` 带登录态。`getCookies` 回云端列为 P3 显式例外 |
| 用户本机 | **不**装 OpenCLI daemon / Node sidecar |
| 商店 | unpacked 即可，不上架 |

---

## 1. 目标与非目标

### 目标

用户在 Reactor 网页连接浏览器后，模型能：

1. 调站点适配器（P0：已登录 B 站搜索/热门）。
2. 调通用原语（打开 URL、读页面结构、点击输入、截图回工作区）。
3. 用户 donate 当前页后，在该页上点选（OA 等）。

### 非目标

- 把 OpenCLI daemon 改成公网多租户。
- 给模型 `exec` / `eval` / 任意 JS。
- 第一期 91 站、拦截类、下载、HMAC 发布。
- Chrome 商店上架。
- 多实例 Redis 路由（单机 `Map<visitorId, socket>`）。
- 复活 Reactor 扩展里的 offscreen 适配器。

---

## 2. 总链路

```
用户 Chrome（已登录）
        ▲
OpenCLI 官方扩展（配对 + WSS，动作原样）
        ▲ wss://<host>/api/agent/browser/relay?token=
Java BrowserRelayHub          已有：visitor 路由、配对、isOnline、单 in-flight
        ▲ 内网 POST /internal/browser/rpc  （secret，不对公网）
Node adapter-host             OpenCLI executeCommand + clis/ + RelayPage
        ▲ HTTP POST /v1/command
Java BrowserSiteTool / BrowserTool
        ▲
LLM 只能看到白名单工具
```

用户电脑不跑 daemon。adapter-host 不进 nginx。

---

## 3. 运行例子

### 3.1 站点：搜 B 站

张三网页点「连接浏览器」→ 扩展填 6 位码 → Hub 记下 `张三 → 这条 WSS`。本轮工具只有 `browser_site`、`browser`。

张三：「帮我搜 B 站 redis 教程」。

1. 模型：`browser_site({ site: "bilibili", command: "search", query: "redis 教程" })`
2. Java 确认在线，内网 POST adapter-host `/v1/command`（带 `visitorId`）
3. Node `executeCommand` ≡ `opencli bilibili search redis 教程`，`import(clis/bilibili/search.js)`
4. 适配器要浏览器时走 `RelayPage`：
   - `goto https://www.bilibili.com` → Java Hub → 只发给张三 → 扩展 `navigate`（Agent 标签页，带他的登录 cookie）
   - `evaluate`（WBI 签名 + 页内 `fetch`）→ Hub → 扩展 `exec`。Cookie 不出 Chrome
5. JSON 列表回 Node → Java → 模型 → 中文回复

李四同时搜：另一条 WSS，不串。

### 3.2 原语：打开 OA 再点提交

1. `browser({ command: "open", url: "https://oa.company.com" })`
2. `browser({ command: "snapshot" })` → 内部 `browser state`，得到 `[12] 提交`
3. 此时推一张视口到右侧工作区
4. `browser({ command: "click", ref: "12" })`

每一步仍是：Java → Node（OpenCLI `browser *`）→ Hub → 张三的扩展 `exec`/`navigate`。

若要操作**眼前已经打开的页**：张三在扩展点 donate，之后 snapshot/click 落在该页。模型没有 `bind`。

---

## 4. 分层职责

### 4.1 扩展（手）

Fork OpenCLI 扩展，逻辑尽量不动。只改：

- 填配对码，`POST /api/agent/browser/claim`
- 连接 pairing 返回的 `relayUrl?token=`，禁止 `ws://localhost:19825`
- hello 可带扩展版本；Hub 用 token 解析 visitorId（已有）

处理的 action（OpenCLI 协议）：`exec` `navigate` `tabs` `cookies` `screenshot` `bind` `network-capture-*` `cdp` `frames` `insert-text` `set-file-input` `wait-download` `close-window`

P0 实际会打到的：`navigate` `exec` `tabs` `screenshot`。`cookies` / capture / download 扩展可留着，Java/Node P0 不调用。

删除 Reactor 扩展的 `sites/clis`、offscreen、`action=site`。用户只装这一个 unpacked 扩展。

`exec` 的 JS 只来自 adapter-host 的适配器/原语实现，不是模型 payload。这是 CDP 页内执行，不是扩展远程代码。

### 4.2 Java Hub（传话）

继续 `Map<visitorId, WebSocketSession>`。

报文对齐 OpenCLI `Command` / `Result`：`id, action, code, url, page, session, deadlineAt, ...`

- `BrowserSiteTool` **禁止** `Hub.call("site")`（旧 offscreen 路径）。
- 整段站点命令不要占用那条 60s RPC。Node 连续打短 RPC；现有「每 visitor 一次 in-flight」正好串行。
- 新增仅内网：`POST /internal/browser/rpc`（共享 secret 或仅 loopback）。body 为 OpenCLI Command + `visitorId`。实现调 `BrowserRelayPort.call`。
- LLM 工具表不加 `browser_exec`。

保留：`POST /api/agent/browser/pairing|claim`、`GET /status`、`POST /disconnect`。WS 仍只在 `trigger`。

### 4.3 Node adapter-host（脑子）

目录：`adapter-host/`（拷 OpenCLI 源码，不是 submodule）。

对外（仅内网）：

```
POST /v1/command
{
  "visitorId": "...",
  "site": "bilibili" | "browser",
  "command": "search" | "open" | ...,
  "kwargs": { }
}
```

- 站点：`executeCommand` + 懒加载 `clis/`
- 原语：走 OpenCLI `cli.ts` 里 `browser *` 的同一套 Page 操作；`snapshot` → `state`
- `RelayPage` 实现 `IPage`：`goto/evaluate/getCookies/screenshot/tabs/...` 全部 HTTP 到 Java `/internal/browser/rpc`，**不**连 `:19825`
- 白名单之外返回明确错误 `unsupported_command`
- `browser open` 在 Node 侧再拒一遍非 http(s)
- 不把 cookie 值写入日志

不拷、不启动 OpenCLI `daemon.ts`。

### 4.4 Java 工具（模型面）

`AgentToolCollectionFactory`：仅当 `BrowserRelayPort.isOnline(visitorId)` 时注册：

**`browser_site`**

- 必填：`site`、`command`
- 可选：`query`、`url`、`limit`、`kwargs`
- 描述只提 P0：`bilibili/search`、`bilibili/hot`
- `rpcTimeout` 60s（等的是 adapter-host，不是单次 Hub）

**`browser`**

- 必填：`command`
- 按 command：`url` / `ref` / `text` / `direction` / `amount` / `fullPage`
- 描述只提 P0 原语
- `rpcTimeout` 15s（screenshot 可 30s）
- `screenshot`：adapter-host 返回 base64 → Java `FileArtifactPort` → `browser_viewport`；工具结果只给 artifact 引用，不把 base64 喂给模型
- `snapshot`：文本结构给模型，同时可推一帧视口

删除：`BrowserNavigateTool`、`BrowserClickTool`、`BrowserSnapshotTool`、`BrowserSiteTool` 旧 `Hub.call("site")` 实现等全部旧工具类。pairing / Hub / `BrowserRelayPort` 留下。

### 4.5 会话与 Tab

- 连接索引：visitorId（不是 sessionId）
- 每个 visitor 一个 OpenCLI adapter session / 一个 owned Agent 标签页
- 同一 visitor 同一时刻一条浏览器命令（Hub in-flight）
- 观察帧如需打回当前聊天，RPC 可附带 `sessionId`（已有约定）

---

## 5. 协议与安全

### 5.1 信任边界

| 路径 | 谁可以发 | 能否带 JS |
|---|---|---|
| 模型 → Java 工具 | LLM | 否，只有 site/command/kwargs |
| Java → adapter-host `/v1/command` | 内网 Java | 否 |
| adapter-host → Java `/internal/browser/rpc` | 内网 Node | 是，`exec.code` 来自可信适配器 |
| Hub → 扩展 | 已配对 visitor | 透传 Command |

### 5.2 必须守住

- 扩展只连云端 WSS，不连 localhost daemon
- 不对公网暴露 adapter-host 和 `/internal/browser/rpc`
- 不把 `browser_*` 注册进 `McpRegistry`
- 不新增 ledger 表
- 不改 `reactor-tool/`、不碰 E2B Playwright
- `messageType=browser` + `BrowserList.tsx` 仍不要复用；视口用 `browser_viewport`
- domain 不依赖 `SseEmitter` / `WebSocketSession`

### 5.3 Cookie

P0：搜索类用页内 `fetch`（`credentials: include`），cookie 留在 Chrome。  
P3 若做下载/HMAC，`getCookies` 回 Node 必须单独开白名单并审计，默认关。

---

## 6. 仓库落点

```
Reactor-agent/
  adapter-host/                 新：OpenCLI 运行时 + RelayPage + HTTP
    NOTICE
    src/                        execution / registry / pipeline / browser（RelayPage）
    clis/                       站点适配器
    cli-manifest.json
  browser-extension/            替换为 OpenCLI 扩展 fork（配对 + WSS）
  NOTICE                        增加 OpenCLI 归属
  Reactor-agent-domain          AdapterHostPort；两个新 Tool；删旧 browser 工具类
  Reactor-agent-infrastructure  AdapterHostClient（HTTP）
  Reactor-agent-trigger         Hub 对齐 OpenCLI Command；/internal/browser/rpc
  Reactor-agent-app             配置 reactor.adapter-host.base-url、internal secret
```

配置示例：

```yaml
reactor:
  adapter-host:
    base-url: http://127.0.0.1:19826
    command-timeout-seconds: 60
  browser-relay:
    internal-rpc-secret: ${ADAPTER_HOST_SECRET}
```

---

## 7. 实现分期

### P0 — 一条真命令 + 原语骨架

验收：

1. 已连接 + 已登录 B 站 → `browser_site(bilibili, search, query=...)` 返回列表。
2. `browser open` → `snapshot` → `click` 在 Agent 标签页可用。
3. `screenshot` 出现在右侧工作区。
4. 未连接时两个工具都不出现。
5. 模型 schema 里没有 eval、没有 91 站。

任务：

1. 建 `adapter-host/`，拷 OpenCLI 必要源码 + NOTICE
2. `RelayPage` + `POST /v1/command` + 白名单
3. `AdapterHostPort` + infra HTTP client
4. `POST /internal/browser/rpc`；Hub 允许 `exec/navigate/tabs/screenshot`
5. 扩展：OpenCLI fork + 配对；去掉 Reactor offscreen / site
6. 两个 Java 工具走 adapter-host；删除旧 browser 工具类
7. URL 拒绝、tabs 过滤、超时如上
8. 测试：Node 用假 Hub 跑 `bilibili/search` 的 evaluate 序列；Java 测未在线不注册工具

### P1 — 拦截类站点

- `network-capture-start/read`
- 打开 `xiaohongshu/search`、`twitter/search`、`zhihu/hot` 并写入 schema

### P2 — 扩白名单

- pipeline / 纯 evaluate 站点按 `cli-manifest.json` 逐个放行
- 原语如需 `hover/fill/select/keys` 再加，仍不开放 `eval`

### P3 — 下载 / HMAC

- 下载 → `FileArtifactPort`，不写用户磁盘
- `getCookies` 出浏览器单独评审
- `douyin/publish` 等最后

---

## 8. 与 2026-09-20 规格的关系

| 旧条 | 本文 |
|---|---|
| 站点适配器非目标 | **改为目标**，经云端 adapter-host |
| 禁止向扩展下发 JS | **改为**：禁止 LLM 下发；adapter-host `exec` 允许 |
| 页面逻辑写死在扩展包 | **改为**：站点逻辑在 Node `clis/`；扩展只做 CDP 手 |
| 不要用户本机 daemon | 仍成立 |
| 不要 fork cookies 到云 | P0 仍成立 |
| 默认不劫持前台 Tab | 仍成立；bind 改由用户 donate |
| visitorId、pairing、WSS、ledger、viewport 类型 | 仍成立 |

实现以本文为准。旧文只保留配对/Hub 细节作参考。
