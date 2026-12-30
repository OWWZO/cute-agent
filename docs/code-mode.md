# Code Mode（GraalJS 同 JVM JS 执行）

Agent 通过 `code_mode` 工具写一段 JavaScript，在当前 Java 进程内编排
`browser` / `host` / `workspace`，用于需要循环、条件、中间聚合或多文件读写的任务。

完整实现计划与验收标准见仓库根目录 `GRAALJS_CODE_MODE_PLAN.md`。

## 1. 能力边界

`CodeModeContext` 只有四个成员：

```text
CodeModeContext
  ├── browser    → browser.command({ args, timeoutMs })
  ├── host       → host.exec({ tool, args, timeoutMs })
  ├── workspace  → readText / readBytes / readCsv / writeText / writeBytes / writeCsv / readMany / writeMany / readChunk / writeChunk / commitWrite
  └── input      → 调用方传入的 JSON 对象
```

脚本入口固定为 `async function main({ browser, host, workspace, input })`。

内部命令失败不会抛异常、不会中断脚本，也不会让本次调用判失败；失败会记在结果的
`failed_calls` / `failures` 里。需要“必须成功”时，脚本自己检查 `!r.ok` 后 `throw`。

**明确不支持**：`agentBrowser`、`require`、`import`、ES Module、`process`、
`Java.type`、`Packages`、`Polyglot.import`、文件系统 API、网络客户端、子进程、环境变量。
本期也只有 JavaScript 一种语言。

前端工具卡把 `code_mode` 显示为 `Code Mode`；它与 `code_execution` 共用 execute 卡渲染，
但两者不是同一个工具，标签必须区分。

## 2. 工具参数

```json
{
  "source": "可选，JavaScript 源码",
  "workspaceFile": "可选，workspace 内的 .js 脚本，只允许 scripts/ 或 jobs/",
  "inputs": {},
  "timeoutMs": 180000
}
```

`source` 与 `workspaceFile` 必须二选一。

## 3. 配置

配置前缀 `cute.code-mode`，**默认关闭**。

```yaml
cute:
  code-mode:
    enabled: false
    default-timeout-ms: 180000
    max-timeout-ms: 540000
    max-source-chars: 262144
    max-output-chars: 1048576
    max-tool-calls: 100
    max-total-memory-bytes: 8589934592
    max-heap-used-ratio: 0.6
    heap-check-interval-ms: 100
    heap-trip-cooldown-ms: 30000
    workspace:
      max-read-bytes: 314572800
      max-write-bytes: 314572800
      max-csv-rows: 100000
      max-csv-columns: 200
      allowed-script-prefixes: [scripts/, jobs/]
      allowed-output-prefixes: [outputs/, artifacts/]
```

| 键 | 含义 |
|---|---|
| `enabled` | 总开关。关闭时 `code_mode` 不注册，执行器也不创建 |
| `default-timeout-ms` | 未传 `timeoutMs` 时的默认整体超时 |
| `max-timeout-ms` | `timeoutMs` 的上限，超过按上限收敛 |
| `max-source-chars` | `source` 与脚本文件读出的源码长度上限 |
| `max-output-chars` | `main` 返回值序列化后的长度上限 |
| `max-tool-calls` | 单次执行内 browser/host/workspace 调用总次数上限 |
| `max-total-memory-bytes` | 单次执行累计写入字节预算（落盘吞吐护栏，默认 8GiB） |
| `max-heap-used-ratio` | JVM `Runtime.maxMemory()` 的堆水位比例；超过后熔断当前 Context |
| `heap-check-interval-ms` | 执行期间采样堆水位的周期 |
| `heap-trip-cooldown-ms` | 熔断后进程级拒绝新执行的冷却时长 |
| `workspace.max-read-bytes` / `max-write-bytes` | 单文件读写字节上限（默认 300MiB，分片 API） |
| `workspace.max-csv-rows` / `max-csv-columns` | CSV 行列上限 |
| `workspace.allowed-script-prefixes` | `workspaceFile` 允许的目录前缀 |

超限一律返回结构化错误，不静默截断。

### 大文件分片读写（单文件上限 300MiB）

JS API 必须传 string，整串驻留 300MiB 会同时打穿 JS/Java/Python 三侧内存，
所以整串与分片两档：

- 整串 API（`readText/readBytes/readMany/writeText/writeBytes/writeMany/writeCsv`）
  单文件上限 32MiB，超限报 `CODE_MODE_FILE_TOO_LARGE` 并指路分片 API；
  `readMany` 一次总字节上限 128MiB。JS→Java 字符串转换上限 64Mi 字符，
  覆盖整串上限的文本与 Base64，超过报 `CODE_MODE_OUTPUT_TOO_LARGE`。
