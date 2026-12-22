# code_execution 瘦身与 E2B Bash 并发改造计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

给实现 Agent 使用。本计划合并两件事：

1. `code_execution` 入参瘦身：删掉 7 个参数、`input/`、`output/`、`__last_source__.py`，只留 `intent`、`source`、`workspaceFile`、`timeoutSeconds`。
2. E2B Bash 真并发：拆掉会话锁，同时修掉这套架构额外引入的同步问题（manifest 写坏、冲突误判失败、半截文件、旧文件覆盖远端、并发删除误判、timeout 被改短）。

## 一、已确认的设计前提

1. 同一个会话工作区直接并发，不给每次调用建独立目录、不做 overlay、不做 per-call sandbox。
2. 模型可以在工作区里任意路径读写。
3. 不要求每个产物严格绑定到某一次 Bash；绑错只算后台脏数据。
4. 只修这套架构额外引入的问题。本地 bash 也会遇到的竞争（两个命令写同一文件、边写边读）不修。
5. 最终状态不能是半截文件，也不能因为同步记账把成功命令判成失败。

## 二、总览

| # | 问题 | 最终决定 |
| --- | --- | --- |
| 1 | `code_execution` 入参冗余 | 修：只留 4 项 |
| 2 | `input/`、`output/` 目录约定 | 修：全部删除 |
| 3 | `__last_source__.py` 固定文件 | 修：不再落盘，`__file__` 用虚拟路径 |
| 4 | Bash 会话锁只等 5 秒、超时当失败 | 修：Bash 路径删除 `session_gate` |
| 5 | `code_execution` 共用 Jupyter context | 修：单独一把 context 锁，不阻塞 Bash |
| 6 | `save_manifest` 固定 `.tmp` 文件名 | 修：唯一临时文件 + 原子替换 |
| 7 | 同步冲突强行把 `exit_code` 改成 1 | 修：保留命令退出码，冲突只记 warning |
| 8 | 写写冲突导致本地留半截文件 | 修：远端赢 |
| 9 | manifest 不可用时全量回推覆盖远端 | 修：远端已有且不同则不上传 |
| 10 | 产物归属可能认领错 | 不改：接受后台脏数据 |
| 11 | register 模式 URL 指向活文件 | 不改：靠唯一文件名规避 |
| 12 | skills 全局库并发写回 | 不改：按决定忽略 |
| 13 | 并发时把别人的中间态误判成删除 | 修：多调用在跑时暂停删除传播，最后一个调用统一收尾 |
| 14 | 并发 acquire 把沙箱 timeout 改短 | 修：记录下限，只延长不缩短 |
| 15 | 并发行为不可见 | 加结构化日志 |
| 16 | E2B 命令能否并行 | 用户已实测确认可并行，不再设上线前门槛，只保留本地回归测试 |

## 三、code_execution 入参瘦身

### 3.1 入参变化

| 参数 | 处理 | 理由 |
| --- | --- | --- |
| `intent` | 保留 | 框架强制要求 |
| `source` | 保留 | 核心 |
| `workspaceFile` | 保留 | 核心，执行工作区已有脚本 |
| `timeoutSeconds` | 保留 | 长任务需要，默认 120 秒 |
| `inputs` | 删除 | 仅把 JSON 注入成 Python 变量，模型自己写赋值即可 |
| `fileNames` | 删除 | 只做 URL 下载落盘，模型自己 `urllib` 即可 |
| `files` | 删除 | 只做执行前写小文件，模型自己 `open()` 即可 |
| `importTier` | 删除 | 死参数，无任何代码读取 |
| `memoryBytes` | 删除 | 死参数，Java 侧已主动移除 |
| `resetWorkspace` | 删除 | 隐式删目录，并发下会误删兄弟调用 |
| `skills` | 删除 | 静态字面量自动识别，动态拼接改为工具描述禁止 |

### 3.2 删除的副作用（已确认可接受）

- `fileNames`：少了一条"Java 侧 SSRF 校验后再下载"的通道。模型自己在 Python 里下 URL 本来就可以，不算新开口子。
- `files`：内联文件不再在产物快照前写入。模型若在源码里写文件，会出现在本次 `producedFiles` 里，产物列表比以前多几条。功能正确。
- `skills`：动态拼 `f"skills/{name}/..."` 不再被推送。工具描述强制只用字面量；违反时报 `FileNotFoundError`，是可理解的普通错误。
- `inputs`：模型需要在源码里写变量，多几行代码，无功能损失。

### 3.3 背景依据

- `input/`、`output/` 是 `code_interpreter`（另一个端点）时代留下的目录约定。
- 权限策略本来就以整个工作区为读写根（`code_interpreter_policy.py:234-235`）。
- 产物采集扫的是整个工作区（`python_sandbox_runner.py:88`、`e2b_sandbox_backend.py:193`），不是只扫 `output/`。
- 因此 `input/`、`output/` 不是能力边界，删掉不影响功能。

### 3.4 为什么保留 `workspaceFile`

- 它是 `source` 的替代：传工作区里已有的 `.py` 路径，工具读取并执行。
- 省 token：脚本已经用 `workspace_write` 写好，反复调试时不用每次重发整段源码。
- `__file__` 是真实的文件路径，`Path(__file__).parent` 和同目录 `import` 都能工作。
- 代价只是一个很薄的分支，已有测试覆盖，保留。

## 四、input / output / __last_source__.py

### 4.1 删除 `input/`、`output/`

- `code_execution` 不再创建这两个目录，也不再有任何固定输入输出契约。
- 模型想写哪里就写哪里，相对路径直接落在工作区根。
- `build_output_path()` 保留，但指向工作区根，内部仍 `mkdir` 父目录，老脚本不炸。

