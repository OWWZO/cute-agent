# 用户级 E2B 沙箱生命周期 — 实现计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

给实现 agent 用。按任务顺序做。本文件是决策真相源；与现有 `bash_sandbox.py` / `e2b_sandbox_backend.py` 行为冲突时，以本文件为准。

> 2026-12-02 更新：绑定策略以
> [`reference/e2b-user-sandbox-lifecycle-contract.md`](reference/e2b-user-sandbox-lifecycle-contract.md)
> 为准。已绑定沙箱 gone 时不再回退到 `MISSING` 并自动创建；只有明确 404 才标记 `LOST`，
> paused 必须原 ID 恢复。readiness 失败只允许同一 ID 重连一次；timeout 在 readiness 前续租；
> `/tmp` 不作为持久文件契约。

## 完成标准

全部为真才算完成：

1. 同一 `ownerKey` 的 `bash` 与 `code_execution` 复用同一个 E2B `sandbox_id`。
2. 沙箱规格为 **2 vCPU / 4 GiB RAM**（创建参数以当前 E2B SDK 为准，写入 `sandbox_backend_config.py`）。
3. 远程 cwd 为 `/home/user/workspace/sessions/{sessionId}`；skill 在该目录下的 `skills/`。
4. 本地工作区仍是 `skilloutput/{sessionId}`；`workspace_write` 继续只写本地。
5. 下次 `bash` / `code_execution` 按本地 `e2b-sync.json` 做增量推送；执行后再把该会话目录变更拉回本地。
6. 执行返回后 **2–3 秒** 该 owner 无新请求 → `pause(keep_memory=True)`。
7. `FULL_PAUSED` 且 `last_used_at` 起连续 **20 分钟** 未被使用 → resume 后 `pause(keep_memory=False)`。
8. 每次真正使用沙箱都刷新 `last_used_at`（计时清零）。
9. 同 `sessionId` 的执行（含父子 Agent）串行；不同 `sessionId` 在沙箱 `RUNNING` 时可并行。
10. pause / resume / create / fs-only 降级与任意 `in_flight>0` 互斥。
11. `reactor-tool` 重启后能用 SQLite 里的 `sandbox_id` reconnect。
12. 不再 `kill` 空闲沙箱；不再按「无 skills/ 就一次性销毁」；不再 5 分钟 idle kill。
13. 相关单测按第 8 节全部改过并新增，本地 `uv run pytest` 覆盖这些测试通过。

## 锁定决策

| 项 | 值 |
|---|---|
| 规格 | 2 vCPU + 4 GiB |
| ownerKey | `user:{erp}`，否则 `visitor:{visitorId}`，否则 `visitor:anonymous` |
| 本地根 | 不变：`WorkspacePaths` / `skilloutput/{sessionId}` |
| 远程根 | `{E2B_WORKDIR}` 默认 `/home/user/workspace` |
| 远程会话目录 | `{workdir}/sessions/{sessionId}` |
| 远程 skill | `{workdir}/sessions/{sessionId}/skills/<name>/` |
| 同步指纹 | 本地 `skilloutput/{sessionId}/.reactor/e2b-sync.json` |
| 沙箱元数据 | reactor-tool SQLite 表 `e2b_user_sandbox` |
| debounce pause | 2–3s，默认 3s，环境变量 `E2B_FULL_PAUSE_DEBOUNCE_SEC` |
| fs-only idle | 1200s，环境变量 `E2B_FS_ONLY_IDLE_SEC` |
| pause 时机 | 工具 HTTP 响应先返回，再 debounce 后 pause |
| kernel / shell 状态 | 不额外 reset；只保证 cwd = 会话目录 |
| ledger / ui | 不改 |

`ownerKey` 与 LTM 一致：`LtmOwnerResolver.resolve(visitorId, erp)`，序列化为 `user:` / `visitor:` 前缀。

## 现状（必须换掉）

- `code_execution`：`E2BPythonSandboxExecutor` 每次 create，`close()` 时 `kill`，每次全量上传工作区。
- `bash`：无 `skills/` → ephemeral create/exec/kill；有 `skills/` → 内存 `_pool` 按 **sessionId** 复用，idle 5min `kill`。
- 指纹只在 `_SessionSandbox.uploaded` 内存里。

实现后上述两条路径都进入 `UserSandboxManager`。

---

## 架构

