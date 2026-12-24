---
title: 会话身份与能力就绪彻底修复计划
type: plan
status: active
owner: wwz
created: 2026-12-07
last_reviewed: 2026-12-07
scope: ui + trigger + case + domain + infrastructure + cute-tool + scripts
supersedes:
superseded_by:
---

# 会话身份与能力就绪彻底修复计划

> 2026-12-22 王确认免验收，直接归档。

> 目标：把“新建任务后消息写进旧会话”和“Python 未就绪导致向量能力永久关闭”这两个问题，从状态模型上根治，而不是用延时、重试或强制刷新掩盖。
>
> 原则：提交目标用不可变快照；草稿和已提交会话分开；配置意图和运行可用性分开；可选能力失败可恢复；启动用就绪探测而不是固定 sleep。

## 1. 背景与证据

2026-12-07 用 EgoLite 对当前工作区做了一轮真实端到端测试，覆盖最小对话、工具写文件、停止、刷新恢复、并发指导、失败路径、子 Agent 和 HITL。14 个真实 run 中 12 个成功、1 个按预期停止、1 个 HITL 等待后恢复成功，没有 run 卡在 `RUNNING`。

本轮确认的高价值问题：

1. **新建任务竞态**：点“新建任务”后立即提交，消息写进了上一个会话；等 3 秒再提交才正确创建新会话。
2. **启动顺序导致能力降级**：后端在 Python `1601` 就绪前初始化 embedding，连接失败后把 Qdrant/向量能力直接 `enable=false`，进程内不再恢复。
3. **乐观 requestId 产生 404**：新 run 的 timeline 流先用前端乐观 ID 请求，run 行尚未创建时返回 404，随后用真实 ID 重试成功。
4. **校验注解没有 provider**：启动日志出现 `NoProviderFoundException`，pom 中没有 `spring-boot-starter-validation`，DTO 上的 `@NotBlank`/`@Size` 实际不生效。
5. **可选能力日志噪声**：ES 域名解析失败、BSK token 无效、部分 MCP 不支持 `resources/list`，不影响本轮主链路，但会掩盖真正的问题。

证据位置：

- E2E 脚本和截图：`.eval-runs/e2e-20261207-191341/`
- 后端信息日志：`data/log/log_info.log`
- 后端错误日志：`data/log/log_error.log`
- 关键 run：`1796642148424-1448`（工具任务写进旧会话）、`1796642482671-1476`（等待后正确创建新会话）、`1796642516757-8014`（停止）、`sub:3126267ea7344278:1fd93c15`（子 Agent）、`1796642815369-6305` + `resume_1b8cb9be6bc142fb824159f27906c749`（HITL）。

## 2. 根因

### 2.1 会话身份没有单一真相源

当前链路：

- `createNewChat()` 通过 `setCurrentConversation(nextConversation)` 异步更新会话壳。
- `sendMessage()` 在提交时读取 `conversationRef.current`。
- `conversationRef.current` 又是在 `useEffect` 中才更新。
- “新建任务”和“提交”靠得太近时，提交读到旧会话，消息自然写进旧 session。

这不是某一个回调写错，而是“UI 当前显示谁”和“本次提交发给谁”没有绑定在同一个值上。

### 2.2 可选依赖被当成启动强依赖

当前链路：

- `scripts/start-all.ps1` 用固定 `Start-Sleep -Seconds 2` 猜 Python 已就绪。
- `DataAgentInitRunner` 是 `CommandLineRunner`，启动时同步初始化可选能力。
- `DataAgentInitializationApplicationService.prepareVectorCapability` 捕获所有异常，直接 `config.setEnable(false)`。
- 失败后没有重试、没有状态、没有恢复入口；一次瞬时连接失败等于整个进程永久关闭向量能力。

### 2.3 requestId 有两个来源

前端在 POST 返回前就生成了乐观 requestId，并立即用它建立 timeline 流；后端此时还没有 run 行，只能返回 404。POST 返回真实 requestId 后才重试成功。

### 2.4 校验注解是“看起来有、实际没有”

