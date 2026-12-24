# 终答身份上移到轮次：对齐 ZCode 的 turn 收口模型

> 2026-12-22 王确认免验收，直接归档。

## 背景

同一轮里出现多段 `run:*:final`：先完成的那一段被画成“最终回复”，
它下面又接着子 Agent 派发卡或后续 run 的工具行；刷新前后看起来像
“终答被替换 / 中间回复跑到最底下 / 同一轮出现两个结论区”。

这不是渲染顺序偶发错乱，而是终答身份放错了层级：
**我们把终答当成了 run 级事实，ZCode 把它当成 turn 级事实。**

## ZCode 的做法（只读证据）

- 事件流是唯一事实源，append-only 且带 sequence：
  `D:\zcode\zcode\ZCode-main\docs\architecture\AGENT-EXECUTION.md:97`
- 服务端归约成行 delta，客户端只应用：
  `D:\zcode\zcode\ZCode-main\docs\architecture\AGENT-EXECUTION.md:112`
- assistantText 行本身只有 `state: streaming | complete | interrupted | failed`，
  没有“这一行是不是最终答复”的标记：
  `D:\zcode\zcode\ZCode-main\packages\shared\src\zcode-protocol-v4\rows.ts:156`
- 只有 turn loop 里所有工具都收口后才发 `turn_complete`：
  `D:\zcode\zcode\ZCode-main\apps\zcode-cli\packages\core\src\runtime\methods\turn.ts:614`
- `turn_complete` 自带权威 response，并统一关闭所有流式行与在飞工具行：
  `D:\zcode\zcode\ZCode-main\apps\zcode-cli\packages\bootstrap\src\zcode-protocol-v4\product-projection.ts:2146`
- 前端 store 的三条规则：snapshot 整体替换；delta 只在 seq 衔接时应用；
  客户端不产生 conversation 事实：
  `D:\zcode\zcode\ZCode-main\packages\ui\src\v4\conversationProjectionStore.ts:3`

结论：ZCode 的“终答只出现一次”不是靠前端挑得更准，而是因为
**turn 没结束就没有终答这回事**。中间 assistantText 永远是原位的一段。

## 当前项目的偏差

- `ConversationRowMapper#mapRun` 对每个 run 的 `run:*:final` 都写
  `payload.phase = "final"`：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:234`
- 同一 turn 可以包含多个续跑 run（`turnId` 相同）：
  `Cute-agent-case/src/main/java/org/wwz/ai/application/agent/conversation/ConversationRowMapper.java:76`
- `ConversationRowView` 只要看到 `phase === "final"` 就画终答外框：
  `ui/src/conversation/render/ConversationRowView.tsx:193`
- `ConversationTurnView#finalAssistantRow` 只把“最后一行”的 final 提升到底部结论区，
  更早 run 的 final 仍留在过程区，并且仍带终答外框：
  `ui/src/conversation/render/ConversationTurnView.tsx:247`

于是同一轮里第 1 个 run 结束时，它的终答先被当成结论；续跑 run 的工具行/派发卡
到达后，结论区消失，那段正文留在原地。用户看到的就是“最终回复下面又接工具卡”。

## 目标不变量

1. **终答是轮次级事实**：同一 turn 只有最后一个 run 的终答可以带
   `phase = "final"`；更早 run 的终答一律降级为 `intermediate`。
2. **行不提前搬家**：前端只按服务端 `orderKey` 渲染；只有当终答本来就是
   本轮最后一行时，才允许进入结论位。任何中间行都不能被提前提升到底部。
3. **前端不猜终答**：没有 `phase === "final"` 的行，永远不能进入结论区。
4. **summary 与完整快照同源**：首屏摘要只保留真正的 final 行，
   不能再用“最后一条 assistantText”兜底。
5. **实时与冷回放同一规则**：降级逻辑在服务端落一次，两条链路共用。

## 改动清单

### P0 后端：终答降级

- `ConversationRowMapper` 新增 `demoteSupersededRunFinals(rows, closingRunId)`：
  同一 turn 内，非最后一个 run 的 `ASSISTANT_TEXT + phase=final` 改为
  `phase=intermediate`。
- `SessionProjectionService#build` 在每个 turn 组装完成时调用它，
  closingRunId 取该 turn 最后一个 run。
- `ConversationLiveProjector#reopenTurnHeader` 在续跑 run 重新打开轮次头时，
  把该 turn 已有的 final 行降级，再让新 run 的行追加到后面。

### P0 后端：summary 只认 final

- `SessionProjectionService#summaryRows` 不再取“最后一条 assistantText”，
  只保留 `phase=final` 的助手行；终态但没有 final 的轮次就不下发结论正文。

### P1 前端：防御性收紧

- `finalAssistantRow` 保持“必须是本轮最后一行且明确 final”；
  不新增任何推断。
- 补一条回归测试：同一轮里中间 final + 尾部工具行时，结论区为空，
  两段正文都按顺序留在过程区。

### P1 文档

- `docs/architecture/timeline-render-contract.md`
- `docs/architecture/turn-grouping-and-navigation-contract.md`
- `docs/reference/test-suite-map.md`

## 回归用例

1. 单 run：assistant intermediate → tool → final，结论区只有一条 final。
2. 双 run 同 turn：run1 final → run2 tool → run2 final。
   断言 run1 的正文是 `intermediate`，且只出现一次。
3. 刷新冷回放与实时 SSE 对同一段数据给出相同的 phase 和顺序。
4. 停止/失败轮：没有 final 时，任何 assistantText 都不进入结论区。
5. summary 首屏：终态轮只保留 phase=final 的助手行。

## 不做什么

- 不改视觉语言，不改 `ConclusionSection` 的外观。
- 不新建表，不改 Execution Ledger 事实。
- 不为旧账本数据保留第二套终答推断；旧数据按当前 phase 原样只读。

## 验收

- 后端针对性单测通过。
- `ui`：`tsc -b`、eslint、相关 vitest 通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`。
