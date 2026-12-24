# Tasks: 新增 bsk 浏览器后端（与 OpenCLI 并存）+ bsk CLI TS 重写

**Feature**: `021-browser-adapter-pipeline-bsk-backend`
**Plan**: `plan.md`
**Spec**: `spec.md`

> ## ⛔ 本轮硬性约束（最高优先级）
>
> **本轮为「并存模式」，禁止删除任何 OpenCLI 现有代码。**
>
> 以下文件/目录**必须保持存在且可用**，任何 Agent 不得删除、移动或重命名：
> ```
> adapter-host/src/browser/**           (34 个非测试文件 + 28 个测试)
> adapter-host/src/daemon.ts
> adapter-host/src/daemon-utils.ts
> adapter-host/src/browser.test.ts
> adapter-host/src/types.ts             (IPage 原定义保留，新增契约文件而非移动)
> browser-extension/                    (Reactor Browser fork)
> ```
> 本轮只做：**新增文件** + **新增切换开关**。
> 删除动作延后，条件见 `spec.md`「后续清理」章节。
>
> ## bsk 重写范围约束
>
> **只重写 Rust CLI 的"发请求的那一层"**：命令层 `crates/bsk-cli/src/cli/**` 中的业务命令 + `ipc_client.rs`。
>
> **禁止触碰**（本轮不重写、也不修改）：
> ```
> BrowserSkill/crates/bsk-cli/src/daemon/**        (14,312 行)
> BrowserSkill/crates/bsk-cli/src/skill_install/**  (3,291 行)
> BrowserSkill/apps/extension/**                   (30,414 行 TS)
> BrowserSkill/crates/bsk-protocol/**              (只读取类型定义)
> ```
>
> **形态要求**：bsk 命令层必须**同时**提供 CLI 与库两种形态，二者到达同一份实现。
>
> ## Phase 4（扩展打包）本轮不做
>
> 端到端验证走 **mock 扩展**（见 T6.1），不依赖真实 bsk 扩展安装。
>
> ## 其他执行约定
> - 每个 Phase 结束后必须跑该 Phase 的验收，未通过不得进入下一 Phase
> - Phase 0 任一验证失败，**立即停止并上报**，不要继续
> - 修改 `adapter-host/` 时注意：`dist/` 被 gitignore，源码在 `src/`；本项目当前 `src` 与 `dist` 存在漂移，重建前先确认
> - 不要修改 `reactor-tool/` 下的可执行文件与运行时产物
> - **禁止修改 `clis/` 下任何适配器的业务代码**（零改动复用是硬约束）

---

## Phase 0 — 前置验证

- [ ] **T0.1** 导出 bsk 协议 Schema
  - `cd BrowserSkill/crates/bsk-protocol`
  - `cargo run --bin dump-schema`
  - 验收：`crates/bsk-protocol/schema/*.json` 生成，含 `handshake` 与全部 `tool.*`
  - **产出**：记录文件清单到 `specs/021-.../research.md`

- [ ] **T0.2** 盘点 Rust CLI 命令与 TS 映射边界
  - 读 `BrowserSkill/crates/bsk-cli/src/cli/mod.rs` 的 `Command` 枚举
  - 按 plan.md 的分类表核对：业务命令 ~6,200 行要重写；本地运维 5,342 行不重写；录制 2,845 行后置
  - 验收：`research.md` 产出"Rust 命令 → TS 函数 → Method 枚举值"对照表，每条标注 params/result 类型出处

- [ ] **T0.3** 验证 pipeline 可执行纯数据流程
  - **不删除任何文件**
  - 写最小脚本调用 `executePipeline(null, [{map:...},{limit:2}], {data:[...]})`
  - 验收：结果正确（`[{i:0,x:1},{i:1,x:2}]`）
  - 附加验收：**既有 OpenCLI 命令仍可用**（`node dist/src/main.js doctor`）

- [ ] **T0.4** 检查 pipeline 的隐式依赖
  - 逐个检查 `src/pipeline/**` 的 import：`../../types.js`、`../../capabilityRouting.js`、`../browser/errors.js`
  - 验收：给出这三个模块的依赖结论
  - **本轮不修改这些文件**，只做记录

