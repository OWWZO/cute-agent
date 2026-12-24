---
title: 排障：E2B 沙箱绑定丢失与人工恢复
type: runbook
status: active
owner: wwz
created: 2026-12-02
last_reviewed: 2026-12-02
verified_commit: 86e17304
scope: cute-tool E2B 用户沙箱绑定、暂停恢复与人工回切
source_zread:
supersedes:
superseded_by:
---

# 排障：E2B 沙箱绑定丢失与人工恢复

## 症状

- `/bash`、`/code_execution` 或 `/desktop_session/open` 返回 `410 SANDBOX_BINDING_LOST`。
- 用户反馈上一轮生成的文件突然不见了，但 E2B 控制台里旧沙箱仍然存在。
- 日志出现 `[user_sandbox] lost`，随后数据库里的 `sandbox_id` 已经指向另一个沙箱。
- 业务仍在 `503 SANDBOX_BINDING_UNAVAILABLE` 上重试，或错误地自动创建了新沙箱。

## 先检查哪里

1. 先做只读核对，不要修改绑定：
   - `Sandbox.get_info(old_id)` 与 `Sandbox.get_info(current_id)` 的 `state`、`started_at`、`end_at`；
   - `Sandbox.list()` 中旧、新 ID 是否都还在；
   - `GET /v2/sandboxes/{id}/logs` 是否只有 `pause/stop`，没有 `kill`。
2. 查 `e2b_user_sandbox` 当前行：
   - `sandbox_id`、`state`、`generation`、`in_flight`、`timeout_floor`、`lease_owner`。
3. 查 `e2b_session_context` 是否仍绑定旧 ID 的 context。
4. 查旧、新沙箱的 `/home/user/workspace` 会话目录，以及本地 workspace 副本。
5. 确认业务日志里是否出现过 `[user_sandbox] create`。如果旧绑定被替换，先找出是哪一次请求触发的。

SQLite 路径优先级：`E2B_SANDBOX_DB_PATH` → `SQLITE_DB_PATH` → `autobots.db`。
不要打印 `E2B_API_KEY`，不要把 token 写进工单或聊天记录。

## 判定规则

| E2B 状态 | 含义 | 处理 |
|---|---|---|
| `paused` / `running` | 沙箱仍存在，暂停是正常生命周期 | 不改数据库；让下一次 acquire 用原 ID 恢复 |
| 明确 404 / `SandboxNotFoundException` | 绑定真的不存在 | 才允许标记 `LOST` 或人工回切 |
| 网络错误 / 探测失败 | 暂时不可用 | 保留绑定，按 503 重试 |
| 执行中暂停 | 请求可能被打断 | 保留绑定，重试同一 ID |

**不要**仅凭 `SandboxNotRunningException` 的 “not found / killed / timeout” 文案判定丢失。

## 人工恢复步骤

人工恢复不是普通 `acquire` 的一部分，必须显式执行。

1. 停止该 owner 的新请求，或在维护窗口停止 cute-tool sandbox worker。
2. 备份 SQLite 数据库，以及旧、新沙箱的 workspace（至少会话目录）。
3. 只读对比两边的会话文件，确认要保留哪一份；不要自动合并。
4. 选定要恢复的 `sandbox_id`（通常是旧沙箱）。
5. 执行下面的 SQL，把绑定指回目标 ID：

```sql
BEGIN;

UPDATE e2b_user_sandbox
SET sandbox_id = :target_sandbox_id,
    state = 'FULL_PAUSED',
    keep_memory = 1,
    in_flight = 0,
    generation = generation + 1,
    updated_at = strftime('%s', 'now'),
    lease_owner = NULL,
    lease_expires_at = NULL
WHERE owner_key = :owner_key;

DELETE FROM e2b_session_context
WHERE owner_key = :owner_key;

COMMIT;
```

说明：

- `state='FULL_PAUSED'` 让下一次 `acquire` 走 connect/resume；不要写成 `RUNNING`。
- `timeout_floor` 默认保留；如果目标沙箱需要更长 TTL，再显式抬高。
- 删除 session context 是预期行为：旧 context 可能已经失效，下一次执行会重建。
- 不要清空 `sandbox_id`，也不要把状态写成 `MISSING`；那会重新打开首次创建路径。

6. 恢复服务，让该 owner 发起一次普通请求。
7. 验证：
   - `Sandbox.get_info(target_sandbox_id)` 变为 `running`；
   - 数据库 `sandbox_id` 仍是目标 ID；
   - 日志没有新的 `[user_sandbox] create`；
   - 会话文件能从 workspace 找回。

## 回滚或降级方式

- 恢复前必须保留数据库备份；回滚时直接恢复备份，不要删除 E2B 沙箱。
- 如果不想回切，保留当前新沙箱绑定，把旧沙箱仅作为只读数据源；不要两边自动合并。
- `/tmp` 是 tmpfs，filesystem-only pause 后可能已经丢失；本流程不承诺恢复 `/tmp`。
- 如果目标沙箱无法 resume，按 `SandboxBindingUnavailableError` 处理，不要自动 `create()` 替代。

## 对应代码入口

- `cute-tool/cute_tool/tool/user_sandbox_manager.py`
  - `acquire()` / `reconnect_sandbox()` / `classify_binding_failure()`
  - `raise_if_binding_failure()` / `_mark_lost()`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`
  - Jupyter readiness 的同 ID 重连
- `cute-tool/cute_tool/tool/bash_sandbox.py`
  - bash 执行链的绑定错误映射
- `cute-tool/cute_tool/api/sandbox_routes.py`
  - 410 / 503 响应

## 相关文档

- `docs/reference/e2b-user-sandbox-lifecycle-contract.md`
- `docs/reference/cute-tool-sandbox-error-taxonomy.md`
- `docs/reference/cute-tool-runtime-contracts.md`
- `docs/architecture/known-drift.md`
