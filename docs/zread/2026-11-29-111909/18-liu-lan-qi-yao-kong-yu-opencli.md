---
title: 浏览器遥控与 OpenCLI
type: explanation
status: archived
owner: wwz
created: 2026-11-29
last_reviewed: 2026-11-29
scope: zread-import
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---
当前位置：[浏览器遥控与 OpenCLI](./18-liu-lan-qi-yao-kong-yu-opencli.md) [You are currently here]。本页聚焦 Cute-agent 如何把用户本机浏览器变成 Agent 可调用的远程执行面：一方面是 `browser` 工具背后的 Java CLI 编排、relay 网关与 Chrome 扩展，另一方面是 Agent 侧的 `bsk-browser` / `opencli-browser` 技能契约。它解释“命令从哪来、经哪条链路到浏览器、结果如何回到模型”，而不展开 Python 工具服务、DeepSearch、RAG 或前端流式渲染本身。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java), [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

## 先建立模型：命令面、后端、传输通道是三件事

理解这套系统最有效的第一性原理，是把 **命令面 surface**、**执行后端 backend** 与 **传输通道 transport** 分开。配置类明确把 `backend` 定义为“opencli 站点适配器跑在哪个后端上”，把 `surface` 定义为“browser 工具暴露哪套命令”；前者可以是 `opencli` 或 `bsk`，后者默认使用 OpenCLI 站点适配器命令，设成 `bsk` 后则只暴露 bsk 原生命令，避免模型在 `list` / `<site> <command>` 与 `navigate` / `click` / `observe` 两套词汇之间串台。Sources: [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java)

| 维度 | opencli 命令面 | bsk 命令面 | Agent Browser 路径 |
|---|---|---|---|
| 暴露给模型的词汇 | `list`、`opencli <site> <command>`、站点适配器参数 | `navigate`、`click`、`observe`、`fill`、`tab`、`dialog` 等 bsk 原生命令 | `agent_browser` 工具，走 OpenCLI argv |
| 参数说明来源 | `OPENCLI_ARGS_DESCRIPTION` | `BSK_ARGS_DESCRIPTION` | `BrowserCliSupport.toParams()` |
| 主要后端 | opencli relay 或 bsk backend | bsk WS 网关 | `OPENCLI_CDP_ENDPOINT` 指向用户 Agent 浏览器会话 |
| 会话身份 | OpenCLI browser session 或站点 session | `--session <名字>`，名字即浏览器上下文身份 | 由 `AgentBrowserSessionPort` 解析用户会话 |
| 关键风险 | 适配器能力与原始浏览器操作混用 | 重复创建会话、跨页面复用失效引用 | CDP 会话重建导致页面状态丢失 |

Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java), [AgentBrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java), [SKILL.md](runtime/skills/bsk-browser/SKILL.md)

配置层是这套分离的落点。`cute.opencli` 同时承载 CLI 可执行命令、前缀参数、默认 `-f json` 输出参数、超时与输出上限，以及双后端、双命令面所需的 bsk 参数；其中最关键的是 `backend` 与 `surface` 必须被理解为两个正交开关，`bskPrefixArgs` 为空时 bsk 命令面会直接失败而不会退回 opencli。Sources: [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java)

| 配置项 | 默认值 / 示例 | 作用 | 相关说明 |
|---|---|---|---|
| `cute.opencli.enabled` | `true` | 是否启用 OpenCLI/bsk 浏览器工具链 | 关闭后 `browser` 工具返回 `opencli_unavailable` |
| `cute.opencli.command` | `opencli` | CLI 子进程命令 | bsk 命令面未配置 `bskCommand` 时复用它 |
| `cute.opencli.prefixArgs` | 空 | opencli 命令前缀参数 | 与 `args` 拼接后传给 CLI |
| `cute.opencli.extraArgs` | `["-f", "json"]` | opencli 结构化输出参数 | bsk 命令面不会追加 |
| `cute.opencli.backend` | 空 | opencli 适配器底层后端；`bsk` 表示切到 bsk 后端 | 不等于 `surface` |
| `cute.opencli.surface` | 空 | `browser` 工具暴露的命令面；`bsk` 表示原生 bsk 命令 | 决定工具 schema 文案和进程命令 |
| `cute.opencli.bskPrefixArgs` | 空 | bsk CLI 入口参数，例如指向 `bsk-cli.js` | 为空时 bsk 面直接报配置错误 |
| `cute.opencli.bskRelayUrl` | 空 | CLI 侧 bsk WS 网关 | 未配置时由本机端口与 `bskCliPath` 拼出 |
| `cute.opencli.bskCliPath` | `/api/agent/browser/bsk-cli` | CLI 侧 bsk 端点路径 | 与扩展侧配对端点分开鉴权 |

