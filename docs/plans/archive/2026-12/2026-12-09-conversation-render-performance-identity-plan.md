---
title: 会话渲染性能与身份复用优化计划
type: plan
status: active
owner: wwz
created: 2026-12-09
last_reviewed: 2026-12-09
scope: ui/src/conversation + ui/src/components/ChatView + ui/src/components/Dialogue/tools + docs
---

# 会话渲染性能与身份复用优化计划

> 2026-12-22 计划审计确认已完成，归档。

## 1. 背景与实测基线

长会话“点开慢、流式卡”的主要成本不在网络和 JSON 解析，而在 React 重复渲染。

已测得的基线（`session-1788239967020-485`，105 行 / 3 个 run）：

| 指标 | 实测 |
|---|---|
| 快照字节 | 350,616 B（gzip 后 100,939 B） |
| 热快照服务端耗时 | 14–27 ms（126 行） |
| 冷构建服务端耗时 | 稳定 34–53 ms，首次 100–450 ms |
| 前端 `JSON.parse` | 0.175 ms（本地实测） |
| 105 行排序 + 复制 | 0.0026 ms（本地实测） |
| 点击到首行 | 230–500 ms |
| 长任务 | 111–306 ms |
| GC | 约 62 ms |

结论：继续优化传输/解析的收益接近零。真正的成本是每一帧都把全部轮次当新对象重渲染。

## 2. 根因

```text
rows SSE 帧
  → conversationProjectionStore 更新
  → useConversationProjection 重新 sort 全部行
  → buildTurnRenderUnits 重建全部 TurnRenderUnit
  → ConversationTurnView / ConversationRowView 的 memo 因对象身份变化全部失效
  → 可见轮次（含已完成的终答 Markdown、工具卡）每帧重渲染
```

关键代码：

- `ui/src/conversation/data/useConversationProjection.ts:112` 每次 store 变化重新排序。
- `ui/src/conversation/data/useConversationProjection.ts:116` 全量重建轮次。
- `ui/src/conversation/render/buildTurnRenderUnits.ts:165` 每次 new Map、每个 turn new 对象。
- `ui/src/conversation/data/conversationProjectionStore.ts:184` 快照把每一行都重新 normalize 成新对象。
- `ui/src/components/Dialogue/tools/ToolGroup.tsx:43` 收起时 children 仍挂载，只用 `inert` 挡交互。

这解释了为什么“修一个前端 bug 又冒出另一个”：所有派生层都依赖对象身份，而身份每帧都在变。

## 3. 目标与非目标

目标：

1. 流式期间只重渲染发生变化的轮次。
2. 收起的内容不参与 React 渲染。
3. 连续 SSE 增量合并成一次 store 提交。
4. 快照重建时复用未变化的行对象。
5. 不改视觉语言、不改交互、不改服务端协议。

非目标（本轮不做）：

- 不新增 `ai_agent_conversation_row` 表。
- 不改 `tailRuns` 语义。
- 不删除 `combineData` 等历史适配层。
- 不做工具输出协议截断（需要服务端 ref 接口，单独一批）。

## 4. 方案

### P0-1 轮次级身份复用（最高收益）

给 `buildTurnRenderUnits` 增加可选缓存与 `turnRevisions`：

- store 维护 `turnRevisions[turnId]`，只有该轮的行真正变化时才递增。
- `buildTurnRenderUnits(rows, { cache, revisions })` 用 revision 作为身份：
  未变化的轮次直接返回上一次的 `TurnRenderUnit` 对象。
- `ConversationTurnView` 的 `memo` 因此重新生效，已完成轮次不再跟随流式帧重渲染。

验收：

- 同一 revision 下连续调用返回同一个 unit 引用。
- revision 变化后只替换对应轮次，其余引用不变。

### P0-2 折叠即卸载

`ToolGroup` 收起时不再挂载 children：

```tsx
{open ? <div className="kimi-tool-group-body is-open">…</div> : null}
```

`inert` 只能阻止交互，不能阻止 React 协调和 DOM 创建。该改动视觉不变，
因为收起态本来就是 0 高度。

验收：

- 收起后静态 HTML 不包含 children。
- 展开/收起、滚动锚定、复制行为不回归。

### P0-3 工具输出派生缓存

`ToolOutputBlock` 的 `join + split + trim` 改为按内容 memo：

- `outputText` 按 `lines` 引用 memo。
- `clampOutputLines` 按 `outputText` 字符串 memo；字符串是原始值，内容相同即命中。
- 已有 `parseToolJson` 的原文依赖保持不变。

验收：

- 相同内容重复渲染不重新切行。
- 截断/展开行为不变。

### P0-4 快照行身份复用

`applySnapshot` 归一化每一行时，与现有行比较 `updatedAt / status / orderKey`：

