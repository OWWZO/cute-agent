---
title: Agent Window 池 + Window 1:N Session 自动创建开发计划
type: plan
status: active
owner: wwz
created: 2026-12-13
last_reviewed: 2026-12-14
scope: BSk extension session-manager、Agent Window 池、Window 1:N Session、Chrome tab groups、window/session CLI 参数、自动 ensure、bsk-browser skill
supersedes:
superseded_by:
---

# Agent Window 池 + Window 1:N Session 自动创建开发计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 结论

最终模型定为 **Window 1:N Session**：

```text
Window
  ├─ Session A（标签组 A）
  ├─ Session B（标签组 B）
  └─ Session C（标签组 C）
```

- Window 是浏览器窗口，是容器。
- Session 是窗口里的一个 Chrome 标签组，是逻辑命名空间。
- 一个 Window 可以有多个 Session。
- 一个 Session 只属于一个 Window，但不再独占 Window。
- Tab 属于 Session；Session 的标签组就是它在窗口里的可见边界。

默认行为：

- 插件自动创建一个默认 Agent Window。
- Agent 只需要指定 `--session <name>`。
- Session 不存在时，扩展自动在默认 Window 里创建标签组和 home tab，然后重试原命令。
- `session start` 命令删除，不保留兼容别名；Session 创建完全隐式。

显式开窗：

- Agent 可以通过 `window create --name <name>` 创建一个新的 Agent Window。
- 新 Window 里同样可以创建很多 Session。
- 后续命令用 `--window <name>` 指定窗口，用 `--session <name>` 指定标签组。
- 多个 Agent 可以同时往同一个 Window 里创建各自的 Session。

`session start` 不再保留：

- CLI 的 `session start` 子命令删除，`tool.session_start` wire 方法也删除。
- 不提供 `session ensure` 之类的 agent 可见替代命令；Session 只由第一条 session 命令隐式 ensure。
- 窗口级显式配置（尺寸、incognito、browser profile、`--keep`）由 `window create` 承担。
- controller 身份等 Session 级配置如果需要，后续单独设计 `session configure`，不再复用 `session start`。
- recoverable start（`session start --request-id` / `session request`）在本轮一起移除；如果后续仍需要，按 `window create --request-id` 重新设计，不复用旧入口。

## 2. 目标与非目标

### 2.1 目标

1. 默认 Window 自动创建；模型只指定 Session 名。
2. 一个 Window 可以承载任意多个 Session，每个 Session 一个标签组。
3. Agent 可以显式创建命名 Window；新 Window 同样支持多个 Session。
4. 多个 Agent 可以共享同一个 Window，各自操作自己的 Session。
5. Session 不存在时自动 ensure，系统里没有 `session start` 命令。
6. `session stop` 只关闭当前 Session 的标签组；窗口是否关闭由窗口内是否还有 Session 决定。
7. 用户手动关闭 Window 时，窗口内所有 Session 一起释放；下一条命令按需重建。
8. 保留 `per-session` 旧行为作为回滚开关。

### 2.2 非目标

- 不改 Java `BrowserTool` 的 `--session` 参数语义。
- 不把用户自己的浏览器窗口和 Agent Window 合并。
- 不做“每个 Session 一个独立浏览器 profile”。
- 不做 Cookie / localStorage 级别的 Session 隔离；同 profile 的窗口共享登录态。
- 不在本轮重做前端 Session 管理 UI。
- 不保留 `session start` 兼容入口；本轮直接删除 CLI 子命令和 wire 方法。

## 3. 现状与根因

当前 BSk 是 **Session 1:1 独占 Agent Window**：

- `SessionManager.start()` 每次都调用 `agentWindow.create()`，最终走 `chrome.windows.create`：
  `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/manager.ts:292`
  `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/agent-window.ts:51`
- `windowIndex` 是 `Map<windowId, sessionId>`，一个窗口只能对应一个 Session：
  `manager.ts:143`
- `session.stop()` 直接移除整个窗口：
  `manager.ts:395`
- 扩展的 `tool.session_start` 处理器调用 `manager.start()`：
  `Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/session.ts:126`
- CLI 在收到 `not_found` 时会用同一个 Session 名补建一次，再重试原命令：
  `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:1164`

所以：

