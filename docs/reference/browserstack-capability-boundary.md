---
title: Cute-BrowserStack 能力边界
type: reference
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
verified_commit: 86e17304
scope: cute-browserstack submodule boundary + browser relay capabilities
source_zread:
supersedes:
superseded_by:
---

# Cute-BrowserStack 能力边界

## 适用范围

本文只回答一个问题：主仓把 Cute-BrowserStack 当作什么能力来源，哪些内容属于主仓事实源，
哪些只是子模块自己的扩展能力。`Cute-agent` 主仓的 WebSocket 配对、帧路由和 session queue
仍以 `docs/architecture/browser-relay.md` 为准。

## 主仓会用到的能力

主仓通过 relay 和 CLI/协议适配调用 BrowserSkill/bsk。相关能力包括：

- MCP server：`bsk mcp` 暴露 `bsk_session`、`bsk_page`、`bsk_inspect`、`bsk_interact`、
  `bsk_tabs`、`bsk_assist`，并通过 `action` 选择具体动作。
- 浏览器 profile 选择：用已验证的 BrowserSkill instance ID 或唯一 label 绑定任务；
  不能用 Chrome profile path、display name 或 extension ID 替代。
- 观察与交互：sync 返回 observation/context 后才允许带 context 交互；
  无目标输入和脚本还需要顶层 `observation_id`。
- 操作审计：daemon 主机保存脱敏后的任务时间线，默认关闭；主仓只把它当作排障辅助，不把审计文件当业务真相源。
- 结构化抽取：读取已加载 DOM 的表格或列表，带 provenance、coverage 和预算；
  不自动翻页，不读取未渲染内容。
- 视频录制：单个授权 tab 的静音 H.264 MP4，先编码首帧再执行任务；
  主仓只在用户显式要求录制时使用。

## 主仓边界

- `docs/architecture/browser-relay.md` 描述主仓 Java 侧的 relay、鉴权、session queue 和 pending RPC。
- `docs/reference/browser-relay-command-policy-contract.md` 描述主仓工具命令的白名单和超时。
- `docs/reference/agent-browser-session-contract.md` 描述云端按用户隔离的 Agent Browser 会话。
- `Cute-BrowserStack/` 内部的 MCP、profile、审计、抽取、录制文档用于理解外部能力边界；
  不要让 Agent 把这些文档当成 `Cute-agent` 主仓接口清单。
- `build-bsk-capability-matrix.mjs` 生成的 site adapter 能力矩阵属于子模块生成物；
  主仓只在需要判断某个 site command 是否可用时引用，不逐条复制。
- sitemap、autoresearch 和站点 CLI 数据属于子模块运行资产，不进入主仓稳定文档事实源。

## 排障时的阅读顺序

1. 先判断问题发生在主仓工具调用、relay 帧路由，还是 BrowserSkill daemon/extension。
2. 主仓工具调用与命令白名单看主仓文档。
3. 帧路由、握手和 session queue 看 `docs/architecture/browser-relay.md`。
4. profile 识别、MCP action、审计、抽取和录制语义再看子模块文档。
5. 不要把子模块的 CLI 输出直接写成主仓 API 行为。

## 默认值与不变量

| 不变量 | 含义 |
|---|---|
| 主仓不拥有 BrowserSkill 内部实现 | 子模块文档只作能力边界说明 |
| session 绑定已验证实例 | 不能用 profile 名或路径猜测目标浏览器 |
| observation 是交互授权基础 | 缓存 context 不能替代新 sync |
| 审计默认关闭 | 审计文件不是业务数据真相源 |
| 抽取是被动读取 | 不点击、不滚动、不翻页 |
| 录制是显式 opt-in | 视频状态和主仓任务状态要分开 |
| CLI 缓存按 userId 隔离 | `OPENCLI_CACHE_DIR` 与 `NODE_COMPILE_CACHE` 同源，不跨用户共享 |
| CLI 入口使用单文件 bundle | 主仓 `bsk-prefix-args` 指向 `dist/src/bsk-cli.bundle.mjs`，构建时由 `npm run build:bsk-cli-bundle` 生成 |
| Code Mode 复用 bsk serve | 一次 Code Mode 执行复用一个常驻进程，作用域结束即关闭；失效自动回退单命令 |

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `Cute-BrowserStack/BrowserSkill/docs/mcp.md`
  - `Cute-BrowserStack/BrowserSkill/docs/browser-profiles.md`
  - `Cute-BrowserStack/BrowserSkill/docs/operation-audit.md`
  - `Cute-BrowserStack/BrowserSkill/docs/structured-extraction.md`
  - `Cute-BrowserStack/BrowserSkill/docs/video-recording.md`
  - `Cute-BrowserStack/adapter-host/scripts/build-bsk-capability-matrix.mjs`
  - `docs/architecture/browser-relay.md`
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/BrowserRelayBoundaryTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskHandshakeGatewayTest.java`
  - `Cute-agent-trigger/src/test/java/org/wwz/ai/trigger/http/browser/bsk/BskFrameRelayTest.java`
- 修改检查清单：
  - 是否把子模块能力误写成主仓 API？
  - 是否混淆 relay session 与 BrowserSkill session？
  - 是否绕过 profile 实例校验？
  - 是否让抽取、录制或审计改变主仓任务事实？

## 变更记录

- 2026-12-10：主仓浏览器工具注入 `NODE_COMPILE_CACHE`（与 `OPENCLI_CACHE_DIR` 同源、按 userId 隔离），
  复用 Node 模块编译缓存，降低每次 CLI 冷启动的模块解析开销；命令契约与安全边界不变。
- 2026-12-10：`bsk-cli` 增加 esbuild 单文件打包（`npm run build:bsk-cli-bundle`），主仓 CLI 入口改为
  `dist/src/bsk-cli.bundle.mjs`。冷启动由约 826ms 降到约 272ms，叠加编译缓存约 228ms；命令契约不变。
  `application-dev.yml` 未纳入版本控制，部署时需把 `bsk-prefix-args` 指向该 bundle。
- 2026-12-10：Code Mode 的 `browser` capability 在 bsk 命令面下复用一条 `bsk serve` 常驻进程
  （一次执行一个进程），单条命令的启动开销从约 190ms 降到约 2ms；会话失效自动回退单命令执行，
  Agent 脚本与命令契约不变。
- 2026-11-29：第 38 轮审计补充 Cute-BrowserStack 子模块能力面与主仓边界。
