---
title: Agent 评测框架
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
本页聚焦仓库内独立于生产运行时的 Agent 评测侧车：`evals/agent` 中的 `cute-evals`、Java 测试 Runner、Trace 导出、评分器、报告与 CI 门禁。它的核心事实源是 Java Execution Ledger 导出的 `trace.json`，设计上不读取 SSE，也不新增生产评测接口，因此评测与线上请求链路解耦。Sources: [README.md](evals/agent/README.md)、[pyproject.toml](evals/agent/pyproject.toml)

## 架构假设与验证结论

先提出一个可验证假设：该框架不是“模型答题脚本集合”，而是一条以数据契约为入口、以 Ledger Trace 为事实源、以确定性 Oracle 为主体、以框架裁判和语义 Judge 为分层增强、以报告/A-B/趋势/门禁为决策出口的质量工程管线。代码结构支持这一假设：`case_loader.py` 负责 YAML Case 的模式校验，`java_runner.py`/`inspect_runner.py` 负责执行与 Trace 回收，`scorers.py` 统一生成 `ScoreRecord`，`report.py` 汇总 pass@1/pass@k、失败分类和基线差异，CI 再消费这些报告形成 Gate。Sources: [case_loader.py](evals/agent/src/cute_evals/case_loader.py)、[inspect_runner.py](evals/agent/src/cute_evals/inspect_runner.py)、[scorers.py](evals/agent/src/cute_evals/scorers.py)、[report.py](evals/agent/src/cute_evals/report.py)

下面的架构图按“输入契约 → 执行桥 → 事实 Trace → 评分与裁判 → 报告/Gate”展开；公开 Benchmark、Cute/Codex 对照评测和任务复盘是与主线共用 Trace/报告语义的旁路轨道，而不是替代主评分链的另一套事实源。Sources: [benchmarks/base.py](evals/agent/src/cute_evals/benchmarks/base.py)、[compare/runner.py](evals/agent/src/cute_evals/compare/runner.py)、[service/app.py](evals/agent/src/cute_evals/service/app.py)

```mermaid
flowchart LR
    subgraph Contract[输入契约]
        Cases[Cases YAML/JSON]
        Schemas[JSON Schemas]
        Experiments[A/B Experiment]
        Benchmarks[Public Benchmark Adapter]
    end

    subgraph Orchestration[编排层]
        CLI[cute-evals CLI]
        Inspect[Inspect AI Runner]
        Native[Native Runner]
        Java[Java Fixture/Live Runner]
    end

    subgraph Facts[事实层]
        Trace[trace.json / Execution Ledger]
        Runtime[多轮 Runtime Trace]
    end

    subgraph Judgement[判定层]
        Deterministic[确定性 Oracle]
        Framework[DeepEval / agentevals / Ragas]
        Semantic[Semantic Judge Advisory]
        Official[Official Scorer Adapter]
    end

    subgraph Output[决策出口]
        Report[report.json / report.html]
        Baseline[Baseline Diff]
        Gate[Ops Gate / CI]
        Trend[OPS Trend / Matrix / Release]
        Review[Task Review Service]
    end

    Cases --> CLI
    Schemas --> Cases
    Experiments --> CLI
    Benchmarks --> CLI
    CLI --> Inspect
    CLI --> Native
    Inspect --> Java
    Native --> Java
    Java --> Trace
    Runtime --> Trace
    Trace --> Deterministic
    Trace --> Framework
    Trace --> Semantic
    Trace --> Official
    Deterministic --> Report
    Framework --> Report
    Official --> Report
    Semantic --> Review
    Report --> Baseline
    Report --> Gate
    Report --> Trend
```

验证后的关键边界是：**Inspect AI 在这里不是被测模型本身，而是生命周期 Runner**。Inspect Task 使用 `mockllm/model`，自定义 solver 调用 Java Case Runner，自定义 scorer 再调用 `score_case()` 并捕获 `CaseResult`；未安装 Inspect AI 时 CLI 可回退到 native runner，直接调用 Java Runner 后评分。Sources: [inspect_runner.py](evals/agent/src/cute_evals/inspect_runner.py)、[cli.py](evals/agent/src/cute_evals/cli.py)、[cli.py](evals/agent/src/cute_evals/cli.py)、[README.md](evals/agent/README.md)

