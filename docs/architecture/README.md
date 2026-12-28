# Cute-agent 架构文档（代码实证）

> 最后核对：2026-11-29
> 代码基线：`748a4293`（历史静态分析，2026-11-20）；当前 HEAD `86e17304`
> 说明：正文已按当前 `Cute-agent-*` 模块名刷新；本目录下的 HTML/JSON 图表仍冻结在 `4536996`（2026-10-23），重新生成前不要把图表当作最新事实。

> 本目录所有结论以**一手代码**为准：`pom.xml` 依赖、`import`/`package` 分布、注解扫描、Mapper XML `namespace`、配置文件、客户端构造点、守卫测试断言。
> `CLAUDE.md` / `docs/**` / `specs/**` 只作为**待验证的声称**，不一致处已在视图 5 标出。

**证据基线**：正文原始核对 revision `748a4293`；图表证据仍为 `45369960b061b0a18106012063ed7630d859ac33`，属于历史冻结基线。当前 HEAD 为 `86e17304`，未逐条复核的行号引用按历史基线理解，引用前先核对代码。扫描排除 `.claude/worktrees/`（无关 worktree 副本）。

---

## 图表清单

| # | 视图 | 类型 | 文件 | 内容 |
|---|------|------|------|------|
| 1 | 模块分层与静态依赖 | architecture | [`01-module-layers.html`](01-module-layers.html) | 7 个 Maven 模块的 pom 依赖方向、边界收敛、坐标与包名不一致 |
| 2 | 运行时请求链路 | architecture | [`02-runtime-request-path.html`](02-runtime-request-path.html) | SSE 入口 → case 编排 → domain ReAct 内核 → Ledger 落库的真实调用链 |
| 3 | 持久化与数据流 | architecture | [`03-persistence-dataflow.html`](03-persistence-dataflow.html) | Ledger 表群、DAO 绑定、working_memory 投影、namespace 合规核对 |
| 4 | bsk 浏览器后端时序 | sequence | [`04-bsk-browser-sequence.html`](04-bsk-browser-sequence.html) | 021 的 CLI → 网关 → 扩展 → Chromium 时序与协议事实 |
| 5 | as-designed vs as-built 偏差 | architecture | [`05-designed-vs-built.html`](05-designed-vs-built.html) | 声称与实证一致的边界、文档漂移、延期区技术债 |

每张图都是自包含 HTML，支持明暗主题、平移缩放、搜索、语义视图（顶栏章节）、PNG/SVG 导出。JSON 规格与 HTML 同目录，可修改后重新生成。

---

## 一、模块依赖矩阵（依赖配置实证）

| 模块 | 依赖的内部模块 |
|------|---------------|
| `Cute-agent-app` | case, trigger, infrastructure |
| `Cute-agent-trigger` | api, case, types |
| `Cute-agent-case` | api, domain, types |
| `Cute-agent-domain` | **types（唯一下游）** |
| `Cute-agent-infrastructure` | domain, types |
| `Cute-agent-api` | 无 |
| `Cute-agent-types` | 无 |

依赖方向 `app → trigger → case → domain → types`，`infrastructure` 反向实现 domain 的 Port。

**注意**：Maven `groupId = cn.bugstack.ai`（沿用扳手工程模板），但 Java 包根是 `org.wwz.ai.*`；`case` 模块的包名是 `org.wwz.ai.application.*`，不是 `org.wwz.ai.case.*`。

---

## 二、主链路调用事实

