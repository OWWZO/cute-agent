---
title: 快速开始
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
本页先提出并验证一个架构假设：**Cute 的“快速开始”不是启动一个单体应用，而是把 React 工作台、Java Agent 后端、Python 工具运行时与 MySQL 按固定端口串起来**。验证依据很直接：一键脚本分别拉起 Python、后端、评测和前端四个窗口，而 `docker-compose.yml` 则把 MySQL、sandbox、tool、backend 与 frontend 编排成容器服务。你当前位于「入门指南 → [快速开始](./2-kuai-su-kai-shi.md)」。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [docker-compose.yml](docker-compose.yml), [README.md](README.md)

完成本页后，你应该得到一个可访问的本机工作台，理解该打开哪个地址、每个端口对应什么进程，并能在“源码本地启动”和“Docker Compose 启动”之间做出选择。本页只覆盖启动路径与最小验证，不展开 Agent 循环、SSE 协议或数据库迁移细节。Sources: [README.md](README.md), [README.md](README.md)

## 一、先建立全局图：启动后到底有哪些服务

看下面的图之前，只需记住四件事：**前端负责交互与展示，Java 后端负责 Agent 编排，Python 工具运行时负责 DeepSearch、RAG、代码执行等重型工具，MySQL 保存业务与执行事实**；评测后端是可选侧车，不影响主对话链路的最小启动。Sources: [README.md](README.md), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```mermaid
flowchart LR
    U[开发者浏览器] --> F[React 工作台\nui/ :3000]
    F -->|Vite /web 代理| B[Java Agent 后端\n:8100]
    F -->|Vite /tool 代理| T[Python Tool API\n:1601]
    F -->|Vite /eval-api 代理| E[评测后端\n:8765 可选]
    B -->|HTTP 调用工具| T
    B -->|JDBC| M[(MySQL 8\n:3306)]
    T --> S[Python Sandbox\n:1602]
    B --> O[OpenCLI / BrowserStack]
```

Sources: [ui/vite.config.ts](ui/vite.config.ts), [scripts/start-all.ps1](scripts/start-all.ps1), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [cute-tool/start-split.ps1](cute-tool/start-split.ps1)

这个仓库可以理解为一个“多进程单体仓库”：**源码层按模块拆分，运行层按服务拆分**。Java 侧包含 `api`、`app`、`case`、`domain`、`trigger`、`infrastructure`、`types` 七个 Maven 模块，运行时再从 `Cute-agent-app` 启动；Python 侧以 `cute-tool` 为独立 FastAPI 服务；前端位于 `ui`；评测服务位于 `evals/agent`。Sources: [pom.xml](pom.xml), [Cute-agent-app/src/main/java/org/wwz/ai/Application.java](Cute-agent-app/src/main/java/org/wwz/ai/Application.java), [cute-tool/README.md](cute-tool/README.md), [evals/agent/README.md](evals/agent/README.md)

```text
Cute-agent/
├── ui/                         # React 工作台，开发端口 3000
├── Cute-agent-app/             # Spring Boot 启动模块
├── Cute-agent-{api,case,...}/  # Java 领域、用例、接口与基础设施模块
├── cute-tool/                  # Python 工具服务：api 1601 / sandbox 1602
├── evals/agent/                # 评测与任务复盘后端：8765
├── scripts/start-*.ps1         # Windows 本地一键/分服务启动脚本
├── runtime/skills/             # Agent 可加载技能
├── docker-compose.yml          # 容器化部署入口
└── Dockerfile                  # backend / tool / frontend 镜像构建
```

