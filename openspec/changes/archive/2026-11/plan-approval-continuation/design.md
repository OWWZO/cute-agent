## Context

AskUserQuestion 已改为 continuation HITL：`UserInputRequiredException` → DB + working memory + ledger `WAITING_INPUT` → `/answer` 仅写决策 → `/resume` SSE 开 Run B。ExitPlanMode 仍用 `PendingPlanApprovalRegistry` + `Future.get` 阻塞同 Run，刷新/重启丢 pending，前端依赖原 SSE 存活。

约束：Execution Ledger 仍是唯一主账本；plan approval 表仅为 affiliate HITL；本期不改 `ui` 大布局重构以外的最小 resume 接线也可接受，但必须与 AskUser 同构的后台逻辑。

## Goals / Non-Goals

**Goals:**
- ExitPlanMode 零线程阻塞，行为与 AskUser continuation 对齐
- pending 可持久化、可刷新恢复、可幂等决策与 resume claim
- 批准/拒绝后的 PlanMode 状态与 tool observation 语义保持现网一致
- 前端审批后接 resume SSE 续跑

**Non-Goals:**
- 不把审批改成 AskUser 问卷
- 不改 `PlanningTool`（结构化 planning）
- 不抽大一统 HITL 框架（平行镜像 AskUser）
- 不引入第二套 transcript / ledger
- 不强制本期把卡片迁到 ActionPanel（可选）

## Decisions

1. **平行镜像，不泛化 HITL**  
   新建 `ai_agent_plan_approval` + `PlanApprovalRequiredException` + `PlanApprovalYieldService` + case decide/resume，而不是把 `ai_agent_user_question` 扩成多态表。  
   *理由*：审批载荷（planContent/decision）与问卷不同；镜像改动面可控，避免污染 AskUser。

2. **Yield 信号独立，pipeline 双捕获**  
   `ExitPlanModeTool` throw `PlanApprovalRequiredException`；`ToolExecutionPipeline` / `RunReactLoopNode` 同时识别 AskUser 与 PlanApproval yield（sole tool call 约束一并加上）。  
   *备选*：共用一个基类异常 — 可后续收敛，本期先独立字段更清晰。

3. **决策与 resume 拆开**  
   `approve`/`reject` → CAS `PENDING→RESUME_PENDING` + `resumeRequestId`；`/plan-approval/resume` claim → Run B。  
   *理由*：与 AskUser 前端事件解耦模式一致，原 SSE 可安全结束。

4. **Run B 通过 `resumeApprovalId`（或复用 `resumeQuestionId` 字段语义扩展）**  
   优先在 `AgentRequest` 增加 `resumeApprovalId`，策略 hydrate 后追加 ExitPlanMode observation；避免与 AskUser 的 `resumeQuestionId` 混淆。

5. **resume context 复用 PlanMode 快照**  
   `UserQuestionResumeContext` 已含 plan mode 信息；plan approval 使用平行的 `PlanApprovalResumeContext`（可复制字段 + planContent/planFilePath），Run B 恢复 PlanModeState 后再根据 decision 执行 exit/clear。

6. **废弃 Future registry**  
   `PendingPlanApprovalRegistry` 改为 deprecated 空壳或删除注入；取消路径改走 DB cancel。`ActiveAgentRunRegistry` 取消时同步 cancel open plan approval。

## Risks / Trade-offs

- [双 HITL 并存 gate] → `GptQueryApplicationService` 同时检查 open question 与 open plan approval  
- [sole tool 约束可能改变模型行为] → 与 AskUser 一致；文档/tool description 写明  
- [旧前端只调 approve 不 resume] → API 返回 `resumeRequestId` + message；前端必须接线，否则 Run B 不启动  
- [测试仍测 Future] → 更新 `PlanModeCchahaParityTest` / factory 测试到 continuation

## Migration Plan

1. 加表 + migration SQL  
2. 后端 yield/decide/resume 上线（短暂可双路径，但默认走 yield）  
3. 前端 resume 接线后去掉 Future  
4. 回滚：保留表；回退代码到 registry（不推荐，仅紧急）

## Open Questions

- 无阻塞项：卡片是否迁 ActionPanel 本期不做，仅 resume 对齐。
