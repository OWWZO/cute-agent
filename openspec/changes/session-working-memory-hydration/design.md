## Context

现状（已实现）：

1. **本轮工作记忆**：`Memory`（`List<Message>`）在 `BaseAgent` / `ReactImplAgent` / `ExecutorAgent` 中维护，经 `llm.ask` / `askTool(..., getMemory().getMessages(), systemMsg, ...)` 进入模型。
2. **跨轮上下文**：`SessionContextMemoryService.buildHistoryDialogue(sessionId, requestId)` 从 Execution Ledger 组装文本，再注入 **system prompt**。
3. **持久化真相源**：Execution Ledger（`dialogue_session/run` + `llm/tool_invocation` + `artifact` + `tool_output_*`）。禁止回接旧 `ai_agent_message*` 业务消息账本，禁止复活 transcript 四表作为主路径。

问题：

- system prompt 混入大段历史，指令与事实纠缠。
- 跨轮是字符串、本轮是 `Memory`，双轨丑陋。
- 需要把跨轮也落成「可查询的 message 行」，下一轮直接 hydrate 回 `Memory`。

约束：

- 仅后端主链路；不改 `ui/`、`reactor-tool/`。
- **Ledger 仍是执行事实真相源**；message 行表是 **可重建的工作记忆投影**，不是第二套执行账本，也不是前端回放源。
- 不破坏 history replay / featured conversation。

## Goals / Non-Goals

**Goals:**

- 用 **message 行表** 持久化可 hydrate 的跨轮工作记忆。
- 下一请求默认 `load rows → List<Message> → preloadMemory`，不再 system 塞历史。
- React / PlanSolve（Planner + Executor + child Executor）优雅分层加载。
- token 预算可控；坏数据可从 ledger 重建。
- **高 Prompt Cache 命中率（一等目标）**：同会话连续请求的 LLM 输入保持稳定前缀，新增内容只追加在尾部。

**Non-Goals:**

- 不把 message 行表当执行审计真相源（审计仍看 ledger）。
- 不做向量长期记忆。
- 不读文件正文进 memory 行。
- 不改前端回放协议。
- 不保证跨模型供应商 / 跨 tools schema 变更后的 cache 命中（那超出本 change 控制）。

## Decisions

### 1. 存储形态：message 行表（用户选定）

**Decision：** 采用 **一行一条消息** 的清晰模型，而不是整包 `messages_json` 快照。

#### 表 1：`ai_agent_working_memory_turn`（可选但推荐，按 run/轮次分组）

```sql
CREATE TABLE IF NOT EXISTS ai_agent_working_memory_turn (
    id                 BIGINT       NOT NULL AUTO_INCREMENT,
    session_id         VARCHAR(64)  NOT NULL,
    request_id         VARCHAR(64)  NOT NULL,
    run_id             BIGINT       NULL COMMENT 'FK 语义关联 ai_agent_dialogue_run.id',
    turn_seq           INT          NOT NULL COMMENT 'session 内从 1 递增的轮次序号',
    entry_agent        VARCHAR(32)  NOT NULL COMMENT 'react / plan_solve',
    status             TINYINT      NOT NULL DEFAULT 1 COMMENT '1=READY,0=BUILDING,2=INVALID',
    schema_version     INT          NOT NULL DEFAULT 1,
    message_count      INT          NOT NULL DEFAULT 0,
    token_estimate     INT          NOT NULL DEFAULT 0,
    started_at         DATETIME(3)  NULL,
    finished_at        DATETIME(3)  NULL,
    create_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted            TINYINT(1)   NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_wm_turn_request (request_id, deleted),
    UNIQUE KEY uk_wm_turn_session_seq (session_id, turn_seq, deleted),
    KEY idx_wm_turn_session (session_id, deleted, turn_seq DESC),
    KEY idx_wm_turn_run (run_id, deleted)
) COMMENT='工作记忆轮次头（投影，可重建）';
```

#### 表 2：`ai_agent_working_memory_message`（核心行表）

