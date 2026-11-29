---
title: 异构多服务架构总览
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
当前位置：**深入理解 → 架构与基础设施 → [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md)** `[You are currently here]`。本文只讨论系统为什么被拆成多个运行时、各运行时的边界、它们之间的调用路径，以及本地开发与容器部署两种形态；具体 DDD 分层、SSE 协议、LLM 路由和工具内部机制会在后续页面展开。Sources: [README.md](README.md)

## 核心判断：这是按运行时职责切分的多服务系统

**架构假设**是：Cute 不是为了“微服务而微服务”，而是按运行时特征做边界划分——Java 负责长会话 Agent 编排与状态治理，Python 负责重型工具和数据计算，React 负责流式交互与产物呈现，MySQL 与文件存储承担执行事实和产物引用，浏览器链路作为外部能力补充。仓库的架构说明、Maven 模块、Dockerfile 与 Compose 服务定义都稳定支持这一判断。Sources: [README.md](README.md), [pom.xml](pom.xml), [Dockerfile](Dockerfile), [docker-compose.yml](docker-compose.yml)

这个划分的第一性原则是**隔离变化速度与资源模型**：Agent 编排需要事务、会话、并发控制和复杂的业务抽象，适合放在 Java/Spring 生态；搜索、RAG、文档生成、代码执行等工具具有明显的 IO 密集、Python 生态依赖和独立扩缩容诉求，适合放在 FastAPI 运行时；前端则需要独立迭代、流式渲染和产物预览能力。README 的能力分层描述与启动脚本中的独立端口、独立进程窗口体现了这一点。Sources: [README.md](README.md), [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

## 总体架构图

下图把边缘入口、前端、Java Agent Runtime、Python Tool Runtime、Sandbox、存储与评测服务放在同一视图中。图中的路径与端口不是抽象示例，而是直接来自 Nginx 反代规则、Compose 服务定义和本地启动脚本。Sources: [docker/nginx.conf](docker/nginx.conf), [docker-compose.yml](docker-compose.yml), [scripts/start-all.ps1](scripts/start-all.ps1)

```mermaid
flowchart LR
    Browser["浏览器用户"]

    subgraph Edge["统一入口"]
        Nginx["Nginx :80<br/>/tool /web /api /data<br/>browser relay WS"]
    end

    subgraph UI["交付与前端工作台"]
        React["React Workbench<br/>dev :3000 / dist static"]
    end

    subgraph JavaRuntime["Java Agent Runtime"]
        Backend["cute-backend :8100<br/>Agent 编排 / 会话 / HITL / Ledger"]
        Modules["Maven 多模块<br/>api app case domain<br/>infrastructure trigger types"]
        Backend --- Modules
    end

    subgraph PythonRuntime["Python 工具运行时"]
        Tool["cute-tool api :1601<br/>FastAPI /v1 工具路由"]
        Sandbox["cute-sandbox :1602<br/>bash / code_execution<br/>workers=1"]
        Tool -. reverse proxy .-> Sandbox
    end

    subgraph BrowserCapability["浏览器能力辅助链路"]
        Adapter["Cute-BrowserStack<br/>adapter-host / OpenCLI"]
        Extension["Browser Extension<br/>Cute Browser Relay"]
        Adapter --- Extension
    end

    subgraph Storage["持久化与产物"]
        MySQL[("MySQL 8.4<br/>schema / data / ledger")]
        Files[("cute-data<br/>/data/skilloutput<br/>产物与工作区")]
    end

    Eval["Eval Service<br/>local :8765"]

    Browser --> Nginx
    Nginx --> React
    Nginx -->|"/api /web /data"| Backend
    Nginx -->|"/tool"| Tool
    Nginx -->|"WS relay"| Backend
    Backend -->|"CUTE_TOOL_BASE_URL"| Tool
    Backend --> MySQL
    Backend --> Files
    Tool --> Files
    Backend --> Adapter
    Eval -->|"CUTE_EVAL_JAVA_BASE_URL"| Backend
```

Sources: [docker/nginx.conf](docker/nginx.conf), [docker-compose.yml](docker-compose.yml), [Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml), [scripts/start-eval.ps1](scripts/start-eval.ps1)

## 服务与职责边界

从职责看，系统可以分成七类运行时或基础设施。这里的表只描述**边界与入口**，不展开各模块内部实现；例如 Java 内部 DDD 层次、SSE 事件协议、LLM 选择逻辑都属于后续页面。Sources: [README.md](README.md), [pom.xml](pom.xml)

| 组成 | 主要职责 | 稳定边界 / 入口 | 关键证据 |
| :--- | :--- | :--- | :--- |
| React Workbench | 用户交互、流式展示、产物预览、GenUI 画布 | dev `:3000`，生产构建为 Nginx 静态资源 | [ui/vite.config.ts](ui/vite.config.ts), [Dockerfile](Dockerfile) |
| Nginx Edge | 单端口统一入口，按路径反代前端与后端服务 | `/tool/`、`/web/`、`/api/`、`/data/`、browser relay WS | [docker/nginx.conf](docker/nginx.conf) |
| Java Agent Runtime | 会话、Agent 编排、执行账本、HITL、工具调度 | `:8100`，依赖 MySQL 与 `cute-tool` | [docker-compose.yml](docker-compose.yml), [Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml) |
| Python Tool API | FastAPI 工具路由、文件服务、文档与 RAG 等重型能力 | `:1601`，路由前缀 `/v1` | [cute-tool/server.py](cute-tool/server.py), [cute-tool/cute_tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py) |
| Python Sandbox | bash、code execution、desktop session 等隔离执行 | `:1602`，单 worker，由 API 角色反代 | [cute-tool/start-split.sh](cute-tool/start-split.sh), [cute-tool/cute_tool/service_role.py](cute-tool/cute_tool/service_role.py) |
| MySQL / File Store | 执行事实、结构化输出、会话工作区与产物引用 | MySQL `:3306`，共享卷 `/data/skilloutput` | [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml) |
| BrowserStack 辅助链路 | OpenCLI 适配器、浏览器桥接、relay 与浏览器扩展 | Java 通过 CLI / WS relay 调用，容器镜像内置 adapter-host | [.gitmodules](.gitmodules), [Dockerfile](Dockerfile), [Cute-BrowserStack/browser-extension/manifest.json](Cute-BrowserStack/browser-extension/manifest.json) |
| Eval Service | 本地开发与评测任务复盘服务 | 本地 `:8765`，Compose 中未定义该服务 | [scripts/start-eval.ps1](scripts/start-eval.ps1), [docker-compose.yml](docker-compose.yml) |

Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml)

