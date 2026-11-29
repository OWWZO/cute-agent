---
title: Java 后端 DDD 分层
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
当前页：**Java 后端 DDD 分层** [You are currently here]，位于“深入理解 → 架构与基础设施”。本文只回答一个问题：这个 Java 后端如何把触发入口、用例编排、领域规则、外部适配和应用装配拆成可维护的边界，而不展开 ReAct、SSE、LLM 路由或数据库迁移的实现细节。 Sources: [pom.xml](pom.xml)

这篇文档的核心判断是：项目采用**模块化单体**承载 DDD 分层；`trigger` 承担接口适配，`case` 承担应用服务，`domain` 承载业务抽象与领域规则，`infrastructure` 实现持久化与外部系统适配，`app` 是启动和装配根，`api` 与 `types` 提供共享契约和通用类型。启动类注释也明确说明 Bean 装配、事务开启和 DAO 扫描属于应用模块，而业务规则仍由 `domain/case` 承载。 Sources: [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

## 1. 架构假设与验证边界

理解这套分层时，最重要的不是记住模块名，而是看**依赖方向**：外层模块可以依赖内层抽象，基础设施实现领域端口，触发层把协议对象翻译成应用命令，启动层只负责组装。下面几条判断都可由 Maven 依赖和代码调用关系直接验证。 Sources: [pom.xml](pom.xml)

| 判断 | 代码证据 | 结论 |
|---|---|---|
| 工程是七模块聚合 | 根 `pom.xml` 声明 `api/app/case/domain/trigger/infrastructure/types` 七个模块 | 分层边界首先体现在构建边界上 |
| `app` 是装配根 | `Application` 标注 `@SpringBootApplication`、`@EnableTransactionManagement`、`@MapperScan` | 启动、事务、DAO 扫描集中在应用模块 |
| `trigger` 是入口适配层 | `AiAgentController` 注入 `IAgentIngressApplicationService`，并把 HTTP 请求映射为 `AgentIngressCommand` | Controller 不承载业务编排 |
| `case` 是用例编排层 | `AgentIngressApplicationService` 以 `@Service` 实现接口，负责校验、路由、幂等判断和结果映射 | 应用服务协调多个应用能力 |
| `infrastructure` 实现领域端口 | 基础设施 POM 明确注释“domain 只依赖 CodeModeExecutorPort 接口”，GraalJS 仅 infrastructure 可见 | 外部技术细节被挡在领域抽象之外 |

Sources: [pom.xml](pom.xml), [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java), [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml)

在读下面的模块依赖图前，先约定两件事：实线表示 **Maven 直接编译依赖方向**，虚线表示“基础设施实现领域端口”的倒置关系；箭头从依赖方指向被依赖方。这个图只描述分层，不描述具体请求流或运行时事件流。 Sources: [Cute-agent-app/pom.xml](Cute-agent-app/pom.xml), [Cute-agent-trigger/pom.xml](Cute-agent-trigger/pom.xml), [Cute-agent-case/pom.xml](Cute-agent-case/pom.xml), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml)

```mermaid
flowchart LR
    App["Cute-agent-app<br/>启动与装配"] --> Trigger["Cute-agent-trigger<br/>HTTP / WebSocket 入口"]
    App --> Case["Cute-agent-case<br/>应用服务与用例编排"]
    App --> Infra["Cute-agent-infrastructure<br/>持久化与外部适配"]

    Trigger --> Api["Cute-agent-api<br/>外部契约 DTO / Response"]
    Trigger --> Case
    Trigger --> Types["Cute-agent-types<br/>枚举 / 异常 / 公共上下文"]

    Case --> Api
    Case --> Domain["Cute-agent-domain<br/>领域模型 / 领域规则 / 端口"]
    Case --> Types

    Infra --> Domain
    Infra --> Types
    Domain --> Types

    Infra -. "实现领域端口" .-> Domain
```

