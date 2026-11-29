# 原生 OpenCLI CLI 工具 + 本机 CLI 工具

给实现 agent 的完整开发计划。本文**取代** `2026-09-22-opencli-cloud-adapter-host.md` 中以下条目：HTTP adapter-host、`browser` / `browser_site` 结构化工具、命令白名单、模型不可 `eval`/`bind`/`cookies`、站点只读、Cookie 不出云端、adapter-host 作为 19826 长驻服务。

**仍然有效：** Java `BrowserRelayHub` 传话、visitorId 多租户路由、网页 6 位码配对、扩展只连 `wss://<host>/api/agent/browser/relay`、用户电脑不装 OpenCLI daemon、ledger 仍是执行事实主路径、`bash` 仍走 reactor-tool 沙箱。

**源码许可：** OpenCLI Apache-2.0。`adapter-host/` 现为 OpenCLI 1.8.8 本体；relay 以最小 overlay 存在，保留原版权头。

---

## 0. 已敲定决策

| 决策 | 结论 |
|---|---|
| 执行协议 | 统一 spawn 契约 `{tool, args[], cwd, env, stdin, timeout_ms, capture}`。不统一各 CLI 参数语义。`args` 必须是数组，禁止整段 shell |
| LLM 工具 | **两个**：`opencli`（操作用户浏览器）+ `host_cli`（宿主机已装 CLI）。不是同一个工具 |
| OpenCLI 来源 | `adapter-host/` = 官方 OpenCLI 1.8.8 源码，**不再**维护 HTTP `/v1/command` 包装层 |
| 调用方式 | Java `ProcessBuilder` spawn `opencli`（或 `node dist/src/main.js`）。不经沙箱 |
| 云端桥 | OpenCLI 不连 `localhost:19825`。`OPENCLI_RELAY_URL` 把 daemon HTTP 转到 Java `/internal/browser/rpc` |
| 能力面 | **发现 + 执行全开**。模型 argv 原样进 opencli（仅注入租户路由）。`eval` / `exec` / `bind` / `cookies` / `upload` / `download` / 站点 write 全部允许 |
| 威胁模型 | 插件在线 = 用户授权 Agent 当自己。页面 prompt injection 视为用户风险，运行时不挡 |
| Hub | 对齐扩展全部 action，含 `cookies` / `bind` / `set-file-input` / `wait-download` / `network-*` |
| 装配门控 | 插件离线或无 `visitorId` → **不装配** `opencli`。dataAgent 不装配。这条不是命令白名单 |
| 租户隔离 | Java **必须**注入 `visitor:<visitorId>` session + 每访客 `OPENCLI_CACHE_DIR`。模型不能自选 session 去碰别人的 tab |
| 命令发现 | 模型自己跑 `opencli list -f json`、`opencli <site> --help -f json`。描述里写用法，不把 1366 条命令塞进 schema |
| 语义改写 | **不做** `snapshot`→`state` 之类别名。模型使用 OpenCLI 原生子命令 |
| URL | 不限制 scheme。`file://` / `chrome://` / `javascript:` 原样交给 OpenCLI |
| 文件桥 | P0 **不做** workspace→扩展的 `set-file-input` 桥。命令开放，路径跨机器则让 OpenCLI/扩展报错 |
| `--follow` | 仍受 `timeout_ms` 约束；到期杀进程。不做成无限流 |
| ledger | **按命令分**：`cookies` / `eval` / `exec` 给模型全文，ledger 只留元数据+摘要；普通站点/原语全文入库 |
| host_cli | 配置 allowlist + 装配时 `which`。未装的二进制不出现在描述里。与 opencli 无关 |
| 部署 | **删除** compose 服务 `adapter-host:19826`。opencli 编进 Java 后端镜像，同机 spawn |
| 扩展 | 继续用仓库内 `browser-extension/`（连 Java WSS）。官方扩展连 19825，不能用 |
| 用户本机 | 不装 OpenCLI daemon / Node sidecar |

---

## 1. 现状（替换源码后已断）

```
Java BrowserTool / BrowserSiteTool
    → AdapterHostClient POST http://127.0.0.1:19826/v1/command
    → 期望 adapter-host/src/host/server.ts

adapter-host/ 已是 OpenCLI 1.8.8，没有 src/host/
Dockerfile CMD 仍是 npx tsx src/host/server.ts
compose 仍起 adapter-host:19826
```

Hub、配对、扩展、`/internal/browser/rpc` 还在，只是没有客户端再打它们。

---

