---
title: 概览
type: how-to
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
你当前的位置是 [概览](./1-gai-lan.md) **[You are currently here]**。本页只做一件事：为初学者建立 Cute-agent 的全景地图——它是什么、由哪些服务组成、请求如何穿过系统，以及下一步应该读哪些页面。仓库将自身描述为面向全网研究与复杂数据分析的云端智能体，技术基线包括 Java 21、Spring Boot、Spring AI、React 19、Python 3.11+ 与 MySQL 8。Sources: [README.md](README.md)；[pom.xml](pom.xml)；[pom.xml](pom.xml)；[pom.xml](pom.xml)；[ui/package.json](ui/package.json)；[Dockerfile](Dockerfile)

从能力边界看，Cute-agent 把“公域采集、私有文档证据链、长期记忆、分析计算和产物交付”串成一条工作流：它既可以从网页、社区与媒体渠道获取信息，也可以解析用户私有 PDF、Word、PPT、图片等资料，最终通过代码执行、数据分析和 GenUI/文档渲染完成交付。Sources: [README.md](README.md)；[README.md](README.md)

阅读本仓库时，不建议把 `ui`、Java 后端和 `cute-tool` 当成互不相关的独立项目；仓库的生成文档说明明确要求将它们视为一个集成系统，并按模块边界、依赖方向、请求流、执行账本、工作记忆投影边界等维度理解。Sources: [README.md](README.md)

## 一张图看懂系统

读图前先记住三个概念：**React 工作台**负责用户交互与结果呈现，**Java Agent Runtime**负责任务编排、会话、记忆、HITL 与执行账本，**Python Tool Runtime**负责搜索、RAG、数据处理、文档生成和代码沙箱等重型工具。图中的实线箭头表示请求或调用方向，标注 **SSE** 的箭头表示服务端持续向浏览器推送事件。Sources: [README.md](README.md)

```mermaid
flowchart LR
    User["用户"] --> UI["React 工作台<br/>:3000"]
    UI -->|提交任务 JSON| Trigger["Java Trigger<br/>HTTP / SSE"]
    Trigger --> Case["Case / Domain<br/>编排与 Agent 循环"]
    Case --> Infra["Infrastructure<br/>DAO / Remote / Artifact"]
    Infra --> DB[("MySQL<br/>Execution Ledger")]
    Infra --> Files[("Artifact / Workspace<br/>文件产物")]
    Case --> LLM["LLM<br/>Spring AI / OpenAI-compatible"]
    Case --> MCP["MCP<br/>SSE / STDIO / HTTP"]
    Case --> Tools["cute-tool FastAPI<br/>:1601 api / :1602 sandbox"]
    Tools --> Files
    Trigger -->|SSE 事件流| UI
```

 Sources: [README.md](README.md)；[docker-compose.yml](docker-compose.yml)；[docker-compose.yml](docker-compose.yml)

这张图对应的核心判断是：浏览器不直接执行 Agent，而是把任务提交给 Java 后端；Java 后端驱动 Agent 循环并调用 Python 工具服务；工具与产物写入文件工作区，执行事实写入 MySQL，前端再通过 SSE 获得过程事件。Sources: [README.md](README.md)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java)

## 服务职责一览

下表用“新手需要知道的程度”概括各层职责，不展开实现细节。真正的 ReAct 循环、账本写入、上下文压缩、MCP  discovery 等内容会在后续专题页中逐层展开。Sources: [README.md](README.md)

