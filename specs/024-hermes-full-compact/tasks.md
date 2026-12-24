# Tasks: Hermes-Style Full Context Compaction

**Input**: Design documents from `/specs/024-hermes-full-compact/`  
**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md), [research.md](./research.md), [data-model.md](./data-model.md), [contracts/](./contracts/), [quickstart.md](./quickstart.md)

**Tests**: Spec Independent Test + plan Verification Plan 要求关键路径可回归；任务含对应测试（先写失败断言再实现，或实现后立即补齐并跑通）�? 
**Organization**: Setup �?Foundational �?US1–US5（P1→P3）→ Polish。默认关�?session-memory 快路径；不改 microcompact / tool prune / ledger schema�?
## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、无未完成前置）
- **[Story]**: 仅用户故事阶段使用（US1…US5�?- 描述必须含真实文件路�?
## Path Conventions

- Domain memory: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/`
- Infrastructure: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/`
- App config: `Reactor-agent-app/src/main/resources/application.yml`
- Tests: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/`

---

## Phase 1: Setup (Shared Scaffolding)

**Purpose**: 锁定范围、配置默认值与文档入口

- [X] T001 核对 `specs/024-hermes-full-compact/` 与分�?`024-hermes-full-compact`，确�?Out of Scope（microcompact、tool prune、ui/reactor-tool/reactor-client、ledger schema�?- [X] T002 [P] �?`Reactor-agent-app/src/main/resources/application.yml` �?`autobots.autoagent.compaction.session-memory-enabled` 默认改为 `false`，并预留新键注释位（ratio/head/timeout 等，Foundational 填值）
- [X] T003 [P] �?`specs/024-hermes-full-compact/quickstart.md` 确认验收命令与配置示例与 plan 一�?
---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: Budget/配置绑定、摘要识别兼容、编排入口绕过默�?SM 快路径；完成前不得开�?US 业务闭环

**⚠️ CRITICAL**: 本阶段完成前，不开�?US1–US5 实现

- [X] T004 扩展 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CompactionBudget.java`：新�?`summaryTargetRatio`、`protectFirstN`、`protectLastN`、`contentMaxChars`、`contentHeadChars`、`contentTailChars`、`summaryInputMaxChars`、`summarizerTimeoutSeconds` 及默认�?- [X] T005 �?`Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/SessionContextCompactionServiceImpl.java` 构造器 `@Value` 绑定 T004 新配置，并写�?`CompactionBudget.builder()`
- [X] T006 [P] �?`Reactor-agent-app/src/main/resources/application.yml`（及 `application-dev.yml` / `application-test.yml` 如需）落地：
  - `summary-target-ratio: 0.20`
  - `protect-first-n: 3`
  - `protect-last-n: 8`
  - `content-max-chars: 6000` / `content-head-chars: 4000` / `content-tail-chars: 1500`
  - `summary-input-max-chars: 160000`
  - `summarizer-timeout-seconds: 120`
  - `session-memory-enabled: false`
- [X] T007 更新 `WorkingMemoryCompactor.isCompactSummaryMessage` / `extractSessionNotes`（`Reactor-agent-domain/.../WorkingMemoryCompactor.java`）：识别�?`[CONTEXT COMPACTION �?REFERENCE ONLY]` / END marker / merge delimiter，并兼容�?continuation 前缀；允�?ASSISTANT 角色 handoff
- [X] T008 调整 `SessionContextCompactionServiceImpl.applyIfNeeded`：默认跳�?`trySessionMemoryCompact` 主路径（仅当 `sessionMemoryEnabled=true` 显式开启才走）；超阈值优先进�?full-compact 决策
- [X] T009 [P] �?`Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/WorkingMemoryCompactorTest.java` 增加「新�?handoff 识别」失败先�?回归用例骨架

**Checkpoint**: Budget/配置/识别/SM 绕过就绪，可进入用户故事

---

## Phase 3: User Story 1 - Long conversation continues with faithful handoff (Priority: P1) 🎯 MVP