## 2. 目标架构

```
LLM
 ├─ opencli { args: ["bilibili","search","redis教程"] }     插件在线才有
 └─ host_cli { tool:"ffmpeg", args:[...] }                 allowlist 非空且 which 命中才有
        │
        ▼
 CliExecutionPort.exec(CliInvocation)     domain 端口
        │
        ▼
 HostProcessCliAdapter                    infra：ProcessBuilder，不经 shell
        │
        ├─ tool=opencli ─────────────────────────────────┐
        │     env: RELAY_URL / VISITOR_ID / SECRET        │
        │          CACHE_DIR / SITE_SESSION               │
        │     argv: 插入 visitor session、补 -f json      │
        │                                                 ▼
        │                                          opencli 进程
        │                                                 │
        │                    POST /internal/browser/rpc   │
        │                    + visitorId + secret         │
        │                                                 ▼
        │                                          BrowserRelayHub
        │                                                 │
        │                                          WSS 用户扩展
        │                                                 │
        │                                          用户 Chrome
        │
        └─ tool∈allowlist ──► 宿主机二进制，cwd=workspace，无 relay env
```

`bash` 继续只打 reactor-tool `/v1/tool/bash`，与 `host_cli` 不是一条路。

---

## 3. 统一执行协议

请求（内部 + `host_cli` 对模型；`opencli` 对模型只暴露 `args` / `timeout_ms`）：

```json
{
  "tool": "opencli",
  "args": ["bilibili", "search", "redis教程"],
  "cwd": null,
  "env": {},
  "stdin": null,
  "timeout_ms": 60000,
  "capture": "both"
}
```

响应：

```json
{
  "ok": true,
  "tool": "opencli",
  "exit_code": 0,
  "stdout": "{...}",
  "stderr": "",
  "duration_ms": 1840,
  "timed_out": false,
  "truncated": false,
  "artifacts": []
}
```

规则：

- `args` 是 argv 数组。禁止 `cmd.exe /c`、禁止把 args 拼成一行再丢给 shell。
- `cwd` / `env` / `stdin` **不对 opencli 的模型 schema 暴露**。运行时注入。
- `host_cli` 对模型暴露 `tool` + `args` + 可选 `timeout_ms`。`cwd` 固定会话 workspace。
- Windows：解析 `opencli.cmd` / `node.exe`，禁止直接 spawn `.ps1`。
- env 是 merge 进子进程环境，不是替换整个环境块（必须保留 PATH）。
- 非零退出码、超时是业务结果（`ok` 由 exit_code==0 且未超时决定），不是工具通道异常。

---

## 4. 数据流（实现后）

### 4.1 站点搜索

用户已配对。模型：

```json
{ "args": ["bilibili", "search", "redis教程"] }
```

Java：

1. `isOnline(visitorId)` 已在装配期保证；执行期再确认一次，离线则失败回模型。
2. 白名单：**无**。不解析、不拒绝子命令。
3. spawn：

```
opencli bilibili search redis教程 -f json --keep-tab
cwd  = 会话 workspace
env +=
  OPENCLI_RELAY_URL=http://127.0.0.1:8100/internal/browser/rpc
  OPENCLI_RELAY_VISITOR_ID=vis_zhangsan
  OPENCLI_RELAY_SECRET=***
  OPENCLI_CACHE_DIR={runtime}/opencli/vis_zhangsan
  OPENCLI_SITE_SESSION=persistent
```

opencli 加载 `clis/bilibili/search.js`，需要浏览器时走 relay：

```
POST /internal/browser/rpc
{ "id":"cmd_…", "action":"navigate", "url":"https://search.bilibili.com/…", "visitorId":"vis_zhangsan", "session":"…" }
```

Hub 只转张三的 WSS。扩展 `navigate`。适配器再 `exec` 自带 JS（页内 fetch，cookie 仍在 Chrome）。stdout JSON 列表回模型，ledger 全文保存（非敏感命令）。

### 4.2 原语 click

模型：

```json
{ "args": ["browser", "click", "12"] }
```

Java 插入 session（唯一允许的 argv 改写）：

```
opencli browser visitor:vis_zhangsan click 12 -f json
```

`[12]` 来自页面 DOM 上一次 `state`/`snapshot` 打的 `data-opencli-ref`。新进程没有 `pages` Map，ref 活在用户页面上。

### 4.3 cookies（敏感）

模型：

```json
{ "args": ["browser", "cookies"] }
```