- `readChunk({path, offset, maxBytes, encoding})`：单片上限 8MiB，
  返回 `{bytes, nextOffset, eof, size, content|base64}`，循环
  `offset=nextOffset` 直到 `eof`。Home 读协议单次 16MiB 上限不变，
  一片一次协议调用；文本片边界可能切在多字节字符中间，
  二进制/精确字节用 `encoding:"base64"`。
- `writeChunk({path, content|base64, offset})`：单片上限 8MiB，
  `offset` 必须等于已写字节数（顺序追加，省略=追加），逐片落 spool
  临时文件并增量算哈希；`commitWrite({path})` 流式落盘登记，
  不提交则执行结束自动 flush，执行失败丢弃 spool。
  累计超过 `max-write-bytes`（默认 300MiB）显式报错且已写部分不变。
- 内存画像：分片路径每侧只驻留单片量级（JS 字符串 ≤约 11M 字符、
  Java 单片 byte[] + 64KiB 缓冲、Python 单片响应/staging 流式落盘），
  文件本体在 spool/staging 磁盘上；代价是 Java 临时目录与 Python
  staging 各需一份文件大小的磁盘空间。

### 堆水位熔断与进程级冷却（运行时）

`CodeModeHeapGuard` 是进程级单例，不是单次执行对象。执行器在 `GraalJsCodeModeExecutor` 中
先检查是否处于冷却期；若 `coolingDown(heapTripCooldownMs)` 为真，新请求直接返回
`CODE_MODE_MEMORY_LIMIT`，并在错误信息里带上剩余冷却毫秒数。

执行开始后，`heapGuard.watch(context, properties)` 按 `heapCheckIntervalMs` 周期采样 JVM 堆：

- 阈值是 `Runtime.getRuntime().maxMemory() × min(maxHeapUsedRatio, 1)`。
- 超过阈值时调用 `context.close(true)` 取消当前 GraalJS Context，并把这次 watch 标记为 tripped。
- 执行器发现 `heapWatch.tripped()` 后返回 `CODE_MODE_MEMORY_LIMIT`，不再把它误报成普通运行时错误。
- 一次熔断后，整个 Java 进程内的后续 `code_mode` 调用会被冷却窗口拒绝，直到冷却结束；
  这不是按用户、按会话或按工具调用隔离的状态。
- `maxHeapUsedRatio <= 0` 时不启动堆水位采样；测试通过 `CodeModeHeapGuard.shared().reset()` 清理冷却状态。

默认值是 `0.6 / 100ms / 30000ms`。排障时要同时看错误码、剩余冷却时间和应用日志；
看到 `CODE_MODE_MEMORY_LIMIT` 不一定代表脚本自己累计写入超限，也可能是进程级堆水位刚刚触发过熔断。

### 部署

**开关之外还有一个必改项**：PlanSolve 主 Agent 的工具池由
`autobots.autoagent.plan-solve-main-tool-list` 白名单过滤
（`AgentToolCollectionFactory.filterForPlanSolveMain`），
只打开 `code-mode.enabled` 而不把 `code_mode` 加进白名单，主 Agent 依然调用不到。
该白名单的稳定口径以 `application.yml`、`application-prod.yml`、配置类 `CuteConfig` 和环境变量为准；旧名 `ReactorConfig` 在当前代码中已不存在。

- 当前被 Git 跟踪的 yml 包括 `application-prod.yml`、`application-eval.yml` 与默认 `application.yml`，配置口径以这些文件和配置类为准。
  `application-dev.yml` / `application-test.yml` 本地可能存在但未跟踪，不作为稳定证据源；prod 入库版本若关闭，上线前需显式打开。
- 打开方式：改 yml，或用环境变量覆盖
  （Spring relaxed binding，以 `CUTE_CODEMODE_*` 为准，如 `CUTE_CODEMODE_ENABLED=true`、
  `CUTE_CODEMODE_MAXTIMEOUTMS=300000`）。
- 不需要新增容器、端口或外部服务：GraalJS 与 Java 同进程，无 IPC、无 Node 依赖。
- 当前仓库目录是 `Cute-agent-infrastructure`，domain 只依赖 `CodeModeExecutorPort`；旧 Maven 坐标 `cn.bugstack.ai.Reactor-agent-infrastructure` 是历史漂移，不能当当前路径真相源。

## 4. 安全边界（重要）

本期是**受控内部 Agent 的同 JVM 执行模式，不是强安全沙箱**。

已做的限制：

- GraalJS Context 从最小权限创建：`HostAccess.NONE`、禁 Java 类查找 / 宿主类加载 /
  建线程 / 建进程 / Native / Polyglot / 环境变量 / 文件 IO。