Sources: [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java)

从代码考古视角看，最小理解路径不是先读所有 adapter，而是先看“工具入口—技能契约—relay 适配—扩展执行”四组文件：工具入口决定 Agent 能表达什么，技能契约决定 Agent 如何可靠表达，relay 适配决定命令如何跨进程路由，扩展则把命令落到真实 Chrome 页面。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts)

```text
浏览器遥控与 OpenCLI 的关键文件
├── Cute-agent-domain
│   └── runtime/tool/browser
│       ├── BrowserTool.java              # browser 工具入口，OpenCLI/bsk 双命令面
│       ├── AgentBrowserTool.java         # CDP 会话型 agent_browser 工具
│       └── BrowserCliSupport.java        # argv、产物、viewport、字段构建共用逻辑
├── Cute-agent-types
│   └── OpenCliProperties.java            # backend/surface/URL/命令配置
├── Cute-agent-infrastructure
│   └── browserrelay
│       ├── BrowserRelaySocketAdapter.java # 连接注册、RPC 关联、超时
│       └── BrowserRelayConnectionRegistry # 用户到连接的安全并发映射
├── Cute-agent-trigger
│   └── http/browser
│       ├── BrowserRelayHandshakeInterceptor.java # 扩展 token -> userId
│       ├── BrowserRelayWebSocketConfig.java      # 扩展 WS 端点与消息缓冲
│       └── InternalBrowserRpcController.java     # CLI 侧 HTTP RPC 入口
├── Cute-BrowserStack
│   ├── adapter-host                      # OpenCLI CLI、适配器、skills、manifest
│   └── browser-extension                 # Cute Browser Chrome 扩展
├── runtime/skills
│   ├── bsk-browser/SKILL.md              # bsk 原生命令面的 Agent 指南
│   └── opencli-browser/SKILL.md          # OpenCLI 实时浏览器驱动指南
└── ui/scripts/generate-opencli-catalog.mjs
                                            # 从 cli-manifest 生成前端工具目录
```

Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [BrowserRelayWebSocketConfig.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayWebSocketConfig.java), [manifest.json](Cute-BrowserStack/browser-extension/manifest.json), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs)

## 架构总览

读图前提：图中“CLI 进程”不是常驻 Agent 内部对象，而是 Java 工具层按调用拉起的外部命令；“扩展”运行在用户 Chrome 中，负责接收 relay 命令并调用 Chrome API；“用户浏览器”既可以是用户已连接并配对的本机 Chrome，也可以是 Agent 浏览器会话。箭头描述控制流，不表示所有数据都同步返回到模型。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts), [AgentBrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java)

```mermaid
flowchart LR
    A[Agent / ReAct 循环] -->|browser 工具调用| B[BrowserTool]
    B -->|surface=opencli| C[opencli CLI]
    B -->|surface=bsk| D[bsk CLI]
    B -->|backend 决策| E{执行后端}
    C --> E
    D --> E
    E -->|opencli relay / HTTP| F[InternalBrowserRpcController]
    E -->|bsk gateway / WS| G[BSK CLI WS 网关]
    F --> H[BrowserRelaySocketAdapter]
    G --> H
    H -->|按 userId 找当前连接| I[Cute Browser 扩展]
    I -->|debugger / tabs / cookies / CDP| J[用户 Chrome 页面]
    J -->|命令结果 / viewport / 产物| I
    I --> H
    H --> B
    B -->|字段、artifact、viewport、脱敏| A

    K[AgentBrowserSessionPort] -->|OPENCLI_CDP_ENDPOINT| C
```

Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [AgentBrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java)

这条链路的核心不是“让模型直接写浏览器脚本”，而是把浏览器操作拆成可观察、可追踪、可序列化的协议。Java 层负责鉴权、用户隔离、超时与产物收集，CLI 层负责把 argv 解析为站点适配器或原生浏览器命令，扩展层负责真实页面交互，Skill 层负责把可靠的交互模式沉淀成 Agent 可读的程序性知识。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [README.zh-CN.md](Cute-BrowserStack/adapter-host/README.zh-CN.md)

