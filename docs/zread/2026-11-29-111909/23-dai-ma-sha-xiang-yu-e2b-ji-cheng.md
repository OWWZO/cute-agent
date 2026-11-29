---
title: 代码沙箱与 E2B 集成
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
当前页面位置：**[代码沙箱与 E2B 集成](./23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md)** `[You are currently here]`。本文聚焦 `cute-tool` 中 Python 代码执行与 E2B 云沙箱的集成边界：请求入口、后端选择、用户级沙箱复用、会话级 code context、工作区双向同步、skill 增量推送、权限与故障恢复；不展开 LLM 协议路由、前端渲染或文档产物消费链路。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

## 架构假设与验证结论

先从第一性原理提出四个假设：**后端可替换**、**沙箱可复用**、**会话有状态**、**工作区可双向收敛**。代码验证结果与假设一致：`PythonSandboxExecutor` 是本地子进程与 E2B 云沙箱的统一门面；`UserSandboxManager` 以 `ownerKey` 复用沙箱并尽量 pause 而不是 kill；E2B 侧以 `(ownerKey, sessionId)` 维护独立 code context；`SessionWorkspaceMirror` 通过指纹、manifest 与冲突检测在 `skilloutput/{sessionId}` 和远端 `sessions/{sessionId}/` 之间同步文件。Sources: [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

下图给出模块级拓扑：请求先进入 FastAPI 路由，再由直接执行入口或 bash 入口选择本地/E2B 后端；E2B 后端不直接裸调 SDK，而是经由用户沙箱管理器、工作区镜像、skill 同步和 code context 管理层组合完成执行。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py); [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

```mermaid
flowchart LR
    A[FastAPI sandbox_routes] --> B[/code_execution<br/>direct_code_execution/]
    A --> C[/bash<br/>bash_sandbox/]
    A --> D[/desktop_session<br/>desktop_session/]

    B --> E[PythonSandboxExecutor]
    C --> F{CODE_SANDBOX_BACKEND}
    D --> G[UserSandboxManager]

    E -->|local| H[_LocalPythonSandboxExecutor<br/>python_sandbox_runner.py]
    E -->|e2b| I[E2BPythonSandboxExecutor]

    I --> G
    I --> J[SessionWorkspaceMirror]
    I --> K[e2b_skill_sync]
    I --> L[E2B code context]
    I --> M[E2B Sandbox SDK]

    G --> M
    J --> M
    K --> M
```

图中的关键设计不是“把代码丢到远端执行”这么简单，而是把**沙箱生命周期**、**会话状态**、**文件状态**和**skill 状态**拆成独立关注点：`UserSandboxManager` 管 owner 级沙箱，`SessionWorkspaceMirror` 管目录镜像，`e2b_skill_sync` 管技能库增量下发，`E2BPythonSandboxExecutor` 只负责编排执行与结果归一化。Sources: [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

## 执行入口与 API 契约

有状态沙箱路由集中在 `api/sandbox_routes.py`，明确注释应运行在 `CUTE_TOOL_ROLE=sandbox` 单进程上；四个入口分别是 `/code_execution`、`/bash`、`/desktop_session/open` 与 `/desktop_session/close`，错误被统一包装为带 `errorCode` 和 `requestId` 的 JSON 响应。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py)

`/code_execution` 的请求契约面向“调用侧 Agent 直接执行 Python 源码”：`requestId` 与 `source` 必填，`timeoutSeconds` 限定 1–600 秒，`permissionProfile` 支持 `analysis`/`workspace`，并允许显式传入 `workspaceRoot`、`ownerKey`、`sessionId` 以及 skill 相关字段。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py)

`/bash` 的契约复用同一后端选择开关，但请求体携带 `command`、`workspaceRoot`、`ownerKey`、`sessionId`、skill 库根目录与输出上限；响应中除 stdout/stderr/exitCode 外，还返回 `workspaceSync`、`deletedFiles`、`producedFiles` 和 skill 同步结果，说明 bash 与 Python 执行共享同一套工作区镜像语义。Sources: [protocal.py](cute-tool/cute_tool/model/protocal.py); [bash_sandbox.py](cute-tool/cute_tool/tool/bash_sandbox.py)