Hub 放行 `cookies`。扩展把 cookie 打回 opencli stdout。  
**本轮 observation 给模型全文。** ledger / 历史回放只记：`tool=opencli`、argv 摘要、`exit_code`、`redacted=cookies`、stdout 长度。不落 cookie 值。

`eval` / `browser exec` 同样处理。

### 4.4 同时李四

另一个进程：`OPENCLI_RELAY_VISITOR_ID=vis_lisi`、`CACHE_DIR=.../vis_lisi`。Hub 另一条 WSS。缓存目录不共用，避免 `site:bilibili` target id 串租户。

### 4.5 host_cli

```json
{ "tool": "ffmpeg", "args": ["-i", "a.mp4", "-vf", "scale=1280:-1", "b.mp4"] }
```

无 relay env。cwd=workspace。结束后扫描新文件进 `artifacts`，走现有 `FileArtifactPort` / printer `file` 事件。

---

## 5. OpenCLI overlay（P0，只改传输）

`adapter-host/` 保持上游可 rebase。补丁收口到极少文件。

### 5.1 新增 `src/reactor-relay.ts`

读取：

| env | 含义 |
|---|---|
| `OPENCLI_RELAY_URL` | 非空即 relay 模式。Java RPC 完整 URL |
| `OPENCLI_RELAY_VISITOR_ID` | 写入每条 `/command` body |
| `OPENCLI_RELAY_SECRET` | 请求头 `X-Adapter-Secret` |

### 5.2 改 `src/browser/daemon-transport.ts`

`requestDaemon(pathname)`：

| path | relay 行为 |
|---|---|
| `/status` `/ping` | 立即返回 `extensionConnected: true`、`daemonVersion: "relay"` |
| `/shutdown` | `{ok:true}`，不碰本机 |
| `/command` | POST `OPENCLI_RELAY_URL`，body 原样 + `visitorId`，header 带 secret 与 `X-OpenCLI: 1` |
| `lease-release` | 直接 `{ok:true}`（Hub 无租约，TTL 无意义） |
| 其它 | 404 JSON |

超时沿用 OpenCLI 自己的 `timeout` 参数。

### 5.3 改 `src/browser/daemon-lifecycle.ts`

`ensureBrowserBridgeReady`：relay 模式直接 `state: 'ready'`，**禁止** `spawnDaemonProcess()`。

### 5.4 不改

`clis/`、`execution.ts` 会话名解析、`daemon.ts`、commander。站点 persistent session 靠 `OPENCLI_SITE_SESSION` + 每访客 `CACHE_DIR` 隔离，不必改 `resolveAdapterBrowserSession`。

### 5.5 overlay 验收（不经 Java 工具）

Java 已启动、扩展已配对后：

```
$env:OPENCLI_RELAY_URL="http://127.0.0.1:8100/internal/browser/rpc"
$env:OPENCLI_RELAY_VISITOR_ID="<visitor>"
$env:OPENCLI_RELAY_SECRET="..."
$env:OPENCLI_CACHE_DIR="$env:TEMP\opencli-vis"
npx tsx src/main.ts browser work open https://example.com -f json
```

Hub 日志出现 `navigate`。本机不得出现 `:19825` 监听。

vitest：假 RPC server，断言不 spawn daemon、`/command` 带 visitorId、无 URL 时走原 19825 路径（避免破坏上游）。

---

## 6. Java 设计

### 6.1 新类型（domain）

```
org.wwz.ai.domain.agent.adapter.port.cli
  CliInvocation   tool, args, cwd, env, stdin, timeoutMs, capture
  CliResult       ok, exitCode, stdout, stderr, durationMs, timedOut, truncated, artifacts
  CliExecutionPort
      CliResult exec(CliInvocation invocation)
```

`CliArtifact`：`path, size, mime`（host_cli 用；opencli 截图仍走现有 viewport 上传）。

### 6.2 infra

`HostProcessCliAdapter implements CliExecutionPort`

- `ProcessBuilder`：`[resolvedBinary, ...args]`
- 解析顺序（Windows）：`tool.cmd` → PATH 中的 `tool.exe` / `tool` → 配置的绝对路径。拒绝 `.ps1`
- 超时：`waitFor` + destroyForcibly
- stdout/stderr 独立收集，超过 `maxOutputChars` 截断并标 `truncated`
- 不使用 `WorkspaceBashExecutor`（那条会走 shell）

opencli 的二进制配置：

