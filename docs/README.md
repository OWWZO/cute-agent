# Cute-agent 文档索引

> 本目录是正式文档的唯一入口；Markdown 数量会随文档维护变化，请勿把固定数字当真相源。以 `scripts/check-docs.ps1`、`scripts/check-docs-extended.ps1` 和 `git ls-files docs` 的当前输出为准。
> 最后整理：2026-11-30

## 先看

- 项目说明：[`../README.md`](../README.md)
- Agent / 开发规则：[`../CLAUDE.md`](../CLAUDE.md)
- 文档规范：[`DOCUMENTATION.md`](DOCUMENTATION.md)
- Agent 文档入口与同步规则：[`AGENT-DOC-ENTRY.md`](AGENT-DOC-ENTRY.md)
- 全局文档版本：[`DOCS-VERSION.md`](DOCS-VERSION.md)
- 所有权表：[`ownership.md`](ownership.md)
- 决策索引：[`decisions.md`](decisions.md)
- zread 初稿处理表：[`zread-ingestion-map.md`](zread-ingestion-map.md)
- zread 初始语料索引：[`zread/README.md`](zread/README.md)

说明：`docs/xhs-data-enrichment-task-book.md` 是客户项目边界材料的索引，明确建议移到客户项目目录；它保留在仓库中仅作历史索引，不纳入本项目稳定文档维护节奏。

说明：zread 只使用这一次，其 29 篇原始初稿已移植到 [`zread/2026-11-29-111909/`](zread/2026-11-29-111909/)；后续维护只更新 `docs/`，Agent 不再依赖 `.zread/`。

## 按角色阅读

### 新人后端：7 篇必读

1. [`product/PRODUCT.md`](product/PRODUCT.md)：先知道系统做什么
2. [`product/capability-map.md`](product/capability-map.md)：知道能力对应哪些代码入口
3. [`architecture/module-map.md`](architecture/module-map.md)：知道模块边界和依赖方向
4. [`architecture/data-flow-overview.md`](architecture/data-flow-overview.md)：一页看懂输入到产物
5. [`architecture/request-flow.md`](architecture/request-flow.md)：请求、SSE、Timeline 主链路
6. [`architecture/runtime/README.md`](architecture/runtime/README.md)：运行时状态所有权
7. [`reference/testing-contract.md`](reference/testing-contract.md)：知道哪些不变量有测试保护

### 前端开发必读

- [`product/DESIGN.md`](product/DESIGN.md)
- [`architecture/data-flow-overview.md`](architecture/data-flow-overview.md)
- [`architecture/runtime/sse-stream.md`](architecture/runtime/sse-stream.md)
- [`architecture/timeline-render-contract.md`](architecture/timeline-render-contract.md)
- [`reference/data-dictionary.md`](reference/data-dictionary.md)

### Agent 内核开发必读

- [`architecture/runtime/re-act-loop.md`](architecture/runtime/re-act-loop.md)
- [`architecture/runtime/working-memory-hydrate.md`](architecture/runtime/working-memory-hydrate.md)
- [`architecture/runtime/hitl-resume.md`](architecture/runtime/hitl-resume.md)
- [`architecture/runtime/subagent-spawn.md`](architecture/runtime/subagent-spawn.md)
- [`architecture/runtime/ledger-write.md`](architecture/runtime/ledger-write.md)
- [`rfcs/README.md`](rfcs/README.md)

### 排障人员必读

- [`guides/runbooks/README.md`](guides/runbooks/README.md)
- [`guides/runbooks/sse-no-events.md`](guides/runbooks/sse-no-events.md)
- [`guides/runbooks/hitl-resume-failed.md`](guides/runbooks/hitl-resume-failed.md)
- [`guides/runbooks/replay-missing-events.md`](guides/runbooks/replay-missing-events.md)
- [`guides/runbooks/mcp-timeout.md`](guides/runbooks/mcp-timeout.md)
- [`architecture/known-drift.md`](architecture/known-drift.md)

### Agent 自动维护文档时的必读顺序

统一入口见 [`AGENT-DOC-ENTRY.md`](AGENT-DOC-ENTRY.md)：任务前读哪些文档、任务后如何判断文档影响面、何时更新四个索引、如何运行检查，以及修改代码的 Agent 如何顺手同步文档并自查到“没有新的高价值代码簇需要沉淀”。本文件不再维护第二套 Agent 规则。

## 产品与设计

- [`product/PRODUCT.md`](product/PRODUCT.md)
- [`product/DESIGN.md`](product/DESIGN.md)
- [`product/capability-map.md`](product/capability-map.md)：用户能力到代码入口的地图
- [`product/glossary.md`](product/glossary.md)：项目术语表

## 架构