## 目录结构中的架构映射

仓库根目录本身就是一个多运行时工作区：`ui/` 对应前端工作台，多个 `Cute-agent-*` 模块组成 Java 后端，`cute-tool/` 是 Python 工具与沙箱运行时，`Cute-BrowserStack/` 是独立子模块，`evals/agent/` 是评测服务，`docker/` 与根级 `Dockerfile`、`docker-compose.yml` 负责容器装配，`runtime/skills/` 被后端加载为技能目录。Sources: [pom.xml](pom.xml), [.gitmodules](.gitmodules), [Dockerfile](Dockerfile), [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)

```text
Cute-agent/
├─ ui/                              # React 工作台；dev server / 静态产物
├─ Cute-agent-api/                  # Java 多模块：接口定义
├─ Cute-agent-app/                  # Java 启动模块；application.yml / db schema
├─ Cute-agent-case/                 # Java 多模块：用例编排
├─ Cute-agent-domain/               # Java 多模块：领域运行时
├─ Cute-agent-infrastructure/       # Java 多模块：DAO / Remote / Artifact
├─ Cute-agent-trigger/              # Java 多模块：外部触发入口
├─ Cute-agent-types/                # Java 多模块：共享类型
├─ cute-tool/                       # FastAPI Tool Runtime + Sandbox Runtime
│  ├─ server.py                     # Uvicorn/FastAPI 装配入口
│  ├─ start-split.sh                # api:1601 + sandbox:1602 拆分启动
│  └─ cute_tool/api/                # /v1 路由聚合与角色分发
├─ Cute-BrowserStack/               # git submodule：浏览器能力辅助链路
│  ├─ adapter-host/                 # OpenCLI / adapter-host，构建进 backend 镜像
│  ├─ BrowserSkill/                 # 浏览器自动化 CLI/daemon
│  └─ browser-extension/            # Cute Browser 扩展
├─ evals/agent/                     # 本地评测后端 :8765
├─ db/migrations/                   # 顶层数据库迁移
├─ runtime/skills/                  # Skill Runtime 目录
├─ docker/nginx.conf                # 生产入口路由
├─ Dockerfile                       # backend / cute-tool / frontend 构建目标
└─ docker-compose.yml               # mysql / sandbox / tool / backend / frontend
```

