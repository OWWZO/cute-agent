---
title: ConversationRow 投影性能优化 —— P0/P1 实施计划
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-09
scope: case + domain + ui + docs
---

# ConversationRow 投影性能优化：P0 / P1

> 2026-12-22 计划审计确认已完成，归档。

## 1. 目标

在不改 row 协议、不新建投影表、不回退前端架构的前提下，降低会话行投影的
首屏构建成本、网络传输成本和前端常驻内存。

本计划只做 P0 / P1：

- P0：低风险、可快速回滚的配置与首屏预算调整；
- P1：消掉逐 run 的 N+1 查询，清理行投影不需要的事实加载，并给前端
  projection store 加会话上限。

明确不做：

- 不引入 `ai_agent_conversation_row` 表；
- 不改 `ConversationRow` wire 协议；
- 不把 `toolResult` 截断或改成引用（P2 单独做）；
- 不重构 `ConversationRowMapper` / `ConversationTimeline` 的渲染模型。

## 2. 基线数据

2026-12-09 本机真实接口测量，后端 `:8100`：

| 样本 | 规模 | 首次响应 | 缓存命中 | 响应大小 |
|---|---|---:|---:|---:|
| 普通会话 | 3 run | 86ms | 12ms | 8.7KB |
| 重会话 | 1 run / 516 timeline item / 261 row | 597–668ms | 104ms | 1.04MB |

当前实现的关键事实：

- 默认 `tailRuns=8`，服务端上限 100；前端主会话请求 20。
- 每个 run 最多回放 500 帧（`MAX_REPLAY_FRAMES_PER_RUN`）。
- 终态快照使用 LRU 缓存，上限 32 条；活投影在无订阅者时释放。
- 每个 run 当前走一次 `queryRunReplay`，每次约 6 个账本查询，存在 N+1。
- 行投影只需要 run / LLM / tool / artifact 事实；但当前 `queryRunDetail`
  还会加载 working-memory conversation、compaction、memory event 和
  context usage，这些对 `ConversationRowMapper` 不是必需的。

## 3. P0：低风险快赢

### P0.1 开启 JSON gzip

**改动**

- 在 `Cute-agent-app/src/main/resources/application.yml` 的 `server` 下增加
  compression 配置：

```yaml
server:
  compression:
    enabled: true
    mime-types: application/json,application/xml,text/plain,text/css,text/javascript,application/javascript
    min-response-size: 2048
```

- 不把 `text/event-stream` 加入 `mime-types`，避免 SSE 被缓冲。

**验收**

- `GET /api/agent/conversation/sessions/{id}/rows` 带
  `Accept-Encoding: gzip` 返回 `Content-Encoding: gzip`。
- 重会话网络传输从约 1.04MB 降到 100–200KB 量级。
- SSE 行流仍逐帧到达，不被压缩/缓冲。
- 前端四类卡 E2E 不回退。

**回滚**

- 只回滚 `server.compression.enabled` 一行配置。

### P0.2 主会话首屏 tail 20 → 12

**改动**

- `ui/src/components/ChatView/index.tsx:166`：
  `MAIN_SESSION_ROWS_TAIL_RUNS = 12`。
- 保留 `loadOlder` 游标链路；首屏不追求一次覆盖全部已加载历史。

**验收**

- 重会话首屏 row 数和 payload 明显下降。
- 向上翻页仍能加载更早 run，轮次头/用户输入不被拆错。
- 刷新后已加载历史不丢、顺序不跳变。

**回滚**

- 改回 20 即可。

## 4. P1：消 N+1 与内存收口

### P1.1 批量 replay，替换逐 run 查询

**现状**

- `SessionProjectionService.runRows()` 对每个 run 调
  `conversationHistoryReplayService.queryRunReplay(requestId)`。
- 每个 run 内部 `buildRunDetail` 查 LLM / tool / artifact / compaction /
  memory / conversation，约 6 个查询。

**改动**

- 在 `ConversationHistoryReplayService` 增加：

```java
Map<String, ConversationRunReplay> queryRunReplays(List<DialogueRunView> runs)
Map<String, ConversationRunReplay> queryRunReplaysForRows(List<DialogueRunView> runs)
```

- 内部只调用一次行投影轻量入口
  `ExecutionLedgerQueryService.queryRunFactsForRows(runs)`，按 runIds
  批量查 run / LLM / tool / artifact；时间线目录也按 requestId 批量读一次。
- 把 `buildRunReplay(ExecutionRunDetail)` 抽成可接收批量 context usage 的
  版本；逐 run 执行 replay projector，不把 projector 本身批量化。
- `SessionProjectionService.build()` 一次取回 `Map<requestId, replay>`，
  `runRows()` 只做内存取用与 `ConversationRowMapper.mapRun`。
