## 1. 数据模型与持久化端口（message 行表）

- [x] 1.1 在 `schema.sql` 新增 `ai_agent_working_memory_turn` + `ai_agent_working_memory_message`（自包含字段：role/content/tool_*/visibility/seq；**不**加 source_llm/tool 回指列）
- [x] 1.2 在 domain 定义 turn/message 实体、`WorkingMemoryWindow`、`ISessionWorkingMemoryRepository`（按 session 加载、按 turn 批量写入、软删/失效）
- [x] 1.3 在 infrastructure 实现 DAO + Mapper XML + repository；写入同事务（先 turn 后 messages）；更新边界测试 namespace 约束

## 2. 投影与注水服务

- [x] 2.1 实现 `WorkingMemoryProjector`：ledger/本轮 Memory → 有序自包含 message 行（USER/ASSISTANT/TOOL/final_summary）+ visibility + struct_parse 降级
- [x] 2.2 实现 `SessionWorkingMemoryService.loadForTurn`：只读 working_memory 行表拼 `List<Message>`；排除当前 request；token 按整 turn 裁剪；**首期无 READY 行直接返回空，不做 ledger rebuild**
- [x] 2.3 实现 `persistAfterRun`：SUCCESS，或 FAILED/STOPPED 投影到**最后一个完整 tool pair**；批量写 turn+messages（fail-open）；同 request 重入时先失效旧 turn 再写
- [x] 2.4 将 `buildHistoryDialogue` 降为兼容/调试（可从同一 window 格式化），默认主链路不依赖

## 3. 运行时接入（React / PlanSolve）

- [x] 3.1 `AgentRequest` / `AgentContext` 增加 `hydrationMessages`（或 `WorkingMemoryWindow`），弱化默认 `historyDialogue`
- [x] 3.2 **同一历史窗口**：React / Planner / Executor 均 `preloadMemory(同一 hydrationMessages)`；首期不做角色历史切片（避免拆 cache 前缀）
- [x] 3.3 `ReactAgentExecuteStrategy` + React Agent 初始化：`loadForTurn` 一次 → `preloadMemory(全量窗口)`
- [x] 3.4 `PlanSolveAgentExecuteStrategy` / Step1：`loadForTurn` 一次写入 context
- [x] 3.5 PlanSolve Step2：Planner 与 Executor **preload 同一历史列表**；角色差只在稳定 system；child Executor 只 copy parent Memory，禁止再查 DB
- [x] 3.6 默认关闭 `injectHistoryDialogue` 完整历史注入；保留 `working-memory.mode` 开关
- [x] 3.7 run SUCCESS 收口调用 `persistAfterRun`，与 ledger finish 顺序写清
- [x] 3.8 **Prompt Cache**：`query` 只走 USER；`date` 按日稳定写入 system；`files` 改消息侧摘要，避免每轮改写 system
- [x] 3.9 **Prompt Cache**：hydrate/persist 禁止重写已落库历史 content；本轮 nextStep 占位 USER 等噪音不得写入 working_memory 行表

## 4. 测试与回归

- [x] 4.1 单测：行顺序、visibility、当前 request 排除、整 turn 裁剪、tool 降级
- [x] 4.2 单测：无 READY 行返回空窗口（首期不 rebuild）
- [x] 4.3 单测：FAILED/STOPPED 只落到最后一个完整 tool pair
- [x] 4.4 集成：React hydrate 后 Memory 含历史 USER；system prompt 无完整历史正文
- [x] 4.5 集成：PlanSolve Planner/Executor 历史 messages 前缀一致；child 不重复 hydrate
- [x] 4.6 **Prompt Cache 前缀稳定性**：同 session 连续两轮（未裁剪）历史 messages 前缀字节级一致，仅尾部追加本轮消息
- [ ] 4.7 跑 app 定向测试与相关 `*BoundaryTest`；调整旧 `SessionContextMemory*` 断言

## 5. 文档对齐

- [x] 5.1 更新根/模块 `CLAUDE.md`：working_memory 行表是 ledger 投影；禁止当前端回放源；跨轮 hydrate 服务 prompt cache
- [x] 5.2 FAQ 标明与废弃 `ai_agent_message*` 的边界差异