| 层次 / 服务 | 代码位置 | 主要职责 | 入门时先关注 |
| :--- | :--- | :--- | :--- |
| React 工作台 | `ui/` | 流式对话、计划展示、后台任务、文件预览、GenUI 与 3D 呈现 | `ui/src/App.tsx`、`ui/src/services/`、`ui/src/components/` |
| Java Agent Runtime | `Cute-agent-*` Maven 模块 | Agent 生命周期、任务编排、会话、HITL、执行账本 | Spring Boot 启动入口、Trigger、Case、Domain、Infrastructure |
| Python Tool Runtime | `cute-tool/` | 搜索、RAG、NL2SQL、代码执行、文档生成、文件服务 | FastAPI 路由、service role、`cute_tool/tool/` |
| MySQL / Artifact Store | `db/`、资源脚本、持久化卷 | Run、LLM、Tool、Artifact 等执行事实与文件引用 | schema、data、migrations、`cute-data` 卷 |
| 可选检索基础设施 | Qdrant / Elasticsearch | 向量召回、列值召回、重排序等增强检索能力 | 与 Table RAG、多模态 RAG 相关的专题页 |

 Sources: [pom.xml](pom.xml)；[Cute-agent-app/src/main/java/org/wwz/ai/Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)；[README.md](README.md)；[cute-tool/cute_tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[docker-compose.yml](docker-compose.yml)；[docker-compose.yml](docker-compose.yml)

## 项目结构速览

为了便于建立目录直觉，下面把仓库压缩成“按职责命名”的视图；它不是完整文件树，而是阅读代码时最常用的入口地图。Sources: [pom.xml](pom.xml)；[Dockerfile](Dockerfile)；[scripts/start-all.ps1](scripts/start-all.ps1)

```text
Cute-agent/
├─ Cute-agent-app/              # Spring Boot 启动、配置与资源
├─ Cute-agent-api/              # 后端接口契约
├─ Cute-agent-domain/           # 领域模型、端口、Agent 运行时核心
├─ Cute-agent-case/             # 应用编排与用例层
├─ Cute-agent-trigger/          # HTTP / SSE / 文件等外部入口
├─ Cute-agent-infrastructure/   # DAO、远程调用、产物适配
├─ Cute-agent-types/            # 通用类型与异常
├─ cute-tool/                   # Python FastAPI 工具运行时
├─ ui/                          # React 工作台
├─ runtime/skills/              # Skill Runtime 使用的技能资源
├─ Cute-BrowserStack/           # 浏览器遥控子模块：OpenCLI / 扩展
├─ evals/agent/                 # Agent 评测侧车
├─ db/migrations/               # 数据库迁移脚本
├─ Dockerfile                   # backend / cute-tool / frontend 镜像定义
└─ docker-compose.yml           # MySQL + Backend + tool + sandbox + frontend 编排
```

 Sources: [pom.xml](pom.xml)；[README.md](README.md)；[README.md](README.md)；[README.md](README.md)；[README.md](README.md)；[Dockerfile](Dockerfile)

Java 后端的启动点在 `Cute-agent-app`，它负责装配 Spring 上下文、开启事务并扫描 DAO；业务规则仍由 domain/case 层承载。根 `pom.xml` 列出的七个 Maven 模块构成后端主结构。`Cute-agent-trigger` 则集中承载 HTTP、SSE、文件、浏览器遥控等外部入口。Sources: [Cute-agent-app/src/main/java/org/wwz/ai/Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java)；[pom.xml](pom.xml)

## 本地运行入口与端口

本地一键开发环境会分别打开四个服务窗口：`cute-python`、`cute-backend`、`cute-eval` 和 `cute-frontend`；关闭某个窗口只停止对应服务。对初学者来说，这比手动拼装每条启动命令更适合作为第一次运行方式。Sources: [scripts/start-all.ps1](scripts/start-all.ps1)；[scripts/start-all.ps1](scripts/start-all.ps1)

| 进程 | 默认端口 | 作用 | 入口证据 |
| :--- | :--- | :--- | :--- |
| `cute-python` | `1601` API，`1602` sandbox | FastAPI 工具服务与隔离沙箱 | 启动脚本与 Python CLI 参数 |
| `cute-backend` | `8100` | Java Agent 后端、HTTP/SSE、浏览器遥控 | dev 配置与健康检查说明 |
| `cute-eval` | `8765` | Agent 评测侧车 | 一键启动脚本 |
| `cute-frontend` | `3000` | React 工作台 | Vite 启动说明与一键启动脚本 |

 Sources: [scripts/start-all.ps1](scripts/start-all.ps1)；[cute-tool/server.py](cute-tool/server.py)；[Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)；[README.md](README.md)；[README.md](README.md)

容器化部署使用同一套逻辑服务，但由 `Dockerfile` 与 `docker-compose.yml` 统一编排：MySQL、Backend、cute-tool API、cute-sandbox 和 Nginx 前端分别作为服务启动，Backend 与工具服务通过 `cute-data` 卷共享工作区和文件产物。Sources: [docker-compose.yml](docker-compose.yml)；[README.md](README.md)

## 最小接口地图

初学阶段不必记住所有 API，先认识三类入口即可：提交任务、订阅事件、健康检查。Java 主对话入口先返回 JSON 接受结果，观察流则通过独立的 SSE 端点读取。`SSE` 可以理解为“浏览器保持一条连接，后端持续把 Agent 过程事件推给前端”。Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java)

| 接口 | 方法 / 传输 | 作用 | 备注 |
| :--- | :--- | :--- | :--- |
| `/web/api/v1/gpt/queryAgentStreamIncr` | POST，JSON | 提交一轮 Agent 执行 | 并发运行中会返回 `409`，忙时返回 `429` |
| `/api/agent/session/{sessionId}/stream` | GET，SSE | 订阅会话事件流 | 支持 `lastEventSeq` 与 `Last-Event-ID` |
| `/web/health` | GET | Java 后端探活 | 返回 `ok` |
| `/v1/tool`、`/v1/file_tool`、`/v1/...` | FastAPI HTTP | Python 工具、文件、文档与 RAG 路由 | 路由按 service role 装配 |

 Sources: [Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java)；[Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/agent/AgentSessionStreamController.java)；[cute-tool/cute_tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py)

`cute-tool` 还有一个对部署很关键的概念：**service role**。它决定同一个 FastAPI 代码库在进程中暴露哪些路由，以及是否把代码执行类请求反代到独立 sandbox。Sources: [cute-tool/cute_tool/service_role.py](cute-tool/cute_tool/service_role.py)