DTO 上有 `@NotBlank`/`@Size`，但类路径没有 Jakarta Validation provider，Spring 不会执行这些约束。注册接口目前靠服务层手写校验兜底，但其他 DTO 没有同样保障。

## 3. 目标与非目标

### 3.1 目标

- 新建任务后立即提交，永远提交到新草稿的 `sessionId`，不会写进旧会话。
- 空草稿不产生持久化会话；首条消息发送时才原子提交会话。
- 后端可以在 Python 未就绪时启动；向量/ES 能力进入 `DEGRADED` 并在依赖恢复后自动回到 `AVAILABLE`，不需要重启 Java。
- 能力状态可观测，至少能通过 Actuator health 或等价接口看到 `qdrant`/`es`/`embedding` 的当前状态。
- 新 run 不再用乐观 requestId 请求 timeline 流，消除启动瞬间 404。
- Bean Validation 要么真正生效，要么彻底移除注解，不保留假契约。
- 每个阶段都有单测、集成测试或 E2E 证据，并同步更新文档。

### 3.2 非目标

- 不改变 Agent 推理、工具调用、子 Agent、HITL 的业务语义。
- 不新增数据库表；能力状态先放进程内，重启后重新探测。
- 不重做整个聊天 UI，只调整“新建任务/草稿/首条发送”的生命周期。
- 不更换模型供应商，不改模型配置和密钥。
- 不把 ES、BSK、MCP 的可选能力变成强依赖。
- 不在本计划内自动 commit 或 push。

## 4. 目标模型与不变量

### 4.1 会话身份

新增两个值对象：

```ts
type ConversationDraft = {
  draftId: string;
  sessionId: string;
  productType: string;
  collaborationMode: "normal" | "cluster";
  mainAgentKey: string | null;
  mainAgentDisplayName: string;
  createdAt: number;
};

type ConversationTarget = {
  conversationId: string;
  sessionId: string;
  productType: string;
  collaborationMode: "normal" | "cluster";
  mainAgentKey: string | null;
};
```

不变量：

1. 一次提交携带自己的 `ConversationTarget`，提交路径不再读“当前会话是谁”。
2. 草稿不是已提交会话；首条消息发送时，草稿原子地转成 `ConversationHistory`。
3. `sessionId` 从草稿创建到 POST 保持不变，后端继续接受前端生成的 sessionId。
4. 空草稿不落库、不出现在最近会话列表；如果 UI 需要占位，只能是本地临时项。
5. `conversationRef` 只服务异步回调、流恢复、stop/inject 等需要“最新状态”的场景，不参与首条提交目标解析。

### 4.2 运行能力

新增能力状态：

```java
enum CapabilityState {
    AVAILABLE,
    DEGRADED,
    DISABLED
}
```

不变量：

1. `enabled` 只表示配置意图，运行期不再被初始化失败改写。
2. `status` 表示运行可用性；查询链路只看 `status == AVAILABLE`。
3. 瞬时失败进入 `DEGRADED` 并安排重试；永久配置错误进入 `DISABLED` 并只记录一次。
4. 重试成功后必须能从 `DEGRADED` 回到 `AVAILABLE`，不需要重启 Java。
5. `forceRefresh=true` 仍然 fail-fast，用于部署时显式重建索引。
6. 可选能力初始化不阻塞应用启动；应用先可用，能力后恢复。

### 4.3 requestId

1. `clientMessageId` 只用于前端乐观 UI 和去重。
2. `requestId` 以 POST 返回值为唯一真相源。
3. POST 返回前不建立 timeline 流；需要“准备中”状态时用本地占位，不用未知 requestId 请求后端。
4. HITL/resume 等已知 requestId 的路径不受影响。

## 5. 工作分解

### Phase 1：会话身份与草稿模型