- 不同 Session 名 → 不同 Session → 不同窗口。
- `session start` 不带 `--session` 时，CLI 生成随机 id → 必然新窗口。
- 模型每个任务调用一次 `session start`，就会每个任务多一个窗口。

这不是命令语法问题，是扩展的 Session/Window 所有权模型问题。

## 4. 最终行为

### 4.1 默认 Window：自动创建，多个 Session 共享

假设当前没有任何 Agent Window，模型执行：

```text
navigate https://example.com --session xhs
```

调用链：

1. CLI 发送 `tool.navigate`，带 `session_id=xhs`。
2. 扩展发现 `xhs` 不存在，返回 `not_found`。
3. CLI 的 `runWithSessionRecovery` 调用内部 `tool.session_ensure`，参数仍是 `session_id=xhs`。
4. 扩展的 ensure 逻辑：
   - 没有默认 Window → 创建一个；
   - 默认 Window 已存在 → 复用；
   - 在窗口里创建标签组，标题为 `xhs`；
   - 在组里创建 `about:blank` home tab；
   - 注册 `SessionContext`，绑定到默认 Window。
5. CLI 重试 `tool.navigate`，命令落到 `xhs` 的 home tab。

结果：一个默认 Agent Window，里面一个 `xhs` 标签组。

### 4.2 同一个 Window 里新增 Session

```text
navigate https://example.org --session report
```

结果：

- 默认 Window 已存在，复用；
- 新建 `report` 标签组；
- `xhs` 组不受影响；
- 不开新窗口。

### 4.3 显式创建命名 Window

```text
window create --name research
```

结果：

- 创建一个新的 Agent Window，名字为 `research`；
- 返回 `window_id` / `window_name`；
- 不自动创建 Session。

然后：

```text
navigate https://arxiv.org --window research --session paper-a
navigate https://scholar.google.com --window research --session paper-b
```

结果：

- `paper-a`、`paper-b` 都在 `research` Window 里；
- 各自一个标签组；
- 默认 Window 不受影响。

### 4.4 多个 Agent 共享同一个 Window

Agent A：

```text
navigate https://site-a.com --window research --session research-a
```

Agent B：

```text
navigate https://site-b.com --window research --session research-b
```

结果：

- 两个 Session 都在 `research` Window；
- 各自一个标签组；
- 各自有 active tab、refStore、工具队列；
- 不要求一个 Session 独占一个窗口。

### 4.5 已有 Session：直接执行

```text
click @e3 --session xhs
```

直接落到 `xhs` 的 active tab，不创建窗口、不创建 Session。

### 4.6 `session stop`

- 只关闭该 Session 的标签组和标签。
- 窗口里还有其他 Session：保留窗口。
- 这是默认 Window 的最后一个 Session：默认 Window 保留，等待复用或空闲清理。
- 这是命名 Window 的最后一个 Session：默认关闭该命名 Window；`window create --keep` 可以保留空窗口。
- 借用的用户标签按现有 borrow/return 逻辑归还。

### 4.7 `window close`

```text
window close research
```

- 停止 `research` 窗口内所有 Session；
- 取消该窗口内所有在飞命令；
- 关闭窗口；
- 返回被停止的 Session 列表。

### 4.8 用户手动关闭 Window

- 扩展收到 `chrome.windows.onRemoved`。
- 释放该窗口内所有 Session。
- 默认 Window 下一条命令按 4.1 重建。
- 命名 Window 下一条带 `--window <name>` 的命令按 4.3 重建。
- 不因为重建产生多个窗口。

### 4.9 扩展重连 / daemon 重启

- 扩展的 Session 和 Window 在 MV3 service worker 内存里，重连后丢失。
- 不持久化 Session；下一条命令通过 `not_found → ensure` 自动重建。
- 不因为重建产生多个窗口。

## 5. 数据模型

### 5.1 `WindowContext`

```ts
interface WindowContext {
  windowId: number;
  name: string;                 // 默认窗口固定为 "default"
  browserInstanceId?: string;
  incognito: boolean;
  sessionIds: Set<string>;
  keepWhenEmpty: boolean;
  createdAtMs: number;
}
```

### 5.2 `SessionContext`

```ts
interface SessionContext {
  sessionId: string;
  windowId: number;             // 所属窗口
  tabGroupId: number;           // 该 Session 的 Chrome 标签组
  homeTabId: number | null;
  boundTabId: number | null;
  refStore: RefStore;
  borrowedTabs: Map<number, BorrowedTab>;
  agentCreatedTabs: Set<number>;
  createdAtMs: number;
}
```