### 4.2 删除 `__last_source__.py`

现状：它只被写、不被读。执行走内存里的 `source` 字符串（`python_sandbox_runner.py:229-235`），`__file__` 只是个字符串变量，不需要文件真实存在。

改法：

- `source_file` 改为 `workspace / "__code_execution__.py"`，只作为 `ast.parse` 的 filename 和 `__file__` 的值，不落盘。
- `workspaceFile` 模式仍使用真实文件路径，行为不变。

唯一负面影响：代码里 `Path(__file__).read_text()` 会拿到一个不存在的路径。这个代价明确接受——现在并发时它会读到另一个调用的源码，删掉反而更安全。

### 4.3 要保留的兼容代码

- `python_sandbox_runner.py:63` 的 `_EXCLUDED_FILE_NAMES`、`e2b_session_sync.py:47` 的 `_SKIP_FILE_NAMES` 先保留，用于兼容老会话里残留的 `__last_source__.py`；确认没有存量文件后再删。
- `python_sandbox_runner.py:62` 的 `_EXCLUDED_TOP_DIRS = {"input"}` 也保留：老会话里已有的 `input/` 不会被当成新产物；新会话不再创建它。
- `python_sandbox_executor.py` 的 `source_file` 透传保留，`workspaceFile` 模式依赖它。
- `e2b_sandbox_backend.py:677-688` 的 `_resolve_remote_source_file` 保留；传虚拟路径时只是映射到一个不存在的远端文件，不影响执行。

## 五、Bash 真并发

### 5.1 删除会话锁

- `cute-tool/cute_tool/tool/bash_sandbox.py:482` 删除 `with manager.session_gate(owner, sid):`，缩进调整。
- `manager.acquire` / `manager.release` 保留：`acquire` 在 owner 锁内把 `in_flight` 加 1（`user_sandbox_manager.py:258`），`release` 减到 0 才安排 pause（`:299-326`），所以一条命令结束不会 pause 还有命令在跑的沙箱。
- `run_bash_sandbox` 已把 E2B 执行放进 `asyncio.to_thread`（`bash_sandbox.py:118`），删除锁后同一会话多个 bash 真正并行。
- `bash_sandbox.py:150` 的 `except SessionBusyError` 保留：gate 不再触发它，但 `acquire` 异常路径仍可能抛，且保留分支成本为零。

### 5.2 不做的事

- 不加工作区级大锁。
- 不做 per-call 目录。
- 不限制并发数（可选：担心 E2B CPU/内存可加 per-sandbox 上限 4，非必需）。

### 5.3 会话并发计数

现有 `user_sandbox_manager.py` 的 `in_flight` 是按 owner 记的，存在 `e2b_user_sandbox` 表，只回答“这个沙箱还有没有人在用”。一个 owner 的沙箱可能同时跑多个会话，所以它不能用来判断“这个工作区还有没有并发调用”。

新增一个按 `(owner, session)` 的计数，放在内存里：

```python
self._session_inflight: dict[tuple[str, str], int] = {}
self._session_lock = threading.Lock()
```

维护方式：

1. 调用开始前 `enter_session(owner, session)`：计数 +1。
2. 调用结束后 `leave_session(owner, session)`：计数 -1。
3. 只有把计数减到 0 的那个调用，才是“最后一个”，由它负责收尾。
4. 计数归零后删除字典 key，避免越积越大。
5. 进程崩溃时字典随进程消失，重启归零，不会留下永远减不掉的脏计数。下一次调用正常开始，结束时自己收尾。

为什么用内存而不是数据库：沙箱服务固定 `workers=1`（`start-split.sh`），内存字典足够；数据库反而需要处理崩溃残留。

计数和收尾锁必须原子配合，否则会出现"刚减到 0、还没开始收尾，新调用就插进来"的竞态。manager 不知道 workspace 和 sandbox，所以用回调把收尾动作传进去：

```python
def enter_session(self, owner: str, session: str) -> None:
    key = (owner, session)
    with self._settle_lock(key):          # 收尾进行中，新调用在这里等
        with self._session_lock:
            self._session_inflight[key] = self._session_inflight.get(key, 0) + 1

def leave_session(self, owner: str, session: str, on_last=None) -> bool:
    key = (owner, session)
    with self._settle_lock(key):          # 整个"减到 0 + 收尾"都在锁内
        with self._session_lock:
            remaining = self._session_inflight.get(key, 1) - 1
            if remaining > 0:
                self._session_inflight[key] = remaining
                return False
            self._session_inflight.pop(key, None)
        if on_last is not None:
            try:
                on_last()                 # 最终 reconcile(deletion_sync=True)
            except Exception as exc:      # 只记日志，绝不影响命令结果
                logger.warning("[workspace_sync] event=settle_failed err={}", exc)
        return True
```

调用方（`_exec_e2b`）：

```python
manager.enter_session(owner, sid)
try:
    ...
finally:
    manager.leave_session(owner, sid, on_last=lambda: _final_reconcile(owner, sid))
```

为什么这样是安全的：`leave_session` 在 `settle_lock` 内把计数减到 0 并直接完成收尾，中间没有释放锁的窗口。新调用进 `enter_session` 会卡在同一把 `settle_lock` 上，一行用户代码都还没跑，所以收尾看到的一定是稳定工作区。锁顺序固定为 `settle_lock → _session_lock`，不要反向嵌套。

