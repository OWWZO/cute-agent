---
title: Shell Completion 鉴权、TTY 后台命令完成回调与 Outbox 重试分类根治计划
type: plan
status: implemented
owner: wwz
created: 2026-12-21
last_reviewed: 2026-12-21
implemented: 2026-12-21
scope: cute-tool + domain + case + trigger + app + docs
supersedes:
superseded_by:
---

# Shell Completion 鉴权、TTY 后台命令完成回调与 Outbox 重试分类根治计划

> 2026-12-22 王确认免验收，直接归档。

日期：2026-12-21
改造范围：`cute-tool`、`Cute-agent-domain`、`Cute-agent-case`、`Cute-agent-trigger`、`Cute-agent-app`、`docs`
关联计划：

- `docs/plans/active/2026-12-18-e2b-pty-exec-session-plan.md`（PTY exec session 现状）
- `docs/plans/active/2026-12-19-outbox-callback-and-external-event-gateway-plan.md`（Outbox 现状）
- `docs/plans/active/2026-12-19-e2b-shell-recovery-and-file-streaming-plan.md`（会话恢复现状）

## 0. 一句话

把 shell completion 从“会话死了才通知、谁都能读、4xx 就当永久失败”，
改成“**命令跑完就通知**、**只有持共享密钥的内部调用方才能读写**、**只有 payload 本身非法才算死信**”。

## 1. 背景与问题

### 1.1 已核实的三条缺陷

三条都不是推测，均有代码与行为证据。

| 编号 | 现象 | 根因定位 | 严重度 |
|---|---|---|---|
| P1 | completion 接口无鉴权、无 owner 过滤，且可经公网 API 端口反代访问 | 内部管理面与用户数据面共用同一个未鉴权路由组 | 高（多租户/对外部署时） |
| P2 | TTY 后台命令跑完不发完成回调，Agent 一直等到超时被判 `stopped` | completion 语义被写成“会话终态”，而 TTY 的工作单元是“命令” | 高（功能性错误，必现） |
| P3 | Outbox 把 409/401 当不可重试，回调永久丢失 | 用 HTTP 状态码范围代替业务语义做重试分类 | 中高（偶发、无告警） |

### 1.2 P1：completion 控制面没有任何调用方鉴权

证据：

- `cute-tool/cute_tool/api/shell_routes.py:112-143`：`GET /completions`、`GET /completions/pending`、
  `POST /completions/{seq}/ack`、`POST /completions/{seq}/requeue` 四个端点没有 `ownerKey/scopeId`
  参数，也没有任何签名/令牌校验。
- `cute-tool/cute_tool/tool/shell_session_ledger.py:418-427`：`completions(since)` 直接
  `SELECT * FROM e2b_shell_completion WHERE seq > ?`，不按 owner/scope 过滤。
- `cute-tool/cute_tool/tool/shell_session_ledger.py:561-580`：返回体包含 `ownerKey`、`scopeId`、
  `output`（最多 256 KB 终端输出）。
- `cute-tool/cute_tool/tool/shell_session.py:1095-1120`：`_require_owned_session` 对
  `sessions/*` 做了 owner/scope 校验，但 completion 相关方法完全没有调用它。
- `cute-tool/cute_tool/api/shell_proxy.py:17-19`：API 角色把 `/v1/shell/{path:path}` 全部反代到
  sandbox 进程，因此 completion 端点会随 API 端口一起对外暴露。
- `cute-tool/server.py:149`：默认 `--host 0.0.0.0`；`cute-tool/start-split.ps1:75`：API 角色同样
  监听 `0.0.0.0`。

结论：

1. 能连到 cute-tool 的一方可以列出全部租户的完成输出（含 `ownerKey` 与终端输出）。
2. 可以 `ack` 任意一条完成事件 —— 等价于静默吞掉别人的唤醒通知。
3. 可以 `requeue` 任意非 `delivered` 行，制造重复投递。
4. `requeue` 不能复活已 `delivered` 的行（`shell_session_ledger.py:551` 有
   `AND delivery_state != 'delivered'`），所以危害上界是“重复/抑制未投递事件”，
   不是“改写已确认事实”。

**注意：这里不能只加 `ownerKey` 参数。** 原因见 1.5。

### 1.3 P1 附带的路径穿越

