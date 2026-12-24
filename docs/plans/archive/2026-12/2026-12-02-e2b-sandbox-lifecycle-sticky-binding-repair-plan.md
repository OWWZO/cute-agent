---
title: E2B 沙箱生命周期与用户粘性绑定修复计划
type: plan
status: implemented
owner: wwz
created: 2026-12-02
last_reviewed: 2026-12-02
scope: Cute-agent / cute-tool · E2B 沙箱生命周期 · 用户绑定 · 超时续租 · /tmp 持久化
supersedes:
superseded_by:
---

# E2B 沙箱生命周期与用户粘性绑定修复计划

> 2026-12-22 计划审计确认已完成，归档。

给实现 Agent 使用。目标是把“一个用户一个长期沙箱”的语义真正落实到状态机、超时续租、
错误分类和测试里，避免 E2B 正常暂停时被误判为沙箱丢失，再由业务代码静默创建新沙箱。

## 0. 一页结论

| 优先级 | 问题 | 修复方向 | 验收信号 |
| --- | --- | --- | --- |
| P0 | 旧沙箱超时后被 `pause`，业务误判为丢失 | `paused` 时恢复原 ID；只有真正 404 才进入 `LOST` | 原 `sandbox_id` 不变，不出现新 ID |
| P0 | 短命令的 60 秒超时覆盖了沙箱租期 | 连接前计算并传入有效 timeout floor；续租只增不减 | 短命令不会把沙箱压到 60 秒 |
| P0 | 绑定丢失后自动创建替代沙箱 | 已有绑定时只允许 connect/resume；首次无绑定才 create | 已有绑定绝不会静默换新沙箱 |
| P1 | `SandboxNotRunningException` 的消息同时包含 killed/not found/timeout | 按 E2B API 状态分类，不按字符串猜 | paused 走恢复，404 走 410 |
| P1 | `/tmp` 被误当作持久文件 | 中间文件写 `/home/user/workspace`；错误提示说明 `/tmp` 不跨沙箱/暂停保证 | 切换或暂停后仍能从 workspace 恢复 |
| P2 | 旧数据已经落到孤儿沙箱 | 只提供人工恢复流程，不自动合并 | 恢复前先备份，明确选择保留哪份 workspace |

## 1. 背景与问题

### 1.1 现场证据

2026-12-02 的会话出现了“沙箱没有了”的现象，实际 E2B 状态如下：

- 旧沙箱：`ic0bgefwpd2k40wjkamcm`。
- 新沙箱：`ivq34v4ptgptayd5nvvnd`。
- `Sandbox.get_info("ic0...")` 能返回旧沙箱，状态是 `paused`；`Sandbox.list()` 也能在
  running/paused 列表里看到它，说明旧沙箱没有被删除。
- 旧沙箱暂停前的租约是 `2026-12-02 20:14:39` 到 `20:15:39`（北京时间），正好 60 秒。
- E2B 日志在 `20:15:39` 记录 `Pausing sandbox`，`20:15:40` 记录 `Sandbox stopped`；
  没有 `kill` 或删除记录。
- `20:15:44` 正在执行的请求收到 `SandboxNotRunningException`，错误文本同时包含
  “sandbox was not found”“killed or reached its timeout”，业务代码把它当成 `gone`。
- 旧代码在 `20:15:52` 清理绑定，`20:15:58` 创建了 `ivq...`；后续工具调用因此切换到了新沙箱。
- 验证时旧沙箱的 `/tmp/mb_quickstart.txt` 还在，而新沙箱没有该文件。后续读取失败的直接原因
  是请求已经落到新沙箱，不是 E2B 删除了旧沙箱。

> 说明：在核对暂停语义时对旧沙箱执行过一次 filesystem-only pause，`/tmp` 是 tmpfs，
> 因此旧沙箱的 `/tmp` 副本后来不再保留；沙箱和 `/home/user/workspace` 仍然存在。
> 这也证明 `/tmp` 不能作为跨暂停、跨沙箱的数据契约。

### 1.2 根因

1. **超时续租顺序错误。** `acquire()` 在连接时使用请求传入的短 `timeout_sec`，之后才设置
   timeout floor。一次 bash 请求的 60 秒超时可以把整个沙箱的生命周期压到 60 秒。
2. **暂停和丢失没有分开。** E2B 的 `on_timeout: pause` 会把沙箱保留为 paused；
   `SandboxNotRunningException` 文本又同时包含 not found/killed/timeout，字符串判断无法区分。
3. **错误处理选择了自动重建。** 旧代码在 readiness 或 workspace 操作报 not found 后丢弃绑定并
   `create()` 新沙箱，掩盖了上面的生命周期错误。