- 能力只经 `ProxyObject` / `ProxyExecutable` 暴露，不把 Java 对象放进 JS。
- browser 复用 `BrowserTool`：用户身份、Relay 在线检查、OpenCLI 参数重写、
  Secret 注入、敏感参数脱敏、超时、输出上限一致。
- bsk 命令面下，一次 Code Mode 执行复用一个 `bsk serve` 常驻进程：命令仍是
  CLI 白名单命令，不执行任意脚本；会话失效自动回退到单命令执行。
- host 与 `host_cli` 共用 `HostCliPolicy`：白名单、argv、**无 shell**、社交 CLI 只读。
- workspace 只允许会话 workspace 内路径，拒绝 `../` 与宿主绝对路径，
  解析后复查 realPath 防符号链接逃逸；写入走临时文件 + 原子替换。
- 同一用户的 browser 命令串行（Relay 无命令级队列）。

**不能保证**：恶意脚本永不耗尽 CPU、死循环一定能立刻停止、引擎漏洞不影响主进程、
内存消耗被完全隔离。若将来需要抵御恶意租户代码，应增加独立 Runner JVM 或容器，
本期不实现。

## 5. 错误码

```text
CODE_MODE_INVALID_ARGUMENT         参数类型或互斥关系不合法
CODE_MODE_INVALID_SOURCE           源码为空/过大/没有 main(context)/语法错误
CODE_MODE_WORKSPACE_FILE_NOT_FOUND 脚本或目标文件不存在
CODE_MODE_WORKSPACE_FILE_DENIED    脚本路径不在 scripts/ 或 jobs/
CODE_MODE_TIMEOUT                  整体超时
CODE_MODE_CANCELLED                用户停止本轮对话
CODE_MODE_OUTPUT_TOO_LARGE         返回值超过输出上限
CODE_MODE_TOOL_CALL_LIMIT          内部调用次数超限
CODE_MODE_CAPABILITY_DENIED        capability 策略拒绝（非白名单 CLI、越界路径等）
CODE_MODE_CAPABILITY_UNAVAILABLE   依赖未装配（opencli 缺失、浏览器离线等）
CODE_MODE_FILE_CONFLICT            expectedVersion 与实际 hash 不一致
CODE_MODE_FILE_TOO_LARGE           文件或 CSV 超过上限
CODE_MODE_MEMORY_LIMIT             累计写入超过预算
CODE_MODE_RUNTIME_ERROR            脚本运行期异常
```

## 6. Execution Ledger

- 顶层 `code_mode` 调用由现有 `ToolExecutionPipeline` 记录。
- **只记这一行**：内部 `browser.command` / `host.exec` / `workspace.*` 不写子行，
  `code_mode.browser` 这类虚拟工具名已移除。
- 内部命令失败以 `failed_calls` + `failures`（capability / args / error）附在外层
  `tool_result` 里；成功行不占 `error_msg`，避免账本把成功行读成失败行。
- 只记录参数摘要与源码 hash，不写源码全文，不写敏感参数。

### 6.1 失败语义

- 外层 `ok` 只看脚本本身：语法错、脚本抛异常、超时、预算耗尽 → `ok=false`，工具卡红。
- `browser.command` / `host.exec` 返回 `ok:false` 时不抛异常、不改变外层状态，脚本照常往下跑。
- 失败的 argv 和错误进入 `failures`；模型 observation 最多回放 5 条，完整列表留在 `tool_result`。
- flush 逐项冲突同样进入 `failures`（capability `workspace.flush`，args 为路径，
  error 含 `CODE_MODE_FILE_CONFLICT` 与 base/current version），模型 observation 逐项可见。
- 脚本希望“必须成功的命令失败就中止”，自己检查 `!r.ok` 后 `throw`；工具不强制中止。
- 不存在 `allowFailure` 参数：单条失败本来就不改状态，这个开关只会误导。

### 6.2 大输出与 `.cute/observations`

- 结果超过工具上限时，`ToolObservationBudget` 落盘到 `.cute/observations/`；
  observation 只保留 2KB 预览 + 路径。
- E2B 同步跳过所有点目录，`bash` 看不到 `.cute/`；信封会写明用
  `workspace_read({ file_path })` 读。