## 模块地图

| 层次 | 核心模块 | 职责 | 可验证依据 |
|---|---|---|---|
| CLI 编排 | `cli.py` | 解析 suite/profile/engine/judge/repeat/baseline，串联执行、报告与退出码 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| 数据契约 | `schemas/case.schema.json`、`models.py` | 定义 Case、ExpectedSpec、BudgetSpec、ScoreRecord、CaseResult | [case.schema.json](evals/agent/schemas/case.schema.json)、[models.py](evals/agent/src/cute_evals/models.py) |
| 执行桥 | `java_runner.py`、`inspect_runner.py` | 编译/调用 Java Fixture 或 Live Runner，回收 Trace | [inspect_runner.py](evals/agent/src/cute_evals/inspect_runner.py)、[java_runner.py](evals/agent/src/cute_evals/java_runner.py) |
| 多轮 Runtime | `runtime.py` | 用户模拟器、Agent 多轮协议、环境事件/快照与跨轮 Trace 合并 | [runtime.py](evals/agent/src/cute_evals/runtime.py) |
| 评分 | `scorers.py`、`framework_scorers.py` | 确定性 Oracle 与第三方框架统一为 `ScoreRecord` | [scorers.py](evals/agent/src/cute_evals/scorers.py)、[framework_scorers.py](evals/agent/src/cute_evals/framework_scorers.py) |
| 裁判增强 | `semantic_judge/` | Rubric、证据引用、缓存、advisory verdict | [contract.py](evals/agent/src/cute_evals/semantic_judge/contract.py)、[runner.py](evals/agent/src/cute_evals/semantic_judge/runner.py) |
| 报告与统计 | `report.py` | pass@1/pass@k、Wilson 区间、失败分类、baseline diff、JSON/HTML 报告 | [report.py](evals/agent/src/cute_evals/report.py) |
| 门禁与运维 | `gate.py`、`ops.py`、`overfit.py` | Gate 判定、历史趋势、矩阵、release、过拟合审计 | [gate.py](evals/agent/src/cute_evals/gate.py)、[ops.py](evals/agent/src/cute_evals/ops.py) |
| 专项轨道 | `compare/`、`benchmarks/`、`judge_benchmarks/`、`task_review/` | Cute/Codex 对照、公开 Benchmark、裁判校准、任务复盘服务 | [benchmarks/base.py](evals/agent/src/cute_evals/benchmarks/base.py)、[service/app.py](evals/agent/src/cute_evals/service/app.py) |

模块划分体现了单一入口、多出口的设计：`cute-evals` 是统一 CLI，报告格式和 Trace 结构是共同语言，而 PR Gate、Nightly/Release Gate、A/B、对照评测和任务复盘只是在共同事实上做不同消费。Sources: [pyproject.toml](evals/agent/pyproject.toml)、[cli.py](evals/agent/src/cute_evals/cli.py)

## 运行链路：一次 `cute-evals run` 发生了什么

一次主流程从 Case 选择开始：`--suite all` 覆盖 `react/core`、`rag/core`、`production/core`，A/B suite 走 `cases/ab/<suite>`，其他 suite 通过 `SUITE_DIRS` 映射目录；随后 Case 经 JSON Schema 校验并转换为 `EvalCase`，重复的 Case ID 会在加载阶段直接报错。Sources: [cli.py](evals/agent/src/cute_evals/cli.py)、[case_loader.py](evals/agent/src/cute_evals/case_loader.py)