```yaml
reactor:
  opencli:
    enabled: true
    command: opencli                    # 或 node
    prefix-args: []                     # 若 command=node，这里填 dist/src/main.js
    default-timeout-ms: 60000
    max-timeout-ms: 180000
    max-output-chars: 200000
    extra-args: ["-f", "json"]          # 已有 -f/--format 则不重复
  host-cli:
    enabled: true
    allow: [ffmpeg, lark-cli, git, jq, pandoc]
    default-timeout-ms: 120000
    max-timeout-ms: 300000
```

废止 `reactor.adapter-host.base-url`。`reactor.browser-relay.internal-rpc-secret` 仍给 Hub；同一值写入 `OPENCLI_RELAY_SECRET`。

`OPENCLI_RELAY_URL` 默认 `http://127.0.0.1:${server.port}/internal/browser/rpc`，compose 里 backend 容器内回环即可（opencli 与 Java 同容器）。

### 6.3 `OpenCliTool`

- 名称：`opencli`
- schema：`args`（string[]，required）、`timeout_ms`（optional）
- description 要点（短，指向发现）：
  - 调用本机 OpenCLI。先 `["list"]` 或 `["<site>","--help"]` 再执行
  - 浏览器原语：`["browser","<subcommand>",...]`，不要自己填 session
  - 站点：`["bilibili","search","关键词"]`
  - 插件未连接时工具不存在
- `execute`：
  1. 校验 `args` 非空、元素皆 string
  2. `visitorId` 缺失 → 失败
  3. 插件离线 → 失败（执行期兜底）
  4. 改写 argv：若 `args[0]=="browser"` 且 `args[1]` 不是 `visitor:*`，在 index 1 插入 `visitor:{visitorId}`
  5. 若无 `-f`/`--format`，追加 `-f json`
  6. 站点命令（`args[0] != "browser"` 且不是 opencli 根命令 `list/doctor/skills/...`）追加 `--keep-tab`（已有则不重复）
  7. `CliExecutionPort.exec`，binary=配置的 opencli，env=§5.1
  8. 把 `CliResult` 填进 `ToolResultPayload.llmData`（模型侧）
  9. 敏感命令：`structuredOutput` / 将写入 ledger 的文本改为摘要；`llmObservation` 仍用全文
  10. stdout 像 viewport tree / screenshot：复用 `BrowserViewportPublisher`（识别 JSON 里的 `tree`、`imageBase64`、或输出文件路径）

根命令不必插 session：`list`、`doctor`、`skills`、`help`、`validate`、`verify`、`auth`、`plugin`、`adapter`、`profile`、`daemon`、`completion`、`external`。这些在 relay 下 `doctor`/`daemon` 可能无意义，但仍原样执行，失败由 opencli 自己报。

### 6.4 敏感命令判定（仅影响 ledger，不影响执行）

argv 在插入 session **之后** 扫描：

- `browser … cookies`
- `browser … eval`
- `browser … exec`（若存在）
- 任意位置出现子命令 `cookies` 且 tool 为 opencli

命中则 ledger 摘要：`{"redacted":"cookies","exit_code":0,"stdout_chars":12345}`。模型 observation 不红。

### 6.5 装配

`AgentToolCollectionFactory.registerBrowserTools` 改为 `registerOpenCliTool`：

- 条件不变：`BrowserRelayPort.isOnline(visitorId)`、非 dataAgent、`reactor.opencli.enabled`
- 额外：配置的 opencli 二进制能解析到，否则不装配（避免模型看到一个必失败的工具）
- 只 `addTool(OpenCliTool)`，不再注册 `browser` / `browser_site`

`registerHostCliTool`：allowlist 经 `which` 过滤后非空才装配。description 动态列出命中的二进制。

### 6.6 删除

| 删除 | 去向 |
|---|---|
| `BrowserTool` `BrowserSiteTool` `AdapterHostToolSupport` | `OpenCliTool` |
| `AdapterHostPort` `AdapterHostResult` `AdapterHostClient` `AdapterHostProperties` | `CliExecutionPort` + `OpenCliProperties` |
| `ReactorRuntimeDependencies.adapterHostPort` | `cliExecutionPort` |
| compose `adapter-host` 服务、Dockerfile `adapter-host` stage 的 `CMD tsx src/host/server.ts` | 后端镜像内嵌 opencli |

保留：`BrowserRelayPort`、`BrowserRelayHub`、`InternalBrowserRpcController`、`BrowserViewportPublisher`、配对 API、扩展。

---

## 7. Hub 对齐扩展

`BrowserRelayHub.ALLOWED_ACTIONS` 改为与扩展 `protocol.ts` 的 `Action` 一致：