- [ ] 1.1 新增 `ConversationDraft`、`ConversationTarget` 类型，放在 `ui/src/types/chat.ts` 或独立的 `ui/src/types/conversation.ts`。
- [ ] 1.2 重构 `Home` 会话状态：区分 `activeConversation` 与 `draft`；`createNewChat` 只创建草稿，不立即提交空会话。
- [ ] 1.3 `changeInputInfo` 生成输入时捕获 `ConversationTarget`；`createNewChat` 同步更新必要的 ref，避免同一事件内读到旧值。
- [ ] 1.4 新增 `commitDraft(draft, input)`：首条发送时原子创建 `ConversationHistory`、设置 active、携带 target 提交。
- [ ] 1.5 `ChatView` 输入 effect 调用 `sendMessage(inputInfo)`；`sendMessage` 优先使用 `inputInfo.target`，缺失时才回退 `conversationRef.current` 并记录 warning。
- [ ] 1.6 `useConversationStream` 的 `buildAgentStreamRequest`、乐观 chat、draft controller、SSE URL 全部使用 target，不再从可变 ref 推导首条提交目标。
- [ ] 1.7 `handleStartToolTask` 改为创建草稿并挂 pending files，不直接提交会话。
- [ ] 1.8 会话切换、再次新建、退出登录时明确处理未发送草稿：空草稿直接丢弃；有文本时提示确认。
- [ ] 1.9 补测试：新建后立即提交、连续两次新建、切会话丢弃草稿、工具任务草稿。

验收：

- 点“新建任务”后不等待，立即输入并提交，POST body 的 `sessionId` 必须是新草稿 ID。
- 旧会话不新增 run，侧栏不出现空的持久化“新对话”。
- 现有最小对话、工具任务、刷新恢复 E2E 不回归。

### Phase 2：能力状态机与异步初始化

- [ ] 2.1 新增 `CapabilityState`、`CapabilityStatus`、`DataAgentCapabilityRegistry`；先放 `Cute-agent-domain` 或 `Cute-agent-case` 的合适层，保持依赖方向。
- [ ] 2.2 `DataAgentInitializationApplicationService` 不再直接 `config.setEnable(false)`；返回初始化结果并更新 registry。
- [ ] 2.3 增加异常分类：`ConnectException`/`SocketTimeoutException`/5xx 为瞬时失败；`UnknownHostException`/401/403/配置非法为永久失败。
- [ ] 2.4 `DataAgentInitRunner` 改为 `ApplicationReadyEvent` 后异步执行，或提交到有界 executor；`forceRefresh=true` 仍可同步 fail-fast。
- [ ] 2.5 增加有界重试调度：指数退避 + 抖动，最大间隔建议 5 分钟；永久失败不进入重试。
- [ ] 2.6 `DataAgentQueryServiceImpl`、`TableRagService`、`ChatModelInfoService` 改为检查 `registry.isAvailable(...)`，不再把 `enable` 当健康状态。
- [ ] 2.7 增加 Actuator `HealthIndicator`（项目已有 `spring-boot-starter-actuator`），暴露 `qdrant`/`es`/`embedding` 状态、最近错误和下次重试时间。
- [ ] 2.8 更新 `DataAgentCapabilityDegradeTest`，新增瞬时失败重试、永久失败关闭、恢复后可用、`forceRefresh` fail-fast 测试。

验收：

- 先启动 backend、延迟启动 Python，backend 最终进入 `AVAILABLE`，不需要重启 Java。
- 运行中杀掉 Python，向量路径进入 `DEGRADED` 并走非向量兜底；Python 恢复后自动回到 `AVAILABLE`。
- `/actuator/health` 或等价接口能明确看到能力状态。
- 现有数据 Agent 查询测试不回归。

### Phase 3：Python 就绪与启动编排