### 5.3 索引

- `sessionById: Map<string, SessionContext>`：Session 名全局唯一。
- `windowById: Map<number, WindowContext>`。
- `windowByName: Map<string, number>`：命名窗口查找。
- `windowIndex: Map<number, Set<string>>`：窗口到多个 Session。
- `defaultWindowId: number | null`。

### 5.4 身份规则

- Session 名在用户范围内全局唯一。
- `--window` 只决定新 Session 建在哪个窗口；Session 建好后，后续命令只带 `--session` 就能解析到所属窗口。
- 已有 Session 再带 `--window` 时，必须与所属窗口一致，否则返回 `session_window_mismatch`。
- Window 名在用户范围内唯一；`window create --name` 幂等，已存在则复用并返回 `reused: true`。
- 默认窗口名固定为 `default`，不能被 `window create` 覆盖。

### 5.5 标签组

- 每个 Session 一个 `tabGroupId`。
- `chrome.tabGroups.update(tabGroupId, { title: sessionId })` 设置组名。
- 组颜色按 Session 稳定分配。
- 用户手动重命名或拖动标签组时，以 Chrome 当前状态为准；Session 归属仍由 `SessionContext` 维护。

## 6. 协议与 CLI

### 6.1 根参数

新增根参数：

```text
--window <name|id>
```

- 省略 = 默认窗口。
- 用于新 Session 的落点；已有 Session 也可以带，但必须匹配。
- 与 `--session` 一样是根选项，放在子命令前。

### 6.2 Window 命令

```text
window create [--name <name>] [--incognito] [--browser <id>] [--width <n>] [--height <n>] [--keep]
window list
window close <name|id>
```

`window create` 返回：

```text
window_id, window_name, agent_window_id, reused
```

### 6.3 `tool.session_ensure`

旧的 `tool.session_start` 删除，不保留别名。新方法只由 CLI 的自动补建路径调用，不作为 agent 命令暴露。

参数：

```text
session_id, window_id, window_name, controller?
```

语义：

- Session 已存在：返回现有 `agent_window_id`、`window_name`、`tab_group_id`。
- Session 不存在：确保目标窗口存在，创建标签组和 home tab，返回身份。
- 同名 Session 已存在但 `window_name` 不匹配：返回 `session_window_mismatch`。

### 6.4 `tool.session_stop`

参数不变。行为改为只停当前 Session；窗口是否关闭由窗口策略决定。

### 6.5 `session list`

`SessionStatusEntry` 新增可选：

```text
window_id, window_name, tab_group_id
```

多个 Session 可以返回相同的 `agent_window_id`。

### 6.6 Window 协议方法

新增扩展方法：

```text
tool.window_create
tool.window_list
tool.window_close
```

Java 网关负责：

- 转发到目标扩展；
- 维护窗口路由缓存；
- 对 `window list` 返回扩展的权威结果；
- 对 `window close` 取消该窗口内所有在飞 Session 命令。

### 6.7 Java 侧

- `BrowserTool` 继续原样传 `--session` / `--window`，不需要知道窗口复用。
- Java 网关把 `tool.session_start` 路由替换为 `tool.session_ensure`；旧方法不再注册、不再转发。
- `BskCliRelay` 的 `METHOD_TOOL_SESSION_START`、`INDEPENDENT_METHODS`、审计表维护和测试同步改名。
- Java 网关继续转发 `tool.session_stop` 和新增的 `tool.window_*` 方法。
- `BrowserTool` 描述补一句“Session 不存在会自动创建”，不暴露 `session start` 命令。

## 7. 改动清单

### 7.1 扩展

- 新增 `apps/extension/src/session-manager/window-manager.ts`
  - `WindowContext` 注册表。
  - `ensureDefaultWindow()`、`createWindow()`、`findByName()`、`closeWindow()`。
  - 窗口级互斥锁。
  - 默认窗口保留策略、命名窗口空窗关闭策略。

- `apps/extension/src/session-manager/agent-window.ts`
  - `create` 改为 `ensureWindow`。
  - 按 browser profile + incognito 查找现有窗口；存在则复用。
  - 新窗口创建时只建一个 `about:blank` 初始标签。
  - 新增 `createTabGroup` / `ensureTabGroup` / `closeTabGroup`。