4. **`/tmp` 语义被误用。** `/tmp` 是 tmpfs；即使不切换沙箱，filesystem-only pause 也不保证保留。
   持久中间文件必须落 workspace。

### 1.3 当前代码状态

工作区已有一版未提交的防自动重建改动：

- `cute-tool/cute_tool/tool/user_sandbox_manager.py` 增加 `LOST`、410/503 错误和粘性绑定；
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py` 去掉 readiness 失败后的自动重建；
- `cute-tool/cute_tool/tool/bash_sandbox.py` 和 `cute-tool/cute_tool/api/sandbox_routes.py` 映射沙箱错误；
- 定向测试此前为 `104 passed`。

但当前实现仍有两个缺口，本计划需要补齐：

- `_is_gone()` 仍按 “sandbox was not found” 字符串判断，paused 会被误判成 `LOST`；
- `_connect()` 仍先使用原始 `timeout_sec`，timeout floor 在 readiness 之后才生效。

## 2. 目标与非目标

### 2.1 目标

- **G1 粘性绑定。** 已有 `sandbox_id` 的 owner 只允许 connect/resume；只有完全没有绑定记录的
  新 owner 才允许 `create()`。
- **G2 暂停恢复。** E2B 返回 paused 时保留原 ID，恢复原沙箱；不把正常暂停当成丢失。
- **G3 真实丢失失败关闭。** 只有 E2B 明确 404 或 `SandboxNotFoundException` 才标记 `LOST`
  并返回 410；网络/暂时不可用返回 503，不创建替代沙箱。
- **G4 超时只增不减。** 沙箱生命周期至少满足配置下限（默认 300 秒），短命令不得降低已有 floor；
  连接前就传入有效值，readiness 期间不会因旧 TTL 到期暂停。
- **G5 文件契约明确。** 需要跨暂停保留的中间文件写 workspace；`/tmp` 只作为临时目录，
  不承诺跨暂停或跨沙箱保留。
- **G6 测试保护。** 用回归测试锁住 paused 恢复、真实 404、首次创建、timeout floor 和 410/503。

### 2.2 非目标

- 不自动把旧沙箱的 workspace 合并到新沙箱。
- 不自动把用户的数据库绑定从新沙箱回切到旧沙箱。
- 不承诺恢复已经丢失的 `/tmp` 内容。
- 不改变 workspace 增量同步协议、Jupyter context 数量上限或 E2B template 规格。
- 不引入“每个会话一个沙箱”；仍然保持一个 owner 一个长期沙箱。

## 3. 成功标准

- S1：已有 owner 绑定 `ic0...` 且 E2B 状态为 `paused` 时，下一次 `acquire()` 返回同一个
  `ic0...`，不会出现新的 `sandbox_id`。
- S2：已有 owner 绑定的沙箱真正 404 时，返回 `410 SANDBOX_BINDING_LOST`，数据库保留原
  `sandbox_id`，不执行 `create()`。
- S3：已有 owner 绑定的沙箱暂时不可连接时，返回 `503 SANDBOX_BINDING_UNAVAILABLE`，
  绑定不丢失，后续可以重试。
- S4：首次使用的 owner 没有绑定记录时，仍然可以创建第一个沙箱。
- S5：60 秒 bash 请求不会把已有沙箱 TTL 降到 300 秒以下；readiness 和桌面保活期间不会因
  旧 TTL 到期而暂停。
- S6：`/tmp` 中的文件不再被当成可恢复产物；需要保留的结果能通过 workspace 找回。
- S7：定向测试、真实 E2B 回归和文档检查全部通过，且不打印 API key。

## 4. 实施步骤

### Step 1：收紧绑定状态机

**涉及文件**

- `cute-tool/cute_tool/tool/user_sandbox_manager.py`
- `cute-tool/tests/test_user_sandbox_manager.py`

**做法**

1. 明确状态：
   - `MISSING`：没有 owner 记录，可以首次创建；
   - `CREATING`：创建中；
   - `RUNNING` / `FULL_PAUSED` / `FS_ONLY_PAUSED`：已有绑定，允许 connect/resume；
   - `LOST`：确认绑定不存在，只报 410，不创建。
2. `acquire()` 开头先检查 `LOST`，直接失败。
3. 已有 `sandbox_id` 时，任何状态都不能进入 `create()` 分支。
4. `discard_if_gone()` 只允许在确认 404 时写入 `LOST`；paused 不清理绑定。
5. 状态变更、清理 context 和清空 `_live` 缓存必须放在同一个 owner 锁内。

**验收**

- 测试覆盖：`LOST` 后再次 acquire 仍然 410；首次 owner 仍然能 create；
- 测试覆盖：paused 状态 acquire 后 `sandbox_id` 不变。

### Step 2：把有效 timeout 提前到连接前

**涉及文件**

- `cute-tool/cute_tool/tool/sandbox_backend_config.py`
- `cute-tool/cute_tool/tool/user_sandbox_manager.py`
- `cute-tool/tests/test_user_sandbox_manager.py`

**做法**

1. 抽出一个统一的“有效沙箱生命周期”计算：

   ```text
   effective_timeout = max(
       300,
       exec_timeout + 120,
       当前 owner 的 timeout_floor,
       E2B_TIMEOUT_SEC（如有配置）
   )
   ```

   具体实现命名可按现有代码风格调整，但语义必须是“所有下限取最大”。
2. `_connect(sandbox_id, timeout_sec)` 改为接收并使用 `effective_timeout`，不要先传 60 再补 300。
3. 连接成功后、执行 desktop/Jupyter readiness 前先 `set_timeout(effective_timeout)`；
   如果当前是短 TTL，必须先续租再启动耗时服务。
4. 只有 `effective_timeout > timeout_floor` 时才更新数据库 floor；任何短命令都不能降低 floor。
5. 如果 `set_timeout` 返回 404，走 Step 3 的丢失判断；其他异常走 503，不创建新沙箱。

**验收**

- 测试覆盖：先建立 600 秒 floor，再用 60 秒请求 acquire，floor 不下降到 60；
- 测试覆盖：connect 调用参数就是有效 timeout，不是原始请求值；
- 测试覆盖：readiness 调用之前已经调用过续租。

### Step 3：按 E2B 状态分类 paused / missing / unavailable

**涉及文件**

- `cute-tool/cute_tool/tool/user_sandbox_manager.py`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`
- `cute-tool/cute_tool/tool/bash_sandbox.py`
- `cute-tool/cute_tool/api/sandbox_routes.py`
- `cute-tool/tests/test_e2b_sandbox_backend.py`
- `cute-tool/tests/test_bash_sandbox.py`
- `cute-tool/tests/test_sandbox_routes.py`

