---
title: 本地开发环境一键启动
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
本页只解决一件事：在 Windows 本机把 **React 前端、Java Agent 后端、Python 工具运行时、评测后端**按正确顺序拉起来，并把启动前必须完成的准备说清楚。真正的一键入口是 `scripts/start-all.ps1`，它负责编排四个子脚本；数据库、密钥、虚拟环境等前置条件仍需要在首次启动前准备好。[快速开始](./2-kuai-su-kai-shi.md)介绍整体背景，本页聚焦“本地一键启动”的实操路径。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [README.md](README.md)

## 一键启动到底启动了什么

完整开发环境的编排入口定义为四个服务：`cute-python`、`cute-backend`、`cute-eval`、`cute-frontend`。`scripts/start-all.ps1` 会用 PowerShell 7 的 `pwsh` 为每个服务单独开一个终端窗口，并在启动相邻服务之间等待 2 秒，让 Java 编译先推进、前端最后连接后端。每个子脚本都会先清理自己的端口，因此重复执行一键脚本的效果是“重启开发环境”，而不是叠加启动多个实例。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

仓库根目录还有一个名字相似的 `start-all.bat`，但它不是完整环境入口。它只设置 `CUTE_TOOL_WORKERS=5`，然后启动 `cute-tool\start-split.ps1`，也就是只启动 Python 工具运行时；如果你在资源管理器中双击它，不会看到后端、评测和前端窗口。Sources: [start-all.bat](start-all.bat)

