---
title: 全库架构降熵现状与迁移顺序
type: plan
status: draft
owner: wwz
created: 2026-12-25
last_reviewed: 2026-12-25
scope: Java 七模块、ui、cute-tool、浏览器接入、评测与工程门禁
---

# 全库架构降熵现状与迁移顺序

## 背景与问题

基线 `fbc84fd8c`。六组只读分析覆盖运行时、前端、热点与权限、执行环境、接口契约、工程门禁。协调者核对源码、依赖图和变更历史。此次交付静态分析，行为验证列入各批验收。主工作区进行中的热点改动独立于本快照。

[前轮 P0](../../architecture/entropy-p0-progress.md) 和 [P1](../../architecture/entropy-p1-progress.md) 是执行当日记录。两轮工作已进入本地 master 历史。当前 [CI](../../../.github/workflows/ci.yml) 已配置前端、Java、Python 三路阻塞检查。远端实际执行结果、Docker 集成环境及跨平台基线仍需在实施时核对。规格双轨分工已记录在根 CLAUDE.md。

**优先解决同一条规则分散在多个位置、底层代码反向加载调用者、多个路径对同一状态做收尾这三类问题。** 保留七个 Java 模块，用业务场景决定迁移范围。一个改动完成后，应能从调用链上指出哪条旧路径已经消失，哪些行为由测试保护。

## 依赖地图与扫描口径

共 6,466 个 Git 跟踪条目。重点扫描 1,979 个 Java 主源码文件、695 个 ui/src 下的 TS/TSX 文件、208 个 cute-tool 下的 Python 文件。前端排除常规 test、spec 和 __tests__ 文件，Python 排除 tests 目录和 test_ 文件。其他区域按入口、契约、构建和调用关系抽查。浏览器通过主仓固定的子模块版本核对 CLI 传输选择，适配器内部只抽查入口。eval、内置技能、迁移 SQL 及外部服务仍需专项核对。

| 模块 | 主 Java 文件 | POM 直接依赖的内部模块 | 变更归属 |
| --- | ---: | --- | --- |
| app | 48 | trigger、case、infrastructure | 启动、装配、定时调度 |
| trigger | 187 | api、case、types | 鉴权、HTTP、SSE、WebSocket 与协议转换 |
| case | 259 | api、domain、types | 用例协调、应用服务、请求生命周期 |
| domain | 981 | types | 业务规则、执行引擎、领域端口 |
| infrastructure | 417 | domain、types | 持久化、缓存、外部服务适配 |
| api | 28 | 无 | 对外契约 |
| types | 59 | 无 | 跨模块基础类型 |

以各模块 pom.xml 为依据。根 CLAUDE.md 第 131 行的依赖方向与 [模块地图](../../architecture/module-map.md) 和 POM 冲突。装配时 app 同时引入应用与适配器，编译时 infrastructure 依赖 domain，由基础设施实现领域端口。后续 Agent 容易由根指引引入反向引用。

| 业务场景 | 当前调用方向 | 应当由谁决定 |
| --- | --- | --- |
| 主对话与续问 | React → 两个 HTTP 入口 → 入站应用服务 → 策略与工具 → 账本 | 请求版本兼容由入口负责，模式语义归领域，HTTP 错误字段由同一映射器产生 |
| 执行、停止、恢复 | 应用服务 → Agent 运行、取消或启动失败 → 终态写入与结算 | 执行账本记录事实，结算服务管理收尾步骤，活动注册表只持有运行中的句柄 |
| 历史与实时显示 | 账本 → 会话投影 → 历史接口和 SSE → 前端行投影 → 展示 | 后端负责行含义，前端负责合并和展示，提交中提示待服务端行到达后收敛 |
| 记忆与后台通知 | 运行步骤 → 工作记忆，后台结果或中途输入 → Inbox → 活跃轮或唤醒轮 | 工作记忆服务控制下轮模型输入，Inbox 控制投递和认领，UI 历史读取账本投影 |
| 热点 | 采集、分组、发布 → 查询服务 → 读缓存与响应快照 → 公开站点 | 发布版本决定缓存失效，存储与缓存适配器落实策略，入口负责身份与公开协议 |
| 工具执行 | Java 工具调度 → Python 工具服务或浏览器适配器 → 执行宿主 | 统一约定输入、产物和失败含义，各宿主负责进程、会话、取消和清理 |

依据见[请求主链路](../../architecture/request-flow.md)、[运行时状态所有权](../../architecture/runtime/README.md)和[前端架构](../../architecture/frontend-architecture.md)。并行开发时，涉及终态、事件、历史回放的批次需要同一位负责人统筹。