**Goal**: 超阈值时生成结构�?checkpoint handoff + recent tail；prefix/END 明确 reference-only；下一�?hydrate 用压缩投�? 
**Independent Test**: 超阈值消息列表触�?full compact �?结果含新前缀 handoff + verbatim tail；最�?user ask 仍可行动

### Verification for User Story 1

- [X] T010 [P] [US1] �?`WorkingMemoryCompactorTest.java` 断言 `CompactionPrompt` 输出含结构化 sections �?END marker，且不含强制 `<analysis>/<summary>` 协议
- [X] T011 [P] [US1] �?`WorkingMemoryCompactorTest.java` 覆盖首压：middle 被摘要替换、tail 原样保留、token 低于 threshold

### Implementation for User Story 1

- [X] T012 [US1] 重写 `Reactor-agent-domain/.../CompactionPrompt.java`：Hermes 风格 structured checkpoint 提示词（首压模板）、`wrapSummaryForReinject` 改为 reference-only prefix + END marker；清洗逻辑适配新协议并兼容剥离�?continuation / analysis 残留
- [X] T013 [US1] �?`WorkingMemoryCompactor.java` 增加 middle 序列化辅助（`[USER]/` / `[ASSISTANT]:` / `[TOOL RESULT id]:`，单�?head/tail 截断、图片标记、排�?reasoningContent），对齐 `contracts/compaction-windowing-contract.md`
- [X] T014 [US1] 改�?`SessionContextCompactionServiceImpl.fullCompact`：用序列�?middle + `CompactionPrompt` 首压提示调用内部摘要 LLM；成功后 wrap + `buildPostCompactMessages`；策略记 `full-llm`
- [X] T015 [US1] 保证投影持久化仍走现�?`SessionWorkingMemoryService` INVALID+�?turn 路径；ledger 无写�?- [X] T016 [US1] 跑�?`mvn test -pl Reactor-agent-app -Dtest=WorkingMemoryCompactorTest`

**Checkpoint**: MVP——首�?faithful handoff 可用

---

## Phase 4: User Story 2 - Repeated compaction updates checkpoint (Priority: P1)

**Goal**: 已有 handoff �?iterative LLM 更新；不默认「旧摘要+新尾�?middle�? 
**Independent Test**: 压缩投影后再追加 middle 超阈�?�?�?handoff 含新 middle 信息

### Verification for User Story 2

- [X] T017 [P] [US2] �?`WorkingMemoryCompactorTest.java` 覆盖：previous summary + new middle �?迭代更新输入包含 PREVIOUS SUMMARY �?NEW TURNS
- [X] T018 [P] [US2] 断言 `session-memory-enabled=false` �?`applyIfNeeded` 不选择静默�?middle �?SM 策略（可用服务测�?compactor 契约测）

### Implementation for User Story 2

- [X] T019 [US2] 扩展 `CompactionPrompt.java`：迭代更新提示（PREVIOUS SUMMARY + NEW TURNS TO INCORPORATE + 保留仍相关信息）
- [X] T020 [US2] �?`SessionContextCompactionServiceImpl.fullCompact` 剥离�?handoff �?`previousSummary`，middle 仅含新中间轮；组装时不把�?handoff 原样留在 head
- [X] T021 [US2] 确认显式开�?`session-memory-enabled` 时旧路径仍可编译运行，但不作为默认生产路�?- [X] T022 [US2] 跑�?US2 相关测试

**Checkpoint**: 二次压缩迭代更新，不再静默丢 middle

---

## Phase 5: User Story 3 - Active task and recent visible reply survive windowing (Priority: P2)

**Goal**: protected head（首压）+ ratio 选尾 + 强制最�?user/assistant 锚点  
**Independent Test**: 构造会落在 naive tail 外的最�?user/assistant �?压缩后仍�?verbatim tail；二次压�?head 衰减

### Verification for User Story 3

- [X] T023 [P] [US3] �?`WorkingMemoryCompactorTest.java` 覆盖 `protectFirstN` 首压保留与二次衰�?- [X] T024 [P] [US3] 覆盖 `summaryTargetRatio` 选尾�?.5x 软顶、tool-pair 对齐
- [X] T025 [P] [US3] 覆盖强制保留最新可行动 user 与最新可�?assistant

