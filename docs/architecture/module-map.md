---
title: 模块边界地图
type: explanation
status: active
owner: wwz
created: 2026-11-29
last_reviewed: 2026-12-15
verified_commit: 86e17304
scope: Java 多模块 + ui + cute-tool + db
source_zread: 2026-11-29-111909
supersedes:
superseded_by:
---

# 模块边界地图

> 本文基于 `docs/architecture/README.md` 的实证基线和 zread 快照重排；当前 HEAD `86e17304` 已核对 `pom.xml` 模块声明。

## 它解决什么问题

这个项目不是单体，也不是标准微服务。它的边界由“运行时职责”和“Java DDD 分层”两套切面共同决定。本文回答：有哪些顶层模块、各自允许依赖谁、哪些边界不能越界。

## 证据基线

- 代码基线：`86e17304`
- 核对日期：2026-11-29
- 主要代码入口：
  - `pom.xml`
  - `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/cancel/ActiveAgentRunRegistry.java`
  - `Cute-agent-trigger/src/main/java/org/wwz/ai/trigger/http/AiAgentController.java`
  - `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/execute/AgentExecuteStrategy.java`
- 关键数据表 / 事件字段：模块边界不直接绑定表；关注 `SseEmitter` 只在 trigger、domain 只依赖端口
- 保护测试：
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/SpringRuntimeBoundaryTest.java`
  - `Cute-agent-app/src/test/java/org/wwz/ai/test/domain/ExecutionLedgerBoundaryTest.java`
- 已知漂移：旧文档中的 `ReactAgentExecuteStrategy` 已不存在，当前入口是 `AgentExecuteStrategy.java`。

## 运行时边界

| 运行时 | 目录 / 入口 | 职责 | 不负责 |
|---|---|---|---|
| React Workbench | `ui/` | 对话、时间线、工作区、产物预览、GenUI | 不持有执行事实真相 |
| Java Agent Runtime | `Cute-agent-*` Maven 模块 | 会话、Agent 编排、HITL、Ledger、工具调度 | 不直接渲染前端，不实现重型 Python 工具 |
| Python Tool Runtime | `cute-tool/` | DeepSearch、RAG、NL2SQL、沙箱、文档生成、文件服务 | 不拥有用户账号体系 |
| Browser Capability | Cute-BrowserStack / OpenCLI / 扩展 | 遥控本机浏览器，回传页面状态与操作结果 | 不作为持久化事实源 |
| MySQL / File Store | `db/`、`cute-data/` | 执行事实、业务数据、产物引用与文件 | 不负责业务编排 |
| Eval Service | `evals/agent/` | case、trace、评分、报告、gate | 不进入生产请求链路 |

## Java 后端模块边界

| 模块 | 依赖的内部模块 | 角色 |
|---|---|---|
| `Cute-agent-app` | case, trigger, infrastructure | 启动与装配根 |
| `Cute-agent-trigger` | api, case, types | HTTP / SSE 入口适配 |
| `Cute-agent-case` | api, domain, types | 应用服务与用例编排 |
| `Cute-agent-domain` | types | 领域模型、端口、规则 |
| `Cute-agent-infrastructure` | domain, types | 反向实现 domain Port |
| `Cute-agent-api` | 无 | 共享 API 契约 |
| `Cute-agent-types` | 无 | 通用类型 |

依赖方向：`app → trigger → case → domain → types`；`infrastructure` 反向实现领域端口。

注意：Maven `groupId = cn.bugstack.ai`，Java 包根是 `org.wwz.ai.*`；`case` 模块包名是 `org.wwz.ai.application.*`，不是 `org.wwz.ai.case.*`。

### 会话读路径职责（2026-12-15）

- `Cute-agent-domain/.../ledger/ExecutionLedgerQueryService.java` 暴露按 `turnId`
  直查整轮 run（`queryRunsByTurnId`）、按 `requestId` 查 run 摘要，以及按
  `childSessionId` 批量读取会话视图、直接派发和按状态拆分后台任务的端口。
- `Cute-agent-infrastructure/.../ExecutionLedgerReadRepository.java` 与
  `MyBatisTasklistPersistence.java` 把上述查询落到现有的 session/run/tool/background
  mapper；`queryDirectSubagentIds`、`querySessionViewsByIds`、
  `queryDirectSubagentDispatchesByChildSessionIds`、`findActiveBackgroundTasks...`、
  `findBackgroundTasks...ByChildSessionIds`、`findTerminalUnboundBackgroundTasks...`
  都是按边界收敛后的定向查询，不再要求调用方先拉 500 条全量再内存筛选。
- `Cute-agent-case/.../conversation/SubagentDirectoryApplicationService.java` 负责把
  运行中名册与已结束分页拆开：主会话快照只需运行中名册 + 当前行涉及的子会话条目，
  已结束页只补当前页元数据；`SessionProjectionService` 按 `requestId` / `turnId`
  直接定位轮次，不再翻页扫描最多 5000 个 run。
- `Cute-agent-domain/.../tool/workspace/WorkspaceProvider.java` 提供按层目录、
  内容下发和监听的统一端口，`LocalFsWorkspaceProvider.java` 是本地实现；
  `WorkspaceProviderRegistry` 按 `providerId` 选实现，`AgentWorkspaceController` /
  `WorkspaceFileApplicationService` 只透传查询参数，不把目录扫描逻辑上移到应用层，
  也不感知宿主机 `Path`。

## 关键不变量

1. `SseEmitter` 只出现在 `trigger`，`case` 只面向协议无关的流端口。
2. Mapper XML 只绑定 infrastructure，不允许指向 domain。
3. domain 不直接建 `OkHttpClient`，不注入 MyBatis，不调用 `SpringContextHolder.getBean`。
4. Ledger 领域服务通过 `IExecutionLedgerReadRepository` / `IExecutionLedgerWriteRepository` 访问持久化。
5. POST 提交通道与 GET SSE 观察通道解耦；GET 不创建 run。
6. 终态以账本为准，不以单条 live 帧为准。

## 已知偏差

- `RunReactLoopNode` 目前位于 `domain/agent/service/execute/react`，属于 CLAUDE.md 中“延期区仍承载主链路”的结构性技术债。
- `CuteConfig` 是 domain 内的 `@Configuration`，绑定大量 `@Value`，属于历史遗留的装配边界；旧名 `ReactorConfig` 当前代码中不存在。
- `docs/architecture/*.html/json` 图表冻结在旧代码基线，重新生成前不要当最新事实。

## 证据

- 模块依赖：`pom.xml`、`docs/architecture/README.md` 第一节。
- 边界守卫：`SpringRuntimeBoundaryTest`、`Mapper XML namespace` 扫描。
- 运行时职责：`docker-compose.yml`、`scripts/start-all.ps1`、`cute-tool/server.py`、`ui/vite.config.ts`。
- zread 线索：`6-yi-gou-duo-fu-wu-jia-gou-zong-lan.md`、`7-java-hou-duan-ddd-fen-ceng.md`。