```mermaid
flowchart TD
    A[run_command] --> B[解析 caseDirs/suite]
    B --> C[load_case_dirs + JSON Schema]
    C --> D[mode=auto?]
    D -->|pr| E[fixture]
    D -->|nightly/release| F[live]
    C --> G[engine=auto?]
    G -->|inspect_ai installed| H[inspect]
    G -->|missing| I[native]
    H --> J[run_inspect_attempt]
    I --> K[_run_native_attempt]
    J --> L[run_java_cases]
    K --> L
    L --> M[trace.json]
    M --> N[score_case]
    N --> O[build_report]
    O --> P[baseline diff]
    P --> Q[exit code: failed/unstable/unverified/regressions]
```

执行模式有三个关键约束：`pr` 必须使用确定性 fixture 模式；`nightly`/`release` 默认 live 并重复 3 次；批量超时会在 Case 预算总和之上附加余量，避免把 Runner 超时误记成能力失败。`tool_mode` 也会随模式变化：`benchmark` 使用 production tool mode，其余使用 ephemeral。Sources: [cli.py](evals/agent/src/cute_evals/cli.py)、[benchmarks/cute-agent-bench.yaml](evals/agent/benchmarks/cute-agent-bench.yaml)、[README.md](evals/agent/README.md)

评分结束后 `build_report()` 生成 `report.json` 与 `report.html`，并把 engine、javaMode、repeat、judgeModel、datasetHash 等环境信息写入报告；基线存在的 Case 会计算回归、恢复、新增/移除 Case 和中位 token/耗时/首 token 差异。CLI 最终按 `failed > 0`、非 PR 的 `unstable > 0`、`--require-judge` 下的 `unverified > 0` 以及 baseline regression 决定退出码。Sources: [cli.py](evals/agent/src/cute_evals/cli.py)、[report.py](evals/agent/src/cute_evals/report.py)

## Case 契约：测试用例也是判定规格

Case 不是普通提示词列表，而是包含输入、期望、预算和脚本夹具的完整规格。Schema 强制要求 `id`、`suite`、`version`、`hardGate`、`input`、`expected`、`budgets`、`script`；`metadata.role` 支持 `development`、`validation`、`holdout`，`compaction` 和 `memorySeed` 则为压缩与记忆类实验提供结构化前置状态。Sources: [case.schema.json](evals/agent/schemas/case.schema.json)、[models.py](evals/agent/src/cute_evals/models.py)

| Case 字段 | 语义 | 主要消费点 |
|---|---|---|
| `input.message` | 用户问题或任务输入 | `EvalCase.query`、Judge Packet |
| `expected.finalContains` / `finalNotContains` | 最终答案文本 Oracle | `task_success`、`citation_coverage` |
| `expected.requiredTools` / `requiredToolSequence` | 工具调用集合与顺序约束 | `tool_sequence`、agentevals trajectory |
| `expected.subgoals` | 成功工具次数与文本子目标 | `subgoal_progress` |
| `expected.requiredSkill` / `forbiddenSkills` / `maxSkillLoads` | Skill 选择预算 | `skill_selection`、`skill_load_count` |
| `budgets.maxTotalTokens` / `maxWallMs` / `maxToolCalls` | 成本与时延预算 | `token_budget`、`wall_time`、Runner 超时 |
| `hardGate` | 是否允许该 Case 的失败阻塞门禁 | `ScoreRecord.hard_gate`、`CaseResult` |
| `script` | Fixture 模式下的工具与最终回复脚本 | 第三方轨迹参考、回放 |

Case 加载器会拒绝非法 ID，并对同一批目录中的重复 Case ID 做全局去重检查；唯一例外是 `private-badcase` 不要求 `script`，因为它通过 Trace replay 而非脚本夹具执行。Sources: [case_loader.py](evals/agent/src/cute_evals/case_loader.py)、[README.md](evals/agent/README.md)

## Trace 是事实源，不是日志装饰

主链评分只读 `trace.json`：其中 `llmInvocations`、`toolInvocations`、`artifacts`、`contextEvents`、`memoryEvents` 和环境快照共同构成执行事实。`RunTrace` 在此基础上派生工具名、成功工具名、工具成功率、首 token 延迟、缓存命中指标、恢复行为和重复工具调用，确定性 Oracle 不依赖 SSE 流式事件。Sources: [models.py](evals/agent/src/cute_evals/models.py)、[models.py](evals/agent/src/cute_evals/models.py)、[README.md](evals/agent/README.md)

