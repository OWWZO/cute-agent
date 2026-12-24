# Tasks: Hermes 长期记忆机制移植

**Input**: Design documents from `/specs/023-hermes-ltm-transplant/`  
**Prerequisites**: [plan.md](./plan.md), [spec.md](./spec.md), [research.md](./research.md), [data-model.md](./data-model.md), [contracts/](./contracts/), [quickstart.md](./quickstart.md)

**Tests**: Spec 与 plan 的 Verification Plan 要求关键路径可回归；任务含对应测试任务（非严格 TDD，但实现后必须可跑通）。  
**Organization**: 按用户故事 P1→P3 拆分；Setup/Foundational 阻塞全部故事；单里程碑全量交付，但实现顺序仍可按故事增量验证。

## Format: `[ID] [P?] [Story] Description`

- **[P]**: 可并行（不同文件、无未完成前置）
- **[Story]**: 仅用户故事阶段使用（US1…US5）
- 描述必须含真实文件路径

## Path Conventions

- Domain: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/`
- Infrastructure: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/`
- App: `Reactor-agent-app/src/main/`
- Case: `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/`
- Tests: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/`

---

## Phase 1: Setup (Shared Scaffolding)

**Purpose**: 锁定范围、配置骨架与文档入口

- [x] T001 在 `specs/023-hermes-ltm-transplant/quickstart.md` 与根 `AGENTS.md` 核对 feature 目录、分支名与禁止事项（不接 `ai_agent_session_memory`）
- [x] T002 [P] 在 `Reactor-agent-app/src/main/resources/application-dev.yml`（及 test/prod 如需）增加 `memory.ltm.*` 配置骨架（enabled/provider/char-limit/prefetch-timeout/write-approval/background-review）
- [x] T003 [P] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/package-info.java` 补充 LTM 与 working memory / ledger 分层中文职责说明

---

## Phase 2: Foundational (Blocking Prerequisites)

**Purpose**: SPI、Manager、Schema、仓储与装配基线；完成前不得开始用户故事业务闭环

**⚠️ CRITICAL**: 本阶段完成前，不开始 US1–US5 业务实现

- [x] T004 在 `Reactor-agent-app/src/main/resources/db/schema.sql` 演进 `ai_agent_prompt_memory_stream`：新增 `owner_type`/`owner_id`，调整唯一键；新增 `ai_agent_ltm_curated_entry`（及可选 `ai_agent_ltm_write_pending`）；同步 migration SQL 文件到 `Reactor-agent-app/src/main/resources/db/`
- [x] T005 [P] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/` 新增领域模型：`LtmOwnerType.java`、`LtmOwnerId.java`（或等价）、`CuratedMemoryScope.java`、`CuratedMemoryEntry.java`、`CuratedMemoryWriteResult.java`、`MemoryPrefetchBlock.java`
- [x] T006 [P] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/MemoryProvider.java` 实现 SPI（对齐 `contracts/memory-provider-contract.md`）
- [x] T007 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/LtmManager.java` 实现编排器骨架：单外部 Provider 守卫、`addProvider`/`initializeAll`/`buildSystemPrompt`/`prefetchAll`/`syncAll`/`queuePrefetchAll`/`commitSessionBoundaryAsync`/`onPreCompress`/`notifyMemoryToolWrite`/`shutdownAll`；prefetch 超时与后台串行 worker
- [x] T008 [P] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/MemoryContextFence.java`（或 `LtmManager` 内）实现 `sanitizeContext` / `buildMemoryContextBlock` / streaming scrubber 语义
- [x] T009 [P] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/CuratedMemoryStore.java` 定义仓储端口（add/replace/remove/list/snapshot/usage）
- [x] T010 落地 `ILtmCuratedEntryDao` + `ltm_curated_entry_mapper.xml` + `MyBatisCuratedMemoryStore`（内存 Store 作无 DAO 降级）
- [x] T011 `InMemoryCuratedMemoryStore` + `MyBatisCuratedMemoryStore` 双实现
- [x] T012 [P] 在 `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BuiltinMemoryProvider.java` 实现非 external 内置 Provider（systemPromptBlock 来自 curated snapshot）
- [x] T013 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/ReactorRuntimeDependencies.java` 增加可选 `LtmManager` 与 `getOptionalLtmManager()`
- [x] T014 在 `Reactor-agent-app/src/main/java/org/wwz/ai/config/reactor/ReactorRuntimeAutoConfiguration.java` 与 `LtmAutoConfiguration` 装配 `LtmManager`、Builtin Provider、`LtmProperties`
- [x] T015 [P] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/LtmManagerProviderGuardTest.java` 验证第二个 external Provider 被拒绝
- [x] T016 [P] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/CuratedMemoryStoreTest.java` 覆盖去重、容量满拒绝、跨 owner 隔离

**Checkpoint**: SPI/Manager/Schema/Store/装配就绪，可进入用户故事

---

## Phase 3: User Story 1 - 跨轮/跨会话记住用户与关键事实 (Priority: P1) 🎯 MVP

