# RequestDesktopControl 实现计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

给后续 Agent 直接落地用。先读本文件，再改代码。不要重新设计时钟语义。

相关 skill（实现前先 load）：

- `reactor-deployment-config-sync`（新 MySQL 表 / mapper / schema.sql / `db/migrations/`）
- 根 `CLAUDE.md`、`AGENTS.md`，以及 domain / case / trigger / app / ui 的 `CLAUDE.md`

---

## 1. 目标

Agent 调用 `RequestDesktopControl` 后：

1. Java 向 reactor-tool 打开桌面会话，拿到 noVNC URL。
2. 当前 owner 的 E2B 沙箱进入 **用户操作 hold**：从 open 起固定 10 分钟后 `pause(keep_memory=True)`。
3. bash / code_execution **不得刷新** 这 10 分钟。
4. URL 经 SSE 到前端，右侧面板展示桌面，用户可登录/操作。
5. 用户点「我已完成」后工具结束，continuation Run B 继续。
6. **不做** 工具侧 10 分钟超时自动续跑。没点完成就一直 `WAITING_INPUT`。

10 分钟 keep-memory pause 之后，沿用现有 compact：再空闲 20 分钟 `pause(keep_memory=False)`（`E2B_FS_ONLY_IDLE_SEC` 默认 1200）。

---

## 2. 明确不做

- 不要写 Java 超时 Job / 自动 `/resume`。
- 不要让工具线程 `Future.get` 空挂 10 分钟。HITL 必须抄 AskUser 的 yield + continuation。
- 不要把 VNC 流量反代进 Java。
- 不要引 noVNC npm。先 iframe 官方 `vnc.html`；嵌不上就 `window.open`。
- 不要把桌面改成 session 级隔离。沙箱仍是 owner 级，一块 XFCE。
- 不要改 bash / code_execution 请求协议。
- 不要把 `streamUrl` 写进给 LLM 的 observation，也不要写进 `ai_agent_tool_output_*` 永久展示。
- 不要把旧 `ai_agent_message*` 或 transcript 四表接回主路径。
- 不要 kill 沙箱。全程只 pause。
- 不要在 `in_flight > 0` 时强行 pause。
- 不要覆盖用户已有的未提交改动。

---

## 3. 抄谁

HITL 骨架原样抄 AskUserQuestion，不要重造：

| 能力 | 抄这里 |
|---|---|
| 工具抛异常让步 | `AskUserQuestionTool` + `UserInputRequiredException` |
| yield 落库 / WAITING_INPUT / SSE 卡片 | `UserQuestionYieldService` |
| 本批唯一 tool call | `ToolExecutionPipeline.detectSoleYieldToolViolation` |
| ReAct / PlanSolve 捕获 | 两个 `RunReactLoopNode` |
| complete CAS + resume Run B | `AgentAskUserController` + `AskUserResumeApplicationService` |
| 前端卡片 + resume SSE | `AskUserQuestionCard` + `ui/src/services/askUser.ts` |
| 访客过滤器 | `VisitorIdentityFilter` 里 `/api/agent/ask-user` |
| Java 调 reactor-tool | `BashTool.execute` 的 `RemoteHttpPort` |

沙箱生命周期只改 `UserSandboxManager`，不要另起一套 pause 线程。

---

## 4. 沙箱时钟（最容易写错）

当前行为（不要误解）：

- 不是「每 3 秒 pause 一次」。
- 是：最后一次 `release()` 且 `in_flight==0` 后，等 `E2B_FULL_PAUSE_DEBOUNCE_SEC`（默认 3）再 `full-pause(keep_memory=True)`。
- full-pause 后再空闲 `E2B_FS_ONLY_IDLE_SEC`（默认 1200）做 fs-only pause。

用户操作 hold 是 **deadline**，不是 debounce：