- `apps/extension/src/session-manager/manager.ts`
  - `SessionContext` 增加 `windowId`、`tabGroupId`。
  - `windowIndex` 改成 `Map<number, Set<string>>`。
  - `ensureSession(sessionId, windowName?)`。
  - 删除 `start`；只保留内部 `ensureSession`，不再提供 `session start` 兼容入口。
  - `stop` 只关组；按窗口策略决定是否关窗口。
  - `release` 从窗口的 Session 集合里移除。
  - 增加 Session 级互斥锁。

- `apps/extension/src/session-manager/event-handler.ts`
  - `onRemoved(windowId)`：释放该窗口内所有 Session。
  - `onRemoved(tabId)`：按 Session 归属清理 ref 和 bound tab。
  - 保留 `dropOnly` 语义。

- `apps/extension/src/tools/session.ts`
  - 删除 `handleSessionStart`，新增 `handleSessionEnsure`；只由 `tool.session_ensure` 调用。
  - Session 已存在时幂等返回，不再抛 `already exists`。
  - 支持 `window_id` / `window_name`。
  - 返回 `agent_window_id`、`window_name`、`tab_group_id`。

- 新增 `apps/extension/src/tools/window.ts`
  - `handleWindowCreate`、`handleWindowList`、`handleWindowClose`。
  - 校验窗口名、incognito、profile、尺寸。
  - 窗口上限检查。

- `apps/extension/src/tools/dispatcher.ts`
  - `tool.session_start` 删除，不保留别名。
  - `tool.session_ensure` 路由到 ensure。
  - 新增 `tool.window_create` / `tool.window_list` / `tool.window_close`。

- `apps/extension/src/tools/tabs.ts`
  - `tab_create`：新标签加入当前 Session 的标签组；默认 `active:false`。
  - `tab_select`：激活标签和窗口。
  - `tab_close`：只关闭当前 Session 拥有的标签。
  - `tab_borrow` / `tab_return`：保持原窗口/原组归还逻辑。
  - `tab_list`：只返回当前 Session 的标签，附带组名。

- `apps/extension/src/cooperation/controller.ts`
  - `tool.session_ensure` 的审计路径记录 Session 创建；复用时记录 `reused`。
  - 新增 Window 生命周期审计。

### 7.2 CLI / adapter-host

- `Cute-BrowserStack/adapter-host/src/bsk-cli.ts`
  - 根参数新增 `--window <name|id>`。
  - `runWithSessionRecovery` 保留；它已经能在 `not_found` 时补建并重试。
  - 内部调用改为 `sessionEnsure`，wire 方法改为 `tool.session_ensure`；不保留 `tool.session_start`。

- 新增 `Cute-BrowserStack/adapter-host/src/bsk/commands/window.ts`
  - `window create/list/close`。

- `Cute-BrowserStack/adapter-host/src/bsk/commands/session.ts`
  - 删除 `session start` 子命令和 `sessionStart` 实现。
  - 只保留 `session stop` / `session list`。
  - recoverable start 的 `--request-id` / `session request` 一起移除；后续如需要，按 `window create --request-id` 重新设计。

### 7.3 Java / skill

- `Cute-agent-trigger/.../browser/bsk/BskCliRelay.java`
  - `METHOD_TOOL_SESSION_START` 改为 `METHOD_TOOL_SESSION_ENSURE`。
  - `INDEPENDENT_METHODS` / 非 dialog 方法集合同步改名。
  - 会话表维护只认 `tool.session_ensure` 的成功应答。
  - `BskCliRelayTest` 覆盖旧方法被拒绝、新方法正常转发。

- `runtime/skills/bsk-browser/SKILL.md`
  - 删除“每个任务 `session start` 一次”。
  - 明确 `session start` 命令不存在；第一条 session 命令会自动创建默认窗口和标签组。
  - 增加“需要独立窗口时用 `window create`，然后用 `--window` 指定”。
  - 保留 `--session <name>`，因为它仍然是标签组身份。

- `Cute-agent-domain/.../BrowserTool.java`
  - 描述补一句“Session 不存在会自动创建”，不暴露 `session start`。
  - 不改 `--session` 参数、不改 CLI 调用形状。

### 7.4 配置与回滚

新增扩展设置：