### Implementation for User Story 3

- [X] T026 [US3] �?`WorkingMemoryCompactor.java` 实现 `protectHeadSize` / `_effectiveProtectFirstN` 语义（对�?`contracts/compaction-windowing-contract.md`�?- [X] T027 [US3] 替换/增强 `findKeepStartIndex` �?ratio 驱动�?`findTailCutByTokens`（保�?drop-oldest 仍可�?keep-min/max 兼容或复用工具函数）
- [X] T028 [US3] 实现 `_ensure_last_user_message_in_tail` / `_ensure_last_assistant_message_in_tail` 等价锚点逻辑（跳�?handoff / 无文�?tool-only assistant�?- [X] T029 [US3] �?`fullCompact` 切窗改为 head+middle+tail；`buildPostCompactMessages` 支持 `head + handoff + tail`
- [X] T030 [US3] 跑�?US3 测试

**Checkpoint**: 当前任务与最后可见回复不再只进不透明摘要

---

## Phase 6: User Story 4 - Compaction usable when summarization fails (Priority: P2)

**Goal**: 瞬时失败/超时/熔断 �?local-fallback；永久失�?�?abort-unchanged；仍超限 �?drop-oldest；审计四策略  
**Independent Test**: mock 摘要失败/超时/永久错误/熔断，断言策略与是否改写投�?
### Verification for User Story 4