```
open()  → hold_mode=user_operating, hold_until=now+600
          acquire + get_host(6080) + set_timeout(≥ hold 余量 + 单次 exec 余量) + release
          此时 in_flight 回到 0，但 3 秒 debounce 被 hold 抑制

bash/code acquire()
          可以取消 3 秒 pending pause
          禁止 pop / 改写 hold_until
          set_timeout 仍可延长 E2B 平台寿命（保护正在跑的命令，这是另一套钟）

bash/code release()
          若 hold 仍有效：不要排 3 秒 pause
          若 now >= hold_until 且 in_flight==0：立刻 full-pause
          否则什么都不排，等 reaper 看 hold_until

reaper 到期
          in_flight==0 → full-pause(keep_memory=True)，清 hold
          in_flight>0  → 留下 hold_until，下一 tick 再看；禁止 pop 掉 deadline

close() / 用户点完成
          清 hold
          in_flight==0 则恢复普通 3 秒 debounce

第二次 open
          用新的 now+600 覆盖 hold_until（只有桌面工具自己能刷新）
```

进程重启：`hold_mode` / `hold_until` 必须在 SQLite。到期时若 `_live` 为空，先 `connect(sandbox_id)` 再 pause，不要因为内存里没有对象就静默放弃。

E2B 平台 timeout 与 hold 是两套钟：

- hold_until 固定 10 分钟，不被 bash 刷新。
- `acquire()` 里现有 `set_timeout` 必须保留，避免 T=9.5 开始的 bash 在 T=10 被平台 `on_timeout=pause` 冻住。
- open 时把 timeout 至少抬到 `max(当前 timeout, hold 剩余 + 120)`。

---

## 5. 主链路

```
LLM 调用 RequestDesktopControl（本批唯一 tool call，仅主 Agent）
        │
        ▼
POST {codeInterpreterUrl}/v1/tool/desktop_session/open
  { requestId, sessionId, ownerKey, ttlSeconds=600 }
  → { controlId?, url, port=6080, holdUntil }
        │
        ▼
抛 DesktopControlRequiredException(reason, streamUrl, holdUntil, toolCallId)
        │
        ▼
DesktopControlYieldService
  写 ai_agent_desktop_control
  tool_invocation + run = WAITING_INPUT
  working_memory 补 waiting observation（不含 url）
  SSE messageType=desktop_control
        │
        ▼
前端 iframe / 新窗口打开 url，用户操作
        │
        ▼
POST /api/agent/desktop-control/complete
  CAS PENDING → COMPLETED
  POST reactor-tool /v1/tool/desktop_session/close
  写完成 observation
        │
        ▼
POST /api/agent/desktop-control/resume  → continuation Run B
```

给 LLM 的 observation 只允许：

- 等待中：`桌面控制已交给用户。reason=... controlId=...`
- 完成后：`用户已完成桌面操作。reason=...`

---

## 6. 分步实现

按顺序做。每步有独立验证。不要把 1 和 3 搅在一起。

### Step 1 — UserSandboxManager hold

文件：

- `reactor-tool/reactor_tool/tool/user_sandbox_manager.py`
- `reactor-tool/reactor_tool/tool/sandbox_backend_config.py`（如需 `E2B_USER_OPERATING_HOLD_SEC`，默认 600）
- `reactor-tool/tests/test_user_sandbox_manager.py`

SQLite `e2b_user_sandbox` 增加列（`CREATE TABLE IF NOT EXISTS` 对旧库无效，必须 `ALTER TABLE` 兼容）：

- `hold_mode TEXT` 空或 `user_operating`
- `hold_until REAL` unix 秒

新 API（manager 方法，不是 HTTP）：

- `enter_user_operating(owner_key, ttl_sec=600) -> SandboxLease` 或 open 内部调用
- `exit_user_operating(owner_key) -> None`

`_upsert` / `_load` 带上新列。现有 RUNNING / FULL_PAUSED / FS_ONLY_PAUSED 状态机不要替换成新的 `USER_OPERATING` 状态。hold 是 RUNNING 上的覆盖层。

单测（用现有 fake clock / fake sandbox）：