## 三条执行路径

### OpenCLI 命令面：站点适配器优先

默认 `surface` 下，`browser` 工具把 `args` 视为 OpenCLI argv，参数说明要求模型先用 `list` 发现命令，再用 `<site> --help` 或 `<site> <command> --help` 查询参数，并且下载命令必须传入当前任务专属的 `--output` 目录。这条路径的价值是复用已经封装好的站点能力；`opencli-browser` 技能明确要求“如果 `opencli <site> <command>` 已覆盖任务，就优先用适配器，只有缺口、调试或一次性任务才用 `opencli browser ...`”。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [README.zh-CN.md](Cute-BrowserStack/adapter-host/README.zh-CN.md)

OpenCLI 适配器注册表在 `cli-manifest.json` 中以站点、命令、访问级别、是否 browser、参数与输出列描述能力；前端工具目录并不手抄这些数据，而是由脚本读取 manifest 后生成 `openCliCatalog.generated.ts`。这说明 OpenCLI 的命令发现是一条“运行时 CLI manifest + 生成式前端目录”的双出口：CLI 负责真正执行，UI 负责展示与任务下发。Sources: [cli-manifest.json](Cute-BrowserStack/adapter-host/cli-manifest.json), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs)

### opencli 命令面 + bsk 后端：语法保持 OpenCLI，底层换成 bsk

`backend=bsk` 不改变模型看到的 OpenCLI 命令词汇，而是让 adapter-host 的执行链路由 CLI 内部切换到 bsk 后端。Java 层不会注入 `OPENCLI_RELAY_URL`，而是注入 `OPENCLI_BSK_RELAY_URL`、`OPENCLI_BSK_VISITOR_ID`，并在 opencli 命令面下设置 `BROWSER_BACKEND=bsk`。这样做的原因是两个变量语义不同：opencli 侧 `OPENCLI_RELAY_URL` 指向 HTTP `/internal/browser/rpc`，bsk 侧则要求 WS 网关。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java)

### bsk 命令面：原生浏览器遥控

当 `surface=bsk` 时，工具描述和 schema 会切换到 bsk 原生命令面，进程命令优先取 `bskCommand`，参数前缀取 `bskPrefixArgs`，并追加全局 `--json`。此时模型不能调用 `list`、站点帮助或 `external register`，因为设计目标就是让原生浏览器命令与 OpenCLI 适配器命令互不重叠。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java) , [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java)

`bsk-browser` 技能把“复用已连接浏览器”提升为 Rule 0：`session start` 只在没有 agent tab 时调用一次，后续命令继承同一会话；优先在当前 tab 上 `navigate`，需要分支时用 `tab create` 后再 `navigate`，不要反复创建新 agent 窗口。它还把命令面收敛为经过验证的集合，并明确 `observe` 与 `snapshot` 等价、`click` 成功只代表坐标被点击而不证明导航成功，必须以 `evaluate`、新的 `observe` 或 `final_url` 验证后条件。Sources: [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/bsk-browser/SKILL.md)

对于批量或可复用任务，`bsk-browser` 推荐把完整 JavaScript 写入会话工作区文件，再通过 `code_mode` 的 `workspaceFile` 执行；`source` 与 `workspaceFile` 互斥。调用 `browser.command({ args: [...] })` 时必须传对象包装，裸数组会报错；返回前还要截断 `html`、`text`、`image_base64`，避免单次浏览器输出淹没对话上下文。Sources: [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/bsk-browser/SKILL.md)

### Agent Browser：与用户浏览器遥控的边界

`agent_browser` 是相邻但不相同的路径：它先通过 `AgentBrowserSessionPort` 解析用户 Agent 浏览器会话，再把 `session.getCdpWsUrl()` 注入 `OPENCLI_CDP_ENDPOINT`，并移除 `KERNEL_API_KEY` 后执行 CLI。它与 `browser` 工具共用 argv、产物捕获、viewport 发布与字段构建逻辑，但它的身份来源是 Agent 浏览器会话，而不是用户本机 relay 连接。Sources: [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java), [AgentBrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java), [AgentBrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/AgentBrowserTool.java)

