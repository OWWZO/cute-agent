# 统一 JS 编排工具（`host_script`）设计方案

> 目标：把 `host_cli` + `browser` + `agent_browser` 三个工具合并为一个「Agent 写 JS、代码编排 CLI」的工具，
> 并给出可落地的危险代码防护体系。
> 状态：设计稿（未实现）。相关现状见 `.workbuddy-ai/memory/MEMORY.md` 末节。

---

## 一、结论先行

**可行，而且方向是对的。** 但有一个前提必须写死：

> **JS 沙箱里不能有任何直接能力。所有能力（起进程、读环境变量、拿 relay 凭据）都由 Java 侧代理授予。**

如果让 runner 进程自己去 `spawn` opencli，那么"静态检查 + 正则拦危险代码"只是**同一个进程里的君子协定**，
绕过只需一行 `require('child_process')`。反过来，只要把 `spawn` 权留在 Java，
**沙箱被完全攻破也拿不到宿主能力**——这才是有意义的边界，也是"不让它大批量删文件"能真正成立的原因。

一句话架构：**JS 是编排语言，Java 是能力代理。**

---

## 二、为什么值得合并

### 2.1 现状的三个问题

| 问题 | 现状 |
|---|---|
| 工具粒度太细 | 三个工具（`host_cli`/`browser`/`agent_browser`）参数形态几乎一样（argv 数组），差异只在 env 注入和注册条件 |
| 无法编排 | 要翻 5 页、要"取列表再逐条取详情"、要"失败重试"，只能发 N 轮 tool call |
| 上下文爆炸 | 每一轮的原始 JSON 都要灌回上下文。翻 5 页 + 5 条详情 = 10 轮，中间数据全部进 prompt |

### 2.2 合并后的收益

以「翻 5 页搜索结果 → 取每条的详情 → 汇总」为例：

- **现在**：10 轮 tool call，每轮把上一次的输出原样带回上下文。
- **之后**：1 次 `host_script`。中间数据**不出沙箱**，只在最后 `output()` 汇总结果。

收益不是"少一个工具"，而是**上下文占用下降一个量级 + 表达能力从"单条命令"升到"任意流程"**。

### 2.3 一个额外的架构红利

`browser`（用户本机浏览器，走 relay）和 `agent_browser`（云端 CDP）目前是两个类，
但差异**只在于注入哪个环境变量**。合并后它们退化成同一个工具的两种 **profile**：

```
profile = "user"  → env: OPENCLI_RELAY_URL / OPENCLI_RELAY_VISITOR_ID
profile = "cloud" → env: OPENCLI_CDP_ENDPOINT
```

这既消掉一个类，又保留了 memory 里强调的「两条独立链路，勿混」——只是把区分点从「工具名」下移到了「代理层的一个字段」。

---

## 三、整体架构

```
┌─ Agent（LLM）────────────────────────────────────────────┐
│  写一段 JS：循环 / 条件 / 分页 / 聚合 / 重试                │
└───────────────────────┬──────────────────────────────────┘
                        │ tool call: host_script { source, profile }
┌───────────────────────▼──────────────────────────────────┐
│  HostScriptTool（domain）                                 │
│   └─ HostScriptPolicy  ← 静态预检（AST，不是正则）          │
└───────────────────────┬──────────────────────────────────┘
                        │ 起进程 + 双向管道
┌───────────────────────▼──────────────────────────────────┐
│  NodeScriptRunnerAdapter（infrastructure）                │
│   ├─ stdout ← NDJSON: {"id":1,"kind":"cli","args":[...]}   │
│   └─ stdin  → NDJSON: {"id":1,"ok":true,"stdout":"..."}    │
└───────────────────────┬──────────────────────────────────┘
                        │ 沙箱（无 spawn / 无 fs / 无 require）
┌───────────────────────▼──────────────────────────────────┐
│  runner.mjs —— node:vm 独立 context                        │
│   白名单 globals: cli() host() log() output() sleep()      │
│                   parallel() browser.* agent.*             │
└──────────────────────────────────────────────────────────┘

        ↑ 每一次 cli()/host() 调用都回到 Java，经 HostScriptBroker：

        HostScriptBroker
          ├─ 1. 策略判定（allowlist / access=read|write / 路径必须落在 workspace 内）
          ├─ 2. 配额判定（写操作计数、破坏性操作计数）→ 超阈值挂起等审批
          ├─ 3. HITL 审批（复用 AskUserQuestion 的挂起/恢复通道）
          ├─ 4. 按 profile 注入 env
          ├─ 5. 调 CliExecutionPort 真正起进程
          ├─ 6. 产物登记 + 审计写 Execution Ledger + 输出脱敏
          └─ 7. 返回结果给沙箱
```

