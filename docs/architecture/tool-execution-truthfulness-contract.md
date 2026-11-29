---
title: 工具执行事实真实性判定契约
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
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

HTTP 403 使用窄规则：`HTTP/1.1 403`、`HTTP 403`、`status:403`、`403 Forbidden`、`403 + Access Denied`。小数、行号、计数器、hash、`meta:403`、页面标题 `# 403` 都不是 HTTP 403。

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
- 顶层 `ok=false` 和显式失败文本即使 `status=SUCCESS` 也必须判失败。
- `status=SUCCESS` 不能洗白正文中的明确失败信号。
- 失败判定必须稳定可测试，不能依赖模型二次解释。

## 已知偏差

- 历史计划 `docs/plans/active/2026-11-23-tool-layer-false-failure-and-reload-guard-plan.md` 是线索；本文是稳定契约。

## 相关决策

- 失败事实在工具归一化层决定，避免 ledger、replay、UI 各自解释正文。
- 403 判定采用窄正则与顶层字段边界，宁可少判，不误伤成功结果。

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
  - 是否改变 leder 写入的 failed 事实？
  - 是否补充失败信号测试矩阵？