```text
Java BashTool / CodeExecutionTool
  POST /v1/tool/bash | /v1/tool/code_execution
  body: ownerKey, sessionId, workspaceRoot, command|source, ...
        ↓
reactor-tool sandbox 进程（workers=1）
  UserSandboxManager.acquire(ownerKey)
        ↓
  RUNNING 后 SessionGate(sessionId)
        ↓
  增量推 sessions/{sessionId} + skills/
        ↓
  执行（cwd=该会话目录）
        ↓
  拉回变更、写 e2b-sync.json、刷新 last_used_at
        ↓
  释放 SessionGate / in_flight
        ↓
  返回 HTTP
        ↓
  3s 无该 owner 新请求 → pause(keep_memory=True)
        ↓
  FULL_PAUSED 满 20min 未使用 → compact 为 keep_memory=False
```

### 远程布局

```text
/home/user/workspace/sessions/{sessionId}/
  ├── <工作区文件>
  └── skills/<name>/...
```

Bash 命令里的 `skills/demo/...` 相对 cwd，无需改模型提示里的路径写法。

### 状态机

```text
MISSING（无绑定）→ CREATING → RUNNING
RUNNING → FULL_PAUSING → FULL_PAUSED
FULL_PAUSED + 20min idle → COMPACTING → FS_ONLY_PAUSED
FULL_PAUSED|FS_ONLY_PAUSED + 请求 → RESUMING → RUNNING
已绑定沙箱 404 / gone → LOST（保留 sandbox_id，删除 contexts，报错；不自动创建）
已绑定沙箱暂时不可 connect → 保持原状态并报错；不自动创建
```

`in_flight > 0` 时禁止进入 `FULL_PAUSING` / `COMPACTING`。debounce 到期时若已有新请求，取消本次 pause。

### 锁

1. **OwnerLifecycleLock(ownerKey)**  
   create / connect / resume / full pause / fs-only compact。全用户互斥。

2. **in_flight(ownerKey)**  
   每次执行 +1，结束 -1。pause/compact 要求 `in_flight==0`。

3. **SessionGate(ownerKey, sessionId)**  
   同一会话的推、执行、拉串行。父子 Agent 同 sessionId，因此排队。  
   不同 sessionId 在 `RUNNING` 下可并行执行。

跨会话并行时，生命周期操作仍走 OwnerLifecycleLock：已有会话在跑则不准 pause。

### 计时

全部在 **Python sandbox 进程**：

- 每次 acquire 成功并开始执行：`last_used_at = now`，写入 SQLite。
- 20 分钟看的是「FULL_PAUSED 之后一直没被使用」，使用一次就刷新，重新满 20 分钟才 compact。
- reaper 周期 ≤ 30s，扫描 SQLite + 内存。

### 增量同步

本地指纹文件：`{workspaceRoot}/.reactor/e2b-sync.json`

```json
{
  "ownerKey": "visitor:...",
  "sandboxId": "...",
  "generation": 1,
  "files": {
    "a.txt": {"size": 1, "mtimeNs": 1, "sha256": "..."},
    "skills/demo/SKILL.md": {"size": 2, "mtimeNs": 2, "sha256": "..."}
  }
}
```

推（执行前，相对本地 `workspaceRoot` → 远程 `sessions/{sessionId}/`）：

- 扫描本地文件；跳过规则沿用 `_SKIP_DIR_NAMES` 和点目录；**不要**再把 `skills/` 从工作区扫描里整段跳过——skill 已在会话目录内，按普通文件一起推，或单独推 `skills/` 子树到同一远程会话目录。
- 快路径：`(size, mtimeNs)` 与指纹相同则跳过。
- 不同则读字节，sha256 相同则只更新指纹、不上传。
- 本地没有、指纹里有 → 删远程对应路径。
- `sandboxId` 或 `generation` 与当前沙箱不符 → 视为空远端，全量推该会话树。
- 上传成功后再写 json。

拉（执行后）：

- 对远程 `sessions/{sessionId}` 做执行前后 `(rel, size, mtime_ns)` snapshot（可复用现有 `_e2b_snapshot_workspace_files`，root 改为会话目录；`skills` 不再作为 top-level skip）。
- 变更文件 `files.read` 写回本地相对路径，更新指纹。

skill 回写全局库：执行后若远程 `sessions/{sessionId}/skills/` 相对本地 `skillLibraryRoot` 内容 sha256 不同，则按现有 `_e2b_incremental_sync_skills` 逻辑写回库。两个会话改同一 skill：后写覆盖。