**做法**

1. 新增一个可注入的沙箱状态探测函数，默认使用 E2B `Sandbox.get_info(sandbox_id)`。
2. 处理异常链：不仅看最外层 `RuntimeError`，还要沿 `__cause__`/`__context__` 找到
   `SandboxNotFoundException`、`SandboxNotRunningException` 等原始异常。
3. 分类规则：
   - `get_info` 成功且是 `paused`：清除 stale `_live`，保留绑定，按 paused 处理并允许 resume；
   - `get_info` 返回 404 或 `SandboxNotFoundException`：标记 `LOST`，返回 410；
   - 网络错误、超时、未知异常：返回 503，保留绑定；
   - 只有“请求正在执行时沙箱暂停”导致的执行超时：返回可重试错误，不标记 `LOST`。
4. 所有调用 `discard_if_gone()` 的地方改为使用统一分类结果，不要各自复制字符串判断。
5. 410/503 的 API 响应、日志和用户可见文案保持一致；消息里写清“不会自动重建”。

**验收**

- `get_info` 返回 paused 时，下一次 acquire 仍使用原 ID；
- `get_info` 返回 404 时，数据库状态为 `LOST`，且没有新增 `e2b_user_sandbox` 记录；
- 网络异常时，绑定仍为原 ID，响应为 503。

### Step 4：acquire/readiness 失败只做同一 ID 重连

**涉及文件**