## 当前基线与治理判断

### 依赖与工程规范

- Java 主源码按 import 统计，trigger 引用 domain 涉及 41 个文件，case 引用 api 涉及 10 个文件，均为热点业务，domain 引用 Spring 涉及 73 个文件。最后一项中有 67 个文件使用 stereotype。按业务职责逐组迁移，避免把所有装配集中搬到 app 形成新的冲突点。
- [架构守卫](../../../Cute-agent-app/src/test/java/org/wwz/ai/test/domain/DddArchitectureGuardTest.java) 覆盖导入、静态导入和全限定名，扫描时忽略注释与字符串；三条存量白名单继续只许减少。`StringUtil.java` 的 `abbreviate` 与 `firstNonBlank` 已改用 `String.isBlank()` 保持 `hasText` 语义，不再直接调用 Spring。CI 的 Boundary tests 步骤显式执行 `DddArchitectureGuardTest`。
- 以源码文件为节点，对 Java 显式导入的项目顶级类计算互相可达的集合，排除只在注释中使用的类名后，得到 6 组候选环。最大组 28 个文件，覆盖 runtime 24、memory 3、ledger 1。AgentContext 持有工具集合，ToolCollection 又保留默认 AgentContext。扫描依赖类名，常量内联、同包调用、内部类、反射和动态装配需要另核。不能据此认定启动时存在 Bean 循环。
- 初始快照发现两个 Java 工具名小环。B2 已将 `memory` 与 `skill_view` 的 canonical 名称集中到 `ToolNameAliases`，移除 `LtmMemoryGuard` 对 `MemoryTool` 和 `ToolObservationFormatter` 对 `SkillViewTool` 的引用，保留原观察文本与禁写策略。对仅由注释产生的 ChannelTarget 对 ChannelAdapter 的文档引用，排除该候选环。
- 基于 TypeScript 语法树解析 src 内 .ts/.tsx 静态导入、导出和字面量动态加载，排除声明文件和显式纯类型语句，按相对路径与 @/ 解析。693 个文件、2,013 条引用记录。只看静态边有 3 文件请求环和 2 文件组件环，加入异步加载后还有 16 文件互相可达，经过 router/preload.ts。动态预加载保留独立口径。以上仅覆盖源码依赖，需在构建产物核实打包行为。
- 最近 200 个非合并提交，ConversationSidebar、ChatView、Home 入口各变动 30、26、19 次。变更频度用于安排文件所有者。生成的 openCliCatalog.generated.ts 约 1.25 万行，维护入口在生成流程。设计系统沿用现有 token、CSS 审计和基础组件，先验证同语义的重复控件，保留会话专用渲染与通用控件的差异。
### 重复规则、风险与需要保留的差异

