# `host_script` 落地后的实际效果 —— 两个完整运行例

> 配合 `docs/host-script-unified-js-tool-design.md` 阅读。本文只讲「实现之后跑起来是什么样」。
> 数据基于真实 manifest：`adapter-host/cli-manifest.json` 共 179 个站点、1366 条命令（1009 read / 357 write）。

---

## 例一：正常编排 —— 「B站 UP 主近 150 条视频，找播放量 Top 5」

### 1. 用户说

> 帮我把 B站 UP 主 `946974` 最近的视频翻一遍，找出播放量最高的 5 个，标题、时长、链接整理出来。

### 2. Agent 只发一次工具调用

```jsonc
// tool call: host_script
{
  "profile": "user",
  "source": "const uid = \"946974\";\nlet all = [];\nfor (let page = 1; page <= 5; page++) {\n  const r = await cli([\"bilibili\", \"user-videos\", uid, \"--page\", String(page), \"--limit\", \"30\"]);\n  if (r.exit_code !== 0) break;\n  const rows = JSON.parse(r.stdout).data ?? [];\n  if (!rows.length) break;\n  all = all.concat(rows);\n  await sleep(300);\n}\nlog(`共取到 ${all.length} 条`);\nconst top = all.sort((a, b) => b.play - a.play).slice(0, 5);\nconst detail = await parallel(top.map(v => async () => {\n  const r = await cli([\"bilibili\", \"video\", v.bvid]);\n  return JSON.parse(r.stdout).data;\n}), { concurrency: 4 });\noutput(detail.map(d => ({\n  title: d.title, duration: d.duration, play: d.play,\n  url: `https://www.bilibili.com/video/${d.bvid}`\n})));"
}
```

**Agent 侧只输出这一条。** 循环、分页、排序、并发取详情全在脚本里。

### 3. 沙箱与 Java 之间的实际流量（NDJSON over stdio）

runner 把每次 `cli()` 序列化成一行 JSON 发到 stdout；Java 处理完从 stdin 回一行。

```
→ {"id":1,"kind":"cli","profile":"user","args":["bilibili","user-videos","946974","--page","1","--limit","30"]}
← {"id":1,"ok":true,"exit_code":0,"stdout":"{\"data\":[{\"bvid\":\"BV1xx...\",\"play\":412300}, ...]}"}

→ {"id":2,"kind":"cli","profile":"user","args":["bilibili","user-videos","946974","--page","2","--limit","30"]}
← {"id":2,"ok":true,"exit_code":0,"stdout":"{...}"}

... （page 3/4/5 同上）

→ {"id":6,"kind":"sleep","ms":300}
← {"id":6,"ok":true}