```
浏览器 ui/
  POST /web/api/v1/gpt/queryAgentStreamIncr   → AiAgentController          (trigger)
      冲突返回 409 / 繁忙返回 429，成功只回 JSON {accepted, sessionId, requestId}
  GET  /api/agent/session/{id}/stream         → AgentSessionStreamController(trigger)
      观察流，不创建 run；断线靠 lastEventSeq / Last-Event-ID 续传

case:  GptQueryApplicationService.submitAgentQuery
     → AgentDispatchService.dispatch           （取唯一策略 bean：agentExecuteStrategy）
     → AgentExecuteStrategy.execute            （先 hydrate 工作记忆；按 AgentType 选 ReAct / PlanSolve 树）
     → AgentExecuteStrategy.applyHandler       （按链路选对应工厂）
     → DefaultReactAgentExecuteStrategyFactory / DefaultPlanSolveAgentExecuteStrategyFactory.armoryStrategyHandler

domain: RunReactLoopNode                       （ReAct 主循环，位于 service/execute/react 延期区）
      → AgentExecutionRecorder / ExecutionLedgerRunSupport.finishRun
      → IExecutionLedgerWriteRepository        （domain 端口）

infrastructure: ExecutionLedgerWriteRepository → MyBatis Mapper → MySQL
```

`SseEmitter` 只存在于 `trigger`（`SseLifecycleSupport` / `AgentSessionStreamHub`）；case 只面向协议无关的 `AgentSessionStream` 端口。

---

## 三、持久化事实

- **33 个 Mapper XML** 全部位于 `Cute-agent-app/src/main/resources/mybatis/mapper/`
- namespace 分布：21 个 `org.wwz.ai.infrastructure.dao.reactor.*`、7 个 `org.wwz.ai.infrastructure.dao.*`、3 个 `org.wwz.ai.infrastructure.dao.catalog.*`
- **零个**指向 `org.wwz.ai.domain.*`（无边界违例）
- `@MapperScan("org.wwz.ai.infrastructure.dao")` 只扫 infrastructure
- Ledger 核心表：`ai_agent_dialogue_session` / `_dialogue_run` / `_llm_invocation` / `_tool_invocation` / `_artifact` + 6 张 `_tool_output_*`
- 投影表：`ai_agent_working_memory_turn` / `_message` / `_compaction`（run 完成后写，供下一轮 hydrate；前端回放**不读**这些表）
- 已废弃表（`ai_agent_message*` / `turn` / `transcript_block` / `display_event` / `session_memory`）：**无 Mapper、无 DAO、无生产引用**，仅存于 `schema.sql:21-23` 的告警注释与 `docs/dev-ops` 手工清理脚本

### 建表脚本快照与运行库的已知差异

| 差异 | 事实 |
|------|------|
| `ai_agent_openui_repair_intent` | 旧 openui 链路遗留，无代码引用，删表迁移 `db/migrations/20261228_drop_openui_repair_intent.sql`（2026-12-28 已执行，24 行数据已备份后删表） |
| `ai_agent_cuteui_repair_intent` | 有 Mapper，schema.sql 无 DDL（迁移 `db/migrations/20261224`） |
| `ai_agent_visitor_identity` | 已 `RENAME TO user_account`（迁移 `db/migrations/20261005`） |
| `chat_model_info` / `chat_model_schema` / `chat_model_relation` | 由注解式 Mapper 覆盖，无 XML |
| `sales_data` | 仅 `data.sql` 灌数，无 Mapper |

---

## 四、边界收敛：已落实的部分

以下声称**已被代码与守卫测试证实**：

| 声称 | 证据 |
|------|------|
| Mapper namespace 全部绑 infrastructure | 33/33 核对通过 |
| domain 不直接建 `OkHttpClient` | `SpringRuntimeBoundaryTest:67-82` 断言零命中 |
| domain 不用 `JdbcDataProvider` | 同上 |
| domain 不调 `SpringContextHolder` / `getBean` | 同上 |
| `SseEmitter` 只在 trigger | 同上 |
| domain 禁 import mybatis / mybatis-plus / elasticsearch / qdrant / okhttp3 / spring-ai | `SpringRuntimeBoundaryTest:123-136` |
| ledger 领域服务经 Repository 访问持久化 | `IExecutionLedgerWriteRepository` / `IExecutionLedgerReadRepository` |
| 废弃表未接回主路径 | 全仓 grep 无生产引用 |

---

## 五、设计与实现偏差（旧基线 `4536996` 的核查结果）

> 本节记录的是旧基线时的偏差，当前代码可能已经修复；重新生成视图 5 前不要直接当作现状。