| `CUTE_TOOL_ROLE` | 行为 | 适用场景 |
| :--- | :--- | :--- |
| `all` | 默认角色，单进程装配全量路由 | 本地兼容启动 |
| `api` | 装配常规工具路由，并把 bash/code/desktop 请求反代到 sandbox | Compose 中的 `cute-tool` |
| `sandbox` | 只暴露 bash、code execution、desktop session，且强制单 worker | Compose 中的 `cute-sandbox` |

 Sources: [cute-tool/cute_tool/service_role.py](cute-tool/cute_tool/service_role.py)；[cute-tool/cute_tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[cute-tool/server.py](cute-tool/server.py)；[docker-compose.yml](docker-compose.yml)

## 推荐阅读路线

下面按“先跑起来 → 再看能力 → 再看架构 → 最后深入子系统”的顺序组织。表格中的每个链接都使用文档目录中的固定页面地址，建议按顺序阅读，而不是从最深的运行时细节开始。Sources: [README.md](README.md)；[README.md](README.md)

| 阶段 | 页面 | 为什么这样读 |
| :--- | :--- | :--- |
| 起点 | [概览](./1-gai-lan.md) **[You are currently here]** | 建立全图，知道系统由哪些进程和层次组成 |
| 先跑起来 | [快速开始](./2-kuai-su-kai-shi.md)、[本地开发环境一键启动](./4-ben-di-kai-fa-huan-jing-jian-qi-dong.md)、[Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md) | 先得到可观察的运行环境，再读实现更容易建立直觉 |
| 看能力边界 | [核心能力与应用案例](./3-he-xin-neng-li-yu-ying-yong-an-li.md) | 了解系统能完成哪些研究、分析、生成与交付任务 |
| 看系统边界 | [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md)、[Java 后端 DDD 分层](./7-java-hou-duan-ddd-fen-ceng.md)、[请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)、[LLM 调用与协议路由](./9-llm-diao-yong-yu-xie-yi-lu-you.md) | 理解请求从哪里进入、在哪里编排、结果如何回传 |
| 深入 Agent 运行时 | [ReAct 循环与工具执行管线](./10-react-xun-huan-yu-gong-ju-zhi-xing-guan-xian.md)、[执行账本与历史回放](./11-zhi-xing-zhang-ben-yu-li-shi-hui-fang.md)、[工作记忆与上下文压缩](./12-gong-zuo-ji-yi-yu-shang-xia-wen-ya-suo.md)、[长期记忆体系](./13-chang-qi-ji-yi-ti-xi.md)、[多智能体协作与后台任务](./14-duo-zhi-neng-ti-xie-zuo-yu-hou-tai-ren-wu.md)、[Human-in-the-loop 人机协作](./15-human-in-the-loop-ren-ji-xie-zuo.md)、[工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md) | 这些页面解释 Java Runtime 的核心机制 |
| 工具与技能生态 | [Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)、[浏览器遥控与 OpenCLI](./18-liu-lan-qi-yao-kong-yu-opencli.md) | 理解 Agent 如何获得外部程序性能力和浏览器能力 |
| Python 工具运行时 | [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md)、[DeepSearch 深度检索](./20-deepsearch-shen-du-jian-suo.md)、[多模态 RAG 与知识库](./21-duo-mo-tai-rag-yu-zhi-shi-ku.md)、[NL2SQL 与 Table RAG](./22-nl2sql-yu-table-rag.md)、[代码沙箱与 E2B 集成](./23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md) | 理解重型工具服务的内部结构与边界 |
| 交付与前端工作台 | [文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)、[React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md)、[GenUI 画布与 3D 展示](./26-genui-hua-bu-yu-3d-zhan-shi.md)、[文件预览与历史回放前端](./27-wen-jian-yu-lan-yu-li-shi-hui-fang-qian-duan.md) | 理解用户最终如何看到结果、预览产物与回放过程 |
| 数据与质量保障 | [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)、[Agent 评测框架](./29-agent-ping-ce-kuang-jia.md)、[配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md) | 最后再读持久化、评测、配置和安全边界 |

 Sources: [scripts/start-all.ps1](scripts/start-all.ps1)；[README.md](README.md)；[README.md](README.md)；[README.md](README.md)

如果你只想继续一条最短路径，下一步建议先读 [快速开始](./2-kuai-su-kai-shi.md)，再读 [本地开发环境一键启动](./4-ben-di-kai-fa-huan-jing-jian-qi-dong.md)；当你已经能看到前后端协同运行时，再进入 [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md)。这条顺序与仓库中“先准备环境、再启动 Python/Java/前端、最后理解 Compose 部署”的实际入口一致。Sources: [README.md](README.md)；[README.md](README.md)；[README.md](README.md)；[README.md](README.md)；[scripts/start-all.ps1](scripts/start-all.ps1)