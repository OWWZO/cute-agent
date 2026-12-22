# E2B Bash 与 Jupyter 解耦计划

> 2026-12-22 核查确认已实现（文档状态未回填），归档。

给实现 Agent 使用。目标是 Bash 和桌面能力不依赖 Jupyter；只有 Java `Code Execute` 执行 Python 时才按需启动 Jupyter。先验证 E2B 生命周期约束，再改同步链路。

## 已确认事实

- 故障日志在 `bash_sandbox._exec_e2b()` 的首次远端快照处失败：`snapshot_remote_files()` 调用 `sandbox.run_code()`，对应 Jupyter 端口 `49999`。
- 当前 Bash 路径还会在命令之后再次快照；Skills 元数据枚举也通过 `run_code()`；shell 命令失败时 `_e2b_run_command()` 会 fallback 到 `run_code()`。
- `e2b_session_sync.mkdir_remote()` 在缺少 `commands.run` 时也会 fallback 到 `run_code()`。
- `UserSandboxManager._sync_disk()` 在 compact fallback 中也会调用 `run_code("os.sync()")`；真实 E2B 有 `commands.run`，但若要求 Jupyter 只属于 Code Execute，应一并移除此隐式 fallback。
- E2B `commands.run` 在 Jupyter 停止时仍能工作；已在旧沙箱验证 `jupyter.service=inactive`、`49999/health` 不可连接，但 shell 命令通道仍可用。
- 当前模板 [`cute-tool/scripts/e2b_template/template.py`](../../../cute-tool/scripts/e2b_template/template.py) 的自定义启动命令显式执行 `systemctl start jupyter`，health check 同时等待 49999 和 noVNC 6080。
- [`desktop_start_command.sh`](../../../cute-tool/scripts/e2b_template/desktop_start_command.sh) 启动 Xvfb、XFCE、x11vnc（5900）和 noVNC（6080）。Chromium 在模板构建期间安装；沙箱启动脚本不启动浏览器进程。
- 临时恢复 helper 已加入当前工作区：`ensure_e2b_code_interpreter_ready()` 目前同时从 Bash 和 Python executor 调用。最终实现必须从 Bash 调用点移除，只保留在 Python Code Execute 路径。

## 目标行为

1. 新建或恢复沙箱时，桌面显示服务按模板启动；Jupyter 不因 Bash 或桌面 open 而启动。
2. Bash 全路径只使用 `commands.run`、Files API 和普通 shell/Python 子进程，不调用 `sandbox.run_code()`，不因 shell 失败 fallback 到 Jupyter。
3. Java Code Execute 准备执行 Python 前检查 Jupyter；未就绪时启动 `jupyter.service` 并等待 49999 health，然后正常 `run_code()`。
4. Bash 执行后，沙箱仍遵循现有 owner 生命周期和 pause 时钟，不改变 debounce、hold、idle compact 语义。

## 实施步骤

### 1. 验证 lazy-start 前提

先做最小模板实验，不先删启动项：

- 保留现有 desktop start command，临时不启动 Jupyter，并只用 6080 做启动 health check。
- 确认 `Sandbox.create()` 能返回、`sandbox.commands.run()` 可执行简单 shell、Files API 可用；检查 Jupyter 仍为 inactive。
- 若 `Sandbox.create()` 自身强制要求 49999，停止本计划的模板改动并报告该 SDK/模板约束；不要把隐藏的 Jupyter 启动转移到 Bash。

完成标准：有一条真实 E2B smoke 命令证明“Jupyter inactive 时沙箱可创建、shell 可执行、桌面 6080 可用”。

### 2. 清除 Bash 的所有 Jupyter 路径

- `reactor_tool/tool/e2b_session_sync.py`
  - 将 `snapshot_remote_files()` 改为 `sandbox.commands.run()` 执行独立 Python CLI（如 `python -c`），输出并解析 JSON；保留当前跳过目录、symlink、相对路径和文件签名语义。
  - `download_changed_files()` 继续通过 Files API 读取变化文件。
  - `mkdir_remote()` 使用 `commands.run()`；真实 E2B 不支持此接口时明确失败，不改用 `run_code()`。