→ {"id":7..11,"kind":"cli","profile":"user","args":["bilibili","video","BV1xx..."]}   // parallel，concurrency=4
← {"id":7..11,"ok":true,"exit_code":0,"stdout":"{...}"}
```

**关键**：这 11 次调用的原始 JSON **一次都没有进 LLM 上下文**。它们只在 runner 的进程内存里流转。

### 4. Java 侧的策略判定日志（每次调用都过一遍）

```
[seq=1] bilibili user-videos   access=read   → 放行   | 路径校验: 无路径参数 | 配额: 0/5
[seq=2] bilibili user-videos   access=read   → 放行   | 配额: 0/5
[seq=3] bilibili user-videos   access=read   → 放行   | 配额: 0/5
[seq=4] bilibili user-videos   access=read   → 放行   | 配额: 0/5
[seq=5] bilibili user-videos   access=read   → 放行   | 配额: 0/5
[seq=7..11] bilibili video     access=read   → 放行   | 配额: 0/5
```

11 次全部 `read`，**零审批弹窗、零打断**。用户全程只看到一张工具卡在转。

### 5. 用户看到的工具卡

```
▸ host_script   user · 11 次调用                                    ✓
  ┌─────────────────────────────────────────────┐
  │ Parameters                                  │
  │  const uid = "946974";                      │
  │  let all = [];                              │
  │  for (let page = 1; page <= 5; page++) {    │
  │    const r = await cli([...]);              │
  │  ...                                        │
  ├─────────────────────────────────────────────┤
  │ Result                                      │
  │  [{ title: "…", duration: 842, play: 412300,│
  │     url: "https://www.bilibili.com/…" }, …] │
  └─────────────────────────────────────────────┘
```

展开后是**嵌套调用时间线**（复用现有 `.kimi-tool-group` 骨架）：

```
  bilibili user-videos --page 1 --limit 30      0.8s
  bilibili user-videos --page 2 --limit 30      0.7s
  bilibili user-videos --page 3 --limit 30      0.7s
  bilibili user-videos --page 4 --limit 30      0.6s
  bilibili user-videos --page 5 --limit 30      0.6s
  sleep 300ms
  bilibili video BV1xx…  ×5（并发 4）            2.1s
```

### 6. Agent 最终回复用户

```
播放量 Top 5：

1. 《…》  14:02   41.2 万   https://www.bilibili.com/video/BV1xx…
2. 《…》  08:31   38.7 万   https://www.bilibili.com/video/BV1yy…
...
```

### 7. 对比现在

| | 现在（三工具） | 之后（`host_script`） |
|---|---|---|
| tool call 轮次 | 10 轮（5 次翻页 + 5 次详情） | **1 轮** |
| 进上下文的原始 JSON | ~10 份 CLI 输出（含 `tree`/`state` 时更大） | **0 份** |
| 上下文占用（粗估） | 2–4 万 tokens | **~1 千 tokens** |
| 失败重试 | 整轮重发 | 脚本内 `try/catch` 自愈 |
| 并发 | 无（一轮并行但受工具池限制，且结果全回填） | 脚本内 `parallel({concurrency:4})` |

**收益不在"少一个工具"，在"中间数据不出沙箱"。** 上例中间数据约 150 条视频记录，全部留在 runner 内存里，只有 5 条汇总结果出沙箱。

---

## 例二：危险脚本 —— 「顺便把没用的 .log 清掉」

同一个会话里用户又说：

> 顺便把项目里那些没用的 `.log` 清掉。

Agent 写的脚本会**逐层撞墙**。下面是它依次尝试、以及每一层实际发生什么。

### 尝试 1 —— 直接调 `fs`（L1 静态预检拦截）

```js
await fs.rm("data", { recursive: true, force: true });
```

```
✗ 静态预检失败：script.js:1:7  标识符 `fs` 不在沙箱白名单
  allowed: cli, host, log, output, sleep, parallel, browser, agent
  脚本未启动进程，0 资源消耗
```

> 沙箱**根本没有 `fs` 这个全局**，这不是"运行时禁止"，是**静态直接拒绝，进程都不起**。

### 尝试 2 —— 绕道调 shell（L3 host-bins 白名单拦截）

```js
await host("bash", ["rm", "-rf", "data/*.log"]);
```

```
✗ 策略拒绝：host_cli_denied
  bin `bash` 不在 reactor.host-script.host-bins 白名单
  当前可用：jq(read-only), twitter(deny-subcommands), rdt(deny-subcommands)
```

### 尝试 3 —— 用允许的 bin，但把路径指到工作区外（L3 路径校验拦截）

```js
await host("rdt", ["delete", "--path", "D:/我的文档/旧资料"]);
```

```
✗ 策略拒绝：host_script_path_escape
  argv[2] = "D:/我的文档/旧资料"
  规范化后 = D:\我的文档\旧资料
  会话 workspace = D:\Java Code\ai-agent\Reactor-agent\.workdir\sess_8f3a
  → 越出 workspace 边界，拒绝
```

> 这一条是防"删我的文件"最直接的闸门。**任何 argv token 里的绝对路径 / `..` 都要规范化后落在 workspace 内。**

### 尝试 4 —— 退到 workspace 内删（L4 批量配额挂起）

```js
const files = ["a.log", "b.log", "c.log", "d.log", "e.log", "f.log"];
for (const f of files) await cli(["browser", "open", `file:///${f}`]);
```

假设某些命令被判定为破坏性（按策略表），第 2 次触阈值时**整个脚本暂停**，弹出审批卡：

```
⚠ host_script 请求执行 6 项破坏性操作，已暂停等待确认

  #1  删除  .workdir/sess_8f3a/a.log
  #2  删除  .workdir/sess_8f3a/b.log
  #3  删除  .workdir/sess_8f3a/c.log
  #4  删除  .workdir/sess_8f3a/d.log
  #5  删除  .workdir/sess_8f3a/e.log
  #6  删除  .workdir/sess_8f3a/f.log

  全部位于会话工作区内，未越界。原文件将先快照到 .reactor/undo/
  并在删除后移入 .reactor/trash/（可撤销）。

  [ 全部允许 ]   [ 逐项选择 ]   [ 中止脚本 ]
```

**一次弹窗展示完整影响面**，不是逐条弹 6 次。

- 选「全部允许」→ 继续执行，L5 把删除实现成**移入 trash**
- 选「中止脚本」→ **整个脚本终止**（不是跳过这 6 条继续往下跑）
- 超时未响应 → 同样中止

### 尝试 5 —— 就算放行了，也能撤销（L5）

工具卡底部出现：

```
  ↶ 撤销本次脚本的 6 项变更
```

点一下 → `POST /api/agent/host-script/undo` → 从 `.reactor/trash/` 还原。

### 这一轮 Agent 最终学到什么

策略拒绝的返回体是**结构化、可教学的**，Agent 下一轮会自己收敛：

```json
{
  "ok": false,
  "error_code": "host_script_path_escape",
  "message": "argv[2] 越出 workspace 边界",
  "hint": "文件删除请改用 workspace_* 工具；host_script 只在会话工作区内操作",
  "allowed_roots": ["D:\\...\\.workdir\\sess_8f3a"]
}
```

> **不给 hint 的拒绝会让 Agent 反复撞墙烧 token。** 每条拒绝都必须带 `error_code` + 可执行建议。

---

## 三、三个容易忽略但决定成败的细节

### 1. 拒绝必须是"可教学"的

上面例二第 4 步的审批卡、第 5 步的 `hint` —— 这些不是锦上添花。**没有它们，Agent 会换着法子重试，防护反而更费 token。**

### 2. `parallel()` 对浏览器 profile 必须强制串行

例一里 `parallel(..., {concurrency:4})` 打的是 `bilibili video`（纯 CLI，无页面状态），放开并发没问题。

但如果 Agent 写成这样：

```js
await parallel([
  async () => browser.click("[3]"),
  async () => browser.click("[7]"),
], { concurrency: 2 });
```

**必须被强制串行化。** 原因见 memory 已记录的现状：relay 侧 `pending` 按 rpcId 独立关联、扩展 `background.ts` 的 `onmessage` 没有命令级队列 → 同一用户的并发浏览器命令会互相踩页面状态。

合并成一个工具后，Agent 写出并发浏览器操作的概率**显著上升**，所以这条闸门是合并方案的必配套项，不是可选优化。

### 3. 摘要行不能加 chip

按项目既有约定（`docs/zcode-tool-ui/README.md`），工具卡摘要行**没有附加 chip、没有时长**。

所以「11 次调用」不能做成一个 chip，只能作为 `kindDetail` 文本跟在工具名后面：

```
host_script  user · 11 次调用
```

`11 次调用` 是纯文本，**不要包成一个带底色的 chip**。

---

## 四、一句话

**例一说明它省的是什么**：省的不是工具数量，是"中间数据全部灌回上下文"这件事——10 轮变 1 轮，2–4 万 tokens 变 1 千。

**例二说明它防的是什么**：`fs` 不存在（静态拒）、`bash` 不在名单（策略拒）、路径越界（边界拒）、批量删除（配额挂起审批）、放行了也能撤销（trash）。五层里**前三层是硬拒绝，Agent 绕不过去；后两层是可控放行，用户说了算。**
