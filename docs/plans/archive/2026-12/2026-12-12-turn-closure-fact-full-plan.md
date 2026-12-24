# Turn 收口事实：把终答从“最后一条 run”升级为显式轮次事实

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

## 目标

上一轮已经把“同一 turn 只有一个 `phase=final`”做成投影规则，但判断依据仍然是
“这个 turn 最后一个 run 的终答”。这一轮把判断依据变成**服务端显式收口事实**：

- `turnHeader.payload.closed`：这一轮是否真的结束；
- `turnHeader.payload.conclusionRowId`：哪一行是这一轮唯一的终答。

前端只读这两个字段，不再自己判断“最后一条是不是终答”，也不再把行搬到别的位置。

## ZCode 对照

ZCode 的 `turn_complete` 事件同时承担三件事（`AGENT-EXECUTION.md:97`、
`product-projection.ts:2146`）：

1. 宣布 turn 结束；
2. 携带权威 `response`；
3. 一次性关闭所有流式行与在飞工具行。

本项目不新增 wire 事件（避免再改一版协议），而是把同样三件事收敛到轮次头：

- `closed` = turn 是否结束；
- `conclusionRowId` = 权威终答行；
- `finishRun` 已在 run 终态关闭残留行，保持不动。

Execution Ledger 仍是唯一业务事实；`closed/conclusionRowId` 是从账本 run 状态和
终答行派生出来的展示事实，不新建表、不新增账本字段。

## 数据契约

`turnHeader.payload` 新增：

| 字段 | 类型 | 含义 |
|---|---|---|
| `closed` | `boolean` | 轮次已收口；`WAITING_INPUT` / `RUNNING` 都为 `false` |
| `conclusionRowId` | `string \| null` | 唯一终答行的 `rowId`；没有可展示终答时为 `null` |

不变量：

1. `closed=false` 时，任何 `assistantText` 都不能进入结论区。
2. `closed=true` 时，只有 `conclusionRowId` 指向的正文行是终答。
3. 其余 `assistantText` 即使来自 run 终答，也按 `intermediate` 原位渲染。
4. `conclusionRowId` 必须指向本 turn 内、非空、`phase=final` 的助手行。
5. 冷回放与实时流对同一 turn 必须得到相同的 `closed/conclusionRowId`。

## 改动

### 1. 终答解析集中到一处

`ConversationRowMapper`：

- 新增 `resolveTurnConclusionRowId(rows, closingRunId)`：在关闭 run 的行里挑
  唯一终答，优先 `run:<id>:final`，其次 `phase=final` 的助手行，取 orderKey 最大者。
- 新增 `demoteNonConclusionFinals(rows, conclusionRowId)`：把不是终答的
  `phase=final` 助手行改为 `intermediate`；`conclusionRowId` 为空时全部降级。
- 删除旧的“按 closingRunId 降级”版本，避免两套判断。

### 2. 冷回放

`SessionProjectionService#turnHeaderRows`：

- 先算 `hasAnswer`（不受降级影响）；
- 仅当 turn 状态是终态（`COMPLETED/FAILED/CANCELLED`）时解析
  `conclusionRowId`；
- 写入 `closed` / `conclusionRowId`；
- 再用 `conclusionRowId` 降级其余 final 行。

`summaryRows`：

- 优先保留 `conclusionRowId` 指向的行；
- 旧数据没有字段时才回退到 `phase=final`。

### 3. 实时流

`ConversationLiveProjector`：

- 新建轮次头时写 `closed=false`、`conclusionRowId=null`；
- `updateTurnHeader` 收到终态时写 `closed=true` 并解析 `conclusionRowId`；
  收到 `WAITING_INPUT` / `RUNNING` 时写 `closed=false`；
- `reopenTurnHeader`（续跑 run 开始）写 `closed=false`、`conclusionRowId=null`，
  并降级上一段终答。

### 4. 前端

`finalAssistantRow`：

- `turnHeader.payload.closed` 存在时完全以服务端为准：
  - `closed !== true` → 没有终答；
  - `conclusionRowId` 找不到或不是非空助手行 → 没有终答；
  - 否则直接返回该行。
- 旧数据没有 `closed` 字段时，保留当前“已收口 + 明确 final + 最后一行”兜底，
  只用于兼容，不参与新链路。

`ConversationTurnView`：

- 只有终答行本来就是本轮最后一行时，才放进结论区；
- 否则该行原位渲染（保留 final 外框），结论区不重复输出。

### 5. 测试

- `ConversationRowMapperTest`：终答解析优先 `run:*:final`；非终答 final 被降级。
- `ConversationLiveProjectorTest`：运行中 `closed=false`；run 收口 `closed=true`
  且 `conclusionRowId` 指向终答；续跑后 `closed=false` 且旧终答降级。
- `SessionProjectionServiceTest`：双 run 同 turn 的冷回放只保留一个终答；
  summary 只带 `conclusionRowId`。
- `ConversationTurnView.test.tsx`：`closed=false` 时最后一条 final 也不提升；
  `closed=true + conclusionRowId` 时才提升。

### 6. 文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/turn-grouping-and-navigation-contract.md`
- `docs/reference/test-suite-map.md`

## 风险与边界

- 不改账本表结构、不新增消息事件、不升 `CONVERSATION_PROTOCOL_VERSION`；
  `payload` 是 map，加字段向后兼容。
- 旧历史没有 `closed` 时继续走兜底，不会因为新字段缺失而丢终答。
- 实时窗口内“run 刚结束、续跑还没开始”会短暂 `closed=true`；续跑第一帧
  先降级再追加行，位置不会跳到底部，只会在原位置变回过程正文。

## 验收

- 后端针对性单测通过；
- `Cute-agent-case` 模块测试通过；
- `ui`：`tsc -b`、eslint、相关 vitest 通过；
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。