依赖图显示了一个关键特征：**领域模块没有直接依赖触发层、基础设施层或启动层**，只依赖 `types`；基础设施依赖领域而不是相反；触发层通过 `case` 的应用服务进入业务编排。 Sources: [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [Cute-agent-trigger/pom.xml](Cute-agent-trigger/pom.xml)

## 2. 模块地图：每个模块守住哪一层

从目录形态看，根 POM 是聚合器，七个业务模块平铺在同级；这种结构让“层”成为可构建、可检查的边界，而不是只靠包命名维系。 Sources: [pom.xml](pom.xml)

```text
Cute-agent/
├── pom.xml                        # 聚合构建与依赖管理
├── Cute-agent-api/                # 对外 DTO / Response 契约
├── Cute-agent-app/                # Spring Boot 启动、配置、装配
├── Cute-agent-case/               # 应用服务、命令、结果、用例编排
├── Cute-agent-domain/             # 领域模型、领域规则、端口抽象
├── Cute-agent-infrastructure/     # DAO / PO / Adapter / 外部客户端
├── Cute-agent-trigger/            # Controller / WebSocket / VO / Mapper
└── Cute-agent-types/              # 公共枚举、异常、配置属性、上下文
```

| 模块 | DDD 语义 | 本仓库中的典型职责 | 允许的依赖倾向 |
|---|---|---|---|
| `Cute-agent-api` | 外部契约层 | 请求 DTO、响应包装、校验注解 | 尽量不依赖业务模块 |
| `Cute-agent-types` | 共享内核 | 结果码、异常、公共上下文、配置属性 | 被其他模块共享 |
| `Cute-agent-trigger` | 接口适配层 | HTTP Controller、WebSocket、VO、Mapper | 依赖 `api/case/types` |
| `Cute-agent-case` | 应用服务层 | 命令、结果、用例编排、跨领域协调 | 依赖 `api/domain/types` |
| `Cute-agent-domain` | 领域层 | 领域对象、业务规则、仓库接口、端口接口 | 依赖 `types`，不反向依赖适配器 |
| `Cute-agent-infrastructure` | 基础设施层 | MyBatis DAO、PO、HTTP、ES、Qdrant、AI/MCP 适配 | 实现 `domain` 定义的端口 |
| `Cute-agent-app` | 组合根 | 启动、事务、DAO 扫描、Bean 配置 | 聚合 `case/trigger/infrastructure` |

Sources: [Cute-agent-api/pom.xml](Cute-agent-api/pom.xml), [Cute-agent-types/pom.xml](Cute-agent-types/pom.xml), [Cute-agent-trigger/pom.xml](Cute-agent-trigger/pom.xml), [Cute-agent-case/pom.xml](Cute-agent-case/pom.xml), [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [Cute-agent-app/pom.xml](Cute-agent-app/pom.xml)

`api` 与 `types` 构成共享语言：`api` 放对外可传输的 DTO 和统一响应，`types` 放稳定结果码、业务异常和公共上下文。这种拆分让“协议失败”和“业务失败”有不同载体：`Response<T>` 负责 `code/info/data` 结构，`BizException` 携带稳定业务码与可展示说明，`ResponseCode` 提供统一枚举。 Sources: [Response.java](Cute-agent-api/src/main/java/org/wwz/ai/api/response/Response.java), [BizException.java](Cute-agent-types/src/main/java/org/wwz/ai/types/exception/BizException.java), [ResponseCode.java](Cute-agent-types/src/main/java/org/wwz/ai/types/enums/ResponseCode.java)

`trigger` 的职责是**协议适配**，不是业务判断。`AiAgentController` 处理 HTTP 注解、请求 VO、协议头、状态码与异常到响应的转换；`AgentIngressHttpMapper` 则把应用服务返回的 `AgentIngressResult` 映射成 HTTP JSON 数据结构。 Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java)

`case` 的职责是**用例编排**。`IAgentIngressApplicationService` 暴露最小的应用服务接口，`AgentIngressApplicationService` 实现校验、重复请求识别、主会话与新会话路由、注入结果映射；它调用其他应用服务，而不是直接处理 HTTP 或持久化细节。 Sources: [IAgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/IAgentIngressApplicationService.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java)

`domain` 是所有层中被保护得最Strict的一层：应用服务可以引用领域对象，例如 `ActiveAgentRunRegistry`，基础设施通过端口实现外部能力；但领域不应知道 Controller、VO、DAO 或具体外部 SDK。基础设施 POM 中关于 GraalJS 与 `CodeModeExecutorPort` 的依赖说明，正是“技术实现只在 infrastructure，domain 只保留接口”的实例。 Sources: [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml)

`app` 不参与单个请求的编排，而是负责把各层组装成可运行应用：`@SpringBootApplication` 启动上下文，`@EnableTransactionManagement` 开启事务管理，`@MapperScan("org.wwz.ai.infrastructure.dao")` 扫描基础设施 DAO。 Sources: [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

## 3. 依赖方向与 DDD 边界

这套工程的分层纪律主要体现在“谁能看见谁”：Maven 的直接依赖已经把大部分边界固定下来，开发者需要避免的是通过传递依赖绕过层次。 Sources: [Cute-agent-app/pom.xml](Cute-agent-app/pom.xml), [Cute-agent-trigger/pom.xml](Cute-agent-trigger/pom.xml), [Cute-agent-case/pom.xml](Cute-agent-case/pom.xml)

| 依赖场景 | 当前代码中的状态 | 架构含义 |
|---|---|---|
| `trigger → case` | 直接依赖，Controller 注入应用服务接口 | 入口层只发起用例调用 |
| `case → domain` | 直接依赖，应用服务引用领域对象 | 用例编排建立在领域模型之上 |
| `infrastructure → domain` | 直接依赖，适配器实现领域端口 | 技术细节依赖抽象，符合依赖倒置 |
| `domain → infrastructure` | 未在领域 POM 中声明 | 领域不绑定具体实现 |
| `trigger → infrastructure` | 未在触发层 POM 中声明 | HTTP 入口不直接访问 DAO 或外部适配 |
| `app → case/trigger/infrastructure` | 直接依赖三者 | 启动层作为组合根聚合各层 |

Sources: [Cute-agent-trigger/pom.xml](Cute-agent-trigger/pom.xml), [Cute-agent-case/pom.xml](Cute-agent-case/pom.xml), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml), [Cute-agent-app/pom.xml](Cute-agent-app/pom.xml)

这里也有一个需要中级开发者注意的现实约束：这不是“完全纯净”的 DDD，而是工程化后的 DDD 分层。`domain` 依赖 `spring-context`、`spring-tx` 以及若干外部库，`types` 也依赖 Spring Boot 基础包；因此边界的重点不是“领域层零框架”，而是**业务抽象不被 HTTP、DAO、SDK 和外部协议反向污染**。 Sources: [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml), [Cute-agent-types/pom.xml](Cute-agent-types/pom.xml)

## 4. 跨层调用：以统一入站为例

下面的时序图用于观察一次普通提交如何穿层。读图时把握一个原则：HTTP 形态停留在 `trigger`，应用语义进入 `case`，领域对象只在业务需要时进入编排；返回值沿原路被翻译成 HTTP 响应。 Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [AgentIngressResult.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressResult.java)

```mermaid
sequenceDiagram
    participant Client as HTTP 调用方
    participant Ctrl as AiAgentController<br/>trigger
    participant Mapper as VO/HTTP Mapper<br/>trigger
    participant AppSvc as AgentIngressApplicationService<br/>case
    participant Domain as ActiveAgentRunRegistry 等<br/>domain
    participant Other as Query/Inject 应用服务<br/>case

    Client->>Ctrl: GptQueryRequestVO + 协议头
    Ctrl->>Mapper: protocolVersion / toCommand
    Ctrl->>AppSvc: submit(AgentIngressCommand)
    AppSvc->>Domain: 校验路由规则 / 查询活跃运行
    AppSvc->>Other: 提交新会话或注入引导
    Other-->>AppSvc: 应用结果
    AppSvc-->>Ctrl: AgentIngressResult
    Ctrl->>Mapper: data(result, protocolFields)
    Ctrl-->>Client: Response<Map<String,Object>> + HTTP 状态
```

Controller 在入口处解析协议版本、把 `GptQueryRequestVO` 转换为 `GptQueryCommand`，再构造 `AgentIngressCommand` 调用应用服务；异常被转换为 409、429、403、400 或 500 响应。这说明 HTTP 状态码和响应结构的职责在 `trigger`，而不是业务服务。 Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java)

