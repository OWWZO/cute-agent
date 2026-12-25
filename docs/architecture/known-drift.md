---
title: 已知文档漂移
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-22
verified_commit:
scope: docs + architecture diagrams
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 已知文档漂移

> 2026-12-10 复核：工具/思考事件的 resultMap 条目已改为准确描述——新帧扁平化、
> 旧信封读写兼容已全部移除，不再保留旧账本适配。当前工作区改动未提交，因此
> `verified_commit` 留空，以“证据基线”中的日期和代码入口为准。

> 第 36 轮补充：`docs/architecture/02-runtime-request-path.json` 与对应 HTML 图仍写着旧策略 bean `reactAgentExecuteStrategy`；当前代码只有 `agentExecuteStrategy`，链路差异由 `AgentExecuteStrategy` 内部按 `agentType` 选择。冻结图不作为当前调用链事实源。

> 2026-12-14 补充：旧文档里“一个 Session 独占一个 Agent Window”的描述已过期。当前 BSk 是 **Window 1:N Session**：默认窗口复用，Session 用标签组区分；`session start` / `tool.session_start` 已删除，会话只由 `tool.session_ensure` 隐式创建。以 `docs/architecture/browser-relay.md` 和 `Cute-BrowserStack/BrowserSkill/apps/extension/src/session-manager/window-manager.ts` 为准。

> 2026-12-14 补充：`SubAgentsPanel` 曾注释“会话树按钮不依赖已结束子 Agent”但实现里在名册为空时整块 `return null`，
> 现已拆分为独立树按钮与可隐藏胶囊；名册改为会话级 `state.subagents` 权威投影。
> 同时新展示链路已退役 `runKind=background_wake` / `resume_` 前缀推断，改读持久化 `turn_origin` 与结构化 `turnId`；
> 旧历史缺列只允许读取侧做最小归一化兜底。

> 2026-12-15 补充：普通执行轨迹按需加载与三条读路径优化已落地，
> “切换会话全扫 2000 文件”“翻已结束目录每页合并三路各 500 条”“老轮次最多扫描 5000 个 run”
> 都是已替换的旧实现。单轮“回放本轮执行轨迹”仍按其独立契约返回 `subSessions` 树，
> 不能用它推断普通子 Agent 面板也做递归预取。

> 2026-12-17 补充：`conversation.chatList`、`CHAT.Task`、`CHAT.ChatItem`、
> `CHAT.SessionTurnSummary` 以及它们的适配器（`conversationRowTask` /
> `rowsToChatItems` / `legacyToolCardModel` / `panelTaskModel` /
> `hitlDockModel` / `turnGroups` / `agentPreviewState`）已全部删除。
> 任何仍按这些名字描述“当前链路”的文档都过期，以
> `docs/architecture/timeline-render-contract.md` 与
> `docs/plans/archive/2026-12/2026-12-16-canonical-single-source-legacy-removal-plan.md`
> 为准。精品详情不再从 `replayFrames` 拼展示，改读
> `GET /api/agent/featured-conversations/{featuredId}/rows` 的 canonical 行快照；
> 精品详情响应只有轻量摘要 `history`，不存在 run 级 replay 端点。

> 2026-12-18 补充：`SessionFileContextFormatter` 与 `turnFileContext` 已删除，
> 新 run 不再向用户正文前插入平行 `file_context` 清单。附件位置改由正文
> `[Image #N]` / `[File #N]` 占位符承载，后端展开为 `[asset:N ...]` 写入
> `AgentContext.modelQuery`。任何仍描述“附件清单消息必须存在”的文档都过期，
> 以 `docs/architecture/workspace-and-artifacts.md` 和
> `docs/plans/archive/2026-12/2026-12-18-composer-asset-placeholder-protocol-plan.md` 为准。

> 2026-12-22 补充：工作区五文件工具（`workspace_read / write / edit / glob / grep`）已按 ZCode
> 语义对齐入参/出参并移除旧参数别名与旧配置项；旧历史工具结果**不做迁移、不做兼容读**，
> 旧会话的旧 diff 可能无法按新结构完整展示，这是用户已接受的取舍。
> 与 ZCode 的有意差异见下方“工作区五工具与 ZCode 的有意差异”一行，不再把旧
> `path/start_line/line_count/regex/case_sensitive/diff` 契约或 `UnifiedDiffBuilder` 当现状。