```sql
CREATE TABLE IF NOT EXISTS ai_agent_working_memory_message (
    id                   BIGINT        NOT NULL AUTO_INCREMENT,
    session_id           VARCHAR(64)   NOT NULL,
    turn_id              BIGINT        NOT NULL COMMENT 'FK -> working_memory_turn.id',
    request_id           VARCHAR(64)   NOT NULL,
    run_id               BIGINT        NULL,
    seq_no               INT           NOT NULL COMMENT 'turn 内从 0 递增，严格有序',
    role                 VARCHAR(16)   NOT NULL COMMENT 'USER/ASSISTANT/TOOL/SYSTEM(rare)',
    content              MEDIUMTEXT    NULL,
    tool_call_id         VARCHAR(128)  NULL COMMENT 'TOOL 消息关联 id',
    tool_calls_json      JSON          NULL COMMENT 'ASSISTANT.toolCalls 可选',
    base64_image         MEDIUMTEXT    NULL COMMENT '默认不落；预留',
    message_kind         VARCHAR(32)   NOT NULL COMMENT 'query/assistant/tool_observation/final_summary/system_note',
    visibility           VARCHAR(32)   NOT NULL DEFAULT 'ALL'
        COMMENT '首期固定 ALL；预留字段，不按角色切片历史（保 prompt cache）',
    token_estimate       INT           NOT NULL DEFAULT 0,
    create_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time          DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    deleted              TINYINT(1)    NOT NULL DEFAULT 0,
    PRIMARY KEY (id),
    UNIQUE KEY uk_wm_msg_turn_seq (turn_id, seq_no, deleted),
    KEY idx_wm_msg_session_seq (session_id, deleted, turn_id, seq_no),
    KEY idx_wm_msg_request (request_id, deleted, seq_no),
    KEY idx_wm_msg_visibility (session_id, visibility, deleted)
) COMMENT='工作记忆消息行（自包含，直接供 hydrate）';
```

**直接存、不回指 ledger 行：**

- hydrate 主路径只读 `role/content/tool_*`，**不需要** `source_llm_invocation_id` 等回指字段。
- 消息行一旦写出就是自包含的；下一轮 `preloadMemory` 直接用，不再 join ledger。
- 与 ledger 的关系只在 **写入时投影一次**、以及 **整轮缺失/失效时按 request/run 从 ledger 重投影整 turn**——粒度是 turn/request，不是每条 message 对账。
- 不在 message 行上维护 source FK：避免双写对账、避免半引用悬空、避免实现被“审计表”思维绑架。

**为什么两表而不是只一张 message：**

- `turn` 让「按 run 裁剪预算 / 排除当前 request / 整轮失效重建」非常清晰。
- `message` 保持纯消息语义，和运行时 `Memory` 一一对应。
- 若要极简，可先只落 `message`（用 `request_id + seq_no` 排序），但 turn 头在 PlanSolve 多 Agent 场景更干净。

**与旧 `ai_agent_message*` 的边界：**

| | 旧 message 账本 | 新 working_memory_message |
|--|-----------------|---------------------------|
| 职责 | 历史展示/事实（已废弃主路径） | 仅 LLM 工作记忆 hydrate |
| 真相 | 否（已被 ledger 取代） | 否（执行真相仍在 ledger；本表是自包含投影） |
| 写入 | 流式事件双写 | run 成功后投影批量写入（直接存内容） |
| 读取 | 历史 API | 仅 Agent 启动 preload，不回查 ledger |

命名刻意用 `working_memory_*`，避免和废弃表混淆。

### 2. 事实源分层

| 层 | 角色 |
|----|------|
| Execution Ledger | 执行事实真相源（不可替代） |
| `working_memory_turn` + `working_memory_message` | 可丢弃投影；优先加速 hydrate |
| 运行时 `Memory` | 本轮可变工作记忆 |

读取 `loadForTurn(sessionId, currentRequestId)`（**首期**）：

1. 查该 session 下 `status=READY` 且 `request_id <> current` 的 turns，按 `turn_seq` 升序；
2. 批量拉 messages，**直接**按 `(turn_seq, seq_no)` 映射为 `List<Message>`（只读本表字段）；
3. **首期不做 ledger rebuild**：无 READY 行则返回空窗口（当无跨轮历史）；
4. 正常有行时 **不** join ledger；
5. 按 token 预算从最旧 turn 整轮丢弃。

> 说明：ledger rebuild/回填可作为后续增强；首期只保证「写过就能读、读到就 hydrate」。

写入 `persistAfterRun`（**只增量，禁止全量重写历史**）：

1. 从本轮 `Memory` 截取 **hydration 前缀之后** 的消息作为 turn delta（`WorkingMemoryRunSupport.extractCurrentTurnDelta`）。
2. run **SUCCESS**，或 **FAILED/STOPPED 但已有完整 tool pair**：projector 只投影该 delta；framing/nextStep 噪音过滤掉。
3. FAILED/STOPPED 时只投影到 **最后一个完整 tool pair**，不写半截状态。
4. 每个 request 对应 **一个 turn + 仅本轮 message 行**；load 时按 turn_seq 拼接历史。
5. **禁止**把「历史 hydrate + 本轮」整份 Memory 再写进新 turn（会导致全量重复累加）。
6. fail-open：失败只打日志，不挡主对话。