## 连接与会话生命周期

Cute Browser 扩展是 OpenCLI Chrome 扩展的 fork。构建后以 unpacked 方式加载到 Chrome，首次使用时 popup 默认把 Web API 地址设为当前页面 origin，之后可在设置中修改；用户在 Cute 网页配对或粘贴 6 位配对码，扩展把地址保存在 extension storage。README 还明确写出扩展连接 web API 返回的 relay URL，不会连接 `ws://localhost:19825`。Sources: [README.md](Cute-BrowserStack/browser-extension/README.md), [manifest.json](Cute-BrowserStack/browser-extension/manifest.json)

扩展 manifest 说明它使用 MV3 service worker，拥有 `debugger`、`tabs`、`scripting`、`cookies`、`activeTab`、`downloads` 等权限，并对 `<all_urls>` 声明 host permissions；background 脚本则把 pairing token 与 relay URL 从 `chrome.storage.local` 读出，构造带 `token` 的 WebSocket URL，同时拒绝 `ws://localhost:19825/ext` 这类旧本地端点。由此可见，浏览器遥控能力的权限边界主要在扩展清单与 relay URL 校验处建立。Sources: [manifest.json](Cute-BrowserStack/browser-extension/manifest.json), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts)

Java 侧的扩展 WebSocket 握手由 `BrowserRelayHandshakeInterceptor` 读取 `token`，交给 `BrowserRelayApplicationService.resolveUserId()`；解析不到 userId 就拒绝握手。CLI 侧的 HTTP RPC 则使用 `X-Adapter-Secret` 或 loopback 限制。这两套鉴权不能混用：扩展侧依赖配对凭证，CLI 侧依赖 adapter secret 或本机回环。Sources: [BrowserRelayHandshakeInterceptor.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayHandshakeInterceptor.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java), [OpenCliProperties.java](Cute-agent-types/src/main/java/org/wwz/ai/types/agent/config/OpenCliProperties.java)

BSK CLI 客户端针对跨网络场景做了额外设计。注释指出 Rust CLI 每次调用新建 UDS 连接在本地便宜，但跨网络不可接受，因此 Node 侧保持一条长连接，用 `id` 关联响应；同一个网关可能同时服务多个 Java 拉起的 CLI 进程，所以客户端加入 `PROCESS_TAG`，避免不同进程都从 `bsk-1` 开始导致响应错配。Sources: [client.ts](Cute-BrowserStack/adapter-host/src/bsk/client.ts), [client.ts](Cute-BrowserStack/adapter-host/src/bsk/client.ts), [client.ts](Cute-BrowserStack/adapter-host/src/bsk/client.ts)

下图把一次 bsk 原生命令的关键交互展开到模块级。读图前提：`pending` 表保存尚未返回的 RPC，`BrowserRelayConnectionRegistry` 保存每个 userId 当前唯一的扩展连接，命令结果必须同时匹配 userId、connectionId 与 rpcId 才会完成对应 future。Sources: [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [client.ts](Cute-BrowserStack/adapter-host/src/bsk/client.ts)

```mermaid
sequenceDiagram
    participant Agent as Agent / browser 工具
    participant CLI as bsk CLI Client
    participant GW as Java BSK WS 网关
    participant Reg as BrowserRelayConnectionRegistry
    participant Ext as Cute Browser 扩展
    participant Chrome as Chrome 页面

    Agent->>CLI: 拉起进程，传 argv 与 OPENCLI_BSK_RELAY_URL
    CLI->>GW: WS 连接，携带 user_id 与 adapter secret
    CLI->>GW: {id, method, params}
    GW->>Reg: current(userId)
    Reg-->>GW: 当前扩展连接
    GW->>Ext: BrowserCommand(rpcId, action, params)
    Ext->>Chrome: debugger / tabs / CDP 操作
    Chrome-->>Ext: DOM / URL / tab / screenshot 结果
    Ext-->>GW: BrowserCommandResult(rpcId, data, tabMetadata)
    GW->>GW: 校验 connectionId + rpcId，完成 pending future
    GW-->>CLI: {id, result}
    CLI-->>Agent: stdout / stderr / JSON envelope
```

Sources: [client.ts](Cute-BrowserStack/adapter-host/src/bsk/client.ts), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java)