- `cute-tool/cute_tool/tool/user_sandbox_manager.py`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`

**做法**

1. `ensure_e2b_code_interpreter_ready()` 或 desktop readiness 失败时，先判断是否属于
   paused/missing；paused 则清空 stale handle、重新 `connect(sandbox_id)` 并重试一次 readiness。
2. 重试只允许同一 `sandbox_id`；任何情况下不得调用 `create()`。
3. 第二次 readiness 仍失败时返回 503 或 410，并保留数据库绑定。
4. 执行过程中沙箱暂停导致的 timeout，保留绑定并返回“可重试/超时”错误；
   下一次 acquire 会重新 connect/resume。
5. 不再使用“丢弃绑定后 reacquire”的隐式重建路径。

**验收**

- readiness 第一次报 “sandbox was not found” 时，检查 E2B 状态为 paused；
- 重连后 readiness 成功，且没有新建沙箱；
- 重连失败时没有 `[user_sandbox] create` 日志。

### Step 5：统一 `/tmp` 与 workspace 的文件契约

**涉及文件**

- `cute-tool/cute_tool/tool/bash_sandbox.py`
- `cute-tool/cute_tool/tool/e2b_sandbox_backend.py`
- 相关工具描述与错误文案
- 对应契约文档

**做法**

1. 明确：`/tmp` 是临时目录，不承诺跨 pause、重启或换沙箱保留。
2. 需要跨调用、跨暂停、跨沙箱恢复的中间结果必须写到 `/home/user/workspace` 下的会话目录。
3. 对 `FileNotFoundError` 等错误补充提示：
   “沙箱可能已暂停/重建；`/tmp` 不保证保留，请把结果写到 workspace”。
4. 不自动扫描并迁移所有 `/tmp` 文件，避免把临时文件和用户产物混在一起。

**验收**

- 文档和错误提示中明确 `/tmp` 语义；
- workspace 文件在 pause/resume 后仍存在；
- 测试不再把 `/tmp` 作为跨调用契约。

### Step 6：补齐回归测试

**测试文件**

- `cute-tool/tests/test_user_sandbox_manager.py`
- `cute-tool/tests/test_e2b_sandbox_backend.py`
- `cute-tool/tests/test_bash_sandbox.py`
- `cute-tool/tests/test_sandbox_routes.py`

**必须覆盖**

1. 现有绑定 + paused：connect 原 ID，不 create。
2. 现有绑定 + 真 404：410，状态 `LOST`，不 create。
3. 现有绑定 + 网络错误：503，绑定保留。
4. 无绑定新 owner：允许首次 create。
5. 60 秒请求不降低 300/600 秒 floor。
6. connect 收到有效 timeout，且 readiness 前已续租。
7. readiness 一次 not-found 后，同 ID 重连成功，不产生新 ID。
8. `bash`、`code_execution`、`desktop_session/open` 都返回一致错误码。

**运行命令**

```powershell
& .venv\Scripts\python.exe -m pytest -q `
  tests/test_user_sandbox_manager.py `
  tests/test_e2b_sandbox_backend.py `
  tests/test_bash_sandbox.py `
  tests/test_sandbox_routes.py
```

### Step 7：真实 E2B 回归

使用测试 owner 和可丢弃的测试沙箱，不操作真实用户绑定：

1. 创建测试沙箱，记录 ID 和 `timeout_floor`；
2. 手动 `pause()`；
3. 调 `acquire()`，断言返回同一个 ID；
4. 用 `Sandbox.list()` 和 `e2b_user_sandbox` 断言没有新增替代沙箱；
5. 用 `GET /v2/sandboxes/{id}/logs` 检查日志中只有 pause/stop，没有意外的 create；
6. 测试结束后只清理测试 owner 的绑定，不清理真实用户数据。

**约束**

- 不打印 `E2B_API_KEY`；
- 不在真实用户 owner 上做破坏性验证；
- 不修改 `.env` 里的代理和 token。

### Step 8：提供人工恢复流程（不自动执行）

旧沙箱目前仍在 E2B，但业务绑定已指向新沙箱。恢复旧数据必须人工确认：

1. 备份新沙箱的 workspace；
2. 对比旧、新 workspace 的会话文件；
3. 确认保留策略后，再把该 owner 的 `e2b_user_sandbox.sandbox_id` 改回旧 ID，
   并把状态置为 paused；
4. 下一次 acquire 由代码 resume 旧沙箱；
5. 不自动合并两边 `/tmp`，也不承诺恢复已丢失的 tmpfs 内容。

该流程应另写成 runbook，不能放进默认自动恢复路径。

## 5. 验证方式

### 5.1 单元测试

- 运行 Step 6 的四个测试文件；
- 要求全部通过，新增用例直接对应 S1–S5；
- 不允许通过放宽断言掩盖 paused/LOST 差异。

### 5.2 真实 E2B 验证

- 使用测试 owner 完成“创建 → pause → acquire”；
- 记录 `Sandbox.get_info()` 的 `state`、`started_at`、`end_at`；
- 检查 `Sandbox.list()` 中沙箱数量和 ID 未增加；
- 检查 E2B `/v2/sandboxes/{id}/logs` 的生命周期事件；
- 检查 Cute 日志中没有 `[user_sandbox] create`。

### 5.3 文档检查

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1
```

通过标准：

- `failures: 0`
- `broken links: 0`
- `broken code anchors: 0`
- active plan 的 frontmatter warning 单独说明，不作为阻塞项。

### 5.4 手工验收