多轮场景由 `runtime.run_conversation()` 驱动：用户模拟器和 Agent 按 turn 交互，每轮 Trace 的 LLM、工具、上下文、记忆和产物被加上 `conversationId`/`turnId`，最终按 turn 汇总 token、耗时和调用次数，并把终止原因、错误码、环境事件与快照合并到单一 Trace。该设计保证“能力失败”“用户模拟器终止”“环境错误”和“超过最大轮数”在事实层可区分。Sources: [runtime.py](evals/agent/src/cute_evals/runtime.py)、[runtime.py](evals/agent/src/cute_evals/runtime.py)

## 评分体系：确定性 Oracle 为主体，裁判分层增强

`score_case()` 先把 Case 期望逐项转成 `ScoreRecord`：任务成功、压缩事件、工具序列、路由 F1、子目标、工具成功率、恢复、Skill、冗余调用、步数预算、token/wall 预算、首 token、Artifact 和引用覆盖都会被独立记录，证据写入 `evidence` 字段。这种细粒度记录使报告既能做硬门禁，也能做失败归因，而不是只给一个不可解释的总分。Sources: [scorers.py](evals/agent/src/cute_evals/scorers.py)、[scorers.py](evals/agent/src/cute_evals/scorers.py)

| 评分层 | 代表分数 | 是否可阻塞 | 设计意图 |
|---|---|---|---|
| 确定性 Oracle | `task_success`、`tool_sequence`、`subgoal_progress`、`artifact_count`、`citation_coverage` | 受 `hardGate` 控制 | 基于 Trace 的可复现判定 |
| SLO 指标 | `max_steps`、`token_budget`、`wall_time`、`first_token_latency` | 前三者进入 `slo_passed` | 分离“做对了”与“做得够经济” |
| 框架适配 | agentevals、DeepEval、Ragas | 依 Case 与配置；缺失 Judge 记 `unverified` | 复用生态评测器，但统一记录结构 |
| 语义 Judge | dimensions、assertions、failure attribution | advisory，不进入官方门禁 | 复盘与 Calder-like 校准，不伪造官方分数 |
| 官方 Benchmark | adapter `score()` 产生的 official reward | 由 adapter 与 Gate 规则决定 | 保持公开 Benchmark 的官方口径 |

框架评分器把第三方结果归一化为相同的 `ScoreRecord`；agentevals 使用实际轨迹与 Case 脚本参考轨迹做 strict trajectory match，并将缺失依赖或异常转成非伪造结果。DeepEval 与 Ragas 需要显式裁判配置；没有裁判时结果标记为 `unverified`，不会默认通过。Sources: [framework_scorers.py](evals/agent/src/cute_evals/framework_scorers.py)、[README.md](evals/agent/README.md)

语义质量 Judge 是后处理轨道：它对已有报告中的最终文本、消息、工具调用、工作区文件和确定性分数做证据化评分，输出固定标记 `officialScore=false`、`gateEligible=false`，不会改变 pass@k、SLO 或官方分数。Judge Packet 的结构化合同包含 final answer、conversation、tool calls、workspace files、event sequence、artifacts 和 failure candidates，并要求每个维度结论带 `EvidenceReference`。Sources: [README.md](evals/agent/README.md)、[contract.py](evals/agent/src/cute_evals/semantic_judge/contract.py)

## 质量、SLO 与 pass@k 的判定语义

`CaseResult` 显式区分 `quality_passed` 与 `slo_passed`：前者聚合非 SLO 的 hard gate 分数，后者要求 Trace 状态为 SUCCESS、无预算超限错误，并且 `max_steps`、`token_budget`、`wall_time` 不失败；`passed = quality_passed && slo_passed`。`unverified` 只在 hard gate 分数处于 unverified 时成立，而 `hard_gate_failed` 要求存在 `passed is False` 的 hard gate 分数。Sources: [models.py](evals/agent/src/cute_evals/models.py)、[models.py](evals/agent/src/cute_evals/models.py)

