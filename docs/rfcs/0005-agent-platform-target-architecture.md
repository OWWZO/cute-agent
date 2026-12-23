---
title: Cute-agent 目标架构与分阶段演进
type: decision
status: proposed
owner: wwz
created: 2026-12-23
last_reviewed: 2026-12-23
verified_commit: b8c1cc1cd
scope: 产品控制、Java Agent Runtime、执行节点、数据、前端、评测与部署
supersedes:
superseded_by:
---

# Cute-agent 目标架构与分阶段演进

- ADR 编号：`0005`
- 决策状态：`proposed`，等待架构验证，尚未替代现有契约。
- 复审日期：2027-01-23（暂定），或在首轮跨节点故障实验完成时提前复审。
- 关联计划为 [产品演进路线](../product/product-evolution-review.md) 第 9 节和本文第 11 节。工作区细化见 [ADR 0006](0006-shared-sandbox-workspace.md)。

## 1. 背景

希望同一套代码支持个人单机部署、团队、云端长期任务、个人设备和移动端接管。用一个两小时的调研任务检验架构。用户关页后还能继续，手机能检查进度，API 滚动发布不会打断执行，算力节点失效后可在安全位置接手，用户中途可补充要求，最终成果在沙箱销毁后仍可取回。未确认的外部写操作应暂停核实。