| 范围 | 已核实事实 | 迁移与风险判断 |
| --- | --- | --- |
| 请求基础设施 | [request.ts](../../../ui/src/utils/request.ts) 第 9、136 行从 [agentConversation.ts](../../../ui/src/services/agentConversation.ts) 读取设备标识。会话服务第 1 行经 [services/index.ts](../../../ui/src/services/index.ts) 返回 request。设备值固定，存在多余可变变量 | 复用无业务依赖的标识定义，迁移普通请求、流式请求、文件、任务和修复调用。验证请求头、刷新、过期事件和重试。此次只消设备环，其他请求依赖按职责单列 |
| 组件入口 | ActionPanel.tsx 第 24 行从本目录聚合入口读 PanelProvider，index.ts 第 1 行又读 ActionPanel | 内部直接引用已有 PanelProvider，外部沿用包入口。验收预览和上下文消费。无需新增组件库 |
| 入站协议 | AiAgentController:130 和 AgentSessionQueryController:141 重复生成 503、accepted、mode、activeRequestId、retryable。AgentIngressHttpContractTest:80 只在主入口显式验证该失败 | 复用 AgentIngressHttpMapper，比较两个入口完整响应。保留续问继承偏好、显式模式优先与老客户端协议裁剪。旧 deepThink 仍有外部契约 |
| 账本查询 | IExecutionLedgerReadRepository 和 Write 接口都能按 requestId 查 run、按 runId 查 LLM、tool、artifact，适配器调用同一 DAO。WorkingMemoryReplayService:40 只持写接口查询，DefaultRunSettlementService:110、149、165 也经写接口读 | 优先迁移四种确认同义的查询。核对事务可见性、方法引用、测试替身及调用者权限。queryRunById 当前只在写接口，按会话查询还涉及分页差异。保留写操作所需原子性 |
| 运行终态 | DefaultRunSettlementService:95 附近依次完成 run、关闭未结束调用、记忆回放、释放 Inbox 与通知父任务。GptQueryApplicationService:637 启动失败、AgentRunStopApplicationService:304 未绑定上下文的停止各有写终态入口 | 先逐路径验证触发条件、终态竞争、补偿与通知。避免异步结算改变 stop 返回时机、工作线程仍在写时触发重放。当前证据不足以判定已有重复结算事故 |
| 热点公开缓存 | HotspotCacheVersionPoller:38、HotspotResponseCache:45、102、HotspotSnapshotStore:49。按 scope 的删除依赖进程内索引，磁盘读取按 key 与时间。HotspotSiteController:72 使用稳定键 site:meta | **待复现**。实例 A 写后退出，更新站点版本，实例 B 复用目录，首次轮询后读取同键。对比指定范围、全量、无关范围、关闭 L0、过期降级。先明确同版本重启是否应保留快照，再选择持久版本校验或范围清理 |
| 跨域与权限 | 热点模型与向量网关复用 agent 的 LLM 与 RAG 契约。AuthenticationFilter:70、85、118 区分公开访问与管理员访问 | 复用已有端口，先评估调用是否泄漏执行状态。只有稳定复用需求才考虑收窄共享接口。保留匿名读取和管理员校验，验证未登录、普通用户、管理员三种身份 |
| 执行环境 | PythonSandboxExecutor 支持 local/E2B，script_runtime.py:163 本地启动 Skill 子进程，shell 持有跨命令会话。浏览器子模块 adapter-host/src/bsk-cli.ts 按 transport 选路 | 比较工作目录、参数环境、取消、退出码、错误和产物。分别验证有状态解释器、一次性多语言脚本、持久 shell 和浏览器会话。改变宿主范围需独立决策 |
| 测试与观测 | Java 专项测试允许单模块零匹配，三路测试已配置，文档检查仍依赖本地步骤 | 聚合检查实际执行的守卫类，隔离项和平台跳过单列。沿用 requestId、runId、sessionId 关联一次执行，验证错误码、重试提示和终态一致。待核对全链路日志、指标、配置默认值和环境覆盖 |

### 三个需要按业务含义保留的边界

1. 执行事实、模型下轮上下文、浏览器展示行分别有不同读者。一个执行事实允许形成多个可重建视图。验收用同一会话比较实时、刷新、断线恢复、子会话与工作记忆。
2. UI 的提交控制、乐观反馈和权威展示行有不同生命周期。按服务端确认与行到达的顺序验证收敛，再决定删除哪条直接写入。
3. 热点查询对象缓存承载并发合并与刷新，响应缓存承载序列化结果、ETag 和降级。可归一发布版本及失效语义，分别保留读写成本和时效策略。

## 候选决策与取舍

| 事项 | 比较过的方案 | 建议与复审条件 |
| --- | --- | --- |
| 模块划分 | 重建多模块、按目录搬迁、在原模块内逐条清理反向调用 | 先在原模块内迁移。若热点契约与运行时在多个独立场景持续共同修改，再评估独立模块 |
| 防回归 | 继续手改白名单、一次性替换守卫、在现有检查上补能复现的漏检 | 先补漏检样例并收紧基线，再比对编译依赖与源码规则的覆盖差异。编译后常量内联需要源码补充 |
| 运行结算 | 全部入口无条件走同一异步调用、保留分散写入、按已接受阶段统一终态规则 | 先建立状态转换表和并发测试。标注谁可落终态、谁只发停止信号、谁有权重放。将共同决策集中，保留不同触发时机 |
| 部署演进 | 进程内模块隔离、独立控制与执行角色、跨机工作区 | [0005、0006、0007](../../decisions.md) 均处于提案阶段，需产品选择和故障实验。继续处理与部署无关的治理 |

## 实施步骤与任务池

