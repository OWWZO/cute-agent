# Implementation Plan: Hermes-Style Full Context Compaction

**Branch**: `024-hermes-full-compact` | **Date**: `2026-08-31` | **Spec**: [spec.md](./spec.md)  
**Input**: Feature specification from `/specs/024-hermes-full-compact/spec.md`

## Summary

将 Reactor-agent 的 **全量 LLM 上下文压缩**对齐 Hermes 全量压缩：结构化 checkpoint 提示词、首压 protected head + 衰减、按 `threshold * ratio` 选尾并强制保留最新可行动 user / 可见 assistant、迭代更新旧摘要、Historical Task 确定性 grounding、handoff 角色动态选择或 merge-into-tail、瞬时失败/熔断时本地 fallback、永久鉴权/配额失败 abort 不改写。  
**明确不做**：microcompact 优化、压缩前 tool-result prune、默认 session-memory「旧摘要+新尾静默丢 middle」。  
Execution Ledger 不变；只改 working-memory 投影与压缩审计策略枚举。

## Technical Context

**Language/Version**: Java 17（仅后端 Maven 多模块主链路；本期不改 `ui/`、`reactor-tool/`、`reactor-client/`）  
**Primary Dependencies**: Spring Boot 3.4.3、Spring AI 1.1.4、MyBatis / MyBatis-Plus 3.5.14、MySQL 8、OkHttp SSE、现有 `SessionWorkingMemoryService` / `SessionContextCompactionService` / `WorkingMemoryCompactor` / `CompactionPrompt` / `CompactionBudget` / LTM pre-compact hooks / Execution Ledger  
**Storage**: 复用 `ai_agent_working_memory_turn` / `ai_agent_working_memory_message` / `ai_agent_working_memory_compaction`；**不新增表、不改 ledger 核心表语义**  
**Testing**: `mvn test -pl Reactor-agent-app -Dtest=WorkingMemoryCompactorTest,...` + domain/app 压缩相关回归  
**Target Platform**: Spring Boot 后端 Agent 主链路（请求入口压缩 + mid-run step 前压缩）  
**Project Type**: Maven multi-module brownfield backend feature  
**Performance Goals**: 摘要调用业务超时 120s；超时/瞬时失败走本地 fallback；永久失败 abort；熔断打开跳过 LLM 直接 fallback；压缩不得阻塞超过既有主链路可接受范围以外的额外同步成本（除摘要调用本身）  
**Constraints**: DDD 边界；ledger 唯一事实源；子 Agent scope 不 flush 主 LTM；tool-pair 不可拆；密钥仅提示词约束（本期不做确定性扫描）；不写「对齐 Hermes」类注释  
**Scale/Scope**: `Reactor-agent-domain`（prompt/compactor/budget）、`Reactor-agent-infrastructure`（`SessionContextCompactionServiceImpl` 编排）、`Reactor-agent-app`（yml + 测试）；入口策略 / BaseAgent 通常只复用同一服务

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

- [x] 变更遵守分层：压缩规则与提示词在 `domain`；编排/LLM 调用/持久化审计在 `infrastructure`；配置与测试在 `app`
- [x] 优先复用现有 compaction 服务、working memory 投影、LTM pre-compact hooks、drop-oldest、审计表
- [x] 关键点均有验证：切窗/锚点/grounding/角色与 merge/fallback/abort/审计策略单测 + 配置默认值回归
- [x] 外部摘要失败、超时、熔断、永久失败均有明确降级与可观测策略枚举
- [x] 复杂度来自 Hermes 全量压缩正确性；已拒绝「只换提示词」或「继续 session-memory 静默丢 middle」（见 Complexity Tracking）

Phase 1 设计复核：仍然通过。

## Project Structure

### Documentation (this feature)

```text
specs/024-hermes-full-compact/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── compaction-handoff-contract.md
│   ├── compaction-windowing-contract.md
│   └── compaction-outcome-contract.md
└── tasks.md             # /speckit.tasks 生成（本命令不创建）
```

### Source Code (repository root)

```text
Reactor-agent-domain/
└── src/main/java/org/wwz/ai/domain/agent/memory/
    ├── CompactionPrompt.java          # 结构化提示词 / wrap / 清洗 / grounding helpers
    ├── WorkingMemoryCompactor.java    # head/tail/锚点/角色/merge/fallback/识别
    └── CompactionBudget.java          # ratio / protect-first-n / 序列化限额等

Reactor-agent-infrastructure/
└── src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/
    └── SessionContextCompactionServiceImpl.java  # fullCompact 编排、超时、熔断、策略审计

Reactor-agent-app/
├── src/main/resources/application.yml
└── src/test/java/org/wwz/ai/test/domain/
    └── WorkingMemoryCompactorTest.java (+ 新测)
```

**Structure Decision**: 不新增 Maven 模块。全量压缩继续落在既有 memory 子域 + compaction 服务；不引入第二账本，不改 UI/Python。

## Module Impact Matrix