- [`architecture/README.md`](architecture/README.md)
- [`architecture/data-flow-overview.md`](architecture/data-flow-overview.md)：一页看懂输入到产物的全局数据流
- [`architecture/module-map.md`](architecture/module-map.md)：模块边界与依赖方向
- [`architecture/frontend-architecture.md`](architecture/frontend-architecture.md)：前端路由、流式状态与时间线投影
- [`architecture/request-flow.md`](architecture/request-flow.md)：请求、SSE、Timeline 主链路
- [`architecture/data-model.md`](architecture/data-model.md)：执行事实与迁移边界
- [`architecture/dataquery-rag.md`](architecture/dataquery-rag.md)：数据查询、NL2SQL、向量与 ES 召回
- [`architecture/memory-system.md`](architecture/memory-system.md)：工作记忆、压缩与可选长期记忆
- [`architecture/ltm-curated-memory-and-forks.md`](architecture/ltm-curated-memory-and-forks.md)：内置策展 LTM、flush 与后台 review fork
- [`architecture/mcp-tool-runtime.md`](architecture/mcp-tool-runtime.md)：工具装配、MCP 与 Code Mode 运行时
- [`architecture/browser-relay.md`](architecture/browser-relay.md)：浏览器中继与 BSK WebSocket 协议栈
- [`architecture/evaluation-and-task-review.md`](architecture/evaluation-and-task-review.md)：评测、trace bundle 与任务审查
- [`architecture/auth-and-authorization.md`](architecture/auth-and-authorization.md)：认证、资源 owner 与外部访问安全
- [`architecture/llm-invocation-and-prompt.md`](architecture/llm-invocation-and-prompt.md)：模型调用、Prompt 与失败恢复
- [`architecture/openui-protocol.md`](architecture/openui-protocol.md)：OpenUI / GenUI 协议与修复
- [`architecture/evaluation-gates-and-benchmarks.md`](architecture/evaluation-gates-and-benchmarks.md)：评测门禁与 Benchmark 契约
- [`architecture/workspace-and-artifacts.md`](architecture/workspace-and-artifacts.md)：工作区、产物与预览体系
- [`architecture/ledger-reconciliation.md`](architecture/ledger-reconciliation.md)：孤儿运行对账与启动恢复
- [`architecture/session-preview-contract.md`](architecture/session-preview-contract.md)：会话预览与预览内追问
- [`architecture/catalog-and-admin.md`](architecture/catalog-and-admin.md)：Catalog 与管理后台
- [`architecture/deep-research.md`](architecture/deep-research.md)：DeepSearch 工具链
- [`architecture/subagent-runtime-invariants.md`](architecture/subagent-runtime-invariants.md)：子 Agent 硬上限、并发与权限边界
- [`architecture/plan-mode-and-task-control.md`](architecture/plan-mode-and-task-control.md)：PlanMode 门禁与审批续跑
- [`architecture/llm-stream-failure-diagnostics.md`](architecture/llm-stream-failure-diagnostics.md)：LLM 流式失败诊断链路
- [`architecture/background-wake-and-session-inbox.md`](architecture/background-wake-and-session-inbox.md)：后台唤醒与 Inbox 投递
- [`architecture/live-timeline-envelope-adapter.md`](architecture/live-timeline-envelope-adapter.md)：Live SSE 到 Timeline 信封增强
- [`architecture/semantic-judge-contract.md`](architecture/semantic-judge-contract.md)：Semantic Judge 判定契约
- [`architecture/model-probe-and-selection-gate.md`](architecture/model-probe-and-selection-gate.md)：Responses 探测与模型门禁
- [`architecture/agent-ingress-protocol.md`](architecture/agent-ingress-protocol.md)：Agent 统一入站协议
- [`architecture/dataquery-and-get-data-landing.md`](architecture/dataquery-and-get-data-landing.md)：取数原子工具与右侧问数面板
- [`architecture/benchmark-adapters-and-comparison.md`](architecture/benchmark-adapters-and-comparison.md)：官方 Benchmark 与对照评测
- [`reference/benchmark-official-runners-and-task-servers.md`](reference/benchmark-official-runners-and-task-servers.md)：官方评分器与任务服务器有效性边界
- [`reference/benchmark-adapter-mode-contract.md`](reference/benchmark-adapter-mode-contract.md)：Docker、子集、许可证阻断与契约评分模式
- [`reference/subagent-definition-seed-migration-contract.md`](reference/subagent-definition-seed-migration-contract.md)：子 Agent 种子与前向迁移
- [`reference/agent-preview-identity-snapshot-contract.md`](reference/agent-preview-identity-snapshot-contract.md)：Agent 预览身份快照
- [`reference/cute-tool-sandbox-error-taxonomy.md`](reference/cute-tool-sandbox-error-taxonomy.md)：有状态沙箱错误分类
- [`reference/shell-session-contract.md`](reference/shell-session-contract.md)：exec_command / write_stdin / TaskStop 会话契约
- [`reference/genui-3d-preview-contract.md`](reference/genui-3d-preview-contract.md)：GenUI 3D 预览生命周期
- [`architecture/tool-preview-source-contract.md`](architecture/tool-preview-source-contract.md)：工具预览源与轮次排序
- [`architecture/tool-execution-truthfulness-contract.md`](architecture/tool-execution-truthfulness-contract.md)：工具执行事实真实性判定
- [`architecture/collaboration-mode-and-agent-profile.md`](architecture/collaboration-mode-and-agent-profile.md)：协作模式与 Agent Profile 选择
- [`architecture/cute-tool-service-roles-and-desktop-session.md`](architecture/cute-tool-service-roles-and-desktop-session.md)：cute-tool 服务角色与桌面会话
- [`architecture/llm-usage-and-stream-tool-identity.md`](architecture/llm-usage-and-stream-tool-identity.md)：LLM Usage 记账与流式工具身份
- [`architecture/session-bootstrap-recovery-contract.md`](architecture/session-bootstrap-recovery-contract.md)：会话切换 Bootstrap 恢复协议
- [`architecture/session-trace-merge-contract.md`](architecture/session-trace-merge-contract.md)：运行中历史、实时与预览轨迹合并
- [`architecture/turn-grouping-and-navigation-contract.md`](architecture/turn-grouping-and-navigation-contract.md)：Turn 分组、导航轨与工作时长口径
- [`architecture/background-task-settlement-contract.md`](architecture/background-task-settlement-contract.md)：后台任务结算与父流收口
- [`architecture/judge-benchmark-calibration-contract.md`](architecture/judge-benchmark-calibration-contract.md)：Judge Benchmark 校准
- [`architecture/trajectory-quality-and-trace-views.md`](architecture/trajectory-quality-and-trace-views.md)：产品轨迹质量 Judge
- [`architecture/eval-ops-sampling-and-overfit-contract.md`](architecture/eval-ops-sampling-and-overfit-contract.md)：评测运维采样与过拟合检查
- [`architecture/ltm-curated-memory-and-forks.md`](architecture/ltm-curated-memory-and-forks.md)：策展长期记忆与后台 Fork
- [`architecture/workspace-edit-diff-contract.md`](architecture/workspace-edit-diff-contract.md)：workspace_edit diff 生成与前端渲染
- [`architecture/session-inline-followup-and-task-display-contract.md`](architecture/session-inline-followup-and-task-display-contract.md)：会话内追问与 Todo 任务条展示
- [`architecture/deepsearch-iterative-evidence-contract.md`](architecture/deepsearch-iterative-evidence-contract.md)：DeepSearch 迭代研究证据链
- [`architecture/runtime-close-and-memory-settlement-contract.md`](architecture/runtime-close-and-memory-settlement-contract.md)：回合收口、记忆与通知结算
- [`architecture/plansolve-execution-and-orchestration.md`](architecture/plansolve-execution-and-orchestration.md)：PlanSolve 执行树与协调者编排
- [`architecture/agent-stream-accumulator-contract.md`](architecture/agent-stream-accumulator-contract.md)：流式事件聚合与回放分组
- [`architecture/runtime/tool-batch-and-yield-isolation-contract.md`](architecture/runtime/tool-batch-and-yield-isolation-contract.md)：工具批次并发、取消与让出独占
- [`architecture/run-registry-and-background-task-lifecycle-contract.md`](architecture/run-registry-and-background-task-lifecycle-contract.md)：活跃 Run 与后台任务生命周期
- [`architecture/session-follow-and-live-projection-contract.md`](architecture/session-follow-and-live-projection-contract.md)：会话跟随与活投影生命周期
- [`architecture/deferred-run-launch-gate-contract.md`](architecture/deferred-run-launch-gate-contract.md)：延迟启动闸门
- [`architecture/ledger-timeline-item-projection-contract.md`](architecture/ledger-timeline-item-projection-contract.md)：Ledger Timeline Item 身份与回放装配
- [`architecture/auto-analysis-code-agent.md`](architecture/auto-analysis-code-agent.md)：auto_analysis 代码型数据分析内核
- [`architecture/prompt-assembly-and-digital-employee-contract.md`](architecture/prompt-assembly-and-digital-employee-contract.md)：提示词装配与数字员工契约
- [`architecture/run-budget-and-final-answer-reserve.md`](architecture/run-budget-and-final-answer-reserve.md)：共享运行预算与最终答案预留
- [`architecture/deployment-view.md`](architecture/deployment-view.md)：服务拓扑、端口与配置边界
- [`architecture/known-drift.md`](architecture/known-drift.md)：哪些材料不能直接当真相源
- [`architecture/runtime/README.md`](architecture/runtime/README.md)
- [`architecture/runtime/re-act-loop.md`](architecture/runtime/re-act-loop.md)
- [`architecture/runtime/sse-stream.md`](architecture/runtime/sse-stream.md)
- [`architecture/runtime/hitl-resume.md`](architecture/runtime/hitl-resume.md)
- [`architecture/runtime/subagent-spawn.md`](architecture/runtime/subagent-spawn.md)
- [`architecture/runtime/ledger-write.md`](architecture/runtime/ledger-write.md)
- [`architecture/runtime/working-memory-hydrate.md`](architecture/runtime/working-memory-hydrate.md)
- [`architecture/runtime/hitl-yield-pairing-contract.md`](architecture/runtime/hitl-yield-pairing-contract.md)：HITL 让出配对与提交后发卡
- [`architecture/timeline-render-contract.md`](architecture/timeline-render-contract.md)