Sources: [pom.xml](pom.xml), [scripts/start-all.ps1](scripts/start-all.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [Dockerfile](Dockerfile), [docker-compose.yml](docker-compose.yml)

## 二、选择启动路径

新手可以先按场景选择，而不是一上来就记所有命令。**只想尽快看到界面并完成容器化验证，选 Docker Compose；准备在本机改代码调试，选 Windows PowerShell 一键脚本；不使用 Windows 或希望逐个控制进程，选手动源码启动。** Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [README.md](README.md)

| 场景 | 推荐路径 | 入口 | 特点 |
| :--- | :--- | :--- | :--- |
| 本机开发、需要热更新 | 源码一键脚本 | `pwsh -File .\scripts\start-all.ps1` | 四个独立窗口，关窗口即停对应服务 |
| 只想单独启动某层 | 分服务脚本 | `scripts/start-*.ps1` | 可只启动 Python、后端、前端或评测 |
| 容器部署验证 | Docker Compose | `docker compose ... up -d` | 包含 MySQL、前后端、工具服务的完整栈 |
| 跨平台手动启动 | README 源码步骤 | Maven / uv / pnpm 命令 | 更通用，但需要自己管理多个终端 |

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [README.md](README.md)

## 三、准备环境与依赖

源码本地启动需要 JDK 21、Maven 3.8+、Node.js 20+ 与 pnpm、Python 3.11+ 与 uv、MySQL 8，以及一个 OpenAI-compatible LLM API；Qdrant、Elasticsearch、图像模型、搜索服务和 E2B 沙箱都属于可选能力。若使用 Windows 一键脚本，还需要 PowerShell 7，因为所有 `start-*.ps1` 脚本都声明了 `#Requires -Version 7.0`。Sources: [README.md](README.md), [pom.xml](pom.xml), [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1)

首次获取代码时推荐使用带子模块的克隆方式；如果仓库已经存在但没有子模块，再补执行 `git submodule update --init --recursive`。Twitter/Reddit 读取能力依赖宿主 CLI，需要安装 `twitter-cli` 与 `rdt-cli`，并确保 `twitter`、`rdt` 位于运行 Java 后端的 PATH 中。Sources: [README.md](README.md)

```powershell
git clone --recurse-submodules https://github.com/OWWZO/ai-agent.git
cd ai-agent

uv tool install twitter-cli
uv tool install rdt-cli
```

Sources: [README.md](README.md)

## 四、完成首次配置

最小配置文件只有两类：**`cute-tool/.env` 提供 LLM、搜索、代理和文件服务配置；`ui/.env` 告诉 Vite 应该把 `/web` 请求转发到哪个后端地址**。模板中 `OPENAI_API_KEY` 与 `OPENAI_BASE_URL` 是核心 LLM 配置；登录态平台明确不通过 `cute-tool/.env` 存放 Cookie 或 token。Sources: [cute-tool/.env_template](cute-tool/.env_template), [cute-tool/.env_template](cute-tool/.env_template), [ui/.env](ui/.env), [ui/vite.config.ts](ui/vite.config.ts)

| 配置项 | 所在文件 | 作用 | 首次启动建议 |
| :--- | :--- | :--- | :--- |
| `OPENAI_API_KEY` / `OPENAI_BASE_URL` | `cute-tool/.env` | LLM 基础凭证与地址 | 必填，来源见模板 |
| `SERVICE_BASE_URL` | `ui/.env` | 前端 `/web` 代理目标 | 本地通常为 `http://127.0.0.1:8100` |
| `VITE_SUBAGENT_CHILD_SESSION` | `ui/.env` | 前端子会话流开关 | 当前仓库值为 `1` |
| `MYSQL_PASSWORD` / `MYSQL_ROOT_PASSWORD` | Compose 环境变量 | MySQL 容器密码 | Docker 路径必填 |
| `ADAPTER_HOST_SECRET` | Compose 环境变量 | Java Hub 内部 RPC 密钥 | Docker 路径必填 |
| `CUTE_OPENCLI_MAIN` / `CUTE_OPENCLI_BSK` | 后端环境变量 | OpenCLI / BSK 入口路径 | 仓库不在默认盘符路径时设置 |

Sources: [cute-tool/.env_template](cute-tool/.env_template), [ui/.env](ui/.env), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)

初始化 MySQL 时，创建与开发配置一致的 `ai-agent-station` 数据库，并导入 `schema.sql` 与 `data.sql`。本地开发配置默认连接 `127.0.0.1:3306/ai-agent-station`，账号密码是示例值；如果你的本机 MySQL 不同，需要同步调整开发配置。Sources: [README.md](README.md), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)

```bash
mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS \`ai-agent-station\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
mysql -u root -p ai-agent-station < Cute-agent-app/src/main/resources/db/schema.sql
mysql -u root -p ai-agent-station < Cute-agent-app/src/main/resources/db/data.sql
```

