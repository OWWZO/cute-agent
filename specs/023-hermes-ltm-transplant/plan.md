# Implementation Plan: Hermes 长期记忆机制移植

**Branch**: `023-hermes-ltm-transplant` | **Date**: `2026-08-03` | **Spec**: [spec.md](./spec.md)  
**Input**: Feature specification from `/specs/023-hermes-ltm-transplant/spec.md`

## Summary

将 Hermes 的分层长期记忆机制移植进 Reactor-agent：**用户级有界策展记忆（built-in）** + **可插拔深度 MemoryProvider（运行时最多 1 个外部）** + **会话级 working memory 协作**。内置策展复用 `ai_agent_prompt_memory_stream`（`memory_scope=curated|user`，主身份键为 userId/visitorId）；深度侧实现 Holographic 与 OpenViking 两套本地/可自托管 Provider 代码，配置切换启用其一；通过增强现有 `SessionContextCompactionService` 接入压缩前抢救与压缩后异步整理；会话边界执行「先收尾、再切换」。**禁止**复活 `ai_agent_session_memory` 或把 LTM 做成第二套对话账本；Execution Ledger 仍是 UI 回放与执行事实唯一真相源。

## Technical Context

**Language/Version**: Java 17（仅后端 Maven 多模块主链路；本期不改 `ui/`、`reactor-tool/`、`reactor-client/`）  
**Primary Dependencies**: Spring Boot 3.4.3、Spring AI 1.1.4、MyBatis / MyBatis-Plus 3.5.14、MySQL 8、OkHttp SSE、现有 `SessionWorkingMemoryService` / `SessionContextCompactionService` / Execution Ledger / `ReactorRuntimeDependencies` / case 执行策略  
**Storage**: MySQL 复用并演进 `ai_agent_prompt_memory_*` 以承载用户级 curated/user 策展流；可选 best-effort Qdrant/embedding 仅服务深度 Provider；**不改** ledger 核心表语义；**不**使用 `ai_agent_session_memory`  
**Testing**: `mvn test -pl Reactor-agent-app -am -DskipTests=false` 下新增 LTM 单测/集成测 + 现有 working memory / compaction / boundary 回归  
**Target Platform**: Spring Boot 后端 Agent 主链路（send-stream → case execute → domain runtime）  
**Project Type**: Maven multi-module brownfield backend feature  
**Performance Goals**: 内置策展注入不破坏会话级 system prompt 冻结策略；深度 prefetch 有超时与降级；LTM 故障不得抬高主对话失败率；压缩钩子失败不得回滚已成功 working memory 压缩  
**Constraints**: DDD 边界（domain 规则 / infrastructure 持久化与外部适配 / app 装配）；runtime 单外部 Provider；用户级策展隔离；子代理/cron 默认 skip 用户画像写入；单里程碑全量交付  
**Scale/Scope**: `Reactor-agent-domain`（memory 子域 + runtime 钩子）、`Reactor-agent-infrastructure`（DAO/Provider 实现）、`Reactor-agent-app`（schema/config/装配/测试）、`Reactor-agent-case`（执行前后钩子最小接入）；不改 trigger HTTP 契约除非需要审批管理端点（默认可仅配置开关）

## Constitution Check

*GATE: Must pass before Phase 0 research. Re-check after Phase 1 design.*

- [x] 变更遵守 `types/api/domain/infrastructure/trigger/app`（及 `case`）职责边界：LTM 规则在 `domain/agent/memory`，DAO/外部适配在 `infrastructure`，装配与开关在 `app`，编排钩子最小接入 `case`
- [x] 优先复用：`SessionWorkingMemoryService`、`SessionContextCompactionService`、`ai_agent_prompt_memory_*`、visitor 身份、`ReactorRuntimeDependencies`、工具注册工厂、Execution Ledger
- [x] 关键改动点均有验证：单元测试（curated CRUD/容量/隔离）、Provider 单激活守卫、压缩钩子、会话边界、三种配置最小闭环
- [x] 外部 Provider 超时/失败、异步 sync、后台整理失败均要求降级与可观测，不阻断主链路
- [x] 复杂度来自 Hermes 插件契约移植；已拒绝「只做向量库」或「复活 session_memory 第二账本」的更简单但错误路径（见 Complexity Tracking）

Phase 1 设计复核：仍然通过。

## Project Structure

### Documentation (this feature)

```text
specs/023-hermes-ltm-transplant/
├── plan.md
├── research.md
├── data-model.md
├── quickstart.md
├── contracts/
│   ├── memory-provider-contract.md
│   ├── curated-memory-contract.md
│   └── runtime-hook-contract.md
└── tasks.md             # /speckit.tasks 生成（本命令不创建）
```

### Source Code (repository root)

```text
Reactor-agent-domain/
└── src/main/java/org/wwz/ai/domain/agent/
    ├── memory/                    # LTM 领域：Provider 契约、Manager、CuratedStore、注入围栏
    ├── runtime/
    │   ├── ReactorRuntimeDependencies.java   # 可选注入 LtmManager
    │   ├── agent/BaseAgent.java              # 冻结 system 快照注入 curated
    │   └── tool/factory/AgentToolCollectionFactory.java  # memory tool
    └── ...
Reactor-agent-infrastructure/
└── src/main/java/org/wwz/ai/infrastructure/
    ├── dao/reactor/               # prompt_memory / curated 持久化 DAO
    └── memory/                    # Provider 实现、Compaction 增强实现
Reactor-agent-app/
├── src/main/resources/db/schema.sql
├── src/main/resources/application-*.yml
├── src/main/java/org/wwz/ai/config/reactor/ReactorRuntimeAutoConfiguration.java
└── src/test/java/org/wwz/ai/test/domain/   # LTM 测试
Reactor-agent-case/
└── src/main/java/org/wwz/ai/application/agent/execute/  # pre-run prefetch / post-run sync 钩子
```

