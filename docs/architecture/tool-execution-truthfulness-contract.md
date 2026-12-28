---
title: 工具执行事实真实性判定契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-28
verified_commit: 86e17304
scope: tool failure signals and execution ledger truthfulness
source_zread:
supersedes:
superseded_by:
---

# 工具执行事实真实性判定契约

## 它解决什么问题

说明工具结果中的哪些信号会把本次工具调用判定为失败，以及为什么正文里出现裸数字 `403` 不能污染 Execution Ledger 的成功事实。

## 当前系统怎么做

`ToolExecutionPipeline.normalizeToolResultPayload` 在生成 `ToolResultPayload` 时调用 `toolFailureSignal`。返回非 null 时，`failed=true` 并写入 `errorMsg`，后续按失败事实写入账本。

硬失败信号包括：顶层 `ok=false`、顶层 `status=403`、明确 HTTP 403、`403 Forbidden`、`403 + Access Denied`、`MCP_COOLDOWN:` 开头、连接失败、`pytest` 未执行。

判定区分顶层与嵌套：Map 递归时只有最外层 `status=403` 代表本次调用；抓网页/搜索结果内部的 `status=403` 是数据，不判定本次工具失败。但如果嵌套体明确 `ok=false`，仍按硬失败处理。

`web_search`（旧名 `WebSearch` 仅作入口 alias）使用工具名感知的窄判定：只检查顶层 `ok`、`status` 和 `error` / `errorMsg` / `error_message`，不递归扫描 `hits[].title/snippet/url` 或 `summary`。因此搜索结果正文包含 `HTTP 403`、`403 Forbidden` 时，成功搜索仍保持成功；真实 provider 失败由 `WebSearchTool` 返回的失败 payload 表达。

`exec_command` / `write_stdin` 使用工具名感知的 shell 窄判定：非零退出码是命令的业务结果（断言失败、grep 无命中、测试红），不是工具失败。`ShellToolSupport` 的 `ok` 只表示执行通道成功——命令正常退出（任意退出码）、tty 命令 done（任意 `command_exit_code`）、运行中都为 `ok=true`，退出码经 `exit_code` / `command_exit_code` 交给模型判断，模型观察仍含全文输出与退出码。历史行 `ok=false` 但带已知退出码时，管线不升级账本失败、不写 `errorMsg`；命令输出是数据，输出里的 `connection failed` / HTTP 403 文案不判失败。通道失败仍判失败：超时被杀（`timed_out`）、工作区同步失败（`sync_warning`）、会话 `lost` / `terminated`、退出码未知。后台 shell 任务同口径：非零退出码按完成结算、无 `errorMsg`，退出码以 `[exit_code: N]` 附在输出尾部保留给模型通知；`lost` / 超时 / 退出码缺失仍失败，`terminated` 仍停止。

`code_execution` 与 shell 同口径：用户代码非零退出（断言失败、运行时异常、语法错误，`error_type=runtime/syntax`）是业务结果，不是工具失败。`CodeExecutionTool` 的 `ok` 只表示执行通道成功，退出码经 `exit_code` 交给模型，模型观察仍含 stdout/stderr 与退出码，业务 payload 不带 `error` 键；管线做工具名感知顶层窄判定，历史 `ok=false` 带已知退出码不升级账本失败，traceback 文案不当失败信号。通道失败仍判失败：超时、权限拒绝（`error_type=permission`）、技能不存在、工作区同步冲突、边车内部错误/崩溃、参数或绑定错误、无退出码证据的 `ok=false`。前端工具卡中性展示「退出码 N」，详情保留 stdout/stderr。

`WebFetch` / `web_fetch` 同样使用工具名感知的顶层窄判定：只检查顶层 `ok`、`status` 和 `error` / `errorMsg` / `error_message`，不递归扫描正文 `content` 和 `metadata`。cute-tool 直连下载返回 403 或连接失败后，由 Exa / Firecrawl 等 Reader 回退成功时，顶层仍是 `ok=true`、`status=200` 且正文非空，`metadata.originalError` 只保留直连失败的诊断信息，不把本次调用判为失败；真实抓取失败由 `WebFetchTool` 返回的失败 payload 表达。

