---
title: Docker Compose 容器化部署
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
你当前位于 [Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md)（[You are currently here](./5-docker-compose-rong-qi-hua-bu-shu.md)）。本页聚焦仓库根目录的容器部署入口：用 `docker-compose.yml` 编排 MySQL、Java Backend、`cute-tool` API/sandbox 与 Nginx 前端，并把环境变量、持久化卷、初始化顺序和验收方法一次性串起来。Sources: [README.md](README.md)

## 部署边界与适用场景

这套 Compose 方案适合“用一条命令拉起完整运行环境”的场景：仓库根目录的 `Dockerfile` 与 `docker-compose.yml` 是 README 明确记录的容器部署入口，覆盖数据库、后端、Python 工具服务拆分进程与前端反代；它不等同于本地开发脚本，本页也不展开源码启动细节。Sources: [README.md](README.md)

从交付形态看，Compose 只把前端 Nginx 的 `${WEB_PORT:-3000}:80` 暴露到宿主机，MySQL、Backend、工具服务和 sandbox 都停留在 Compose 内部网络中，通过服务名互相访问。Sources: [docker-compose.yml](docker-compose.yml)

## 容器拓扑总览

读图前提：图中的箭头表示运行时依赖或反向代理方向，不是构建依赖；`:3000` 是宿主机入口，`:80`、`:8100`、`:1601`、`:1602`、`:3306` 是容器网络内部端口。Sources: [docker-compose.yml](docker-compose.yml), [docker/nginx.conf](docker/nginx.conf)

```mermaid
flowchart LR
    U[浏览器] --> FE[frontend<br/>Nginx :80<br/>宿主机 :3000]
    FE -->|/api /web /data| BE[cute-backend<br/>Spring Boot :8100]
    FE -->|/tool| TOOL[cute-tool API<br/>FastAPI :1601]
    BE -->|CUTE_TOOL_BASE_URL| TOOL
    BE --> MYSQL[mysql:8.4<br/>:3306]
    TOOL -->|CUTE_SANDBOX_URL| SB[cute-sandbox<br/>FastAPI :1602]
    MYSQL --> MV[(mysql-data)]
    TOOL --> CV[(cute-data)]
    BE --> CV
```

`Dockerfile` 使用多阶段构建：Backend 由 Maven 阶段构建后复制到 JRE 镜像，并把 OpenCLI 构建产物和 `runtime/skills` 打包进去；`cute-tool` 阶段用 Python 3.11 与 `uv` 安装依赖；前端阶段先构建 React 产物，再复制到 Nginx 镜像。Sources: [Dockerfile](Dockerfile), [Dockerfile](Dockerfile), [Dockerfile](Dockerfile)

| 服务 | 构建/镜像 | 内部端口 | 是否暴露宿主机 | 关键职责 |
| :--- | :--- | :--- | :--- | :--- |
| `mysql` | `mysql:8.4` | `3306` | 否 | 业务库，使用 `mysql-data` 卷持久化，并挂载初始化 SQL |
| `cute-sandbox` | `Dockerfile` / `target: cute-tool` | `1602` | 否 | `CUTE_TOOL_ROLE=sandbox`，单 worker，承载 bash/code/desktop 类工具 |
| `cute-tool` | `Dockerfile` / `target: cute-tool` | `1601` | 否 | `CUTE_TOOL_ROLE=api`，多 worker，代理 sandbox 路由并提供文件服务 |
| `cute-backend` | `Dockerfile` / `target: backend` | `8100` | 否 | Spring Boot 后端，连接 MySQL 与 `cute-tool`，共享文件卷 |
| `frontend` | `Dockerfile` / `target: frontend` | `80` | 是，默认 `3000` | Nginx 托管前端静态资源并反代后端与工具服务 |

Sources: [docker-compose.yml](docker-compose.yml)

Nginx 是唯一外部入口：`/tool/` 转发到 `cute-tool:1601`，`/web/`、`/api/`、`/data/` 转发到 `cute-backend:8100`，浏览器 relay 路径额外启用 WebSocket Upgrade；静态资源走 `try_files` 回退到 `index.html`。Sources: [docker/nginx.conf](docker/nginx.conf), [docker/nginx.conf](docker/nginx.conf), [docker/nginx.conf](docker/nginx.conf), [docker/nginx.conf](docker/nginx.conf)

| 外部路径 | 转发目标 | 部署意义 |
| :--- | :--- | :--- |
| `/tool/` | `http://cute-tool:1601/` | 前端与浏览器统一访问 Python 文件服务与工具 API |
| `/web/` | `http://cute-backend:8100` | 健康检查、SSE 与普通 Web 接口 |
| `/api/` | `http://cute-backend:8100` | 后端业务 API |
| `/api/agent/browser/relay` | `http://cute-backend:8100` | WebSocket 浏览器 relay |
| `/data/` | `http://cute-backend:8100` | 数据分析与查询类接口 |
| `/` | 本地静态目录 | React 工作台入口与前端路由回退 |