## 教程、指南与排障

- [`guides/index.md`](guides/index.md)
- [`guides/tutorials/quick-start.md`](guides/tutorials/quick-start.md)
- [`guides/tutorials/first-change.md`](guides/tutorials/first-change.md)
- [`guides/how-to/local-setup.md`](guides/how-to/local-setup.md)
- [`guides/how-to/run-a-single-test.md`](guides/how-to/run-a-single-test.md)
- [`guides/how-to/regenerate-architecture-diagrams.md`](guides/how-to/regenerate-architecture-diagrams.md)
- [`guides/runbooks/README.md`](guides/runbooks/README.md)
- [`guides/runbooks/migrate-subagent-file-scope.md`](guides/runbooks/migrate-subagent-file-scope.md)：子会话产物迁移到主会话
- [`guides/runbooks/replay-missing-events.md`](guides/runbooks/replay-missing-events.md)
- [`guides/runbooks/mcp-timeout.md`](guides/runbooks/mcp-timeout.md)

## 参考

- [`reference/testing-contract.md`](reference/testing-contract.md)
- [`reference/data-dictionary.md`](reference/data-dictionary.md)
- [`reference/protocol-contracts.md`](reference/protocol-contracts.md)
- [`reference/tools-and-subagents.md`](reference/tools-and-subagents.md)
- [`reference/config-reference.md`](reference/config-reference.md)
- [`reference/api-reference.md`](reference/api-reference.md)：主对话、流、回放、HITL 与运行控制接口
- [`reference/database-schema.md`](reference/database-schema.md)：核心表、字段与迁移入口
- [`reference/tool-catalog.md`](reference/tool-catalog.md)：Agent 工具全集目录
- [`reference/api-catalog.md`](reference/api-catalog.md)：Controller / API 全集目录
- [`reference/event-catalog.md`](reference/event-catalog.md)：事件与帧协议目录
- [`reference/configuration-catalog.md`](reference/configuration-catalog.md)：配置字典
- [`reference/test-suite-map.md`](reference/test-suite-map.md)：测试地图
- [`reference/chatview-refactor-e2e-2026-12-11.md`](reference/chatview-refactor-e2e-2026-12-11.md)：ChatView 重构真实浏览器验收结果
- [`e2e/chatview-e2e-issue-ledger.md`](e2e/chatview-e2e-issue-ledger.md)：ChatView E2E 问题总账（未修复 / 待复验 / 已修复 / 脚本限制）
- [`e2e/chatview-hundred-rounds-final-20261214.md`](e2e/chatview-hundred-rounds-final-20261214.md)：指导消息乐观行修复后的百轮真实浏览器复验
- [`e2e/chatview-200-case-matrix-2026-12-16.md`](e2e/chatview-200-case-matrix-2026-12-16.md)：ChatView 200 组真实浏览器操作矩阵
- [`reference/channel-integration.md`](reference/channel-integration.md)：渠道与 QQ Bot 集成
- [`reference/file-and-image-tools.md`](reference/file-and-image-tools.md)：文件与图片工具链
- [`reference/hitl-cards.md`](reference/hitl-cards.md)：HITL 卡片字段参考
- [`reference/artifact-card-contract.md`](reference/artifact-card-contract.md)：文件卡与 artifactKeys 契约
- [`reference/cute-tool-runtime-contracts.md`](reference/cute-tool-runtime-contracts.md)：cute-tool 运行时契约
- [`reference/e2b-user-sandbox-lifecycle-contract.md`](reference/e2b-user-sandbox-lifecycle-contract.md)：E2B 用户沙箱生命周期与会话隔离
- [`reference/migration-ledger.md`](reference/migration-ledger.md)：数据库迁移链账本
- [`reference/session-capability-toggle.md`](reference/session-capability-toggle.md)：会话级 Skill / MCP 开关
- [`reference/canonical-event-envelope.md`](reference/canonical-event-envelope.md)：Canonical Timeline 事件信封字段
- [`reference/webfetch-cache-and-circuit-breaker.md`](reference/webfetch-cache-and-circuit-breaker.md)：WebFetch 缓存与熔断
- [`reference/session-tree-status-contract.md`](reference/session-tree-status-contract.md)：会话树批量状态契约
- [`reference/llm-failure-classification-contract.md`](reference/llm-failure-classification-contract.md)：LLM 失败分类、取消与用户提示
- [`reference/webfetch-error-taxonomy.md`](reference/webfetch-error-taxonomy.md)：cute-tool WebFetch 结构化错误码
- [`reference/local-collector-script-contract.md`](reference/local-collector-script-contract.md)：独立本地采集脚本边界
- [`reference/featured-conversation-publication-contract.md`](reference/featured-conversation-publication-contract.md)：精选会话公网发布与只读行边界
- [`reference/agent-browser-session-contract.md`](reference/agent-browser-session-contract.md)：Agent Browser 云端会话与凭证脱敏
- [`reference/session-todo-contract.md`](reference/session-todo-contract.md)：会话 Todo 整表替换与持久化一致性
- [`reference/code-interpreter-permission-and-runtime-guard-contract.md`](reference/code-interpreter-permission-and-runtime-guard-contract.md)：代码解释器权限与运行时 I/O 守卫
- [`reference/mcp-progress-routing-contract.md`](reference/mcp-progress-routing-contract.md)：MCP 进度路由与 UI 生命周期
- [`reference/browser-relay-command-policy-contract.md`](reference/browser-relay-command-policy-contract.md)：浏览器中继命令白名单与超时
- [`reference/browserstack-capability-boundary.md`](reference/browserstack-capability-boundary.md)：Cute-BrowserStack 子模块能力边界
- [`reference/session-search-tool-contract.md`](reference/session-search-tool-contract.md)：session_search 四种形态与回退
- [`reference/skill-import-security-and-trust-policy-contract.md`](reference/skill-import-security-and-trust-policy-contract.md)：Skill 导入安全与信任等级
- [`reference/llm-token-and-tool-schema-cache-contract.md`](reference/llm-token-and-tool-schema-cache-contract.md)：Token 估算与工具 Schema 缓存
- [`reference/base-tool-stateless-contract.md`](reference/base-tool-stateless-contract.md)：BaseTool 无状态与描述一致性
- [`reference/working-memory-provider-state-isolation-contract.md`](reference/working-memory-provider-state-isolation-contract.md)：Provider 隐藏状态隔离
- [`reference/bsk-device-authorization-and-token-renewal-contract.md`](reference/bsk-device-authorization-and-token-renewal-contract.md)：BSK 设备授权与续期
- [`reference/llm-prompt-freeze-and-reasoning-split-contract.md`](reference/llm-prompt-freeze-and-reasoning-split-contract.md)：Prompt 冻结、推理拆分与上下文估算
- [`reference/multimodal-agent-tool-contract.md`](reference/multimodal-agent-tool-contract.md)：multimodalagent_tool 流式检索
- [`reference/dataquery-infrastructure-lifecycle-contract.md`](reference/dataquery-infrastructure-lifecycle-contract.md)：DataQuery 基础设施生命周期与 SQL 解析
- [`reference/workspace-browse-tool-contract.md`](reference/workspace-browse-tool-contract.md)：工作区浏览工具路径与预算
- [`reference/outbound-url-guard-contract.md`](reference/outbound-url-guard-contract.md)：出站 URL 校验与 Pinned Fetch
- [`reference/sse-lifecycle-contract.md`](reference/sse-lifecycle-contract.md)：SSE 生命周期与断连检测
- [`reference/tool-argument-normalization-contract.md`](reference/tool-argument-normalization-contract.md)：工具入参归一化安全
- [`reference/benchmark-source-and-budget-contract.md`](reference/benchmark-source-and-budget-contract.md)：Benchmark 来源与预算策略
- [`reference/benchmark-official-runners-and-task-servers.md`](reference/benchmark-official-runners-and-task-servers.md)：官方评分器与任务服务器有效性边界
- [`reference/ltm-memory-fence-and-extraction-contract.md`](reference/ltm-memory-fence-and-extraction-contract.md)：长期记忆围栏、写入守卫与抽取
- [`reference/workspace-image-generation-and-history-contract.md`](reference/workspace-image-generation-and-history-contract.md)：工作台图片生成与历史分页
- [`reference/tool-artifact-registry-contract.md`](reference/tool-artifact-registry-contract.md)：工具产物注册表与去重身份
- [`reference/desktop-preview-url-contract.md`](reference/desktop-preview-url-contract.md)：桌面预览 URL 安全
- [`reference/tool-observation-and-output-budget-contract.md`](reference/tool-observation-and-output-budget-contract.md)：工具模型可见内容块与输出预算
- [`reference/tool-contract.md`](reference/tool-contract.md)：工具契约模型、默认值与运行时消费
- [`reference/hitl-decision-and-resume-api-contract.md`](reference/hitl-decision-and-resume-api-contract.md)：HITL 决策与续跑 API
- [`reference/password-hashing-policy-contract.md`](reference/password-hashing-policy-contract.md)：注册密码哈希策略
- [`reference/session-inbox-payload-contract.md`](reference/session-inbox-payload-contract.md)：Session Inbox payload 编解码
- [`reference/message-copy-and-handoff-field-contract.md`](reference/message-copy-and-handoff-field-contract.md)：Message 复制与 handoff 字段保真
- [`reference/tool-invocation-ledger-recording-contract.md`](reference/tool-invocation-ledger-recording-contract.md)：工具调用账本写入内部契约
- [`reference/react-final-answer-resolution-contract.md`](reference/react-final-answer-resolution-contract.md)：终答解析规则
- [`reference/qqbot-channel-identity-and-security-contract.md`](reference/qqbot-channel-identity-and-security-contract.md)：QQ Bot 身份与连接安全
- [`reference/mrag-recall-evaluation-and-retrieval-resilience-contract.md`](reference/mrag-recall-evaluation-and-retrieval-resilience-contract.md)：MRAG 召回评测与检索韧性
- [`reference/tool-invocation-replay-projectors-contract.md`](reference/tool-invocation-replay-projectors-contract.md)：工具调用回放投影器
- [`reference/canvas-publish-contract.md`](reference/canvas-publish-contract.md)：HTML 画布发布、参数抢救与链接探活
- [`reference/openui-intent-repair-contract.md`](reference/openui-intent-repair-contract.md)：OpenUI 意图修复执行器约束
- [`reference/composer-model-selection-contract.md`](reference/composer-model-selection-contract.md)：Composer 模型选择与思考能力推断
- [`reference/skill-script-runtime-contract.md`](reference/skill-script-runtime-contract.md)：Skill 脚本隔离执行与产物上传
- [`reference/skill-script-runtime-contract.md`](reference/skill-script-runtime-contract.md)：Skill 脚本隔离执行与产物上传
- [`reference/task-stop-and-child-cancellation-contract.md`](reference/task-stop-and-child-cancellation-contract.md)：TaskStop 与子 Agent 递归取消
- [`reference/workbuddybench-docker-verifier-contract.md`](reference/workbuddybench-docker-verifier-contract.md)：WorkBuddyBench Docker 验证器
- [`reference/composer-attachment-upload-contract.md`](reference/composer-attachment-upload-contract.md)：Composer 附件上传队列与正文占位符绑定
- [`reference/e2b-desktop-template-startup-contract.md`](reference/e2b-desktop-template-startup-contract.md)：E2B Desktop 模板启动与自检
- [`reference/mrag-document-parsing-contract.md`](reference/mrag-document-parsing-contract.md)：MRAG 文档解析外部服务契约
- [`reference/eval-service-api.md`](reference/eval-service-api.md)：评测服务异步作业 API
- [`reference/tool-catalog-task-submission.md`](reference/tool-catalog-task-submission.md)：工具目录 OpenCLI 任务提交
- [`reference/task-review-action-and-evidence-contract.md`](reference/task-review-action-and-evidence-contract.md)：Task Review 行动项与证据定位
- [`reference/skill-package-frontmatter-and-script-contract.md`](reference/skill-package-frontmatter-and-script-contract.md)：Skill 包解析与安全写回
- [`reference/file-service-artifact-publishing-contract.md`](reference/file-service-artifact-publishing-contract.md)：文件服务与产物发布契约
- [`reference/e2b-skill-sync-contract.md`](reference/e2b-skill-sync-contract.md)：E2B 会话内 Skill 增量同步
- [`reference/remote-tool-artifact-adapter-contract.md`](reference/remote-tool-artifact-adapter-contract.md)：远端工具产物适配与 Browser Viewport
- [`reference/deferred-tool-discovery-contract.md`](reference/deferred-tool-discovery-contract.md)：延迟工具目录与 ToolSearch 三件套
- [`reference/cli-artifact-capture-contract.md`](reference/cli-artifact-capture-contract.md)：CLI 产物捕获与物化
- [`reference/history-pagination-cursor-contract.md`](reference/history-pagination-cursor-contract.md)：会话历史 Keyset 游标分页
- [`reference/session-preferences-contract.md`](reference/session-preferences-contract.md)：会话偏好持久化
- [`reference/replay-timing-contract.md`](reference/replay-timing-contract.md)：回放与流式计时
- [`reference/context-usage-contract.md`](reference/context-usage-contract.md)：上下文用量分段与计量
- [`reference/tool-call-intent-contract.md`](reference/tool-call-intent-contract.md)：代码型工具调用 intent 字段
- [`reference/agent-tool-reload-state-contract.md`](reference/agent-tool-reload-state-contract.md)：Agent 级工具重载状态隔离
- [`reference/workspace-archive-api.md`](reference/workspace-archive-api.md)：会话工作区整包下载 API
- [`reference/websearch-provider-routing-contract.md`](reference/websearch-provider-routing-contract.md)：WebSearch 多 Provider 路由
- [`reference/local-dev-script-contract.md`](reference/local-dev-script-contract.md)：本地一键启动脚本编排
- [`reference/mrag-workspace-contract.md`](reference/mrag-workspace-contract.md)：MRAG 多模态知识库工作台
- [`reference/sop-workspace-and-recall-contract.md`](reference/sop-workspace-and-recall-contract.md)：SOP 工作台与 PlanSOP 召回
- [`reference/composer-prompt-context-contract.md`](reference/composer-prompt-context-contract.md)：Composer Prompt 上下文尾块
- [`reference/skill-discovery-index-and-refresh-contract.md`](reference/skill-discovery-index-and-refresh-contract.md)：Skill 发现、索引与刷新缓存
- [`reference/mcp-prompt-and-completion-contract.md`](reference/mcp-prompt-and-completion-contract.md)：MCP Prompt、Completion 与运行时状态
- [`reference/channel-terminal-push-contract.md`](reference/channel-terminal-push-contract.md)：渠道终答直推与附件推送
- [`reference/frontend-file-preview-contract.md`](reference/frontend-file-preview-contract.md)：统一文件预览类型与面板分派
- [`reference/agent-tree-visualization-contract.md`](reference/agent-tree-visualization-contract.md)：Agent 树可视化布局与交互
- [`reference/auth-session-and-refresh-contract.md`](reference/auth-session-and-refresh-contract.md)：认证会话与刷新令牌轮换
- [`reference/ab-experiment-cell-contract.md`](reference/ab-experiment-cell-contract.md)：A/B 实验 Cell、指纹与重试
- [`reference/mcp-cooldown-probe-scheduler-contract.md`](reference/mcp-cooldown-probe-scheduler-contract.md)：MCP 冷却探测调度
- [`reference/e2b-session-context-verification-contract.md`](reference/e2b-session-context-verification-contract.md)：E2B 会话上下文隔离验证
- [`reference/mcp-input-required-resume-contract.md`](reference/mcp-input-required-resume-contract.md)：MCP InputRequired 隐藏续跑与 fail-closed 恢复
- [`reference/evaluation-trace-contract.md`](reference/evaluation-trace-contract.md)：评测 Trace 1.1 与缓存效率口径
- [`reference/browser-pairing-and-internal-rpc-contract.md`](reference/browser-pairing-and-internal-rpc-contract.md)：浏览器配对与内部 RPC 安全
- [`reference/command-execution-boundary-contract.md`](reference/command-execution-boundary-contract.md)：远端 Bash 与宿主 CLI 安全边界
- [`reference/agent-comparison-runner-contract.md`](reference/agent-comparison-runner-contract.md)：Cute / Codex 对照评测运行器
- [`reference/html-preview-element-picker-contract.md`](reference/html-preview-element-picker-contract.md)：HTML 预览元素拾取协议
- [`reference/startup-assembly-boundary.md`](reference/startup-assembly-boundary.md)：启动期装配与初始化边界
- [`reference/background-agent-mailbox-contract.md`](reference/background-agent-mailbox-contract.md)：后台 Agent 邮箱与通知控制面
- [`reference/llm-retry-and-model-fallback-contract.md`](reference/llm-retry-and-model-fallback-contract.md)：LLM 重试与模型 fallback
- [`reference/continuity-and-memory-evaluation-contract.md`](reference/continuity-and-memory-evaluation-contract.md)：连续性与长期记忆评测
- [`reference/agent-executor-capacity-contract.md`](reference/agent-executor-capacity-contract.md)：Agent 执行器容量与拒绝
- [`reference/subagent-definition-admin-contract.md`](reference/subagent-definition-admin-contract.md)：子 Agent 定义管理
- [`reference/badcase-draft-and-replay-contract.md`](reference/badcase-draft-and-replay-contract.md)：Badcase 草稿与回放闭环
- [`reference/evaluation-framework-scorers-contract.md`](reference/evaluation-framework-scorers-contract.md)：第三方评分器归一化
- [`product/feature-matrix.md`](product/feature-matrix.md)：用户可见功能全集
- [`COVERAGE-MATRIX.md`](COVERAGE-MATRIX.md)：文档覆盖总账
- [`dev-ops/observability.md`](dev-ops/observability.md)：Prometheus、Grafana、ELK、CI 与本机脚本入口