HTTP 403 使用窄规则：`HTTP/1.1 403`、`HTTP 403`、`status:403`、`403 Forbidden`、`403 + Access Denied`。小数、行号、计数器、hash、`meta:403`、页面标题 `# 403` 都不是 HTTP 403。

顶层 `ok=false` 归一化时，错误信息会附上 `error` / `errorMsg` / `message` / `stderr` 的摘要，而不是只写固定 `tool result ok=false`。若摘要中的 `FileNotFoundError` 指向 `/tmp`，会追加提示：`/tmp` 不是持久目录，需要跨调用保留的文件应写入 `/home/user/workspace`。

## 模块边界

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java`
- `docs/architecture/data-model.md`
- `docs/architecture/runtime/ledger-write.md`

## 主调用链

1. 工具执行结束，产生 String、Map 或其它结构。
2. Pipeline 序列化 LLM observation，同时调用 `toolFailureSignal`。
3. 命中硬失败信号时写 `failed=true` 和 `errorMsg`。
4. Execution Ledger 按归一化后的结果写工具成功/失败事实。
5. 前端和回放消费同一份事实，不重新从正文猜状态。

## 数据流 / 状态流

判定的输入是原始工具结果和序列化文本，输出只影响 `ToolResultPayload.failed/errorMsg`。它不应该改写工具正文，也不应该改变 artifact 引用。

## 关键不变量

- 不能把裸数字 `403` 当作 HTTP 403。
- 不能把嵌套 payload 的 `status=403` 当作当前工具失败。
- `web_search` 的命中标题、摘要、URL 和 summary 属于搜索结果内容，不能作为本次调用失败信号。
- WebFetch 的正文和 `metadata.originalError`（直连失败后 Reader 回退成功的诊断）属于工具数据，不能作为本次调用失败信号。
- 顶层 `ok=false` 和显式失败文本即使 `status=SUCCESS` 也必须判失败（shell 工具除外：已知退出码的业务结果不判失败，见上）。
- shell 非零退出码不能写成账本失败或 `errorMsg`；超时、同步失败、lost/terminated、退出码未知不能洗成成功。
- `status=SUCCESS` 不能洗白正文中的明确失败信号。
- 失败 `errorMsg` 应保留可执行诊断摘要，不能退化成不可定位的固定文案。
- 失败判定必须稳定可测试，不能依赖模型二次解释。

## 已知偏差

- 历史计划 `docs/plans/archive/2026-11/2026-11-23-tool-layer-false-failure-and-reload-guard-plan.md` 是线索；本文是稳定契约。

## 相关决策

- 失败事实在工具归一化层决定，避免 ledger、replay、UI 各自解释正文。
- 403 判定采用窄正则与顶层字段边界，宁可少判，不误伤成功结果。
- `web_search` 与 `web_fetch` 失败判定按工具名隔离、只做顶层检查；普通工具仍保留深递归扫描以捕获正文中的明确失败。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionPipeline.java`
- 保护测试：
  - `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/agent/ToolExecutionTruthfulnessTest.java`
- 修改检查清单：
  - 是否扩大 403 判定到裸数字？
  - 是否改变顶层/嵌套边界？
  - 是否把 `web_search` 命中内容当成调用状态？
  - 是否把 WebFetch 正文或 `metadata.originalError` 当成调用状态？
- 是否把 shell 非零退出码或命令输出文案当成工具失败？模型观察是否仍含退出码？
  - 是否给失败结果保留了诊断摘要和 `/tmp` 持久化提示？
  - 是否改变 leder 写入的 failed 事实？
  - 是否补充失败信号测试矩阵？