- [ ] 3.1 `cute-tool/server.py` 增加轻量 `/health`，返回 API、embedding 模型、sandbox 的就绪状态；如果模型加载昂贵，提供显式 warmup 开关。
- [ ] 3.2 新增 `scripts/lib/wait-http.ps1`（或等价 helper），提供带超时、轮询间隔和失败信息的 `Wait-HttpReady`。
- [ ] 3.3 `scripts/start-all.ps1` 改为依赖图：Python healthy → backend；backend healthy → frontend；eval 可并行或独立等待。
- [ ] 3.4 移除固定 `Start-Sleep -Seconds 2`；超时时打印对应服务窗口标题和排查入口，不启动依赖服务。
- [ ] 3.5 `start-backend.ps1`/`start-eval.ps1`/`start-frontend.ps1` 保持独立可启动，不强依赖 `start-all`。
- [ ] 3.6 补脚本级测试或可重复的 smoke：模拟 Python 延迟启动，验证 backend 不会先失败。

验收：

- 冷启动时 backend 不再在 `1601` 未就绪时初始化 embedding。
- 启动失败时脚本明确告诉用户哪个服务没就绪，而不是只留下红色堆栈。
- 重复执行 `start-all.ps1` 仍等价于重启，不叠加进程。

### Phase 4：requestId、校验与可观测性收尾

- [ ] 4.1 前端把 `clientMessageId` 与 `requestId` 分开；POST 返回前不建立 timeline 流。
- [ ] 4.2 如需兼容旧客户端，后端对未知 run 的 timeline 返回 `RUN_PENDING`/202，而不是 404；新前端仍以 POST 返回值为准。
- [ ] 4.3 审计所有 DTO 上的 `@NotBlank`/`@Size`/`@Pattern`；决定“加 `spring-boot-starter-validation` 并补 `@Valid`”或“删除注解、明确服务层校验”。推荐前者。
- [ ] 4.4 为注册、登录、run stop/inject 等边界补无效输入测试。
- [ ] 4.5 ES：开发环境如不使用则显式 `enable=false`；使用则修 DNS/凭证，并把失败降为一次 WARN + 能力状态，不刷 ERROR。
- [ ] 4.6 BSK：补充 token 过期/无效的明确错误码和“重新连接”引导；把重新配对步骤写入 runbook。
- [ ] 4.7 MCP：不支持 `resources/list` 的服务降为 DEBUG 或跳过探测，减少启动噪声。

验收：

- 新 run 不再出现“乐观 requestId timeline 404”。
- 空白注册请求在边界被拒绝，且错误信息可读。
- 启动日志不再被可选能力噪声淹没。

## 6. 文件级修改清单

### 6.1 前端

| 文件 | 修改 |
|---|---|
| `ui/src/types/chat.ts` | 增加 `ConversationDraft`、`ConversationTarget`；`TInputInfo` 增加可选 `target` |
| `ui/src/pages/Home/index.tsx` | `activeConversation`/`draft` 状态；`createNewChat`、`changeInputInfo`、`commitDraft`、`handleStartToolTask`、会话切换逻辑 |
| `ui/src/pages/Home/WelcomeView.tsx` | 使用草稿而不是空会话渲染欢迎页；发送时提交草稿 |
| `ui/src/components/ChatView/index.tsx` | 输入 effect 传递 target；`conversationRef` 仅保留给异步回调 |
| `ui/src/components/ChatView/useConversationStream.ts` | `sendMessage` 使用 target；`buildAgentStreamRequest`、乐观 chat、draft controller 使用 target；timeline 流延后到 POST 返回 |
| `ui/src/services/agentRun.ts` | 如需要，明确 `clientMessageId` 与 `requestId` 的类型和职责 |
| `ui/src/pages/Home/*.test.tsx` | 新建后立即提交、连续新建、切会话丢弃草稿 |
| `ui/src/components/ChatView/*.test.tsx` | target 传递、timeline 流时序、回退 warning |

### 6.2 后端