---

## 四、Runner 进程模型

### 4.1 形态

- **一次 tool call 起一个 Node 进程**，跑完退出。无状态泄漏、无跨会话污染。
  冷启动 ~50–120ms，相对于浏览器命令的秒级开销可以忽略。
- 通信走 **stdin/stdout NDJSON**（一行一个 JSON），stderr 单独收集当诊断信息。
- 内存上限 `--max-old-space-size=256`；不传任何用户可控的 `--require` / `-e`。

### 4.2 沙箱怎么建（关键）

```js
// runner.mjs（零依赖，独立目录 host-script-runner/，不耦合 opencli 的发布节奏）
import vm from "node:vm";
import readline from "node:readline";

const context = vm.createContext(sandboxGlobals, {
  // ★ 这一行直接干掉 eval / new Function / Function 构造器这条逃逸链，
  //   比"用正则去拦 eval 字符串"强一个数量级。
  codeGeneration: { strings: false, wasm: false },
  name: "host-script",
});

const wrapped = `(async () => {\n${source}\n})()`;
const result = await vm.runInContext(wrapped, context, {
  timeout: wallClockMs,          // 第二道闸：同步死循环也能被掐掉
  breakOnSigint: true,
  filename: "script.js",
});
```

沙箱 globals **只有**下面这些，一个不多：

```js
{
  cli,        // (argv, opts) => Promise<{exit_code, stdout, stderr, ...}>
  host,       // (bin, argv, opts) => Promise<...>
  log,        // (...args) => void，计入输出预算
  output,     // (value) => void，声明返回值
  sleep,      // (ms) => Promise，计入总预算
  parallel,   // (thunks, {concurrency}) => Promise
  browser,    // profile="user" 的语义化糖（goto/click/fill/state/screenshot…）
  agent,      // profile="cloud" 的同上
  JSON, Math, Date, Promise, console: {log: log},
}
```

### 4.3 故意不提供的东西

| 不提供 | 理由 |
|---|---|
| `fs.*` | 文件读写走已有的 `workspace_*` 工具。**没有 `fs.rm` 这个函数，"删文件"在 API 层面就不存在** —— 这是第一道也是最有效的一道防线 |
| `require` / `import()` | 不能引入任何库（用户明确要求） |
| `process` | 拿不到 env（relay 凭据、CDP endpoint、API key 全在里面） |
| `globalThis` | 没有逃逸出口 |
| `fetch` / `net` | 不开放网络；要访问网页用 `cli()` 走 opencli |
| `eval` / `Function` | 引擎级关掉（`codeGeneration: false`），不是靠正则 |
| 宿主 `setTimeout` | 只能 `sleep()`，这样所有等待都计入预算 |

---

## 五、防护体系：七层

### L0 —— 能力面最小化（最重要）

沙箱内零能力。这条一旦成立，后面六层都只是"纵深"，不是"唯一依靠"。

### L1 —— 静态预检（Java 侧，AST 解析）

**必须用真解析器，不要用正则。** 正则既漏又误报。规则只针对"逃逸原语"，**不承担业务安全**：

- 禁止标识符：`require` `process` `globalThis` `global` `Function` `eval` `import` `module` `exports`
  `constructor` `__proto__` `prototype` `callee`
- 禁止语法节点：`ImportDeclaration`、`ImportExpression`、`NewExpression` 的 callee 为 `Function`
- 禁止动态属性访问逃逸：`obj[expr]` 中 `expr` 非常量字符串且 `obj` 是 `globalThis` 类（可选，容易误报，建议先只做告警）

> **设计原则**：静态层只管"不让你跳出沙箱"，**不管"能不能删文件"**。
> 业务安全交给 L3 的能力代理。这样规则少、可维护、误报低。
> 反例：想用正则匹配 `rm -rf` 来防删文件是无效的——参数可能是变量拼的、可能走 `host("bash", ...)`、可能是 opencli 自己的写命令。