- [ ] **T0.5** 盘点 Java 侧现有 WS 基础设施
  - 读 `Reactor-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/` 全部文件
  - 重点：`BrowserRelayHub`（`register(userId, session)` / `onText` / `isOnline`）、`BrowserRelayHandshakeInterceptor`、`BrowserRelayFrameMapper`、`BrowserRelayWebSocketConfig`（`maxSessionIdleTimeout(0L)`）
  - 验收：`research.md` 记录"哪些能直接复用、哪些要新增 bsk 旁路"
  - **已知差异**：当前路由是 `userId → 单连接`，bsk 需要 `browserInstanceId → 连接`

**Phase 0 门禁**：T0.1~T0.5 全部通过才继续。

---

## Phase 1 — 新增 IPage 契约与后端目录（**不删除任何文件**）

- [ ] **T1.1** 新建契约文件 `src/page/ipage.ts`
  - 把 `src/types.ts:72` 起的 `IPage`（50 方法 / 26 可选）**复制**到新文件
  - **原 `src/types.ts` 保留不动**
  - 验收：新文件可独立 `import`，不依赖 `browser/*`

- [ ] **T1.2** 新建后端目录骨架
  ```
  adapter-host/src/page/ipage.ts
  adapter-host/src/page/opencli-page.ts   (Phase 5 实现)
  adapter-host/src/page/reactor-page.ts   (Phase 4 实现)
  adapter-host/src/page/index.ts          (工厂 + 切换)
  adapter-host/src/bsk/                   (Phase 2/3 实现)
  adapter-host/src/bsk/commands/          (Phase 3 实现)
  ```
  - 验收：目录已建，暂无实现时不报错

- [ ] **T1.3** 确认未误删（**保护性检查**）
  ```
  ls adapter-host/src/browser/    # 必须存在
  ls adapter-host/src/daemon.ts   # 必须存在
  ls browser-extension/           # 必须存在
  ```
  - 验收：三者均存在

- [ ] **T1.4** 类型检查无新增报错
  - `npx tsc --noEmit`
  - 验收：对比改造前的报错基线，**不得新增**（需记录基线）

- [ ] **T1.5** 重建产物并校验适配器数量
  - `npm run build`
  - 验收：`cli-manifest.json` 条目数 = **1,366**

- [ ] **T1.6** OpenCLI 原链路回归（**并存核心验收**）
  - `node dist/src/main.js doctor` —— daemon 应正常
  - 跑一次 `browser state` / `browser eval`
  - 验收：原链路行为与改造前一致

- [ ] **T1.7** 纯数据 pipeline 回归
  - 运行 T0.3 的最小脚本
  - 验收：结果与 T0.3 一致

---

## Phase 2 — 实现 BskClient

- [ ] **T2.1** 生成协议类型
  - 基于 T0.1 的 Schema，生成 `src/bsk/protocol.ts`
  - 若 Schema 不完整，从 `BrowserSkill/crates/bsk-protocol/src/tools/*.rs` 手工补齐
  - 验收：全部核心方法的 params/result 类型齐全

- [ ] **T2.2** 实现 Method 枚举
  - 从 `BrowserSkill/crates/bsk-protocol/src/method.rs` 搬运全部 `#[serde(rename)]` 值
  - **实测共 59 个**（plan.md 2.1 节有完整清单；47 是漏计 tool.record_* 与 transfer.* 的错误数字）
  - 验收：枚举值与 Rust 侧逐字一致（写一个直接读 `method.rs` 文本比对的测试）

- [ ] **T2.3** 实现帧编解码
  - 对齐 `BrowserSkill/crates/bsk-protocol/src/frame.rs` 的 `Frame` / `ResponseBody` / `EventKind`
  - 验收：单元测试覆盖 Request/Response/Event 三种帧

- [ ] **T2.4** 实现 `BskClient.connect()` / `call()` —— **WS 长连接**
  - **注意**：Rust 版 `ipc_client.rs:5` 是"每次调用新建连接"（UDS 本地才便宜）。TS 版**必须长连接**
  - WS 连接、`id` 关联、超时、断连处理
  - 验收：单元测试用 mock WS 覆盖成功/超时/断连三条路径；**断连时飞行中请求立即 reject**

- [ ] **T2.5** 实现 MethodEffect 分类
  - `Record<Method, MethodEffect>` + 类型层断言保证全覆盖
  - 验收：新增一个 Method 而不补分类时，`tsc` 必须报错

