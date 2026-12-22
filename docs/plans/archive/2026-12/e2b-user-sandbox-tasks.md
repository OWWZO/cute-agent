# 用户级 E2B 沙箱 — 任务清单

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

实现 agent：严格按编号做。决策以 [e2b-user-sandbox-implementation-plan.md](./e2b-user-sandbox-implementation-plan.md) 为准。不要改 `workspace_write` 路径、ledger、ui。

每条 **Verify** 通过才能勾完成、进入下一条。

---

## T1 配置常量

**做：** 在 `reactor-tool/reactor_tool/tool/sandbox_backend_config.py` 增加并读取：

- `E2B_SANDBOX_VCPU` 默认 2
- `E2B_SANDBOX_RAM_MB` 默认 4096
- `E2B_FULL_PAUSE_DEBOUNCE_SEC` 默认 3
- `E2B_FS_ONLY_IDLE_SEC` 默认 1200

创建沙箱时用这些值。确认当前 `e2b` / `e2b-code-interpreter` 的 create / `pause(keep_memory=...)` / `Sandbox.connect` 方法名，封装成本模块函数，其它文件只调封装。

**Verify：** 单测读默认值和环境变量覆盖。`grep` 确认 create 参数来自这些 getter。

---

## T2 UserSandboxManager + SQLite

**做：** 新增 `reactor-tool/reactor_tool/tool/user_sandbox_manager.py`。

表 `e2b_user_sandbox`：`owner_key, sandbox_id, state, keep_memory, last_used_at, in_flight, generation, updated_at`。

实现：

- `acquire(ownerKey)`：无绑定才 create；已绑定只 connect/resume；paused 恢复原 ID；只有明确 404 才报 `SANDBOX_BINDING_LOST`；`in_flight+=1`；`last_used_at=now`；状态 RUNNING
- `release(ownerKey)`：`in_flight-=1`；若为 0 则安排 debounce full pause
- `reconnect_sandbox(sandbox_id)`：只重连原 ID；paused/网络失败不得 create；只有明确 404 才 generation+1 并标记 `LOST`
- OwnerLifecycleLock；pause/compact 仅当 `in_flight==0`
- reaper：`FULL_PAUSED && now-last_used_at >= 1200` → resume → `sync` → `pause(keep_memory=False)`
- debounce：默认 3s 无新 acquire 再 `pause(keep_memory=True)`；期间有新请求则取消 pause

禁止 `kill` 作为空闲回收。

**Verify：** 新文件 `tests/test_user_sandbox_manager.py`，假 Sandbox：

- 同 owner 两次 acquire → create 1 次
- 已绑定沙箱 gone → 报 `SANDBOX_BINDING_LOST`，create 仍为 0 次
- 假重启从 SQLite 恢复同一 sandbox_id
- debounce 内第二次 acquire → 不 pause
- debounce 后 → pause(keep_memory=True) 一次
- 冻结时钟：FULL_PAUSED 10min 再 acquire → 只 resume，不 fs-only，last_used_at 更新
- 21min 无使用 → pause(keep_memory=False)
- in_flight>0 时 reaper 不 compact

```text
cd reactor-tool && uv run pytest tests/test_user_sandbox_manager.py -q
```

---

## T3 会话目录增量同步

**做：** 推/拉根路径改为 `{workdir}/sessions/{sessionId}/`。skill 在该目录下 `skills/`。

本地指纹：`{workspaceRoot}/.reactor/e2b-sync.json`（格式见计划文档）。

- 快路径 size+mtime；变化则 sha256；相同不上传
- 本地删除 → 远程删除
- sandboxId/generation 不符 → 该会话全量推
- 执行前后 snapshot 会话目录，变更拉回本地并更新指纹

从 `bash_sandbox.py` 抽出或改写现有 `_e2b_push_workspace_incremental` / snapshot / download。`skills/` 不再作为 top-level skip。

**Verify：** 单测（可放 manager 测试或 `test_bash_sandbox.py`）：