- 已有用户暂停后继续使用，sandbox ID 不变；
- 真正删除的测试沙箱返回 410，且没有自动创建；
- 短 bash 命令后 `timeout_floor` 仍不小于 300；
- `/tmp` 丢失时错误提示能引导到 workspace；
- API key 不出现在日志、文档和命令输出中。

## 6. 风险与回滚

| 风险 | 影响 | 处理 |
| --- | --- | --- |
| 增加 `get_info` 探测 | 每次错误路径多一次 API 调用 | 只在疑似 gone 时探测，正常路径不增加 |
| paused 判断错误 | 可能把暂停当丢失或反过来 | 以 `get_info` 状态和异常链为准，测试覆盖 |
| resume FS-only 快照 | 内存变量和 `/tmp` 丢失 | 明确 workspace 是持久契约；返回时提示 |
| 旧绑定数据冲突 | 旧/新 workspace 都有内容 | 只提供人工恢复，不自动合并 |
| 回滚后恢复自动创建 | 重新隐藏生命周期故障 | 回滚只回代码，不回滚数据库；先保留绑定 |

## 7. 文档影响

- 新增/更新：本计划；`docs/reference/e2b-user-sandbox-lifecycle-contract.md`；
  `docs/reference/cute-tool-sandbox-error-taxonomy.md`；`docs/reference/cute-tool-runtime-contracts.md`；
  `docs/e2b-user-sandbox-implementation-plan.md`；`docs/e2b-user-sandbox-tasks.md`。
- 是否需要更新能力地图：是。用户可见行为从“可能静默换沙箱”变为“同一绑定恢复或明确报错”，
  需要同步 `docs/product/feature-matrix.md`。
- 是否需要更新架构文档：是。需要更新 E2B 沙箱生命周期和工具错误处理链路。
- 是否需要更新参考文档：是。更新 E2B 生命周期契约、错误码、timeout floor 和 `/tmp` 文件契约。
- 是否需要写决策记录：暂不新增 ADR；本次是对既有“一用户一沙箱”契约的修正，不引入新架构方向。
- 是否需要更新 known-drift：是。若发现旧计划或旧错误文案仍描述自动重建，登记到
  `docs/architecture/known-drift.md`。
- 是否需要重跑 zread：否。没有新增模块或新文档体系，只更新当前契约。
- 验证人 / 日期：wwz / 实施完成后补真实验证日期。

## 8. 结论与遗留项

### 结论

本次问题不是 E2B 删除沙箱，而是“沙箱超时暂停 + 业务误判 not found + 自动创建新沙箱”的组合故障。
修复的核心不是继续加重试补丁，而是把绑定状态机、timeout 续租和 paused/missing 分类一次收紧。

### 遗留项

- 当前数据库仍可能把用户绑定到新沙箱，旧沙箱需要人工决定是否恢复。
- 旧沙箱 `/tmp` 副本可能已经因 filesystem-only pause 丢失；workspace 仍需单独核对。
- 真实 E2B 回归和文档检查要在实现完成后补证据。
- 本计划不自动执行数据合并，不自动回切用户绑定。

## 9. 实施结果（2026-12-02）

- 状态机已收紧：paused 先探测并原 ID 恢复；只有明确 404 / `SandboxNotFoundException` 才进入 `LOST`；网络/探测失败保留绑定并返回 503。
- `acquire()` 在 connect/create 前计算 `max(300, exec_timeout + 120, timeout_floor, E2B_TIMEOUT_SEC)`，并在 desktop/Jupyter readiness 之前续租。
- readiness 失败只允许同一 `sandbox_id` 重连一次；`reconnect_sandbox()` 不会调用 `create()`。
- `/bash`、`/code_execution`、`/desktop_session/open` 统一映射 410/503。
- 测试证据：`tests/test_user_sandbox_manager.py`、`tests/test_e2b_sandbox_backend.py`、`tests/test_bash_sandbox.py`、`tests/test_sandbox_routes.py`、`tests/test_desktop_session.py` 共 120 passed。
- 真实 E2B 回归（测试 owner）：创建 `iiequ7bv36hs2pz384vfv` → 手动 full pause → 再次 acquire，恢复同一 ID，`Sandbox.list()` 未出现替代沙箱；测试沙箱已清理。
- 文档已同步生命周期契约、错误分类、运行时契约、能力地图、已知漂移，并新增 `docs/guides/runbooks/e2b-sandbox-binding-recovery.md`。
- 仍未自动执行：真实用户从新沙箱回切旧沙箱。该操作需要先按 runbook 备份并选择保留哪份 workspace。