> 2026-12-22 补充（工具命名与入参契约）：原生工具对外 canonical 名称已统一为 snake_case
> （如 `agent`、`task_stop`、`web_search`、`image_generation`），旧 PascalCase / `_tool`
> 名称只通过 `ToolNameAliases` 作为入口与读取边界 alias，不再有双注册、双 schema 或旧执行链路；
> 模型看到的工具列表与 schema 只含 canonical 名称。外部 MCP 工具继续使用
> `mcp__server__tool`，不参与改名。历史账本/子 Agent 配置中的旧名由
> `20261222_tool_name_snake_case.sql` 迁移，未知值不动。`docs/plans/active/2026-12-15-tool-contract-quality-alignment-plan.md`
> 中“本轮不重命名任何工具”只代表当时范围，后续命名统一以本轮计划
> `docs/plans/archive/2026-12/2026-12-22-tool-contract-alignment-and-naming-plan.md` 为准。
> 本轮也不统一模型可见输出 envelope：Agent / Web 工具仍保留各自业务字段，`ToolResultPayload`
> 的成功/失败结构不变。

## 它解决什么问题

这个项目里有些文档、图表、快照曾经有用，但不能直接当当前事实。本文集中列出它们，避免新人或 Agent 误用。

## 证据基线

- 代码基线：2026-11-30 工作区改动（未提交）
- 核对日期：2026-11-30
- 主要代码入口：
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
  - `Cute-agent-app/src/main/resources/db/schema.sql`
  - `docs/zread/2026-11-29-111909/wiki.json`