### Pause / Resume API

使用 E2B v2：

- full pause：`sandbox.pause()` 或 `pause(keep_memory=True)`
- fs-only：必须先 `connect()` 到 RUNNING，再 `pause(keep_memory=False)`。禁止对已 Paused 沙箱直接再 pause。
- resume：`Sandbox.connect(sandbox_id)`
- compact 前对会话盘 `sync`（`commands.run("sync")` 即可）

先在当前依赖 `e2b` / `e2b-code-interpreter` 上确认方法名（`keep_memory` vs pause body `memory: false`）。封装在 `user_sandbox_manager.py` 一处，bash 与 code_execution 都调它。

创建时设置 2c4g，并：

```python
lifecycle={"on_timeout": "pause"}  # 超时 pause 而非 kill；auto_resume 关掉，由我们显式 connect
```

timeout 在每次 RUNNING 时 `set_timeout` 拉长到盖住命令超时 + debounce + 余量。Hobby 连续运行上限 1h、Pro 24h；pause/resume 会重置。本设计依赖 pause，不依赖长时间 RUNNING。

---

## 任务

做完一步再做下一步。每步结束跑该步列出的测试。

### T1 — Manager 骨架 + SQLite

新增 `reactor-tool/reactor_tool/tool/user_sandbox_manager.py`。

SQLite（用现有 reactor-tool sqlite 连接，表名 `e2b_user_sandbox`）：

```text
owner_key TEXT PRIMARY KEY
sandbox_id TEXT
state TEXT
keep_memory INTEGER
last_used_at REAL
in_flight INTEGER
generation INTEGER
updated_at REAL
```

实现：`acquire` / `release` / `schedule_full_pause` / `reaper_compact` / `reconnect_sandbox`。
`reconnect_sandbox` 只重连原 ID；paused 恢复原沙箱，明确 404 才进入 `LOST`，网络失败保留绑定。
单测用假 Sandbox：create 一次、第二次 acquire 复用 id、进程内模拟重启后从「DB」恢复 id。

`sandbox_backend_config.py` 增加：内存/CPU、debounce、fs-only idle。缺省 4GiB、2 CPU、3s、1200s。

### T2 — 会话目录增量同步

从 `bash_sandbox.py` 抽出或重写 push/pull，root 改为 `sessions/{sessionId}`。指纹文件格式见上。单测：

- 第二次无变更 → 0 upload
- 改一个文件 → 1 upload
- 本地删除 → 调远程 delete/remove
- sandboxId 变化 → 全量推
- skill 文件出现在 `sessions/s1/skills/demo/...`

### T3 — 接上 bash

`run_bash_sandbox` / `_exec_e2b*`：删除 ephemeral 与 `_pool` session kill。改为 Manager + SessionGate + 会话目录 cwd。

`BashSandboxRequest` 增加 `ownerKey`、`sessionId`（`requestId` 仍收，缺 sessionId 时用 requestId）。

Java `BashTool`：body 增加 `ownerKey`、`sessionId`（sessionId 已有 requestId 当 session 的，改为显式两字段；`requestId` 可继续传 sessionId 兼容旧字段）。`ownerKey` 来自 `agentContext.getLtmOwner()`，无则 `LtmOwnerResolver.resolve(visitorId, erp)`。

改掉 `test_e2b_ephemeral_*`、`test_session_sandbox_reuses_*`、5min reaper kill 测试，改为新语义。

### T4 — 接上 code_execution

`E2BPythonSandboxExecutor`：禁止自己 create/kill。从 Manager 取已 RUNNING 的 sandbox；`_sync_workspace_to_remote` 换成 T2 增量；`close()` 只 `release`，不 kill。cwd = 会话目录。

`CodeExecutionRequest` 同样加 `ownerKey`、`sessionId`。Java `CodeExecutionTool` 对齐。

`execute_code` 的 `finally: executor.close()` 变为 release + 触发 debounce pause。

### T5 — 生命周期

- 响应返回后 debounce full pause。
- 新请求在 pause 进行中：等 pause 结束再 connect，或 pause 尚未开始则取消。
- reaper：`FULL_PAUSED && now-last_used_at >= 1200` → compact。
- 使用一次后 20 分钟时钟清零：单测里 fake clock。
- `ServiceBusy` / 503 pause：重试，沙箱保持 RUNNING。