- 完全相同：复用旧对象，不递增 turn revision。
- 有变化：使用新对象并递增该 turn revision。

验收：

- 相同快照重复应用，行对象引用不变。
- 内容变化的行产生新对象，且只影响所属轮次。

### P0-5 SSE 增量合并

`sessionConnection` 收到 delta 后先入队，16ms 内合并成一次
`applyDeltas(sessionId, items)`：

- 序号不连续仍然立即 restart，保留现有“跳号重取快照”语义。
- 快照帧到达时丢弃待应用增量，避免旧增量覆盖新快照。
- 待应用队列有上限，超限直接 restart。

验收：

- 连续两帧只触发一次 store set。
- 跳号仍在同一事件循环内触发重连。
- 快照到达后不会补应用被快照覆盖的旧增量。

## 5. 后续批次（本轮不实现）

### P1 协议预算

- 快照按行封顶，而不是只按 run 数。
- 工具输出 head+tail 截断 + `truncated { totalBytes, ref }`。
- `ref` 需要服务端“按需取全文”接口，否则展开会丢内容，因此不能只改前端。

触发条件：P0 落地后，本地长任务 p95 仍 >100ms，或弱网切换 >1.5s。

### P2 渲染细节

- 超大 JSON 树延迟序列化。
- 超长输出块 `content-visibility`。
- Markdown/高亮按内容缓存。

触发条件：实测单卡渲染仍进入长任务前列。

## 6. 验收指标

| 指标 | 目标 |
|---|---|
| 500 行会话点击到首行 p95 | < 300ms |
| 流式长任务 p95 | < 50ms |
| 流式 commit 次数 | 只与变化轮次相关，不随总轮次线性增长 |
| DOM 节点 | 收起组不产生子节点 |

测量方式：

- `performance.mark`：点击会话 → 第一行虚拟行 paint。
- Long Tasks API：60 秒流式期间 >50ms 的任务数量。
- React Profiler：commit 次数与每次 commit 的轮次数量。

## 7. 风险与回滚

| 风险 | 处理 |
|---|---|
| revision 漏递增导致“吞更新” | revision 在 store 的唯一写入口递增；补单测覆盖 upsert/append/status/remove |
| 收起卸载破坏展开滚动位置 | 复用现有 `usePinScrollOnToggle`；展开后仍由虚拟列表测高 |
| 批量应用半途失败 | 已应用的序号保留并立即 restart，由完整快照收敛 |
| 快照复用误判 | 只比较 `updatedAt + status + orderKey`；任一不同即用新对象 |

回滚方式：本批改动集中在 5 个前端文件，可按文件回退，不涉及数据库和协议。

## 8. 文档影响面

- 本计划：新增。
- `docs/architecture/timeline-render-contract.md`：补充轮次身份复用与批量增量语义。
- `docs/reference/test-suite-map.md`：登记新增回归测试。
- 服务端协议、数据库、API：无变化。

## 9. 本次落地状态（2026-12-09）

| 项 | 状态 | 证据 |
|---|---|---|
| P0-1 轮次身份复用 | 已完成 | `buildTurnRenderUnits` 支持 cache + revisions；`useConversationProjection` 按 session 命名空间复用 |
| P0-2 折叠即卸载 | 已完成 | `ToolGroup` 保留 160ms 收起动画，动画结束后卸载 children |
| P0-3 工具输出派生缓存 | 已完成 | `ToolOutputBlock` 的 join/clamp 按内容 memo |
| P0-4 快照行身份复用 | 已完成 | `conversationProjectionStore#reuseUnchangedRow` |
| P0-5 增量合并 | 已完成 | `applyDeltas` + `sessionConnection` 16ms 合并窗口 |
| P1 协议预算 | 未开始 | 需要服务端 row 窗口与 `truncated.ref` 全文接口，按触发条件单开一批 |
| P2 渲染细节 | 未开始 | 会改变超大 JSON 的展示形态，需产品确认后做 |

验证结果：

- `pnpm exec vitest run`：236 个文件 / 2019 条测试通过。
- `pnpm exec tsc -b`：通过。
- `pnpm exec eslint`（改动文件）：通过。
- `scripts/check-docs.ps1`：`failures: 0`、`broken links: 0`、`broken code anchors: 0`；
  仅剩既有的 `verified_commit` 与 diagram revision 警告。

## 10. 真实浏览器复测（2026-12-10）

环境：ego-browser 操作本机 Edge，`localhost:3000`（Vite dev）+ `127.0.0.1:8100`。
计时口径：点击会话 → 新会话头部出现 / 新 `data-conversation-turn` 出现。
指标用 Long Tasks API（>50ms 的任务）与 CDP `Profiler` 采样。

### 10.1 切换会话（投影行已在内存）