- 批量失败时保留现有逐 run 兜底并记录 `warn`，避免整页空白。

**验收**

- 20-run 会话的账本查询从约 `6 × N` 降到常数级（约 6–8 个查询）。
- 批量结果与逐 run 结果的 rows 深度相等（同一 session 对比）。
- 批量异常时页面仍能展示，日志有明确 requestId。
- `IN` 列表沿用现有 100 上限；超过时分片。

### P1.2 行投影跳过不需要的事实

**现状**

- `queryRunDetails` 会加载 working-memory conversation、compaction、
  memory event 和 context usage。
- `ConversationRowMapper` 只消费 `ConversationRunReplay.timelineItems`，
  不读这些字段。

**改动**

- 新增行投影专用批量入口，例如
  `ExecutionLedgerQueryService.queryRunFactsForRows(List<DialogueRunView>)`：
  - 只查 run / LLM / tool / artifact；
  - 批量查 artifact，不做逐 run artifact 查询；
  - 不加载 conversation / compaction / memory / context usage。
- `ConversationHistoryReplayService.queryRunReplaysForRows(...)` 使用该入口。
- 保留原 `queryRunDetail` 给运行详情/复盘页，不改变它的语义。

**验收**

- 行快照 SQL 数量进一步下降；重会话构建时间下降。
- 运行详情页、复盘页、Agent 详情面板数据不回退。
- rows 与旧路径深度相等。

### P1.3 前端 projection store 加上限

**现状**

- `ui/src/conversation/data/conversationProjectionStore.ts` 只有手动
  `reset(sessionId)`，没有自动淘汰；打开很多会话后 rows 会常驻。

**改动**

- 给每个 session state 增加 `lastAccessAt`。
- 增加 `MAX_SESSION_PROJECTIONS = 8`，按 LRU 淘汰非活跃 session。
- `useConversationProjection` 在订阅期间标记 active；卸载/切走后解除标记。
- 活跃 session 永不被淘汰；淘汰只影响前端缓存，重新打开会重新取快照。

**验收**

- 连续打开 12 个会话后，store 中非活跃 session 不超过 8 个。
- 切回被淘汰的会话能正常重新加载，不出现空白/重复。
- 主会话、左侧树、右侧面板共享同一份缓存的行为不变。

### P1.4 观测（可选但建议）

**改动**

- Micrometer：
  - `conversation.rows.build` timer；
  - `conversation.rows.count` distribution；
  - `conversation.rows.cache` hit/miss counter；
  - `conversation.rows.live.sessions` gauge。
- 构建超过 500ms 打 `warn`，带 sessionId / rowCount / cacheHit。

**验收**

- `/actuator/metrics/conversation.rows.build` 可见。
- 压测时能区分 cache hit / miss 和批量失败。

## 5. 代码落点

| 文件 | 改动 |
|---|---|
| `Cute-agent-app/src/main/resources/application.yml` | P0.1 gzip |
| `ui/src/components/ChatView/index.tsx` | P0.2 tail 20 → 12 |
| `Cute-agent-domain/.../replay/ConversationHistoryReplayService.java` | P1.1 批量 replay |
| `Cute-agent-domain/.../impl/ExecutionLedgerQueryServiceImpl.java` | P1.2 行投影轻量批量事实 |
| `Cute-agent-case/.../conversation/SessionProjectionService.java` | P1.1 使用批量 replay |
| `ui/src/conversation/data/conversationProjectionStore.ts` | P1.3 LRU 上限 |
| `ui/src/conversation/data/useConversationProjection.ts` | P1.3 active 标记 |
| `docs/architecture/timeline-render-contract.md` | 记录批量事实边界 |
| `docs/reference/test-suite-map.md` | 新增保护测试 |

## 6. 测试与验证

### Java

- `ConversationHistoryReplayServiceBatchTest`：
  - 批量 replay 与逐 run replay 的 rows 深度相等；
  - 批量查询只调用一次 `queryRunFactsForRows`；
  - 批量异常走逐 run 兜底。
- `SessionProjectionServiceTest`：
  - 多 run 会话只触发一次批量事实加载；
  - 缓存命中不重复构建；
  - 行投影不读取 conversation / compaction / memory。
- 现有 `ConversationRowMapperTest`、`ConversationLiveProjectorTest` 全过。

### 前端

- `conversationProjectionStore.test.ts`：
  - LRU 淘汰非活跃 session；
  - active session 不被淘汰；
  - 重新打开被淘汰 session 能正常合并快照。
- `ConversationTurnView.test.tsx`、`conversationToolTask.test.ts` 全过。

### E2E

- 重会话打开、刷新、向上翻页，rows 不重复、不丢。
- 四类低频卡：`session_tasks`、`deep_search`、`browser`、后台唤醒轮视觉不回退。
- 记录优化前后：响应 bytes、首次构建 ms、缓存命中 ms、DB 查询数。