### L2 —— 引擎级封死动态代码

`vm.createContext({ codeGeneration: { strings: false, wasm: false } })` + `runInContext({ timeout })`。

- 没有 `eval` / `new Function`，构造器链断裂。
- `timeout` 能掐掉**同步死循环**（`while(true){}`），这是纯靠 Promise/超时机制拦不住的。

### L3 —— 每次调用经 Java 策略代理（业务安全的核心）

每一次 `cli()` / `host()` 都回到 Java 判定。这是"不让它大批量删我的文件"真正生效的地方。

**(a) CLI 策略：直接复用已有的权威声明**

`adapter-host/cli-manifest.json` 里每条命令**已经自带** `"access": "read" | "write"`。
把它当成权威策略表：

```
access=read   → 默认放行
access=write  → 默认拒绝；除非命中 reactor.host-script.write-allow 的 site:command 白名单，或走 HITL 审批
```

配套加一条 CI 校验：**manifest 里每条命令必须有 `access` 字段，缺失即构建失败**（否则策略表会静默漏项）。

**(b) `host()` 的策略：把硬编码搬到配置**

现在 `HostCliTool.deniedSocialCommand()` 里硬编码的 twitter/rdt 写命令集，改成声明式配置：

```yaml
reactor.host-script.host-bins:
  - bin: jq
    mode: read-only            # jq 天然只读
  - bin: twitter
    mode: deny-subcommands
    deny: [bookmark, delete, favorite, follow, like, post, quote, reply,
           retweet, unbookmark, unfavorite, unfollow, unlike, unretweet]
  - bin: rdt
    mode: deny-subcommands
    deny: [comment, login, logout, save, subscribe, upvote]
```

**(c) 路径参数校验（对应用户最担心的场景）**

扫描 argv 里的每一个 token：

- 命中绝对路径 / 盘符 / `..` → 规范化后**必须落在会话 workspace 内**，否则拒绝。
- 这条是防"删我的文件"最直接的闸门：`cli(["browser","open","file:///C:/Users/...")]`
  或者 `host("rdt", ["delete", "--path", "D:/我的文档"])` 都会在这里被挡。

**(d) 危险动词兜底黑名单**（兜底，不是主力）

`rm` `rmdir` `del` `format` `mkfs` `shutdown` `reg` `takeown` `icacls` `attrib` `cacls`
`git push --force` `DROP` `TRUNCATE` `chmod 777`。
命中 → 拒绝，或强制审批（按配置）。

**(e) 不可逆操作一律审批**

删除、覆盖、发送（post/reply/DM）、支付、发布、`--force` 类。

### L4 —— 批量配额（"大批量"的具体定义）

在 `HostScriptBroker` 里按 `(sessionId, toolCallId)` 计数：

| 维度 | 默认阈值 | 超限行为 |
|---|---|---|
| 写操作总数 | 5 | 第 6 次起挂起 → 弹审批 |
| 破坏性操作（删除/覆盖） | 1 | 挂起 → 弹审批 |
| 同一路径被写 | 1 | 挂起 → 提示 |
| 代理调用总数 | 60 | 拒绝后续调用 |

**审批交互的关键设计**：脚本是顺序执行的，触发阈值时后面还没跑到。
所以第一次触阈值时**暂停整个脚本**，弹出「已申请 + 本次脚本可能涉及的写操作清单」，
让用户**一次性看到完整影响面**再决定放行/中止。

> 为什么不逐条弹窗：逐条弹会让用户点"总是允许"，防护形同虚设。**一次性展示清单**才能让人真正看懂要发生什么。

超时未审批 → **中止整个脚本**（不是跳过该条继续跑）。

### L5 —— 可逆性（"就算拦不住也能恢复"）

- workspace 内的写：代理执行前把原内容快照到 `<workspace>/.reactor/undo/<callId>/`
- workspace 内的删：**不 unlink，改为移动到** `<workspace>/.reactor/trash/`
- 前端工具卡提供「撤销本次脚本的 N 项变更」→ `POST /api/agent/host-script/undo`

L5 和 L4 是互补的：L4 是"事前拦"，L5 是"事后恢复"。

### L6 —— 资源与输出预算