| 顺序 | 独立批次 | 行为基线及完成标准 |
| --- | --- | --- |
| A1 | Java 依赖检查（已完成） | 定向测试覆盖 import、static import、全限定名、注释/字符串排除与包名前缀边界；三条白名单仍要求违规文件集合完全相等，不能新增且必须清除过期项。StringUtil 两处 `hasText` 调用已移除，CI 显式执行守卫类。 |
| A2 | 前端请求依赖（已完成） | 设备标识集中到 `ui/src/lib/deviceId.ts`，删除旧可变字段与旧引用；HTTP、SSE、上传头一致，静态三文件环与 ActionPanel provider 环已拆除，lint 抑制计数同步减少 |
| A3 | 入站失败响应（已完成） | 主对话与续问共用 `AgentIngressHttpMapper` 的 `inject_failed` 503 映射，删除两处私有拼装；旧协议、新协议、重试字段、冲突响应均有契约测试 |
| A4 | 热点失效场景（已完成） | 已复现跨实例版本变化后的旧 L0 快照复活。快照内保存相关 scope 版本，读取时校验；同版本重启保留暖缓存，变更范围和 `all` 快照失效。纯单测覆盖首次轮询前恢复、无版本旧快照、损坏元数据、过期降级和 L0 关闭。 |
| B1 | 账本查询归属（已完成） | 四类同义查询统一迁到读端口，删除写接口和实现里的冗余方法；记忆回放、终态补齐与产物读取测试覆盖空值、事务可见性和排序 |
| B2 | Java 工具与前端面板的小环（已完成） | `memory` 与 `skill_view` 的 canonical 名称统一由 `ToolNameAliases` 声明，拆分工具与观测/禁写依赖环；请求设备标识与 ActionPanel provider 两个前端环同步拆除，消费者回归通过 |
| B3 | 领域边界按业务收缩（首批已完成） | 对 41 个入口按查询、操作、流协议拆批。10 个热点 DTO 先区分接口投影与领域值。Spring 依赖按装配、事务、框架工具分批清理；本批已从 `ImageGenerationTool` 与 `MultiModalAgent` 移除 Spring 集合/文本判断，并删除对应两条白名单，domain Spring 白名单降至 71 个文件。 |
| C1 | 终态时序与工具上下文 | 依次覆盖启动失败、取消竞态、迟到 worker、重复结算、子任务通知、恢复。再评估收窄 AgentContext 和移除工具默认上下文。要求并行子任务上下文互不污染 |
| C2 | 前端高频文件 | 以 ChatView、ConversationSidebar 的实际共同修改原因拆分。优先收回投影的多处写入。实时、历史、切换、待确认、重连、流中输入均经浏览器回归 |
| 待验证 | 配置、日志、评测、外部执行宿主 | 对环境模板、Java 属性、Python 默认值、部署注入做矩阵，查同一重试在不同层是否重复触发。补评测/外部服务基线后再立项 |

## 并行开发与验证方式

- 每个实施 Agent 独立 worktree 和分支，一批一个语义和一个提交。A1、A2、A3 可并行。A4 先用隔离临时目录验证，主区有重叠的热点修改，集成时再核对差异。B1 与 C1 共用结算入口，串行交付。ChatView 和全局索引文件分别由单一负责人集成。
- 实施者提交前列出入口、调用方、待删位置、外部契约、回滚点。验证从失败样例开始，再检查迁移后的正常路径、异常路径和被删路径。由另一人复核行为风险，实施者自行同步文档。每批记录基线、提交、删除项、守卫变化、测试结论及遗留。
- 前端按 CI 验证 token、CSS、lint、类型、生产构建、Vitest。Java 按 CI 显式打开测试，核对实际执行类、跳过原因与 Docker。Python 按锁文件复现 pytest，涉及浏览器则另核子模块版本和传输方式。合并后对集成分支重验。
- 2026-12-25 已完成首批合并，整合提交为 `913673cd4`。已合入 `entropy-guard`、`entropy-request`、`entropy-ingress`、`entropy-cache`、`entropy-ledger`、`entropy-tools` 六个实现分支，并在合入后补正 `Cute-agent-app` 两处旧工具名常量引用，统一到 `ToolNameAliases.MEMORY`。
- 合并后验证：Java 定向回归 189 项通过；前端 `check:tokens`、`audit:css:check` 与生产构建通过；文档检查 `failures: 0`、`broken links: 0`。全量 Vitest 2522/2523 通过，剩余 1 项为合并前已有的 `motionContract.test.ts` 与 `DESIGN.md` 措辞不一致；`pnpm lint` 剩余 1 项合并前已有的 `children-components.tsx` Hook 规则错误。Docker 与外部服务集成测试未在本轮执行。
- 下一轮继续推进 C1 终态时序与工具上下文、C2 前端高频文件，以及 B3 剩余的领域边界和 Spring 依赖收缩。终态语义、宿主选择和分布式部署涉及产品或故障恢复承诺，进入决策记录后独立推进。治理结果按删除的真实重复规则、被切断的依赖环和用户行为回归评估。