收尾 reconcile 的异常必须吞掉：只写日志和 `workspaceSync.warnings`，绝不改 `exit_code`、不把已经成功的命令变成失败。它是补记删除，不是命令的一部分。

### 5.4 删除传播延后

删除同步原本假设“manifest 是本地和远端的一致快照”。并发下，文件“暂时不在”不等于“被删了”：

1. 账本里 `reports/report.csv` 两边都有。
2. A 正在远端重新生成它，写的过程中有一瞬间文件不存在（临时文件改名）。
3. B 的同步在这个瞬间拍快照，发现远端没有 `report.csv`，但账本说应该有 → 判断“远端删了它” → 删掉本地。
4. 反方向同样成立：A 刚把新文件拉回本地，B 用旧账本判断“本地删了它” → 去删远端，把 A 刚生成的文件删掉。

方案：

- `reconcile()` 和 `apply_remote_changes()` 增加 `deletion_sync: bool = True` 参数；实现上是 `SyncResult(deletion_sync_enabled=deletion_sync and _deletion_sync_enabled())`，复用现成的 `result.deletion_sync_enabled` 三个判断点（`e2b_session_sync.py:821`、`:950`、`:993`），不用在每条分支里再加参数。
- 会话独占（进入时 `in_flight == 1`）时，`reconcile()` / `apply_remote_changes()` 直接传 `deletion_sync=True`：串行场景不牺牲 `deletedLocal` / `deletedRemote` 上报。
- 并发场景（`in_flight > 1`）传 `deletion_sync=False`：不做远端删除、不做本地删除传播，并保留账本里"消失项"，留给收尾判断。
- 最后一个调用（`leave_session` 减到 0）在收尾锁内再跑一次 `reconcile(deletion_sync=True)`，用新鲜快照统一判断一次删除。
- 收尾锁保证最终 reconcile 期间不会有新调用插进来；锁只包住一次同步，不包住命令执行。

效果：删除只基于稳定状态判断，不会把另一个调用的中间态当成删除意图。

### 5.5 沙箱 timeout 只延长不缩短

现状：每次 `acquire` 都调用 `set_e2b_sandbox_timeout(max(300, exec_timeout + 120))`。

问题：A 用 600 秒启动，B 用 60 秒启动，B 会把沙箱 timeout 改回 300 秒，A 跑到一半被杀。

改法：

- `e2b_user_sandbox` 表增加 `timeout_floor` 字段。
- `acquire` 时比较：新值大于当前 floor 才调用 `set_timeout`，并更新 floor；新值更小则跳过。
- 沙箱重建（generation 变化）时把 floor 清零。

实现细节：不要改 `_upsert()` 的签名（它有 8 处调用）。在 `user_sandbox_manager.py` 加两个小方法，直接读写这一列：

```python
def _timeout_floor(self, owner: str) -> int:
    row = self._load(owner)
    return int(row["timeout_floor"] or 0) if row else 0

def _set_timeout_floor(self, owner: str, value: int | None) -> None:
    # UPDATE e2b_user_sandbox SET timeout_floor = ?, updated_at = ? WHERE owner_key = ?
```

`acquire` 全程在 owner 锁内，读-比较-写不会和另一个 `acquire` 交叉。`update_timeout=False` 的调用（`desktop_session.py:50`）不受影响。

分支要覆盖完整：

- 新建沙箱：`_create(timeout_sec)` 之后直接把 floor 写成这次的 timeout。
- 复用沙箱：`target > floor` 才 `set_timeout` 并更新 floor；否则跳过。
- 重建沙箱（`generation += 1`、`sandbox_id = ""` 的分支，`:200-201`、`:234-235`）：先把 floor 清空，再按新建处理。

### 5.6 结构化日志

只加下面几个事件，用 loguru 打 key=value：

```
[workspace_concurrency] event=enter owner=u session=s in_flight=2
[workspace_concurrency] event=leave owner=u session=s in_flight=0 last=true
[workspace_sync] event=conflict path=reports/report.xlsx winner=remote
[workspace_sync] event=manifest_rebuilt reason=unusable
[workspace_sync] event=settle_failed err=...
```

用途：并发出问题时，能判断是“两个调用重叠”“远端赢覆盖了本地”，还是“manifest 重建导致多传”。它不是监控系统，不影响正确性。

## 六、code_execution 的 context 锁

### 6.1 为什么不能完全放开

同一会话的 `code_execution` 共用一个 Jupyter context（`e2b_sandbox_backend.py:347-391`）。E2B 内核本身一次只执行一个 cell，所以它天然串行；但没有工具层锁时，两个调用可能同时进入 context 创建/重建流程，互相覆盖 context 记录、互相打断。

### 6.2 方案

- Bash 不使用会话锁。
- 给 `code_execution` 单独一把 `(owner, session)` 的 context 锁，只包住 `executor.execute` 和结果收集，不包住 Bash。
- 把 `user_sandbox_manager.py` 的 `session_gate` 改造成 `context_gate(owner, session)`（同一实现，锁表独立）。唯一加锁点是 `e2b_sandbox_backend.py:120`，`bash_sandbox.py` 不再使用。

**只在 `e2b_sandbox_backend.py:120` 这一处加锁。** `threading.Lock` 不可重入，如果 `direct_code_execution.py` 外面再包一层同一把锁，同一个调用会自己把自己锁死。`direct_code_execution.py` 只负责把结果里的同步状态翻译成 warning，不再加锁。

### 6.3 最终行为

- 不同会话之间：并行。
- 同一会话 Bash vs Bash：并行。
- 同一会话 code_execution vs code_execution：排队（E2B 内核限制 + 工具层锁）。
- 同一会话 Bash vs code_execution：并行，互不阻塞。