报告层按 Case 聚合多次 attempt，分别计算 `passAt1`、`passAtK`、`qualityPassAt1/AtK`、`sloPassAt1/AtK`，并给出 95% Wilson 置信区间。与此同时，报告汇总失败类别、工具失败类、缓存指标、压缩指标、分层指标和诊断分数；这让“同一个 pass@1”可以被拆解为质量、预算、工具稳定性与缓存效率的不同问题。Sources: [report.py](evals/agent/src/cute_evals/report.py)、[report.py](evals/agent/src/cute_evals/report.py)

## 基线、Gate 与 CI  profiles

基线不是简单保存历史最高分：`build_baseline()` 固化 profile、agent、datasetHash、环境与 Case 级 pass/成本指标；`diff_baseline()` 再检查数据集或 Judge 是否变化，列出回归、恢复、新增和移除 Case，并计算关键中位数差异。若 `--update-baseline` 遇到 failed、unstable，或在 `--require-judge` 下遇到 unverified，CLI 会拒绝更新基线。Sources: [report.py](evals/agent/src/cute_evals/report.py)、[cli.py](evals/agent/src/cute_evals/cli.py)

`ops gate` 消费多份 report：普通 eval 报告要求无 failed/unstable/unverified 且 `passAtK >= minPassAtK`；A/B 报告额外识别 `block`、`needs-more-runs` 和基础设施失败，并可选要求 `ship`。Gate 同时落盘 `gate-report.json` 与 Markdown 摘要，使 CI 与人类审阅看到同一份判定证据。Sources: [gate.py](evals/agent/src/cute_evals/gate.py)

| Profile | 触发方式 | 执行口径 | 主要门禁 |
|---|---|---|---|
| PR | pull request 命中评测路径，或手动触发 | `--profile pr`，fixture，repeat 1 | pytest、A/B contract smoke、Java Trace 测试、PR Gate、skill-sim |
| PR Judge | master 上 workflow_dispatch | `--require-judge` | 必须提供 Judge model/base URL/API key |
| Nightly | 每日 cron 或手动 | live，repeat 3，MySQL + Judge/HF 配置 | LongMemEval、MemoryAgentBench、memory suites、cache A/B、`ops gate --min-pass-at-k 1.0` |
| Release | 手动且输入 `SHIP` | live，repeat 3，完整评测集 | Nightly 类 Gate 加 `ops release` 记录版本决策 |

PR 工作流先安装依赖并运行 scorer 单测，再跑 A/B contract smoke、Java Trace 导出与回放测试，最后执行 PR Gate 和 skill simulation，并上传报告、attempts 与审计证据。Nightly/Release 则显式初始化 MySQL schema、校验模型/Judge 配置、运行公开 Benchmark 和内存/缓存 A/B，最终统一进入 Gate；Release 还会写入 release decision。Sources: [agent-eval-pr.yml](.github/workflows/agent-eval-pr.yml)、[agent-eval-nightly.yml](.github/workflows/agent-eval-nightly.yml)、[agent-eval-release.yml](.github/workflows/agent-eval-release.yml)

## A/B 实验：把“优化是否有效”变成可审计 Cell

A/B 实验用 YAML 描述 base/candidate、模型、重复次数、随机种子、并行度、预算、阈值和隔离方式；`ExperimentSpec` 只接受 `isolation.workspace=per-cell`，并强制从 schema 加载，避免不同 Cell 共享工作区导致结论污染。Sources: [experiment.py](evals/agent/src/cute_evals/experiment.py)、[pr-contract-ab.yaml](evals/agent/experiments/pr-contract-ab.yaml)