现有 Java 多模块、执行账本、工作记忆、子会话、Session Inbox、HITL、Python 工具和浏览器接入值得保留。主要问题是活跃对象依赖进程、文件和沙箱绑定依赖部署位置、长请求断开时难确认实际结果、用户目标与具体执行缺少独立生命周期。前端、部署、数据库迁移和评测入口的具体观察见 [工程审查](../product/product-evolution-review.md#7-工程审查与发布验证)。

## 证据基线

- 代码基线 `b8c1cc1cd`，以下路径仅支撑现状判断。
- 核对日期 2026-12-23。静态审查未做负载、重启和多节点实测。
- 主要代码入口 `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`、`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`、`Cute-agent-app/src/main/java/org/wwz/ai/config/RunSettlementWatchdog.java`。
- 关键数据表 / 事件字段 `ai_agent_dialogue_run.boot_id`、`heartbeat_at`、`ai_agent_session_inbox.idempotency_key`、`lease_until_ms`、`ai_agent_background_task`、`ai_agent_artifact`、`itemId`、`eventSeq`。
- 保护测试 `Cute-agent-app/src/test/java/org/wwz/ai/config/RunSettlementWatchdogTest.java`、`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/run/AgentRunStopApplicationServiceTest.java`、`Cute-agent-case/src/test/java/org/wwz/ai/application/agent/conversation/ConversationProjectionParityTest.java`。现有测试未证明本提案的跨节点保证。
- 已知漂移请查 [登记表](../architecture/known-drift.md)。下文新角色、数据与接口均为目标设计。保持 [执行账本决策](0001-execution-ledger-as-source-of-truth.md)。

## 2. 决策与全景

保留 Java、MySQL、Python、React 和现有 TypeScript 浏览器栈。Java 产品层按业务划分模块，Agent 运行为独立角色，控制面通过持久化命令协调执行。Python 文件服务可独立部署，专业计算移至独立 Worker 或沙箱。共享文件系统保存可变工作目录，正式交付保存可追溯版本。各角色能同机部署，也能按负载分别扩展。

```mermaid
flowchart TB
    Clients["Web · 桌面 · 手机 · IM · Open API"] --> Gateway["统一接入 · 认证 · 限流 · HTTPS / SSE / WSS"]
    Gateway --> API["Java API · 项目 / 任务 / 会话 / 成果 / 授权 / 配额"]
    API --> DB[("MySQL · 业务状态 / 执行账本 / 任务与事件")]
    DB <--> Scheduler["Java Scheduler · 触发 / 分配 / 租约 / 恢复"]
    Scheduler --> Queue["可领取的执行请求"]
    Queue --> Agent["Java Agent Worker × N · 推理 / 规划 / 调用 / 自检"]
    Agent --> DB
    DB --> Events["事件投递与投影 · 唤醒 / 进度 / 通知"]
    Events --> Gateway
    Agent --> Models["模型网关 · 路由 / 限流 / 计量"]
    Agent --> Hosts["工具契约 · 执行主机选择 · 授权"]
    Hosts --> CPU["算力池 · 隔离沙箱 / 命令 / 计算"]
    Hosts --> Browser["浏览器 · 真实登录态 / 云浏览器"]
    Hosts --> Device["本地设备 · 内网执行端"]
    Hosts --> Tools["Python 专业 Worker / MCP / 外部工具"]
    API --> Files["Python 文件服务 · 接收 / 预览 / 发布"]
    CPU --> FS[("共享工作区")]
    Files --> FS
    Files --> Objects[("正式成果版本与归档")]
    API --> Quality["质量平台 · 复盘 / 离线评测 / A/B"]
    API --> Index["记忆与知识检索 · 向量 / 全文索引"]
```

图中的箭头表示业务依赖。任务队列初期可用 MySQL 表实现，网关、调度器与执行器也可以先合并启动。缓存、密钥管理、日志、指标与链路追踪横跨各层。长任务完成以持久记录和确认结果为准，HTTP 连接仅承担通信。

## 3. 业务对象和状态归属

| 对象 | 管理方与职责 |
|---|---|
| Workspace / Project | 工作空间管理用户与团队资源，项目归集资料、会话、任务、自动化、记忆和成果。临时对话可以不选项目 |
| Task / Acceptance | 产品任务保存目标、预算、依赖、状态、验收规则和用户决定。一次目标可经历多轮执行 |
| Session / Turn / Run | 会话管理交流上下文，一轮可因 HITL 等产生多个 Run。一次会话可能包含多个目标，一个任务允许关联后续会话 |
| SubTask / Todo | 业务子目标、后台子 Agent 的执行、会话 Todo 各有职责。用关联标识衔接，避免用 Todo 完成推断业务交付 |
| Attempt / Checkpoint | 调度模块保存执行尝试、执行权、恢复点与操作确认，关联真实 Run 和工具调用 |
| Execution Ledger | 保留 Session、Run、模型、工具、时间线与交付关联的执行事实，历史回放继续从账本投影 |
| Working Memory / Memory | 工作记忆为下一步推理提供上下文，长期记忆由用户控制来源、范围和期限。页面历史读取账本 |
| Artifact / Version | Java 成果模块管理归属、权限、逻辑版本和交付引用。Python 文件服务负责内容、存储操作和可读性验证 |
| Automation | 保存触发方式、授权期限、执行范围、去重键和通知策略，每次触发产生可审计任务 |
| Execution Host | 调度模块管理设备、能力、租约和资源归属，执行端报告真实负载、进程与环境状态 |
| Billing / Quality | 费用模块统计模型与外部资源用量。验收模块产出逐项结论，Task 根据结论与用户决定变更交付状态 |

每项共享业务事实由一个模块写入。调度器可在数据库事务内登记任务变更和待发送事件。消费者按事件标识去重，重复通知不能创建第二次外部操作。高频文本增量可合并，关键状态需可补读。实时页面保留 `itemId` 身份和 `eventSeq` 游标语义。

## 4. Java 模块与部署角色

保留 `Cute-agent-api`、`Cute-agent-trigger`、`Cute-agent-case`、`Cute-agent-domain`、`Cute-agent-infrastructure`、`Cute-agent-types`、`Cute-agent-app` 当前依赖规则。优先在现有分层中按业务包集中职责和测试。根据独立发布、资源隔离和协作需求决定何时拆 Maven 工程。

```text
applications
  cute-api-app          对外业务、查询、接入、实时连接
  cute-scheduler-app    定时与事件触发、优先级、配额、租约、故障处理
  cute-worker-app       Java Agent Runtime 实际运行
modules
  identity              组织、成员、授权和审计
  workspace             项目和资料范围
  task                  目标、依赖、生命周期
  conversation          会话、命令与实时投影
  agent-runtime         推理循环、规划、子 Agent
  execution             执行主机、领取、取消与恢复
  ledger                执行事实与历史查询
  model / tool          模型网关、工具定义、风险和调用协议
  artifact              文件归属、成果、版本、交付
  memory / knowledge    上下文、长期记忆、知识与检索
  automation            条件、事件和时间触发
  notification          站内消息、QQ、其他渠道
  quality / billing     验收、修复、复盘、用量与费用
integrations
  llm-providers / python-runtime / browser-stack / local-executor
  sandbox / object-storage / mcp
shared-kernel           只放跨领域语义完全一致的基础类型
```

以任务模块为例，公开入口描述创建、停止和继续，应用层编排，领域层负责状态转换与业务规则，基础设施承载持久化和投递。跨模块通过明确操作改变业务状态。Agent Runtime 接收分配后的预算和权限，套餐逻辑留在计费模块。工具节点报告结果，用户任务终态由任务模块判定。文件服务无需理解推理策略。评测只读取获授权的证据。

单机可让三个 Java 角色同进程，外加 MySQL、Python 文件与工具服务、本地目录和所需沙箱。云端按请求并发扩 API、按在途任务扩 Agent Worker、按 CPU / GPU / 内存分别扩计算池，浏览器池按会话和设备约束调度。原讨论的三台 API、两台调度、若干执行节点仅作示意。多调度节点需要竞争领取与触发去重，实例数靠容量测试决定。

## 5. 任务领取、状态转换与故障恢复

```mermaid
stateDiagram-v2
    [*] --> CREATED
    CREATED --> QUEUED
    QUEUED --> RUNNING
    RUNNING --> WAITING_INPUT
    RUNNING --> WAITING_RESOURCE
    RUNNING --> WAITING_CHILDREN
    WAITING_INPUT --> QUEUED
    WAITING_RESOURCE --> QUEUED
    WAITING_CHILDREN --> QUEUED
    RUNNING --> RECOVERING
    RECOVERING --> QUEUED
    RECOVERING --> WAITING_INPUT
    RECOVERING --> FAILED
    RUNNING --> VERIFYING
    VERIFYING --> REPAIRING
    REPAIRING --> QUEUED
    VERIFYING --> SUCCEEDED
    VERIFYING --> PARTIAL
    VERIFYING --> FAILED
    RUNNING --> CANCELLING
    CANCELLING --> CANCELLED
```

图示主路径。运行失败可进入恢复或失败，排队、等待、修复和验收期间也应能取消。没有在途工作时可以直接确认取消。需要用户输入时记录决定，释放不必占用的执行资源，恢复时创建关联尝试。部分交付保留原始缺口，继续补做时记录新尝试。任务状态与当前 `ai_agent_dialogue_run.status` 分层管理。

1. **提交。** Java 校验身份、目标、权限、配额和客户端命令 ID。事务写入任务、调度请求和待投递事件，返回可查询标识。继续分离 POST 提交和 GET SSE 观察。
2. **领取。** 先按队列、优先级、用户公平性与可运行时间筛选。可用 MySQL 短事务锁定候选行，跳过被其他消费者锁住的行，写入节点、尝试 ID、执行权版本、心跳与到期时间后立即提交。等待模型和工具时不持有事务。监控长时间未获分配的任务。
3. **执行。** Worker 续租，调用工具前检查权限、预算、取消和当前执行权。过程、子任务和关键回执关联账本。任务、步骤、工具操作分别拥有稳定标识。消息可重复投递，处理需幂等。
4. **停止。** 入口先校验任务和请求归属，持久化停止意图，通知持有者及其子任务树，终止模型请求、工具进程与远端资源。未确认停止时显示正在停止或待核实。只有执行体已退出或安全隔离后才能确认停止并完成结算。
5. **接管。** 例中 `task-10086` 由 `worker-03` 持有第 7 版执行权，第二次尝试已到第 16 步。心跳过期后新节点通过条件更新取得第 8 版。旧节点迟到的状态更新、文件发布和计费请求必须核对版本与操作 ID。租约失效本身不能阻止旧进程继续写盘，必须撤销写入能力或隔离输出，详见 ADR 0006。
6. **完成。** 验收文件、来源、数量、后台子任务与原始要求，必要时限次修复。提交结果与通知，重放消息时按交付版本去重。发生无法判明的外部操作先转人工核实。

### 恢复点保存什么

保存任务目标和修订、计划与当前阶段、工作记忆位置、已完成步骤、子任务状态、已确认工具结果、输入和输出版本、浏览器与沙箱引用、累计预算、模型与工具版本。恢复时重新确认环境可用性。避免恢复过期授权、失效链接和旧连接。运行时对象和连接保留在本机内存即可。

例如第 8 步完成 Excel、第 9 步开始 PDF 时宕机。恢复时检查已发布 Excel 的版本、可读性与输入是否变化。通过后继续 PDF 和验收。查询和读取可以有限重试，纯计算按输入版本复用，修改文件核对版本。邮件、订单、表单等先查询外部状态。无法确认是否生效时暂停，重放历史记录不得再次触发外部操作。

## 6. Agent 引擎与多语言工具

主过程为理解目标、选择策略、制定计划、构建上下文、模型推理、工具调用、观察、核验、修复和最终结算。简单问题跳过不需要的步骤。长任务可以让出执行权并等待外部决定。

| 引擎能力 | 负责的决策 |
|---|---|
| 上下文与模型网关 | 压缩、召回、供应商接入、模型选择、降级、流控、用量 |
| 工具与权限 | 发现、参数与结果校验、审批、并发、超时、取消、观察预算 |
| 子 Agent 协调 | 任务分配、依赖、结果聚合、子树预算、失败与停止传播 |
| 恢复与结算 | 检查点、重复操作判断、资源释放、最后状态与账本 |
| 质量 | 程序验证、独立评价、修复建议与次数上限 |

Python 文件服务负责上传、预览、内容校验和发布。研究、搜索、统计、文档、图像、视频、音频、OCR、科学计算和评测算法可作为独立 Python 包或 Worker 运行。DeepSearch 内部可以自行迭代，Java 统一掌握整体目标、预算和取消。Python 运行库按公共协议、研究、分析、文档、多模态和沙箱适配组织。文件服务无需启动所有计算依赖。

统一工具声明覆盖名称与版本、输入输出 Schema、权限与风险、审批、执行环境、并发、超时、重试、副作用、取消、模型可见内容、用户展示、产物类型和检查方式。新增普通工具的目标是只扩展声明、适配实现和测试。用当前 `ToolContractRegistry` 与 `ToolExecutionPipeline` 作为演进入口。以下为设计示例。

```yaml
name: cad_generate_drawing
version: 1
runtime: desktop
capabilities: [autocad, filesystem]
permissions: {risk: medium, approval: required}
execution: {timeoutSeconds: 300, concurrent: false, retry: conditional}
output: {artifacts: [dwg, pdf]}
verification: [file_exists, file_readable, drawing_structure_valid]
```

跨语言协议一并定义请求、响应、错误分类、进度事件、取消确认、操作查询、授权范围、文件引用和版本。自动生成类型或做双方契约测试。短操作可用同步 HTTP，长操作返回操作 ID，支持断线查状态和恢复进度。只在实测通信开销影响目标时考虑 gRPC。

引擎测试可注入确定的模型、工具、时钟与存储。模拟模型先搜索、工具返回三个来源、模型再要求写文件、上传失败、重试或停止、最后验收，验证账本和用户状态，无需真实 Web、浏览器或计费模型。

## 7. 执行主机与权限

Java 选择执行主机时先检查数据范围、外部影响和用户授权，再看依赖、资源、在线状态与成本。桌面与浏览器通过受控双向连接接收命令。设备报告操作系统、能力、可访问目录、并发限制与授权期限。用户可以查看、暂停和撤销。

| 环境 | 可用能力与限制 |
|---|---|
| 云端算力池 | Python、命令、文档、隔离工作区和允许的网络访问，按需分配 GPU |
| 个人电脑 | Windows、macOS、Linux 的指定文件夹、软件与明确授权的桌面操作 |
| 浏览器 | 已授权登录态、浏览器扩展或云浏览器，敏感提交按风险单独确认 |
| 企业内网 | 指定数据源和应用，按组织约束决定能否离开环境 |

手机可发起任务、查看进度和批准交接。例如云端搜索公开资料，本机处理内部 Excel，浏览器读取已授权业务信息。合并前检查数据流向，包含模型输入、日志、缓存与预览。选择仅本机时，设备离线应等待或提示，禁止自动把私人数据切到云端。

## 8. 存储、容量与基础设施选型

| 设施 | 用途与引入条件 |
|---|---|
| MySQL | 身份、组织、项目、任务、尝试、会话、账本、收件箱、资源绑定、文件元数据、配额、费用、审计。保留现有 Java 与 MyBatis 投入 |
| 版本迁移 | 在 Flyway 与 Liquibase 中选一套，优先评估 Flyway。盘点两处迁移及旧库差异，基线化、校验、生成初装快照，测空库和升级库 |
| SQLite | 单设备、本地缓存、可重建索引等本地用途。跨节点共享的绑定、租约、正式文件归属迁入受控的集中管理 |
| 共享文件系统与对象存储 | 前者给活动工作区，后者保存不可变交付、上传原件、大型工具输出和归档，数据库持有稳定引用 |
| Redis | 有多节点热点后用于限流、热缓存、临时状态、在线提示和唤醒，清空后关键业务仍可恢复 |
| Qdrant / Elasticsearch | 分别承担语义和按需全文或列值检索。建立重建索引与权限变更传播路径 |
| MySQL 队列 / RabbitMQ / NATS JetStream | 先测数据库领取延迟、锁竞争与多消费者需求，出现瓶颈后选一种专用消息方案。业务事务登记 Outbox，消费方去重 |
| Temporal | 大量跨日等待、工作流版本与补偿治理成本过高时评估。若采用，由它接管相应调度与恢复，退役重叠主路径 |
| OpenTelemetry、Prometheus、Grafana、集中日志 | 串联任务全链路、监测指标、查看异常，日志可评估 Loki |
| Docker Compose / Kubernetes | 维持小规模可安装交付，有多机调度、资源治理与运维需求后评估集群编排 |
| ClickHouse 等分析库 | 当统计明显挤占交易库资源时再分离报表与分析负载 |

**容量示例。** 假设日活一万人，每人每天五项任务，平均每项调用模型 15 次、工具 20 次、生成文件 3 份。每天约五万项任务、75 万次模型调用、100 万次工具调用和 15 万份文件。按 365 天约 3.65 亿次工具调用。以上为假设，不能据此直接确定机器数。还需测峰值并发、时长、单行字节、大小文件分布与保留时间。

近期状态和必要索引保留在 MySQL 热表。大载荷按稳定引用存储。按实际查询分布决定历史分区、归档和分析副本。归档前验证账本回放、证据取回与故障恢复，删除策略覆盖索引、缓存、原始文件和归档。执行证据与运维日志分别管理。

## 9. 前端与质量平台

React 保留路由、应用外壳、共享 UI、流协议与设计系统。按会话、执行、任务、项目、工作区、成果、记忆、自动化、知识、复盘和设置组织功能。服务端管理业务状态，统一的 Conversation Projection 同步模块处理历史快照、实时增量、断线补偿和历史展示。只读回放使用独立视图实例。前端本地管理面板、选择、弹窗、草稿和布局。

`ChatView` 展示会话，`ActionView` 处理文件和工作区交互，`Home` 管理导航布局。通过实时与冷加载一致性、切换与恢复场景保护拆分。复盘通过受控产品入口访问评测服务。生产验收和离线基准分离，离线任务限额并脱敏，保留模型评价、确定性检查、外部评分和 A/B 证据。

## 10. 备选方案、否决理由与代价

| 备选 | 适合的条件 | 本次取舍 |
|---|---|---|
| 全部进程同机、共享本地目录 | 个人自部署 | 保留简单物理部署，业务规则仍共用一套。跨机后要解决执行权和文件可见性 |
| 一开始拆成大量微服务 | 多团队已能独立发布且运维成熟 | 暂缓，优先验证业务归属、恢复和调度。过早拆分增加跨服务一致性成本 |
| 重写为单一语言、切换主数据库 | 有迁移收益实测 | 暂缓，复用当前 Java 账本与 Python 专业库，接受协议治理成本 |
| 长期同时运行多套调度、历史和文件权威 | 仅迁移时短期核对 | 否决长期双写。明确切换条件、验证与旧路径退役，避免同一事实出现冲突 |

**后果与代价。** 独立执行增加任务领取、状态核对和链路追踪成本。分布式存储增加网络时延、可用性与隔离要求。恢复能力需要工具逐项声明副作用，不能承诺对任意外部系统只产生一次效果。共享盘与计算池故障处理见 ADR 0006。

## 11. 关联计划、关联代码路径与验收

| 工程阶段 | 工作与代码入口 | 完成证据 |
|---|---|---|
| 1. 状态与协议治理 | `AgentRunStopApplicationService`、`ToolExecutionPipeline`、`BaseAgent`、`ui/src/components/ChatView/index.tsx`、数据库迁移与部署 | 故障语义、跨语言契约、空库升级、复盘接入和核心用户序列可回归 |
| 2. 资源与文件独立 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/file/WorkspaceProviderRegistry.java`、`cute-tool/cute_tool/tool/user_sandbox_manager.py` | 跨机器打开同一内容、版本可追溯、销毁沙箱后可下载，见 ADR 0006 |
| 3. 持久化任务 | `Cute-agent-app/src/main/resources/db/schema.sql` 中的 Run、Inbox、后台任务是关联基础 | 验收、计划触发、领取、租约、检查点、停止、恢复和重复投递经过故障测试 |
| 4. 独立执行角色 | `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/stream/SessionProjectionRegistry.java`、`docker-compose.yml` | API 重启不影响已独立执行的工作，跨节点观察、停止和接管有证据，按负载扩缩 |
| 5. 跨设备与团队 | 浏览器、桌面、云端、项目、协作、用量、开放接口与可复用自动化 | 换设备可继续，权限可撤销，资源可计量，个人部署仍能跑通 |

所有阶段共用 Task、Run、工具调用、执行尝试和追踪标识。每个长任务都能回答由谁执行、进度、等待原因、成本、能否停止以及恢复条件。分项健康检查展示模型、存储、浏览器、沙箱、数据库、Python Worker、检索和评测服务的实际可用性。故障实验至少覆盖 CPU 节点宕机、用户跨天确认、重复任务通知、外部结果未知和授权撤销。通过后再决定提案状态。