```text
agentWindowMode: "pool" | "per-session"
maxAgentWindows: 5
```

- `pool`：本计划的最终行为，Cute 构建默认。
- `per-session`：旧行为，保留给 standalone BSk 或回滚。
- `maxAgentWindows`：每个用户最多允许的 Agent Window 数量，默认 5；超过返回 `window_limit_reached`。
- 不新增数据库字段，不改 Java 配置。

## 8. 分阶段实施

### Phase 1：WindowContext 与默认窗口

- 新增 `WindowContext`、`windowById`、`windowByName`、`defaultWindowId`。
- 实现 `ensureDefaultWindow` 和窗口级锁。
- `manager.start` 删除，统一改为 `ensureSession`；内部复用默认窗口。
- 验证：连续 `ensureSession("a")`、`ensureSession("b")` 只创建一个默认窗口。

### Phase 2：Session 标签组

- `SessionContext` 增加 `windowId`、`tabGroupId`。
- `ensureSession` 创建 group + home tab。
- 内部 `ensureSession` 对已存在 Session 幂等。
- 验证：两个 Session 在同一窗口内有两个组。

### Phase 3：命名 Window 与 `--window`

- 新增 `window create/list/close`。
- 根参数 `--window` 路由。
- `windowByName` 查找与幂等创建。
- 窗口上限。
- 验证：`research` 窗口里可以建多个 Session；默认窗口不受影响。

### Phase 4：生命周期

- `stop` 只关组；按窗口策略决定是否关窗口。
- `window close` 停止窗口内所有 Session。
- `event-handler` 处理窗口关闭、标签关闭。
- `release` 维护窗口 Session 集合。
- 验证：停一个不影响另一个；停最后一个按策略处理；用户关窗口全部释放。

### Phase 5：标签归属与焦点

- `tab_create` 入组、默认后台。
- `tab_select` 激活。
- `tab_close` / `tab_borrow` / `tab_return` 按 Session 归属。
- 验证：两个 Session 并行不串标签，后台 Session 不抢前台。

### Phase 6：CLI / skill / 文档

- 删除 CLI `session start` 子命令；内部 wire 改为 `tool.session_ensure`。
- `bsk-browser` skill 删除 `session start` 步骤，增加 `window create` 用法。
- `BrowserTool` 描述补自动创建说明。
- 更新 `docs/architecture/browser-relay.md`、`docs/reference/configuration-catalog.md`、`docs/reference/test-suite-map.md`。

### Phase 7：真实 E2E 与灰度

- 在真实 Chrome 上跑默认窗口、多 Session、命名窗口、多 Agent、stop、窗口关闭、并行操作。
- 用 `agentWindowMode=per-session` 跑一遍旧行为回归。
- 灰度默认 `pool`，保留回滚开关。

## 9. 测试计划

### 9.1 单元测试

- `manager.test.ts`
  - 两个不同 Session → 一个默认窗口、两个 `tabGroupId`。
  - 同一个 Session 重复 ensure → 不新建窗口、不新建组。
  - `stop` 一个 → 窗口仍在，另一个 Session 仍可操作。
  - 默认窗口最后一个 Session stop → 默认窗口保留。
  - 命名窗口最后一个 Session stop → 命名窗口关闭。
  - 用户关闭窗口 → 所有 Session 释放。
  - 并发 ensure 两个 Session → 只有一个默认窗口。

- `window-manager.test.ts`
  - `window create --name research` 创建命名窗口。
  - 同名 `window create` 幂等返回 `reused: true`。
  - `window close` 停止窗口内所有 Session。
  - 超过 `maxAgentWindows` 返回 `window_limit_reached`。

- `session.test.ts`
  - `handleSessionEnsure` 对已存在 Session 返回 `reused`。
  - 返回 `agent_window_id`、`window_name`、`tab_group_id`。
  - `window_name` 与已有 Session 不匹配时返回 `session_window_mismatch`。

- `dispatcher.test.ts`
  - `tool.session_ensure` 路由到 ensure。
  - `tool.session_start` 已删除，调用返回 `unknown_method`。
  - `tool.window_create` / `tool.window_list` / `tool.window_close` 路由正确。

- `tabs.test.ts`
  - `tab_create` 默认 `active:false` 并加入当前组。
  - `tab_select` 激活对应标签。
  - `tab_close` 不影响其他 Session。