### 命令

```powershell
cd ui
npx vitest run
npx tsc --noEmit -p tsconfig.json

cd ..
mvn -pl Cute-agent-case -am "-Dtest=ConversationHistoryReplayServiceTest,SessionProjectionServiceTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-Dskip.tests=false" test
mvn -pl Cute-agent-app -am "-Dtest=AgentExecutionLedgerRepositoryTest" "-Dsurefire.failIfNoSpecifiedTests=false" "-DskipTests=false" test
pwsh -NoProfile -File .\scripts\check-docs.ps1
```

注意：`Cute-agent-case` / `Cute-agent-domain` 使用 `-Dskip.tests=false`；
`Cute-agent-app` 的 surefire 使用 `-DskipTests=false`，两者不能混用。

## 7. 预期收益

- 重会话网络传输：约 1.04MB → gzip 后 100–200KB。
- 20-run 会话账本查询：约 `6 × 20` → 常数级 6–8 个。
- 重会话首次构建：约 600ms → 250–350ms 量级（缓存命中保持约 100ms）。
- 前端连续打开 12 个会话后，非活跃 projection 不超过 8 份。

## 8. 风险与回滚

| 风险 | 处理 |
|---|---|
| gzip 影响 SSE | 不把 `text/event-stream` 加入压缩 mime-types |
| 批量 `IN` 过大 | 沿用 100 上限，超过分片 |
| 批量失败导致空白 | 保留逐 run 兜底 + warn 日志 |
| 跳过 conversation 影响其他页面 | 新增专用方法，不改原 `queryRunDetail` |
| 前端淘汰正在使用的 session | active 标记 + 单测保护 |
| 首屏 tail 变小导致历史缺失 | `loadOlder` 仍按游标补拉；E2E 验证翻页 |

## 9. 实施顺序

1. P0.1 gzip + P0.2 tail 12，先量一次真实接口。
2. P1.2 行投影轻量批量事实（先确保只查必需表）。
3. P1.1 批量 replay 接入 `SessionProjectionService`，保留逐 run 兜底。
4. P1.3 前端 store LRU。
5. P1.4 指标 + 最终压测、文档同步、四类卡 E2E。

## 10. 实施结果（2026-12-09）

- P0.1：`application.yml` 已开启 JSON/XML/文本 gzip，`text/event-stream`
  没有加入 mime-types；SSE 仍逐帧发送。
- P0.2：主会话首屏 `MAIN_SESSION_ROWS_TAIL_RUNS` 已从 20 改为 12，
  `loadOlder` 游标链路保持不变。
- P1.1/P1.2：新增 `ExecutionLedgerQueryService.queryRunFactsForRows`，
  只加载 run / LLM / tool / artifact；`ConversationHistoryReplayService`
  增加批量 `queryRunReplays` / `queryRunReplaysForRows`，时间线目录也按
  requestId 批量读取，replay projector 仍逐 run 执行。
- `SessionProjectionService` 首屏一次取回整页 run 的回放；批量异常或结果
  缺项时保留逐 run 兜底，并在构建超过 500ms 时打 warn。
- P1.3：前端 `conversationProjectionStore` 增加 `activeConsumers` 引用计数
  与最近 8 个非活跃会话的 LRU；活跃会话不会被淘汰。
- P1.4：暂未接入 Micrometer 指标；先以慢构建 warn 作为观测入口，避免为本
  轮性能修复增加额外运行时依赖。

验证：

- `ConversationHistoryReplayServiceBatchTest`、`ConversationHistoryReplayServiceRunCapTest`、
  `SessionProjectionServiceTest` 通过。
- `ExecutionLedgerQueryServiceTest` 19 个通过。
- `conversationProjectionStore.test.ts` 11 个通过；`tsc --noEmit` 通过。

真实接口测量（本机 `:8100`，2026-12-09）：

| 样本 | 耗时 | 说明 | 传输大小 |
|---|---:|---|---:|
| 重会话 `session-1794838046227-9595`（tail 12，gzip） | 353ms | 首屏 | 294KB |
| 重会话（tail 12，gzip） | 53ms | 缓存命中 | 294KB |
| 重会话（tail 12，未压缩） | 29ms | 缓存命中对照 | 1.04MB |
| 轻会话 `session-1796743182364-3359`（tail 12，gzip） | 23ms | 首屏 | 1.77KB |
| 轻会话（tail 12，gzip） | 12ms | 缓存命中 | 1.77KB |

SSE 验证：`Content-Type: text/event-stream;charset=UTF-8`、`Transfer-Encoding: chunked`，
没有 `Content-Encoding`，实时帧未被 gzip 缓冲。