Sources: [pom.xml](pom.xml), [Dockerfile](Dockerfile), [docker-compose.yml](docker-compose.yml), [cute-tool/start-split.sh](cute-tool/start-split.sh)

## 入口与通信路径

生产形态下，外部流量先进入 Nginx，再由路径前缀分流：`/tool/` 到 Python Tool API，`/web/`、`/api/`、`/data/` 到 Java 后端，浏览器 relay 路径单独开启 WebSocket upgrade。流式路径显式关闭 buffering/cache，并设置较长读写超时，这与“实时事件流 + 长耗时工具任务”的架构特征一致。Sources: [docker/nginx.conf](docker/nginx.conf)

本地开发形态下，Vite 在 `:3000` 承担前端 dev server 与代理职责：`/web` 指向 `SERVICE_BASE_URL`，`/tool` 指向 `CUTE_TOOL_BASE_URL`，`/eval-api` 默认指向本地评测服务 `:8765`；因此本地开发不依赖 Nginx，但保留了与生产一致的路径前缀语义。Sources: [ui/vite.config.ts](ui/vite.config.ts), [ui/toolProxy.ts](ui/toolProxy.ts)

Java 到 Python 的服务内调用通过 URL 边界完成：Compose 中后端注入 `CUTE_TOOL_BASE_URL=http://cute-tool:1601`，应用配置中本地默认 `web_fetch_url` 也指向 `:1601`。这说明 Java Runtime 并不直接进 Python 进程内部，而是通过 HTTP 服务边界访问工具能力。Sources: [docker-compose.yml](docker-compose.yml), [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)

Python 运行时内部还有一层角色拆分：`api` 角色承载常规工具与文件路由，并把 `bash/code_execution/desktop_session` 反代到 `CUTE_SANDBOX_URL`；`sandbox` 角色只挂载 sandbox 路由，并强制单 worker。这个设计把可并发的普通工具服务和需要更严格控制执行状态的沙箱服务分开。Sources: [cute-tool/cute_tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py), [cute-tool/cute_tool/service_role.py](cute-tool/cute_tool/service_role.py), [cute-tool/server.py](cute-tool/server.py)

## 本地开发与容器部署的对比

本地开发强调“每个服务一个窗口、日志实时可见、关窗口即停止”；`start-all.ps1` 依次启动 Python、Java、Eval、前端四个服务，并暴露 `:8100`、`:8765`、`:3000` 以及 Python 的 `:1601/:1602`。这种形态适合调试跨服务问题，因为每个运行时的边界和端口都非常显式。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

容器部署强调依赖顺序、健康检查与单入口发布：Compose 定义 `mysql`、`cute-sandbox`、`cute-tool`、`cute-backend`、`frontend` 五个服务，`cute-tool` 等待 sandbox 健康，backend 等待 MySQL 与 tool 健康，frontend 只依赖 backend/tool；对外显式发布的端口是 `${WEB_PORT:-3000}:80`。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

| 维度 | 本地开发 | Docker Compose |
| :--- | :--- | :--- |
| 前端 | Vite dev server `:3000`，按需编译与热更新 | Vite 构建静态产物，Nginx `:80` 对外发布 |
| Java 后端 | 脚本增量编译并启动 `org.wwz.ai.Application` | Maven 构建 `Cute-agent-app.jar`，JRE 镜像运行 |
| Python 工具 | `start-split.ps1` 启动 `:1601/:1602` | `cute-tool` 与 `cute-sandbox` 两个服务 |
| 评测服务 | `start-eval.ps1` 启动 `:8765` | Compose 未声明 eval 服务 |
| 文件产物 | Backend 与 cute-tool 同机同目录，`register` 模式 | 共享 `cute-data` 卷，`/data/skilloutput` 零拷贝登记 |
| 服务发现 | 127.0.0.1 固定端口 | Compose 服务名，例如 `cute-tool:1601`、`mysql:3306` |