| 文件 | 修改 |
|---|---|
| `Cute-agent-domain/.../rag/capability/CapabilityState.java` | 新增能力状态枚举 |
| `Cute-agent-domain/.../rag/capability/CapabilityStatus.java` | 新增状态快照 |
| `Cute-agent-domain/.../rag/capability/DataAgentCapabilityRegistry.java` | 新增注册表、状态迁移、重试时间 |
| `Cute-agent-case/.../dataquery/initialization/DataAgentInitializationApplicationService.java` | 异常分类、返回结果、更新 registry，不再直接改写 `enable` |
| `Cute-agent-app/.../config/cute/DataAgentInitRunner.java` | 改为 `ApplicationReadyEvent` 后异步初始化；`forceRefresh` fail-fast |
| `Cute-agent-app/.../config/cute/DataAgentCapabilityHealthIndicator.java` | 新增 Actuator health indicator |
| `Cute-agent-domain/.../rag/DataAgentQueryServiceImpl.java` | 使用 `registry.isAvailable` 决定向量/ES 路径 |
| `Cute-agent-domain/.../rag/TableRagService.java` | 同上 |
| `Cute-agent-domain/.../rag/service/ChatModelInfoService.java` | 同上 |
| `Cute-agent-infrastructure/.../dataquery/vector/DataAgentInitializerAdapter.java` | 保持探针职责；必要时把异常分类所需信息透出 |
| `Cute-agent-app/src/main/resources/application-dev.yml` | ES 可选化/环境变量化，避免无效 host 每次 ERROR |
| `pom.xml` / `Cute-agent-app/pom.xml` | 增加 `spring-boot-starter-validation`（如选择 Bean Validation 路线） |
| `Cute-agent-trigger/.../AuthController.java` 等 | 补 `@Valid`，审计所有 DTO 约束 |
| `Cute-agent-app/src/test/.../dataagent/*` | 重试、状态迁移、恢复、健康指示器测试 |

### 6.3 Python 与脚本

| 文件 | 修改 |
|---|---|
| `cute-tool/server.py` | 增加 `/health`，返回 API/embedding/sandbox 就绪状态 |
| `cute-tool/cute_tool/api/tool.py` | 如需要，增加轻量 warmup 或健康探针入口 |
| `scripts/lib/wait-http.ps1` | 新增通用 HTTP 就绪等待 |
| `scripts/start-all.ps1` | 用就绪探测替代固定 sleep；按依赖顺序启动 |
| `scripts/start-backend.ps1` | 可选：启动后等待 `/web/health` 并输出就绪状态 |
| `scripts/start-eval.ps1` | 可选：启动后等待 `/docs` 或 `/health` |
| `scripts/start-frontend.ps1` | 可选：启动后等待 `:3000` |

## 7. 测试计划

### 7.1 前端单测

- `createNewChat` 后立即 `changeInputInfo`，`inputInfo.target.sessionId` 必须是新草稿 ID。
- 连续两次新建，两个草稿 ID 不同，旧草稿不污染新草稿。
- 切会话时空草稿丢弃；有文本时确认逻辑可测。
- `sendMessage` 使用 target；target 缺失时回退并记录 warning。
- POST 返回前不建立 timeline 流；返回后使用真实 requestId。

### 7.2 后端单测

- 瞬时异常 → `DEGRADED` + 有下次重试时间。
- 永久异常 → `DISABLED`，不进入重试。
- 重试成功 → `AVAILABLE`，失败计数归零。
- `forceRefresh=true` → 抛错并 fail-fast。
- 查询路径只在 `AVAILABLE` 时走向量/ES。
- Actuator health 输出能力状态。

### 7.3 集成与 E2E

1. 新建任务后立即提交，消息进入新会话。
2. 连续两次新建任务，两个会话不串。
3. 切会话时丢弃/保留草稿符合预期。
4. 最小对话、工具写文件、停止、刷新恢复、指导排队、失败路径、子 Agent、HITL 回归。
5. 先启动 backend、延迟启动 Python，backend 最终恢复 `AVAILABLE`。
6. 运行中杀掉 Python，向量路径降级；重启 Python 后恢复，无需重启 Java。
7. 新 run 不再出现乐观 requestId timeline 404。
8. 空白注册请求被边界校验拒绝。

### 7.4 命令

```powershell
cd ui
pnpm exec vitest run src/pages/Home src/components/ChatView src/services/agentRun.test.ts
pnpm exec eslint src/pages/Home src/components/ChatView src/services/agentRun.ts
```