**Structure Decision**: 不新增 Maven 模块。LTM 作为 `memory` 子域扩展，与 working memory 并列；深度 Provider 实现放 infrastructure，领域只依赖 `MemoryProvider` 端口。

## Module Impact Matrix

| Module | Change Type | Why It Is Needed |
|--------|-------------|------------------|
| `Reactor-agent-domain` | modify | `MemoryProvider`/`LtmManager`/`CuratedMemoryStore` 契约与规则；system prompt 快照注入；memory tool；runtime dependencies 扩展 |
| `Reactor-agent-infrastructure` | modify | prompt_memory/curated 仓储落地；Holographic/OpenViking Provider；增强 `SessionContextCompactionServiceImpl` |
| `Reactor-agent-app` | modify | schema 演进、配置开关、Bean 装配、单测/集成测 |
| `Reactor-agent-case` | modify | 执行策略 pre-run prefetch、post-run sync、会话边界 commit 的最小调用 |
| `Reactor-agent-trigger` | none/minimal | 默认不改 HTTP；若后续加审批 API 可最小扩展（本期非必须） |
| `ui` / `reactor-tool` / `reactor-client` | none | 规格明确 Out of Scope |

## Layer Boundary Notes

- `domain/agent/memory`：策展容量/去重/隔离规则、Provider 生命周期契约、prefetch 围栏语义、session boundary 顺序语义
- `domain` 不得直接依赖具体 Holographic/OpenViking SDK 或 Mapper XML
- `infrastructure`：MyBatis DAO、外部/本地深度后端、压缩服务实现中对 LtmManager 的调用
- `case`：只在请求前后编排钩子，不实现记忆业务规则
- `app`：配置 `memory.ltm.*`、选择 Provider、装配 Manager
- Working memory（session 级）与 LTM curated（user 级）分层；ledger 只读回放不变

## Data / Config / Contract Changes

- **Database**:
  - 复用 `ai_agent_prompt_memory_stream/turn/message`
  - 演进 stream 身份键：支持 **user 级** curated/user scope（`session_id` 字段语义扩展或增加 `owner_id`/`owner_type` 列——见 data-model.md）
  - 可选辅助表：`ai_agent_ltm_write_pending`（写入审批）、深度 Provider 本地事实表（Holographic）
  - **禁止** `ai_agent_session_memory` 主路径
- **Config**（`application-*.yml`）:
  - `memory.ltm.enabled`
  - `memory.ltm.curated.char-limit` / `user.char-limit`
  - `memory.ltm.provider` = `none|holographic|openviking`
  - `memory.ltm.nudge-interval` / `background-review.enabled`
  - `memory.ltm.write-approval.enabled`
  - `memory.ltm.prefetch-timeout-ms`
  - `memory.ltm.flush-min-turns`（默认 6；0=关闭压缩前 Memory Flush）
  - `memory.ltm.session-search.enabled`（情节按需检索工具开关）
- **Contract**:
  - 内部：`MemoryProvider` SPI、memory tool schema、runtime hook 契约（见 `contracts/`）
  - 无新增终端用户聊天 API；历史回放契约不变
- **Compatibility**:
  - 关闭 LTM 时行为与现网一致（仅 working memory）
  - 深度 Provider 缺失/失败自动降级

## Verification Plan

- **Java**:
  - `CuratedMemoryStoreTest`：add/replace/remove、去重、容量满拒绝、用户隔离
  - `LtmManagerProviderGuardTest`：双外部 Provider 拒绝第二个
  - `LtmPrefetchFenceTest`：围栏注入与清洗
  - `SessionContextCompactionLtmHookTest`：压前钩子失败不回滚压缩
  - `SessionBoundaryLtmTest`：end→switch 顺序；换 session 不丢 user curated
  - 回归：`SessionContextMemoryIntegrationTest`、working memory 相关测试、`*BoundaryTest`
- **UI**: N/A
- **Python**: N/A
- **Manual**: 三种配置（builtin only / holographic / openviking）完成「记住 → 新 session 沿用」；关闭深度后主链路仍可用

## Complexity Tracking

| Violation / Complexity | Why Needed | Simpler Alternative Rejected Because |
|------------------------|------------|-------------------------------------|
| 可插拔多 Provider 契约 | 对齐 Hermes 工程化，单里程碑需落地 Holographic+OpenViking 可切换 | 只做纯向量 top-k：丢失有界策展与 cache 友好注入 |
| 用户级 + session 元数据双维度 | 跨会话共享且可审计写入来源 | 仅 session 级：无法满足 US1 跨会话 |
| 增强压缩服务而非新主路径 | 与现网 working memory 压缩共存 | 复活 `session_memory` 第二账本：违反 ledger 硬约束 |

## Implementation Phases (for tasks decomposition)

1. **Foundational**: SPI + Manager + schema 用户级键 + 配置装配
2. **US1**: 用户级 curated 读写 + 会话开始冻结注入
3. **US2**: memory tool + 写审批开关 + 镜像 on_memory_write
4. **US3**: prefetch 围栏注入 + 超时降级 + Holographic/OpenViking
5. **US4**: Memory Flush 回合 + 压缩钩子 + session boundary commit + session_search 类情节检索
6. **US5**: background review（陈述 vs 程序分离）
7. **Polish**: 观测、文档、全量回归；确认 curated 无向量写入
)