应用服务收到命令后，先执行 `AgentIngressRoutingPolicy.validate`，再通过 `ActiveAgentRunRegistry.find` 判断重复请求，最后路由到 `IGptQueryApplicationService` 或 `AgentRunInjectApplicationService`。这条链路体现的是**用例编排**：它决定先后次序和分支，但不负责把结果编码成 HTTP。 Sources: [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java)

`AgentIngressCommand` 被明确描述为“Trigger 到 Case 的统一入站命令”，不携带 SSE、Mapper 或运行时上下文；`AgentIngressResult` 则被描述为由 Trigger 映射成 HTTP 响应的统一结果。这组对象就是触发层与应用层之间的**反腐蚀边界**。 Sources: [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [AgentIngressResult.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressResult.java)

## 5. 数据对象应该放在哪一层

DDD 分层最容易出问题的地方是对象混用：把 HTTP VO 传进领域服务，把 DAO PO 返回给前端，或把公共异常放进外部 DTO。下面的对照表给出本仓库中可验证的归属方式。 Sources: [AuthLoginRequestDTO.java](Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AuthLoginRequestDTO.java), [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

| 对象类型 | 归属模块 | 代表形态 | 责任 |
|---|---|---|---|
| 外部 DTO | `api` | `AuthLoginRequestDTO` | 定义跨请求/跨系统传输字段与校验约束 |
| 统一响应 | `api` | `Response<T>` | 定义 `code/info/data` 协议结构 |
| HTTP VO / Mapper | `trigger` | `AgentIngressHttpMapper`、`GptQueryRequestVO` | 协议字段到应用命令、应用结果到 HTTP JSON |
| 应用命令 | `case` | `AgentIngressCommand` | 表达一个用例的输入，不携带传输框架细节 |
| 应用结果 | `case` | `AgentIngressResult` | 表达用例输出，由入口层决定如何呈现 |
| 领域对象/端口 | `domain` | `ActiveAgentRunRegistry`、`CodeModeExecutorPort` 抽象 | 表达业务概念、规则或能力边界 |
| 公共异常与结果码 | `types` | `BizException`、`ResponseCode` | 跨模块共享的稳定错误语义 |
| DAO / PO | `infrastructure` | `@MapperScan("org.wwz.ai.infrastructure.dao")` 扫描的 DAO | 持久化细节，不向领域或入口暴露协议语义 |

Sources: [AuthLoginRequestDTO.java](Cute-agent-api/src/main/java/org/wwz/ai/api/dto/AuthLoginRequestDTO.java), [Response.java](Cute-agent-api/src/main/java/org/wwz/ai/api/response/Response.java), [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java), [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [AgentIngressResult.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressResult.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [BizException.java](Cute-agent-types/src/main/java/org/wwz/ai/types/exception/BizException.java), [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

判断一个对象归属时，可以用一个问题切分：**这个对象变化的原因是什么？** 因 HTTP 协议变化而变的对象放 `trigger/api`，因用例流程变化而变的放 `case`，因业务概念或规则变化而变的放 `domain`，因存储或第三方 SDK 变化而变的放 `infrastructure`。代码中的命令/结果注释和启动类注释分别支撑了前三类边界。 Sources: [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [AgentIngressResult.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressResult.java), [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

## 6. 装配层为什么重要

`app` 看起来很薄，但它是分层能否成立的粘合剂：它把事务能力和基础设施 DAO 扫描放到应用级配置中，同时保持启动类本身不参与请求编排。这样业务模块可以专注角色，运行细节由组合根注入。 Sources: [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)

| 装配关注点 | 代码位置 | 分层意义 |
|---|---|---|
| Spring Boot 上下文 | `@SpringBootApplication` | 创建完整应用上下文 |
| 事务能力 | `@EnableTransactionManagement` | 事务配置集中在启动层 |
| 持久化扫描 | `@MapperScan("org.wwz.ai.infrastructure.dao")` | DAO 扫描指向基础设施模块 |
| 模块聚合 | `app` POM 依赖 `case/trigger/infrastructure` | 启动模块组装可运行边界 |

Sources: [Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java), [Cute-agent-app/pom.xml](Cute-agent-app/pom.xml)

## 7. 优缺点与落地检查

这种分层带来的直接收益是边界清晰：入口协议变化不会直接穿透到领域，外部 SDK 被限制在基础设施，应用服务成为用例编排的单一入口。代价是对象映射更多、Maven 依赖需要持续维护，而且领域模块仍带有 Spring 与工程依赖，不能误以为它是纯业务内核。 Sources: [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java), [Cute-agent-domain/pom.xml](Cute-agent-domain/pom.xml)

| 优点 | 代价 | 证据 |
|---|---|---|
| 入口协议与业务编排解耦 | 需要 VO、Command、Result、Response 多层映射 | Controller、Mapper、Command、Result 的分工 |
| 领域抽象不绑定具体 SDK | 需要维护端口与适配器的对应关系 | infrastructure POM 的端口说明 |
| 用例流程集中，便于理解 | 编排层可能变厚，需要避免承载领域规则 | `AgentIngressApplicationService` 的注释与实现 |
| 构建依赖可检查 | 传递依赖可能绕过边界 | 各模块 POM 的直接依赖声明 |

Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressHttpMapper.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/mapper/AgentIngressHttpMapper.java), [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java)

| 变更类型 | 优先落点 | 不应发生的事 |
|---|---|---|
| 新增 HTTP 接口 | `trigger` 的 Controller、VO、Mapper | Controller 直接写业务规则或直接访问 DAO |
| 新增业务用例 | `case` 的 Command、Result、ApplicationService | 把 HTTP 状态码写进应用服务 |
| 新增领域规则 | `domain` 的领域对象或领域服务 | 在 Controller 中堆积条件分支 |
| 新增外部系统能力 | `domain` 定义端口，`infrastructure` 实现适配器 | 领域代码直接依赖第三方 SDK |
| 新增稳定错误码 | `types` 的枚举或异常 | 在 DTO 中散落不可控字符串错误码 |

Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [IAgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/IAgentIngressApplicationService.java), [AgentIngressCommand.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressCommand.java), [Cute-agent-infrastructure/pom.xml](Cute-agent-infrastructure/pom.xml), [ResponseCode.java](Cute-agent-types/src/main/java/org/wwz/ai/types/enums/ResponseCode.java)

## 8. 边界与下一步

本文的边界止于 Java 后端的分层结构：它解释模块为何存在、依赖为何这样设计、一次普通请求如何穿层，以及对象应该放在哪里。若要继续沿运行时链路阅读，可转到 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)；若要理解分层之上的模型调用分支，可阅读 [LLM 调用与协议路由](./9-llm-diao-yong-yu-xie-yi-lu-you.md)；若要追踪基础设施持久化的表结构背景，可阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)。当前分层边界的入口可从 Controller 到应用服务的调用链观察。 Sources: [AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java), [AgentIngressApplicationService.java](Cute-agent-case/src/main/java/org/wwz/ai/application/agent/ingress/AgentIngressApplicationService.java)