实验指纹不仅包含 Git ref，还会在本地脏工作树中混入 `git status --porcelain` 与 `git diff --binary HEAD` 的摘要，并把 evaluator Python 与 Java Eval 文件纳入指纹；这意味着“同一 ref 但本地改动未提交”会使已完成的 Cell 失效，从而避免把未记录的代码状态当作实验结论。Sources: [experiment.py](evals/agent/src/cute_evals/experiment.py)

A/B 报告按任务聚合有效 Cell、pass@1、pass@k、任务分、token、耗时、工具调用、缓存与重试次数，并把基础设施错误单独计数。`_recommend()` 只有在 Cell 完整、分母一致且无基础设施失败时才给出 ship/block 建议；准确率回退超过阈值、token 回归超过阈值都会 block，而缓存命中提升且质量不退步是 ship 的正向条件。Sources: [ab_report.py](evals/agent/src/cute_evals/ab_report.py)

## 对照评测与公开 Benchmark 的边界

Cute Agent / Codex 对照评测使用独立 JSON 题目集，不改变单 Agent PR Gate。每道题复制干净工作区，分别交给 Cute 和 Codex CLI，并由同一套确定性 Scorer 和报告格式产出结论；`compare validate`、`compare materialize`、`compare run` 三个命令把题目校验、工作区物化和实际执行分离。Sources: [README.md](evals/agent/README.md)、[compare/runner.py](evals/agent/src/cute_evals/compare/runner.py)

对照评测必须显式声明边界：`product` 口径包含软预算收尾与完整 SLO Gate，`capability` 口径放大预算后只看官方质量，两者不能合并为一个总冠军；报告还会标记模型控制是否 `unverified`、网络策略是否强制、题目数或 repeat 是否足以支撑 `provisional` 结论。Runner 在执行前会验证 `CODE_EXECUTION_WORKSPACE_ROOTS` 是否覆盖实际工作区，未覆盖时记环境错误而非模型能力失败。Sources: [README.md](evals/agent/README.md)、[compare/runner.py](evals/agent/src/cute_evals/compare/runner.py)

公开 Benchmark 通过 `BenchmarkAdapter` 协议接入：adapter 负责 `tasks()`、`prepare()`、`fixture_script()`、`collect()`、`score()`、`dataset_hash()` 和 `report_metadata()`，而内部题库策略明确禁止修改数据、任务、工具 schema 或 Oracle，只允许标注 `official-subset` 子集。裁判校准 Benchmark 与 Agent 任务成功率分开记账，许可证受限的资产只能通过 dry-run 做资产校验，不能把本地结果写成官方 leaderboard 分数。Sources: [benchmarks/base.py](evals/agent/src/cute_evals/benchmarks/base.py)、[cute-agent-bench.yaml](evals/agent/benchmarks/cute-agent-bench.yaml)、[README.md](evals/agent/README.md)

## 任务复盘：面向单次会话的诊断服务

任务复盘服务通过 `scripts/start-eval.ps1` 在 8765 端口启动 `cute_evals.service.app:app`，并把非敏感配置指向 `evals/agent/config/task-review.yaml`；启动脚本在进程退出时清理端口，避免 uvicorn 残留。该服务是评测框架面向前端的诊断出口，而不是 PR Gate 的替代品。Sources: [start-eval.ps1](scripts/start-eval.ps1)、[README.md](evals/agent/README.md)

服务 API 暴露 `/healthz`、创建任务、查询任务、获取 Markdown 报告、按证据引用查询证据、列出任务和取消任务；所有阻塞操作通过 `run_in_threadpool` 进入 `TaskReviewJobManager`，错误被统一映射成带 `code`、`retryable` 和候选证据的结构化响应。Job Manager 负责创建、恢复、取消、持久化、质量复盘状态升级和证据索引，因此复盘任务具有可追踪的异步生命周期。Sources: [service/app.py](evals/agent/src/cute_evals/service/app.py)、[jobs.py](evals/agent/src/cute_evals/task_review/jobs.py)

## 命令面速查