## 正式设计记录（RFC）

- [`rfcs/README.md`](rfcs/README.md)
- [`rfcs/0001-execution-ledger-as-source-of-truth.md`](rfcs/0001-execution-ledger-as-source-of-truth.md)
- [`rfcs/0002-child-session-replay-boundary.md`](rfcs/0002-child-session-replay-boundary.md)
- [`rfcs/0003-dual-llm-protocol-fail-closed.md`](rfcs/0003-dual-llm-protocol-fail-closed.md)

## 计划

- [`plans/active/`](plans/active/)
- [`plans/active/2026-11-29-documentation-depth-and-evidence-plan.md`](plans/active/2026-11-29-documentation-depth-and-evidence-plan.md)：文档深度化与证据化计划
- [`plans/active/2026-12-07-conversation-identity-and-capability-readiness-plan.md`](plans/active/2026-12-07-conversation-identity-and-capability-readiness-plan.md)：会话身份、草稿模型与能力就绪彻底修复计划
- [`plans/active/2026-12-09-zcode-aligned-conversation-architecture-refactor-plan.md`](plans/active/2026-12-09-zcode-aligned-conversation-architecture-refactor-plan.md)：对齐 ZCode 的会话数据层重构计划
- [`plans/active/2026-12-09-conversation-architecture-status.md`](plans/active/2026-12-09-conversation-architecture-status.md)：会话数据层重构现状（032 Spec + ZCode 计划）
- [`plans/active/2026-12-09-resultmap-retirement-typed-stream-event-plan.md`](plans/active/2026-12-09-resultmap-retirement-typed-stream-event-plan.md)：ResultMap 退役与 ZCode 式类型化流事件重构计划
- [`plans/active/2026-12-10-session-restore-control-authority-and-subagent-entry-plan.md`](plans/active/2026-12-10-session-restore-control-authority-and-subagent-entry-plan.md)：会话刷新恢复、控制态单一事实源与子 Agent 入口收敛计划
- [`plans/active/2026-12-10-llm-retry-and-tool-warning-repair-plan.md`](plans/active/2026-12-10-llm-retry-and-tool-warning-repair-plan.md)：LLM 502 重试与工具告警根因修复计划
- [`plans/active/2026-12-10-session-stream-connection-budget-root-fix-plan.md`](plans/active/2026-12-10-session-stream-connection-budget-root-fix-plan.md)：会话实时链路连接预算、单一传输与懒加载根治计划
- [`plans/active/2026-12-12-e2b-workspace-sync-p1-ledger-and-quarantine-plan.md`](plans/active/2026-12-12-e2b-workspace-sync-p1-ledger-and-quarantine-plan.md)：E2B 工作区同步逐文件记账、Partial 账本与失败隔离计划
- [`plans/active/2026-12-12-file-event-artifact-row-and-screenshot-preview-p1-plan.md`](plans/active/2026-12-12-file-event-artifact-row-and-screenshot-preview-p1-plan.md)：file 事件不再生成时间线文件卡与截图预览自包含计划
- [`plans/active/2026-12-13-workspace-preview-freshness-and-cache-plan.md`](plans/active/2026-12-13-workspace-preview-freshness-and-cache-plan.md)：Workspace 文件预览新鲜度与高性能缓存计划
- [`plans/active/2026-12-13-code-mode-failure-visibility-and-bsk-doc-alignment-plan.md`](plans/active/2026-12-13-code-mode-failure-visibility-and-bsk-doc-alignment-plan.md)：Code Mode 失败可见性、bsk 文档对齐、ToolCall 直连转发与 OpenUI 组件索引计划
- [`plans/active/2026-12-13-e2b-workspace-sync-resilience-plan.md`](plans/active/2026-12-13-e2b-workspace-sync-resilience-plan.md)：E2B 工作区回传的 Windows 替换重试、提交段细粒度锁与失败降级计划
- [`plans/active/2026-12-14-uncommitted-changes-ocr-remediation-plan.md`](plans/active/2026-12-14-uncommitted-changes-ocr-remediation-plan.md)：2026-12-14 未提交改动 OCR 审查修复方案（不含性能项）
- [`plans/active/2026-12-14-zcode-agent-roster-and-background-result-alignment-plan.md`](plans/active/2026-12-14-zcode-agent-roster-and-background-result-alignment-plan.md)：ZCode 式会话级 Agent 名册与后台结果轮次对齐移植计划
- [`plans/active/2026-12-14-turn-replay-display-plan.md`](plans/active/2026-12-14-turn-replay-display-plan.md)：单轮执行轨迹回放（只读展示）开发计划：复用同一渲染链路与子 Agent 树
- [`plans/active/2026-12-16-tool-card-display-protocol-and-legacy-removal-plan.md`](plans/active/2026-12-16-tool-card-display-protocol-and-legacy-removal-plan.md)：工具卡 Display 协议与旧前端结构彻底移除计划
- [`plans/active/2026-12-16-canonical-single-source-legacy-removal-plan.md`](plans/active/2026-12-16-canonical-single-source-legacy-removal-plan.md)：会话展示单一事实源与旧 chatList/CHAT.Task 链路彻底移除计划
- [`plans/active/2026-12-18-composer-asset-placeholder-protocol-plan.md`](plans/active/2026-12-18-composer-asset-placeholder-protocol-plan.md)：Composer 附件占位符与工作区资产引用协议计划
- [`plans/active/2026-12-18-e2b-pty-exec-session-plan.md`](plans/active/2026-12-18-e2b-pty-exec-session-plan.md)：E2B PTY Exec Session 与 Codex 式 exec_command 改造计划
- [`plans/active/2026-12-19-e2b-shell-recovery-and-file-streaming-plan.md`](plans/active/2026-12-19-e2b-shell-recovery-and-file-streaming-plan.md)：E2B Shell 会话收尾与文件流式传输开发计划
- [`plans/active/2026-12-19-outbox-callback-and-external-event-gateway-plan.md`](plans/active/2026-12-19-outbox-callback-and-external-event-gateway-plan.md)：Shell 完成事件回调 Outbox 与 Java 通用外部事件入口开发计划
- [`plans/active/2026-12-20-websearch-time-image-metadata-and-deepsearch-favicon-plan.md`](plans/active/2026-12-20-websearch-time-image-metadata-and-deepsearch-favicon-plan.md)：WebSearch 时间筛选、图片 URL、来源元数据与 DeepSearch 对齐计划
- [`plans/active/2026-12-21-shell-completion-auth-tty-and-outbox-retry-repair-plan.md`](plans/active/2026-12-21-shell-completion-auth-tty-and-outbox-retry-repair-plan.md)：Shell Completion 鉴权、TTY 后台命令完成回调与 Outbox 重试分类根治计划
- [`plans/active/2026-12-21-runtime-resource-budget-and-terminal-state-repair-plan.md`](plans/active/2026-12-21-runtime-resource-budget-and-terminal-state-repair-plan.md)：运行期资源预算、有界输入与终态正确性根治计划
- [`plans/archive/`](plans/archive/)
- [`plans/archive/2026-12/2026-12-07-get-data-streaming-workspace-integration-plan.md`](plans/archive/2026-12/2026-12-07-get-data-streaming-workspace-integration-plan.md)：get_data 流式展示与主对话工作区集成计划（已完成）
- [`plans/MIGRATION-MAP.md`](plans/MIGRATION-MAP.md)
- [`plans/archive/superpowers/`](plans/archive/superpowers/)
- [`plans/archive/2026-05/ui-animation/`](plans/archive/2026-05/ui-animation/)