- `BskCliRelayTest.java`
  - `tool.session_start` 不再被识别或转发。
  - `tool.session_ensure` 正常进入会话串行车道并维护会话表。

### 9.2 浏览器 E2E

新增 `agent-window-pool.browser.test.ts`：

1. 起 Session `a` → 1 个默认窗口、1 个组。
2. 起 Session `b`、`c` → 仍是 1 个默认窗口、3 个组。
3. 在 `a` 导航、在 `b` 导航 → 两个组各自页面正确。
4. `window create --name research` → 第 2 个窗口。
5. 在 `research` 里起 `d`、`e` → 2 个组。
6. 另一个 Agent 在 `research` 里起 `f` → 仍是 2 个窗口、3 个组。
7. `stop d` → `research` 窗口仍在，`e` / `f` 可继续操作。
8. `stop e`、`stop f` → `research` 窗口关闭，默认窗口仍在。
9. 用户手动关默认窗口 → `session list` 中默认窗口 Session 释放；下一条命令只重建 1 个默认窗口。

### 9.3 CLI 测试

- `navigate --session first` 在无 Session 时自动创建默认窗口；`session start` 命令不存在。
- 第二条 `navigate --session second` 复用默认窗口。
- `window create --name research` 创建命名窗口。
- `navigate --window research --session third` 在命名窗口创建 Session。
- `session start` 返回 unknown command，确认兼容入口已删除。
- `session stop second` 后 `session list` 仍有 `first`。
- `window close research` 后 `session list` 不再有 `research` 内 Session。

### 9.4 回归

- `agentWindowMode=per-session` 下现有窗口隔离测试全部通过。
- `tab_borrow` / `tab_return` 的原始窗口和原始组恢复逻辑不回归。
- Java `BrowserToolBskSurfaceTest` 不因描述文案变化失败。

## 10. 验收标准

- 默认场景：连续起 3 个不同 Session 名 → 只有 1 个默认 Agent Window、3 个标签组。
- `session start` 命令和 `tool.session_start` wire 方法都不存在；第一条命令自动创建。
- `window create --name research` → 第 2 个 Agent Window；里面可以继续起多个 Session。
- 多个 Agent 可以往同一个 Window 里创建不同 Session，各自操作自己的标签组。
- `session stop` 一个：窗口保留，其他 Session 不受影响。
- 命名窗口最后一个 Session stop：窗口关闭；默认窗口最后一个 Session stop：窗口保留。
- 用户手动关窗口：对应 Session 释放；下一条命令按需重建 1 个窗口。
- 两个 Session 并行：标签不串，后台 Session 不抢前台焦点。
- `session list` 中多个 Session 共享同一 `agent_window_id`，并能看到 `window_name`、`tab_group_id`。
- 超过 `maxAgentWindows` 返回 `window_limit_reached`。
- `agentWindowMode=per-session` 可回滚旧行为。

## 11. 风险与回滚

| 风险 | 处理 |
|---|---|
| Agent 无限开窗 | `maxAgentWindows` 上限 + `window_limit_reached` |
| 多个 Session 抢焦点 | 新标签默认 `active:false`；只有 `tab select` / `--focus` 激活 |
| 用户关闭共享窗口导致窗口内所有 Session 结束 | 预期行为；`onRemoved` 统一释放，并在 `session list` 中体现 |
| 并发 ensure 创建两个默认窗口 | 窗口级互斥锁 + `defaultWindowId` 双重检查 |
| 并发 `window create` 同名窗口 | 幂等创建 + `windowByName` 双重检查 |
| 旧用户依赖“每 Session 一个窗口” | `agentWindowMode=per-session` 回滚开关 |
| 扩展重连后 Session 丢失 | 不持久化；下一条命令自动 ensure，不产生多窗口 |
| 误以为新窗口能隔离登录态 | 文档明确：同 profile 窗口共享 Cookie；隔离账号用 incognito/profile |

回滚：

- 扩展设置切回 `agentWindowMode=per-session`。
- 不需要数据库迁移，不需要 Java 配置变更。

## 12. 文档同步

代码落地后必须同步：