- [ ] **T2.6** 实现连接目标解析（**替代 `ensure_daemon`**）
  - 新建 `src/bsk/endpoint.ts`，从 `OPENCLI_RELAY_URL` / `OPENCLI_RELAY_BROWSER_ID` 读
  - **禁止**在 TS 侧 spawn 任何 daemon 进程
  - 验收：未设环境变量时抛明确错误

- [ ] **T2.7** 实现 `cancel(rpcId)`
  - 发 `cancel { rpc_id }` 帧
  - 验收：单元测试覆盖"对端已取消"与"对端无响应"两种情况

- [ ] **T2.8** 实现最小方法集
  - `system.handshake` / `session.start_tracked` / `session.stop` / `session.list`
  - 验收：能对 mock 服务端完成握手 + 建会话

---

## Phase 3 — bsk 命令层 TS 重写（**CLI + 库双形态**）

- [ ] **T3.1** 定义各命令的 Args 类型
  - 新建 `src/bsk/commands/types.ts`
  - 对齐 Rust 侧 `crates/bsk-cli/src/cli/**` 的 `#[derive(Args)]` 结构
  - 验收：类型与 plan.md T0.2 对照表一致

- [ ] **T3.2** 实现参数解析辅助函数
  - `splitTarget()`（对齐 `interaction.rs:76`）：`@e3` / `e3` 视为 ref，其余视为 CSS selector
  - `parseModifiers()`（对齐 `interaction.rs:55`）：`alt,ctrl,shift,meta`
  - `parseTimeoutMs()`（对齐 `navigate.rs`）
  - 验收：单元测试覆盖边界（`@e3` / `e3` / `e` / `#btn` / 空串）

- [ ] **T3.3** 实现 `interaction.ts`
  - `click` / `hover` / `focus` / `blur` / `fill` / `press` / `select`
  - 验收：每个函数有单元测试（mock BskClient）；**注意 `--capture`/`--image-x`/`--image-y` 的互斥校验要手写**（commander 不支持 `requires_all`/`conflicts_with`）

- [ ] **T3.4** 实现 `navigate.ts` / `observe.ts` / `evaluate.ts`
  - `navigate` / `navigate-back` / `navigate-forward` / `reload`
  - `snapshot` / `observe` / `get-html`
  - `evaluate`
  - 验收：单元测试

- [ ] **T3.5** 实现 `screenshot.ts` / `scroll.ts` / `waits.ts` / `files.ts` / `network.ts`
  - `screenshot` / `wheel` / `scroll-to` / `wait-for-navigation` / `wait-ms`
  - `upload` / `download` / `network` / `console`
  - 验收：单元测试

- [ ] **T3.6** 实现 `session.ts` / `tab.ts` / `browser.ts` / `human.ts`
  - `session` 生命周期 / `tab` 管理 / `browsers` / `window` / `emulate` / `request-help`
  - 验收：单元测试

- [ ] **T3.7** 实现 CLI 形态
  - 新建 `src/bsk-cli.ts`（独立入口）或 `src/bsk/cli.ts` + bin 注册
  - 用 `commander`（OpenCLI 已依赖）实现 `bsk <cmd>` 子命令
  - 支持 `--json`（`JSON.stringify(result, null, 2)`）与人类可读两种输出
  - **验收**：CLI 调用与库调用到达**同一实现**，返回同一结构
  - **验收**：库形态**不产生任何 stdout 输出**

- [ ] **T3.8** 实现取消语义（对齐 `business_rpc.rs`）
  - `CANCEL_RESPONSE_GRACE = 2000` / `CANCEL_FRAME_TIMEOUT = 2000`
  - CLI 侧监听 `SIGINT` → abort → 发 `cancel {rpc_id}`
  - 库形态接受 `AbortSignal` 参数
  - 验收：mock 延迟响应 → **2s 内**返回结构化取消错误（不挂起到 35s 超时）

- [ ] **T3.9** 补齐 CLI 入口与 package.json bin
  - 验收：`node dist/src/bsk-cli.js --help` 列出全部子命令

---

## Phase 4 — 实现 ReactorPage

- [ ] **T4.1** 骨架 + 8 个核心方法
  - `goto` → `tool.navigate`
  - `evaluate` → `tool.evaluate`（返回 `result.value`；`ok:false` 抛错）
  - `snapshot` → `tool.snapshot`
  - `click` → `tool.click`
  - `fillText` → `tool.fill`
  - `pressKey` → `tool.press`
  - `typeText` → `tool.fill`（或 `tool.press` 逐字）
  - `wait` → `tool.wait_ms` / `tool.wait_for_element`
  - **必须复用 Phase 3 的命令层函数**，不重新实现
  - 验收：每个方法有单元测试（mock BskClient）