1. 无 hold：release 后 3 秒 pause 一次。回归。
2. enter hold 后 3 秒不 pause，600 秒才 `pause(keep_memory=True)`。
3. hold 期间 acquire/release bash **不** 把 hold_until 往后推。
4. hold 到期但 `in_flight>0`：不 pause，也不丢 deadline；release 后立刻 pause。
5. `exit_user_operating` 后恢复 3 秒 debounce。
6. 第二次 enter 重置 hold_until。
7. `_live` 为空但 sqlite 有 sandbox_id + 到期 hold：connect 后再 pause。
8. full-pause 后再过 idle_sec：fs-only pause 仍发生。

验证：`uv run python -m pytest tests/test_user_sandbox_manager.py tests/test_sandbox_backend_config.py`

### Step 2 — reactor-tool HTTP

文件：

- `reactor-tool/reactor_tool/api/sandbox_routes.py`
- `reactor-tool/reactor_tool/api/sandbox_proxy.py`（`_PROXY_PATHS` 加上新 path）
- `reactor-tool/reactor_tool/model/protocal.py`
- 新 handler，例如 `reactor-tool/reactor_tool/tool/desktop_session.py`

接口：

```
POST /v1/tool/desktop_session/open
POST /v1/tool/desktop_session/close
```

open：

1. `CODE_SANDBOX_BACKEND` 不是 `e2b` 则 400。
2. acquire owner sandbox。
3. `enter_user_operating`。
4. `url = f"https://{sandbox.get_host(6080)}/vnc.html?autoconnect=1&resize=scale"`。
5. release。
6. 返回 `{ "url", "port": 6080, "holdUntil" }`。

close：`exit_user_operating`。幂等。

split 部署：`sandbox_proxy.py` 必须转发这两条，否则 Java 打 1601 会 404。timeout 可比 bash 短（open 只是 get_host）。

验证：本地 `CODE_SANDBOX_BACKEND=e2b` 时手工 open，3 秒后 `vnc.html` 仍可开；不要在这一步做 10 分钟真等，单测覆盖时钟即可。

### Step 3 — Java 工具 + yield/resume

DDD：domain 工具/yield，case 编排 resume，trigger 只做 HTTP/SSE，infrastructure 做 DAO。

工具：

- `RequestDesktopControl`
- 参数：`reason`（string，给用户看的一句话）
- 仅主 Agent；子 Agent `requestId` 含 `:sub:` 则失败返回，不要抛 yield
- `execute()`：HTTP open → 抛 `DesktopControlRequiredException`
- 挂到 `AgentToolCollectionFactory.registerPlanModeTools`（与 AskUser 相同条件）

Sole tool：把 `RequestDesktopControl` 加进 `ToolExecutionPipeline.detectSoleYieldToolViolation`，错误码独立，例如 `DESKTOP_CONTROL_MUST_BE_SOLE`。

两个 `RunReactLoopNode` 都要 catch 新异常并调用 `DesktopControlYieldService`。

表 `ai_agent_desktop_control`（附属状态，非第二账本），对齐 `ai_agent_user_question`：

- `control_id` / `visitor_id` / `session_id`
- `source_run_id` / `source_request_id` / `tool_invocation_id` / `tool_call_id`
- `reason` / `stream_url`（仅前端；observation 不用）
- `status`：`PENDING | RESUME_PENDING | RESUMING | COMPLETED | CANCELLED | FAILED`
- **不要** TIMEOUT 状态机
- `resume_request_id` / `resume_context_json`
- 标准 create/update/deleted

同步：

- live MySQL
- `Reactor-agent-app/src/main/resources/db/schema.sql`
- `db/migrations/YYYYMMDD_desktop_control.sql`
- PO / DAO / Mapper XML / Repository

API（抄 AskUser 的 CAS + 归属）：

- `POST /api/agent/desktop-control/complete`
- `POST /api/agent/desktop-control/resume`
- `GET /api/agent/desktop-control/pending`（刷新恢复）

`VisitorIdentityFilter` 放行 `/api/agent/desktop-control`。

complete 成功后调 reactor-tool close。close 失败只打日志，不要卡死 resume。