Sources: [docker/nginx.conf](docker/nginx.conf), [docker/nginx.conf](docker/nginx.conf)

## 部署前准备

部署前至少准备三件事：创建 `cute-tool/.env`、填写数据库与模型凭证、初始化 `Cute-BrowserStack` 子模块。`README.md` 明确要求 `.env` 中至少填写 MySQL 密码、`OPENAI_BASE_URL` 和 `OPENAI_API_KEY`；Dockerfile 又依赖 `Cute-BrowserStack/adapter-host` 的源码参与 OpenCLI 构建。Sources: [README.md](README.md), [Dockerfile](Dockerfile)

| 前置项 | 操作或变量 | 为什么需要 |
| :--- | :--- | :--- |
| 环境文件 | `cp cute-tool/.env_template cute-tool/.env` | Compose 的多个服务通过 `env_file` 读取它 |
| 数据库密码 | `MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD` | Compose 对这两个变量使用 `:?...` 强制校验 |
| 内部 RPC 密钥 | `ADAPTER_HOST_SECRET` | Java Hub 内部 RPC 必填变量 |
| 模型凭证 | `OPENAI_BASE_URL`、`OPENAI_API_KEY` | README 要求至少填写的基础模型接入配置 |
| Git 子模块 | `git submodule update --init --recursive` | 构建阶段需要 `Cute-BrowserStack/adapter-host` |
| 外部文件地址 | `PUBLIC_TOOL_URL` | 决定容器内生成的对外文件 URL 前缀，默认 `http://localhost:3000/tool` |

Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

部署文件集中在仓库根目录，但构建上下文会刻意排除本地 `.env`、依赖目录、构建产物与运行日志，避免把宿主机状态带进镜像。Sources: [.dockerignore](.dockerignore), [.dockerignore](.dockerignore)

```text
.
├── docker-compose.yml
├── Dockerfile
├── docker/nginx.conf
├── cute-tool/
│   ├── .env_template
│   └── .env                       # 本地创建，不进入构建上下文
├── Cute-BrowserStack/
│   └── adapter-host/              # 构建前需初始化 submodule
├── Cute-agent-app/src/main/resources/db/
│   ├── schema.sql
│   └── data.sql
└── runtime/skills/
```

Sources: [docker-compose.yml](docker-compose.yml), [Dockerfile](Dockerfile), [Dockerfile](Dockerfile), [.dockerignore](.dockerignore)

## 标准部署流程

下面的流程采用 README 中的官方命令顺序：先准备环境文件与子模块，再构建镜像，随后初始化文件服务 SQLite 元数据，最后后台启动全栈服务。Sources: [README.md](README.md)

```mermaid
flowchart TD
    A[创建并编辑 cute-tool/.env] --> B[初始化 Cute-BrowserStack 子模块]
    B --> C[docker compose build]
    C --> D[运行一次性 init_db 命令]
    D --> E[docker compose up -d]
    E --> F[访问 3000 与 /web/health 验收]
```

Sources: [README.md](README.md)

```bash
cp cute-tool/.env_template cute-tool/.env
# 编辑 cute-tool/.env，至少填写 MySQL 密码、OPENAI_BASE_URL 和 OPENAI_API_KEY

git submodule update --init --recursive

docker compose --env-file cute-tool/.env build

docker compose --env-file cute-tool/.env run --rm --no-deps \
  --entrypoint python cute-tool -m cute_tool.db.db_engine

docker compose --env-file cute-tool/.env up -d
```

Sources: [README.md](README.md)

初始化命令必须由 `cute-tool` 镜像执行，因为 Compose 会把 `SQLITE_DB_PATH` 覆盖为 `/data/autobots.db`，而 `db_engine.py` 在运行时读取该变量并创建 SQLAlchemy 引擎；`init_db()` 基于 SQLModel 元数据建表，属于幂等操作。Sources: [docker-compose.yml](docker-compose.yml), [db_engine.py](cute-tool/cute_tool/db/db_engine.py), [db_engine.py](cute-tool/cute_tool/db/db_engine.py)

也可以从 `Cute-agent-app` 目录执行 `./build.sh` 构建全部镜像；脚本会检查子模块与 `.env` 是否存在，并显式使用 `docker-compose.yml` 和同一个环境文件。Sources: [Cute-agent-app/build.sh](Cute-agent-app/build.sh), [README.md](README.md)

## 关键配置参数

Compose 的环境变量分两类：一类由 Compose 自己注入并覆盖容器行为，例如服务角色、端口、内部 URLs、共享卷路径；另一类来自 `cute-tool/.env`，例如模型凭证、搜索、E2B、代理等能力配置。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [cute-tool/.env_template](cute-tool/.env_template)