| 会话 | 结构 | 点击到内容 | 长任务 |
|---|---|---|---|
| E2B 沙箱会话 | 10 轮 / 90 行 | 307–358 ms | 3 个，合计 539 ms，最长 363 ms |
| 长会话（`session-1791216304050-3449`） | 4 轮 / 238 行 / 519 KB | 692–875 ms | 1 个，594 ms |

### 10.2 刷新后首次打开（前端缓存为空）

| 会话 | 点击到内容 | 长任务 | 网络 |
|---|---|---|---|
| E2B 沙箱会话（20 个 run） | 5.8–6.2 s | 5 个，合计 782 ms | 20 个 `/runs/{id}/replay` 并发，单个 0.8–4.8 s |
| 长会话 | 1.37 s 出头部 / 2.09 s 出首轮 | 5 个，合计 1316 ms，最长 638 ms | 单个快照 36–58 ms（238 行 / 519 KB） |

结论：冷开的主要成本不是渲染，而是旧 Home 链路仍逐 run 拉取 replay；
20 个请求受同源 6 连接限制排队后，最后一个耗时 4.8 s。
行快照接口本身只需几十毫秒。

### 10.3 长会话渲染采样

CDP 采样窗口 3.4 s：JS 自身约 440 ms（React reconcile、dev 模式 `jsxDEV`、
`fileUrl` 辅助函数约 60 ms、`getBoundingClientRect` 26 ms），
`(program)` 约 800 ms（主要是布局/绘制），GC 88 ms。
没有单点热点，属于“一次挂载 238 行”的线性成本。

### 10.4 与目标对比

| 指标 | 目标 | 实测 | 结论 |
|---|---|---|---|
| 500 行会话点击到首行 p95 | < 300 ms | 238 行 692–875 ms | 未达标 |
| 流式长任务 p95 | < 50 ms | 本轮无活跃 run，未测 | 待测 |

P0 已把“同一会话内的重复渲染”压下去；剩余差距来自两处：

1. 冷开仍走 bootstrap + 逐 run replay，而不是一次行快照（10.5 已修）；
2. 只有轮次级虚拟化，单轮内 60 行仍一次性挂载。

### 10.5 打开链路去掉逐 run 回放后复测（2026-12-10）

改动：`sessionBootstrap.ts` 新增 `hydrateSessionForOpen`。普通会话只建摘要壳，
轨迹交给 canonical 行投影；集群会话保留回放。首屏、切换、分页三个入口共用。

| 指标 | 改前 | 改后 |
|---|---|---|
| 刷新后冷开 E2B（20 个 run） | 5.8–6.2 s | **1.28 s** |
| 冷开 replay 请求数 | 20 个，单个 0.8–4.8 s | **0** |
| 冷开总请求数 | 30 | 9 |
| 热切换（E2B ↔ HELD） | 307–358 ms | 139–330 ms |
| 热切换长任务 | 307–363 ms | 89–354 ms |

浏览器实测确认：展开历史轮次后思考块、Fetch 工具卡、终答 markdown 均正常，
视觉语言未变化。

后续细采样（10.6）表明真正的热点是文件 URL/路径归一化，不是行挂载。

### 10.6 文件 URL / 路径归一化缓存（2026-12-10）

CDP 细采样纠正了 10.5 的推测：折叠态 `mountedRows: 0`，切换成本主要来自
对整页行做的文件归一化，而不是挂载 238 行。

| 热点 | 改前 |
|---|---|
| `fileUrl.ts` | 223 ms，另有原生 `URL` 构造 125 ms |
| `taskArtifacts.ts` | 138 ms（`normalizeRelativePath` / `toExtension`） |

改动：

- 新增 `ui/src/utils/stringMemo.ts`：有界 FIFO 字符串缓存。
- `fileUrl.ts`：按输入缓存归一化结果；location 只缓存 `host/protocol`，
  不再每次 `new URL(base)`；origin 变化或测试重置时清空。
- `taskArtifacts.ts`：`basenameOfPath` / `normalizeRelativePath` / `toExtension` 缓存。

复测（同一长会话切换）：

| 项 | 改后 |
|---|---|
| `fileUrl.ts` | < 8 ms（热；HMR 后首次约 72 ms），原生 `URL` 19–51 ms |
| `taskArtifacts.ts` | 9–29 ms |
| `stringMemo.ts` | 8 ms |
| 内容出现 | 377–415 ms |

剩余成本是 React 挂载（`react-dom` 约 270 ms）、浏览器布局/绘制
（`(program)` 约 450 ms）和 dev 模式 `jsxDEV`（约 80 ms）；
应用层还剩 `markdownArtifacts` 约 53 ms、`contentHelpers` 约 32 ms。
下一步用生产构建复测；行级虚拟化只在展开几十行工具组时才需要。