在 relay 适配层，连接替换会使旧连接上挂起的 RPC 立即失败；扩展断开同样会清空 tab 元数据并失败挂起调用。超时结果不是简单失败：`execute()` 在超时后把 pending 项延迟移除，返回 `unknown`，给迟到结果保留一个宽限窗口。这个细节说明浏览器工具必须把“超时”与“确定失败”区分开，否则模型会在页面其实已经完成动作时盲目重试。Sources: [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java)

## Agent 侧协议与可靠操作模式

### bsk：共享浏览器是稀缺资源

`bsk-browser` 技能的第一条规则“reuse, never re-spawn”是整套浏览器遥控的操作核心：用户已经连接，浏览器窗口和 tab 是共享资源，反复 `session start` 会创建多个 agent 窗口并让用户察觉。技能列出的命令面覆盖导航、观察、截图、只读 `evaluate`、点击、悬停、聚焦、填充、选择、按键、tab 管理与导航等待；它同时强调 `evaluate` 只做只读 DOM 查询，交互必须走结构化命令。Sources: [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/bsk-browser/SKILL.md)

bsk 工具描述在 Java 侧进一步细化了会话语义：每条浏览器命令都带 `--session <名字>`，同名操作共享上下文，`@eN` 引用才连得上；名字不存在时自动创建，不同名字形成互不干扰的会话。每个会话还有“当前标签”，`tab select` 会固定目标 tab，用户自己切换标签不会改变它；当前标签被关闭后不会自动迁移到别的 tab。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java)

### OpenCLI：selector-first 与结构化 envelope