| 入口 | 主要用途 | 关键字段 | 后端依赖 |
|---|---|---|---|
| `/code_execution` | 执行受控 Python 源码并上传产物 | `source`, `workspaceRoot`, `ownerKey`, `sessionId`, `skillLibraryRoot` | `PythonSandboxExecutor` |
| `/bash` | 在会话工作区执行 shell 命令 | `command`, `workspaceRoot`, `ownerKey`, `timeoutSeconds` | `bash_sandbox` + 同一后端开关 |
| `/desktop_session/open` | 打开 owner 级 E2B 桌面会话 | `ownerKey`, `ttlSeconds` | `UserSandboxManager` + noVNC |
| `/desktop_session/close` | 结束用户操作保持窗口 | `ownerKey`, `sessionId` | `UserSandboxManager` |

Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [protocal.py](cute-tool/cute_tool/model/protocal.py); [protocal.py](cute-tool/cute_tool/model/protocal.py)

## 后端选择：local 与 E2B

`PythonSandboxExecutor` 是门面层：构造函数根据 `CODE_SANDBOX_BACKEND` 或显式 `backend` 参数选择实现；E2B 分支采用延迟导入，避免本地部署承担 E2B SDK 的导入成本或失败风险；`execute`、`produced_files`、`workspace_sync` 和 `close` 对上层暴露同一形状。Sources: [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py)

本地后端维护一个持久的隔离 Python 子进程，通过 JSONL 管道 serially 发送 `init`、`execute`、`close` 请求；请求使用 `ensure_ascii=True` 规避 Windows 子进程编码问题，超时会杀掉 runner 并在下一次请求时重新初始化，防止持久会话状态被污染。Sources: [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py)

本地子进程以 `python -I` 启动，工作目录设为策略中的 `workspace_root`，环境变量白名单只保留路径、locale、临时目录及 Windows 必需变量，并强制 `PYTHONIOENCODING=utf-8`、`PYTHONDONTWRITEBYTECODE=1`。Sources: [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py)

| 维度 | local 后端 | E2B 后端 |
|---|---|---|
| 执行位置 | 当前部署机上的隔离子进程 | 远端 E2B Sandbox |
| 状态承载 | 单个 runner 进程内的变量与导入 | owner 级沙箱 + session 级 code context |
| 工作区同步 | 本地 before/after 快照计算删除 | 本地 workspace 与远端 sessions 镜像双向同步 |
| 生命周期 | 每次 `close()` 释放 runner | 租约释放，沙箱可被 pause 后复用 |
| 典型用途 | 本地开发、无 E2B 凭据环境 | 生产隔离、浏览器/桌面型任务、长会话复用 |