### T6 — Java 最小接线

- `BashTool`、`CodeExecutionTool` 请求字段。
- 单测 `ShellAndWebSearchToolTest` / `CodeExecutionToolTest` 断言 `ownerKey` 与 `sessionId`。
- 工具 description：cwd 为会话工作区相对路径；`skills/` 在该目录下。不写宿主绝对路径。

不改 `workspace_write` 路径。不改 ui。不改 ledger schema。

### T7 — 配置与部署

环境变量（写入 `reactor-tool/.env` 示例与 docker-compose 若已有 E2B 段）：

```text
E2B_SANDBOX_VCPU=2
E2B_SANDBOX_RAM_MB=4096
E2B_FULL_PAUSE_DEBOUNCE_SEC=3
E2B_FS_ONLY_IDLE_SEC=1200
```

实现时走 `reactor-deployment-config-sync` skill，避免只改代码不改部署配置。

删除或停用 `BASH_SANDBOX_IDLE_TTL_SEC` 的 kill 行为。

---

## 文件清单

改：

- `reactor-tool/reactor_tool/tool/user_sandbox_manager.py`（新）
- `reactor-tool/reactor_tool/tool/sandbox_backend_config.py`
- `reactor-tool/reactor_tool/tool/bash_sandbox.py`
- `reactor-tool/reactor_tool/tool/e2b_sandbox_backend.py`
- `reactor-tool/reactor_tool/tool/python_sandbox_executor.py`
- `reactor-tool/reactor_tool/tool/direct_code_execution.py`
- `reactor-tool/reactor_tool/model/protocal.py`
- `reactor-tool/tests/test_bash_sandbox.py`
- `reactor-tool/tests/test_e2b_sandbox_backend.py`
- 新增 `reactor-tool/tests/test_user_sandbox_manager.py`
- `Reactor-agent-domain/.../BashTool.java`
- `Reactor-agent-domain/.../CodeExecutionTool.java`
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/ShellAndWebSearchToolTest.java`
- `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/CodeExecutionToolTest.java`

---

## 测试矩阵（必须有）

| 用例 | 期望 |
|---|---|
| 同 owner 先 bash 再 code_execution | create 1 次 |
| 不同 session 写不同远程目录 | 路径含 `sessions/{id}/` |
| 第二次无本地变更 | upload 次数为 0 |
| workspace 文件 size/mtime 变 | 只上传该文件 |
| 本地删除 | 远程 remove |
| 新 sandbox_id | 全量推该会话 |
| 同 session 两次重叠执行 | 第二次等第一次结束 |
| 两 session 并行（假 sandbox） | 两次 run 可重叠，pause 等两者结束 |
| debounce 内第二次请求 | 不 pause 或取消 pause |
| debounce 后 | pause(keep_memory=True) 1 次 |
| FULL_PAUSED 10min 再 execute | 只 resume，不 fs-only；last_used_at 更新 |
| FULL_PAUSED 21min 无使用 | pause(keep_memory=False) |
| close/release 后 | 无 kill |
| 假 DB 重启 | 仍 connect 同一 sandbox_id |

命令：

```text
cd reactor-tool && uv run pytest tests/test_user_sandbox_manager.py tests/test_bash_sandbox.py tests/test_e2b_sandbox_backend.py -q
mvn test -pl Reactor-agent-app -Dtest=ShellAndWebSearchToolTest,CodeExecutionToolTest -DskipTests=false
```

---

## 实现约束

- 只改清单内文件，除非测试需要假对象。
- 不把 `ai_agent_message*` 或新 ledger 表当同步状态。
- 不在 Java 里调 E2B SDK。
- `workspace_write` 保持本地写入；同步只发生在下一次沙箱执行前。
- 用户可见的工具结果不需要等 pause 完成。

## 风险（实现时按此处理，不要另开设计）

- 4GiB full pause 约十几秒：放在 HTTP 返回之后。
- compact 必须先 resume：reaper 里走 COMPACTING，期间新请求等 compact 结束再 acquire。
- 子 Agent 同会话：SessionGate 排队，不并行写同一目录。
- skill 回写全局库后写覆盖：可接受。
- 当前 SDK 若没有 `keep_memory`：查 `e2b` 包 pause API / REST `POST /sandboxes/{id}/pause` body `memory: false`，包一层。