Sources: [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [docker-compose.yml](docker-compose.yml)

## 文件与状态边界

文件系统是这套架构中最容易被低估的“隐式服务”。本地开发下，后端工作区根模板是 `{repoRoot}/cute-tool/skilloutput/{sessionId}`，注释明确说明源码启动时 Backend 与 cute-tool 同机同目录，因此采用 `register` 模式；生产 Compose 下，backend 与 cute-tool 共享 `cute-data` 卷，并允许通过 `upload` 模式适配不共享目录的部署。Sources: [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml)

这意味着架构图不能只画 HTTP 调用：产物、会话工作区和沙箱文件会通过一个共享根形成第二条数据通路。Compose 同时把 `cute-data` 挂到 backend 的 `/data` 与 `/app/data`，并把 tool/sandbox 的输出根指向 `/data/skilloutput`；文件服务内部 URL 也显式配置为 `http://cute-tool:1601/v1/file_tool`。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

## 浏览器能力作为外部辅助链路

`Cute-BrowserStack/` 是 git submodule，而 Dockerfile 明确提示构建前必须初始化该子模块；backend 镜像只把 `adapter-host` 构建产物、CLI 清单和依赖复制进 `/opt/opencli`，并通过 `CUTE_OPENCLI_COMMAND=node` 与 `CUTE_OPENCLI_MAIN` 指向入口。这说明浏览器链路并非 Java 内部模块，而是由 Java Runtime 通过子进程/CLI 方式编排的外部辅助运行时。Sources: [.gitmodules](.gitmodules), [Dockerfile](Dockerfile), [Dockerfile](Dockerfile)

浏览器扩展自身描述为“与 Cute web app 配对，并在 Chrome 中执行受信任 OpenCLI 命令”的桥接组件；后端配置中 browser relay 路径为 `/api/agent/browser/relay`，生产配置要求 `ADAPTER_HOST_SECRET`。在架构层面，关键点是这条链路跨越了 Web、Java relay、CLI/daemon 与浏览器扩展多个边界，而不是单进程内能力调用。Sources: [Cute-BrowserStack/browser-extension/manifest.json](Cute-BrowserStack/browser-extension/manifest.json), [Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml), [docker/nginx.conf](docker/nginx.conf)

## 架构权衡

| 设计选择 | 收益 | 代价 / 约束 | 证据 |
| :--- | :--- | :--- | :--- |
| Java 与 Python 分离 | 编排逻辑与重型工具运行时解耦，可独立扩缩容 | 需要维护服务间 URL、健康检查、版本兼容 | [docker-compose.yml](docker-compose.yml) |
| Tool API 与 Sandbox 分离 | 普通工具可多 worker，沙箱保持单 worker 与独立路由 | 多一个内部反代边界和端口 | [cute-tool/start-split.sh](cute-tool/start-split.sh) |
| Nginx 单入口 | 前端、工具、后端、WS relay 统一同源路径 | 路由规则成为关键配置面 | [docker/nginx.conf](docker/nginx.conf) |
| 共享文件卷 + `register` | 减少大产物上传复制，前后端共享工作区语义 | 部署必须保证卷与路径一致 | [Cute-agent-app/src/main/resources/application-prod.yml](Cute-agent-app/src/main/resources/application-prod.yml) |
| BrowserStack 作为 submodule | 浏览器适配器可独立演进 | 构建前必须初始化子模块 | [Dockerfile](Dockerfile), [.gitmodules](.gitmodules) |

Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml)

## 阅读路径

如果目标是沿着架构边界逐层深入，建议先读 [Java 后端 DDD 分层](./7-java-hou-duan-ddd-fen-ceng.md) 理解 Java Runtime 内部结构，再读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md) 理解前端与后端之间的实时链路；工具侧随后进入 [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md) 与 [代码沙箱与 E2B 集成](./23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md)，部署细节则转到 [Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md)。这些阅读顺序对应本文已经确认的边界：入口、Java 编排、Python 工具、沙箱与容器装配。Sources: [README.md](README.md), [docker/nginx.conf](docker/nginx.conf), [docker-compose.yml](docker-compose.yml)