**Goal**: 用户级 curated/user 记忆可持久、可跨 session 注入 system 冻结快照  
**Independent Test**: owner A 写入偏好 → 新 session 注入后行为沿用；owner B 不可见；容量满拒绝静默覆盖

### Verification for User Story 1

- [x] T017 [P] [US1] 跨 owner 隔离已由 CuratedMemoryStoreTest 覆盖；跨 session 同 owner 由进程内 store 天然满足（MyBatis 持久化后补 CrossSessionTest）
- [x] T018 [P] [US1] snapshot 格式由 CuratedMemoryStoreTest.snapshotContainsUsageHeader 覆盖

### Implementation for User Story 1

- [x] T019 [US1] 在 `LtmOwnerResolver.java` 实现 userId 优先、否则 visitorId 降级
- [x] T020 [US1] 在 `BaseAgent.buildStableSystemPrompt` 注入 LTM system 块 + SessionPromptFreeze
- [x] T021 [US1] 在 React `RootNode` / PlanSolve `Step1SopRecallAndPrepareNode` 调用 `LtmRuntimeBootstrap`
- [x] T022 [US1] 中途写走 store 立即生效；system 依赖 SessionPromptFreeze 不刷新
- [x] T023 [US1] LTM 聚焦测试已跑通

**Checkpoint**: MVP——无 tool 也可通过仓储 API/测试验证跨会话沿用

---

## Phase 4: User Story 2 - Agent 可主动管理内置记忆 (Priority: P1)

**Goal**: `memory` 工具支持 add/replace/remove/batch；成功后可镜像外部 Provider  
**Independent Test**: 调用 tool 增删改后 snapshot 变化；重复 add 幂等；replace/remove 行为符合契约

### Verification for User Story 2

- [x] T024 [P] [US2] `MemoryToolTest` 覆盖 add/replace/remove
- [ ] T025 [P] [US2] MemoryToolMirrorTest（外部 Provider 落地后补）

### Implementation for User Story 2

- [x] T026 [P] [US2] `MemoryTool.java` 实现
- [x] T027 [US2] `AgentToolCollectionFactory` 注册 memory tool
- [x] T028 [US2] 成功路径 `notifyMemoryToolWrite`
- [ ] T029 [P] [US2] 写入审批门控（默认关，延后）
- [x] T030 [US2] skip_memory：AgentContext 标志 + 子代理默认 true + MemoryTool 拒绝 + 工具池剥离 + sync/bootstrap 跳过
- [x] T031 [US2] MemoryTool 测试与编译

**Checkpoint**: Agent 可自管记忆；US1+US2 形成「记住→沿用」闭环

---

## Phase 5: User Story 3 - 每轮深度预取且不污染用户输入 (Priority: P2)

**Goal**: prefetch 围栏注入 + 超时降级；Holographic/OpenViking 可配置切换，运行时仅一外部  
**Independent Test**: 相关事实进 `<memory-context>`；伪造围栏被清洗；Provider 超时主链路不失败；三种 provider 配置可启动

### Verification for User Story 3

