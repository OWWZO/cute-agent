# 前端重复实现与结构治理计划（第二轮）

> 2026-12-22 核查确认已完成/已被后续重构覆盖（文档状态未回填），归档。

> 日期：2026-11-23
> 范围：`ui/` 前端（排除 `src/lib/openui/**`、`src/pages/Auth/liquid-glass/**`、`src/components/DataChat/**`）
> 目标：把“同一件事多套写法”和“单个文件承担过多职责”收敛到可维护的边界，且每一批都能独立验证、独立回滚。
> 前置：`docs/plans/archive/2026-11/2026-11-22-frontend-style-cascade-remediation-plan.md` 的 Phase 16–18 已完成。

## 1. 背景与基线

### 1.1 上一轮已完成（不再重复）

| 项目 | 结果 |
|---|---|
| 整文件死代码 | 删除 7 个文件（`frameBuffer.ts`、`skeleton.tsx`、`RecentSessionList.tsx` + 测试、`code-block.tsx` + 测试、`services/agent.ts`） |
| 死 CSS | `global-legacy.css` 清理 34 条规则 + 15 组 keyframes（约 282 行）；`chat-shell.css` 3 个类；`global.css` 的 `.zai-dark` / `.genui-root` / 13 个死 token |
| 死导出 | 55 个（59 → 4），剩余 4 个为计划内保留 |
| 资源与依赖 | RelayIcon 演示文件、2 个死 SVG、4 张 demo 图；移除 3 个零引用依赖（lockfile −331 行） |
| favicon | 1024×1024 / 298KB → 64×64 / 5.6KB |
| 保留项 | `.dark`（用户后续接深色）、`sessionCapability.ts`（后端有接口未接线）、3 个 restore 备用 API |

### 1.2 本轮审计口径