### 3. 消息投影规则

每个成功 run 投影为 **一个 turn** 下的有序 rows：

| seq | role | message_kind | visibility 默认 | 内容 |
|-----|------|--------------|-----------------|------|
| 0 | USER | query | ALL | `query_text` + 输入文件元信息摘要 |
| … | ASSISTANT | assistant | ALL 或 EXECUTOR 更详 | `response_text` + 可选 `tool_calls_json` |
| … | TOOL | tool_observation | EXECUTOR / REACT | observation 摘要 + 文件元信息；`tool_call_id` |
| last | ASSISTANT | final_summary | ALL | `final_summary_text`（若有） |

规则：

- 不落完整 tool-output JSON / 文件正文。
- tool 协议无法安全还原 → `message_kind=assistant` 摘要降级，`tool_calls_json=null`。
- `visibility` 支持 PlanSolve 角色切片，无需拆多套表。

### 4. 加载架构：一次查询，同一份历史窗口（为 Prompt Cache）

**禁止** React / Planner / Executor / child 各自查库。  
**禁止** 对同一 session 的 Planner/Executor 使用不同历史切片（那会拆成两条前缀链，显著降低 cache 命中）。

```
case strategy
  → SessionWorkingMemoryService.loadForTurn(sessionId, requestId)
  → AgentContext.hydrationMessages = 同一份 session window
  → React / PlanningAgent / ExecutorAgent 全部 preload 同一历史序列
  → 角色差异只放在「稳定的 system / 本轮任务 framing」，不砍历史
```

```java
public interface SessionWorkingMemoryService {
    WorkingMemoryWindow loadForTurn(String sessionId, String currentRequestId);
    void persistAfterRun(PersistWorkingMemoryCommand cmd); // fail-open
}
// 首期不引入 WorkingMemoryViewPolicy 历史切片。
// visibility 字段可保留供以后诊断/过滤，但默认 hydrate 不按角色删消息。
```

### 5. React 加载

```
ReactAgentExecuteStrategy
  window = loadForTurn(...)
RootNode
  context.hydrationMessages = window.messages
RunReactNode
  agent = new ReactImplAgent(context)
  agent.preloadMemory(window.messages)  // 全量同一窗口
  agent.run()
// SUCCESS / 完整 tool pair 的 FAILED|STOPPED
  persistAfterRun(...)
```

### 6. PlanSolve 加载（Planner + Executor + child）

```
Step1
  window = loadForTurn 一次
  context.hydrationMessages = window.messages   // 唯一历史源

Step2
  planning = new PlanningAgent(ctx)
  planning.preloadMemory(ctx.hydrationMessages)  // 与 Executor 相同历史前缀

  executor = new ExecutorAgent(ctx)
  executor.preloadMemory(ctx.hydrationMessages)  // 相同历史前缀

  // 角色差只在各自 system（规划规则 vs 执行规则）—— system 按角色固定，不按请求改历史

  loop steps:
    childExecutor = new ExecutorAgent(childCtx)
    child.clear(); child.addMessages(copy(parent.Memory))  // 只继承本轮，不再 load DB
    merge 增量回 parent

// SUCCESS / 完整 tool pair 的 FAILED|STOPPED：一次 persist
  只写一份 session turn+messages
```

**为什么同一窗口，而不是 Planner 瘦 / Executor 全？**

- Prompt cache 看的是请求前缀；历史一砍，Planner 与 Executor（以及跨请求）前缀分叉，命中率掉。
- 角色能力差异用 **稳定 system** 表达即可（“你是规划者/执行者”），不必删历史 TOOL。
- token 压力用 **整 turn 从最旧裁剪** 统一处理，而不是角色维切片。

**优雅点：**

- DB 只读一次；
- 历史前缀跨 React 轮次、跨 PlanSolve 内 Planner/Executor 尽量共享；
- child 继续 parent/child Memory 拷贝，不二次 hydrate；
- 落库仍是「会话一轮一份消息序列」。

### 7. 预算与裁剪

- 配置：`autobots.autoagent.working-memory.max-tokens`。
- 裁剪单位：**整 turn**（最旧先丢），避免半截 tool pair。
- 也可软删除过旧 turn（`deleted=1`）做物理清理 job（非本期必须）。

### 8. 与 `historyDialogue` 关系

- 默认主路径：行表 hydrate → `Memory`。
- `buildHistoryDialogue`：兼容/调试，可从同一 window 格式化，不再驱动推理。
- 开关：`working-memory.mode=hydrate|legacy-system-prompt`，默认 `hydrate`。