- `runtime/skills/bsk-browser/SKILL.md`：明确 `session start` 命令不存在，说明默认窗口自动创建、`window create` 用法。
- `docs/architecture/browser-relay.md`：补充 Window 1:N Session、默认窗口、命名窗口的生命周期。
- `docs/reference/configuration-catalog.md`：登记 `agentWindowMode`、`maxAgentWindows`。
- `docs/reference/test-suite-map.md`：登记 `agent-window-pool.browser.test.ts`。
- `docs/architecture/known-drift.md`：如果旧的“Session 独占窗口”描述仍存在，登记为已变更。

## 13. 关键文件与证据基线

- `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/manager.ts:292`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/manager.ts:143`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/manager.ts:395`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/agent-window.ts:51`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/session.ts:126`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/tools/dispatcher.ts:836`
- `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/event-handler.ts:127`
- `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:1164`
- `Cute-BrowserStack/adapter-host/src/bsk/commands/session.ts:88`
- `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/bsk/BskCliRelay.java:53`
- `runtime/skills/bsk-browser/SKILL.md:12`

## 14. 实施状态（2026-12-14）

已完成：

- `WindowContext` / `WindowManager`：默认窗口复用、命名窗口幂等、`maxAgentWindows` 上限、窗口级互斥、用户关窗释放全部 Session。
- `SessionContext.tabGroupId`：每个 Session 一个标签组；`createSessionContext` 自动建组并命名。
- `SessionManager.ensureSession` / `ensureSessionWithResult`：幂等创建；`per-session` 模式保留为回滚实现。
- `tool.session_ensure`、`tool.window_create`、`tool.window_list`、`tool.window_close` 已接入扩展 dispatcher。
- `tool.session_start` 与 CLI `session start` / `session request` 已删除，不保留兼容入口。
- 共享窗口下 `tab_list` / `tab_close` / `tab_select` 按 Session 归属隔离；`tab_create` 默认后台并入组。
- CLI 根参数 `--window <name|id>`；`window create/list/close` 命令。
- Java `BskCliRelay` 改为按 `tool.session_ensure` 记账，并透出 `window_name` / `tab_group_id`。
- `bsk-browser` skill、`BrowserTool` 描述、`docs/architecture/browser-relay.md`、`docs/reference/configuration-catalog.md`、`docs/reference/test-suite-map.md` 已同步。
- 扩展设置 `agentWindowPreferences`（`mode=pool|per-session`、`maxWindows`）从 `chrome.storage.local` 读取并即时生效。

验证：

- 扩展：`manager.test.ts`、`window.test.ts`、`tabs.test.ts`、`dispatcher.test.ts`、`dispatcher-idle.test.ts`、`cooperation/controller.test.ts` 通过。
- CLI：`bsk-cli.test.ts`、`commands/session.test.ts`、`methods.test.ts`、`effects.test.ts`、`transport.test.ts`、`mock-server.test.ts` 通过。
- Java：`BskCliRelayTest` 通过。

补充修复（2026-12-14）：

- 共享窗口里不再用“窗口第一个 Session”代表整个窗口：overlay 按控制该标签的 Session 下发；窗口路由保护检查窗口内全部 Session；工具目标校验同时保留“跨 Agent Window 不可见”和“同窗口其他 Session 的标签不可见”。
- 默认窗口的最后一个 Session 停止后保留窗口，并保留一个 `about:blank` 首页标签供下个 Session 复用；命名窗口仍在最后一个 Session 停止后关闭。
- 用户关闭保留的空默认窗口时，事件处理器会注销窗口注册，下一条命令重建而不是复用死窗口。
- `chrome.windows.remove` 在“最后一个标签已让 Chrome 自动关窗”后返回的 `No window with id` 视为关闭成功。
- local 传输的首条 session 命令现在也会自动补建：remote 走 `tool.session_ensure`，local daemon 走它自己的 `session.start`（携带同一个 session 名）。

验证：

- `agent-window-pool.browser.test.ts` 已在真实 Chrome 通过：默认窗口 3 Session / 3 标签组、不同页面不串、命名窗口、stop 保留与复用、空窗口和带 Session 窗口的用户关窗释放、`per-session` 回滚。
- 扩展完整套件：3829 passed；剩余 2 个失败为既有环境超时（PNG 120k 扫描线、human-loop 子进程超时），单独复跑均通过。
- adapter-host 完整套件：1769 passed；剩余 10 个失败为既有环境问题（Windows 无 symlink 权限 9 个、manifest 测试仍指向旧 `extension/manifest.json` 路径 1 个）。