| 命令族 | 用途 | 典型入口 |
|---|---|---|
| `run` | 单 Agent suite/profile 主评测 | `cli.py#L3204-L3250` |
| `case draft` / `case approve` | 从失败分类生成与审批 Case 草稿 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `trace` / `private` / `counterfactual` / `export` | Trace 回放、私有 badcase、反事实与 Ledger 导出 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `benchmark` | 公开或内部 Benchmark 执行 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `judge` / `judge-benchmark` | 语义后处理与裁判校准 | [cli.py](evals/agent/src/cute_evals/cli.py)、[cli.py](evals/agent/src/cute_evals/cli.py) |
| `process-view` / `trajectory-quality` / `multi-agent-view` | Trace 投影、轨迹质量与多 Agent 视图 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `ab run/resume/report/audit` | A/B 实验执行与审计 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `compare validate/materialize/run` | Cute/Codex 对照评测 | [cli.py](evals/agent/src/cute_evals/cli.py) |
| `ops record/trend/matrix/release/gate/overfit/sample/schedule` | 历史记录、趋势、发布决策与过拟合审计 | [cli.py](evals/agent/src/cute_evals/cli.py) |

命令面围绕“同一 Trace、多种消费”组织：主评测、公开 Benchmark、对照、裁判校准和任务复盘共享证据结构，但通过不同 namespace、score label 与 Gate 标记防止统计口径混淆。Sources: [cli.py](evals/agent/src/cute_evals/cli.py)、[report.py](evals/agent/src/cute_evals/report.py)

## 实践路径与常见误判

本地最小闭环是安装依赖后运行 `uv run cute-evals run --profile pr --suite all`；默认产物位于 `.eval-runs/pr-all/`，包含 `report.json`、`report.html`、`attempts/01/inspect-logs/` 和每个 Case 的 Trace。新增 Case 时应先满足 schema、明确 `hardGate` 与 metadata role，再用 baseline diff 和 overfit 审计确认没有把 validation/holdout 泄漏进开发集。Sources: [README.md](evals/agent/README.md)、[overfit.py](evals/agent/src/cute_evals/overfit.py)

| 现象 | 正确解释 | 建议动作 |
|---|---|---|
| `unverified` 分数 | 裁判缺失、证据不足或第三方框架异常，不等于任务失败 | 检查 judge 配置；仅 hard gate 或 `--require-judge` 会阻塞 |
| `qualityPassAt1` 高但 `passAt1` 低 | 答案质量通过，但 SLO 或预算失败 | 查看 `max_steps`、`token_budget`、`wall_time` 与 Trace 错误码 |
| baseline regression | 可能是能力退化，也可能是 datasetHash/Judge 变化 | 先检查 `baselineDiff.datasetChanged` 与 `judgeChanged` |
| capability 对照赢、product 对照输 | 两种预算口径回答不同问题 | 分开报告，不要合并成总冠军 |
| 语义 Judge 给出低分 | advisory 诊断，不是官方分数 | 查看证据引用与 limitations，不直接改写 pass@k |
| 公开 Benchmark dry-run 通过 | 仅说明资产与题目可校验 | 许可证未 verified 时不要正式跑分或宣称 official |

调试单个 Case 时，优先从 `report.json` 的 `caseResults[].scores[].evidence` 定位失败分数，再打开对应 `traces/<case-id>/trace.json` 核对事实；需要步骤级可读性时使用 `process-view`，需要多 Agent 归属时使用 `multi-agent-view`，不要在缺少父关系字段时手工补造层级。Sources: [report.py](evals/agent/src/cute_evals/report.py)、[README.md](evals/agent/README.md)、[README.md](evals/agent/README.md)

## 下一步

理解本报告的上游事实源，继续阅读 [执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)；理解 Case 中工具序列、恢复和预算如何映射到运行时行为，继续阅读 [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md)；理解评测库与环境隔离，继续阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)；理解 Judge/API key 与运行环境边界，继续阅读 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。Sources: [README.md](evals/agent/README.md)、[.github/workflows/agent-eval-nightly.yml](.github/workflows/agent-eval-nightly.yml)