| 变量 | 默认值 | 作用 | 备注 |
| :--- | :--- | :--- | :--- |
| `MYSQL_DATABASE` | `ai-agent-station` | MySQL 业务库名 | 同时传给 MySQL 与 Backend |
| `MYSQL_USER` | `cute` | MySQL 应用用户 | 由 Compose 强制使用 |
| `MYSQL_PASSWORD` | 无 | MySQL 应用用户密码 | 必填，缺失时 Compose 直接报错 |
| `MYSQL_ROOT_PASSWORD` | 无 | MySQL root 密码 | 必填，同时用于 healthcheck |
| `WEB_PORT` | `3000` | 宿主机访问前端端口 | 映射到 Nginx 容器 `:80` |
| `PUBLIC_TOOL_URL` | `http://localhost:3000/tool` | 对外文件服务 URL 前缀 | 远端部署应改为可公网访问的地址 |
| `TOOL_WORKERS` | `3` | `cute-tool` API worker 数 | sandbox 固定为 `1` |
| `ADAPTER_HOST_SECRET` | 无 | 浏览器 relay 内部 RPC 密钥 | 必填 |
| `KERNEL_API_KEY` | 空 | Kernel 云端浏览器能力 | 可选，按能力启用 |
| `CUTE_FILE_ARTIFACT_LOCAL_FILE_MODE` | `register` | 本地文件产物登记方式 | 共享卷部署保持默认值 |
| `SERVICE_BASE_URL` | 空 | 前端后端地址构建参数 | 留空时前端走同源 Nginx 反代 |
| `CUTE_TOOL_BASE_URL` | `/tool` | 前端工具服务地址构建参数 | 与 Nginx `/tool/` 路径对应 |
| `VITE_Mrag_TOOL_URL` | `/tool` | 前端 MRAG 工具地址构建参数 | 与 Nginx `/tool/` 路径对应 |

Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

从源码启动迁移到 Compose 时，最容易出错的是“宿主机地址”和“容器服务名地址”混用。Compose 中 MySQL 主机名是 `mysql`，Backend 访问工具服务的地址是 `http://cute-tool:1601`，API 访问 sandbox 的地址是 `http://cute-sandbox:1602`，前端则保持同源路径由 Nginx 转发。Sources: [docker-compose.yml](docker-compose.yml), [ui/vite.config.ts](ui/vite.config.ts)

| 场景 | 源码/本机写法 | Compose 内写法 |
| :--- | :--- | :--- |
| MySQL 主机 | `127.0.0.1:3306` | `mysql:3306` |
| Backend 工具服务 | `http://localhost:1601` | `http://cute-tool:1601` |
| API 到 sandbox | `http://127.0.0.1:1602` | `http://cute-sandbox:1602` |
| SQLite 路径 | `autobots.db` | `/data/autobots.db` |
| 文件产物目录 | `file_db_dir` / 本地目录 | `/data/skilloutput` |
| 宿主机代理 | `http://127.0.0.1:7890` | `http://host.docker.internal:7890` |
| 前端后端地址 | `http://localhost:8100` | 留空，走 `/api`、`/web` 同源反代 |

Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [cute-tool/.env_template](cute-tool/.env_template), [cute-tool/.env_template](cute-tool/.env_template), [README.md](README.md), [ui/vite.config.ts](ui/vite.config.ts)

如果宿主机上运行了代理，需要把 `PROXY` 设为 `http://host.docker.internal:7890` 这类容器可解析地址；`cute-tool` 与 `cute-backend` 都配置了 `host.docker.internal:host-gateway`，用于从容器访问宿主机服务。Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

## 数据卷与初始化语义

Compose 定义了两个命名卷：`mysql-data` 保存 MySQL 数据目录，`cute-data` 保存 Python 文件服务数据库、MRAG SQLite 元数据、日志和文件产物。MySQL 初始化 SQL 通过只读挂载进入 `/docker-entrypoint-initdb.d/`，但 README 明确说明它们只在首次创建 `mysql-data` 卷时执行。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [README.md](README.md)

`cute-data` 同时挂给 `cute-tool` 和 `cute-backend`：工具侧使用 `/data`，后端侧使用 `/data` 与 `/app/data`；后端 `WORKSPACE_ROOT=/data/skilloutput`，工具服务 `FILE_SAVE_PATH=/data/skilloutput`，两者一致时 `CUTE_FILE_ARTIFACT_LOCAL_FILE_MODE=register` 才能走零拷贝登记路径。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [README.md](README.md)