### 9. Prompt Cache 友好设计（一等约束）

多数厂商按 **请求前缀** 做 prompt cache。开发默认朝着「同会话连续请求前缀尽量不变、只在尾部追加」推进。

目标请求形态：

```
[stable system]
[stable tools schema]
[msg0][msg1]...[msg_k]          ← 历史，跨请求字节级稳定
[new user / new assistant...]  ← 仅本轮追加
```

硬约束（已拍板）：

1. **历史不进 system**：完整跨轮上下文只走 `Memory` messages。
2. **旧消息只追加、不改写**：已 persist 的 `content/tool_*` 不得在后续请求中重格式化；hydrate 必须按 `turn_seq+seq_no` 原样还原。
3. **system 动态字段收敛（首期必须做）**：
   - `query` → 只走 USER message，不得再写进 system；
   - `date` → **按日稳定**（同一天内 system 中的日期串不变，不用到秒的时间戳）；
   - `files` → **偏消息侧**摘要（USER/ASSISTANT 附带文件元信息），避免每轮改写 system 模板。
4. **tools schema 稳定**：同 agent 类型下工具名/描述/参数 schema 尽量固定；临时工具集合变化会从 tools 段 miss cache。
5. **裁剪只砍最旧 turn**：允许前缀整体左移（该轮 cache miss 可接受），禁止中间挖洞或重排。
6. **PlanSolve 共用历史前缀**：Planner 与 Executor preload **同一份** `hydrationMessages`；不得对历史做角色切片。二者差异仅在稳定 system（及本轮任务指令），使「system_role + 历史 messages」在各自角色内跨请求仍可 cache，且历史段可最大化复用。
7. **本轮 nextStep 占位 USER** 等运行时噪音不得回写进 working_memory 行表，避免污染下一轮前缀。

验收导向（实现/测试）：

- 同一 session 第 N 与第 N+1 请求：在未触发裁剪时，`system + tools + 历史 messages` 序列应对齐为「第 N 请求前缀的超集追加」。
- 单测断言：hydrate 后历史 message content 与行表存储一致（无二次 format）。
- 对比旧路径：不得再把完整 historyDialogue 拼进 system。

## Risks / Trade-offs

- **[Risk] 行表被误当成第二账本** → Mitigation：命名 `working_memory_*`；文档硬约束「可重建投影」；禁止前端回放读此表。
- **[Risk] 与 ledger 不一致** → Mitigation：`schema_version` + INVALID 状态；失败 rebuild；可整 turn 重投影覆盖。
- **[Risk] 写入量变大** → Mitigation：只在 SUCCESS 批量写；content 已是摘要；索引按 session/turn 查。
- **[Risk] PlanSolve token 仍偏大** → Mitigation：visibility 切片 + turn 级裁剪。
- **[Risk] tool_call 还原失败** → Mitigation：稳定摘要降级 + 单测两路径。
- **[Risk] system 仍含动态占位导致 cache 全 miss** → Mitigation：把 query/date/files 迁出 system 列为实现任务；回归对比前后缀稳定性。
- **[Risk] 最旧 turn 裁剪导致前缀整体失效** → Mitigation：接受该权衡；避免中段删除；监控裁剪频率。

## Migration Plan

1. DDL + DAO/Mapper + repository。
2. Projector + load/persist service（无行时 ledger rebuild）；persist 内容字节稳定。
3. React 接入 preload；去掉 system 历史注入。
4. PlanSolve 接入一次 load + 双 ViewPolicy；child 不碰 DB。
5. system 动态字段收敛（query/date/files）以提升 cache。
6. 补前缀稳定性测试与文档。

Rollback：开关回 `legacy-system-prompt`；行表可留空。

## Resolved Decisions（用户已确认）

1. **首期范围**：React + PlanSolve 一起做闭环（行表 + load/persist + 两链路 hydrate + cache 约束）。
2. **无行时**：首期 **不考虑** ledger rebuild；无 READY 行 = 空历史。
3. **system 动态字段**：`query` 走 USER；`date` 按日稳定；`files` 偏消息侧。
4. **失败轮落库**：FAILED/STOPPED **写到最后一个完整 tool pair**。
5. **表形态**：turn 头表 + message 行表；消息自包含，不回指 ledger 行。
6. **Prompt Cache**：一等目标；历史 append-only；system 尽量稳定。

## Remaining Open（实现时可按默认，不必再问）

1. persist 数据源：优先「本轮可 hydrate Memory 投影」；复杂则固定模板从 ledger 投影同 request 一轮。
2. `visibility` 列是否仍写入：首期可统一写 `ALL`，暂不按角色过滤；保留列仅为将来扩展。