| 维度 | 默认 | 超限行为 |
|---|---|---|
| 墙钟 | 180s（上限 540s） | 杀进程，返回已产出的日志 |
| 单次 CLI 调用 | 60s | 该调用失败，脚本可 catch 后继续 |
| JS 堆 | 256MB | OOM 退出 |
| 并发调用 | 4（`parallel` 闸门） | 排队 |
| `sleep` 累计 | 30s | 拒绝 |
| stdout + 返回值 | 200K 字符 | 截断 + 标记 |

### L7 —— 审计与回放

每次代理调用写 Execution Ledger：`{scriptCallId, seq, kind, tool, argv(脱敏), exit_code, duration_ms, files_touched}`。
前端工具卡渲染成**嵌套调用时间线**——正好复用现有的 `.kimi-tool-group` 骨架（组内行 `margin-top: 8px`，不用分隔线）。

---

## 六、给 JS 的 API 参考（写进 system prompt）

```js
// —— 基础能力 ——
await cli(["bilibili", "search", "关键词", "--limit", "20"])   // opencli argv（等价 browser/agent_browser）
await host("jq", [".name", "-r"])                              // 宿主 CLI（等价 host_cli）
log("调试信息", { a: 1 })                                       // 结构化日志，计入输出预算
output({ items })                                              // 声明返回值（唯一出沙箱的数据）
await sleep(500)

// —— 编排 ——
const pages = await parallel([1, 2, 3, 4, 5].map(n => async () =>
  cli(["bilibili", "search", kw, "--page", String(n), "-f", "json"])
), { concurrency: 4 });

// —— 浏览器语义化糖（profile 决定打到哪个浏览器）——
await browser.goto("https://example.com")
await browser.state()                 // 页面状态 + 可交互元素
await browser.click("[3]")            // 用 state 里的索引
await browser.fill("#kw", "关键词")
await browser.screenshot()            // 自动上传为产物
```

**推荐用法（要写进提示词）**：

> 需要翻 N 页 / 需要"先取列表再逐条取详情" / 需要按条件重试时，**写一个循环，不要发 N 次工具调用**。
> 中间数据留在脚本变量里，最后只 `output()` 汇总结果。

---

## 七、代码落地映射

### 新增

| 文件 | 职责 |
|---|---|
| `domain/.../runtime/tool/script/HostScriptTool.java` | 工具入口，替代现有三个类 |
| `domain/.../runtime/tool/script/HostScriptPolicy.java` | 策略判定（纯函数，可单测，表驱动） |
| `domain/.../runtime/tool/script/HostScriptBroker.java` | RPC 处理：判定 → 审批 → 注入 env → 调 CLI → 登记产物 → 审计 |
| `domain/.../adapter/port/script/ScriptRunnerPort.java` | 端口 + NDJSON 协议 DTO |
| `infrastructure/.../adapter/port/NodeScriptRunnerAdapter.java` | 起 node、双向管道、超时、输出收集 |
| `types/.../config/HostScriptProperties.java` | 配置（allow / write-allow / host-bins / 配额 / 预算） |
| `host-script-runner/runner.mjs` | **独立目录、零依赖**，只有 `node:vm` 引导 + NDJSON 协议 |

> runner 建议独立成目录，**不要放进 `adapter-host/`**：opencli 是第三方包（`@jackwener/opencli`），
> 有自己的发布节奏；把我们的沙箱引导代码耦合进去，升级 opencli 时会互相牵制。

### 修改

| 文件 | 改动 |
|---|---|
| `AgentToolCollectionFactory` | 删 `registerHostCliTool`/`registerBrowserTool`/`registerAgentBrowserTool`，加 `registerHostScriptTool` |
| `SubAgentToolFilter` | `host_script` **加入 disallowed**（可写工具不应被子 Agent 无审批继承） |
| `ui/.../tools/toolMeta.ts` | 加 `host_script` 别名 → 新卡型 `script`（**不要落到 `bash`**，语义不同） |
| `ui/.../tools/ScriptToolCall.tsx` | 新增：JS 源码用 shiki（复用 `lib/shikiTokens.ts`）+ 嵌套调用列表 |
| `ToolPreviewPanel` / `buildToolPreviewSource()` | 加 `script` 分支（右侧显示完整脚本 + 调用时间线 + 撤销入口） |
| 测试 | `HostCliToolTest`/`BrowserToolTest`/`AgentBrowserToolTest` → `HostScriptToolTest` + `HostScriptPolicyTest`（策略表驱动） |