```powershell
mvn -pl Cute-agent-app -am test -Dtest=DataAgentInitializationApplicationServiceTest,DataAgentCapabilityDegradeTest
```

```powershell
pwsh -NoProfile -File .\scripts\start-all.ps1
```

真实模型 E2E 继续用 EgoLite；CI 使用 Fixture 模型，不把真实模型波动当成运行时回归。

## 8. 文档影响面

| 文档 | 动作 |
|---|---|
| `docs/architecture/request-flow.md` | 更新“草稿提交”“target 快照”“POST 后建 timeline 流”的当前链路 |
| `docs/architecture/agent-ingress-protocol.md` | 更新 `clientMessageId`/`requestId`、new_run/inject/queued 语义 |
| `docs/architecture/runtime/README.md` | 更新能力状态机、异步初始化、健康检查 |
| `docs/architecture/runtime/sse-stream.md` | 更新 timeline 流建立时机，移除乐观 requestId 404 的旧描述 |
| `docs/architecture/known-drift.md` | 登记旧文档中“固定 2 秒启动”“失败即关闭”等已过期说法 |
| `docs/reference/api-catalog.md` | 增加 Python `/health`、能力健康接口（如新增） |
| `docs/reference/test-suite-map.md` | 增加新建任务竞态、能力恢复、启动顺序测试 |
| `docs/guides/runbooks/service-wont-start.md` | 增加就绪探测、DEGRADED 状态、重试与恢复步骤 |
| `docs/product/feature-matrix.md` | 如草稿 UX 用户可见，更新“新建任务”行为 |
| `docs/COVERAGE-MATRIX.md` | 增加本计划覆盖的代码/测试区域 |
| `docs/DOCS-VERSION.md` | 本计划不直接提升全局基线；完成完整审计后再提升 |

## 9. 风险与回滚

| 风险 | 影响 | 缓解 |
|---|---|---|
| 草稿模型改动 Home 核心状态 | 可能影响会话切换、历史加载、刷新恢复 | Phase 1 独立提交；先补回归测试；不改后端 session 契约 |
| 能力状态机改动查询路径 | 可能在可用时误走降级路径 | 统一 `isAvailable`；逐路径测试；保留 `forceRefresh` fail-fast |
| 异步初始化引入线程/调度 | 可能出现重复初始化或并发状态竞争 | 单例 registry + 原子状态迁移 + 有界 executor + 幂等初始化 |
| 增加 Bean Validation | 旧请求可能被新约束拒绝 | 先审计全部 DTO；逐接口补测试；必要时删除不合理注解 |
| 启动等待变长 | 冷启动体验变慢 | 轮询而非固定等待；并行启动无依赖服务；超时信息明确 |

回滚策略：

- Phase 1、2、3、4 各自独立可回滚；不依赖数据库迁移。
- 能力状态在内存中，回滚后恢复当前“启动时初始化”的行为。
- 不修改现有 API 路径和响应字段；只新增健康接口和可选字段。

## 10. 验收标准

- [ ] 新建任务后立即提交，POST body 的 `sessionId` 是新草稿 ID；旧会话没有新增 run。
- [ ] 空草稿不产生持久化会话；侧栏不出现空的“新对话”。
- [ ] 后端在 Python 延迟启动时不会永久关闭向量能力；依赖恢复后自动 `AVAILABLE`。
- [ ] 运行中 Python 重启后，向量能力恢复，不需要重启 Java。
- [ ] 新 run 不再出现乐观 requestId timeline 404。
- [ ] Bean Validation 注解真正生效，或已全部移除；边界测试通过。
- [ ] 现有最小对话、工具、停止、刷新、子 Agent、HITL E2E 全部回归通过。
- [ ] 相关架构、reference、runbook、test-suite-map 文档同步更新。
- [ ] `scripts/check-docs.ps1` 通过，broken links / broken code anchors 为 0。

## 11. 实施顺序与检查点