- [ ] **T4.2** 其余 42 个方法
  - 能组合实现的用 `evaluate` 兜底（如 `fetchJson`、`getCookies`）
  - 不能实现的抛 `NotImplementedError`，**错误信息要写明替代方案**
  - **禁止**静默返回空数组 / `false`
  - 验收：`tsc` 通过，无静默 stub

- [ ] **T4.3** `evaluate` 返回值抹平
  - 确保直接返回 `result.value`，**不返回 bsk 信封**
  - 验收：拿一个使用 `unwrapEvaluateResult` 的适配器（如 `clis/weibo/*`）跑通，确认零改动

- [ ] **T4.4** 会话生命周期
  - `ReactorPage` 持有 `sessionId`，所有调用复用
  - 提供 `close()` → `session.stop`
  - 验收：两个 `ReactorPage` 实例的 sessionId 互不干扰

---

## Phase 5 — 实现 OpenCliPage（默认后端，包装现有实现）

> 建议在 Phase 4 之前完成，以便随时回退验证。

- [ ] **T5.1** 新建 `src/page/opencli-page.ts`
  - **不修改、不删除**现有 `src/browser/page.ts`
  - 写薄包装类 `OpenCliPage implements IPage`，转发到现有 `Page`
  - 验收：包装后 8 个核心方法可用，行为与直接调用 `Page` 一致

- [ ] **T5.2** 后端工厂与切换
  - 新建 `src/page/index.ts` 的 `createPage()`
  - 环境变量 `BROWSER_BACKEND=bsk|opencli`，**默认值 `opencli`**
  - 验收：切换后端无需改任何适配器

- [ ] **T5.3** 向后兼容验证（**关键**）
  - 未设 `BROWSER_BACKEND` 时执行原有命令
  - 验收：行为与改造前完全一致

- [ ] **T5.4** 双后端对照
  - 同一 pipeline 分别用两种后端执行
  - 验收：均返回结果，记录差异到 `research.md`

---

## Phase 6 — Java 侧 WS 网关（**扩展现有 BrowserRelayHub**）

> **不是新建**。Java 侧已有 `BrowserRelayHub` / `BrowserRelayHandshakeInterceptor` / `BrowserRelayWebSocketConfig` / `BrowserRelayFrameMapper` / `BrowserPairingController`，本 Phase 做扩展。

- [ ] **T6.1** 实现 mock bsk 扩展
  - 新建测试用的 mock WS 客户端：连上 Java 网关 → 发 `system.handshake` → 回应 `tool.*`
  - 验收：mock 扩展能完成握手并响应 `tool.navigate` / `tool.evaluate`
  - **这是本轮替代真实 bsk 扩展的验证手段**（Phase 4 延后）

- [ ] **T6.2** `trigger` 层：bsk 协议旁路
  - 识别 bsk 帧格式（`{id, method, params}`）并走 bsk 路由；现有 Reactor 帧走原路径
  - 验收：两种协议互不干扰，原有 `BrowserRelay*Test` 全部通过

- [ ] **T6.3** 实现 `system.handshake` 网关
  - 严格照 `BrowserSkill/crates/bsk-protocol/src/system.rs` 的 `evaluate_handshake_compat()`
  - 规则：无法解析/major 不同 → Reject；peer 低于本地 floor → Reject；本地低于 peer floor → Reject（peer 未给 floor 则跳过）；同 major 不同 minor → Skew（允许+告警）；否则 Ok
  - 验收：major 不同必须 Reject；minor 不同必须 Ok

- [ ] **T6.4** `case` 层：多浏览器实例路由
  - 扩 `SessionRouteService`：`browserInstanceId → WS 连接`
  - **现状是 `userId → 单连接`**，需支持一个用户多台云端浏览器
  - 验收：两个 browserInstanceId 并发时各自命中正确连接

- [ ] **T6.5** 串行转发队列
  - 每个 sessionId 一个串行队列（对齐 bsk `queue.rs`）
  - 验收：并发发 10 个 RPC 到同一 session，执行顺序与发送顺序一致

- [ ] **T6.6** 透明转发
  - **不解析协议体**（握手除外），只按路由键路由
  - 验收：新增一个 bsk 方法时 Java 无需改动