### 前端必须遵守的既有约定（见 `docs/zcode-tool-ui/README.md`）

- 摘要行：`host_script` + kindDetail(profile) + 第一行注释或 `cli(...)` 摘要；**不加 chip、不加时长**
- 展开体：源码段标题用 `Parameters`（保持现有段标题体系），**段标题必须显式 `font-family: var(--font-ui)`**
- 嵌套调用行用 `.kimi-tool-group` 裸骨架，组内 `margin-top: 8px`，**不要分隔线、不要竖线导轨**
- 错误态：`showInput: false` + `showOutput: true`，只留错误文本 + 出错行号

---

## 八、迁移策略

| 阶段 | 动作 |
|---|---|
| Phase 1 | 新增 `host_script`，三个老工具**保留但降级**（仅在 `host_script` 不可用时注册）。观察 1–2 周，对比成功率与 token 消耗 |
| Phase 2 | 老工具改 feature flag，默认关闭，只留 `host_script` |
| Phase 3 | 删类、删测试、删前端别名与旧卡型 |

提示词同步：把三个工具的 description 合成一段 system prompt，**必须给足 API 参考与正反例**，
否则 JS 写错导致的重试会吃掉全部收益。

---

## 九、诚实的风险提示

1. **`node:vm` 不是安全边界。** Node 官方文档明确写了 vm 不能用于运行不可信代码。
   本设计靠「沙箱内零能力」把 vm 逃逸的**价值**降到最低（逃出去也没有 spawn/fs 可用），
   但**如果产品是多租户 SaaS，runner 仍必须放进容器 / 独立低权限用户 / Windows Job Object + 受限令牌**。
2. **Node `--permission` 也不是安全边界**（官方原话 "not a security mechanism"）。
   可以当纵深一层，不能当唯一依靠。
3. **最大业务风险面是 opencli 自身的写命令**（`clis/` 下几百个站点模块，`access` 字段由模块作者声明）。
   L3(a) 的 CI 校验是必须的，否则策略表会漏项。
4. **审批疲劳**：写操作全走逐条审批 → 用户点"总是允许" → 防护失效。
   所以 L4 坚持"一次性展示完整清单"。
5. **上下文成本**：JS 源码本身占 token，且比 JSON 参数更容易写错。
   收益成立的前提是提示词质量足够高。
6. **并发踩页面状态**：memory 已记录——同一用户的并发浏览器命令会互相踩页面状态，relay 侧没有命令级队列。
   `parallel()` 必须对 **`browser`/`agent` profile 的调用强制串行**（只对 `cli`/`host` 放开并发），
   否则合并成一个工具后，Agent 更容易写出并发浏览器操作，反而把这个问题放大。

---

## 十、附录：Playwright / CDP 绑定应该放哪一侧

> 起因：能不能让 JS 工具直接 `require('playwright')` + `chromium.connectOverCDP(wsUrl)` 驱动浏览器，
> 像现在 `BrowserTool` 那样「结构化执行 + 绑定 CDP」？

### 10.1 先澄清现状：现在根本没有 Playwright

`adapter-host/package.json` 的依赖只有
`@mozilla/readability` / `cli-table3` / `commander` / `js-yaml` / `turndown` / `turndown-plugin-gfm` / `undici` / `ws`。

**opencli 自己实现了 CDP 客户端**（`src/browser/cdp.ts`）：

```ts
const endpoint = opts?.cdpEndpoint ?? process.env.OPENCLI_CDP_ENDPOINT;
const ws = new WebSocket(wsUrl);          // 用 `ws` 直连，没有 Playwright
```

所以「执行 Playwright」是**新增一层浏览器驱动**，不是把现有能力搬进沙箱。

### 10.2 技术上能不能？能。但不该。

不用给沙箱 `require`——可以在宿主 realm 预加载 Playwright，只把 `chromium` 对象注入沙箱。但代价是四条防线同时破：