`session_id` 是模型可控输入，Java 侧直接拼进 URL 路径：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/shell/WriteStdinTool.java:110-111`
  只校验非空。
- `.../shell/session/RemoteHttpShellSessionBackend.java:56`：`"/v1/shell/sessions/" + request.getSessionId() + "/input"`。
- `.../shell/session/RemoteHttpShellSessionBackend.java:66`：同样方式拼 `/terminate`。

已实测（OkHttp 4.9.3 + 仓库当前依赖栈）：

```text
输入  http://127.0.0.1:1601/v1/shell/sessions/../completions/1/ack?/input
实际  http://127.0.0.1:1601/v1/shell/completions/1/ack?/input
```

也就是 `session_id = "../completions/1/ack?"` 会把 `write_stdin` 的轮询请求变成一次
`POST /v1/shell/completions/1/ack`。配合 P1（无鉴权），这是把“读/抑制”能力交给模型输出。

这是真实可利用链，不是理论问题。

### 1.4 P2：TTY 后台命令完成时不写 completion

证据：

- `cute-tool/cute_tool/tool/shell_session.py:1620-1645`：sentinel 命中后只设置
  `session.command_exit_code` / `command_status=done`，工作区同步后把 `status` 置回 `idle`，
  **没有调用 `registry.completion(...)`**。
- `cute-tool/cute_tool/tool/shell_session.py:1678-1685`：completion 只在 `_finish_session` 中写，
  条件是 `session.background and not session.completion_written`，退出码取 `session.exit_code`。
- `cute-tool/cute_tool/tool/shell_session.py:1507`：只有 pipe reader 设置
  `session.exit_code`；TTY 路径从不设置（全文仅 1624 行设置 `command_exit_code`）。
- `Cute-agent-domain/.../shell/WriteStdinTool.java:160-163`：`if (!result.isTerminal()) return;`
  —— `idle + command_status=done` 不是 terminal，Java 也不会就地结算。
- `Cute-agent-case/.../events/EventIngestApplicationService.java:348-350`：
  `"terminated"` 一律结算为 `STATUS_STOPPED`。
- `Cute-agent-domain/.../shell/session/ShellToolSupport.java:65-66`：未显式传 `timeout_sec` 时
  取 `maxSec`（默认 600 秒）。

形成的实际用户路径：

```text
exec_command(tty=true, yield_time_ms=10000, command="pnpm test")
  → 10 秒内没跑完，返回 session_id，background=true
  → 命令 30 秒后真实结束，status 回到 idle，command_exit_code=1
  → 没有 completion，Java 后台任务仍是 running
  → 600 秒后 timeout timer 杀会话，_finish_session(TERMINATED)
  → completion(status=terminated, exitCode=null)
  → Java settleShellTask 映射为 STOPPED
  → Agent 在约 10 分钟后被告知“任务被停止”，测试失败信息丢失