| Module | Change Type | Why It Is Needed |
|--------|-------------|------------------|
| `Reactor-agent-domain` | modify | Hermes 风格提示词、切窗、注入、grounding、fallback 规则 |
| `Reactor-agent-infrastructure` | modify | fullCompact 编排：迭代更新、120s 超时、永久失败 abort、熔断→fallback、策略枚举 |
| `Reactor-agent-app` | modify | compaction 配置默认值；单测/回归 |
| `Reactor-agent-case` | none/minimal | 已调用 `applyIfNeeded`；通常无需改 |
| `Reactor-agent-domain` `BaseAgent` | none/minimal | mid-run 已调同一服务；仅当状态替换契约变化时微调 |
| `ui` / `reactor-tool` / `reactor-client` | none | Out of Scope |

## Layer Boundary Notes

- `domain/agent/memory`：纯规则——提示词文本、切窗算法、摘要识别、角色/merge、Historical Task grounding、本地 fallback 文本拼装
- `infrastructure`：调用摘要 LLM、超时/异常分类、熔断计数、投影持久化、审计写入；不把 Hermes 提示词硬编码散落在服务里
- `app`：`autobots.autoagent.compaction.*` 配置与测试
- Working memory 可写；Execution Ledger 只读不改
- session-memory 快路径代码可保留但默认关闭，不得作为生产主路径

## Data / Config / Contract Changes

- **Database**: N/A（无新表/列）。继续写 `ai_agent_working_memory_*` 投影与 `ai_agent_working_memory_compaction.strategy`
- **Config**（`application.yml`）:
  - `session-memory-enabled: false`（默认）
  - `summary-target-ratio: 0.20`
  - `protect-first-n: 3`
  - `protect-last-n: 8`
  - `content-max-chars: 6000` / `content-head-chars: 4000` / `content-tail-chars: 1500`
  - `summary-input-max-chars: 160000`
  - `summarizer-timeout-seconds: 120`
  - 保留：`enabled` / `llm-enabled` / `micro-enabled` / `mid-run-enabled` / `buffer-tokens` / `max-output-reserve` / audit 开关
  - `keep-min-tokens` 等可保留给 drop-oldest 兼容，不再驱动 full-compact 选尾
- **Contract**: 内部 handoff 文本契约、切窗契约、outcome 策略枚举（见 `contracts/`）；无新增对外 HTTP API
- **Compatibility**:
  - 识别旧 continuation 前缀与新 `[CONTEXT COMPACTION — REFERENCE ONLY]` 前缀
  - 关闭 compaction / 未超阈值行为与现网一致
  - microcompact 路径保持不动

## Verification Plan

- **Java**:
  - `WorkingMemoryCompactorTest`：首压/迭代识别、ratio 选尾、强制 user/assistant 锚点、head 保护与衰减、角色选择与 merge、Historical Task grounding、本地 fallback、旧前缀兼容
  - `CompactionPrompt` 相关断言：结构化 sections、prefix/END marker、清洗
  - `SessionContextCompactionService` 聚焦测（可新建）：120s 超时→fallback；永久失败→`abort-unchanged`；熔断打开→`local-fallback`；成功→`full-llm`；仍超限→`drop-oldest`
  - 回归既有 working memory / mid-run compact 测试
- **UI**: N/A
- **Python**: N/A
- **Manual**: 长会话触发入口/中途压缩；确认下一轮 hydrate 为 handoff+tail；ledger 回放完整；审计 strategy 四选一可查

## Complexity Tracking

| Violation / Complexity | Why Needed | Simpler Alternative Rejected Because |
|------------------------|------------|-------------------------------------|
| Protected head + ratio tail + forced anchors | 防止首轮目标化石化与当前任务/最后可见回复丢失 | 仅 keep-min/max tokens：仍会吃掉最新 user/assistant |
| Dynamic role / merge-into-tail | 避免严格交替校验毒化会话 | 固定 USER 注入：部分 provider 模板会拒绝 |
| Iterative LLM update（关闭 SM 快路径） | 避免静默丢 middle | session-memory 复用旧摘要：与 Spec US2/FR-005 冲突 |
| Local fallback + permanent abort 分叉 | 兼顾可用性与不可恢复失败安全 | 一律 drop-oldest：丢失连续性；一律 fallback：配额失败仍改写不安全 |

## Implementation Phases (for tasks decomposition)

1. **Foundational**: `CompactionBudget` 新字段 + yml 默认值；摘要识别兼容新旧前缀；关闭 session-memory 默认主路径
2. **US1**: `CompactionPrompt` 结构化模板 + handoff wrap（prefix/END）+ fullCompact 首压路径
3. **US2**: 迭代更新提示与 previous-summary 合并；禁止默认 SM 静默丢 middle
4. **US3**: protected head / ratio tail / 强制锚点 / tool-pair 对齐
5. **US4**: 瞬时失败与熔断 → local-fallback；永久失败 → abort-unchanged；120s 超时；仍超限 drop-oldest；审计四策略
6. **US5**: Historical Task grounding + 动态角色 / merge-into-tail
7. **Polish**: 序列化限额、旧前缀兼容、回归与 quickstart 验收