1. **Phase 1**：会话身份 + 草稿模型。检查点：新建后立即提交 E2E 通过，现有会话切换/刷新不回归。
2. **Phase 2**：能力状态机 + 异步初始化。检查点：延迟启动 Python、运行中重启 Python 两个场景通过。
3. **Phase 3**：Python `/health` + `start-all` 就绪图。检查点：冷启动不再出现 `1601` 连接失败。
4. **Phase 4**：requestId、校验、ES/BSK/MCP 收尾。检查点：404 消失、空白注册被拒绝、日志噪声下降。

每个阶段完成后：

- 跑该阶段单测和相邻回归。
- 跑一次真实模型 smoke，不把模型波动当成代码回归。
- 更新对应文档，不把“代码改了、文档没改”留给下一个 Agent。
- 不自动 commit/push；等用户确认后再提交。

## 12. 假设与待确认

1. 草稿 UX 采用“新建任务后先显示欢迎页草稿，旧会话保留在侧栏，首条发送才提交”。如果产品希望“新建任务立即清空侧栏”，需要调整 Phase 1。
2. 能力状态先放进程内，不新增数据库表；如果希望重启后保留上次状态，另开迁移计划。
3. Python `/health` 的 embedding 就绪检查如果加载模型太慢，改为显式 warmup + 轻量状态位，不在每次 health 请求里加载模型。
4. Bean Validation 采用“加 starter + 补 `@Valid`”的彻底路线；如果发现某些 DTO 的注解与业务约束冲突，删除注解并保留服务层校验。
5. ES 开发环境当前 host 无效；本计划假设 ES 在开发环境是可选项。如果必须使用 ES，需要提供有效 host/凭证。
6. BSK token 重新配对属于运维动作；代码侧只补明确错误码和重新连接引导。

---

> 本计划只定义修改方案，不包含代码改动。确认后按 Phase 1 开始实施。

---

## 13. 实施记录（2026-12-07）

Phase 1–4 已落地，关键结果：

- **会话身份**：新增 `ConversationDraft` / `ConversationTarget`；“新建任务”只建草稿，首条发送携带不可变 target；空草稿不进入最近会话列表。
- **能力状态机**：新增 `CapabilityState` / `CapabilityStatus` / `DataAgentCapabilityRegistry` / `DataAgentCapabilityRecoveryService`；`enable` 不再被初始化失败改写；瞬时失败 `DEGRADED` + 有界退避重试，永久失败 `DISABLED`；查询链路真实失败也会上报降级。
- **启动编排**：Python 新增 `GET /health`；`start-all.ps1` 改为依赖顺序 + HTTP 就绪探测，并等待端口所有者更换，避免把旧后端误判为新后端。
- **requestId 与校验**：乐观 chat 增加 `requestAccepted`，POST 确认前不建立 run timeline 流；加入 `spring-boot-starter-validation`、`@Valid` 与统一 400 响应。
- **可观测性**：`/actuator/health` 暴露 `dataAgentCapability`；ES 开发配置显式关闭；BSK 无效 token 返回 401 + `X-Bsk-Auth-Error` 并限频 WARN；MCP `resources/list` 失败降为 DEBUG。

验证：

- 前端 `pnpm exec tsc -b` 通过；`vitest` 相关 26 个文件、252 个测试通过。
- 后端定向测试通过（能力状态机、恢复、健康指示器、初始化、查询降级、Auth Validation、BSK）。
- EgoLite 真实 E2E：新建任务后立即发送，run 落在新 session（`session-1796647684378-5614`），旧会话无新增 run。
- 冷启动：`start-all.ps1` 等 Python `/health` 后再启动后端；当前环境 Qdrant Cloud 连接被重置，能力保持 `DEGRADED` 并按退避重试，不再永久 `DISABLED`。

待运维确认：

- Qdrant Cloud 当前 `Connection reset`，需要确认网络/区域/API Key；恢复后状态机会自动回到 `AVAILABLE`。
- ES 开发环境已显式 `enable=false`；如需列值召回，补有效 host/凭证后再开启。
- BSK 扩展 token 已失效，需要在 Cute 设置中重新配对。