- 关键数据表 / 事件字段：漂移主要影响类路径、图表快照、zread 初稿与 schema 结论
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/ledger/ConversationHistoryReplayServiceRunCapTest.java`
- 已知漂移：本文本身就是漂移登记处，不记录“无漂移”。

## 漂移清单

| 对象 | 状态 | 风险 | 处理方式 |
|---|---|---|---|
| 根 CLAUDE.md 模块依赖方向 | 待同步 | 入口写成 domain 依赖 infrastructure，容易引入反向引用 | 以各模块 pom.xml 和 [模块地图](module-map.md) 为准，infrastructure 依赖 domain 并实现其端口 |
| `docs/zread/2026-11-29-111909` | 一次性初稿归档 | 内容来自 README 引导和模型理解，未逐条核代码 | 只当能力线索；正式文档需重核并写 `verified_commit` |
| 旧 `file_context` 清单文档与测试指针 | 已退役 | 仍按 `SessionFileContextFormatter` / `turnFileContext` 描述当前链路会误导模型注入顺序 | 改读正文 asset token 协议；历史测试指针从 `test-suite-map.md` 移除 |
| 项目内 `.zread/wiki/` | 已删除 | 旧路径已不存在 | 不再读取；正式保留位置为 `docs/zread/` |
| `docs/architecture/*.html/json` | 冻结在 `45369960b...` | 图表与当前 HEAD 存在差距 | 重新生成前只作历史视图 |
| `docs/architecture/runtime/*.html/json` | 冻结在 `45369960b...` | 状态所有权和调用链可能已变 | 以 `runtime/README.md` 正文和当前代码为准 |
| `docs/architecture/README.md` 第五节 | 记录旧偏差 | 其中部分问题可能已修复 | 标为历史核查结果，不直接当现状 |
| `CLAUDE.md` 中“延期区禁止新增主链路” | 规则意图与代码现状不一致 | `RunReactLoopNode` 仍在 react 延期区 | 按过渡态处理，不物理迁移 |
| zread 第 28 页“数据库 Schema 与迁移” | 生成失败，已从大纲移除 | 缺失数据库专题素材 | 人工从 `schema.sql`、迁移、Mapper 生成正式文档 |
| 历史 `*_PLAN.md` / handoff | 过程材料 | 与当前契约可能冲突 | 只在历史上下文中读，不进入正式事实层 |
| 旧 E2B 计划里的 `connect_or_create` / “404 就 create 新沙箱” | 已废弃策略 | 会掩盖 paused 与生命周期故障，并制造孤儿沙箱 | 以 `docs/reference/e2b-user-sandbox-lifecycle-contract.md` 为准：只有明确 404 才 `LOST`，已有绑定禁止 create |
| `docs/zread/2026-11-29-111909/23-dai-ma-sha-xiang-yu-e2b-ji-cheng.md` 的状态图 | 旧稿 | 仍写 `FS_ONLY_PAUSED --> CREATING: resume gone then recreate` | 不据此实现；生命周期以 `docs/reference/e2b-user-sandbox-lifecycle-contract.md` 为准 |
| `2026-11-28` 子 Agent 预览身份计划里的“previewIdentity 优先” | 已扩展 | 与当前“来源会话优先、快照兜底”冲突 | 以 `2026-11-30` 根治计划和 `docs/reference/agent-preview-identity-snapshot-contract.md` 为准 |
| 旧文档中的 `ReactAgentExecuteStrategy` | 类名已不存在 | 按它搜索会失败 | 当前入口是 `Cute-agent-case/.../execute/AgentExecuteStrategy.java` |
| zread 长期记忆 / Skill / DeepSearch / RAG / NL2SQL / E2B / DocGen 专题 | 部分核 | 只能作为能力线索，不能当当前事实 | 已落到 `docs/product/capability-map.md` 与 `docs/reference/tools-and-subagents.md` 的线索表 |
| zread GenUI 画布与 3D 展示 | 初稿归档，已有正式落点 | 初稿仍不能当事实源 | 画布看 `docs/reference/canvas-publish-contract.md`，3D 看 `docs/reference/genui-3d-preview-contract.md` |
| 旧文档“DataAgent 初始化失败即 `enable=false` 永久关闭” | 已过期 | 会把瞬时连接失败误判为永久不可用 | 当前是 `CapabilityState` 状态机：瞬时失败 `DEGRADED` 并重试，永久失败 `DISABLED` |
| 旧文档“`start-all.ps1` 固定 `Start-Sleep 2` 猜就绪” | 已过期 | 冷启动仍可能让后端先于 Python 初始化 | 当前按 `GET /health` / `/actuator/health` 探测，并确认端口所有者已更换 |
| 旧文档“新建任务立即生成已提交会话” | 已过期 | 首条消息可能写进上一个会话 | 当前 `ConversationDraft` + 不可变 `ConversationTarget`，首条发送才提交 |
| 旧“智能问数”独立整页 | 已下线，`dataChatList` / `DataDialogue` 已删除 | 旧页与主对话原子工具会形成两套事实源 | 新建问数统一走主对话 `list_data_sources` / `recall_schema` / `get_model_schema` / `run_sql`；历史 dataAgent 会话也由 canonical 行渲染，没有账本行时显示空态 |
| 旧文档把 `get_data` 当当前取数工具 | 已过期 | 按旧工作流会找不到工具卡，也不知道召回与表结构要先查 | `get_data` 已下线；SQL 由 Agent 手写，`run_sql` 只负责校验、执行与落盘 |
| 旧文档把 `run_sql` 的 CSV 当自动打开的文件 tab | 已过期 | 会绕过问数阶段条与图表 | `run_sql` 固定打开 `data-query` 任务 tab；CSV 只作为面板内下载入口 |
| 工具/思考事件的旧多层 `resultMap` 信封 | 已彻底移除（2026-12-10）：生产端 0 写入，读取端也不再遍历 `resultMap` 链 | 旧持久化帧不再兼容；专用卡新帧改用显式 `stage` | 读取统一走 `StreamPayloadResolver` 的扁平 `eventData` / `stage` / `toolResult`；新代码不得再新增 `resultMap` 深度猜测；退役记录见 `2026-12-09-resultmap-retirement-typed-stream-event-plan.md` |
| `SubAgentsPanel` 旧注释与实现不一致（空名册整块返回 null） | 已修复（2026-12-14） | 仅凭旧注释会以为树按钮已常驻，实际展开轨迹前可能消失 | 以当前 `SubAgentsPanel.tsx` 为准：树按钮独立于 `items.length`；名册权威源为 `state.subagents` |
| 旧文档里的 Agent 模型面字段 `ok` / `tool` / `agentCreated` / `resumable` / `retryable`、`status=running` / `status=rejected` 及旧中文 ACK 文案 | 已过期（2026-12-14） | 按旧字段实现会重新制造模型误判“后台已结束”或前端无法识别新回执 | 当前契约见 `docs/architecture/runtime/subagent-spawn.md` 与 `docs/reference/tool-catalog.md`：前台 `completed`、后台 `async_launched + isAsync + backgroundTaskId`；旧数据只读兼容 |
| 旧 `TaskStop` 文档里的 `task_id` 主参数、`agent_id` + `recursive` 模型参数、旧 `SendMessage` 的 `ok/queued/resumed` 返回 | 已过期（2026-12-16，2026-12-21 兼容期修订，2026-12-22 命名统一） | 模型面按 `task_id` 会误导为内部任务行 ID，实际需要稳定寻址子 Agent；旧 `recursive` 不再扩大停止范围 | 当前 `task_stop` 模型 schema 用 `oneOf` 约束 `agent_id`（子 Agent 的 `agentId`）或 `session_id`（shell 会话）恰好二选一（不加 `not`），旧 `task_id` 仅执行入口 deprecated alias 并记录 WARN 日志（schema 不暴露），不解析 `recursive`；停止操作在同一锁内查行+校验+落终态；`send_message` 输出 `status/messageId/agentId/delivery/message/taskId`，`agent_list` 保留但禁止轮询等待 |
| 移植 ZCode 时可能引入的 `outputFile` / `canReadOutputFile` / `cute-agents/<session>/<agent>/` 临时产物 | 本仓库明确不移植 | 会与现有任务表/Inbox/SSE 形成第二套状态事实源并污染用户目录 | 不写 `metadata.json` / `output.txt` / `task.output`；后台状态只走 `ai_agent_background_task`、Session Inbox、SSE 与前端投影 |
| `runKind=background_wake` / `resume_` 前缀推断轮次来源 | 新链路已退役（2026-12-14），仅保留旧数据只读兜底 | 按旧文档实现会重新引入前后端语义漂移 | 新链路只消费 `turn_origin` / `turnHeader.origin+originMeta` 与结构化 `turnId`；记录见 `2026-12-14-zcode-agent-roster-and-background-result-alignment-plan.md` |
| `runtime/skills/bsk-browser/SKILL.md` 的 `tab select --tab-id` 写法 | 已修正（2026-12-13） | skill 与 CLI 参数模型相反，模型照写必然 `unknown option '--tab-id'` | 以 `Cute-BrowserStack/adapter-host/src/bsk-cli.ts:1574/2938` 为准：`--session` / `--tab-id` 是全局参数，必须放在子命令前；`tab select <id>` 收位置参数，`tab create` 用 `--url` |
| 把“回放”混成同一概念（`ReplayDisclosure`、`/turns/{turnId}/replay`） | 已澄清（2026-12-15，2026-12-17 收口，2026-12-21 兼容期修订） | 容易误以为展示回放会重新执行模型/工具，或另建一套渲染组件 | `ReplayDisclosure` 只是历史展开/补拉；普通会话的 run 级 replay 已删除，前端不再按 run 补拉；精选会话的旧端点 `GET /api/agent/featured-conversations/{featuredId}/runs/{requestId}/replay` 恢复为 deprecated 兼容期（返回 `Deprecation: true` 与 `Link` 头，前端仍走 `/rows`）；`/turns/{turnId}/replay` 是只读单轮展示回放树，前端必须复用 `conversationProjectionStore` 归约与 `ConversationTurnView` / `AgentDetailPanel` 组件，契约见 `architecture/timeline-render-contract.md` 7.18 |
| 迁移目录双轨（`db/migrations/` 与 `Cute-agent-app/src/main/resources/db/migrations/`） | 未收敛（WP-18 延后，需单独 PR + 停机窗口） | 没有自动执行器与启动校验；新环境按时间顺序手工执行容易漏脚本，裸 `ALTER TABLE` 重复执行会报错 | 当前仍以两处目录 + `schema.sql` 为准；2026-12-21 新增迁移为 `db/migrations/20261221_external_event_version_and_processing.sql`、`db/migrations/20261221_dialogue_run_heartbeat.sql`、`Cute-agent-app/src/main/resources/db/migrations/20261221_session_title_source_backfill_fix.sql`。Flyway 接入与目录合并待专项排期 |
| 旧 `docread/paths.py` 与 import 时创建 `~/.cute-docgen` | 已替换（2026-12-21） | 工具退役后路径模块仍在，导入 docread 就会在用户 home 建目录 | `paths.py` 已合并进 `cute_tool/tool/docread/service.py`（只保留 `image_ocr` 所需最小路径解析）；`cute_tool/util/file_paths.py` 不再在 import 时 `mkdir` |
| 旧文档把 OpenUI legacy spec 当首屏静态依赖 | 已替换（2026-12-21） | 112KB `spec-legacy.json` 随首屏打包，不可渲染程序还要双 parser 全量解析 | `spec-legacy.json` 改为官方 parser 失败后动态 `import()`，首屏 chunk 不再包含 legacy spec；加载期间不把历史程序送进付费修复 |
| 旧文档中的“切换会话/文件事件自动全量扫描 workspace tree（默认 2000 文件、12 层）” | 已替换（2026-12-15，2026-12-16 校准） | 照旧实现会在每次切换或漏帧时重扫整棵工作区，拖慢大文件会话 | 当前只在右侧目录浏览器真正打开时按层请求 `files/tree?maxDepth=1&includeDirectories=true`；展开目录才请求下一层，watcher notice 只刷新受影响目录；解析单个文件用 `files/stat`，完整 `sessionWorkspaceFiles` 只保留为显式能力 |
| 旧文档把 `workspace_file` / `workspace.changed` 写成文件树/预览的当前失效源 | 已替换（2026-12-16） | 旧链路依赖 Agent 事件订阅存活，根 run 结束后后台子 Agent 写文件不会刷新；按旧文档实现会复活已删除协议 | 当前文件树/预览只消费 `workspace.watch`：前端为根目录和展开目录注册 `POST /api/agent/workspace/watch`，文件系统 watcher 通过 canonical `/rows/stream` notice 下发；旧端口、适配器、打印器、前端解析和测试已全部删除 |
| 旧文档把 `WorkspaceStore` / `WorkspaceFileWatcher` 写成两个独立端口 | 已替换（2026-12-16） | 监听入口接收宿主机 `Path`，云端工作区无法实现；内容固定返回 `Resource`，对象存储无法表达签名 URL | 统一为 `WorkspaceProvider`（list / stat / open / writeArchive / watch）+ `WorkspaceRef` 寻址 + `WorkspaceWatchRegistry` 物理监听去重；内容三态支持本地流、302 重定向、签名 URL |
| 旧文档中的“子 Agent 目录每翻一页都先合并直接子会话、后台任务、派发三路各 500 条” | 已替换（2026-12-15） | 子 Agent 多时翻页会重复读大量与当前页无关的数据 | 当前 `SubagentDirectoryApplicationService` 独立读取运行中名册，已结束页只查 cursor 当前页并按页内 `childSessionId` 补元数据；无子会话终态后台任务只合并第一页；主快照只查运行中名册和当前行涉及条目 |
| 旧文档中的“定位老轮次要按 200 条一页最多扫描 5000 个 run” | 已替换（2026-12-15） | 长会话打开早期轮次会产生大量分页查询 | 当前按 `requestId` 查 run 摘要取 `turnId`，按 `turnId` 调 `queryRunsByTurnId` 直查整轮（含 resume）；只有历史数据缺少 `turn_id` 时才走有界兼容扫描 |
| 把普通子 Agent 懒加载与单轮回放混为一谈 | 已澄清（2026-12-15） | 容易给普通主会话预取全部子 Agent 轨迹，或把单轮回放误改成只拉根轮 | 普通主会话只读自己的 `/rows`，`AgentDetailPanel` 仅在面板打开且非回放时订阅子会话；单轮 `/turns/{turnId}/replay` 仍由独立应用服务按需返回回放树，两者共享渲染但加载边界不同 |
| 旧工具结果字段 `llmObservation` / `base64Image` / `imageMimeType`，以及账本列 `llm_oberserve` | 已替换（2026-12-16） | 按旧字段实现会继续把图片旁挂、丢正文或把二进制写进账本 | 当前模型可见结果是 `ModelContent` 有序内容块；工作记忆存 `content_blocks_json` 完整媒体，账本存 `model_content_json` 审计投影；历史会话数据不保留，迁移见 `db/migrations/20261216_tool_model_content_reset.sql` |
| 工作区五工具与 ZCode 的有意差异（2026-12-22） | 已确认 | 误以为五工具与 ZCode 逐字节/全能力一致，或把旧字段继续带入新代码 | 保留工具名 `workspace_*`；工作区外宿主路径拒绝、写路径拒绝 symlink，但虚拟 `skills/...` 可读可写（映射全局技能库）；图片不做缩放/压缩/重编码，超 20MB 输入或 5MB base64 直接失败；diff 用 `java-diff-utils`，hunk tie-break 可能与 npm `diff` 不同；编码仅覆盖 UTF-8/UTF-16LE/GB2312/GBK/GB18030；`supportsImage` 默认 false；PDF/视频/notebook 解析、`gitDiff`、`perf` 后置 P7；Grep 主引擎为 Rust regex、Java fallback 为 `java.util.regex.Pattern`，lookahead/inline flag 能力不同，ripgrep `glob` 按空白/逗号拆分而 fallback 将整个字符串作为一个 pattern，context 有效时忽略 `-A/-B`；旧历史工具结果不迁移、不做兼容读，旧 Write/Edit/图片结果与旧 diff 不保证可恢复展示 |
| 旧 PascalCase / `_tool` 原生工具名（2026-12-22） | 已统一为 canonical snake_case | 仍按旧名找模型 schema、看板白名单或双写两套注册，会与当前模型可见契约冲突 | 只保留 canonical 工具实例与 schema；旧名仅经 `ToolNameAliases` 在入口/读取边界兼容；历史账本与子 Agent 配置由 `20261222_tool_name_snake_case.sql` 迁移；MCP `mcp__server__tool` 不变；`2026-12-15` 计划中“不重命名”为历史范围 |
| 前端设备标识与请求客户端静态环（2026-12-25） | 已拆除 | `utils/request.ts` 经 `services/agentConversation.ts` 和 `services/index.ts` 回到自身，形成请求层反向依赖；会话服务还持有只返回固定默认值的可变字段 | 固定值集中在 `ui/src/lib/deviceId.ts`，所有 HTTP、SSE、上传及直接 fetch 消费者读取常量；删除 `getDeviceId` 与可变状态，lint 抑制计数同步减少 |
| ActionPanel 内部 provider 引用环（2026-12-25） | 已拆除 | `components/ActionPanel/ActionPanel.tsx` 从目录聚合入口导入 `PanelProvider`，聚合入口又导入 `ActionPanel` | 内部直接引用 `./PanelProvider`；目录 `index.ts` 继续提供公开导出 |

## 处理规则

1. 正式文档优先引用当前代码、测试、配置和 `specs/` 已落地契约。
2. 发现冲突时，先在本文登记，再改正式文档。
3. 旧文档不直接删除；需要替代时写 `superseded_by`。
4. 重跑 zread 不覆盖本文；本文记录每次快照的风险边界。

## 复审节奏

- 每月检查一次。
- 大版本升级、模块拆分、数据库迁移后立即检查。
- 检查脚本报告 active 文档超过 30 天未复审时，优先更新本文。