### 6.4 替代方案（不推荐）

完全不锁也能跑，但必须接受：两个调用同时首次执行时可能各建一个 context，变量不共享；context 重启可能打断另一个 cell；工具描述里不能再承诺"跨调用保留变量"可靠。

## 七、同步层加固

### 7.1 manifest 原子写

文件：`cute-tool/cute_tool/tool/e2b_session_sync.py:238-264`

现状：固定写 `.cute/e2b-sync.json.tmp`，两个并发调用同时截断同一个临时文件，可能写坏 JSON。写坏后 `load_sync_state` 判定不可用，`reconcile` 清空基线并全量推回远端（`:703-707`、`:1019-1037`），可能覆盖远端新文件。

改法：

```python
fd, temp_name = tempfile.mkstemp(
    prefix=f".{path.name}.", suffix=".tmp", dir=str(path.parent)
)
try:
    with os.fdopen(fd, "w", encoding="utf-8") as handle:
        json.dump(payload, handle, ensure_ascii=True, indent=2)
    os.replace(temp_name, path)
finally:
    if os.path.exists(temp_name):
        os.unlink(temp_name)
```

- Windows 下 `os.replace` 可能因别的线程正在读而 `PermissionError`，加 3~5 次、每次 10ms 的重试。
- 不追求共享 manifest 强一致：并发下最后一个写入者赢，最坏是多传一次、多下一次、多报一次冲突。把它当缓存。
- 不要在 `save_manifest` 外面加长锁；锁住整个 reconcile→apply 等于把命令串行。

### 7.2 冲突不再判失败

改动点：

- `bash_sandbox.py:162-168`：删除 `exit_code = 1 if exit_code == 0`。
- `bash_sandbox.py:555-559`、`:563`：同样删除对 `exit_code` 的改写。
- `direct_code_execution.py:201-206`：同步状态不是 `ok` 时，不要把整个 `status` 改成 `error`；改成把错误码写进 `workspaceSync.warnings` 或新字段。

效果：命令成功就是成功，模型不会因为记账冲突重跑脚本、重复执行副作用。

注意 `ToolObservationFormatter.java:1557-1589` 只有在 `workspaceSync.status != "ok"` 或 `conflicts` 非空时才输出 warning。所以有 warning 时要把 `workspaceSync.status` 写成 `"conflict"`，但命令 `exit_code` 和工具成功状态保持不变；否则模型和 UI 看不到这条 warning。

具体落点：`e2b_session_sync.py:137-154` 的 `to_workspace_sync()` 现在是 `status = "conflict" if self.conflicts else "ok"`，改成 `"conflict" if (self.conflicts or self.warnings) else "ok"`。`errorCode` 仍然只在 `conflicts` 非空时附加，纯 warning 不带错误码，避免被下游当成失败。

### 7.3 写写冲突远端赢

文件：`cute-tool/cute_tool/tool/e2b_session_sync.py:759-789`

问题场景：

- A 在远端写 `report.xlsx`，写到一半。
- B 的 reconcile 把远端当前内容（半截）拉回本地。
- A 写完，准备拉回完整版，发现本地也变了，判冲突，不拉。
- 结果：本地永远留着半截文件。

改法：

- 远端和本地都变了：**远端赢**，下载远端完整文件覆盖本地，记 warning，不判失败。
- 远端删除、本地修改：保留本地文件，记 warning。
- 本地删除、远端修改：保留删除，跳过下载，记 warning。

代价：并发期间 `workspace_write` 改了同一路径，会被远端覆盖。属于"两个写者同一文件"，已确认可接受。
warning 里要带上被覆盖的本地路径、大小、哈希，方便事后判断丢了什么。

### 7.4 manifest 不可用时不全量回推

文件：`cute-tool/cute_tool/tool/e2b_session_sync.py:1010-1052`

现状：`state.local` 为空时，`_push_local_changes` 把所有本地文件都当新文件上传，不检查远端是否已有更新版本。manifest 丢了就可能用本地旧文件盖掉远端新文件。

改法：

- `rel in remote` 且 `rel not in state.local`：比较内容；不同则不上传，记 warning，保留远端。
- 远端没有该文件时才上传。
- 目的：manifest 因版本变化或异常被判不可用，也不会用本地旧文件覆盖远端新文件。

## 八、明确不改的项

### 8.1 产物归属

- `BashTool.java:229`、`:267-269` 会把产物注册到当前 `toolCallId`；并发时两个调用可能认领同一个文件。
- UI 目前不按 Bash 卡片展示产物，用户看不到。
- 结果是后台脏数据，不影响命令结果。
- 可选（不做）：按路径 + 内容哈希去重。

### 8.2 register 指针

- 默认 `local-file-mode: register`，URL 指向工作区活文件；同名文件被后来者覆盖后，旧记录返回新内容。
- 已确认：模型用唯一文件名规避。
- 如果以后要修：`get_file_id(request_id, file_name)` 加入内容哈希，或 register 时复制快照。

### 8.3 skills 全局库

- 全局库并发写回：不改。
- local 后端 `workspace/skills` 视图拆除（`bash_sandbox.py:158-160`、`:318`）：这是 local 后端并发才有的问题。本次只开 E2B 并发，不在范围；若以后开 local 并发，单独修。

### 8.4 SSRF 校验

- `fileNames` 是唯一一条 Java 侧 URL 校验通道，删除后不再有这层校验。
- 已确认：E2B 沙箱是消耗品，没有出口限制；模型在代码里请求任意地址可以接受。
- 因此不补网络层 allowlist，也不为了 SSRF 保留 `fileNames`。