```
exec, navigate, tabs, cookies, screenshot, close-window,
set-file-input, insert-text, bind, network-capture-start,
network-capture-read, wait-download, cdp, frames
```

另接受 daemon 的 `lease-release`：Hub 直接 `{ok:true}`，不转扩展。

改 `BrowserRelayHubAllowlistTest`：

- `cookies` / `bind` **必须放行**（当前测试断言拒绝，要反过来）
- 仍拒绝完全未知的 action（如 `site`、`eval` 作为 **Hub action 名**）。注意：模型的 `browser eval` 在 OpenCLI 里是 `exec`+code，不是 Hub action `eval`

`InternalBrowserRpcController` 继续把 body 原样交给 Hub；timeout cap：screenshot 30s，其它 15s。全开后 `wait-download` / 大页 `exec` 可能不够——把 cap 调到与 OpenCLI 命令超时一致（默认 60s，screenshot 30s 可保留，`wait-download` 用 body `timeoutMs`）。

扩展：已实现这些 action，P0 不改扩展协议。`set-file-input` 的路径在用户 Chrome 本机解析，服务器路径会失败（Q7-B，接受）。

---

## 8. 部署

### 8.1 后端镜像

在 `backend` stage 加入 Node 22 + 构建好的 OpenCLI：

```
# 示意
COPY --from=opencli-build /app/dist /opt/opencli/dist
COPY --from=opencli-build /app/clis /opt/opencli/clis
COPY --from=opencli-build /app/cli-manifest.json /opt/opencli/
ENV REACTOR_OPENCLI_COMMAND=node
ENV REACTOR_OPENCLI_PREFIX_ARGS=/opt/opencli/dist/src/main.js
```

opencli-build：`WORKDIR adapter-host && npm ci && npm run build`。

Java 与 node 同容器，relay URL=`http://127.0.0.1:8100/internal/browser/rpc`。

### 8.2 compose

- **删除** `adapter-host` 服务及 `depends_on: adapter-host`
- 删除 `REACTOR_ADAPTER_HOST_BASE_URL`、`ADAPTER_HOST_PORT`、healthcheck 19826
- 保留 `ADAPTER_HOST_SECRET`（改名为 `REACTOR_BROWSER_RPC_SECRET` 更好，可第二期再改名，P0 继续用旧名减少文档抖动）

### 8.3 本地 dev

```
cd adapter-host
npm install
npm run build
```

`application-dev.yml`：

```yaml
reactor:
  opencli:
    command: node
    prefix-args:
      - D:/Java Code/ai-agent/Reactor-agent/adapter-host/dist/src/main.js
  browser-relay:
    internal-rpc-secret: "${ADAPTER_HOST_SECRET:}"
```

不再需要另开一个 Node HTTP 进程。

---

## 9. 分阶段任务

### P0 — OpenCLI relay overlay

**改：** `adapter-host/src/reactor-relay.ts`（新）、`daemon-transport.ts`、`daemon-lifecycle.ts`、对应 `*.test.ts`

**verify：**

- vitest：relay 开 / 关两条路径
- 手工：配对后 `npx tsx src/main.ts browser work open https://example.com -f json` 驱动用户 Chrome
- `netstat` 无 19825

### P1 — CliExecutionPort + 进程适配器

**新：** `CliInvocation` `CliResult` `CliExecutionPort` `HostProcessCliAdapter` `OpenCliProperties`

**改：** `ReactorRuntimeAutoConfiguration` 注入 port；测试用假进程或 `node -e`

**verify：** 单测 argv 不经 cmd.exe、超时 kill、stdout/stderr 分离、Windows `.cmd` 解析（可用测试替身）

### P2 — `opencli` 工具替换浏览器工具

**新：** `OpenCliTool`、敏感输出摘要

**改：** `AgentToolCollectionFactory`、`ReactorRuntimeDependencies`、`AgentToolCollectionFactoryTest`

**删：** `BrowserTool` `BrowserSiteTool` `AdapterHost*`

**改：** `BrowserViewportPublisher` 从 `CliResult.stdout` 识别 tree / screenshot

**verify：**

- 在线装配只有 `opencli`，无 `browser` / `browser_site`
- 离线、dataAgent 不装配
- argv `["browser","click","12"]` 实际进程参数含 `visitor:…`
- 模型 observation 含 cookies 全文；ledger 测试断言不含 cookie 值

### P3 — Hub 全 action