| 破掉的 | 原因 |
|---|---|
| **L3 策略代理** | `page.evaluate()` = 页面内任意 JS；Playwright 有几百个 API，你不可能逐个判定。代理层被整体绕过 |
| **绑定权** | `connectOverCDP(url)` 接受**任意** ws 地址 → 沙箱可以连到任何 CDP 端点，包括别人的 |
| **L0 无网络** | CDP 是 WebSocket，必须开 net |
| **L0 无 spawn** | Playwright 的 driver 传输依赖 `child_process` |

**最关键的是第二条。** 绑定（binding）本质是**身份绑定**：

```
Java: agentContext.getUserId()  →  AgentBrowserSessionPort.resolveForUser(userId)  →  cdpWsUrl
```

`userId` 是**服务端身份**。沙箱一旦拿到 `cdpWsUrl`，它就能绕过 opencli 直接用裸 CDP 干任何事
（CDP 协议本身没有访问控制），还能把 url 写进返回值或日志泄露出去。

> **结论：绑定必须留在 Java。沙箱只能拿句柄（handle），不能拿 ws url。**

### 10.3 正确形态：句柄在沙箱，绑定在 Java

```js
const b = await browser.attach({ target: "user", session: "jd-direct" });
//   ← 沙箱拿到的是 { handle: "s1" }，不是 ws://...
await b.goto("https://item.jd.com/100012043978.html");
await b.state({ source: "dom", maxRefs: 40 });
await b.click("[3]");
```

协议层：

```
→ {"id":1,"kind":"browser.attach","target":"user","session":"jd-direct"}
← {"id":1,"handle":"s1","url":"about:blank","reused":false}

→ {"id":2,"kind":"browser.call","handle":"s1","method":"goto","args":["https://item.jd.com/..."]}
← {"id":2,"ok":true,"url":"https://item.jd.com/...","title":"..."}
```

Java 侧：`handle → cdpWsUrl` 存在 broker 的会话表里，**永远不出 Java**。
`attach` 时用 `agentContext.getUserId()` 解析，沙箱既看不到 userId，也看不到 ws url。

### 10.4 如果你确实想要 Playwright 的表达力

可以把 Playwright 放在**沙箱之外的独立 trusted worker**：

```
沙箱 ──RPC──▶ Playwright worker（持有 CDP 连接）──▶ 浏览器
       ▲ 只传 method + args
```

沙箱仍然只拿句柄。**代价**：多一个进程 + 一套会话生命周期管理，而且和 opencli 形成两套浏览器驱动、两套状态机，
CDP 会话可能互相抢（同一个 tab 被两个驱动 attach）。

### 10.5 我的建议：不要引入 Playwright

1. opencli 的 `browser` 子命令**本身已经是一套不错的原语集**：
   `state`（带 `[N]` refs）/ `find`（语义定位）/ `wait`（selector·text·time·xhr·download）/
   `network`（抓 XHR 形状）/ `extract`（转 markdown 分块）/ `get`（title·url·text·value·html·attributes）。
2. 引入 Playwright = 第二个驱动 + 两套状态机 + CDP 会话冲突风险，收益不明确。
3. 表达能力缺口用 `eval` 补，但**必须单列高危**（见下）。

### 10.6 ⚠️ 必须补的一条：`browser eval` 今天就是个洞

实测确认 `opencli browser <session> eval <js> [--frame <n>]` **存在**：

```
eval [options] <js>    Execute JS in page context, return result
                       --frame <index>   Cross-origin iframe index from "browser frames"
```

也就是说**「页面内任意 JS」这个能力今天就有**。而 `OpenCliArgv.isSensitive()` 只是把**结果脱敏**
（回 `redacted` + `stdout_chars`），**不阻止执行**——点击、提交、写 cookie 这些副作用照样发生。

所以无论走不走 Playwright，策略层都必须给 `eval` / `exec` 单独立一条规则：
**要么禁，要么走 HITL 审批，要么至少登记审计**。这是搬进 `host_script` **之前**就要补的，不是搬完之后。

---

## 十一、一句话总结

**用一个「零能力的 JS 沙箱 + Java 能力代理」替掉三个 argv 工具。**
安全性不靠"检查代码写了什么"，靠"沙箱里根本没有那个能力"；
业务安全不靠正则黑名单，靠 `cli-manifest.json` 已有的 `access` 声明 + 路径必须落在 workspace 内 + 批量配额 + HITL 审批 + undo journal。
