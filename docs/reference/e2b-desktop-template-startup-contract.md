---
title: E2B Desktop 模板启动与自检契约
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: E2B desktop template + lazy Jupyter + Chromium/OpenCLI recovery
source_zread:
supersedes:
superseded_by:
---

# E2B Desktop 模板启动与自检契约

## 它解决什么问题

现有 E2B 文档覆盖沙箱生命周期和桌面会话接口，但不覆盖模板镜像如何构建、桌面如何启动、Chromium / OpenCLI 如何自恢复、Jupyter 如何懒加载，以及 smoke test 如何验证。本文补齐这条桌面能力稳定恢复链路。

## 适用范围

- `cute-code-playwright-desktop` 模板构建。
- `desktop_start_command.sh` 与 `ensure_desktop_chromium.sh`。
- `sandbox_backend_config.py` 中的 Jupyter / Chromium readiness 检查。
- `smoke_test.py` 的启动自检。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `cute-tool/scripts/e2b_template/template.py`
  - `cute-tool/scripts/e2b_template/desktop_start_command.sh`
  - `cute-tool/scripts/e2b_template/ensure_desktop_chromium.sh`
  - `cute-tool/scripts/e2b_template/smoke_test.py`
  - `cute-tool/cute_tool/tool/sandbox_backend_config.py`
- 保护测试：
  - `cute-tool/tests/test_sandbox_backend_config.py`
  - `cute-tool/tests/test_e2b_desktop_startup_diagnostics.py`

## 模板构建

模板 alias 为 `cute-code-playwright-desktop`，在 `code-interpreter-v1` 上叠加桌面层。构建时安装桌面包、Xvfb、xfce4、x11vnc、noVNC、Playwright Chromium、Node Chromium 和 OpenCLI，并把 Chromium / noVNC 的默认浏览器入口指向 OpenCLI wrapper。

OpenCLI 扩展从固定版本下载并校验 SHA256，解压到容器内的 OpenCLI 扩展目录；构建末尾检查 `opencli --version` 与扩展 manifest 版本。

## 桌面启动

`desktop_start_command.sh` 按固定顺序启动：

1. 设置显示号为 `:0`，并把运行时目录指向临时用户运行时目录。
2. 若 X display 不存在，启动 Xvfb 1024x768x24。
3. 若 `startxfce4` 未运行，用 `dbus-launch --exit-with-session` 启动。
4. 若 x11vnc 未运行，启动 5900 端口 VNC。
5. 若 noVNC 未运行，启动 6080 端口 web VNC。
6. 除非 `ENSURE_DESKTOP_CHROMIUM_SKIP_BROWSER=1`，调用 Chromium 自恢复脚本。

每一步都用 `pgrep` / `xdpyinfo` 幂等判断，避免重复启动。

## Chromium 自恢复

`ensure_desktop_chromium.sh` 使用锁文件防止并发初始化。它验证：

- `/opt/opencli/extension/manifest.json` 存在。
- `/usr/bin/chromium` 可执行。
- X display 可用；不可用时回退调用 `/start_command.sh`，并设置 skip browser 防止递归。
- 若当前不是 `user`，切换为 `user` 重新执行。
- 浏览器进程使用固定的 OpenCLI 可见 profile，且环境变量显示号为 `:0`。
- 浏览器启动后 30 次轮询 readiness，失败时打印 browser log。

`sandbox_backend_config.py` 会在恢复桌面 Chromium 前尝试把 launcher 放到容器内的启动脚本目录；缺失时可从临时补投路径恢复。没有 Files API 时不能恢复，报告明确诊断。

## Jupyter 懒加载

- 默认 sandbox backend 是 `local`，`CODE_SANDBOX_BACKEND=e2b` 时要求 `E2B_API_KEY`。
- `E2B_TIMEOUT_SEC` 默认至少 60 秒；未配置时取单次执行超时 +120 秒，且至少 300 秒。
- create 参数包含 `lifecycle.on_timeout = pause`。
- `ensure_e2b_code_interpreter_ready` 默认最多等待 90 秒；探测 `127.0.0.1:49999/health`，不可用时通过 systemd / unix socket 重启 Jupyter。
- ready 检查在独立线程中执行，避免挂死主调用。

## 配置默认值

- full pause debounce：3 秒，最小 0.05。
- filesystem-only idle：1200 秒，最小 1。
- user operating hold：600 秒，最小 1。
- session context：默认开启，最多 8 个。
- E2B proxy：`E2B_PROXY` 优先，兼容 `PROXY`；空 / off / direct / none / false 表示直连。

## Smoke test

`smoke_test.py` 验证：

- Jupyter 初始未激活，桌面已 ready。
- Bash 产物能通过 Files API 下载，执行后 Jupyter 仍未激活。
- OpenCLI 已安装，默认浏览器 wrapper 指向 OpenCLI。
- Chromium 进程可见且有窗口。
- `opencli profile list` 只看到一个 connected profile，`opencli doctor` 通过。
- `opencli browser e2b-smoke open https://example.com` 后标题包含 `Example Domain`。
- `run_code` 在懒加载 Jupyter 后可用。
- sandbox boot id 在 pause/resume 相关阶段符合预期。

## 关键不变量

- 桌面启动步骤幂等，重复执行不重复拉起服务。
- Chromium 必须属于 `user`、使用固定 profile、绑定 `DISPLAY=:0`。
- launcher 缺失时优先补投，而不是静默失败。
- Jupyter 默认懒加载，桌面就绪不应依赖 Jupyter 常驻。
- proxy 显式关闭时不能回退到网页抓取代理。
- smoke test 覆盖桌面、浏览器和懒加载三者，不只看代码执行。

## 修改检查清单

- 是否改变模板 alias 或 OpenCLI / 扩展版本？
- 是否改变 VNC / noVNC 端口？
- 是否改变 Chromium profile 或启动参数？
- 是否改变 Jupyter health path / 超时 / 懒加载策略？
- 是否新增 readiness 诊断但未同步 smoke test？
- 是否同步两个 E2B 启动测试？

## 相关文档

- `docs/reference/e2b-user-sandbox-lifecycle-contract.md`
- `docs/reference/e2b-skill-sync-contract.md`
- `docs/architecture/cute-tool-service-roles-and-desktop-session.md`
