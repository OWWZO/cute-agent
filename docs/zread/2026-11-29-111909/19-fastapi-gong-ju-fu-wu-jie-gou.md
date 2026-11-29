---
title: FastAPI 工具服务结构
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
当前位置：**FastAPI 工具服务结构** `[You are currently here]`。本文聚焦 `cute-tool` 这个 Python FastAPI 服务的装配方式、路由组织、进程角色、请求协议与产物闭环；它解释“服务如何组织请求并调用工具”，不展开 DeepSearch、RAG、NL2SQL 或沙箱内部算法细节。Sources: [README.md](cute-tool/README.md)；[server.py](cute-tool/server.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

## 总体装配：从进程入口到工具执行

`cute-tool` 的结构可以拆成四个边界：**进程入口**负责 Uvicorn 启动参数与 worker 策略，**应用工厂**负责创建 FastAPI 应用并注册中间件，**路由聚合层**按服务角色组装 `/v1` 路由，**工具与支撑层**承载具体执行逻辑、协议模型、数据库和通用工具函数。这个分层让 Java 主链路、前端文件访问、Agent 工具调用都通过同一组 HTTP/SSE 边界进入 Python 运行时。Sources: [server.py](cute-tool/server.py)；[api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[README.md](cute-tool/README.md)

下面的装配图展示了请求从 Uvicorn 进入 `create_app()` 后，如何经过中间件、角色路由，再落入具体工具路由与支撑模块；虚线表示 API 角色对 sandbox 角色的 HTTP 反代关系。Sources: [server.py](cute-tool/server.py)；[api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[service_role.py](cute-tool/cute_tool/service_role.py)

```mermaid
flowchart TB
    CLI["server.py CLI<br/>host / port / workers / role"] --> UV["Uvicorn"]
    UV --> APP["create_app()"]
    APP --> LOG["on_startup: log_setting()"]
    APP --> MW["Middleware<br/>UnknownException / CORS / HTTPProcessTime"]
    APP --> ROUTER["build_api_router()"]

    ROUTER --> ROLE{"CUTE_TOOL_ROLE"}
    ROLE -->|all| ALL["/v1/tool + /v1/file_tool<br/>/v1/sop + /v1/documents<br/>/v1/mrag/sessions + local sandbox"]
    ROLE -->|api| API["工具路由 + sandbox_proxy"]
    ROLE -->|sandbox| SB["仅 local sandbox 路由"]

    ALL --> TOOLS["cute_tool/tool/*<br/>docgen / docread / mrag / analysis ..."]
    API --> TOOLS
    API -. HTTP proxy .-> SB
    SB -> EXE["bash / code_execution / desktop_session"]

    TOOLS --> DB["db + file_table_op"]
    TOOLS --> UTIL["util: sse / llm / path_safety / env ..."]
    TOOLS --> MODEL["model: Pydantic 协议与运行态上下文"]
```

读图时可以把 `build_api_router()` 视为“能力清单的组装点”：它并不实现工具，而是根据 `CUTE_TOOL_ROLE` 决定哪些 `APIRouter` 被挂到 `/v1` 下；真正业务调用发生在 `cute_tool/tool`、`cute_tool/db` 和 `cute_tool/util` 中。Sources: [api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[api/tool.py](cute-tool/cute_tool/api/tool.py)

| 层级 | 主要代码位置 | 职责 | 对外边界 |
|---|---|---|---|
| 进程入口 | `cute-tool/server.py` | CLI 参数、日志、worker 数、Uvicorn 启动方式 | 操作系统进程 |
| 应用装配 | `create_app()`、`register_middleware()`、`register_router()` | 创建 FastAPI 实例、注册横切能力 | ASGI app |
| 路由聚合 | `cute_tool/api/__init__.py` | 按角色拼装 `/v1` 路由树 | HTTP 路径 |
| 路由实现 | `api/tool.py`、`api/file_manage.py`、`api/sop.py` | 请求校验、调用工具、归一响应 | JSON / SSE / 文件响应 |
| 工具与支撑 | `tool/`、`model/`、`db/`、`util/`、`prompt/` | 执行逻辑、协议模型、持久化、通用能力 | Python 内部服务 |

Sources: [server.py](cute-tool/server.py)；[README.md](cute-tool/README.md)；[api/__init__.py](cute-tool/cute_tool/api/__init__.py)

## 启动入口：server.py 是进程边界

`server.py` 使用 `OptionParser` 暴露四个启动参数：`--host` 默认 `0.0.0.0`，`--port` 默认 `1601`，`--workers` 默认 `3`，`--role` 可覆盖环境变量 `CUTE_TOOL_ROLE`。角色一旦确定，就会参与 worker 数解析和路由装配，因此角色不是单纯的日志标签，而是进程拓扑的一部分。Sources: [server.py](cute-tool/server.py)；[service_role.py](cute-tool/cute_tool/service_role.py)

| 参数 / 环境变量 | 默认值 | 作用 |
|---|---:|---|
| `--host` | `0.0.0.0` | Uvicorn 监听地址 |
| `--port` | `1601` | HTTP 服务端口 |
| `--workers` | `3` | 请求 worker 数 |
| `--role` / `CUTE_TOOL_ROLE` | `all` | 决定路由集合与是否强制单 worker |
| `ENV=local` | `local` | 开启 reload，并强制单 worker |
| `LOG_LEVEL` | `INFO` | Loguru 日志级别 |
| `LOG_PATH` | `logs/server.log` | 文件日志落盘位置 |

Sources: [server.py](cute-tool/server.py)；[server.py](cute-tool/server.py)；[service_role.py](cute-tool/cute_tool/service_role.py)

worker 策略体现了一个关键约束：**reload 模式和 sandbox 角色必须单进程**。普通生产模式下可以保留多 worker；当 `ENV=local` 或 `CUTE_TOOL_ROLE=sandbox` 时，`resolve_worker_count()` 会把 worker 数收敛到 1，避免有状态沙箱在多个进程间被错误共享。Sources: [server.py](cute-tool/server.py)；[test_server_startup.py](cute-tool/tests/test_server_startup.py)；[test_service_role_routing.py](cute-tool/tests/test_service_role_routing.py)

单进程启动可以直接把 `create_app()` 实例交给 Uvicorn，多 worker 或 reload 则使用 `server:create_app` factory，让目标进程内再创建应用。这里的 factory 不是形式化封装，而是为了避免父进程提前构造应用、中间件和路由后把启动期副作用带入子进程生命周期。Sources: [server.py](cute-tool/server.py)

`start.ps1` 代表本地单进程启动路径：它清理外部 `VIRTUAL_ENV`、强制使用项目 `.venv`、设置 `ENV=prod`，并把 `FILE_SERVER_URL` 指向 `http://127.0.0.1:1601/v1/file_tool`。拆分启动脚本 `start-split.ps1` 则同时拉起 `1602` 的 sandbox 单进程和 `1601` 的 API 多 worker，并设置 `CUTE_SANDBOX_URL` 作为反代目标。Sources: [start.ps1](cute-tool/start.ps1)；[start.ps1](cute-tool/start.ps1)；[start-split.ps1](cute-tool/start-split.ps1)；[start-split.ps1](cute-tool/start-split.ps1)

## 路由树：/v1 下的接口分组

`build_api_router()` 创建统一前缀 `/v1` 的根路由，再按角色挂载子路由。`all` 是兼容旧启动方式的默认形态，包含工具、文件、SOP、MRAG 文档、MRAG 会话历史和本地 sandbox；`api` 保留多数工具但把 sandbox 能力改为反代；`sandbox` 只暴露 bash、代码执行和桌面会话相关路由。Sources: [api/__init__.py](cute-tool/cute_tool/api/__init__.py)

| 路由前缀 | 主要文件 | 覆盖能力 | 典型响应形态 |
|---|---|---|---|
| `/v1/tool/*` | `api/tool.py` | 代码解释器、DeepSearch、Web Fetch、Embedding、Table RAG、分析、NL2SQL、文档生成/读取 | JSON 或 SSE |
| `/v1/file_tool/*` | `api/file_manage.py` | 上传、登记、查询、列表、预览、下载 | JSON、`FileResponse`、内联 HTML |
| `/v1/sop/*` | `api/sop.py` | SOP 列表、详情、新增/更新、删除、状态、召回测试 | JSON |
| `/v1/documents/*` | `tool/mrag/api/routes/document.py` | MRAG 知识库文档能力 | JSON |
| `/v1/mrag/sessions/*` | `tool/mrag/api/routes/history.py` | MRAG 会话历史 | JSON |
| `/v1/tool/bash`、`/v1/tool/code_execution`、`/v1/tool/desktop_session/*` | `api/sandbox_routes.py` 或 `api/sandbox_proxy.py` | 本地执行或反代到 sandbox 进程 | JSON |

Sources: [api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[api/tool.py](cute-tool/cute_tool/api/tool.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[sop.py](cute-tool/cute_tool/api/sop.py)

`api/tool.py` 的路由集合由契约测试固化，当前测试期望 23 个工具路径，并额外检查 docgen 注册表中的 6 个工具名。这说明路由层不仅是“能访问即可”，还需要保持 Java 侧调用契约稳定：路径、参数清洗、响应字段和错误码都被纳入回归保护。Sources: [test_api_tool_router_contract.py](cute-tool/tests/test_api_tool_router_contract.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

## 角色拆分：all / api / sandbox

角色机制解决的是“工具路由很多，但有状态执行能力不适合放进多 worker 进程”的问题。`all` 适合本地兼容启动，`api` 适合多 worker 承接常规工具请求，`sandbox` 单独承载 bash、代码执行和桌面会话这一类需要单进程稳定性的能力。Sources: [service_role.py](cute-tool/cute_tool/service_role.py)；[api/__init__.py](cute-tool/cute_tool/api/__init__.py)

| 角色 | worker 约束 | 路由特征 | 适用场景 |
|---|---|---|---|
| `all` | 普通规则；reload 时单 worker | 全量工具 + 本地 sandbox | 默认启动、兼容旧部署 |
| `api` | 可多 worker | 全量普通工具 + sandbox 代理 | 拆分部署中的入口进程 |
| `sandbox` | 强制单 worker | 仅 bash、code_execution、desktop_session | 拆分部署中的有状态执行进程 |

Sources: [server.py](cute-tool/server.py)；[api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[test_service_role_routing.py](cute-tool/tests/test_service_role_routing.py)

拆分部署下，API 角色并不直接执行 bash 或代码，而是把白名单路径转发到 `CUTE_SANDBOX_URL`。代理层先解析 `/v1/tool/` 之后的路径名，检查是否属于 `_PROXY_PATHS`，再透传 JSON body、`content-type`、`x-request-id` 和 `x-session-id`；未知路径返回 404，连接失败返回 502。Sources: [sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)；[sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)

下面的时序图展示一次 `code_execution` 请求在拆分模式下的跨进程路径：API 进程只做路由与转发，sandbox 进程才调用实际执行函数并把结构化结果返回。Sources: [sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)；[sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)

```mermaid
sequenceDiagram
    participant C as Caller
    participant A as API role :1601
    participant P as sandbox_proxy
    participant S as Sandbox role :1602
    participant T as execute_code

    C->>A: POST /v1/tool/code_execution
    A->>P: route match
    P->>P: proxy_path_name + whitelist check
    P->>S: POST ${CUTE_SANDBOX_URL}/v1/tool/code_execution
    S->>T: execute_code(body)
    T-->>S: result / CodeExecutionRequestError
    S-->>P: JSON status + body
    P-->>A: Response(status, content, media_type)
    A-->>C: JSON response
```

代理超时也体现了路径语义差异：bash 与 code execution 使用长读超时以覆盖冷启动和长命令，desktop session 使用较短超时；sandbox 路由本身则为代码执行错误、参数错误和未知异常分别返回 400、500 或带 `errorCode` 的结构化响应。Sources: [sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)；[sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)；[sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)

## 请求协议：Pydantic 是 Java 与 Python 的契约层

`model/protocal.py` 明确声明自己是 Java ↔ Python 工具服务请求/响应协议，字段大量使用 alias 兼容 Java 侧 `camelCase`，而 Python 内部代码统一使用 `snake_case`。例如 `CIRequest.request_id` 对应外部 `requestId`，`file_names` 对应 `fileNames`，`StreamMode` 用 `general`、`token`、`time` 三种模式描述 SSE 节流策略。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py)；[protocal.py](cute-tool/cute_tool/model/protocal.py)

| 协议关注点 | 模型 / 函数 | 结构约束 |
|---|---|---|
| 请求 ID | `request_id: str = Field(alias="requestId")` | 外部 camelCase，内部 snake_case |
| 文件定位 | `FileRequest`、`get_file_id()` | `requestId + fileName` 派生 MD5 file_id |
| 流式策略 | `StreamMode` | `general` / `token` / `time` 三种模式 |
| URL 校验 | `WebFetchRequest.validate_url()` | 仅允许 `http://` 或 `https://` |
| 执行权限 | `CodeExecutionRequest.permission_profile` | `analysis` 或 `workspace` |

Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py)；[protocal.py](cute-tool/cute_tool/model/protocal.py)；[protocal.py](cute-tool/cute_tool/model/protocal.py)；[protocal.py](cute-tool/cute_tool/model/protocal.py)

请求关联 ID 由 `RequestIdCtx` 承载，它基于 `contextvars.ContextVar`，适合异步链路中的日志关联。HTTP 中间件会为每个请求生成 UUID 写入该上下文，部分工具路由又会把 body 中携带的 `request_id` 写回上下文，使上游调用方传入的 ID 与后端日志保持一致。Sources: [context.py](cute-tool/cute_tool/model/context.py)；[middleware_util.py](cute-tool/cute_tool/util/middleware_util.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

SSE 响应并非各处手写信封。`util/sse.py` 把 `requestId`、`data`、`isFinal` 以及额外字段统一序列化，并提供带 15 秒 heartbeat 的 `sse_response()`；路由层通过 `ServerSentEvent` 或该 helper 把异步生成器包装为 `EventSourceResponse`。Sources: [sse.py](cute-tool/cute_tool/util/sse.py)；[sse.py](cute-tool/cute_tool/util/sse.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

## 路由到工具：三种典型实现形态

`api/tool.py` 中的端点并不都采用同一种调用方式，而是根据工具形态分成三类：直接返回 JSON 的同步业务调用、通过异步生成器返回 SSE 的流式调用、以及通过注册表查找 runner 的批量工具族入口。三者共享同一套 Pydantic 入参和错误边界，但响应构造方式不同。Sources: [tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

下面的模块交互图展示注册表模式如何把“路由端点”和“工具实现”解耦：端点只负责声明路径与选择工具族，dispatcher 负责参数清洗、runner 查找和响应归一，具体执行落在 `docgen.service` 或 `docread.service`。Sources: [tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)

```mermaid
classDiagram
    class APIRouter {
        +post(path)
    }
    class DocgenRequest {
        +request_id
        +model_dump()
    }
    class RouteEndpoint {
        +post_document_generate()
        +post_csv_processor()
    }
    class Dispatcher {
        +_post_docgen()
        +_post_file_tool()
        +_tool_params()
    }
    class Registry {
        +_DOCGEN_TOOLS
        +RUNNERS
    }
    class Service {
        +runner(request_id, params)
    }
    class PayloadNormalizer {
        +_docgen_meta_payload()
        +_camel_file_payload()
        +_file_payload()
    }

    APIRouter --> RouteEndpoint : registers
    DocgenRequest --> RouteEndpoint : validates body
    RouteEndpoint --> Dispatcher : delegates
    Dispatcher --> Registry : resolves runner
    Dispatcher --> Service : await runner
    Dispatcher --> PayloadNormalizer : normalize response
```

| 实现形态 | 代表端点 | 路由层职责 | 优点 |
|---|---|---|---|
| 直连 JSON | `/web_fetch`、`/embedding/text` | 设置上下文、调用 service、构造错误响应 | 简单直接，错误语义清晰 |
| SSE 流式 | `/code_interpreter`、`/deepsearch` | 把异步迭代结果映射成 SSE 事件 | 适合长任务和过程反馈 |
| 注册表 dispatch | docgen 6 端点、docread 6 端点 | 查 runner、清洗参数、归一 `fileInfo` | 避免复制端点，新增工具只登记 |
| 本地沙箱 | `/bash`、`/code_execution` | 捕获领域异常并返回结构化错误 | 与有状态执行进程隔离 |
| 代理 | API 角色下的 sandbox 路径 | 校验白名单、透传 body/header、回传响应 | 对调用方保持路径不变 |

Sources: [tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)；[sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)

注册表模式尤其体现了结构收敛：`_DOCGEN_TOOLS` 把工具名映射到 runner 名称和 payload 类型，`_post_docgen()` 统一完成 `_tool_params()` 清洗、runner 调用和异常转 400；docread 族则通过 `RUNNERS` 查找执行器，未知工具返回 404，业务失败返回 400。契约测试明确说明，过去这些端点存在逐字复制问题，现在测试把路径集合、响应形状和状态码固化下来。Sources: [tool.py](cute-tool/cute_tool/api/tool.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[test_api_tool_router_contract.py](cute-tool/tests/test_api_tool_router_contract.py)

## 文件服务：工具产物的 HTTP 闭环

文件路由是产物交付的中心节点：`/v1/file_tool/upload_file` 和 `upload_file_data` 负责文本内容或 multipart 二进制落盘并登记元数据，`register_file` 只登记已有本地路径，`get_file` 与 `get_file_list` 返回预览/下载 URL，`download` 和 `preview` 则从元数据恢复真实文件并提供 HTTP 读取。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)

预览端点不只是简单返回静态文件：它根据扩展名设置 `text/html`、`text/markdown`、glTF 或通用 MIME；未知类型回退为附件；通过 mtime 与 size 生成 ETag；带 `Range` 的请求不会被 304 截断；HTML 预览会注入 Three.js 运行时并附加 CSP sandbox，以兼顾生成页面能力和同源隔离。Sources: [file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)；[file_manage.py](cute-tool/cute_tool/api/file_manage.py)

启动时 `FILE_SAVE_PATH` 决定落盘目录，`FILE_SERVER_URL` 必须是前端可访问的 HTTP 地址。README 和启动脚本都强调不要把 `FILE_SERVER_URL` 配成本地目录，否则返回给前端的 `domainUrl` 与 `downloadUrl` 会变成不可访问路径，文件组件将无法预览。Sources: [README.md](cute-tool/README.md)；[start.ps1](cute-tool/start.ps1)

## 中间件、日志与错误边界

FastAPI 应用注册了三层横切能力：`UnknownException` 捕获未处理异常并返回统一 JSON 500，避免堆栈泄露；`CORSMiddleware` 放开来源、方法和头；`HTTPProcessTimeMiddleware` 生成 request ID、记录进入/完成日志，并写入 `X-Process-Time` 响应头。Sources: [server.py](cute-tool/server.py)；[middleware_util.py](cute-tool/cute_tool/util/middleware_util.py)；[middleware_util.py](cute-tool/cute_tool/util/middleware_util.py)

`RequestHandlerRoute` 作为自定义路由类，只在 POST 请求中记录 `content-type` 和 `content-length`，不把正文写入日志。这个设计在工具服务中很重要，因为请求体可能包含代码、文件内容或业务数据；元数据足以定位问题，正文则会放大敏感信息风险。Sources: [middleware_util.py](cute-tool/cute_tool/util/middleware_util.py)

| 错误来源 | 典型状态码 | 响应策略 |
|---|---:|---|
| 未捕获异常 | 500 | 统一 JSON：`code`、`message`、`requestId` |
| 参数校验失败 | FastAPI 默认 422 或路由手写 400 | Pydantic 约束 / 路由显式错误 |
| runner 业务失败 | 400 | 保留 `success`、`message`、`data`、`fileInfo` |
| 未知 runner | 404 | 避免 KeyError 升级为 500 |
| sandbox 超时 | 504 | `errorCode=SANDBOX_EXEC_TIMEOUT` |
| sandbox 代理连接失败 | 502 | `sandbox proxy failed` |

Sources: [middleware_util.py](cute-tool/cute_tool/util/middleware_util.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)；[sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)

## 扩展工具时的代码落点

新增一个普通工具时，第一步通常在 `model/protocal.py` 定义或复用请求模型，用 alias 保持 Java 侧字段兼容；第二步在 `tool/` 下增加执行实现；第三步在 `api/tool.py` 暴露端点，若属于 docgen/docread 这类成族工具，则优先登记到对应 runner 表而不是复制端点；第四步更新 `test_api_tool_router_contract.py` 中的路径集合与响应契约。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py)；[tool.py](cute-tool/cute_tool/api/tool.py)；[test_api_tool_router_contract.py](cute-tool/tests/test_api_tool_router_contract.py)

如果新增的是有状态执行能力，需要判断它应属于 `api` 还是 `sandbox` 角色：普通计算和无状态工具可放在 API 路由，依赖单进程环境、会话工作区或本地执行状态的能力应放入 `sandbox_routes.py`，并在 `sandbox_proxy.py` 的白名单中添加对应代理路径。Sources: [api/__init__.py](cute-tool/cute_tool/api/__init__.py)；[sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)；[sandbox_proxy.py](cute-tool/cute_tool/api/sandbox_proxy.py)

## 下一步阅读

如果你要沿着请求继续深入 SSE 事件和 Java/前端消费方式，请阅读 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)；如果要追踪某个具体工具族，可按主题进入 [DeepSearch 深度检索](./20-deepsearch-shen-du-jian-suo.md)、[多模态 RAG 与知识库](./21-duo-mo-tai-rag-yu-zhi-shi-ku.md)、[NL2SQL 与 Table RAG](./22-nl2sql-yu-table-rag.md)、[代码沙箱与 E2B 集成](./23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md) 或 [文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)。Sources: [api/tool.py](cute-tool/cute_tool/api/tool.py)；[sse.py](cute-tool/cute_tool/util/sse.py)