Sources: [README.md](README.md)

Python 工具运行时首次需要创建虚拟环境、生成 `.env`，并初始化文件服务 SQLite 元数据；该初始化只需执行一次，默认创建 `cute-tool/autobots.db`。本地 `start-split.ps1` 会强制使用 `cute-tool/.venv`，并把 sandbox 放在 `1602`、API 放在 `1601`。Sources: [README.md](README.md), [cute-tool/README.md](cute-tool/README.md), [cute-tool/start-split.ps1](cute-tool/start-split.ps1)

```powershell
cd cute-tool
uv sync
Copy-Item .env_template .env
# 编辑 .env，至少填写 OPENAI_API_KEY 与 OPENAI_BASE_URL
uv run python -m cute_tool.db.db_engine
cd ..
```

Sources: [README.md](README.md), [cute-tool/README.md](cute-tool/README.md)

## 五、Windows 一键启动源码开发环境

如果你在本机修改源码，推荐使用 `scripts/start-all.ps1`。它会分别启动 `cute-python`、`cute-backend`、`cute-eval`、`cute-frontend` 四个窗口；每个脚本重复执行时会先清理自己的端口，所以再次运行等价于重启。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

```powershell
pwsh -File .\scripts\start-all.ps1
```

Sources: [scripts/start-all.ps1](scripts/start-all.ps1)

一键脚本包含评测后端，因此首次运行前还要准备 `evals/agent` 的虚拟环境；否则 `start-eval.ps1` 会提示缺少环境并退出。评测服务默认读取 `evals/agent/config/task-review.yaml`，并把 Java 后端地址设为 `http://127.0.0.1:8100`。Sources: [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```powershell
cd evals/agent
uv sync --extra service --extra judge
cd ..\..
```

Sources: [scripts/start-eval.ps1](scripts/start-eval.ps1), [evals/agent/README.md](evals/agent/README.md)

启动成功后，默认端口如下。**这些端口是排查问题的第一入口：前端打不开看 3000，对话无响应看 8100，工具或文件预览异常看 1601/1602。** Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [docker-compose.yml](docker-compose.yml)

| 服务 | 本地地址 / 端口 | 主要职责 |
| :--- | :--- | :--- |
| React 工作台 | `http://localhost:3000` | 页面、SSE 渲染、文件预览、GenUI |
| Java 后端 | `http://127.0.0.1:8100` | Agent 编排、工具调度、执行账本 |
| Python Tool API | `1601` | DeepSearch、RAG、文件服务等工具接口 |
| Python Sandbox | `1602` | 代码执行隔离进程 |
| 评测后端 | `http://127.0.0.1:8765` | 任务复盘与评测服务 |
| MySQL | `127.0.0.1:3306` | 本地开发数据库 |

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)

## 六、手动分服务启动

如果不想启动评测服务，或者只想重启其中一层，可以在不同终端分别运行下面的脚本。Python 脚本会包装 `cute-tool/start-split.ps1` 并在退出时清理残留进程；后端脚本会停止 8100 端口旧进程、增量编译并直接以 `target/classes + 依赖 jar` 启动；前端脚本在缺少 `node_modules` 时会自动 `pnpm install`，随后运行 `pnpm dev`。Sources: [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1)

```powershell
# 终端 1：Python 工具运行时
pwsh -File .\scripts\start-python.ps1

# 终端 2：Java 后端
pwsh -File .\scripts\start-backend.ps1

# 终端 3：可选评测后端
pwsh -File .\scripts\start-eval.ps1

# 终端 4：前端开发服务器
pwsh -File .\scripts\start-frontend.ps1
```

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1)

非 Windows 环境可以沿用 README 的通用源码步骤：先打包并运行 `Cute-agent-app.jar`，再进入 `ui` 执行 `pnpm install && pnpm dev`。README 给出的后端健康检查命令是 `curl http://127.0.0.1:8100/web/health`，前端最终打开 `http://localhost:3000`。Sources: [README.md](README.md), [README.md](README.md)

## 七、Docker Compose 快速验证