- 第二次无变更 upload=0
- 改一文件 upload=1
- 本地删 → 远程 remove
- 换 sandboxId → 全量
- 路径含 `sessions/{id}/skills/demo/...`

---

## T4 接入 bash

**做：** `bash_sandbox.py` 删除 ephemeral create/kill、`_pool`、5 分钟 idle kill、`_skill_mode_sessions`。

`run_bash_sandbox`：Manager.acquire → SessionGate(sessionId) → T3 推 → cwd=会话目录执行 → 拉回 → release。

`BashSandboxRequest` 增加 `ownerKey`、`sessionId`（缺 sessionId 用 `requestId`）。

Java `BashTool`：body 写 `ownerKey`、`sessionId`。ownerKey 来自 `agentContext.getLtmOwner()`，没有则 `LtmOwnerResolver.resolve(visitorId, erp)`，格式 `user:` / `visitor:`。

**Verify：** 改写/删除 `test_e2b_ephemeral_*`、`test_session_sandbox_reuses_*`、idle kill 测试。同 owner bash 两次 create=1、无 kill。Java `ShellAndWebSearchToolTest` 断言新字段。

```text
cd reactor-tool && uv run pytest tests/test_bash_sandbox.py tests/test_user_sandbox_manager.py -q
mvn test -pl Reactor-agent-app -Dtest=ShellAndWebSearchToolTest -DskipTests=false
```

---

## T5 接入 code_execution

**做：** `E2BPythonSandboxExecutor` 不再 create/kill。用 Manager 已 RUNNING 的 sandbox。`_sync_workspace_to_remote` 换成 T3。`close()` 只 release。cwd=会话目录。

`CodeExecutionRequest` 加 `ownerKey`、`sessionId`。Java `CodeExecutionTool` 对齐。

同 owner 先 bash 再 code_execution 共用一个 sandbox_id。

**Verify：** `test_e2b_sandbox_backend.py`：close 不 kill；增量而非全量。`CodeExecutionToolTest` 断言字段。加一条：bash+code_execution 同 owner 只 create 一次。

```text
cd reactor-tool && uv run pytest tests/test_e2b_sandbox_backend.py tests/test_user_sandbox_manager.py tests/test_bash_sandbox.py -q
mvn test -pl Reactor-agent-app -Dtest=CodeExecutionToolTest,ShellAndWebSearchToolTest -DskipTests=false
```

---

## T6 SessionGate 与跨会话并行

**做：**

- 同 `(ownerKey, sessionId)`：推/执行/拉串行（含子 Agent）
- 不同 sessionId、沙箱已 RUNNING、in_flight 允许 >1：可并行
- pause 仍要求该 owner 的 in_flight==0

**Verify：** 假 sandbox 测试：同 session 第二次等待第一次；两 session 两次 run 可重叠；有 in_flight 时不 pause。

---

## T7 部署配置

**做：** `reactor-tool/.env` 与 docker-compose 中 sandbox 服务补 T1 四个环境变量。停用 `BASH_SANDBOX_IDLE_TTL_SEC` 的 kill。走 `reactor-deployment-config-sync` skill。

**Verify：** 配置文件里能看到默认值；代码不再按 5min TTL kill。

---

## T8 收尾对照

对照计划文档「完成标准」1–13 和「测试矩阵」逐条打勾。工具 description 写明：cwd 为会话相对路径，`skills/` 在该目录下。

全量：

```text
cd reactor-tool && uv run pytest tests/test_user_sandbox_manager.py tests/test_bash_sandbox.py tests/test_e2b_sandbox_backend.py -q
mvn test -pl Reactor-agent-app -Dtest=ShellAndWebSearchToolTest,CodeExecutionToolTest -DskipTests=false
```

---

## 给实现 agent 的第一句

从 T1 做到 T8。规格 2c4G。ownerKey=erp 否则 visitorId。远程 `sessions/{sessionId}/` 含 `skills/`。本地指纹 `e2b-sync.json`。HTTP 先返回，3s 后再 full pause。20 分钟计时在 Python，用则刷新。同会话串行，跨会话可并行。不 kill 空闲沙箱。