下图中的箭头表示本地开发时各进程之间的 **HTTP 代理或服务依赖**，不是代码调用栈。浏览器打开前端 `:3000`，Vite 把 `/web`、`/tool`、`/eval-api` 分别转发到后端、Python 工具运行时和评测后端；Java 后端默认通过 `127.0.0.1:1601` 使用 Web Fetch/工具能力，并连接本机 MySQL；评测后端反过来把 Java 后端地址固定指向 `127.0.0.1:8100`。Sources: [ui/vite.config.ts](ui/vite.config.ts), [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```mermaid
flowchart LR
    Browser[浏览器 localhost:3000] --> UI[React Workbench<br/>Vite dev :3000]
    UI -->|/web| Backend[Java Agent Backend<br/>:8100]
    UI -->|/tool| Tool[cute-tool API<br/>:1601]
    UI -->|/eval-api| Eval[任务复盘评测服务<br/>:8765]
    Backend -->|web_fetch_url / 工具调用| Tool
    Backend -->|Execution Ledger / 业务数据| MySQL[(MySQL<br/>127.0.0.1:3306)]
    Tool -->|CUTE_SANDBOX_URL| Sandbox[Python Sandbox<br/>:1602]
    Eval -->|CUTE_EVAL_JAVA_BASE_URL| Backend
```

Sources: [scripts/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml)

从目录视角看，你只需要认识两个层次：仓库根目录下的 `scripts/` 是“一键编排层”，各子工程目录是“实际服务层”。`start-backend.ps1` 在仓库根运行 Java 主类，`start-frontend.ps1` 切到 `ui/` 运行 Vite，`start-python.ps1` 包装 `cute-tool/start-split.ps1`，`start-eval.ps1` 在 `evals/agent/` 中运行 Uvicorn。Sources: [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```text
Cute-agent/
├── scripts/                         # 一键启动编排层
│   ├── start-all.ps1                # 完整本地环境入口：四个服务
│   ├── start-backend.ps1            # Java Backend :8100
│   ├── start-frontend.ps1           # React/Vite :3000
│   ├── start-python.ps1             # Python 工具链包装器
│   └── start-eval.ps1               # 评测后端 :8765
├── Cute-agent-app/                  # Spring Boot 应用模块
├── cute-tool/                       # FastAPI 工具运行时
│   ├── start-split.ps1              # API :1601 + Sandbox :1602
│   └── .env_template                # 本地环境变量模板
├── evals/agent/                     # 任务复盘评测服务
└── ui/                              # React 工作台
```

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/README.md](cute-tool/README.md), [evals/agent/README.md](evals/agent/README.md)

## 启动流程总览

首次启动遵循“先准备、再一键”的路径。工具链、数据库、`.env`、Python 虚拟环境和评测虚拟环境属于一次性准备；准备好之后，每天开发只需要执行一键命令。下面的流程图把这条路径压缩成从安装工具链到打开工作台的顺序。Sources: [README.md](README.md), [README.md](README.md), [README.md](README.md), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```mermaid
flowchart TD
    A[安装 JDK 21 / Maven / Node / pnpm / Python / uv] --> B[初始化 MySQL 与表结构]
    B --> C[配置 cute-tool/.env 与模型密钥]
    C --> D[创建 cute-tool 与 evals/agent 虚拟环境]
    D --> E[pwsh 执行 scripts/start-all.ps1]
    E --> F[四个独立终端窗口开始滚动日志]
    F --> G[浏览器打开 localhost:3000]
```

Sources: [README.md](README.md), [scripts/start-all.ps1](scripts/start-all.ps1)

## 第一步：检查工具链

一键脚本不会替你安装系统级工具链，因此启动前先确认 JDK 21、Maven 3.8+、Node.js 20+ 与 pnpm、Python 3.11+ 与 uv 都已经在 `PATH` 中，并且本机 MySQL 8 可用。脚本本身要求 PowerShell 7，因为它以 `#Requires -Version 7.0` 声明，并且一键编排时显式调用的是 `pwsh` 而不是旧版 Windows PowerShell。Sources: [README.md](README.md), [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

```powershell
java -version
mvn -v
node -v
pnpm -v
python --version
uv --version
```

Sources: [README.md](README.md)

如果你要使用 Twitter/Reddit 的宿主 CLI 或浏览器遥控相关能力，还需要初始化仓库子模块，并安装 `twitter-cli`、`rdt-cli`；OpenCLI 与浏览器扩展的构建也在仓库说明中单列，因为它们属于可选 Browser Stack 能力，不是四个默认服务窗口之一。Sources: [README.md](README.md), [README.md](README.md)

```powershell
git submodule update --init --recursive
uv tool install twitter-cli
uv tool install rdt-cli
```

Sources: [README.md](README.md)

## 第二步：初始化 MySQL

一键脚本启动的四个服务不包含 MySQL。`application-dev.yml` 指定后端默认监听 `8100`，业务库和智能问数库都连接 `127.0.0.1:3306` 的 `ai-agent-station` 数据库；如果本机 MySQL 账号或数据库名不同，需要先调整开发配置或本机数据库，否则后端会在启动或首次访问数据库时失败。Sources: [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [scripts/start-all.ps1](scripts/start-all.ps1)

首次准备数据库时，按仓库说明创建库并导入 `schema.sql` 与 `data.sql`。如果使用现有库升级正式账号体系，还需要按顺序执行仓库给出的两条一次性迁移脚本。Sources: [README.md](README.md)

```bash
mysql -u root -p -e "CREATE DATABASE IF NOT EXISTS \`ai-agent-station\` CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci"
mysql -u root -p ai-agent-station < Cute-agent-app/src/main/resources/db/schema.sql
mysql -u root -p ai-agent-station < Cute-agent-app/src/main/resources/db/data.sql
```

Sources: [README.md](README.md)

## 第三步：准备 Python 工具运行时

`start-python.ps1` 只是包装器，它要求 `cute-tool\.venv\Scripts\python.exe` 已经存在；如果虚拟环境缺失，脚本会直接抛出错误并要求先在 `cute-tool` 执行 `uv sync`。因此首次启动前必须创建虚拟环境、从模板复制 `.env`，并至少填写 `OPENAI_API_KEY` 与 `OPENAI_BASE_URL`。Sources: [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [README.md](README.md), [cute-tool/.env_template](cute-tool/.env_template)

```powershell
cd cute-tool
uv sync
Copy-Item .env_template .env
# 编辑 .env，至少填写 OPENAI_API_KEY 与 OPENAI_BASE_URL
uv run python -m cute_tool.db.db_engine
```

Sources: [cute-tool/README.md](cute-tool/README.md), [README.md](README.md)

`uv run python -m cute_tool.db.db_engine` 只需要在首次启动或文件服务元数据库被删除后执行，用来初始化 SQLite 元数据。一键启动中的 `start-split.ps1` 会强制使用项目自己的 `.venv`，清理外部 `VIRTUAL_ENV` 污染，并把 API 与 Sandbox 拆成两个进程：API 默认监听 `1601`，Sandbox 监听 `1602` 且固定 `workers=1`。Sources: [cute-tool/README.md](cute-tool/README.md), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1)

## 第四步：准备评测后端与前端依赖

评测窗口由 `scripts/start-eval.ps1` 启动，它不会自动安装依赖；脚本先检查 `evals/agent/.venv/Scripts/python.exe`，缺失时明确要求执行 `uv sync --extra service --extra judge`。Sources: [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1)

```powershell
cd evals/agent
uv sync --extra service --extra judge
```

Sources: [scripts/start-eval.ps1](scripts/start-eval.ps1)

前端依赖可以提前安装，也可以让一键脚本代劳：`start-frontend.ps1` 在 `ui/node_modules` 不存在时执行 `pnpm install`，随后直接运行 `pnpm dev`；开发模式没有独立构建步骤，Vite 会按需编译并热更新。Sources: [scripts/start-frontend.ps1](scripts/start-frontend.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1), [ui/package.json](ui/package.json)

Java 依赖也不需要你手动先 `package`。后端脚本会先尝试离线 Maven 编译，失败后自动切到在线模式补全依赖；只有当 classpath 缓存缺失、POM 更新或缓存中的依赖文件不存在时，才会重新安装模块并解析依赖清单。Sources: [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1)

## 第五步：执行一键启动

前置准备完成后，回到仓库根目录，用 PowerShell 7 执行一键脚本。脚本本身会依次打开四个独立终端，窗口内实时滚动对应服务的日志；启动顺序是 Python、Java、评测、前端，最后启动前端是为了让它启动时后端已经在推进。Sources: [scripts/start-all.ps1](scripts/start-all.ps1)

```powershell
pwsh -NoProfile -File .\scripts\start-all.ps1
```

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-all.ps1](scripts/start-all.ps1)

启动成功后，你会看到脚本输出的四个访问地址；其中前端是 `http://localhost:3000`，后端是 `http://127.0.0.1:8100`，评测后端是 `http://127.0.0.1:8765`，Python 工具运行时使用 `1601` 和 `1602` 两个端口。Sources: [scripts/start-all.ps1](scripts/start-all.ps1)

| 服务标签 | 实际脚本 | 主要动作 | 端口 |
| :--- | :--- | :--- | :--- |
| `cute-python` | `scripts/start-python.ps1` | 清理 1601/1602 进程树，再调用 `cute-tool/start-split.ps1` | `1601` API，`1602` Sandbox |
| `cute-backend` | `scripts/start-backend.ps1` | 停止旧进程、增量编译、组装 classpath、启动 `org.wwz.ai.Application` | `8100` |
| `cute-eval` | `scripts/start-eval.ps1` | 清理 8765，设置评测配置与 Java 后端地址，启动 Uvicorn | `8765` |
| `cute-frontend` | `scripts/start-frontend.ps1` | 清理 3000，必要时 `pnpm install`，执行 `pnpm dev` | `3000` |

Sources: [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1)

## 一键前后对比

一键脚本的价值不是隐藏所有安装，而是把“重复性的进程管理、端口清理、编译与启动顺序”固定下来。下面的对比表展示手动逐项启动与一键入口之间的差别：配置准备仍然要人工完成，但每天启动服务时不必再记住四条命令和端口清理细节。Sources: [README.md](README.md), [README.md](README.md), [scripts/start-all.ps1](scripts/start-all.ps1)

| 项目 | 手动逐服务启动 | 一键入口行为 |
| :--- | :--- | :--- |
| Python 工具链 | `cd cute-tool`，执行 `uv sync`、初始化元数据、运行启动脚本 | `start-python.ps1` 先杀端口进程树，再调用 `start-split.ps1` |
| Java 后端 | `mvn -pl Cute-agent-app -am package` 后 `java -jar ...` | `start-backend.ps1` 增量 `compile`，用模块 `target/classes` 加依赖 jar 启动，不先打 fat jar |
| 评测后端 | 手动设置环境变量并执行 `uvicorn` | `start-eval.ps1` 自动设置 `CUTE_EVAL_JAVA_BASE_URL`、配置文件路径和 `PYTHONPATH` |
| 前端 | `cd ui`，执行 `pnpm install` 与 `pnpm dev` | `start-frontend.ps1` 在缺少 `node_modules` 时安装依赖，然后启动 Vite |
| 重复启动 | 需要自己处理端口占用 | 各子脚本先清理自己的端口，再拉起新进程 |

Sources: [README.md](README.md), [README.md](README.md), [README.md](README.md), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-frontend.ps1](scripts/start-frontend.ps1)

## 关键参数与默认端口

大多数参数不需要一开始就改。下表只列出本地启动时最常遇到、且能从脚本或配置中直接确认的项；其中 `CUTE_TOOL_WORKERS` 影响 Python API 的 worker 数，`SERVICE_BASE_URL` 影响前端 `/web` 代理目标，评测脚本会把 Java 后端地址固定为本地 `8100`。Sources: [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [ui/vite.config.ts](ui/vite.config.ts), [scripts/start-eval.ps1](scripts/start-eval.ps1)

| 参数 | 默认值 / 行为 | 说明 |
| :--- | :--- | :--- |
| `CUTE_TOOL_WORKERS` | `4` | `start-split.ps1` 中 API worker 数；Sandbox 固定为 `1` |
| `CUTE_SANDBOX_URL` | `http://127.0.0.1:1602` | 由 `start-split.ps1` 自动设置给 API 进程 |
| `FILE_SERVER_URL` | `http://127.0.0.1:1601/v1/file_tool` | 未配置时由启动脚本自动补齐，避免生成不可访问的本地路径 |
| `SERVICE_BASE_URL` | 由 `ui/.env` 提供 | Vite 将 `/web` 代理到该后端地址；仓库说明要求本地用它连接 Java Backend |
| `CUTE_EVAL_JAVA_BASE_URL` | `http://127.0.0.1:8100` | `start-eval.ps1` 在启动时强制设置，评测服务通过它回调 Java 后端 |
| `CODE_EXECUTION_WORKSPACE_ROOTS` | 未设置时不追加 | 单独运行 `start-python.ps1` 时可通过 `-WorkspaceRoots` 传入代码执行白名单 |

Sources: [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [cute-tool/start-split.ps1](cute-tool/start-split.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [ui/vite.config.ts](ui/vite.config.ts), [ui/README.md](ui/README.md), [scripts/start-eval.ps1](scripts/start-eval.ps1)

## 验证启动结果

最直接的验证方式是打开 `http://localhost:3000`，确认 React 工作台加载成功；后端可以用仓库给出的健康检查地址 `http://127.0.0.1:8100/web/health` 验证。Python 工具链和评测服务则应分别在 `cute-python`、`cute-eval` 窗口中看到 Uvicorn 的正常启动日志，四个窗口不应出现红色堆栈或端口绑定失败。Sources: [README.md](README.md), [README.md](README.md), [scripts/start-all.ps1](scripts/start-all.ps1)

```powershell
curl http://127.0.0.1:8100/web/health
```

Sources: [README.md](README.md)

停止开发环境时，按脚本设计关闭对应服务窗口即可；Python 与评测脚本在退出路径中还会继续清理端口进程，避免 worker 残留。下一次开发直接重复执行一键脚本即可，因为四个子脚本都会先停止旧端口，再启动新进程。Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1)

## 常见问题排查

| 现象 | 优先检查 | 依据 |
| :--- | :--- | :--- |
| 找不到 `pwsh` 或提示版本不满足 | 安装 PowerShell 7；脚本要求版本至少 7.0 | `scripts/start-all.ps1`、各子脚本的 `#Requires` |
| `Missing local virtual environment: cute-tool\.venv\Scripts\python.exe` | 在 `cute-tool` 执行 `uv sync` | Python 启动脚本直接校验该虚拟环境 |
| `未找到评测 Python 虚拟环境` | 在 `evals/agent` 执行 `uv sync --extra service --extra judge` | 评测脚本直接校验虚拟环境路径 |
| `Port ... is already in use` 或端口未释放 | 关闭残留终端，或检查 1601/1602 是否被其他 Python 进程占用 | Python 脚本会杀进程树并等待端口释放，超时后抛错 |
| 后端显示 Maven 编译失败 | 先修复编译错误；离线缓存不完整时脚本会自动改在线补全 | 后端脚本先离线再在线执行 Maven |
| 前端打开但请求失败 | 检查 `ui/.env` 的 `SERVICE_BASE_URL`，并确认后端窗口已监听 `8100` | Vite 的 `/web` 代理读取该变量 |
| 后端数据库连接失败 | 确认 MySQL 已启动，且 `ai-agent-station` 库与表结构已初始化 | 开发配置固定连接本机 `3306` |
| 浏览器工具找不到 CLI | 检查 OpenCLI 子模块是否构建，以及 `CUTE_OPENCLI_MAIN`、`CUTE_OPENCLI_BSK` 是否指向当前机器路径 | 开发配置中的入口路径默认写死到本仓库路径 |

Sources: [scripts/start-all.ps1](scripts/start-all.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-python.ps1](scripts/start-python.ps1), [scripts/start-eval.ps1](scripts/start-eval.ps1), [scripts/start-backend.ps1](scripts/start-backend.ps1), [ui/vite.config.ts](ui/vite.config.ts), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [Cute-agent-app/src/main/resources/application-dev.yml](Cute-agent-app/src/main/resources/application-dev.yml), [README.md](README.md)

## 下一步阅读

如果你是第一次接触这个项目，建议先回到 [快速开始](./2-kuai-su-kai-shi.md) 完整理解项目定位，再用本页把本机环境跑通；跑通后，阅读 [异构多服务架构总览](./6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md) 能更容易理解为什么本地要同时开四个进程。仓库对四类核心责任的划分是 React 工作台负责交互与呈现、Java Agent Runtime 负责任务编排、Python Tool Runtime 负责重型工具、MySQL 与文件存储负责执行事实和产物引用。Sources: [README.md](README.md)

如果你准备从“本机进程启动”切换到“容器化部署”，继续阅读 [Docker Compose 容器化部署](./5-docker-compose-rong-qi-hua-bu-shu.md)；如果你要调整模型、端口、密钥或认证配置，再阅读 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。本页中的一键脚本只编排本地进程，不替代容器部署或安全配置。Sources: [docker-compose.yml](docker-compose.yml), [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml), [Cute-agent-app/src/main/resources/application.yml](Cute-agent-app/src/main/resources/application.yml)