**改：** `BrowserRelayHub.ALLOWED_ACTIONS`、timeout cap、`BrowserRelayHubAllowlistTest`

**verify：** `cookies`/`bind` 放行；未知 action 仍拒；`lease-release` 空成功

### P4 — 部署

**改：** `Dockerfile`、`docker-compose.yml`、`application-*.yml`、根 `README.md` 启动说明

**verify：** compose 无 19826 服务；后端容器 `node /opt/opencli/dist/src/main.js list -f json` 能跑

### P5 — `host_cli`

**新：** `HostCliTool`、`HostCliProperties`、allowlist which

**verify：** allow 外的 `rm` 拒绝；ffmpeg 未装则描述不含；产物进 artifacts；与 `bash` 并存

P0 可先合，Java 在 P2 结束前对话里没有浏览器工具。P3 可与 P2 并行（Hub 不放开则 cookies/bind 会在 RPC 层失败，全开能力不完整）。建议 P2+P3 同一 PR。P5 可独立。

---

## 10. 测试矩阵

| 用例 | 层 |
|---|---|
| relay 模式不 spawn daemon | OpenCLI vitest |
| `/command` body 含 visitorId 和原 action | OpenCLI vitest |
| 无 RELAY_URL 时行为与上游一致 | OpenCLI vitest |
| 插件在线装配 `opencli` | `AgentToolCollectionFactoryTest` |
| 离线 / dataAgent 不装配 | 同上 |
| session 注入 | OpenCliTool 单测 |
| 不重复 `-f json` | 同上 |
| cookies 模型全文、ledger 红 | ledger / payload 单测 |
| Hub 放行 cookies/bind，拒未知 | `BrowserRelayHubAllowlistTest` |
| ProcessBuilder 超时 | HostProcessCliAdapter 单测 |
| host_cli allowlist | HostCliTool 单测 |

不改 ledger schema。敏感摘要走现有 tool-output 文本/JSON 字段，不新增表。

---

## 11. 风险与不处理

| 项 | 处理 |
|---|---|
| 每次 spawn 的 Node 冷启动 | P0 接受。若 click 延迟不可用，再开常驻（仍不是 HTTP `/v1/command`） |
| `console --follow` / `network --follow` | timeout 杀进程 |
| `set-file-input` 服务器路径 | 报错，不做文件桥 |
| 模型 `eval` 可在用户已登录页跑任意 JS | 产品已接受 |
| cookie 进模型上下文 | 产品已接受；只挡 ledger |
| OpenCLI 升级 rebase | overlay 仅 2～3 文件，冲突面小 |
| 官方扩展 | 不用 |
| 把 Hub 改成公网 OpenCLI daemon | 不做 |

---

## 12. 实现时文件清单（按层）

**OpenCLI overlay**

- `adapter-host/src/reactor-relay.ts`（新）
- `adapter-host/src/browser/daemon-transport.ts`
- `adapter-host/src/browser/daemon-lifecycle.ts`
- `adapter-host/src/browser/daemon-transport.test.ts`（或邻近测试）

**domain**

- `adapter/port/cli/CliExecutionPort.java` 等（新）
- `runtime/tool/cli/OpenCliTool.java`（新）
- `runtime/tool/cli/HostCliTool.java`（新，P5）
- `runtime/tool/factory/AgentToolCollectionFactory.java`
- `runtime/ReactorRuntimeDependencies.java`
- 删除 `runtime/tool/browser/BrowserTool.java` `BrowserSiteTool.java` `AdapterHostToolSupport.java`
- 保留并改调用方 `runtime/tool/browser/BrowserViewportPublisher.java`
- 删除 `adapter/port/AdapterHostPort.java` `AdapterHostResult.java`

**infrastructure / types / app**

- `infrastructure/.../HostProcessCliAdapter.java`（新）
- 删除 `AdapterHostClient.java`
- `types/.../OpenCliProperties.java` `HostCliProperties.java`（新）
- 删除 `AdapterHostProperties.java`
- `ReactorRuntimeAutoConfiguration.java`
- `application-dev.yml` `application-prod.yml` `application-test.yml`

**trigger**

- `BrowserRelayHub.java`
- `InternalBrowserRpcController.java`（timeout cap）
- `BrowserRelayHubAllowlistTest.java`

**deploy / docs**

- `Dockerfile` `docker-compose.yml` 根 `README.md`
- 本文

**不改**

- `browser-extension/` 协议（P0）
- ledger 表结构
- `bash` / reactor-tool 沙箱
- 配对 UI / `BrowserPairingController`