- `reactor_tool/tool/user_sandbox_manager.py`
  - `_sync_disk()` 只用 `commands.run("sync")`；无命令通道时按现有 compact 语义跳过 best-effort sync，不调用 Jupyter。
- `reactor_tool/tool/bash_sandbox.py`
  - `_e2b_incremental_sync_skills()` 的清单生成改为 shell 命令通道执行独立 Python CLI，再继续用 Files API 下载内容。
  - `_e2b_run_command()` 的 `commands.run` 失败时返回原有失败/超时结果，不再 fallback 到 `sandbox.run_code()`。
  - 删除 `ensure_e2b_code_interpreter_ready(sandbox)` 调用和对应 import。
- 搜索 Bash 与生命周期辅助路径内的 `run_code()`，确认 snapshot 前后、Skills 同步、mkdir fallback、command fallback、compact sync 均已清除。只保留 Code Execute 执行用户 Python 及其 Python workspace 投影时的 `run_code()`。

完成标准：Jupyter inactive 的真实 E2B 沙箱上，Bash 完整执行前后同步成功；测试用 spy 证明 Bash 路径从未调用 `sandbox.run_code()` 或 Jupyter readiness helper。

### 3. 将 Jupyter 改为 Code Execute 按需启动

- `scripts/e2b_template/template.py`
  - 自定义启动命令仅执行 `/start_command.sh`，不启动 `jupyter.service`。
  - health check 只等待 `http://127.0.0.1:6080/vnc.html`；Jupyter 不再是普通沙箱启动条件。
  - 保留 `DISPLAY=:0` 和 systemd drop-in，使 Jupyter 按需启动后可使用 headed Chromium。
- `reactor_tool/tool/e2b_sandbox_backend.py`
  - 保留 readiness helper，仅在 Python executor acquire sandbox 后、首次 `run_code()` 前调用。
  - helper 对 Jupyter healthy 状态只做快速返回；inactive 时启动服务并有限等待；启动失败时让 Code Execute 得到明确错误，并释放 lease。
- 更新 `scripts/e2b_template/smoke_test.py`：先断言 shell/桌面可用且 Jupyter 未运行，再执行 Code Execute 并验证 Jupyter 按需启动、Python 成功；最后覆盖 full pause/resume。

完成标准：沙箱 create/start 与 Bash 不启动 Jupyter；第一次 Code Execute 才启动 Jupyter，且 Python kernel 可执行。

### 4. 回归测试和静态检查

- 更新/新增 `tests/test_bash_sandbox.py`：快照和 Skills 同步使用 commands/files seam；commands 出错不触发 run_code fallback。
- 更新/新增 `tests/test_sandbox_backend_config.py`：健康时不执行 systemctl；inactive 时执行 start 并验证 health；失败时保留明确错误。
- 更新/新增 `tests/test_e2b_sandbox_backend.py`：Code Execute 会调用 readiness helper，然后运行 Python；失败时释放 lease。
- 真实 E2B smoke：Jupyter inactive 时 Bash 成功；Code Execute 触发 Jupyter 后成功；full pause/resume 后两条路径仍分别满足上述行为。
- 搜索所有运行时 `run_code(`；Bash、桌面 open、pause/compact 路径不得调用 Jupyter。仅 Code Execute 的 Python 执行及其 Python workspace 投影可调用。

本地测试：

```bash
uv run --with pytest python -m pytest \
  tests/test_bash_sandbox.py \
  tests/test_e2b_sandbox_backend.py \
  tests/test_sandbox_backend_config.py \
  tests/test_user_sandbox_manager.py \
  tests/test_desktop_session.py -q
uv run python scripts/e2b_template/smoke_test.py
```

## 范围边界

- 不改 Bash API 协议、owner/session 共享语义、SQLite 状态机、HITL 流程、pause debounce、hold 或 20 分钟 fs-only compact。
- 不在模板启动命令中启动 Chromium；Chromium 保持预装，按用户命令启动。
- 不新增配置项、数据库表或部署环境变量。
- `commands.run` 是 E2B shell/compact 通道；当其不存在时，不用 Jupyter `run_code()` 作兼容 fallback。
- 当前 1602 进程不会热加载 Python 代码。部署实现后需要重启 `reactor-tool` sandbox 服务，再做 API 层验证。