SSE：`messageType=desktop_control`，`resultMap` 含 `controlId` / `streamUrl` / `reason` / `status` / `holdUntil`。`AgentSessionPrinter` 按现有 `ask_user_question` 方式发。

history replay：只恢复「曾打开桌面 / 已完成」卡片，不要把过期 live URL 当可点链接。

Java 测试对标 AskUser 的 yield / resume / sole-tool 测试，补：

- 子 Agent 不能 yield
- 与 bash 并行被拒绝
- complete 后 observation 无 url
- 无超时 Job

验证：

```
mvn -pl Reactor-agent-domain -am test -DskipTests=false
mvn -pl Reactor-agent-app test -Dtest=*DesktopControl*,*AskUser*,*BoundaryTest -DskipTests=false
```

若全量 app 测试被无关的 `ReplayTiming` 编译错误挡住，只跑本功能相关测试，并在结果里注明。

### Step 4 — 前端

抄 AskUser 卡片，不要抄 `ai-elements/tool.tsx`（那是冻结参考实现）。

必改：

- `ui/src/types/message.ts`：`desktop_control`
- `ui/src/utils/chat.ts`：`combineData` / `handleTaskData` 保留 controlId、streamUrl、status
- `ui/src/components/Dialogue/tools/toolRegistry.tsx`：新 kind
- 新卡片：原因、打开桌面、我已完成、提交中/已完成
- 新 service：complete + resume，resume 事件名独立，例如 `reactor-desktop-control-resume`
- `ActionView`：pending 时右侧 iframe `src=streamUrl`；若被 X-Frame-Options 挡，按钮改「新窗口打开」，主卡片仍可点完成
- 刷新：拉 `/pending` 恢复 iframe 和按钮
- `RunStatus` 的 `WAITING_INPUT` 已存在，复用

验证：`cd ui && pnpm lint`；有测就跑卡片/combineData 测。

---

## 7. 配置与部署同步

做 Step 1/3 时 load `reactor-deployment-config-sync`。至少检查：

- `schema.sql` + `db/migrations/`
- `reactor-tool/.env_template`（可选 `E2B_USER_OPERATING_HOLD_SEC=600`）
- `docker-compose.yml` 若 sandbox 角色拆分，确认 1601 能转到新 path
- 不要把 `.env` 密钥写进文档

普通 bash 的 `E2B_FULL_PAUSE_DEBOUNCE_SEC=3` 不要改默认值。

---

## 8. 验收

1. 未调用桌面工具：bash 结束后约 3 秒仍会 keep-memory pause。
2. 调用桌面工具：3 秒后桌面仍在；10 分钟后 keep-memory pause；再 20 分钟 fs-only。
3. hold 期间跑 bash：10 分钟起点不后移；bash 结束若已过 deadline 则马上 pause。
4. hold 到期时 bash 仍在跑：等 bash 结束再 pause，命令不中断。
5. 前端能操作桌面；点完成 → Agent 用 bash/code 看到用户造成的变化（例如登录 cookie / 下载文件）。
6. 不点完成：Agent 保持 `WAITING_INPUT`，不自动 Run B。10 分钟后画面可变黑，点完成仍能 resume；下一轮 bash 会 reconnect paused 沙箱。
7. `streamUrl` 不出现在 LLM 消息里。
8. 同一 owner 两个 session 共用一块桌面（已知限制，写进工具 description）。

---

## 9. 工具 description 要点

告诉模型：

- 需要用户在图形界面登录、点按钮、过验证码时用。
- 调用后当前 run 结束，等用户点完成再继续。
- 必须是本轮唯一 tool call。
- 不要用它替代 bash / code_execution。
- 完成后自己再 bash 检查结果。

---

## 10. 实现时的代码约束

- 只改需要改的文件。
- 新代码不加注释，除非边界/时钟这种设计决策需要中文注释（hold_until 那几行值得写）。
- domain 不 new OkHttp、不碰 SseEmitter。
- 新表是 HITL 附属状态，ledger 仍是 `dialogue_run` / `tool_invocation`。
- 提交前不要 commit，除非用户明确要求。