Docker Compose 路径适合一次性拉起完整栈：MySQL、Python sandbox、Python tool、Java backend 和 Nginx 前端都在 Compose 中定义。部署前必须准备 `cute-tool/.env`，至少填写 MySQL 密码、OpenAI 地址和密钥；Compose 还要求提供 `ADAPTER_HOST_SECRET` 作为 Java Hub 内部 RPC 密钥。Sources: [README.md](README.md), [docker-compose.yml](docker-compose.yml), [docker-compose.yml](docker-compose.yml)

```powershell
Copy-Item cute-tool\.env_template cute-tool\.env
# 编辑 cute-tool/.env，至少填写 MySQL 密码、OPENAI_BASE_URL 和 OPENAI_API_KEY

git submodule update --init --recursive
docker compose --env-file cute-tool\.env build
docker compose --env-file cute-tool\.env run --rm --no-deps --entrypoint python cute-tool -m cute_tool.db.db_engine
docker compose --env-file cute-tool\.env up -d
```

Sources: [README.md](README.md), [Dockerfile](Dockerfile), [docker-compose.yml](docker-compose.yml)

启动后访问 `http://localhost:3000`；README 给出的容器路径探活地址是 `http://localhost:3000/web/health`。Nginx 会把 `/web/`、`/api/`、`/tool/` 和浏览器 Relay 路径分别转发到后端或工具服务，因此容器部署时不应直接依赖宿主机上的 8100/1601 端口。Sources: [README.md](README.md), [docker/nginx.conf](docker/nginx.conf), [docker/nginx.conf](docker/nginx.conf)

## 八、首次启动常见问题

下面这些问题几乎都来自“配置没落到对应服务”或“端口被旧进程占用”。排查时先按端口确认服务是否起来，再检查对应环境变量和初始化步骤。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [cute-tool/README.md](cute-tool/README.md)

| 症状 | 优先检查 | 处理方向 |
| :--- | :--- | :--- |
| 前端打开但对话请求失败 | `8100`、`ui/.env` 的 `SERVICE_BASE_URL` | 确认后端已启动，前端 `/web` 代理目标正确 |
| 后端启动失败 | JDK 21、Maven 3.8+、8100 端口 | 先看 Maven 编译错误；脚本会自动清理旧端口 |
| Python 工具不可用 | 1601、1602、`.venv` | 在 `cute-tool` 执行 `uv sync`，确认 SQLite 已初始化 |
| 文件预览打不开 | `FILE_SERVER_URL` | 本地脚本应使用 HTTP 文件服务地址，不要写成磁盘目录 |
| 一键脚本提示评测环境缺失 | `evals/agent/.venv` | 在 `evals/agent` 执行带 `service`、`judge` extras 的 `uv sync` |
| 浏览器/OpenCLI 不可用 | OpenCLI 入口路径与子模块 | 初始化子模块并构建 `adapter-host`；路径不在默认值时设置相关环境变量 |
| Docker 启动报变量缺失 | `.env` 与 `--env-file` | 补齐 `MYSQL_PASSWORD`、`MYSQL_ROOT_PASSWORD`、`ADAPTER_HOST_SECRET` |

Sources: [ui/vite.config.ts](ui/vite.config.ts), [scripts/start-backend.ps1](scripts/start-backend.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/README.md](cute-tool/README.md), [scripts/start-eval.ps1](scripts/start-eval.ps1), [README.md](README.md), [docker-compose.yml](docker-compose.yml)

## 下一步阅读

建议按下面的顺序继续：**先看产品语义，再看能力案例，然后深入你实际采用的启动方式，最后补架构细节**。如果你已经通过本页启动成功，下一条最自然的路径是 [核心能力与应用案例](./3-he-xin-neng-li-yu-ying-yong-an-li.md)，用它选择一个真实任务来验证系统是否完整可用。Sources: [README.md](README.md), [README.md](README.md)

- 回到产品入口：[概览](./1-gai-lan.md)
- 选择验证场景：[核心能力与应用案例](./3-he-xin-neng-li-yu-ying-yong-an-li.md)
- 深入理解脚本细节：[本地开发环境一键启动](./4-ben-di-kai-fa-huan-jing-jian-qi-dong.md)
- 继续容器化部署：[Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md)
- 理解服务边界：[异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md)