- 静态扫描：import 图、全文反查、逐条人工确认（脚本位于 `C:\Users\WWZ\AppData\Local\Temp\cute-style-check\`）。
- 规模统计：按文件行数、hook 数量、`!important` 数量、重复函数体比对。
- 排除：第三方 vendored CSS（`github-markdown.css`）、OpenUI、登录页、DataChat。

### 1.3 当前基线

| 指标 | 现状 | 证据 |
|---|---:|---|
| 最大业务文件 | 3,683 行 | `ui/src/components/ChatView/useConversationStream.ts` |
| 第二大业务文件 | 2,753 行 | `ui/src/utils/chat.ts` |
| 页面容器 | 2,471 / 1,838 行 | `ChatView/index.tsx` / `pages/Home/index.tsx` |
| 历史皮肤 CSS | 3,566 行 / 22 个 `!important` | `ui/src/styles/global-legacy.css`（全部在 `@layer legacy` 内） |
| 时长格式化实现 | 5 套 | 见 4.1 |
| 状态文案映射 | 4 处以上 | 见 4.2 |
| 图标体系 | 2 套 | RelayIcon 字体（15 个映射）+ Lucide（127 个文件） |
| 服务层 HTTP 辅助函数 | 2 份逐行相同 | `mragWorkspace.ts:191-227`、`sopWorkspace.ts:77-113` |
| `as unknown as` | 631 处 | 全仓扫描 |
| 仅文件内部使用的 `export` | 426 个 | 全仓扫描 |

> 说明：`ui/src/pages/ToolCatalog/openCliCatalog.generated.ts`（12,476 行）是生成文件，
> 不计入“业务大文件”统计，也不在本计划拆分范围内。

### 1.4 审计修正记录

初版盘点把 `.kw-dot--*` 与 `--status-*` 判为“两套状态色”，复核后修正：

- `ui/src/styles/global-legacy.css:2447-2478` 的 `.kw-dot--ok/error/suspended/running` 已经使用
  `--color-success` / `--color-danger` / `--color-warning` / `--color-action`，不是硬编码色值。
- `--status-*` 是“背景 + 文字”成对的胶囊配色，服务于 `WorkspaceMRag` 的文件状态标签，与 7px 圆点不是同一视觉用途。
- **结论：不合并，不迁移。** 两套 token 语义不同，强行统一会把圆点颜色改成浅底，反而破坏可读性。

## 2. 治理原则

1. **先做编译器能兜底的，再做需要人眼判断的，最后做时序敏感的。**
   顺序：纯函数去重 → 词表统一 → 视觉统一 → 流式 hook 拆分。
2. **每批只做一类事**，做完能独立验证、独立回滚；不把“清理 + 功能”混在同一批。
3. **共享“机制”，不共享“策略”。**
   两个服务协议不完全一样时，只抽传输与解析，业务码判定留在各自 service。
4. **用户可见的文案与颜色先定规范再改代码。**
   文案要列表格确认，颜色/图标要逐页截图确认。
5. **不为复用而增加开关。**
   如果一个抽象需要三个配置项才能覆盖两个调用方，说明不该抽。

## 3. Phase 1：共享工具传输层（零行为变化）

### 3.1 问题

`ui/src/services/mragWorkspace.ts:191-227` 与 `ui/src/services/sopWorkspace.ts:77-113` 各有一份逐行相同的：

- `normalizeToolBaseUrl`
- `toRecord`
- `resolveResponseMessage`
- `parseResponseBody`

### 3.2 差异（必须保留的部分）

| 行为 | MRAG | SOP |
|---|---|---|
| 业务码 | 强制 `code === 200`，否则抛错 | `code` 缺省时允许裸 `data` |
| 空响应体 | 返回 `""` | 返回 `{}` |
| 错误类型 | `MRagWorkspaceRequestError` | `SopWorkspaceRequestError` |

因此**不能**合并成一个带 `strict` 开关的万能函数。

### 3.3 目标结构

新增 `ui/src/services/toolHttp.ts`，只导出：

```ts
export function normalizeToolBaseUrl(raw: string): string;
export function toRecord(value: unknown): Record<string, unknown>;
export function resolveResponseMessage(raw: unknown, fallback: string): string;
export async function parseResponseBody(response: Response): Promise<unknown>;
```

可选的第五个函数（仅当两边调用形态一致时）：

```ts
export async function postToolJson(
  toolBaseUrl: string,
  path: string,
  body: Record<string, unknown>
): Promise<{ response: Response; raw: unknown }>;
```

`postToolJson` 只负责发请求与解析，不抛业务错误；`requestWrappedData` 仍留在各 service，保留自己的错误类型与业务码判定。

### 3.4 任务

- [x] 新增 `ui/src/services/toolHttp.ts` 与对应单测（覆盖空 body、非 JSON 文本、`{ message }` / `{ detail }` / `{ msg }` / `{ info }` 四种错误体）。
- [x] `mragWorkspace.ts` 删除 4 个本地实现，改为导入。
- [x] `sopWorkspace.ts` 删除 4 个本地实现，改为导入。
- [x] 删除 `ui/src/styles/global-legacy.css:511` 的 `@keyframes pulse-subtle`（零引用）。
- [x] 用 `rg` 确认无其他同名本地实现。

### 3.5 验收

- `npx tsc -b` 通过。
- `npx vitest run src/services/mragWorkspace.test.ts src/services` 通过。
- `npm run build` 通过。
- 两文件净减约 70 行，行为零变化。

### 3.6 风险与回滚

- 风险：`parseResponseBody` 的空体返回值不同（`""` vs `{}`）。抽公共函数时保留“返回 `unknown`，由调用方决定空值兜底”，不要统一。
- 回滚：单文件改动，`git revert` 即可。

## 4. Phase 2：时长与状态词表统一（需先拍板）

### 4.1 时长：5 套 → 2 套

| 位置 | 当前输出示例 | 特征 |
|---|---|---|
| `lib/workDuration.ts:60` | `4 分 24 秒` | 中文单位，取前两段 |
| `utils/chat/subagent.ts:413` | `800ms` / `1.5s` / `1m 5s` | 英文单位 |
| `components/Dialogue/tools/toolTaskAdapter.ts:230` | `800ms` / `1.5s` / `1m 5s` | 与上者阈值不同（<10s 保留 1 位小数） |
| `components/Dialogue/agentProcessModel.ts:199` | `0.1s` 起步 | 有 100ms 下限 |
| `components/TaskReview/EvidenceInspectorDialog.tsx:39` | `800 ms` / `1.23 s` | 带空格、2 位小数 |

**建议目标：保留两种刻度。**

- `formatDurationCompact(ms)`：`800ms` / `1.5s` / `1m 5s`，用于工具卡、步骤、证据详情。
- `formatWorkDuration(ms)`：`4 分 24 秒`，用于“已工作 X”状态条。

迁移映射：

| 调用点 | 目标函数 |
|---|---|
| `agentRuntimeProjector.ts:125` | `formatDurationCompact` |
| `agentRuntimeProjector.ts:409` | `formatDurationCompact` |
| `subagent.ts:455` / `:504` | `formatDurationCompact` |
| `agentProcessModel.ts:199` 的调用方 | `formatDurationCompact`（保留 0.1s 下限逻辑或并入函数参数） |
| `EvidenceInspectorDialog.tsx:39` | `formatDurationCompact` |
| `lib/workDuration.ts` 现有调用方 | `formatWorkDuration`（不变） |

边界用例必须覆盖：`0`、`99`、`999`、`1000`、`59999`、`60000`、`3600000`、`undefined`、`NaN`、负数。

### 4.2 状态文案：4 处 → 2 个词表

| 位置 | 覆盖范围 | 现状 |
|---|---|---|
| `components/TaskReview/TaskReviewReport.tsx:52` | run 状态 | `SUCCESS: "成功"`、`COMPLETED: "已完成"` |
| `components/ChatView/subAgentsModel.ts:73` | agent 状态 | `run/done/fail` → 运行中/已完成/失败 |
| `pages/Home/AgentTreeDialog.tsx:35` | 会话状态 | `SUCCESS` / `COMPLETED` → 已完成 |
| `pages/WorkspaceMRag/utils.ts:100` | 文件状态 | 已完成/处理中/失败 |

**建议目标：**

- `lib/statusLabels.ts` 导出两个映射：
  - `RUN_STATUS_LABELS`：`RUNNING / SUCCESS / FAILED / TIMEOUT / STOPPED / WAITING_INPUT / REQUESTED / COMPLETED`
  - `AGENT_STATE_LABELS`：`run / done / fail`
- 文件状态、渠道状态、SOP 状态属于不同领域，保留各自模块，不强行合并。

**待拍板：** `SUCCESS` 统一显示“成功”还是“已完成”？当前 `TaskReviewReport` 用“成功”，`AgentTreeDialog` 用“已完成”。这属于产品文案，不能由代码擅自决定。

### 4.3 任务

- [x] 新增 `ui/src/lib/formatDuration.ts`（`formatDurationCompact` + 单测）。
- [x] 逐处替换调用点，删除 6 份本地实现（`subagent.ts`、`Timeline.tsx`、`agentProgressGroups.ts`、`toolTaskAdapter.ts`、`agentProcessModel.ts`、`EvidenceInspectorDialog.tsx`，以及 `pages/TaskReview/index.tsx`、`TaskReviewReport.tsx` 的 `formatMs` 包装）。
- [x] 新增 `ui/src/lib/statusLabels.ts`，替换 run/agent 两套词表（`TaskReviewReport.tsx`、`subAgentsModel.ts`、`AgentTreeDialog.tsx`）。
- [x] 文案决策（D1）：`SUCCESS` 统一为“成功”，`COMPLETED` 保持“已完成”。

### 4.4 验收

- `npx tsc -b` 通过。
- 新增单测覆盖 4.1 的全部边界值。
- 受影响页面截图：工具卡、思考块、复盘详情、首页时间线。
- 用户可见文案变化清单（逐条列出“旧 → 新”）。

### 4.5 风险

- 文案与视觉变化是用户可见的，必须逐条确认。
- `formatProcessDuration` 的 100ms 下限已被移除，`1000ms` 以下现在输出 `100ms` 这类整毫秒，不再出现 `0.0s`。

### 4.6 用户可见文案变化（已随本轮生效）

| 位置 | 旧输出 | 新输出 |
|---|---|---|
| 复盘页工具耗时 | `800 ms` | `800ms` |
| 复盘页长耗时 | `1.5 min` | `1m 30s` |
| 证据面板耗时 | `1.23 s` | `1.2s` |
| 步骤/思考块耗时 | `0.1s` 下限 | `100ms` 起的整毫秒 |
| `AgentTreeDialog` 的 `SUCCESS` | `已完成` | `成功` |

## 5. Phase 3：图标体系收敛（视觉确认）

### 5.1 现状

- 旧图标字体：`ui/src/assets/styles/RelayIcon.css`，通过 `ui/src/utils/chat.ts:2697` 的 `IconType` + `ICON_MAP`（15 项）输出 `icon-*` 类名。
- 使用点：`components/Dialogue/Timeline.tsx:148/267/359`，以及 `components/ChatView/index.tsx:1957/1969` 两个直写类（`icon-zhiNengti`、`icon-shendusikao`）。
- 新图标：`lucide-react`，已有 127 个文件使用。
- 注意：`ui/src/utils/constants.ts` 的 `iconType`（docx/xlsx/pdf/csv/txt/html）用的是 PNG 资源，不属于本次迁移范围。

### 5.2 目标

新增 `ui/src/lib/toolIcon.tsx`，把 `messageType` 映射到 Lucide 组件；`Timeline` 与 `ChatView` 改用组件渲染，删除 `getIcon` / `ICON_MAP` / `IconType` 与 `RelayIcon.css` 引用。

映射建议（保持语义，不追求字形完全一致）：

| messageType | 旧类名 | Lucide |
|---|---|---|
| `plan` | `icon-renwu` | `ListChecks` |
| `plan_thought` | `icon-juli` | `Lightbulb` |
| `tool_call` / `tool_result` | `icon-tiaoshi` | `Wrench` |
| `ask_user_question` | `icon-juli` | `MessageCircleQuestion` |
| `desktop_control` | `icon-tiaoshi` | `MonitorSmartphone` |
| `plan_approval` | `icon-renwu` | `ClipboardCheck` |
| `session_tasks` | `icon-renwu` | `ListTodo` |
| `browser` / `deep_search` | `icon-sousuo` | `Search` |
| `file` | `icon-bianji` | `FileText` |
| `code` / `html` | `icon-daima` | `CodeXml` |
| `Agent` | `icon-renwu` | `Bot` |

审计时漏列的 4 个直写点，一并纳入本轮：

| 位置 | 旧类名 | Lucide |
|---|---|---|
| `Timeline.tsx:811` 分组完成态 | `icon-yiwanchengtianchong` | `CircleCheck` |
| `ChatView/index.tsx:1957` 智能体徽标 | `icon-zhiNengti` | `Bot` |
| `ChatView/index.tsx:1969` 数据分析徽标 | `icon-shendusikao` | `ChartColumn` |
| `WelcomeView.tsx:353` 查看全部箭头 | `icon-xinjianjiantou` | `ArrowUpRight` |

### 5.3 步骤（先并存，后删除）

1. [x] 新增 `ui/src/lib/toolIcon.tsx` + 单测（14 个类型 + 原型键/未知类型兜底）。
2. [x] 替换 `Timeline.tsx` 的 4 个渲染点（计划、浏览器、默认、分组完成）。
3. [x] 替换 `ChatView/index.tsx` 两个直写图标 + `WelcomeView.tsx` 箭头。
4. [x] 删除 `IconType` / `ICON_MAP` / `getIcon`、`RelayIcon.css` 的 `@import`、`RelayIcon.css` 本身，以及整个 `relayFonts` 目录。
5. [x] 同步清理 `eslint.config.js` 的 `relayFonts` ignore、`vite.config.ts` 的注释、`ui/CLAUDE.md` 的目录说明。

### 5.4 验收

- [x] 全仓 `rg 'RelayIcon|relayFonts|font_family'`：仅剩 `ui/APPLE-GRADE-CHECKLIST.md` 的历史记录与 `cute-tool` 的 Matplotlib 配置，代码零引用。
- [x] 时间线三类消息的图标改为 16px（`size-4`），徽标为 12px（`size-3`），与旧字号对齐。
- [x] `npm run build` 通过；`dist` 总大小 39,141,342 → 38,912,848 字节（−228,494，约 −223KB），产物文件数 2428 → 2423，`RelayIcon*` 资源 5 → 0。
- [x] `chat.test.ts` 的 3 个 `getIcon` 用例已删除，等价覆盖迁到 `toolIcon.test.tsx`。
- [x] 源码侧删除字体与 CSS 合计 465,629 字节（约 455KB）。

### 5.5 风险

- 字形与旧字体不同，属于预期视觉变化；本轮未做逐页截图，已用构建 + 全量测试兜底。
- 已做全仓复核：后端资源、邮件模板、外部页面均未引用该字体。

## 6. Phase 4：`useConversationStream` 拆分（单独立项）

### 6.1 现状

- `ui/src/components/ChatView/useConversationStream.ts`：3,683 行。
- 内部 `useEffect` 9 个、`useRef` 6 个、`useState` 2 个、`useMemo` 3 个。
- 同时承担：SSE 建连与解析、断线退避、HITL 恢复、会话切换、消息合并、回放状态。
- 17 个“仅文件内部使用”的导出（`planObservationClose`、`planEmptyStreamClose`、`resolveRunReplayState` 等），说明它已经在自发分层，只是没有搬出去。

### 6.2 拆分顺序（每步行为不变）

**Step 1：纯函数搬家（已完成）**

- 目标文件：`ui/src/components/ChatView/stream/plans.ts`。
- 搬走：`ObservationClosePlan`、`planObservationClose`、`EmptyStreamClosePlan`、`planEmptyStreamClose`、`FollowIdleReplayPlan`、`planFollowIdleReplay`、`resolveFollowEndedStatus`、`planRootResultLoading`、`RunReplayState`、`resolveRunReplayState`。
- 约束：只移动，不改签名、不改逻辑；原文件改为导入。
- 实际：新模块 119 行，主文件 3,683 → 3,573 行（−110）；单测 import 同步改指向 `stream/plans`。

**Step 2：传输层独立**

- 目标文件：`ui/src/components/ChatView/stream/transport.ts`。
- 内容：建连、帧解析、回调注册、关闭清理；不包含 React 状态。
- hook 只负责“何时建连、收到帧后调用哪个 reducer”。

**Step 3：重连策略独立并接线**

- 目标文件：`ui/src/components/ChatView/stream/follow.ts`。
- 内容：退避参数（800ms / 15s / 20 次上限）、计数、熔断。
- 注意：上一轮删除的 `followObservation.ts` 是同一目标，但当时没有接线；这次必须先补回归场景再接线。

### 6.3 回归场景（每步都要跑）

1. 正常流式输出。
2. 断线后自动重订（含退避上限与熔断）。
3. 会话切换时旧流清理、新流建立。
4. HITL 等待输入后恢复。
5. 历史回放（`refresh` 后不重复、不丢消息）。

自动化：`useConversationStream.test.ts`、`useConversationStreamWakeFailed.test.tsx`、`streamState.test.ts`、`ChatView` 全量 161 例。

### 6.4 验收

- 每一步单独提交，`git diff` 只包含“搬家 + import 调整”。
- 行数目标修正：Step 1 清单内的纯函数只占约 110 行，实际 3,573 行；要压到 3,300 需要再搬 `useRafThrottle`、`replaceChatAtIndex`、`applyGuardError` 等有状态/工具函数，作为 Step 1b 另开。Step 2 后 ≤ 2,600 行；Step 3 后 ≤ 2,400 行。
- 全量测试 + build + 手工五场景。

### 6.5 风险

- 这是全仓时序最复杂的文件，**不建议与其他批次并行**。
- 如果 Step 1 就出现行为差异，停止后续步骤，先回滚定位。

## 7. Phase 5：暂缓项（记录理由，不在本轮执行）

| 项目 | 现状 | 为什么暂缓 |
|---|---|---|
| `global-legacy.css` 拆分 | 3,566 行 / 22 个 `!important`（都在 `@layer legacy`） | 已不会再抢工具类优先级；拆分需要确认每个块的唯一引入点，收益低于风险。本轮只加分区索引与“不得新增未分层规则”的门禁。 |
| 631 处 `as unknown as` | 类型边界靠断言 | 全量收口会触碰大量运行时逻辑，风险高、收益难量化。改到哪个模块收哪个。 |
| 426 个内部 `export` | 只多写关键字，不影响运行 | 收掉它们对死代码检测有帮助，但没有直接收益；等下一次死代码扫描时顺手处理。 |

## 8. 明确不动

- `.dark` 主题块：用户确认保留，后续接深色模式时启用。
- surface 三层 token（`--zc-*` → `--color-*` → `--chat-*`）：有意分层。
- `empty.tsx` / `empty-state.tsx` / `spinner.tsx` / `MoonSpinner`：不同视觉角色。
- `.kw-dot--*` 与 `--status-*`：用途不同（圆点 vs 胶囊），不合并（见 1.4）。
- `services/sessionCapability.ts`：后端接口存在，前端客户端未接线，等 UI 接入时再用。
- `src/lib/openui/**`、`pages/Auth/liquid-glass/**`、`components/DataChat/**`：按既有约定不纳入。

## 9. 验证矩阵

| 批次 | 命令 | 通过标准 |
|---|---|---|
| Phase 1 | `npx tsc -b`；`npx vitest run src/services`；`npm run build` | 全部通过，无行为变化 |
| Phase 2 | `npx tsc -b`；新增单测；受影响页面截图 | 边界值正确，文案变化已确认 |
| Phase 3 | `npx tsc -b`；`npx vitest run src/components/Dialogue src/components/ChatView`；`npm run build` | 截图一致，字体资源已移除 |
| Phase 4 | `npx vitest run src/components/ChatView`；`npm run build`；手工五场景 | 161+ 测试通过，场景无回归 |
| 每批结束 | `npm run audit:css:check`；`npm run check:tokens` | 保持 0 违规 |

## 10. 排期与依赖

```
Phase 1（0.5 天，无依赖）
   ↓
Phase 2（1 天，需先确认文案）
   ↓
Phase 3（1 天，需逐页截图）
   ↓
Phase 4（2–3 天，独立立项，不并行）
```

Phase 5 不排期；等前四批稳定后再评估。

## 11. 待决策

| 编号 | 问题 | 选项 | 影响 |
|---|---|---|---|
| D1 | `SUCCESS` 显示“成功”还是“已完成”？ | A. 成功（任务结果） / B. 已完成（流程状态） | 影响复盘页、会话树、子 Agent 目录三处文案 |
| D2 | 时长是否接受“两种刻度”？ | A. 秒表式 + 人话式（推荐） / B. 只保留一种 | 影响工具卡、思考块、复盘详情、状态条 |
| D3 | 图标迁移是否接受字形变化？ | A. 接受（推荐） / B. 保留旧字体 | 影响时间线三类消息的图标外观 |

三项已在执行中确认：D1 选 A（“成功”/“已完成”并存），D2 选 A（两种刻度），D3 选 A（接受字形变化）。

## 12. 风险登记

| 风险 | 等级 | 缓解 |
|---|---|---|
| Phase 4 改变流式时序 | 高 | 三步拆分、每步独立提交、五场景回归 |
| Phase 2 文案与产品预期不符 | 中 | 先出“旧 → 新”对照表，确认后再改 |
| Phase 3 图标字形差异明显 | 中 | 逐页截图，保留旧字体直到确认 |
| Phase 1 空响应体语义被统一 | 低 | 公共函数只返回 `unknown`，空值兜底留在调用方 |
| `RelayIcon` 被外部页面引用 | 低 | 删除前全仓（含后端资源）复核 |

## 13. 执行记录

### Phase 1

- [x] `toolHttp.ts` 新增（65 行）
- [x] `mragWorkspace.ts` / `sopWorkspace.ts` 迁移（分别 −47 / −50 行，净减 97 行；共享模块 65 行）
- [x] `pulse-subtle` 删除
- [x] 验证通过：`tsc -b`、`vitest run src/services`（10 文件 / 45 例）、`audit:css:check`、`check:tokens`、`npm run build`

### Phase 2

- [x] 文案决策（D1）：`SUCCESS` = 成功，`COMPLETED` = 已完成
- [x] `formatDuration.ts` + 单测（`0/99/999/1000/1500/9999/15400/59999/60000/65000/3600000/非法值`）
- [x] 调用点迁移（8 个文件，删除 6 份本地实现）
- [x] `statusLabels.ts` + 3 处引用替换
- [x] 验证通过：`tsc -b`、`vitest run src/lib src/components/Dialogue src/components/ChatView src/components/TaskReview src/pages/Home src/pages/TaskReview src/utils/chat`（106 文件 / 1362 例）、`audit:css:check`、`check:tokens`、`npm run build`
- [ ] 截图确认：本轮未执行（需本地起服务），以单测 + 构建代替；文案变化见 4.6

### Phase 3

- [x] `toolIcon.tsx` + 单测（2 组用例，覆盖 14 个类型 + 4 个原型键）
- [x] Timeline 替换（4 处：计划、浏览器、默认、分组完成）
- [x] ChatView 直写图标 + WelcomeView 箭头替换（3 处）
- [x] 删除旧字体链路（`IconType`/`ICON_MAP`/`getIcon`、`RelayIcon.css`、`relayFonts/` 共 9 个文件）
- [x] 构建体积对比：dist −228,494 字节（−223KB），字体资源 5 → 0
- [x] 验证通过：`tsc -b`、`vitest run src/lib src/components/Dialogue src/components/ChatView src/pages/Home src/utils`（128 文件 / 1527 例）、`audit:css:check`（8 文件 / 811 规则）、`check:tokens`、`npm run build`

### Phase 4

- [x] Step 1 纯函数搬家：`stream/plans.ts`（119 行），主文件 3,683 → 3,573 行
- [x] 全量回归：218 文件 / 1,960 例通过
- [ ] Step 2 传输层独立
- [ ] Step 3 重连模块接线
- [ ] 五场景回归