### 8.5 旧会话残留

- 老会话里的 `input/`、`output/`、`__last_source__.py` 不做迁移、不主动删除。
- 现有同步/采集的排除规则保留，避免把残留文件当产物或同步对象。

## 九、具体改动点（按文件）

### 9.1 Java 侧 schema

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/common/CodeExecutionTool.java`

- `toParams()`（`:67-111`）删除 `inputs`、`fileNames`、`files`、`importTier`、`resetWorkspace`、`skills` 六个 `properties.put(...)`。
- `execute()`（`:134-169`）删除 `request.put("fileNames", ...)`、`skills` 分支；`request` 仍从 `params` 拷贝，未知字段由 Python 侧忽略。
- 删除 `validateFileNames`（`:263-281`）。
- `description()`（`:44-64`）删除 `fileNames` 相关句子；`skills` 说明改成"必须写 `skills/<name>/` 字面量，禁止动态拼接路径"。

### 9.2 Python 请求模型

文件：`cute-tool/cute_tool/model/protocal.py`

- `CodeExecutionRequest`（`:63-91`）删除 `inputs`、`file_names`、`files`、`import_tier`、`reset_workspace`、`skills`、`memory_bytes`。
- 保留 `source`、`workspace_file`、`timeout_seconds`、`workspace_root`、`owner_key`、`session_id`、`permission_profile`、`skill_library_root`、`disabled_skill_names`。
- Pydantic 默认 `extra="ignore"`，老客户端继续传被删字段不会报错。

### 9.3 执行入口

文件：`cute-tool/cute_tool/tool/direct_code_execution.py`

- `execute_code()` 开头（`:51-58`）：
  - 删除 `if request.reset_workspace: _reset_code_execution_dirs(workspace)`。
  - 删除 `input_dir` / `output_dir` 的 `mkdir`。
  - `output_dir` 改为 `workspace` 本身（继续传给 `build_permission_policy`，保住 `build_output_path()`）。
  - 删除 `_stage_inline_files(workspace, request.files)`。
- `:118-131` 整段 `download_all_files_in_path(...)` 及其结果过滤删除；`build_permission_policy` 的 `input_files` 传 `[]`。
- `:95-100` 的 `request.skills` 改为不传（`resolve_skill_names` 仍会扫源码字面量）。
- 删除 `_reset_code_execution_dirs`（`:345-353`）与 `_stage_inline_files`（`:366-380`）。
- 删除 `download_all_files_in_path` 的 import（`:26`）。
- `source_file` 改为 `workspace / "__code_execution__.py"`，不写盘。

### 9.4 执行器与 runner 的目录创建

文件：`cute-tool/cute_tool/tool/python_sandbox_runner.py`

- `:195-197` 删除 `output_dir.mkdir(...)`；`output_dir` 仍从 policy 读取，只是不再预创建。

文件：`cute-tool/cute_tool/tool/python_sandbox_executor.py`

- `:204-205` 删除本地执行器的 `output_dir.mkdir(...)`；`cwd_dir.mkdir(...)` 保留。

文件：`cute-tool/cute_tool/tool/e2b_sandbox_backend.py`

- `:640-642` 删除 `Path(output_dir).mkdir(...)` 与 `Path(workspace_root, "input").mkdir(...)`；保留 `Path(workspace_root).mkdir(...)`。
- `build_output_path()`（`:593-596`）保留，父目录 `mkdir` 仍在，指向工作区根。

### 9.5 Bash 与 context 锁

文件：`cute-tool/cute_tool/tool/bash_sandbox.py`

- `:482` 删除 `session_gate`。
- `:162-168`、`:555-559`、`:563` 删除对 `exit_code` 的改写。
- `_exec_e2b` 开头 `manager.enter_session(owner, sid)`，`finally` 里 `leave_session(owner, sid, on_last=...)`；`on_last` 里跑一次 `reconcile(deletion_sync=True)`。
- 收尾顺序：先 `leave_session(on_last=...)`，再 `manager.release(owner)`（现在的 `:611-612`）。反过来的话，最后一个调用已经放掉 lease，收尾还得再连一次沙箱。
- 常规路径 `:496` 的 `reconcile()` 和 `:550` 的 `apply_remote_changes()` 传 `deletion_sync = (in_flight <= 1)`：独占时就地判断删除，并发时延后到收尾。
- `:555-559`、`:560-566` 两个分支删掉 `exit_code` 改写；`applied.conflicts` 改成只并入 `sync_result_out.warnings`。

文件：`cute-tool/cute_tool/tool/user_sandbox_manager.py`

- `session_gate` 改造成 `context_gate(owner_key, session_id)`：同一份实现，锁表独立（`_context_locks`）。只被 `code_execution` 调用，Bash 不再调用。
- `context_gate` 默认一直等待（不设 5 秒上限）。同一会话的 code_execution 本来就该排队，不该排队 5 秒就报 `SANDBOX_SESSION_BUSY`；跑飞的长任务由 E2B 自己的 timeout 兜底。
- `SessionBusyError` 类保留：`context_gate` 显式传超时、或 `acquire` 遇到异常状态时仍可能抛。
- 新增会话计数：
  - `_session_inflight: dict[tuple[str, str], int]`
  - `_session_lock: threading.Lock`
  - `_settle_locks: dict[tuple[str, str], threading.Lock]`（`_meta_lock` 保护懒创建；不回收，避免等待者拿到旧锁）
  - `enter_session(owner, session)` / `leave_session(owner, session, on_last=None) -> bool`
  - 收尾动作通过 `on_last` 回调传入，在 `_settle_lock` 内执行；细节见 5.3
- `e2b_user_sandbox` 表新增 `timeout_floor` 字段；`acquire` 只在新的 timeout 更大时调用 `set_timeout`，沙箱重建时清零。
- 结构化日志（见 5.6）：`workspace_concurrency` 的 `enter` / `leave`，`workspace_sync` 的 `conflict` / `manifest_rebuilt` / `settle_failed`。

文件：`cute-tool/cute_tool/tool/e2b_sandbox_backend.py`

- `:120` 的 `session_gate` 换成 `context_gate`。
- `execute()` 外层加 `enter_session` / `leave_session`，与 Bash 共用同一套会话计数。
- `:136` 的 `reconcile()` 与 `:193` 的 `apply_remote_changes()` 传 `deletion_sync = (in_flight <= 1)`；若已经就地做过删除同步，收尾 `on_last` 直接跳过，避免重复快照。
- `:212-217` 现在是"有 conflicts 就抛 `WorkspaceSyncError`"。改成"有 warning 只记录、不抛"；`conflicts` 在远端赢策略下应该基本不再产生，保留这个分支作为兜底。

文件：`cute-tool/cute_tool/tool/direct_code_execution.py`

- **不加锁**。context 锁只在 `e2b_sandbox_backend.py:120` 加一次；这里再包一层会自锁（`threading.Lock` 不可重入）。
- `:201-206` 不再因同步状态把 `status` 改成 `error`。
- `workspaceSync.status` 由 `e2b_session_sync.py` 的 `to_workspace_sync()` 统一置为 `"conflict"`（见 7.2），这里不做二次改写。

### 9.6 同步层

文件：`cute-tool/cute_tool/tool/e2b_session_sync.py`

- `:238-264` `save_manifest` 改唯一临时文件 + `os.replace` + Windows 重试。
- `:759-789` 写写冲突改远端赢；删除/修改两种按本地意图保留。
- `:1010-1052` `_push_local_changes` 增加"远端已有且不同则跳过"。
- `reconcile()`、`apply_remote_changes()` 增加 `deletion_sync: bool = True` 参数，落成 `SyncResult(deletion_sync_enabled=deletion_sync and _deletion_sync_enabled())`。现有 `:821`、`:950`、`:993` 三处已经读 `result.deletion_sync_enabled`，不用再改内部函数签名。
- `deletion_sync=False` 时，远端删除与本地删除传播都只进 `ignored_deletes`，不真正删。
- 写写冲突覆盖本地时，把被覆盖的本地路径、大小、哈希写入 `result.warnings`。

### 9.7 文档更新

- `runtime/skills/data-analysis/SKILL.md:27`：删除"动态拼路径时传 `skills:`"的说明，改成"必须写 `skills/<name>/` 字面量，禁止动态拼接"。
- 扫描其余 `runtime/skills/**/*.md` 和脚本，确认没有其它依赖 `skills:` 参数或动态拼 skill 路径的说明。

## 十、测试更新

### 10.1 要改的现有测试

- `cute-tool/tests/test_direct_code_execution.py`
  - `:84-101` 去掉 `inputs={"inputs_value": 21}`，改成源码里直接写变量。
  - `:466-503` 整条 `fileNames` 越界用例删除。
- `cute-tool/tests/test_python_sandbox_executor.py:145` 去掉对 `__last_source__.py` 的依赖。
- `cute-tool/tests/test_e2b_session_sync.py:48-59` 调整 `__last_source__.py` 相关断言。
- `cute-tool/tests/test_user_sandbox_manager.py`：`acquire` 的 timeout 断言改成"只延长不缩短"（第一次设置、第二次更小值跳过）。
- `cute-tool/tests/test_user_sandbox_manager.py:399`、`:500`：`session_gate` 改名为 `context_gate`；`test_session_gate_times_out_instead_of_waiting_forever` 改成"默认一直等待，显式传超时才抛 `SessionBusyError`"。
- `cute-tool/tests/test_bash_sandbox.py:243` `test_session_busy_error_returns_clear_command_result`：Bash 不再经过 gate，这个用例改为验证"`acquire` 抛 busy 时仍返回明确结果"，并删掉"由 gate 触发"的注释语义。
- `Cute-agent-domain/src/test/java/org/wwz/ai/domain/agent/runtime/tool/common/CodeExecutionToolValidationTest.java`
  - 删除 `acceptsWorkspaceRelativeAndPublicUrls`、`rejectsInternalUrls`、`rejectsAbsolutePathsOutsideWorkspace`、`assertFileNamesRejected`。
  - 保留 `rejectsWorkspaceFileTraversal`。
- `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/CodeExecutionToolSchemaTest.java`：补一条"只暴露 4 个参数"的断言（现有用例只断言包含 intent/source/workspaceFile）。
- `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/WorkBuddyToolPreflightCli.java:181`、`:185` 删除 `"importTier", "extended"`。

### 10.2 要新增的测试

编号供第十一节、第十四节引用。

A. code_execution 瘦身

| 编号 | 用例 | 断言 |
| --- | --- | --- |
| T1 | `test_should_not_create_input_or_output_dirs` | 执行只写 `result.txt` 的源码后，工作区没有 `input/`、`output/`，`producedFiles` 含 `result.txt` |
| T2 | `test_should_not_write_last_source_file` | 执行后没有 `__last_source__.py`，也没有 `__code_execution__.py` |
| T3 | `test_workspace_file_mode_unchanged` | 传 `workspaceFile` 仍能执行，`__file__` 是真实路径 |

B. Bash 并发

| 编号 | 用例 | 断言 |
| --- | --- | --- |
| T4 | `test_bash_calls_run_concurrently_in_same_session` | 同一 owner/session 两个 `sleep 3` 同时启动，总耗时 < 5s，都成功，`in_flight` 归零，沙箱未被 pause |
| T5 | `test_bash_not_blocked_by_code_execution` | 一个 Bash + 一个 code_execution 并发，Bash 不被 context 锁挡住 |
| T6 | `test_session_counter_last_flag` | 两个调用重叠时第一个 `leave_session` 返回 `False` 且不触发 `on_last`，第二个返回 `True` 且恰好触发一次；计数归零后 key 被删除 |

C. 删除传播

| 编号 | 用例 | 断言 |
| --- | --- | --- |
| T7 | `test_concurrent_call_skips_deletion_sync` | 命令执行期间的 `reconcile` / `apply_remote_changes` 用 `deletion_sync=False`，本地与远端都不删，只记 `ignored_deletes` |
| T8 | `test_last_call_settles_deletions` | 最后一个调用收尾时用 `deletion_sync=True` 跑一次，真正被删的文件此时才传播 |
| T9 | `test_settle_lock_blocks_new_calls` | `on_last` 收尾期间新调用的 `enter_session` 阻塞，收尾结束后正常进入；`on_last` 抛异常不影响 `leave_session` 返回 |

D. 同步层

| 编号 | 用例 | 断言 |
| --- | --- | --- |
| T10 | `test_manifest_survives_concurrent_writes` | 两线程同写不同内容，最终 JSON 可解析，且不残留 `.tmp` |
| T11 | `test_sync_conflict_keeps_exit_code` | `exit 0` + 冲突，`exit_code` 仍为 0，`workspaceSync.status == "conflict"`，`warnings` 非空 |
| T12 | `test_write_conflict_prefers_remote` | 远端写写冲突后本地是远端完整内容，不是半截；warning 带路径、大小、哈希 |
| T13 | `test_missing_manifest_does_not_overwrite_remote` | manifest 不可用 + 远端同名不同内容，不上传覆盖 |

E. timeout

| 编号 | 用例 | 断言 |
| --- | --- | --- |
| T14 | `test_acquire_only_extends_timeout` | 先 600 再 60，第二次不调用 `set_timeout`；沙箱重建后 floor 清零，可以重新设置 |

## 十一、实施步骤

按依赖顺序做，每步单独验证、单独提交，出问题可以只回滚一步。

### 第一步：code_execution schema 与请求模型

改 `CodeExecutionTool.java`、`protocal.py`，同步改 `CodeExecutionToolValidationTest.java`、`CodeExecutionToolSchemaTest.java`、`WorkBuddyToolPreflightCli.java`。

验证：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent"
.\mvnw.cmd -q -pl Cute-agent-domain -am test -Dtest="CodeExecutionToolValidationTest,CodeExecutionToolSchemaTest"
```