| 卷 | 挂载位置 | 保存内容 | 运维注意 |
| :--- | :--- | :--- | :--- |
| `mysql-data` | `mysql:/var/lib/mysql` | MySQL 数据目录 | 初始化 SQL 只在首次建卷时执行 |
| `cute-data` | `cute-tool:/data` | `autobots.db`、`mrag_sqlite.db`、日志、文件产物 | 被工具进程与后端共同使用 |
| `cute-data` | `cute-backend:/data`、`/app/data` | 后端可见的共享工作区与数据目录 | 保持 `WORKSPACE_ROOT=/data/skilloutput` |

Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [README.md](README.md)

除非明确要重建环境，不要使用会删除命名卷的命令清理 `mysql-data` 或 `cute-data`；Compose 文件中这两个卷没有声明为 external，因此它们属于当前 Compose 项目的本地持久化状态。Sources: [docker-compose.yml](docker-compose.yml)

## 启动验收与常用操作

标准验收入口是 `http://localhost:${WEB_PORT:-3000}`，健康探活接口是 `/web/health`；由于 Nginx 把 `/web/` 代理到 Backend，健康检查实际落到 Spring Boot 服务。Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml), [docker/nginx.conf](docker/nginx.conf)

| 命令 | 用途 | 适用时机 |
| :--- | :--- | :--- |
| `docker compose --env-file cute-tool/.env ps` | 查看服务状态与健康检查 | 启动后、排障前 |
| `docker compose --env-file cute-tool/.env logs -f cute-backend` | 跟踪后端日志 | 健康检查失败或 API 异常 |
| `docker compose --env-file cute-tool/.env logs -f cute-tool` | 跟踪工具 API 日志 | 文件服务或工具路由异常 |
| `docker compose --env-file cute-tool/.env logs -f cute-sandbox` | 跟踪 sandbox 日志 | 代码执行或桌面会话异常 |
| `docker compose --env-file cute-tool/.env restart cute-backend` | 重启单个服务 | 配置变更后重载容器 |
| `docker compose --env-file cute-tool/.env down` | 停止并移除容器与网络 | 需要保留卷时 |
| `docker compose --env-file cute-tool/.env down -v` | 同时删除命名卷 | 仅在确认可丢弃数据库和文件产物时 |

Sources: [docker-compose.yml](docker-compose.yml), [README.md](README.md)

健康检查分布在关键依赖上：MySQL 使用 `mysqladmin ping`，`cute-sandbox` 与 `cute-tool` 检查各自 `/docs`，Backend 等待 MySQL 与 `cute-tool` 健康后才启动；`cute-tool` 自身又等待 `cute-sandbox` 健康。Sources: [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

## 常见问题定位

Compose 启动失败通常先发生在配置解析、构建上下文或健康检查三个阶段；下表中的现象都能直接对应到仓库内的环境变量、构建步骤或代理配置。Sources: [docker-compose.yml](docker-compose.yml), [Dockerfile](Dockerfile), [docker/nginx.conf](docker/nginx.conf), [README.md](README.md)

| 现象 | 优先检查 | 处理方向 |
| :--- | :--- | :--- |
| `MYSQL_PASSWORD is required` 或 `ADAPTER_HOST_SECRET is required` | `.env` 是否传入且变量非空 | 补齐变量，并确认命令带 `--env-file cute-tool/.env` |
| 找不到 `cute-tool/.env` | 环境文件是否已创建 | 从 `cute-tool/.env_template` 复制并填写 |
| 构建 OpenCLI 阶段失败 | 子模块是否初始化 | 执行 `git submodule update --init --recursive` |
| 页面可打开但 `/api` 502 | `cute-backend` 是否健康 | 查看 Backend 日志与 MySQL 依赖状态 |
| `/tool` 404 或文件预览 URL 不对 | Nginx `/tool/` 与 `PUBLIC_TOOL_URL` | 确认外部 URL 指向可访问的 Nginx 前缀 |
| 容器内访问宿主机代理失败 | `PROXY` 与 `host.docker.internal` | Docker Compose 中将代理主机改为 `host.docker.internal` |
| 重启后业务数据还在但新 SQL 未生效 | `mysql-data` 卷是否已存在 | 初始化 SQL 只在首次创建卷时执行 |

Sources: [README.md](README.md), [README.md](README.md), [docker-compose.yml](docker-compose.yml), [Dockerfile](Dockerfile), [cute-tool/api/__init__.py](cute-tool/cute_tool/api/__init__.py)

## 阅读路径

完成本页后，若你想先对照本地脚本启动方式，可回到 [本地开发环境一键启动](./4-ben-di-kai-fa-huan-jing-jian-qi-dong.md)；若要从容器拓扑继续理解服务职责，进入 [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md)；涉及卷初始化、Schema 变更和迁移策略时阅读 [数据库 Schema 与迁移](28-shu-ju-ku-schema-yu-qian-yi)；处理密钥、外部地址和代理规则时参考 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。Sources: [README.md](README.md)