- [ ] T032 [P] [US3] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/MemoryContextFenceTest.java` 验证围栏构建与 sanitize
- [ ] T033 [P] [US3] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/LtmPrefetchTimeoutTest.java` 验证超时返回空且不抛到主链路
- [ ] T034 [P] [US3] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/DeepProviderActivationTest.java` 验证 holographic/openviking 互斥激活

### Implementation for User Story 3

- [x] T035 [P] [US3] `HolographicMemoryProvider`（本地事实库 + fact_store）
- [x] T036 [P] [US3] `OpenVikingMemoryProvider`（本地桶 + 可选 endpoint 配置）
- [x] T037 [US3] `LtmAutoConfiguration` 按 `memory.ltm.provider` 装配至多一个外部
- [x] T038 [US3] pre-run prefetch 经 `LtmRuntimeBootstrap` + BaseAgent user 侧围栏
- [x] T039 [US3] post-run sync
- [x] T040 [US3] Provider tool schema 经 LtmManager 路由（fact_store / viking_memory）
- [x] T041 [US3] `DeepProviderActivationTest` 覆盖 holographic 单外部 + openviking

**Checkpoint**: 深度召回可用且故障隔离

---

## Phase 6: User Story 4 - 会话边界与压缩不丢关键记忆 (Priority: P2)

**Goal**: Memory Flush 回合 + `onPreCompress`；边界 end→switch；用户级 curated 不清空；ledger 情节按需检索  
**Independent Test**: flush 后可写入 memory 再压缩成功；钩子失败不回滚压缩；换 session curated 仍在；session_search 能挖窗口外 ledger 摘录

### Verification for User Story 4

- [x] T042 [P] [US4] flush/pre-compact 钩子失败不阻断压缩（try/catch 于 SessionContextCompactionServiceImpl）
- [ ] T043 [P] [US4] SessionBoundaryLtmTest（边界 end→switch 待后续）
- [x] T043a [P] [US4] `MemoryFlushPolicyTest` 覆盖 flush 阈值与 nudge
- [x] T043b [P] [US4] `SessionSearchToolTest` 覆盖 tool 委托

### Implementation for User Story 4

- [x] T044 [US4] `SessionContextCompactionServiceImpl`：flush → onPreCompress → 压缩 → postCompact reminder
- [x] T044a [US4] `MemoryFlushPolicy`
- [x] T044b [US4] `session_search` + `LedgerSessionSearchService` + 工具注册
- [x] T045 [US4] 新会话绑定路径 `ConversationSessionOwnershipApplicationService` 调用 `commitSessionBoundaryAsync`
- [x] T046 [US4] curated 按 owner 隔离、不按 session 删除（store 语义已满足）
- [x] T047 [US4] LTM 相关测试已跑通
**Checkpoint**: 长会话压缩与切会话不丢用户级记忆

---

## Phase 7: User Story 5 - 后台整理与程序性经验分离 (Priority: P3)

**Goal**: 可选 background review：陈述性进 curated，流程不塞满策展  
**Independent Test**: 偏好可进候选；完整操作剧本不整段写入；review 失败不阻断主对话

### Verification for User Story 5

- [ ] T048 [P] [US5] 在 `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/BackgroundReviewSeparationTest.java` 用固定样本验证分类规则（可用 mock LLM）

### Implementation for User Story 5

- [ ] T049 [US5] 在 `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/BackgroundReviewService.java` 定义接口与触发条件（nudge-interval）
- [ ] T050 [US5] 在 `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/memory/BackgroundReviewServiceImpl.java` 实现异步整理；仅 memory 写权限；失败吞掉并打日志
- [ ] T051 [US5] 在 post-run 钩子按配置调度 review；与 skill 通道边界在注释/文档中写清
- [ ] T052 [US5] 跑 US5 测试；确认主链路无阻塞

**Checkpoint**: P3 能力可选开启且安全

---

## Phase 8: Polish & Cross-Cutting Concerns

**Purpose**: 观测、文档、全量验收

- [ ] T053 [P] 在 LTM 写/预取/同步/边界路径补齐结构化日志字段（对齐 FR-024）
- [ ] T054 [P] 更新根 `CLAUDE.md`、`Reactor-agent-domain/CLAUDE.md`、`Reactor-agent-app/CLAUDE.md`：LTM 与 working memory / ledger 分层
- [ ] T055 [P] 确认无生产代码引用 `ai_agent_session_memory` 作为主路径
- [ ] T056 按 `quickstart.md` 执行编译 + LTM 聚焦测试 + working memory/boundary 回归
- [ ] T057 手工验收 SC-010 三种 provider 配置最小闭环并记录

---

## Dependencies & Execution Order

### Phase Dependencies

- **Phase 1 Setup** → 无依赖
- **Phase 2 Foundational** → 依赖 Setup；**阻塞**全部用户故事
- **Phase 3 US1** → 依赖 Foundational（MVP）
- **Phase 4 US2** → 依赖 US1 的 Store/注入（tool 写同一 store）
- **Phase 5 US3** → 依赖 Foundational Manager；可与 US2 部分并行（不同文件）
- **Phase 6 US4** → 依赖 Manager + case 钩子；建议 US1 完成后
- **Phase 7 US5** → 依赖 US2 写路径
- **Phase 8 Polish** → 依赖计划交付的故事完成

### User Story Dependencies

| Story | 依赖 | 可独立验收 |
|-------|------|------------|
| US1 | Foundational | 是（仓储+注入） |
| US2 | US1 Store | 是（tool 单测） |
| US3 | Foundational + case 钩子 | 是（fence/provider 单测） |
| US4 | Manager + compaction/boundary | 是 |
| US5 | US2 写路径 | 是（mock review） |

### Parallel Opportunities

- T005/T006/T008/T009 可并行
- T035/T036 两个深度 Provider 可并行
- T017/T018、T024/T025、T032/T033/T034 测试可并行编写
- US3 与 US2 在 Foundational 完成后可由不同人并行（注意 AutoConfiguration 合并）

---

## Parallel Example: User Story 1

```text
# 并行测试
T017 CuratedMemoryCrossSessionTest
T018 CuratedSystemSnapshotTest

# 并行后串行接入
T019 LtmOwnerResolver → T020 BaseAgent 注入 → T021 case enrich → T023 验收
```

---

## Implementation Strategy

### MVP First

1. Phase 1–2  
2. Phase 3 US1（跨会话策展 + 冻结注入）  
3. **STOP**：用测试证明跨 session 沿用  
4. 再 US2 memory tool 形成完整「记住」交互  

### Incremental（单里程碑内）

US1 → US2 → US3 → US4 → US5 → Polish；每一阶段保持主对话在 `memory.ltm.enabled=false` 或降级时可用。

### 建议 MVP 范围

**US1 + Foundational** 即可演示核心价值；产品要求单里程碑全量时继续 US2–US5 与 SC-010。

---

## Notes

- 禁止任务含糊到「改后端逻辑」；必须写到文件路径  
- curated 持久化固定采用 **stream + `ai_agent_ltm_curated_entry`**（data-model 推荐简化）  
- 所有异步 LTM 失败默认降级，禁止拖垮 SSE 主链路  
- Commit 建议按 Phase 或 Story 边界进行（仅当用户要求时）
)