`opencli-browser` 技能面向“真实 Chrome 窗口中的一次性 Agent 任务”，其心智模型是 selector-first：交互命令接收 numeric ref 或 CSS selector，成功 envelope 报告 `matches_n` 与 `match_level`，失败 envelope 报告 `{error: {code, message, hint?, candidates?}}`。模型应分支在 `error.code` 上，而不是解析人类可读消息。Sources: [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

| `match_level` | 含义 | 推荐动作 | 依据 |
|---|---|---|---|
| `exact` | 指纹在 tag 与强 ID 上一致，软属性最多轻微漂移 | 继续执行 | Skill 明确规定 proceed |
| `stable` | 元素身份仍一致，但 aria-label、role、text 等软信号变化 | 可以继续；若写入内容关键，再用 `get value` 或 `state` 校验 | Skill 要求对关键写入复核 |
| `reidentified` | 原 ref 消失，CLI 根据指纹找到唯一替代并复用旧 ref | 先确认命中的是正确元素，再继续写入 | Skill 要求 double-check |

Sources: [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

OpenCLI browser 命令把“低成本观察”作为显式策略：`state` 是首屏快照，适合页面切换后获取 refs；`find --css` 适合已知选择器；`get title/url/text/value/attributes` 适合单点验证；`screenshot` 和 `network --raw` 成本高，只在视觉问题或已经缩小候选集时使用。技能给出的经验法则是“一次页面切换一次 state，一次后续查询一次 find，一次动作一次 get/click/type”。Sources: [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

会话生命周期也由技能明确规定：`opencli browser *` 后必须紧跟 `<session>`，多步流程复用同一 session，并行任务使用不同 session；owned session 保留 tab lease，直到 `close` 或 idle timeout；`bind` 可把用户已打开且已登录的 tab 绑定到 session，但绑定会话不拥有用户窗口，也禁止 tab 生命周期变更。Sources: [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

### 反模式与推荐做法

| 反模式 | 为什么危险 | 推荐做法 |
|---|---|---|
| 反复 `session start` | 创建多个 agent 窗口和 tab，污染用户浏览器 | 一次启动，后续复用同一 session |
| 对同一未变化页面反复 `state` | 浪费上下文，增加模型噪声 | 一次 `state`，后续用 `find` / `get` 定点读取 |
| 用 `eval` 点击、导航或提交 | 绕过结构化指纹与 envelope，且会触发站点风险控制 | 用 `click` / `type` / `fill` / `select` / `keys` |
| 把 `click` 成功当成导航成功 | 只证明坐标被点击，不证明后条件成立 | 用 `wait`、`get value`、新 `state` 或 `final_url` 验证 |
| 页面切换后复用旧 ref | SPA 路由、导航、提交都会使 ref 失效 | `state → action → wait → state` |
| 下载共用一个目录 | 并行下载互相覆盖，产物归属不清 | 每个任务/并行分支传独立 `--output` |

Sources: [SKILL.md](runtime/skills/bsk-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

## 结果回流：字段、产物、viewport 与脱敏

`BrowserTool` 拿到 CLI 结果后不是直接把 stdout 丢给模型，而是先构建字段、追加 artifacts、发布 viewport，再生成 observation。敏感命令会被单独处理：工具返回截断后的摘要，保留退出码、stdout 字符数和安全的 artifacts 引用，避免 Cookie、relay 信息或敏感参数回到对话；普通失败则显式标记 `failed`，防止 CLI 非零退出被误判成功。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java)

viewport 发布是浏览器工具与普通 CLI 工具的重要差异。`BrowserCliSupport` 从 stdout 中裁出包含 `{...}` 的 JSON，若含 tree 或 url 就通过 viewport 事件发布并把 tree 放入结果字段；若含 `imageBase64`，则上传为 PNG artifact，并在字段中给出 `artifactRef`，上传失败时明确写 `image_upload_failed`，避免模型误以为已经拿到图片。Sources: [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java)

工具层还统一了超时和产物捕获口径。`BrowserCliSupport` 提供 `browserTimeout()`、`remainingMillis()` 和 artifact materialization；`BrowserTool` 在执行 CLI 前用 `CliArtifactCaptureCoordinator` 规划捕获目录，执行后把 CLI 报告的文件与工作区扫描结果合并。下载命令之所以要求显式 `--output`，正是为了让产物归属与并行隔离在 CLI 入口处就成立。Sources: [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java), [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

## 安全边界与命令治理

浏览器遥控本质上是高权限能力，因此边界设计分散在多个层次。扩展层控制 Chrome 权限与 relay URL；握手层把配对 token 解析为 userId；适配层按 userId 选择唯一连接并校验 rpc 归属；领域策略限制允许动作和最大超时；工具层对敏感命令与产物引用做脱敏。Sources: [manifest.json](Cute-BrowserStack/browser-extension/manifest.json), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts), [BrowserRelayHandshakeInterceptor.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayHandshakeInterceptor.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java)

| 边界 | 实施位置 | 检查内容 | 失败表现 |
|---|---|---|---|
| 浏览器权限 | `manifest.json` | debugger、tabs、cookies、downloads、`<all_urls>` | 扩展无法调用对应 Chrome API |
| Relay URL | `background.ts` | 仅 `ws:` / `wss:`，拒绝旧本地 `/ext` 端点 | 不建立连接并进入重连逻辑 |
| 扩展握手 | `BrowserRelayHandshakeInterceptor` | token 能否解析为 userId | 握手拒绝 |
| CLI RPC | `InternalBrowserRpcController` | `X-Adapter-Secret` 或 loopback | `unauthorized` |
| 命令白名单 | `BrowserRelayCommandPolicy` | action 是否在允许集合内 | `unsupported` |
| 超时上限 | `BrowserRelayCommandPolicy` | 默认动作 60s，截图 30s，等待下载最多 180s | 收敛到有效 timeout |
| RPC 归属 | `BrowserRelaySocketAdapter` | userId、connectionId、rpcId 同时匹配 | 忽略结果或失败挂起调用 |

Sources: [manifest.json](Cute-BrowserStack/browser-extension/manifest.json), [background.ts](Cute-BrowserStack/browser-extension/src/background.ts), [BrowserRelayHandshakeInterceptor.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/BrowserRelayHandshakeInterceptor.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java), [BrowserRelayCommandPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/browser/policy/BrowserRelayCommandPolicy.java), [BrowserRelayCommandPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/browser/policy/BrowserRelayCommandPolicy.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java)

领域命令白名单当前包含 `exec`、`navigate`、`tabs`、`cookies`、`screenshot`、`close-window`、`set-file-input`、`insert-text`、`bind`、network capture、`wait-download`、`cdp` 与 `frames`。这不是简单的“允许浏览器自动化”，而是把扩展愿意执行的动作收敛成可审计集合；任何不在集合内的 action 会在 relay 适配层被拒绝。Sources: [BrowserRelayCommandPolicy.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/browser/policy/BrowserRelayCommandPolicy.java), [BrowserRelaySocketAdapter.java](Cute-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/browserrelay/adapter/BrowserRelaySocketAdapter.java)

## 前端工具目录如何看见 OpenCLI

前端不是运行时执行 OpenCLI 的地方，而是消费 OpenCLI manifest 的展示与任务入口。`generate-opencli-catalog.mjs` 读取 `Cute-BrowserStack/adapter-host/cli-manifest.json`，结合脚本内置的站点中文标题、描述、分类与免登录集合，生成 `ui/src/pages/ToolCatalog/openCliCatalog.generated.ts`。生成时还会校验 manifest 是否缺少指定站点、免登录集合是否都有展示元数据，以及是否存在重复命令。Sources: [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs)

生成后的每个站点包含 `site`、`title`、`description`、`category`、`iconKey`、可选 `requiresLogin` 与命令数组；命令数组从 manifest 投影出 `name`、`description`、`access`、`browser` 与 `args`。这意味着前端看到的 OpenCLI 能力是 manifest 的有损展示视图：它足以做发现、筛选和任务表单，但真正的执行语义仍以 CLI 与 Skill 契约为准。Sources: [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs), [cli-manifest.json](Cute-BrowserStack/adapter-host/cli-manifest.json)

## 排障矩阵

排障时应先判断故障属于“命令面表达错误”“CLI 环境问题”“连接/鉴权问题”还是“页面语义问题”。这个分层很重要，因为同一种 `browser_offline` 或 `not_found` 表象，可能分别来自扩展未连接、bsk 网关拒绝、session 名不一致、页面 ref 过期或选择器歧义。Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

| 症状 | 优先怀疑层 | 证据来源 | 建议动作 |
|---|---|---|---|
| `opencli_unavailable` | Java 配置 | `cute.opencli.enabled`、CLI port 是否存在 | 检查 OpenCliProperties 与运行时装配 |
| `bsk_surface_unavailable` | bsk 命令面配置 | `bskPrefixArgs` 是否为空 | 配置 bsk CLI 入口参数 |
| `browser_offline` | 连接层 | `BrowserBskConnectionPort` 或旧 relay online 判断 | 让用户打开并登录浏览器连接，确认后再重试 |
| `unauthorized` | HTTP RPC 鉴权 | `X-Adapter-Secret`、请求来源 | 检查 `cute.browser-relay.internal-rpc-secret` 或 loopback |
| `not_found` / `stale_ref` | 页面引用 | OpenCLI target envelope | 重新 `state`，不要复用旧 ref |
| `selector_ambiguous` | 选择器 | `error.candidates` | 加 `--nth` 或收窄选择器 |
| 点击后页面没变 | 任务验证 | `match_level`、后条件 | `wait` 后用 `get value`、`state` 或 URL 验证 |
| 下载找不到文件 | 产物归属 | `--output` 与 artifacts | 使用任务专属目录，检查 `artifacts` / `artifact_failures` |

Sources: [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [BrowserTool.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserTool.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java), [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [SKILL.md](runtime/skills/opencli-browser/SKILL.md)

## 下一步阅读

如果要继续沿着浏览器能力向下读，建议先看 [Skill Runtime 与程序性记忆](./17-skill-runtime-yu-cheng-xu-xing-ji-yi.md)，理解 `SKILL.md` 如何进入 Agent 行为；再看 [工具发现与 MCP 集成](./16-gong-ju-fa-xian-yu-mcp-ji-cheng.md)，把 `opencli list` / manifest 发现机制放回工具生态；关注 viewport 与前端呈现时可转到 [React 工作台与流式渲染](./25-react-gong-zuo-tai-yu-liu-shi-xuan-ran.md) 和 [请求流与 SSE 事件流](./8-qing-qiu-liu-yu-sse-shi-jian-liu.md)；部署和鉴权细节则留给 [配置体系与认证安全](./30-pei-zhi-ti-xi-yu-ren-zheng-an-quan.md)。这类阅读顺序能把本页的浏览器链路分别接回技能、工具发现、事件流与安全配置四个相邻主题。Sources: [SKILL.md](runtime/skills/opencli-browser/SKILL.md), [generate-opencli-catalog.mjs](ui/scripts/generate-opencli-catalog.mjs), [BrowserCliSupport.java](Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/browser/BrowserCliSupport.java), [InternalBrowserRpcController.java](Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/browser/InternalBrowserRpcController.java)