- `bash` 命令里出现 `.cute/` 或 `.cute\` 时直接返回提示，不请求云端，避免白跑一轮。

## 7. 示例

合并两个 CSV：

```javascript
async function main({ workspace }) {
  const first = await workspace.readCsv({ path: "input/first.csv" });
  const second = await workspace.readCsv({ path: "input/second.csv" });
  const columns = [...new Set([...first.columns, ...second.columns])];
  const rows = [...first.rows, ...second.rows].map(row => {
    const normalized = {};
    for (const column of columns) normalized[column] = row[column] ?? "";
    return normalized;
  });
  return await workspace.writeCsv({ path: "outputs/merged.csv", columns, rows });
}
```

原地修改 CSV（带版本校验）：

```javascript
async function main({ workspace }) {
  const source = await workspace.readCsv({ path: "data/products.csv" });
  const rows = source.rows.map(row => ({ ...row, status: "processed" }));
  return await workspace.writeCsv({
    path: "data/products.csv",
    columns: [...source.columns, "status"],
    rows,
    expectedVersion: source.version
  });
}
```

一键执行 workspace 内已有脚本：

```json
{ "workspaceFile": "scripts/scrape.js", "inputs": { "keyword": "手机" }, "timeoutMs": 180000 }
```

## 8. 测试

```bash
# 注册条件与主 Agent 白名单可见性（防止"打开了但调用不到"回归）
mvn -pl Cute-agent-app -am test -Dtest=AgentToolCollectionFactoryTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false

# 参数校验 / CSV / Host 策略 / workspace 能力 / GraalJS 执行器
mvn -pl Cute-agent-app -am test -Dtest=CodeModeRequestValidatorTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
mvn -pl Cute-agent-app -am test -Dtest=CsvCodecTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
mvn -pl Cute-agent-app -am test -Dtest=HostCliPolicyTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
mvn -pl Cute-agent-app -am test -Dtest=CodeModeWorkspaceCapabilityTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
mvn -pl Cute-agent-app -am test -Dtest=GraalJsCodeModeExecutorTest -DskipTests=false -Dsurefire.failIfNoSpecifiedTests=false
```

必须带 `-am`，否则 app 模块会用到本地仓库里旧的 domain 构件。

## 共享根目录迁移阶段 3（2026-12-29）

- **CLI 桥**：捕获目录为 Home 语义 `.cute/artifacts/<tool>/<captureId>/`，本地只是临时中转；登记上传 Python 即追加一条 `home_change` 日志并删本地中转，`homePath` 是文件身份，不再传 `localPath`，不再发 `emitFileEvent`。bsk `screenshot` 纳入产文件命令（未指定 `--out` 注入捕获目录、已指定尊重路径仍登记），opencli `download` 同理；HostCli diff 只扫当前会话 cwd 子树。
- **直连传输**：附件/Skill 不分大小一律签名票直连 Python，控制与记账过 Java、字节不过 Java、无 Python 回调。前端唯一封装 `uploadFile(file, purpose)` 内部三步：`POST /api/agent/file/transfer/apply` 建 `file_record(pending)` 并签票 → 浏览器 `PUT {transferBase}/v1/home/transfer/upload?ticket=` 直传 staging（500MB 上限、魔数/哈希校验、原子落位）→ `POST /api/agent/file/transfer/confirm` 由 Java 经 Home API 核实哈希后标 `ready`。关页面未确认的 pending 由定时对账补 `ready/expired` 并清 staging 孤儿。Skill zip 在 Python 校验 zip slip/符号链接/压缩炸弹后原子装 `skills/<name>/`；`purpose=skill-parse` 直传解析不安装。旧 multipart 上传与 Skill zip 解析/上传端点已下线。
- **预览契约**：旧 sessionId 公开 URL 已下线。前端相对路径补前缀的唯一前缀是 `/api/agent/workspace/{sessionId}/content?path={homePath}`，该入口要求 preview 票据或登录态，302 到 Python 签名预览 URL；数据里带的 `previewUrl` 是签名 URL，过期经 `POST /api/agent/file/transfer/preview-url` 续签。无票无登录返回 401。
- **file_record / session_state**：`file_record` 管所有用户文件（purpose 区分 attachment/skill/avatar/artifact，服务端生成物直接 `ready`）；已读/CuteUi 目录/技能视图/计划四类会话状态进 `session_state`，装配一条 `loadAll` 查询、轮次结束 upsert，磁盘状态 JSON 与 `.cute/plan.md` 落盘已删，计划以 DB 为准。
- **CodeMode**：六能力走 Home API，单次执行读缓存 + 写缓冲 overlay、成功后批量刷写登记，新增 `readMany({paths})` / `writeMany({files})`；`readCsv` 解析在 Python 只回 rows；`workspaceFile` 源码经 Home API 按需取、按哈希 LRU 缓存。
- **用户技能**：进 Home 归 Python，Java 经 API 读元数据与 `SKILL.md`，`skills_search` / `skill_view` / 提示词索引合并 Home 技能（同名 Home 优先），上传确认后新会话可用。
- **写路径记账**：工具写/edit、CLI 登记、直连落位、CodeMode 刷写各记一条日志；删除进回收站记 delete、重命名记 delete+upsert、外部写由 reconcile 对账记账。
