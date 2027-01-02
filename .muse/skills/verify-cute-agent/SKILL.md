---
name: verify-cute-agent
description: "像真实用户一样驱动 cute-agent 工作台并取证：启动/体检/驱动/证据/清理 + 12 个功能地图。验收、回归、报「修好了」之前用。"
---

# Verify cute-agent

基准：`feat/034-full-db-refactor` @ `57bce4529`（2027-01-02 定版实查）。
运行实例可能领先基线（本地未推提交），驱动前先用 Doctor 确认版本，
路径对不上先查改名（如热点 `/hotspot` → `/feed`），不要直接报 bug。

## Surface

- 主表面：Web UI（React+Vite+TS，`ui/`）。工作台单页 Home +
  `?view=` 切换十个视图（`ui/src/pages/Home/sidebarViews.ts` 唯一定义处：
  chat/mrag/image-generation/sub-agents/models/capabilities/tools/
  featured/channels/task-review）；独立路由 `/login`、`/register`、
  `/memory`、`/featured-conversations(/:id)`、`/task-review/:jobId`、
  热点公开站（基线 `/hotspot/**`，改名后 `/feed/**`）、
  `/workspace/hotspot/**` 管理后台（`ui/src/router/routes.ts`）。
- 次表面：Java 后端 8100（前端代理 `/web`、`/api`、`/api/feed`）、
  Python 边车 cute-tool 1601（`/tool` 代理）、评测后端 8765
  （`/eval-api`）。BrowserSkill 扩展操作用户浏览器是产品功能，
  云端无登录态，不在本图驱动范围。

## Launch

Instabox（已实跑，2027-01-02）：

```bash
bash /data/run/start-all.sh   # 幂等：已在跑打印 already running + pid
```

依次起 tool（`/data/run/tool.sh`）、backend（`backend.sh`）、
frontend（`frontend.sh`），pid 在 `/data/run/*.pid`，日志 `/data/logs/`。
就绪信号：前端 `http://127.0.0.1:3000/` 200、后端
`http://127.0.0.1:8100/actuator/health` 返回 `{"status":"UP"}`，
且能登录进工作台发消息有回复——端口通不等于可用。
机器闲置 30 分钟自动暂停，点预览链接或 exec 自动唤醒。

王电脑 Windows：`scripts/start-all.ps1`（pwsh）一键起边车 1601/1602、
评测 8765、Java 后端、前端各一窗口，关窗口停对应服务。
前端单独：`ui/` 下 `pnpm dev`，端口 3000（`ui/vite.config.ts`），
代理目标由 `SERVICE_BASE_URL`、`CUTE_TOOL_BASE_URL` 决定。

## Doctor

只读体检，驱动前先跑，任一不过先修环境不要验功能：

```bash
curl -s -o /dev/null -w "frontend %{http_code}\n" http://127.0.0.1:3000/
curl -s http://127.0.0.1:8100/actuator/health   # 期望 status UP
ss -tlnp | grep -E '3000|8100|1601'             # 三端口在监听
curl -s http://127.0.0.1:3000/api/feed/site/meta  # 热点 API 通
cd /data/work/cute-agent && git log -1 --format='%h %s'  # 版本对齐
```

2027-01-02 实跑结果：frontend 200、health UP、3000/8100/1601
在监听、feed meta 返回 changelogVersion。验收账号在机器
`/data/run/preview-account.txt`（loginName/password 两行），
口令不入仓、不写进地图和报告。

## Drive

Harness：真实浏览器。王电脑走 ego lite 开 localhost 标签页 +
Muse 拓展接管操作（不要用 ego 操作页面）；Instabox 走机器自带
Chromium headless（playwright-core，executablePath `/usr/bin/chromium`，
args `--no-sandbox --disable-dev-shm-usage`），脚本放 `/data/acceptance/`，
截图 `/data/acceptance/shots/`。登录句柄：`input[type="password"]`
判登录页、非密码 input 填 loginName、`button[type="submit"]` 提交；
对话输入框 `textarea` 首个，Enter 发送，终态判据是暗号出现两次且
无「停止生成」。稳定句柄优先路由与 `?view=`，其次 ARIA 角色/可访问名，
不用坐标。模型对话占并发：与热点流水线/其它验收线错峰，
饱和时单轮可超 2 分钟，先查积压不要判功能坏。

已驱动证明（2027-01-02，运行实例）：登录分流+登录+刷新恢复
（vmap-01/02/04）、工作台聊天暗号约 2 秒终态（vmap-03）、
热点 `/feed` 精选页（vmap-06；`/hotspot` 404 是改名预期，vmap-05）。
其余功能见 features/ 各文件，未驱动的在文件内标明。

## Evidence

每功能：动作截图 + 结果状态截图 + 副作用核对（会话落库刷新后仍在、
文件落盘、图片历史、记忆可搜）。报「通过/修好了」前填证据包：
基准分支+提交号+环境、真实浏览器路径、截图/数值、刷新恢复、
未验项、回归对照；缺项只能报未验满。证据放
`/data/acceptance/shots/`（机器）并同步 workspace，清理不删证据。
走不通的路径报尝试过的路径和未满足前置条件，不许换入口冒充验过。

## Cleanup

只停自己启动的进程（按 pid 文件），不按进程名乱杀；Instabox
闲置自动暂停，不必手动停。验收产生的测试会话/生成图保留作证据，
除非王要求清。清理后确认证据文件仍在。

## Helpers

- `/data/acceptance/verify-map-drive.mjs`：登录→聊天暗号→刷新→热点
  四步驱动（2027-01-02 实跑，热点路径按实例版本改 /feed 或 /hotspot）。
- 仓库内：`ui/scripts/cuteui-browser-acceptance.mjs`
  （package.json `cuteui:accept`，智能界面验收）、
  `scripts/lib/wait-http.ps1`（等 HTTP 就绪，Windows）。
- 维护：功能增删/改名后同步 features/ 对应文件与本页基准行；
  用 maintain-verification-skill 定期对地图。