- [X] T031 [P] [US4] 新增 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextCompactionOutcomeTest.java`（或等价）：覆盖 `full-llm` / `local-fallback` / `abort-unchanged` / `drop-oldest`
- [X] T032 [P] [US4] 断言 summarizer >120s 视为瞬时失败并走 fallback

### Implementation for User Story 4

- [X] T033 [US4] �?`WorkingMemoryCompactor.java`（或 `CompactionPrompt` 旁）实现确定�?`buildStaticFallbackSummary`（结构化 sections + 本地可恢复锚点）
- [X] T034 [US4] �?`SessionContextCompactionServiceImpl.java` 增加失败分类：permanent �?`abort-unchanged`（不改写、不 fallback、不 drop）；transient/empty/timeout �?fallback
- [X] T035 [US4] 熔断打开时跳�?LLM，直�?`local-fallback`；fallback 后仍 �?threshold �?`dropOldestToFit`
- [X] T036 [US4] 摘要调用施加 `summarizerTimeoutSeconds=120` 业务超时
- [X] T037 [US4] 审计 `recordCompactionEvent`：最�?strategy 四选一；`abort-unchanged` 即使�?persist 也要可观测（对齐 `contracts/compaction-outcome-contract.md`�?- [X] T038 [US4] 跑�?Outcome 测试与既�?drop-oldest 回归

**Checkpoint**: 失败路径可降级且永久失败安全中止

---

## Phase 7: User Story 5 - Provider-safe role-clear handoff injection (Priority: P3)

**Goal**: Historical Task grounding；动态角色或 merge-into-tail  
**Independent Test**: 角色冲突用例�?merge；grounding 覆写 Historical Task 为真实最�?user 原文

### Verification for User Story 5

- [X] T039 [P] [US5] �?`WorkingMemoryCompactorTest.java` 覆盖 `groundHistoricalTaskSnapshot`
- [X] T040 [P] [US5] 覆盖 standalone USER/ASSISTANT 选择�?merge-into-tail 分隔符形态（对齐 `contracts/compaction-handoff-contract.md`�?
### Implementation for User Story 5

- [X] T041 [US5] 实现 `groundHistoricalTaskSnapshot`（含 reverse signal 语义）并接入 fullCompact / fallback 后处�?- [X] T042 [US5] 实现模板可见角色选择�?`_force_user_leading` / �?user 存活强制 USER
- [X] T043 [US5] 实现 merge-into-tail（PRIOR CONTEXT + delimiter + summary + END）；二次压缩可剥�?解包
- [X] T044 [US5] 更新 `buildPostCompactMessages` / 组装路径支持 head + standalone-or-merged handoff + tail
- [X] T045 [US5] 跑�?US5 测试

**Checkpoint**: 注入角色安全且当前任�?grounding 可靠

---

## Phase 8: Polish & Cross-Cutting Concerns

**Purpose**: 序列化限额、兼容、文档与全量回归

- [X] T046 [P] 落实摘要输入 aggregate 160000 截断（保头尾 + omitted marker）于序列化辅�?- [X] T047 [P] 更新 `WorkingMemoryCompactorTest` 中依赖旧 wrap 文案的断言，兼容新旧前缀
- [X] T048 确认 microcompact 代码路径与配置未被改动（`micro-enabled` 仍默�?false�?- [X] T049 [P] 如有中文职责说明需要，仅在既有类职责注释处做最小更新（禁止写「对�?Hermes」类注释�?- [X] T050 �?`specs/024-hermes-full-compact/quickstart.md` 跑编�?+ 聚焦测试 + 手工冒烟清单
- [X] T051 全量回归：`mvn test -pl Reactor-agent-app -DskipTests=false` 中与 working memory / compaction 相关用例（至少跑通本 feature 新增/修改测试�?
---

## Dependencies & Execution Order

### Phase Dependencies

- **Phase 1 Setup** �?无依�?- **Phase 2 Foundational** �?依赖 Setup�?*阻塞**全部 US
- **US1 (P1 MVP)** �?Foundational �?- **US2 (P1)** �?依赖 US1 �?prompt/fullCompact 首压骨架
- **US3 (P2)** �?依赖 US1 组装路径；可�?US2 部分并行（不同方法）但建�?US2 后改切窗更稳
- **US4 (P2)** �?依赖 US1/US2 编排入口；可�?US3 并行（不同关注点�?- **US5 (P3)** �?依赖 US1 注入�?US3 切窗输出形�?- **Polish** �?依赖目标 US 完成

### User Story Dependencies

| Story | Depends on | Independently testable after |
|-------|------------|------------------------------|
| US1 | Foundational | T016 |
| US2 | US1 prompt/fullCompact | T022 |
| US3 | US1 assembly | T030 |
| US4 | US1/US2 orchestration | T038 |
| US5 | US1 + US3 window | T045 |

### Parallel Opportunities

- T002/T003；T006/T009；T010/T011；T017/T018；T023–T025；T031/T032；T039/T040；T046/T047/T049
- US3 �?US4 �?US1 完成后可由不同人并行（注�?`SessionContextCompactionServiceImpl` �?`WorkingMemoryCompactor` 文件冲突�?
---

## Parallel Example: User Story 3

```text
T023 WorkingMemoryCompactorTest protectFirstN
T024 WorkingMemoryCompactorTest ratio tail
T025 WorkingMemoryCompactorTest forced anchors
# then sequentially:
T026 protectHeadSize
T027 findTailCutByTokens
T028 ensure anchors
T029 fullCompact head+middle+tail wiring
T030 run tests
```

---

## Implementation Strategy

### MVP First (US1 only)

1. Phase 1 + Phase 2  
2. Phase 3 US1  
3. **STOP**：验证首�?handoff + hydrate  
4. 再进�?US2

### Incremental Delivery

1. US1 faithful handoff  
2. US2 iterative update（关掉静默丢 middle�? 
3. US3 windowing anchors  
4. US4 failure taxonomy  
5. US5 role/merge/grounding  
6. Polish + quickstart 验收

### Suggested MVP Scope

�?**US1 + Foundational**：即可演示超阈值会话以结构�?handoff 继续；US2 强烈紧随，否则二次压缩仍有数据丢失风险�?
---

## Notes

- 不要�?microcompact / 压缩�?tool prune
- 不要�?Execution Ledger schema/语义
- 不要在代码注释中写「对�?Hermes�?- 密钥仅提示词约束，不做确定性扫描（Spec 澄清�?- `abort-unchanged` 必须可观�?- 每个任务描述已含真实路径；完成一项勾选一�?)