- [ ] **T6.7** 断连处理
  - 扩展断开时，向 TS 层返回结构化错误 `extension_disconnected`
  - 验收：杀掉连接后 RPC 立即失败，而非等超时

- [ ] **T6.8** 认证与授权
  - 校验子协议头里的 token（对齐 `apps/extension/src/transport/remote-endpoint.ts:84` 的 `REMOTE_AUTH_PROTOCOL_PREFIX`）
  - 未认证连接必须被拒
  - 验收：无 token 的连接被拒

---

## Phase 7 — 端到端跑通

- [ ] **T7.1** `bilibili.hot`
  - 执行 `navigate → evaluate(fetch) → map → limit`
  - 验收：返回 3 条真实数据，含 title/author/bvid

- [ ] **T7.2** `zhihu.hot`
  - 验收：返回热榜条目

- [ ] **T7.3** `xiaohongshu.feed`
  - 注意：它读 Pinia store（`FEEDS_READ_JS`），依赖 `evaluate` 返回对象
  - 验收：返回带 `xsecToken` 的条目

- [ ] **T7.4** `xiaohongshu.note`
  - 注意：需要带 `xsec_token` 的完整 URL
  - 验收：返回笔记正文与互动数

- [ ] **T7.5** 账本落库
  - 每次执行写 `ai_agent_tool_invocation`
  - 结构化结果写 `ai_agent_tool_output_*`
  - 验收：DB 中能查到记录

---

## Phase 8 — 文档

- [ ] **T8.1** `browser-extension/` 保持原样
  - **不得删除**
  - 验收：目录仍存在

- [ ] **T8.2** 更新 `adapter-host/README.md`
  - 说明**新增**了 bsk 后端与 bsk CLI（双形态）；OpenCLI 原链路保留且为**默认**
  - 说明 `BROWSER_BACKEND` 切换方式
  - 验收：README 表述与实现一致

- [ ] **T8.3** 更新根 `CLAUDE.md`
  - 补充双后端架构说明
  - 验收：架构描述准确

- [ ] **T8.4** 最终回归
  - 全部 Phase 的验收项重跑
  - `npx tsc --noEmit` 无新增报错
  - `cli-manifest.json` = 1,366
  - **OpenCLI 原命令仍可用**（`browser state` / `browser eval` / `doctor`）

- [ ] **T8.5** 明确记录延后项
  - **Phase 4（扩展打包）**：用户后续自行实现
  - **bsk Rust 侧**：`daemon/` / `skill_install/` / 扩展 / `bsk-protocol` 服务端均未重写
  - 验收：执行 Agent 不得擅自实现或删除，需用户另立变更

---

## 验收总表

| # | 验收项 | 对应任务 |
|---|---|---|
| 1 | **OpenCLI 原链路不回归**（最高优先） | T1.3, T1.6, T5.3, T8.4 |
| 2 | pipeline 纯数据执行正确 | T0.3, T1.7 |
| 3 | manifest = 1,366，clis 零改动 | T1.5 |
| 4 | BskClient 握手成功 | T2.8 |
| 5 | **BskClient 断连立即失败** | T2.4 |
| 6 | **bsk 命令层双形态一致** | T3.7 |
| 7 | **bsk 命令层取消语义（2s 内）** | T3.8 |
| 8 | **bsk 命令层不 spawn daemon** | T2.6 |
| 9 | ReactorPage 8 方法可用 | T4.1 |
| 10 | Java 网关握手兼容性判定 | T6.3 |
| 11 | Java 网关多实例路由 | T6.4 |
| 12 | Java 网关串行转发 | T6.5 |
| 13 | `bilibili.hot` 经 bsk 端到端 | T7.1 |
| 14 | 双后端可切换，默认 opencli | T5.2, T5.3 |
| 15 | 账本落库 | T7.5 |
| 16 | **未误删任何 OpenCLI 文件** | T1.3, T8.1, T8.5 |
| 17 | **未重写 bsk daemon / 扩展** | T8.5 |

---

## 阻塞上报格式

执行 Agent 遇到阻塞时，按此格式上报：

```
Phase: <Phase 编号>
Task: <任务编号>
阻塞点: <具体错误/现象>
已尝试: <排查动作>
影响: <是否阻塞后续 Phase>
建议: <需要用户决策的点>
```
