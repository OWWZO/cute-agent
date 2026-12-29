---
title: 测试契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: Cute-agent-* + ui + cute-tool
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 测试契约

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/WorkingMemoryHydrationTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
- 关键数据表 / 事件字段：测试围绕 Ledger 终态、SSE 游标、Timeline itemId、working memory scope
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
  - `ui/src/conversation/render/ConversationTurnView.test.tsx`
- 根 `pom.xml` 默认 `skip.tests=false`（测试默认执行）；app 模块 `skipTests` 属性默认 `true`，需 `-DskipTests=false` 覆盖。本文列的是保护测试位置，不表示已运行通过。
- 单类排障入口见 `run-junit.sh` 和 `docs/guides/how-to/run-a-single-test.md`。

## 字段 / 契约来源

| 不变量 | 测试文件 / 区域 |
|---|---|
| domain 边界 | `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java` |
| Ledger 写入边界 | `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java` |
| LLM 记账 | `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/AgentExecutionRecorderLlmInvocationGuardTest.java` |
| 工作记忆 hydrate | `Cute-agent-case/src/test/java/org/wwz/ai/test/application/agent/execute/WorkingMemoryHydrationTest.java` |
| Timeline 投影 | `ui/src/conversation/render/ConversationTurnView.test.tsx`、`ui/src/conversation/protocol/rows.test.ts` |
| HITL 恢复 | `ui/src/utils/hitlResumeIntent.test.ts`、`ui/src/components/ChatView/hitlDockFromRows.test.ts` |
| 后台结算 | `Cute-agent-app/src/test/java/org/wwz/ai/test/application/agent/run/SessionInboxWakeAdapterTest.java` |

## 默认值来源

- 测试是否执行取决于各模块构建参数；根 `pom.xml` 的 `skip.tests` 缺省为 `false`，app 模块 `skipTests` 缺省为 `true`。
- 文档检查命令以 `scripts/check-docs.ps1` 为准。

## 影响范围

修改主链路时，必须确认对应不变量仍有测试保护；没有则先补最小复现测试。

## 保护测试

见“不变量到测试映射”。

## 修改检查清单

1. 写出被修改的不变量。
2. 找到对应测试文件。
3. 若测试不存在，补最小复现。
4. 运行目标测试（如果存在），记录结果。
5. 更新本文与相关架构文档。

## 适用范围

本文说明保护 Cute-agent 关键架构不变量的测试区域，不替代各模块的构建脚本。

## 保护测试矩阵

| 不变量 | 保护方式 | 失败含义 |
|---|---|---|
| Mapper 不越 domain 边界 | Mapper XML namespace 扫描与边界测试 | 持久化细节重新渗回领域层 |
| domain 不直接建 HTTP 客户端 | `SpringRuntimeBoundaryTest` | 外部适配器绕过端口 |
| SSE 只在 trigger | 边界测试与包扫描 | 传输层污染 case / domain |
| Ledger 写入经 Repository | `IExecutionLedgerWriteRepository` 相关测试 | 领域服务绕过持久化端口 |
| 工作记忆投影边界 | hydrate / projector 相关测试 | 投影被误当历史事实源 |
| Timeline 身份稳定 | `conversation/render`、`conversation/protocol` 前端测试 | UI 用不稳定 key 导致回放入错 |
| 双协议 fail closed | 031 双协议相关 quickstart 与测试 | Responses 状态跨协议泄漏 |
| 后台任务结算 | BackgroundTask / SessionInbox 相关测试 | 跨 run 结果丢失或重复唤醒 |

## 验证命令

- 命令以 `README.md`、`CLAUDE.md` 和各模块脚本为准。
- 文档检查：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`。
- 当前工作区已核对保护测试文件存在：`SpringRuntimeBoundaryTest`、`WorkingMemoryHydrationTest`、`WorkingMemoryCompactorTest`、`WorkingMemoryMapperBindingTest`、`SessionContextMemoryIntegrationTest`、`ReactExecutionLedgerIntegrationTest`、`AgentExecutionRecorderLlmInvocationGuardTest`、`ExecutionLedgerBoundaryTest`、`LlmInvocationLedgerTest`、`conversation/render/ConversationTurnView.test.tsx`、`conversation/protocol/rows.test.ts`。
- Java 单类直跑：`./run-junit.sh <module> <TestClassFqn>`；它是为根 pom 字面量跳测准备的排障入口，不代表标准 CI 流程。

## 变更规则

新增或修改主链路时，必须同时回答：

1. 这条链路的最脆弱不变量是什么？
2. 哪个测试保护它？
3. 如果测试不存在，是否新增最小复现测试？
4. 是否需要更新 `docs/reference/protocol-contracts.md` 或 `docs/architecture/known-drift.md`？