期望：schema 只剩 4 个参数，`rejectsWorkspaceFileTraversal` 通过。

### 第二步：code_execution 执行入口与目录

改 `direct_code_execution.py`、`python_sandbox_runner.py`、`python_sandbox_executor.py`、`e2b_sandbox_backend.py`。

验证：

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\cute-tool"
python -m pytest tests/test_direct_code_execution.py tests/test_python_sandbox_executor.py -q
```

期望：全部通过；执行后工作区不出现 `input/`、`output/`、`__last_source__.py`。

### 第三步：Bash 去锁 + 会话计数 + context 锁 + timeout floor + 日志

改 `bash_sandbox.py`、`user_sandbox_manager.py`、`e2b_sandbox_backend.py`、`direct_code_execution.py`。覆盖 T4、T5、T6、T14。

- Bash 侧拆除 `session_gate` 调用；`session_gate` 改造成 `context_gate`，只给 code_execution 用。
- 新增 `_session_inflight` / `_session_lock` / `enter_session` / `leave_session(on_last=...)`。
- `e2b_user_sandbox` 加 `timeout_floor`，只延长不缩短；沙箱重建清零。
- 打 `enter` / `leave`(+`last`) 结构化日志。

验证：

```powershell
python -m pytest tests/test_bash_sandbox.py tests/test_user_sandbox_manager.py tests/test_e2b_sandbox_backend.py -q
```

期望：并发用例通过，不再出现 `SANDBOX_SESSION_BUSY`；同一会话 code_execution 仍排队。

### 第四步：同步层加固

改 `e2b_session_sync.py`、`bash_sandbox.py`、`direct_code_execution.py`。覆盖 T7~T13。

- manifest 改唯一临时文件 + `os.replace` + Windows 重试。
- 冲突不改 `exit_code`；有 warning 时把 `workspaceSync.status` 写成 `"conflict"`。
- 写写冲突远端赢；另外两种按本地意图保留。
- `deletion_sync` 参数落地（与环境变量 `E2B_WORKSPACE_DELETE_SYNC_ENABLED` 取"与"）。
- `_push_local_changes` 增加"远端已有且不同则跳过"。

验证：

```powershell
python -m pytest tests/test_workspace_mirror.py tests/test_e2b_session_sync.py tests/test_bash_sandbox.py tests/test_direct_code_execution.py -q
```

### 第五步：skill 文档

改 `runtime/skills/data-analysis/SKILL.md:27`，再用 `rg -n "skills:" runtime/skills` 全量扫一遍，确认没有其它地方依赖 `skills` 参数或动态拼路径。

验证：`rg -n "skills:\s*\[" runtime/skills` 无结果。

### 第六步：全量回归

```powershell
cd "D:\Java Code\ai-agent\Cute-agent\cute-tool"
python -m pytest tests -q
cd "D:\Java Code\ai-agent\Cute-agent"
.\mvnw.cmd -q -pl Cute-agent-domain,Cute-agent-app -am test
```

期望：无新增失败；`code_interpreter` 相关用例（`test_code_interpreter_permissions.py`、`test_python_sandbox_executor.py`）仍通过，它们依赖 `build_output_path()`，本次保留。

## 十二、风险与回滚

| 风险 | 影响 | 处置 |
| --- | --- | --- |
| 老脚本硬编码 `Path("output/x")` 且未 mkdir | `FileNotFoundError` | 工具描述要求相对路径；如需兼容可在 `build_output_path()` 内部 mkdir |
| 代码读 `Path(__file__)` | 路径不存在 | 明确接受；比并发下读到别人的源码更安全 |
| 模型动态拼 skill 路径 | 运行时报找不到文件 | 工具描述强制字面量 |
| 老客户端继续传被删字段 | 无影响 | Pydantic `extra="ignore"` |
| 产物列表变多 | 仅展示层变吵 | 可接受 |
| 共享 manifest 最后写者赢 | 多传/多下、偶发重复冲突告警 | 接受，manifest 当缓存 |
| 写写冲突远端赢 | 并发 `workspace_write` 同一路径被覆盖 | 属于"两个写者同一文件"，接受 |
| 删除传播延后到最终收尾 | 本次对话中途删掉的文件，要等最后一个调用结束才同步掉 | 接受；一轮对话结束前一定会收尾 |
| 收尾锁短暂阻塞新调用 | 新调用多等一次 reconcile | 只包一次同步、不包命令，毫秒到秒级 |
| 收尾 `reconcile` 期间 `on_last` 抛异常 | 删除没补上 | 只记 `settle_failed` 日志，命令结果不受影响；下一次调用会再收尾 |
| 会话计数只在内存 | 进程重启后归零 | 安全方向：最多漏一次收尾，下一次调用自己收尾 |
| `timeout_floor` 只增不减 | 沙箱可能比实际需要活得久 | 沙箱重建时清零；到期仍由 E2B 自己回收 |
| 有告警时 `workspaceSync.status="conflict"` | 模型会看到 `workspace_sync: conflict` | 有意为之：让告警可见，但工具仍算成功 |
| code_execution 仍有独立锁 | 同一会话 code_execution 不并行 | 明确决定：保护 Jupyter 状态；Bash 不受影响 |

回滚：分步小改，按提交逐个 `git revert`。manifest 文件格式不变；`timeout_floor` 走 `PRAGMA table_info` 判断后 `ALTER TABLE`，回滚后多一列无害，不需要数据迁移。

## 十三、可选清理（不在本次范围）

- `e2b_session_sync.py:759-764`、`:814-819` 的 `input/` 只推不拉分支，删除 `input/` 后成为死代码。留着无害；清理会改变"模型自己创建 `input/` 时的同步行为"，建议单独评估。
- `bash_sandbox.py:636` 的 `skip_top={SKILLS_DIR, "input"}` 同理。
- `code_interpreter_policy.py` 的 `input_file_paths` 分支在 `code_execution` 路径下会一直为空，但 `code_interpreter` 仍在用，不能删。
- `_SKIP_FILE_NAMES`、`_EXCLUDED_FILE_NAMES` 里对 `__last_source__.py` 的排除，等确认没有存量文件后再删。
- `_deletion_sync_enabled()`（`e2b_session_sync.py:53`）的环境变量开关保留。新参数与它取"与"：开关关掉时，即使传入 `deletion_sync=True` 也不传播删除。

## 十四、验收清单

- [ ] `code_execution` 的 schema 只剩 `intent`、`source`、`workspaceFile`、`timeoutSeconds`。
- [ ] 执行后工作区不再自动出现 `input/`、`output/`。
- [ ] 执行后工作区不再出现 `__last_source__.py`，也不生成 `__code_execution__.py`。
- [ ] `plt.savefig("chart.png")` 这类相对路径产物仍被采集、上传、绑定到 toolCallId。
- [ ] `workspaceFile` 模式仍能执行工作区已有 `.py`。
- [ ] `build_output_path()` 仍可用，返回工作区根下的路径。
- [ ] 同一会话两个 Bash 能同时跑，不再出现 `SANDBOX_SESSION_BUSY`。
- [ ] 一条 Bash 结束不会 pause 还有命令在跑的沙箱。
- [ ] 同一会话 Bash 不被 code_execution 的锁阻塞。
- [ ] 会话计数在并发时正确加减，只有最后一个调用做删除收尾。
- [ ] 并发期间不传播删除；最后一个调用结束时统一判断一次。
- [ ] 短 timeout 调用不会把长任务的沙箱 timeout 改短。
- [ ] 并发生成 manifest 后 JSON 仍可解析，无残留 `.tmp`。
- [ ] 命令成功但同步冲突时，`exit_code` 仍为 0，`workspaceSync.status == "conflict"`，warning 能在工具结果里看到。
- [ ] 远端写写冲突后，本地不会留下半截文件，warning 带路径、大小、哈希。
- [ ] manifest 不可用时不会用本地旧文件覆盖远端新文件。
- [ ] `enter` / `leave` / `conflict` / `manifest_rebuilt` 日志能打出会话与计数。
- [ ] `code_interpreter` 端点用例全绿。
- [ ] `bash` 工具入参行为无变化。
- [ ] 产物认领重复不导致命令失败。