```

`tty=false`（pipe）不受影响，因为 pipe 的命令结束等价于进程结束，会走 `_finish_session`。

### 1.5 P3：Outbox 用状态码范围代替业务语义

证据：

- `cute-tool/cute_tool/tool/shell_completion_outbox.py:180-191`：
  `400 <= code < 500 and code not in (408, 429)` → 直接 `mark_completion_dead`。
- `Cute-agent-trigger/.../events/InternalEventController.java:100`：目标会话/任务解析失败
  → HTTP 409。
- `Cute-agent-case/.../events/EventIngestApplicationService.java:264-273`：
  明确 `background=true` 但任务查不到 → `STATUS_FAILED("background task not found: ...")`。
- `cute-tool/cute_tool/tool/shell_session_ledger.py:446-452`：待投递扫描只覆盖
  `pending / delivering`，`dead` 永不参与。
- `Cute-agent-app/.../config/ShellCompletionWatcher.java:80`：Java 补投扫描同样只拉 pending。

竞态成因：

```text
Python: 命令结束 → 写 completion(pending) → 立即 POST /internal/events/ingest
Java  : 先返回 start 响应 → 再 registerShellSession() 落库 → 回调才认
```

命令结束得足够快时，回调先到，Java 返回 409，Python 立刻标 `dead`，
补投扫描又看不到 `dead` 行 → 完成通知永久消失。

401/403 同理：密钥配错时全部标 `dead`，修好配置后也不会自动回来。

一个关键事实：**Java 侧本来就有重试语义**。
`EventIngestApplicationService.java:161-168` 对 `FAILED/RECEIVED` 的行会
`reopenForRetry`；`Cute-agent-app/src/main/resources/mybatis/mapper/external_event_mapper.xml:68-75`
也只允许 `FAILED/RECEIVED` 重开。所以丢消息的直接责任在 Python Outbox 的 `dead` 分类，
不在 Java 收件内核。

### 1.6 关联问题（本计划明确不改）

`sessions/*` 的 `ownerKey/scopeId` 是调用方明文传入的，不是身份凭证：
`cute-tool/cute_tool/model/protocal.py:435-450` 只做 `min_length=1`。
也就是说，能连上 cute-tool 的人可以伪造成任意 owner 去 `write_stdin`/`terminate` 别人的会话。

这是**独立的一条身份冒充问题**，修复它需要网关身份透传或签名身份绑定，
与本计划的“内部服务鉴权”不是同一件事。本计划只做 §3.1 的服务级鉴权 + 路径校验，
不顺手改 owner 模型，避免把两个安全边界混成一次改动。该问题必须在 §8 遗留项中保留，
不允许被本计划“顺手关掉”。

### 1.7 已确认的边界事实

- Java 目前只使用 `GET /completions/pending` 与 `POST /completions/{seq}/ack`
  （`ShellCompletionWatcher.java:80`、`:118`）。
- 仓库内**没有任何生产代码**调用 `GET /v1/shell/completions?since=`；
  它只出现在 `docs/reference/api-catalog.md:87` 与测试里，属于上一轮 2 秒轮询方案的残留。
- `cute.events.internal-secret` 已经是 Python/Java 共享密钥
  （`Cute-agent-app/src/main/resources/application.yml:47`、`cute-tool/cute_tool/tool/shell_completion_outbox.py:43-48`），
  本计划不需要新增密钥。
- `ShellCompletionOutbox` 在密钥或 URL 缺失时直接返回 `disabled`
  （`shell_completion_outbox.py:152-155`），说明“未配置就不投递”是既有约定。
- 后台 shell 任务 id 就是 `session_id`
  （`RuntimeBackgroundTaskRegistry.java:106-127`），因此 completion 的 `taskId` 与 `sessionId` 同值，
  不需要另建映射表。

## 2. 目标、非目标与成功标准

### 2.1 目标

1. completion 控制面只对持共享密钥的内部调用方开放；未认证请求拿不到任何 completion 数据，
   也不能 ack/requeue。
2. `session_id` 在 Java 与 Python 两侧都只能是**单个路径段**，`../`、`?`、`#`、`/` 一律拒绝。
3. TTY 后台命令真实结束时，在**命令结束时刻**产出一次 completion，携带命令退出码与命令级输出。
4. Java 在“回调丢失但模型仍在轮询”的场景下，也能用 `idle + command_status=done` 就地结算。
5. Outbox 只在 payload 本身不可修复时才进 `dead`；409（任务未注册）、401/403（凭据问题）、
   5xx（对端故障）都必须可恢复。
6. 修复后可观测：能直接查到 pending/dead 的数量与最老待投递年龄，
   不再依赖翻日志。

### 2.2 非目标

1. 不改 `sessions/*` 的 owner/scope 语义，也不引入用户级鉴权（见 §1.6）。
2. 不改后台任务的存储结构（`ai_agent_background_task`）与 Session Inbox 语义。
3. 不改前端：`background.task.settled` / `run.wake` 的投影协议不变。
4. 不新增“第二个 completion 通道”，不保留新旧双写。
5. 不重构 E2B 会话恢复、worktree 同步、孤儿进程清理。
6. 不调整 `timeout_sec` 默认值；TTY 会话在后台命令完成后的存活时长仍由现有 timer 决定。
7. 不解决“同一 TTY 会话上第二条长命令的唤醒”（原因见 §8.2）。

### 2.3 成功标准

1. 不带签名或签名错误的请求访问 `completions/pending`、`ack`、`requeue`、`stats`
   一律返回 401，且响应体不包含任何 `output` / `ownerKey` / `scopeId` 字段。
2. 仓库内不再存在“按 seq 批量导出全部 completion”的 HTTP 端点。
3. `session_id` 含 `../`、`?`、`#`、`/` 或超长时，Java 不发出任何 HTTP 请求，
   Python 返回 400 且 ledger 无写入。
4. `exec_command(tty=true)` 的后台命令结束时，父 Agent 在命令结束后的
   一个心跳周期内（≤ 2 秒）收到唤醒，退出码与真实退出码一致。
5. TTY 后台任务不再出现“等待数分钟后以 `stopped` 收尾”的路径；
   失败命令必须结算为 `FAILED` 并带上退出码。
6. 回调先于任务注册到达时，Outbox 自动重试并在任务落库后成功，
   无需人工 `requeue`；密钥配错再修正后同样自动恢复。
7. `GET /v1/shell/completions/stats` 能给出 pending / dead 数量与最老待投递年龄。

## 3. 方案

### 3.1 P1：把 completion 收进内部签名通道

#### 3.1.1 路由分层

保留 URL 稳定（避免大范围改调用方），但语义明确分层：

| 端点 | 性质 | 鉴权 |
|---|---|---|
| `POST /v1/shell/sessions` | 用户数据面 | 维持 owner/scope |
| `POST /v1/shell/sessions/{id}/input` | 用户数据面 | 维持 owner/scope |
| `POST /v1/shell/sessions/{id}/terminate` | 用户数据面 | 维持 owner/scope |
| `GET /v1/shell/sessions`、`GET /v1/shell/sessions/{id}` | 用户数据面 | 维持 owner/scope |
| `GET /v1/shell/completions/pending` | **内部服务面** | 必须 HMAC |
| `POST /v1/shell/completions/{seq}/ack` | **内部服务面** | 必须 HMAC |
| `POST /v1/shell/completions/{seq}/requeue` | **内部运维面** | 必须 HMAC |
| `GET /v1/shell/completions?since=` | —— | **删除** |

删除理由：仓库内无生产调用方；它是唯一“按 seq 批量导出全部租户输出”的端点，
保留就要额外维护一套 owner 过滤，属于纯负担。

#### 3.1.2 签名方案（跨语言必须逐字节一致）

新增一个专用签名口径，不复用 ingest 的 `sign_request`，避免签名在端点之间被搬运：

```text
canonical = METHOD + "\n"
          + PATH_WITH_QUERY + "\n"
          + TIMESTAMP + "\n"
          + NONCE + "\n"
          + SHA256_HEX(body_bytes)

signature = HMAC_SHA256_HEX(secret, canonical)
```

请求头：`X-Cute-Timestamp`、`X-Cute-Nonce`、`X-Cute-Signature`（沿用现有命名）。

约束：

- `PATH_WITH_QUERY` 使用**规范化后的最终路径**（不含 scheme/host），例如
  `/v1/shell/completions/pending?limit=100`。
- GET 的 body 为空字节串，其 SHA-256 固定为
  `e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855`。
- 时间戳窗口沿用 `cute.events.timestamp-window-seconds`（默认 300 秒）。
- nonce 只做“窗口内不重复”校验，可以直接复用 Java 的 `InternalEventSecurity` 缓存口径。

**必须用固定测试向量把两侧钉死**（见 §5.2 T-4）：secret/时间戳/nonce/路径/body 给定，
断言两边算出同一个十六进制串。没有这组向量，跨语言签名迟早漂移。

#### 3.1.3 Python 侧改动

1. 新增 `cute-tool/cute_tool/util/internal_auth.py`：
   - `compute_signature(secret, method, path_with_query, timestamp, nonce, body) -> str`
   - `require_internal_signature(request, body) -> None`，校验失败抛
     `InternalAuthError(status_code=401, error_code="INTERNAL_AUTH_FAILED")`；
     密钥未配置抛 `503 / INTERNAL_AUTH_NOT_CONFIGURED`。
2. `cute-tool/cute_tool/api/shell_routes.py`：
   - 删除 `list_completions`（`?since=`）。
   - `list_pending_completions` / `ack_completion` / `requeue_completion` 增加
     `Request` 入参与签名校验，并改为 `await run_in_threadpool(...)` 执行 SQLite 访问，
     与现有 sessions 路由保持同一条“不阻塞 event loop”的约定。
3. `cute-tool/cute_tool/tool/shell_session.py`：
   - 保留 `ShellSessionRegistry.completions()`，但它不再是 HTTP 出口，
     只服务于测试与内部诊断；在 docstring 中标注“不对外暴露”。
   - 现有测试 `cute-tool/tests/test_shell_session.py` 通过 `registry.completions(0)`
     断言 completion，不需要改写。
4. `cute-tool/cute_tool/api/shell_proxy.py`：
   - 转发时保留 `X-Cute-Timestamp` / `X-Cute-Nonce` / `X-Cute-Signature` 三个头。
     当前实现只透传 `content-type`（`shell_proxy.py:21-23`），会导致 API 角色下签名丢失。
   - 签名头缺失时不做本地拒绝，仍交由 sandbox 统一判定 401，保证“只有一处鉴权真相”。

#### 3.1.4 Java 侧改动

1. 新增 `Cute-agent-infrastructure` 侧或 `Cute-agent-domain` 侧的
   `ShellInternalAuthSigner`（纯函数，无 Spring 依赖）：
   `sign(secret, method, pathWithQuery, timestamp, nonce, body) -> String`。
2. `Cute-agent-app/src/main/java/org/wwz/ai/config/ShellCompletionWatcher.java`：
   - 从 `EventGatewayProperties` 取 `internalSecret`；为空时整段跳过（与 Outbox `disabled` 对齐）。
   - 为 GET pending 与 POST ack 都加签名头。
   - 请求失败时保持现有“只打 DEBUG 日志”的风格，但要区分 401/403（配置问题）与其它失败，
     前者提升到 WARN 并限流，避免配置错误被静默吞掉几个月。
3. `RemoteHttpShellSessionBackend` 的 sessions 调用**不**加签名（维持现状语义），
   本次只改 completion 控制面。这是刻意的范围切分，理由见 §1.6。

#### 3.1.5 `session_id` 单段化（P1 的路径穿越）

两侧都要做，且都要有测试：

Java（`RemoteHttpShellSessionBackend.java`、`WriteStdinTool.java`）：

1. 新增 `ShellSessionIds.requireValid(String)`：
   `^[A-Za-z0-9_-]{1,64}$`，不匹配抛
   `ShellSessionException("SHELL_SESSION_ID_INVALID", ...)`。
2. 拼接路径时按单段编码：
   `HttpUrl.Builder.addPathSegment(...)` 或 `UriUtils.encodePathSegment(id, UTF_8)`，
   **禁止字符串直接相加**。
3. 拼完后断言 `url.pathSegments()` 形如 `["v1","shell","sessions",id,"input"]`
   （即段数固定），任何多余段直接抛异常，不发出请求。

Python（`cute-tool/cute_tool/api/shell_routes.py`）：

1. `session_id` 的 path 参数改为带正则的约束（如
   `Annotated[str, Path(pattern=r"^[A-Za-z0-9_-]{1,64}$")]`），不匹配返回 400
   `SHELL_SESSION_ID_INVALID`。
2. `ShellSessionService._require_owned_session` 前置同一条正则校验，
   防止绕过路由直接调用 service 的路径（如内部脚本）。

### 3.2 P2：把 completion 的工作单元从“会话”改成“命令”

#### 3.2.1 语义定义

引入一个显式字段 `completionKind`：

| 值 | 触发点 | `status` | `exitCode` 来源 |
|---|---|---|---|
| `command` | TTY 后台命令 sentinel 命中并回到 `idle` | `idle` | `command_exit_code` |
| `session` | 会话进入 `exited / terminated / lost` | 终态 | `session.exit_code` |

`command` 是本次新增；`session` 就是现有行为。

保留一条不变量：**同一个 `session_id` 在同一个后台任务生命周期内只产生一次 completion**，
仍由 `completion_written` 保证。会话后续终止不再重复发。

#### 3.2.2 Python 改动（`cute-tool/cute_tool/tool/shell_session.py`）

1. `ShellSession` 增加：
   - `command_transcript_offset: int = 0`
2. `start_command(...)` 中记录 `self.command_transcript_offset = len(self.transcript)`，
   使命令级 completion 只带本命令输出，不带整个会话历史。
3. `ShellSessionRegistry.completion(...)` 签名改为显式传参：

   ```python
   def completion(self, session, exit_code, *, kind: str, command_id=None) -> None
   ```

   - `output` 取：
     - `kind == "command"` → `transcript[command_transcript_offset:]`
     - `kind == "session"` → `transcript[-256*1024:]`（现状）
   - `item` 增加 `completionKind`、`commandStatus`；
     若为 `command`，`commandId` 显式取传入值（避免后续 `start_command` 覆盖）。
   - `append_completion(...)` 增加 `completion_kind` 落库列（见 §4 迁移）。
4. `_consume_pty_text(...)`：在“同步完成、回到 idle”的那个临界区内计算
   `should_complete`，临界区外发出：

   ```python
   with session.cond:
       ...
       session.status = STATUS_IDLE
       if session.background and not session.completion_written:
           session.completion_written = True
           should_complete = True
       self._release(session)
       session.cond.notify_all()
       self._persist(session)
   if should_complete:
       self.registry.completion(
           session, session.command_exit_code,
           kind="command", command_id=session.active_command_id,
       )
   ```

   注意：
   - 必须在**释放 session 锁之后**调用（现有 `_finish_session` 同样如此），
     否则 SQLite 写入与 HTTP notify 会阻塞 reader 线程。
   - `_persist(session)` 要在 `completion_written=True` 之后落一次，
     保证进程崩溃重启后不会重复补发同一条命令 completion。
5. `_finish_session(...)`：调用点改为
   `self.registry.completion(session, session.exit_code, kind="session")`。
6. `_process_queue(session)`：保持现状。排队命令的完成由“该命令自己的 sentinel”触发，
   因为 `start_command` 会重置 `command_status`；但由于 `completion_written` 已为 True，
   队列命令不会重复发 completion —— 这与 §2.2 第 7 条一致，必须在代码注释里写明。

#### 3.2.3 Java 改动

1. `Cute-agent-case/.../events/EventIngestApplicationService.java`：
   - `processShellCompletion` 读取 `payload.getString("completionKind")`（缺省 `session`）。
   - `settleShellTask(...)` 增加显式分支：

     | `completionKind` | 判定 |
     |---|---|
     | `command` | `exitCode == 0` → `COMPLETED`；`exitCode != 0` → `FAILED`；`exitCode == null` → `FAILED("command exit code missing")` |
     | `session` | 现有逻辑（`terminated`→`STOPPED`，`lost`→`FAILED`，其它按退出码） |

   - 显式分支的意义：避免“`status=idle` 恰好不是 terminated”这种隐式判断被未来的状态机改动破坏。
2. `Cute-agent-domain/.../shell/WriteStdinTool.java`：
   - `updateBackgroundTask` 的守卫从 `if (!result.isTerminal())` 改为
     `if (!result.isFinished())`，并在 `idle + done` 分支用
     `commandExitCode` 判定成功/失败。
   - 这段是**回调丢失时的就地兜底**：模型只要再轮询一次 `write_stdin`，
     后台任务就会被正确结算，不会挂满 600 秒。
3. `Cute-agent-domain/.../shell/session/ShellSessionResult.java`：
   - 补一个 `boolean isCommandFinished()`，避免 `isFinished()` 的“终态或命令完成”语义
     被调用方误读；`ExecCommandTool.registerIfRunning` 继续使用 `isFinished()`
     （它的语义是“别登记后台任务”，本身正确）。

#### 3.2.4 明确不改的部分

- 不改 `_timeout_session` 的计时起点与时长。后台命令完成后 TTY 会话仍会在
  `created_at + timeout_sec` 被杀；此时 `completion_written=True`，不会产生第二条 completion。
- 不把 `session.exit_code` 改成“命令退出码”。pipe 的 `exit_code` 与会话存活强相关，
  语义必须保留；TTY 走 `completionKind=command` + `command_exit_code`。

### 3.3 P3：按业务语义做重试分类

#### 3.3.1 让 Java 返回机器可读错误码

`InternalEventController` 的响应体已经带 `error` 文本（`InternalEventController.java:112-123`），
但文本是给人看的。新增 `errorCode` 字段：

| 场景 | HTTP | `errorCode` |
|---|---|---|
| 任务尚未注册 | 409 | `TASK_NOT_REGISTERED` |
| 任务无父会话 | 409 | `TASK_PARENT_MISSING` |
| 事件自身非法（缺 taskId 等） | 400 | `INVALID_EVENT` |
| 验签失败 | 401 | `INTERNAL_AUTH_FAILED` |
| 密钥未配置 | 503 | `INTERNAL_AUTH_NOT_CONFIGURED` |
| 其它失败 | 500 | `INGEST_FAILED` |

实现方式：给 `EventIngestResult` 增加 `errorCode`，由
`processShellCompletion` 抛 `IngestFailure` 时显式带上；
`InternalEventController.toResponse` 同时输出 `errorCode`。
**不要**继续用 `errorMessage.contains("not found")` 这种文本匹配
（现状 `InternalEventController.java:105-110` 就是这么做的），它一改文案就失效。

#### 3.3.2 Python 分类规则

`cute-tool/cute_tool/tool/shell_completion_outbox.py` 重写为单一分类函数：

```python
def classify_response(status_code: int, error_code: str | None) -> str:
    if 200 <= status_code < 300:
        return "delivered"
    if status_code in (408, 425, 429) or status_code >= 500:
        return "retry"
    if status_code in (401, 403):
        return "retry"          # 凭据问题：修好配置必须自动恢复
    if status_code == 409:
        # 409 只可能是目标未就绪或目标缺失，两者都会随任务落库/修复而消失
        return "retry"
    if error_code in ("INVALID_EVENT",):
        return "dead"
    if status_code in (400, 413, 422):
        return "dead"
    return "retry"              # 未知 4xx 默认按可恢复处理
```

默认分支从“未知即死”改成“未知即重试”，因为死信是不可逆的，重试是可逆的。

配套：

- `_post_json` 返回 `(status_code, body_text)`（body 截断到 4 KB），
  `HTTPError` 分支同样读出 body。测试注入的 `post_fn` 契约同步改为返回二元组。
- 重试退避保持 `2/5/15/60/300` 上限 300 秒不变；`CUTE_COMPLETION_MAX_ATTEMPTS`
  只对“可重试但反复失败”生效，达到上限后仍进 `dead`，
  但**409/401/403 不计入 attempts 上限**：它们属于外部前置条件，不是投递失败。

> 之所以这样处理：`attempts` 用来衡量“同一条消息投不出去”，而凭据错误期间
> 消息根本没被对端处理，计入上限会让“修好配置”变成“已经太晚了”。

#### 3.3.3 可观测性

新增内部端点（同 §3.1 签名口径）：

```text
GET /v1/shell/completions/stats
→ {
    "pending": 1, "delivering": 0, "delivered": 42,
    "dead": 0, "oldestPendingAgeSeconds": 12.4
  }
```

`ShellCompletionOutbox` 在状态从非 `dead` 变为 `dead` 时打一条 WARN（现有代码已是 ERROR，
保留即可），并额外记录 `errorCode`，使“为什么死的”不再需要猜。

### 3.4 数据与迁移

`cute-tool/cute_tool/tool/shell_session_ledger.py:160-179` 已经是“按列存在性补列”的迁移风格，
沿用同一手法新增一列：

| 表 | 新增列 | 默认 | 用途 |
|---|---|---|---|
| `e2b_shell_completion` | `completion_kind TEXT NOT NULL DEFAULT 'session'` | `session` | 区分命令级/会话级 completion |

历史行默认 `session`，与既有语义一致，不需要回填。

## 4. 实施步骤

按“先失败测试、再改实现”的顺序推进；每一步都可独立回滚。

### Phase 0：失败测试（预计 0.5 天）

目标：把三条缺陷固化成可复现的红灯。

| 用例 | 位置 | 断言 |
|---|---|---|
| 无签名访问 completion | 新增 `cute-tool/tests/test_shell_internal_auth.py` | `GET /v1/shell/completions/pending` → 401，且响应体不含 `output` |
| 无签名 ack | 同上 | `POST /v1/shell/completions/1/ack` → 401，ledger 状态不变 |
| `?since=` 端点消失 | 同上 | `GET /v1/shell/completions?since=0` → 404/405 |
| 穿越 `session_id`（Python） | 同上 | `POST /v1/shell/sessions/..%2Fcompletions%2F1%2Fack%3F/input` → 400 `SHELL_SESSION_ID_INVALID` |
| 穿越 `session_id`（Java） | 新增 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/shell/RemoteHttpShellSessionBackendUrlTest.java`（同目录已有 `RemoteHttpShellSessionBackendTimeoutTest.java` 可作范式） | 构造 `../completions/1/ack?` 时抛 `SHELL_SESSION_ID_INVALID`，且 `RemoteHttpPort` 零调用 |
| TTY 后台命令完成 | `cute-tool/tests/test_shell_session.py` | `tty=True` + 后台命令结束时 `registry.completions(0)` 长度为 1，`completionKind=command`，`exitCode` 等于 `command_exit_code` |
| TTY 命令级输出隔离 | 同上 | 第二条命令的 completion `output` 不含第一条命令输出 |
| 409 可重试 | `cute-tool/tests/test_shell_completion_outbox.py` | 注入 `HTTPError(409, body={"errorCode":"TASK_NOT_REGISTERED"})` → `deliveryState=pending`，`attempts` 不增长 |
| 401 可恢复 | 同上 | 连续 3 次 401 后 `deliveryState` 仍为 `pending`；第 4 次 200 后为 `delivered` |
| 400 死信 | 同上 | `INVALID_EVENT` → `dead` |
| Java 就地结算 | 新增 `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/shell/WriteStdinToolSettlementTest.java`（参照现有 `ShellAndWebSearchToolTest.java`） | `status=idle, commandStatus=done, commandExitCode=1` → 后台任务 `FAILED` |

### Phase 1：P1 安全边界（预计 1 天）

1. 新增 `cute-tool/cute_tool/util/internal_auth.py` 与 Java `ShellInternalAuthSigner`。
2. 加签名固定向量测试（§5.2 T-4），先让两侧一致，再接线。
3. `shell_routes.py` 接入签名校验；删除 `?since=` HTTP 端点，
   保留 `registry.completions()` 作为测试/诊断用的内部方法。
4. `shell_proxy.py` 透传三个签名头。
5. `ShellCompletionWatcher` 加签名与 secret 空值短路。
6. `ShellSessionIds.requireValid` + 单段编码；Python 路由与 service 双重正则校验。

### Phase 2：P2 TTY 命令级完成（预计 1.5 天）

1. ledger 增加 `completion_kind` 列与迁移。
2. `ShellSession` 增加 `command_transcript_offset`；`start_command` 记录偏移。
3. `ShellSessionRegistry.completion` 改为显式 `(exit_code, kind, command_id)`。
4. `_consume_pty_text` 在回到 idle 时发 `kind=command`。
5. `_finish_session` 显式传 `kind=session`。
6. Java `settleShellTask` 增加 `completionKind` 分支。
7. `WriteStdinTool` 守卫改为 `isFinished()`。

### Phase 3：P3 重试分类与可观测性（预计 1 天）

1. `EventIngestResult` 增加 `errorCode`；`InternalEventController` 输出 `errorCode`。
2. `processShellCompletion` 抛 `IngestFailure` 时带错误码；移除文本匹配。
3. Outbox 重写分类函数；`_post_json` 返回 `(status, body)`；更新注入契约与测试。
4. 409/401/403 不计入 attempts 上限。
5. 新增 `GET /v1/shell/completions/stats`。

### Phase 4：联调与收尾（预计 0.5 天）

1. 本地 split 模式全链路跑一遍（§5.3）。
2. 更新文档（§6）。
3. 跑 `scripts/check-docs.ps1`。

总计约 4.5 人日，Phase 1 与 Phase 2 之间无依赖，可并行。

## 5. 验证方式

### 5.1 命令

```powershell
# Python
cd cute-tool
uv run pytest tests/test_shell_session.py tests/test_shell_completion_outbox.py tests/test_shell_internal_auth.py -q

# Java（*UrlTest / *SettlementTest 为本次新增，其余为既有文件）
mvn -pl Cute-agent-app test -DskipTests=false `
  -Dtest='EventIngestApplicationServiceTest,RemoteHttpShellSessionBackendTimeoutTest,RemoteHttpShellSessionBackendUrlTest,WriteStdinToolSettlementTest'

# 全量边界
mvn -pl Cute-agent-app test -Dtest='*BoundaryTest' -DskipTests=false

# 文档
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

### 5.2 关键验收断言

| 编号 | 场景 | 通过标准 |
|---|---|---|
| T-1 | 无签名/错误签名访问三个内部端点 | 全部 401；响应体不含 `output`、`ownerKey` |
| T-2 | `session_id` 注入 `../`、`?`、`/`、`%2e%2e` | Java 不发请求；Python 返回 400；ledger 无新增 ack |
| T-3 | TTY 后台命令 `sleep 2; exit 7` | 约 2 秒内产生 `completionKind=command` 且 `exitCode=7`；Java 任务为 `FAILED`，`errorMsg` 含退出码 |
| T-4 | 跨语言签名向量 | 给定同一组输入，Python 与 Java 输出完全相同的 64 位十六进制串 |
| T-5 | 回调早于任务注册 | 首次 409 后 `deliveryState=pending`；任务落库后下一轮自动 `delivered` |
| T-6 | 密钥配错再修正 | 期间状态保持 `pending`；修正后自动投递成功，无需人工 `requeue` |
| T-7 | 回调彻底丢失但模型继续轮询 | `write_stdin` 返回 `idle+done` 时后台任务被结算，不再等到 600 秒 |
| T-8 | 既有能力不回归 | `tty=false` 长命令、前台窗口内完成、`TaskStop`、超时终止四条路径行为不变 |

### 5.3 手工联调步骤

```text
1. 启动 sandbox(1602) + api(1601) + Java
2. 配置 CUTE_INTERNAL_EVENT_SECRET 与 cute.events.internal-secret 为同一值
3. exec_command(tty=true, yield_time_ms=250, command="sleep 2; exit 7")
4. 观察 cute-tool 日志：约 2 秒后出现 [shell-completion] delivered seq=...
5. 观察 Java 日志：background task 结算为 FAILED，errorMsg 含 "code 7"
6. 观察前端：后台卡片在 2 秒内收口，不是 10 分钟后显示“已停止”
7. 清空 secret 重启 Java：pending 状态保持，WARN 日志提示鉴权未配置
8. 恢复 secret：pending 自动投递成功
```

## 6. 文档影响

- 新增/更新：`docs/reference/shell-session-contract.md`、`docs/reference/api-catalog.md`、
  `docs/reference/event-catalog.md`、`docs/reference/configuration-catalog.md`、
  `docs/architecture/background-wake-and-session-inbox.md`、`docs/reference/test-suite-map.md`、
  `docs/README.md`（计划索引）
- 是否需要更新能力地图：否（无用户可见能力变化，只修正确性）
- 是否需要更新架构文档：是，`docs/architecture/background-wake-and-session-inbox.md`
- 是否需要更新参考文档：是，shell session / API / 事件 / 配置 / 测试地图五篇
- 是否需要写决策记录：否（签名口径属于实现细节，写在参考文档）
- 是否需要更新 known-drift：条件性，发现旧描述“会话终态才发 completion”时登记
- 是否需要重跑 zread：否
- 验证人 / 日期：`wwz` / 待 Phase 4 完成后填写

改完代码必须同步以下文档，不允许只改代码：

| 文档 | 需要修改的内容 |
|---|---|
| `docs/reference/shell-session-contract.md` | 第 40 行补内部端点鉴权；第 54 行补 `completionKind`；第 58 行补命令级退出码语义；新增“控制面鉴权”小节 |
| `docs/reference/api-catalog.md` | 第 87 行删除 `GET /v1/shell/completions?since=`；第 88-90 行标注“需内部签名”；新增 `GET /v1/shell/completions/stats` |
| `docs/reference/event-catalog.md` | 第 237 行示例补 `completionKind`；第 261 行重写重试规则（409/401 可恢复，只有 payload 非法才 dead） |
| `docs/reference/configuration-catalog.md` | 第 99-103 行补“internal-secret 同时用于 completion 控制面签名”；补 `CUTE_COMPLETION_MAX_ATTEMPTS` 的新计费口径 |
| `docs/architecture/background-wake-and-session-inbox.md` | 第 28 行补签名要求；第 99 行补“TTY 后台命令按命令结算” |
| `docs/reference/test-suite-map.md` | 第 122 行补新增测试文件与保护点 |
| `docs/architecture/known-drift.md` | 若发现旧文档仍描述“会话终态才发 completion”，登记一条 |
| `docs/README.md` | 在“计划”小节追加本计划链接 |

不需要改：`docs/product/*`（无用户可见能力变化，仅修正确性）、`docs/rfcs/*`（无新架构决策，
签名口径属于实现细节，记录在参考文档即可）。

## 7. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 两侧签名口径漂移 | 所有 completion 回调 401，等于 P3 全量复发 | T-4 向量测试进 CI；签名函数只保留一份实现 |
| API 角色代理丢签名头 | 同上 | `shell_proxy` 显式白名单三个头 + 代理层集成测试 |
| `completion_written` 早置位导致漏发 | 该命令永不通知 | 先 `_persist` 再发；崩溃重启后由 Java 30 秒 sweeper 兜底 |
| 命令级 output 切片错位 | 唤醒通知内容不含预期输出 | 用 `command_transcript_offset` 在 `start_command` 内取值，并有单测 |
| 认证失败不再计入 attempts | pending 行长期堆积 | `stats` 端点暴露 `oldestPendingAgeSeconds`；超过阈值打 WARN |
| 删除 `?since=` 影响外部脚本 | 外部轮询脚本 404 | 仓库内无调用方；如确有外部使用方，改为带签名的 `stats` + `pending` 组合 |

回滚策略：四个 Phase 各自独立可回滚。Phase 1 与 Phase 2 需成对部署
（Python 端先要求签名会造成 Java 侧 401），因此二者必须在同一个发布批次内上线。

## 8. 结论与遗留项

### 8.1 预期结论

- completion 控制面从“无鉴权”变为“共享密钥 + 时间窗 + nonce”；
  批量导出端点直接删除，攻击面收敛。
- `session_id` 从“任意字符串”变为“单段受限标识”，前后端双重校验。
- TTY 后台命令在真实结束时刻唤醒父 Agent，退出码与实际耗时对齐，不再出现
  “跑完等 10 分钟然后说被停止”。
- 409/401 从“永久死信”变为“可恢复等待”，修好配置即自动补齐。

### 8.2 明确遗留（不在本计划内解决）

1. **`sessions/*` 的 owner 冒充**（§1.6）：需要网关身份透传，属于独立安全项，
   建议单独立项，不要塞进本计划。
2. **同一 TTY 会话上第二条长命令的唤醒**：Java 只在 `exec_command` 时注册一次后台任务
   （`ExecCommandTool.java:157-168`），任务结算后不会再注册。第二条命令若模型不轮询，
   仍然收不到唤醒。当前工具契约要求“并行命令必须新开会话”，且模型通常会用 `write_stdin`
   轮询拿到结果，因此本计划只保证第一条后台命令正确，不扩到多命令任务模型。
3. **TTY 会话在后台命令完成后的存活策略**：仍沿用 `timeout_sec` 秒杀。
   是否改成“命令完成后立即释放租约”需要单独评估 E2B 租约与冷启动成本。
4. **`E2B` 侧 kill 与 completion 的时序一致性**：本计划不触碰 `_cleanup_process_tree`。

### 8.3 完成定义

同时满足以下条件才可把本计划状态改为 `done` 并归档：

1. §5.2 的 T-1 ~ T-8 全部有自动化测试或可复现记录。
2. `scripts/check-docs.ps1` 输出 `failures: 0`、`broken links: 0`、`broken code anchors: 0`。
3. §6 表格中所有文档已更新。
4. §8.2 的遗留项已登记到对应计划或 `known-drift.md`，没有静默丢弃。

### 8.4 实施结果（2026-12-21）

已落地并通过自动化测试：

1. P1：completion 四个内部端点改为共享密钥 + 方法/路径绑定的 HMAC；删除 `GET /v1/shell/completions?since=`；
   `shell_proxy` 透传签名头；Java 与 Python 两侧都拒绝非单路径段 `session_id`。
2. P2：TTY 后台命令在回到 `idle` 时写 `completionKind=command`，按 `command_transcript_offset` 切本命令输出；
   `completion_written` 持久化到账本；Java `settleShellTask` 按命令退出码显式结算；`write_stdin` 在 `idle+done`
   时就地兜底。
3. P3：Java ingest 返回机器可读 `errorCode`；Outbox 只有 payload 非法才进 `dead`，409/401/403 可恢复且不消耗
   attempts；新增 `GET /v1/shell/completions/stats`。

验证记录：

- `cute-tool`：`uv run pytest tests/test_shell_internal_auth.py tests/test_shell_completion_outbox.py tests/test_shell_session.py -q` → 41 passed。
- Java：`mvn -pl Cute-agent-app -am test -Dtest='InternalEventSecurityScopedTest,RemoteHttpShellSessionBackendUrlTest,EventIngestApplicationServiceTest'` → 20 passed。
- 未做：真实 E2B 沙箱端到端联调（需实际密钥与网络），§5.3 的手工步骤仍待部署环境执行。