## 指南与参考

- [`dev-ops/ubuntu/README.md`](dev-ops/ubuntu/README.md)
- [`dev-ops/ubuntu/server-bundle/README.md`](dev-ops/ubuntu/server-bundle/README.md)
- [`dev-ops/server-bundle-packaging-contract.md`](dev-ops/server-bundle-packaging-contract.md)：server-bundle payload 与模板渲染边界
- [`dev-ops/pr-ocr-review-contract.md`](dev-ops/pr-ocr-review-contract.md)：PR 自动代码审查触发、权限与边界
- [`dev-ops/http-client-capacity-and-metrics-contract.md`](dev-ops/http-client-capacity-and-metrics-contract.md)：共享 OkHttp 容量与指标
- [`dev-ops/model-connection-testing-contract.md`](dev-ops/model-connection-testing-contract.md)：模型连接测试与 Responses probe 边界
- [`dev-ops/evaluation-ci-contract.md`](dev-ops/evaluation-ci-contract.md)：评测 CI 触发与证据门禁
- [`code-mode.md`](code-mode.md)
- [`specs/031-dual-llm-protocol/quickstart.md`](../specs/031-dual-llm-protocol/quickstart.md)：Chat Completions / Responses 双协议、MCP 现代化和工具流式验证
- [`spec-kit-codex-guide.md`](spec-kit-codex-guide.md)
- [`Elasticsearch-配置说明.md`](Elasticsearch-配置说明.md)
- [`host-script-unified-js-tool-design.md`](host-script-unified-js-tool-design.md)
- [`host-script-walkthrough.md`](host-script-walkthrough.md)
- [`llm-fallback-timeout-handoff.md`](llm-fallback-timeout-handoff.md)