Sources: [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

## E2B 配置面

后端配置集中在 `sandbox_backend_config.py`，默认值刻意保守：`CODE_SANDBOX_BACKEND` 默认 `local`，E2B 工作目录默认 `/home/user/workspace`，沙箱超时至少 300 秒且必须长于单次执行超时，创建参数使用 `lifecycle={"on_timeout": "pause"}`，表明到期优先暂停而不是直接销毁。Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

E2B 代理是 SDK 级别参数而非进程级代理：`E2B_PROXY` 优先，未设置时兼容复用 `PROXY`；显式设置为空、`0`、`none`、`off`、`direct` 或 `false` 表示直连，不会回退到网页抓取代理。Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

| 环境变量 | 默认值 | 作用 |
|---|---|---|
| `CODE_SANDBOX_BACKEND` | `local` | 选择 `local` 或 `e2b` |
| `E2B_API_KEY` | 无 | E2B 模式下必需 |
| `E2B_TEMPLATE` | 无 | 指定 E2B 模板 |
| `E2B_WORKDIR` | `/home/user/workspace` | 远端根工作目录 |
| `E2B_TIMEOUT_SEC` | `max(300, exec+120)` | 沙箱生命周期 |
| `E2B_PROXY` / `PROXY` | 无 | SDK 代理地址 |
| `E2B_SESSION_CONTEXT_ENABLED` | `true` | 是否启用 session 级 code context |
| `E2B_MAX_SESSION_CONTEXTS` | `8` | 每 owner 最多保留的 context 数 |
| `E2B_FULL_PAUSE_DEBOUNCE_SEC` | `3` | 空闲后进入 full pause 的去抖窗口 |
| `E2B_FS_ONLY_IDLE_SEC` | `1200` | full pause 后压缩为 fs-only 的空闲阈值 |
| `E2B_USER_OPERATING_HOLD_SEC` | `600` | 桌面操作保持窗口 |
| `E2B_SANDBOX_DB_PATH` | `SQLITE_DB_PATH` 或 `autobots.db` | 沙箱状态 SQLite 路径 |
| `E2B_WORKSPACE_DELETE_SYNC_ENABLED` | `true` | 是否传播删除 |
| `E2B_SYNC_MAX_FILE_BYTES` | `400 MiB` | 同步文件大小上限 |
| `E2B_SYNC_HASH_ON_MISMATCH` | `false` | 是否在指纹不一致时启用全量哈希 |

Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

## E2B 执行时序

一次 E2B 代码执行可以拆成“获取租约 → 准备 Jupyter → 建立/恢复 context → 工作区 reconcile → 推送 skill → 执行 → 应用远端变化 → 归一化产物 → 释放租约”。其中 `session_execution` 同时承担会话计数与同会话 context 排队，最后一个调用结束时通过 `on_last` 触发删除同步收尾。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

```mermaid
sequenceDiagram
    participant API as /code_execution
    participant Direct as direct_code_execution
    participant Facade as PythonSandboxExecutor
    participant E2B as E2BPythonSandboxExecutor
    participant Mgr as UserSandboxManager
    participant Mirror as SessionWorkspaceMirror
    participant SDK as E2B Sandbox

    API->>Direct: CodeExecutionRequest
    Direct->>Direct: ast.parse + policy + skill resolve
    Direct->>Facade: execute(source, skills)
    Facade->>E2B: delegate
    E2B->>Mgr: session_execution(owner, session)
    E2B->>Mgr: acquire(owner)
    Mgr-->>E2B: SandboxLease
    E2B->>SDK: ensure Jupyter ready
    E2B->>SDK: create/load code context
    E2B->>Mirror: reconcile(deletion_sync)
    E2B->>SDK: push incremental skills
    E2B->>SDK: run_code(wrapped, context)
    E2B->>Mirror: apply_remote_changes
    Mirror-->>E2B: uploaded/downloaded/deleted/conflicts
    E2B-->>Facade: PythonSandboxExecutionResult
    Facade-->>Direct: result
    Direct->>Direct: upload produced files
    E2B->>Mgr: release(owner)
```

这段代码时序也解释了为什么“同步冲突不判执行失败”：命令一旦成功，冲突只作为 warning 回传；只有当 workspace reconcile、snapshot 或 apply 本身抛错时，才会包装成 `WorkspaceSyncError`。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

## 用户级沙箱生命周期

`UserSandboxManager` 的核心语义是 owner 级复用：同一个 `ownerKey` 对应一条 SQLite 状态记录和进程内 live handle；`acquire()` 会取消待执行的 pause，尝试连接已存在的 sandbox，必要时创建新的 sandbox，并把状态推进到 `RUNNING`。Sources: [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

状态机包含 `MISSING`、`CREATING`、`RUNNING`、`FULL_PAUSING`、`FULL_PAUSED`、`COMPACTING` 与 `FS_ONLY_PAUSED`。`release()` 将 in-flight 计数减一；当计数归零且没有用户操作保持窗口时，先进入 debounce，随后 full pause 并可进一步压缩为 fs-only pause，从而保留磁盘但释放内存与 code context。Sources: [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

```mermaid
stateDiagram-v2
    [*] --> MISSING
    MISSING --> CREATING: acquire
    CREATING --> RUNNING: create + lease
    RUNNING --> RUNNING: acquire / release inflight>0
    RUNNING --> FULL_PAUSING: debounce or hold expired
    FULL_PAUSING --> FULL_PAUSED: pause(keep_memory=true)
    FULL_PAUSING --> RUNNING: pause busy/failed
    FULL_PAUSED --> COMPACTING: idle > fs_only_idle_sec
    COMPACTING --> FS_ONLY_PAUSED: sync disk + pause(keep_memory=false)
    FS_ONLY_PAUSED --> CREATING: resume gone then recreate
    FULL_PAUSED --> RUNNING: acquire reconnect
```

该状态机还包含一个重要的并发保护：超时设置只延长不缩短，通过 `timeout_floor` 避免短命令把长任务沙箱的 TTL 改回去；启动后延迟扫描会恢复上一进程遗留的 in-flight 状态，并清理已不存在 sandbox 对应的 context 记录。Sources: [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

桌面会话是同一 owner 沙箱的另一种使用方式：`/desktop_session/open` 要求后端必须是 E2B，获取 owner 租约后进入 `user_operating` hold，启动 noVNC 并返回 `https://{host}/vnc.html?autoconnect=1&resize=scale`；`/close` 只清除 hold，不负责销毁沙箱。Sources: [desktop_session.py](cute-tool/cute_tool/tool/desktop_session.py); [desktop_session.py](cute-tool/cute_tool/tool/desktop_session.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

## 会话级 Code Context

E2B 执行不是每次都创建新 kernel。`E2BPythonSandboxExecutor` 以 `(ownerKey, sessionId, sandboxId)` 在 SQLite 中查找 context；命中时通过 `Context(context_id, "python", remote_workspace)` 恢复，未命中则 `create_code_context(cwd=remote_workspace)` 并登记。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

context 数量受 LRU 约束：同一 owner 下超过 `E2B_MAX_SESSION_CONTEXTS` 时按 `last_used_at` 淘汰，但保护窗口至少覆盖一次最长执行，避免正在运行的 context 被其他会话挤掉；若可淘汰数量不足，则直接提示会话数达到上限。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py)

失败恢复区分两类异常：只有明确指向 context 的 `not found` 才重建 context；“execution timed out” 被视为单次执行超时并重启 context；普通网络“Request timed out”不能误判为内核卡死。重建失败时仍会清理数据库记录，避免后续请求反复命中失效 context。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

## 工作区双向同步

同步层的第一原则是本地工作区为可见真相源，E2B 远端是执行镜像：普通业务文件双向同步，`input/**` 只向远端推送，`skills/**` 由专用 skill 流程处理。远端根目录由 `E2B_WORKDIR` 与规范化后的 `sessionId` 拼成 `sessions/{sessionId}/`。Sources: [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

文件指纹默认使用 `size + mtime_ns`，可选通过 `E2B_SYNC_HASH_ON_MISMATCH` 启用 SHA-256 严格比对；跳过项包括隐藏目录、`.venv`、`node_modules`、`__pycache__`、`.git` 等，以及特殊文件 `__last_source__.py`；超过 `E2B_SYNC_MAX_FILE_BYTES` 的本地文件会直接报错，远端超大文件则记录 warning 并跳过下载。Sources: [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

`SessionWorkspaceMirror.reconcile()` 在执行前读取 `.cute/e2b-sync.json` 基线，恢复远端变化、传播本地删除、推送本地新增/修改，并在 owner、session scope、sandbox id 或 generation 改变时禁用删除同步或重建基线，避免把环境切换误判成用户删除。Sources: [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

`apply_remote_changes()` 在执行后比较远端快照：新增或修改的业务文件下载到本地；本地与远端同时变化且远端内容不匹配本地时，远端赢并通过原子写覆盖本地，同时记录 warning；远端删除而本地未改时删除本地文件，本地已改则产生 `WORKSPACE_DELETE_CONFLICT`。Sources: [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

安全边界贯穿同步实现：远程路径检查 UTF-8 字节长度、禁止 NUL、反斜杠、`..` 与绝对路径；本地写回前再次校验相对路径必须符合安全模式、不能逃逸 workspace、且路径链上不能存在 symlink。Sources: [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py)

## Skill 增量推送

skill 同步被 bash 与 code_execution 共用：它可以从源码或命令文本中解析 `skills/<name>`，也可以接受显式声明的名字；只有存在且未被禁用的 skill 会被解析为真实目录名，缺失项会以 `SKILL_NOT_FOUND` 返回给调用方。Sources: [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

`push_skills_incremental()` 以 `(size, mtime_ns)` 作为文件签名，跳过已上传且未变化的文件，过滤隐藏路径和常见依赖/缓存目录，并按 32 个文件一批写入 E2B files API；code_execution 在 manifest 落盘后再登记 skill 指纹，防止同步状态被前一次 manifest 保存覆盖。Sources: [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

## 代码包装与权限边界

`/code_execution` 的生命周期固定为“语法检查 → 沙箱执行 → 上传产物”：工作区即唯一读写根，不再维护独立的 input/output 契约；源码先经 `ast.parse`，语法错误不会启动沙箱。Sources: [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

工作区路径来自显式 `workspaceRoot` 或安全化的 `requestId`，显式路径必须落在允许根目录集合内；`workspaceFile` 是会话工作区内的相对引用，解析后必须仍位于 workspace 内，防止 `..` 穿越。Sources: [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

E2B 执行前会把本地权限策略映射为远端变量：`workspace_root`、`output_dir`、`input_file_paths` 都转换为远端路径，并注入 `read_text_file`、`write_text_file`、`build_workspace_path` 等 helper；`analysis` 档还会注入 `build_output_path` 与 `resolve_input_path`，`workspace` 档则禁止任意构建工作区路径，要求使用输出路径 helper。Sources: [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [code_interpreter_policy.py](cute-tool/cute_tool/tool/code_interpreter_policy.py); [code_interpreter_policy.py](cute-tool/cute_tool/tool/code_interpreter_policy.py)

策略层还定义了授权导入、危险调用、读写调用和路径 helper 集合，并提供三个可选开关：`CODE_INTERPRETER_ENABLE_PRE_EXECUTION_VALIDATION`、`CODE_INTERPRETER_ENABLE_PATH_SANDBOX` 和 `CODE_INTERPRETER_ENABLE_RUNTIME_DOUBLE_CHECK`。运行期守卫在开启时会 patch `open`、`Path` 方法、`pandas` 读写、`DataFrame` 导出与 `matplotlib.savefig`，以 ContextVar 保存当前策略，避免并发请求串权限。Sources: [code_interpreter_policy.py](cute-tool/cute_tool/tool/code_interpreter_policy.py); [code_interpreter_runtime_guard.py](cute-tool/cute_tool/tool/code_interpreter_runtime_guard.py)

## 产物回传

无论本地还是 E2B，`direct_code_execution` 都会在 `finally` 中先收集 `produced_files()` 与 `workspace_sync()`，再关闭执行器；E2B 侧产物来自同步过程中下载到本地的文件，本地侧则由执行器维护“同路径只保留最新快照”的记录。Sources: [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py); [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py)

产物通过 `upload_file_by_path` 登记，失败不会中断整体响应，而是累积到 `warnings` 并追加到 stderr；最终 envelope 统一返回 `status`、`error`、`stdout`、`stderr`、`producedFiles`、`fileInfo`、`workspaceSync`、`deletedFiles` 和 `duration_ms` 等字段，使调用方无需按异常类型拆分解析。Sources: [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py)

## 服务就绪与降级行为

E2B 恢复后的 Jupyter 服务可能处于停止状态，`ensure_e2b_code_interpreter_ready()` 先探测 `127.0.0.1:49999/health`，失败时通过 `commands.run` 启动 jupyter、等待 socket/HTTP status 健康，再重启 code-interpreter gateway；整个探测被线程包裹并由调用方设置硬超时。Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

桌面 Chromium 就绪检查同样具备自愈路径：优先执行模板中的 `ensure_desktop_chromium.sh`，若脚本缺失则从本地 `scripts/e2b_template/ensure_desktop_chromium.sh` 上传并重新安装，再从 staging 路径清理临时文件。Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)

## 故障排查矩阵

| 现象 | 直接原因 | 处理路径 |
|---|---|---|
| `Unsupported CODE_SANDBOX_BACKEND` | `CODE_SANDBOX_BACKEND` 不是 `local`/`e2b` | 修正环境变量 |
| `CODE_SANDBOX_BACKEND=e2b 但未配置 E2B_API_KEY` | E2B 模式缺少密钥 | 配置 `E2B_API_KEY` 或切回 local |
| `E2B Jupyter readiness timed out` | 恢复沙箱后 code interpreter 未就绪 | 检查模板服务与 49999 健康端口 |
| `WORKSPACE_SYNC_FAILED` | reconcile/snapshot/apply 阶段异常 | 查看同步冲突与远端文件状态 |
| `WORKSPACE_DELETE_CONFLICT` | 远端删除了本地已修改文件 | 人工确认保留哪一侧 |
| `E2B 会话数已达上限` | 同 owner 活跃 context 超过限制且无安全淘汰项 | 等待保护窗口过期或调大上限 |
| `SANDBOX_SESSION_BUSY` | bash 同一会话已有命令执行 | 等待前序命令结束 |
| `desktop_session requires CODE_SANDBOX_BACKEND=e2b` | local 后端调用桌面会话 | 切换 E2B 后端或不调用桌面会话 |

Sources: [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_sandbox_backend.py](cute-tool/cute_tool/tool/e2b_sandbox_backend.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [desktop_session.py](cute-tool/cute_tool/tool/desktop_session.py)

## 运行模型总结

这套集成的真实边界可以概括为：**API 负责协议归一化，执行器负责后端抽象，用户沙箱管理器负责资源生命周期，工作区镜像负责文件一致性，skill 同步负责程序性记忆下发，code context 负责 Python 会话状态**。高级开发者在排查问题时，应先判断故障属于哪一层，再查看对应状态字段，而不是把所有问题都归为“E2B 执行失败”。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [python_sandbox_executor.py](cute-tool/cute_tool/tool/python_sandbox_executor.py); [user_sandbox_manager.py](cute-tool/cute_tool/tool/user_sandbox_manager.py); [e2b_session_sync.py](cute-tool/cute_tool/tool/e2b_session_sync.py); [e2b_skill_sync.py](cute-tool/cute_tool/tool/e2b_skill_sync.py)

## 下一步阅读

若要从调用链上下游继续追踪，建议先阅读 [FastAPI 工具服务结构](./19-fastapi-gong-ju-fu-wu-jie-gou.md) 理解工具服务如何挂载，再阅读 [工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md) 对照工具调用来源；若关注 skill 如何成为可执行程序性记忆，可继续阅读 [Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)；若关注产物如何进入最终交付链路，可阅读 [文档生成与产物交付](./24-wen-dang-sheng-cheng-yu-chan-wu-jiao-fu.md)；部署与密钥治理则归入 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。Sources: [sandbox_routes.py](cute-tool/cute_tool/api/sandbox_routes.py); [direct_code_execution.py](cute-tool/cute_tool/tool/direct_code_execution.py); [sandbox_backend_config.py](cute-tool/cute_tool/tool/sandbox_backend_config.py)