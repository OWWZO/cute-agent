---
title: 浏览器中继与 BSK 架构
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-14
verified_commit: 86e17304
scope: browser relay + bsk websocket + cli relay
source_zread:
supersedes:
superseded_by:
---

本文覆盖用户本机浏览器配对与 BSK relay 链路。按用户隔离的 Kernel 云端浏览器会话、live view 和凭证脱敏见 `docs/reference/agent-browser-session-contract.md`。
Cute-BrowserStack 子模块自身的 MCP、profile、审计、抽取和录制能力边界见 `docs/reference/browserstack-capability-boundary.md`。

# 浏览器中继与 BSK 架构

## 它解决什么问题

本文说明浏览器能力如何穿过服务端中继：前端 Web 浏览器、后端 Agent、BrowserSkill/bsk CLI 与浏览器扩展之间不是直连，而是通过 WebSocket 中继、会话队列和帧路由协作。

## 当前系统怎么做

项目里有两套相关机制：

- 通用 Browser Relay：`BrowserRelayHub`、`BrowserRelayWebSocketHandler`、`BrowserRelaySocketAdapter` 负责用户浏览器与 Agent 工具之间的命令/响应转发。
- BSK Relay：`BskFrameRelay`、`BskCliRelay`、`BskSessionQueue`、`BskHandshakeGateway` 负责 BrowserSkill/bsk 协议握手、扩展帧路由、CLI 连接转发和会话排队。

`BskHandshakeGateway` 目前声明协议版本 `1.8`，最低兼容 `1.0`；握手不是普通元数据，而是过版本兼容判断的第一道门。

## 模块边界

- `Cute-agent-infrastructure/.../browserrelay/`：端口与实现，连接注册、socket 适配、执行入口。
- `Cute-agent-trigger/.../http/browser/`：普通浏览器配对、WebSocket、内部 RPC。
- `Cute-agent-trigger/.../http/browser/bsk/`：BSK 协议栈、CLI relay、session queue、鉴权拦截器。
- `Cute-agent-case/.../agent/browser/`：应用层编排。

## 主调用链

### 普通 Browser Relay

1. 浏览器建立 WebSocket，握手阶段带用户身份。
2. `BrowserRelayHub.register` 注册连接。
3. Agent 工具通过 `BrowserRelayPortAdapter` / `BrowserRelaySocketAdapter` 执行命令。
4. `BrowserRelayFrameMapper` 把内部 `BrowserCommand` 与 JSON 帧互转。
5. 结果通过同一连接返回给 Agent。

### BSK Relay

1. 扩展或 CLI 连接 WebSocket。
2. `BskAuthSubProtocolInterceptor` / `BskCliAuthInterceptor` 校验 subprotocol、token 或 adapter secret。
3. 首帧必须是 `system.handshake`，由 `BskHandshakeGateway` / `BskHandshakeResponder` 判断兼容。
4. `BskFrameRouter` 区分 handshake、response、event 等帧类型。
5. `BskFrameRelay` 维护 pending RPC，按 id 路由响应，按 connection/session 管理在线状态。
6. `BskSessionQueue` 保证同一 session 的命令串行，避免并发帧互相踩踏。
7. `BskCliRelay` 把 CLI 侧命令转发给扩展，并把响应回传 CLI。

### Agent Window 与 Session

BSk 的可见执行单位分两层：

- **Window** 是 Chrome 浏览器窗口，是容器。
- **Session** 是窗口里的一个 Chrome 标签组（`tabGroupId`），是 Agent 的逻辑命名空间。

当前模型是 **Window 1:N Session**：默认窗口固定叫 `default`，不同 `--session` 名会在同一个默认窗口里创建不同标签组；只有显式 `window create --name <name>` 才会创建新的命名窗口。命名窗口里同样可以放多个 Session。

会话创建的入口只有 `tool.session_ensure`：

- CLI 在收到 `not_found` 后自动补建一次，再重试原命令。
- `tool.session_ensure` 对已存在的 Session 幂等，返回 `agent_window_id`、`window_name`、`tab_group_id` 和 `reused`。
- `session start` 子命令和 `tool.session_start` wire 方法都已删除，不保留兼容入口。

生命周期：

- `session stop` 只关闭该 Session 的标签组；窗口里还有其他 Session 时窗口保留，默认窗口的最后一个 Session 停止后窗口仍保留，命名窗口的最后一个 Session 停止后窗口关闭（`--keep` 可保留）。
- 默认窗口保留时会留下一个 `about:blank` 首页标签；下一个 Session 复用它，不再新建空白标签。
- `window close` 停止窗口内所有 Session 并关闭窗口。
- 用户手动关闭窗口时，`event-handler` 释放该窗口内所有 Session；即使窗口已经空了，也会注销窗口注册，下一条命令按需重建一个窗口，避免复用已关闭的 Chrome window id。
- 新标签默认后台创建，并加入所属 Session 的标签组；`tab_select` 才显式激活。

## 数据流 / 状态流

关键状态包括：

- connection registry：用户 / browser instance / connection id 的映射。
- pending RPC：rpc id 对应的 `CompletableFuture`。
- session queue：同一 session 的任务排队与独立任务放行。
- pending/queued frame：CLI 断开前后需要补发或清理的帧。
- user ownership：session 是否属于当前用户，避免跨用户控制浏览器。

## 关键不变量

- 首帧必须是 handshake；未握手不能执行 RPC。
- 协议版本不兼容时明确 reject 或 skew，不能静默接受。
- 同一 session 的命令必须串行。
- response 必须按 id 精确路由，不能串到另一张 pending future。
- `dialog.changed` 缺 `session_id` / `operation_id` 时只能静默忽略：不能抛空指针，也不能因此关闭扩展 WebSocket。
- CLI 断开不会让已排队任务永久悬挂。
- session 只能被所属用户控制。
- 一个 Session 只属于一个 Window，但一个 Window 可以承载多个 Session。
- Session 名全局唯一；已有 Session 带冲突的 `--window` 必须返回 `session_window_mismatch`，不能静默换窗。
- 窗口数量受 `maxAgentWindows` 限制，超过返回 `window_limit_reached`。
- 共享窗口里，`tab_list` / `tab_close` / `tab_select` 只能看到和操作本 Session 的标签，不能串到同窗口的其他 Session。
- 浏览器断线、CLI 断线、扩展断线要有不同 reason，便于排障。

## 已知偏差

- `BskCliRelay.java` 和 `BskFrameRelay.java` 都很大，修改时应先找对应测试，不要从整体重写。
- 普通 Browser Relay 与 BSK Relay 有边界重叠；当前文档按“协议栈分层”而非“删除旧路径”描述。
- WebSocket 配置集中在 `BskRelayWebSocketConfig` / `BrowserRelayWebSocketConfig`，加端点时要避免重复注册。

## 相关决策

- BSK 握手独立成 gateway，便于单独测试版本兼容。
- session queue 是并发正确性的核心，不允许用简单全局锁替代。
- CLI 与扩展之间通过 relay 解耦，避免 Agent 直接持有浏览器连接。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelayPortAdapter.java`
  - `Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayHub.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskFrameRelay.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelay.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGateway.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskSessionQueue.java`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/BrowserRelayBoundaryTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskFrameRelayTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelayTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGatewayTest.java`
- 修改检查清单：
  - 是否影响握手版本兼容？
  - 是否影响 pending RPC 的 id 路由？
  - 是否影响同 session 串行语义？
  - 是否区分 CLI、扩展、浏览器不同断线场景？
  - 是否保持用户 ownership 校验？