## 历史计划与待归档

- [`agent-plans/`](agent-plans/)
- [`zcode-tool-ui/README.md`](zcode-tool-ui/README.md)
- [`zcode-ui-polish/PLAN.md`](zcode-ui-polish/PLAN.md)
- [`async-subagent-result-auto-continuation-plan.md`](async-subagent-result-auto-continuation-plan.md)
- [`background-task-lost-recovery-plan.md`](background-task-lost-recovery-plan.md)
- [`hitl-resume-restore-plan.md`](hitl-resume-restore-plan.md)
- [`subagent-child-session-plan.md`](subagent-child-session-plan.md)
- [`subagent-child-session-handover.md`](subagent-child-session-handover.md)
- [`e2b-user-sandbox-implementation-plan.md`](e2b-user-sandbox-implementation-plan.md)
- [`e2b-user-sandbox-tasks.md`](e2b-user-sandbox-tasks.md)
- [`zcode-session-subscription-migration-plan.md`](zcode-session-subscription-migration-plan.md)
- [`zcode-session-subscription-migration-survey.md`](zcode-session-subscription-migration-survey.md)
- [`module-depth-review-2026-10-17.md`](module-depth-review-2026-10-17.md)

## 非本项目内容

- [`xhs-data-enrichment-task-book.md`](xhs-data-enrichment-task-book.md)：小红书客户数据补全任务，建议移到客户项目目录。

## 特性与变更

- `specs/`：已经落地的特性契约，索引见 [`../specs/README.md`](../specs/README.md)
- `openspec/changes/`：未完成变更提案
- [`openspec/changes/archive/`](../openspec/changes/archive/)：已完成变更提案

### 031 双协议与模型上下文协议运行默认值

- `api_mode` 缺省为 `responses`；Chat Completions 作为显式降级或兼容分支。
- Responses 的 `provider_state_json` 只用于同一 `apiId + model + protocol` 的隐藏续接；缺失、损坏或不匹配时 fail closed，不自动降级到 Chat Completions。
- MCP `clientScope` 缺省为 `SHARED`，可选 `PER_REQUEST`、`CUSTOM`；旧 MCP 配置无需补齐新字段。
- MCP `InputRequiredResult` 复用现有 HITL，`requestState` 只保存到隐藏 resume context，不进入 SSE、用户消息或公开历史。
- 上线前执行 `db/migrations/20261122_dual_llm_mcp_streaming.sql`；该迁移是增量的，可重复部署前先备份数据库。
- 工具参数 delta、MCP progress 和脱敏预览只用于实时 UI，不进入 ToolInvocation 或 Execution Ledger 的历史事实。