### 文档漂移（CLAUDE.md 与代码不符）

| CLAUDE.md 声称 | 代码事实 |
|----------------|----------|
| 五子域为 `runtime / ledger / memory / rag / role` | `domain/agent` 下**无 `role` 目录**（CLAUDE.md 已改为四子域；`role` 代码于 `22f14428` 删除） |
| `ai_agent_visitor_identity` 是 Ledger 核心表 | 已 RENAME 为 `user_account` |
| 存在 `FlowAgentExecuteStrategy` | `execute` 下只有 `react/` 与 `planexecute/` |
| `ReactorConfig` 属 app 装配 | 当前代码已无 `ReactorConfig`，配置入口是 `domain/agent/cute/config/CuteConfig.java` |
| case 有 visitor 子域、`AnonymousVisitorApplicationService` 等 | `application/agent` 下**无 visitor 包** |
| `reactor-client` Python MCP 客户端子工程 | 目录为空 |
| trigger / case / domain 模块文档的 Maven 坐标 | 仍写 `ai-agent-station-study-*` 旧坐标 |
| 模块文档列出 `AgentConversationController` / `AgentMessageController` / `AdminUserAdminController` 等 | 这些类不存在 |

### 延期区仍承载主链路（结构性技术债）

| 事项 | 事实 |
|------|------|
| ReAct 主循环位置 | `RunReactLoopNode` 位于 `domain/agent/service/execute/react`，正是 CLAUDE.md 声称"禁止新增主链路编排"的区域 |
| `CuteConfig` | domain 内的 `@Configuration`，绑定大量 `@Value`，属于历史遗留的装配边界 |
| domain 对 Spring 的依赖 | 26 个文件 import `org.springframework.*`（`@Service` / `@Transactional` / `Environment` / `TaskScheduler`） |
| 当前口径 | `ReactorConfig` 只保留在历史漂移记录；当前配置入口以 `CuteConfig` 为准 |

---

## 六、重新生成

```bash
# 校验（showcase 级：9 项 artifact 检查 + 0 错误 0 警告）
node bin/archify.mjs validate architecture docs/architecture/01-module-layers.json \
  --quality showcase --repo-root . --json

# 交付
node bin/archify.mjs deliver architecture docs/architecture/01-module-layers.json \
  docs/architecture/01-module-layers.html --quality showcase --repo-root . --json

# 浏览器容纳核查（1440×900 / 1600×1000 / 1920×1080 / 2048×1320）
node bin/archify.mjs visual-check docs/architecture/01-module-layers.html --json
```

`archify` 位于 `C:\Users\WWZ\.claude\skills\archify`。

---

## 七、核查状态（如实报告）

| 视图 | showcase 校验 | 1440×900 | 1600×1000 | 1920×1080 | 2048×1320 |
|------|--------------|----------|-----------|-----------|-----------|
| 01 模块分层 | 通过（9/9，0 错 0 警） | 通过 | 通过 | 通过 | 通过 |
| 02 运行时链路 | 通过（9/9，0 错 0 警） | 通过 | 通过 | 通过 | 通过 |
| 03 持久化数据流 | 通过（9/9，0 错 0 警） | 通过 | 通过 | 通过 | 通过 |
| 04 bsk 时序 | 通过（sequence 校验 0 错 0 警） | **纵向滚动 1374px** | 纵向滚动 | 纵向滚动 | 纵向滚动 |
| 05 偏差图 | 通过（9/9，0 错 0 警） | 通过 | 通过 | 通过 | 通过 |

**视图 04 说明**：`sequence` 类型在该渲染器下有固有最小高度（participant 头部 + 消息时间轴 + 图例/导航坞）。用官方示例 `examples/cache-miss-request.sequence.json`（7 participant、12 消息）复现同一现象：1587px，同样超出 900。因此这不是本规格的问题；在 1440×900 下需纵向滚动，1600×1000 及以上为桌面主场景。未使用 `overflow: hidden`、内部滚动容器或缩小字体等手段伪造通过。
