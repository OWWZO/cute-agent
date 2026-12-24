---
title: ChatView E2E 问题总账
type: reference
status: active
owner: wwz
created: 2026-12-14
last_reviewed: 2026-12-18
verified_commit: e4881846f
scope: Ego Lite 真实浏览器 + ChatView 前端验收
source_zread:
supersedes:
superseded_by:
---

# ChatView E2E 问题总账

## 证据基线

- 代码基线：当前工作区（本轮清理旧链路/兼容代码后复验）
- 核对日期：2026-12-18
- 主要来源：
  - `docs/e2e/chatview-product-matrix-2026-12-11.md`
  - `docs/e2e/chatview-window-session-queue-e2e-2026-12-14.md`
  - `docs/e2e/chatview-200-case-matrix-2026-12-16.md`
- 脚本目录：
  - `C:\Users\WWZ\ego\cute-deadcode-e2e-20261218\`
  - `C:\Users\WWZ\ego\chatview-p0p1-20261211\`
  - `C:\Users\WWZ\ego\cute-e2e-20261214\`
  - `C:\Users\WWZ\ego\cute-combo-20261214\`
  - `C:\Users\WWZ\ego\cute-extreme-20261214\`
  - `C:\Users\WWZ\ego\cute-extreme-20261216\`
  - `C:\Users\WWZ\ego\cute-daily-journeys-20261216\`
  - `C:\Users\WWZ\ego\cute-expanded-matrix-20261216\`
  - `C:\Users\WWZ\ego\cute-hitl-stop-tree-20261214\`
  - `C:\Users\WWZ\ego\cute-combo-next-20261214\`
  - `C:\Users\WWZ\ego\cute-report-only-20261214\`
  - `C:\Users\WWZ\ego\cute-200-matrix-20261216\`
  - `C:\Users\WWZ\ego\cute-hitl-stop-tree-20261214\`
- 状态定义：
  - `未修复`：已确认的产品问题，需后续修复。
  - `待复验`：现象存在，但可能是脚本/时序导致，需再确认。
  - `已修复`：历史 bug 已有修复与复验证据。
  - `观察项`：当前不一定是 bug，但语义需要记录。
  - `测试限制`：Ego 脚本或定位方式限制，不是产品故障。
- 汇总原则：同一根因的不同编号会合并成一个问题簇，但保留原始编号与证据，方便回溯。

## 2026-12-18 旧链路清理后真实浏览器复验

- 启动方式：`pwsh -NoProfile -ExecutionPolicy Bypass -File scripts\start-all.ps1`，
  一键重启 Python `1601/1602`、评测 `8765`、后端 `8100`、前端 `3000`；四个健康检查均通过。
- 浏览器：Ego Lite TaskSpace `cute-deadcode-e2e-20261218`；页面 `http://localhost:3000/`；账号 `root`。
- 附件占位符链路：打开历史会话“首页参考 [Image #1]，弹窗参考 [Image #2”，
  `home.png`、`dialog.png` 两张附件卡片与正文占位符顺序均可见；终答明确指出
  `home.png` 在“首页参考”之后、`dialog.png` 在“弹窗参考”之后；无欢迎页/加载残留/错误文案。
- 普通发送与刷新恢复：分别发送 `DEADCODE_E2E_20261218_0412`、`DEADCODE_E2E_20261218_0527`、
  `DEADCODE_E2E_20261218_0641`，等待“工作中”消失后确认助手终答精确可见；刷新后终答仍可见，
  `历史身份缺失|当前会话不存在|会话轨迹读取失败|加载中|正在恢复登录状态` 均未命中。
- 计划行链路：进入 Plan Mode 的历史会话仍显示“查看完整计划”、计划标题、四个有序步骤与
  `EnterPlanMode` / `Write` / `AskUserQuestion` / `ExitPlanMode` 工具状态；刷新后计划内容保持。
- 结论：本次删除 `PlanSection` 旧协议兼容、`isConclusionEligibleLiveFrame`、`buildHistoryDialogue`、
  BSK `LegacyDelegate` 和测试专用重载后，前端可见行为未改变；未发现新增缺陷。

## 2026-12-14 会话权威改动后复验

- 复验环境：重启后端 `8100`（PID 32892）与前端 Vite `3000`（PID 30888）；
  Ego Lite TaskSpace 11/12；脚本目录 `C:\Users\WWZ\ego\cute-121-rerun-20261216\`。
- 2026-12-14 修复后专项复验：Ego Lite TaskSpace 13、脚本目录
  `C:\Users\WWZ\ego\cute-fix-verify-20261214\`，前后端仍是 `3000` / `8100`。
  - 队列折叠摘要：构造 4 条 HELD 消息后，`data-testid=session-queue-summary-preview`
    一次性显示 4 条 preview，`4 条已暂停` 与摘要内容一致；ISSUE-002 复核通过。
  - 子 Agent 过程页：两 Agent 会话详情显示 `Write` + `Bash`；刷新页面后再次打开，
    `执行了 2 个步骤（2 个工具）` 组 `aria-expanded=true` 且两条工具文本仍可见；
    ISSUE-018 复核通过。
  - HITL 语义断言：刷新后终答为“没问题，你选了蓝色，我就用蓝色。”，
    `blueConfirmCount=2`，`hasPending=false`、`hasIdentityMissing=false`；旧死断言已消除。
  - 轻量组合：第一标签页恢复队列会话、第二标签页侧栏出现该新会话；
    当前会话无文件时不误报文件存在，显示 `当前会话暂无文件`。
- 2026-12-14 重排操作顺序复验（Ego Lite TaskSpace 14，脚本目录
  `C:\Users\WWZ\ego\cute-combo-reorder-20261214\`）：
  - 新建任务 → 连发指导 → 刷新 → 停止：刷新没有欢迎页；停止后两条指导进入
    `2 条已暂停`，折叠摘要显示两条。
  - 停止后直接发送：弹出 `choice`，选择“清空后发送”后旧队列不再重放；
    刷新后新任务仍在，旧指导 marker 消失。
  - 队列展开 → 再次发送 → 清空：展开态 4 条消息的“编辑/取消”各自可用；
    再次发送仍弹 `choice`，清空后队列消失。
  - 多标签：主标签切换到 Agent 会话并刷新后，第二标签侧栏仍能看到该会话。
  - 新发现产品问题：见 ISSUE-019。
  - 队列取消：对单条 HELD 消息点“取消”，出现“已取消排队消息”，队列与摘要同步清空。
  - 会话树/多标签：Agent 会话树显示“共 3 个会话 · 当前子树 3 个”；
    第二标签切到另一个会话后正常显示该会话内容，没有欢迎页中间态。
- 121 主链路：
  - 双 Agent 并发写 `121-v3-a.txt` / `121-v3-b.txt` 成功，主终答显示两个文件与内容，
    `hasSessionMissing=false`、`hasIdentityMissing=false`，CDP console/network issue 为 0。
  - 刷新后主会话自动恢复，没有欢迎页中间态，文件卡、终答与上下文用量都保留。
  - 智能体名册显示 `2 个智能体`；两个子 Agent 预览都能打开，子会话 ID 可见；
    子 Agent A 的执行过程可见 `执行了 2 个步骤`。
  - HITL：刷新后提问与选项仍可恢复；选择“蓝色”提交后 Agent 继续并产出终答。
    注意模型原句不是固定 `已确认：你选择了蓝色`，而是 `没问题，你选了蓝色，我就用蓝色。`，
    `round-13-hitl-refresh-final.mjs` 已改为语义断言（匹配“你选了/我就用蓝色”），
    不再死盯整句文案。
  - 会话文件卡与右侧预览能打开 `hello-a`，没有“该文件不在会话产物中”。
- 会话权威专项：
  - 1 秒停止：prompt + `已停止。你可以继续发送新消息。` 保留，没有空轨迹；刷新后一致。
  - 多标签：标签 A 新建任务后，标签 B 侧栏 2–3 秒内出现该会话；标签 B 主区仍保持欢迎页，
    这是 ZCode 对齐后的预期行为（不强跟随）。
  - 停止后队列：两条指导消息留下 `2 条已暂停`；再发新任务时弹出 `choice`，提供
    “清空后发送 / 保留并发送”。选择“清空后发送”后旧指导不再随新任务重放。
- 本轮新观察：
  - `round-08-trace` 在子 Agent 预览里没有逐项显示 `Write` / `Bash` 文本，只显示
    `执行了 2 个步骤（2 个工具）`；另一处完整预览曾显示 `Write` / `Bash`。
    这更像工具详情的折叠/视图差异，不是“历史身份缺失”，但还没有稳定复现路径。
  - 队列折叠摘要已改为由全部队列项派生；两条指导会同时出现在折叠态。
  - 子 Agent 过程页的工具组折叠态已按稳定组身份持久化，详情预览默认展开；
    刷新/重开不再因为“挂载时刚好已完成”而只剩 `执行了 2 个步骤`。
  - 旧 121 脚本里 `round-14`/`round-15` 的硬编码 `@` ref 失效，已按实时快照改用新 ref；
    这是测试脚本限制，不是产品故障。

## 总览

| 类别 | 数量 | 编号 |
|---|---:|---|
| 未修复产品问题 | 7 个问题簇 | ISSUE-003～ISSUE-007、ISSUE-013 |
| 待复验问题 | 5 个 | ISSUE-008、ISSUE-014、ISSUE-015、ISSUE-016、marker 延迟 |
| 观察项 | 2 个 | P2-06、ISSUE-021 |
| 已修复问题 | 8 个 | P0-BUG-01、P1-BUG-02、ISSUE-001、ISSUE-002、ISSUE-012、ISSUE-018、ISSUE-019、ISSUE-020 |
| 测试限制 / 脚本问题 | 13 个 | TL-01～TL-13 |

## 产品问题明细

本节保留历史条目，当前状态以每条“状态”与上方总览为准；已修复条目不再逐条搬迁，避免丢失证据链。

### ISSUE-001 刷新恢复出现欢迎页中间态、队列短暂消失

- 原编号：`E2E-20261214-P1-01`、`E2E-20261214-P1-10`、`E2E-20261214-P2-09`
- 状态：已修复；2026-12-14 百轮修复后复验通过，P1。
- 用户操作：
  - 新建任务 → 发长任务 → 运行中连续发指导 → 立刻刷新。
  - 三层 Agent 树刚启动 2 秒时刷新。
  - 4 条排队消息后刷新并立即采样。
- 现象：
  - 普通长任务刷新：`加载中` → `Let's build` → 恢复会话。
  - 三层树运行中刷新：`加载中/暂无会话` → `Let's build` → 恢复树会话。
  - 队列刷新：短时间显示 `no queue`，随后恢复为 `4 条已暂停`。
- 影响：用户可见地“找不到当前在哪”；数据最终能恢复，但中间态容易被理解成任务丢失。
- 修复结论：`P0-BUG-01` 修好普通“新建首条消息后刷新”；后续首帧 viewed session 同步绑定与 guidance ACK 不重连覆盖，补齐运行中队列场景。2026-12-14 百轮复验中短提示词刷新、停止刷新无欢迎页。
- 证据：`round-25-refresh-flash.mjs`、`round-05-live-combo-continue.mjs`、`round-10-tree-live-refresh.mjs`、`round-02-burst-queue-reload-stop.mjs`、`round-04-refresh-phase.mjs`。
- 200 组矩阵复验：26–200 批次 `reload-welcome` 29 次。
- 2026-12-14 只测不修复现：TaskSpace 19，新建长任务后 1 秒左右注入指导，注入时可见 `1 条排队`；刷新后 2.2 秒采样，队列 marker 短暂不可见，主区没有回欢迎页；点击停止后又重新看到 marker，但队列计数消失。证据：`09-live-inject-stop-queue.mjs`。

### ISSUE-002 队列折叠摘要只显示第一条

- 原编号：`E2E-20261214-P2-02`
- 状态：已修复；2026-12-14 单测通过。
- 用户操作：运行中连续发两条指导，观察“待处理消息”折叠卡片。
- 现象：计数显示 `2 条排队`，但摘要只显示第一条指导内容。
- 影响：用户知道有两条，但折叠态看不到第二条是什么。
- 根因：数据正确；折叠摘要固定取 `items[0].preview`，和计数使用全量 `items` 的口径不一致。
- 修复：折叠摘要改为 `items.map(preview).join("；")`，并保留两行截断与完整 `title`；
  组件测试断言两条 HELD 消息都出现在折叠态。
- 验证：`SessionQueueBar.test.tsx` 通过。
- 证据：`round-03-new-task-queue.mjs`、`round-18-expand-immediate.mjs`。

### ISSUE-019 队列“编辑”载入的草稿刷新后丢失

- 状态：已修复；2026-12-14 真实浏览器复验通过。
- 用户操作：运行中发指导 → 停止 → 展开“待处理消息” → 点某条消息的“编辑” →
  刷新页面。
- 现象：点“编辑”当时会删除该队列项、把文本载入输入框并提示“已载入输入框”；
  刷新后输入框恢复为空，草稿消失，队列项也已经没了。
- 影响：用户以为已经“拿回来继续改”，刷新后内容丢失；属于数据可见性问题。
- 当前判断：队列编辑动作只改前端输入态，没有把草稿写进会话级持久化或恢复流程；
  不是这次队列摘要/工具组折叠修复引入的回归。
- 修复：新增 `conversationDraftStorage.ts`，按当前 product scope 将会话草稿写入
  `sessionStorage`；Home 首帧 hydrate、`conversationDrafts` 变化时持久化；
  队列“编辑”在载入 `composerDraft` 的同时调用 `onInputDraftChange`，走既有草稿链路。
- 复验：`C:\Users\WWZ\ego\cute-issue019-verify-20261214\` 中构造“运行 → 发指导 →
  停止 → 队列编辑 → 刷新”，刷新后 `textarea=DRAFT_EDIT_TARGET_RESTORED`、
  `submitDisabled=false`、`hasWelcome=false`；提交后输入框清空、文本进入时间线，
  再刷新输入框仍为空。
  - 边界确认：切会话时未提交草稿是否保留沿用既有“未提交草稿”规则，不在 ISSUE-019
    的修复范围内；本次只保证队列编辑草稿在刷新时恢复、提交后清空。
  - 2026-12-14 再次复核（TaskSpace 16）：新建任务 → 发指导 → 停止 → 队列编辑 →
    刷新，`FINAL_EDIT_MARKER` 恢复到输入框、提交按钮可用、无欢迎页；提交后输入框清空，
    第二标签页打开同一会话能看到终答“已收到 FINAL_EDIT_MARKER。”。
  - 多标签新会话同步：第二标签新建 `MULTITAB_NEW_SESSION_SYNC` 后，第一标签侧栏出现该会话；
    第一标签不强跟随，仍停在原会话，符合既定边界。
- 证据：`C:\Users\WWZ\ego\cute-combo-reorder-20261214\07-queue-edit.mjs`、
  `08-edited-draft-reload-submit.mjs`、`09-check-disabled-draft.mjs`。

### ISSUE-003 暂停队列隐式恢复语义不清，运行中发送语义不一致

- 原编号：`E2E-20261214-P2-03`、`E2E-20261214-P1-11`
- 状态：待复验，P1/P2；服务端 `inputRouting` 已接管。
- 用户操作：
  - 运行中发指导 → 停止 → 刷新确认暂停队列 → 直接发送新任务。
  - 运行中再次点击 Submit 发送“指导”消息。
- 现象：
  - 停止后直接发新任务：旧暂停消息显示为 `1 条排队` 并被消费，但最终回复只含新任务关键字，旧指导内容没有生效。
  - 显式点“继续”：旧指导会重新生效。
  - 刷新恢复后的运行中发送：消息有时进入队列，有时直接开新 turn，最终回复变成泛化的 `收到。`
- 影响：用户无法预测“运行中发消息”到底是排队指导、新任务，还是隐式恢复旧队列。
- 当前判断：前端已不再用运行态自行预判 inject；运行中 guide、停止后 HELD choice 由服务端投影决定。需按刷新恢复、停止后直接发送、队列继续三条路径复验。
- 证据：`round-08-resume-queue.mjs`、`round-09-resume-observe.mjs`、`round-19-explicit-resume.mjs`、`round-08-concurrent-send-inspect.mjs`、`round-09-settle-refresh-switch.mjs`。

### ISSUE-004 新会话在运行标签页之间未即时同步

- 原编号：`E2E-20261214-P2-04`，并在 `E2E-20261214-P1-10` 中再次出现。
- 状态：未修复，P2/边界 P1。
- 用户操作：标签 A 新建任务并发送 → 查看标签 B。
- 现象：标签 B 侧栏没有即时出现新会话，主区仍停在欢迎页，不跟随标签 A 的当前运行会话。
- 影响：用户在同一浏览器多个标签页之间切换时，需要手动点会话才能进入。
- 当前判断：不是后端丢数据，是前端“当前会话/会话列表”跨标签同步缺口；续测确认运行态、队列态、停止态也不广播。
- 证据：`round-21-multitab-run.mjs`、`round-22-multitab-diag.mjs`、`round-24-multitab-sidebar.mjs`、`round-10-tree-live-refresh.mjs`、`round-09-multitab-run.mjs`。
- 200 组矩阵复验：第 1–25 组 `other-tab-not-followed` 5 次。

### ISSUE-005 撤销后修改重发导致结果丢失、空轨迹和提示词错位

- 原编号：`E2E-20261214-P2-05`、`E2E-20261214-P1-07`、`E2E-20261214-P1-12`
- 状态：未修复，P1。
- 用户操作：
  - 完成一条消息 → 撤销并编辑 → 修改 prompt → 重新提交。
  - 部分已完成 turn 上再次尝试撤销并检查刷新恢复。
- 现象：
  - `page.fill()` 填入的新值正确，但提交后没有新终答。
  - 主区显示“这个会话还没有可展示的工作轨迹”。
  - 刷新后只恢复旧 prompt 与旧终答，新内容不存在。
  - 续测中撤销按钮在部分 turn 上不可点击或不可见。
  - 后续发送时，会话标题仍是旧 prompt，但回复区出现编辑后的终答和另一条指导终答并列。
- 影响：用户以为重发成功，实际结果丢失或身份错位。
- 当前判断：撤销动作、新 run 投影、会话标题和终答身份之间没有稳定绑定；后端是否写入所有新 run 仍需查库确认。
- 证据：`round-10-undo-edit.mjs`～`round-17-undo-fill-resend.mjs`、`round-18-undo-resend-recovery.mjs`、`round-07-undo-combo.mjs`、`round-09-settle-refresh-switch.mjs`。
- 2026-12-14 只测不修复现：TaskSpace 21 中点击“撤销并编辑”返回 false（页面当时已完成并出现后台任务继续处理），所以编辑 marker 没有真正提交；本轮不能作为 ISSUE-005 新证据，只记为脚本未命中撤销入口。

### ISSUE-006 三层 Agent 树智能体计数只显示直接子节点

- 原编号：`E2E-20261214-P1-08`
- 状态：未修复/需产品确认，P1/P2 边界。
- 用户操作：要求根派发 `根 -> A -> A3`、`根 -> B -> B3` 的五会话树。
- 现象：会话树显示 `共 5 个会话 · 当前子树 5 个`，但顶部/底部可见计数只显示 `2 个智能体` / `2`。
- 影响：用户看到树数据完整，但计数口径像只统计直接子 Agent，容易误以为孙层丢失。
- 当前判断：数据层完整，UI 计数口径需要确认是否应改为“全部子会话数”或分别显示“直接子 Agent / 全部会话”。
- 证据：`round-08-agent-tree-observe.mjs`、`round-09-tree-drill-inspect.mjs`、`round-10-tree-expand.mjs`。

### ISSUE-007 三层 Agent 树刷新后下钻入口不稳定

- 原编号：`E2E-20261214-P2-14`
- 状态：待复验/未修复，P2。
- 用户操作：三层树运行中刷新，等待根回复 `TREE_LIVE_DONE` 后打开“查看 Agent 树”。
- 现象：
  - 刷新后侧栏树标题被截断。
  - 主区能看到 A 分支文件卡和完整结论，但没有抓到可点击树按钮。
  - TaskSpace 5 的同类任务能看到完整树和 A3 轨迹，续测没有稳定复现同一入口。
- 影响：树的真实数据存在，但用户可能找不到进入孙层轨迹的入口。
- 当前判断：问题集中在刷新后的树入口/当前节点恢复；测试脚本对截断文本定位也增加了不确定性。
- 证据：`round-10-tree-live-refresh.mjs`、`round-11-tree-result.mjs`、`round-16-long-by-aria.mjs`、`round-12-tree-guide-multitab.mjs`。

### ISSUE-012 快速连续发送消息吞掉中间消息

- 原编号：`E2E-20261214-P1-15`
- 状态：已修复；2026-12-14 百轮修复后复验通过，P1。
- 用户操作：新建任务后连续发送 `DAILY_BASIC_ONE`、`DAILY_BASIC_TWO`、`DAILY_BASIC_THREE`，每条只等关键字出现后立刻发下一条。
- 现象：第二条曾显示为 `1 条排队`，第三条出现后第二条从主时间线消失；刷新后只恢复第一条 prompt 和第三条终答。
- 影响：用户以为三条都发了，实际中间指令没有进入最终轨迹。
- 根因结论：服务端已写入 inbox；前端 guidance ACK 后过早删除 optimistic command，且 guidance ACK 触发旧快照重连，造成 live 空窗。查库确认两条指导均为 HELD。
- 证据：`round-02-daily-basic.mjs`、`round-02-burst-variants.mjs`。
- 2026-12-14 只测不修复现：TaskSpace 21，长任务运行中连发 3 条指导。第 1/2 条发送后分别显示 `1 条排队`、`2 条排队`，第 3 条发送后队列与 marker 同时消失；3.5 秒 live 采样和刷新后都只剩 base marker，三条指导 marker 都不可见。证据：`cute-report-only-3-20261214/02-burst-guidance.mjs`。
- 2026-12-14 十轮矩阵复现：TaskSpace 22，第 8 组运行中快速连发 3 条指导后，live 采样只剩 `TEN_BURST_...` base marker，三条指导 marker 都不可见；第 9 组停止并刷新后又显示 `3 条已暂停`，摘要包含三条指导。证据：`cute-ten-rounds-20261214/04-rounds-6-10.mjs`。
- 2026-12-14 百轮矩阵复现：TaskSpace 23，共 100 组，其中 4 组 `burst-light` 场景出现 `ISSUE-012-guide-markers-missing`（第 8、28、68、88 组）；停止刷新后又能看到两条指导处于已暂停。证据：`cute-hundred-rounds-20261214/results-*.json`。
- 2026-12-16 根因修正与复验：指导消息 ACK 后，前端原先立即删除 optimistic command；此时权威 `state.queue` 的 `updateState` 可能尚未到达，live 视图出现空窗。现在 guidance/held ACK 只收口 `pendingCommandRegistry`，保留乐观行直到权威队列项或 canonical runId/turnId 到达。后端 inject ACK 返回实际使用的 `clientMessageId`，新 turn ACK 返回命令身份或 `requestId` 兜底，使 optimistic 行与队列项能稳定对账。保护测试：`ui/src/conversation/data/optimisticCommands.test.ts`；已用真实浏览器 10/100 轮复验。
- 2026-12-16 真实浏览器复验（TaskSpace 26，100 轮）：ISSUE-012 的 4 个固定复现点（第 8/28/68/88 轮）全部通过；短提示词刷新、队列草稿恢复、旧 Agent 会话打开、Agent 树入口、会话搜索、上下文面板均通过。剩余 5 条记录中，4 条 `stopped-state-not-visible` 经库核对均为 `status=4 / error_code=USER_STOP`，服务端口令正确，属于快照采样时机；1 条 `page.fill ... element is not connected` 为脚本 DOM 重挂载竞态。证据：`docs/e2e/chatview-hundred-rounds-final-20261214.md`、`C:\Users\WWZ\ego\cute-hundred-rounds-20261214\results-final-001-100.json`。
- 2026-12-14 最终复验（TaskSpace 27，100 轮）：`results-final3-001-100.json` 显示 `anomalies=0`，11 类场景全部通过，含 5 次停止刷新。此前 5 条 `stopped-state-not-visible` 经库核对为刷新后采样过早，修正脚本为“刷新后最多等 20 秒已停止再采样”后清零。最终真实产品问题 0。证据：`results-final3-001-100.json`、`results-stop-*.json`。

### ISSUE-013 停止刚启动的 run 后残留空轨迹

- 原编号：`E2E-20261214-P2-19`
- 状态：未修复，P2；数据未丢失。
- 用户操作：新建任务 → 发长任务 → 约 1 秒后停止 → 再发后续消息。
- 现象：主区显示原 prompt + `这个会话还没有可展示的工作轨迹`；立即发的后续消息没有新终答，刷新后重新发消息能恢复。
- 影响：停止后的状态语义不清，用户会误以为会话坏了。
- 当前判断：停止后的 0-run/空轨迹状态没有稳定占位文案或恢复动作。
- 证据：`round-10-final-boundaries.mjs`、`round-11-final-state.mjs`、`round-12-stop-empty-confirm.mjs`。
- 200 组矩阵复验：26–200 批次 `stop-empty-trace` 30 次。

### ISSUE-020 侧栏搜索只搜索当前已加载分页，旧会话搜不到

- 状态：已修复；真实浏览器复验通过，P1。
- 用户操作：在侧栏搜索框输入历史会话标题关键字，例如 `121`、`验收`、`v3`、`Agent`。
- 现象：
  - 旧会话“这是 121 验收测试 v3”在侧栏搜索中显示“未找到匹配的会话”。
  - 搜索当前已加载的 `STOP_MATRIX` 会话可以成功命中。
- 影响：用户以为搜索的是全部历史会话，实际只能搜到当前已加载分页；历史会话像“消失”了一样。
- 根因：`ui/src/pages/Home/ConversationSidebar.tsx` 的 `filteredSessions` 仅对
  `recentSessions` 做本地过滤；`recentSessions` 是当前分页/当前已加载集合，不是服务端全量会话。
- 当前判断：不是后端丢会话，也不是虚拟列表只挂载可见项导致；是搜索语义和产品预期不一致。
- 修复：会话列表接口新增 `query` 参数；服务端按当前用户可见范围搜索 `title`
  和 `latest_query_text`，继续排除子会话与软删会话；前端输入防抖后请求服务端，
  清空搜索恢复原分页列表，搜索态不再触发分页滚动加载。
- 复验：Ego Lite TaskSpace 18，脚本目录 `C:\Users\WWZ\ego\cute-combo-next-20261214\`；
  修复前 `03-sidebar-search-correct.mjs` 搜索 `121` 返回 `noMatch=true`，
  修复后 `04-search-after-fix.mjs` 搜索 `121` 返回 `hasNoMatch=false`、`hasOldTitle=true`，
  清空搜索后最近列表恢复显示 `STOP_MATRIX`。
- 证据：Ego Lite TaskSpace 17，脚本目录 `C:\Users\WWZ\ego\cute-hitl-stop-tree-20261214\`；
  搜索 `121` / `验收` / `v3` / `Agent` 均未命中，搜索 `STOP_MATRIX` 命中。

## 待复验问题

### ISSUE-008 模型菜单点击不稳定

- 原编号：`E2E-20261214-P2-13`
- 状态：待复验，P2。
- 用户操作：点击底部模型按钮后选择 `gpt-6-luna`。
- 现象：脚本点击模型按钮返回成功，但菜单文本未出现 `gpt-6-luna`，切换失败，后续消息仍由 `group/hy` 执行。
- 当前判断：可能命中了错误同名按钮，也可能是菜单打开时序问题；早期组合矩阵中模型切换成功，所以暂不确认是产品 bug。
- 证据：`round-07-undo-combo.mjs`、`round-10-model-capability.mjs`；对照证据：TaskSpace 4 的 `MODEL_CHANGED_OK` 场景通过。

### ISSUE-014 文件入口误入子 Agent 装配工作台

- 原编号：`E2E-20261214-P2-16`
- 状态：待复验，P2。
- 用户操作：点击文本包含“查看当前会话的文件”的按钮。
- 现象：进入 `CUTE / 工作台 → 子 Agent 装配`，而不是会话文件区；精确 aria-label 回到首页后未复现。
- 当前判断：可能是同名按钮命中错误，也可能是工作台入口混入主页面。
- 证据：`round-05-files-context.mjs`、`round-06-back-and-exact-panels.mjs`。

### ISSUE-015 上下文总量展示口径不稳定

- 原编号：`E2E-20261214-P2-17`
- 状态：待复验，P2。
- 现象：按钮 aria-label 在不同页面状态下出现 `上下文 0，共 1000.0K` 与 `上下文 0，共 100.0K`；弹层显示总量又是 `1000.0K`，且只有“压缩 0/0”。
- 当前判断：按钮与弹层可能读取不同容量数据源。
- 证据：`round-05-files-context.mjs`、`round-06-back-and-exact-panels.mjs`。

### ISSUE-016 任务复盘列表重复且结果互相矛盾

- 原编号：`E2E-20261214-P2-18`
- 状态：待复验/产品展示问题，P2。
- 用户操作：打开 `/task-review` 并浏览列表。
- 现象：同一个 prompt 出现多条记录，状态在 `partial`、`completed` 之间反复；摘要有的说“最终回答为空”，有的说“明确未完成 10 条评论”。
- 当前判断：可能保留了多次 judge/review 记录，但前端没有按 run 或版本去重/分组，用户难以判断哪条是最终结果。
- 证据：`round-04-panel-tour-continue.mjs`。

### ISSUE-017 marker 延迟出现

- 原编号：`docs/e2e/chatview-200-case-matrix-2026-12-16.md` 中 `reload-marker-missing` / `live-marker-missing`
- 状态：待复验，P2。
- 用户操作：运行 Agent 树、HITL、长输出、文件写入类 prompt 后，立即刷新或按固定 1.5–2.2 秒窗口采样。
- 现象：部分用例在 live 或 reload 采样窗口内没有看到目标 marker；未见错误文案。
- 影响：可能是恢复/首帧变慢，也可能只是脚本等待不足；需要延长观察窗口后再判定。
- 当前判断：暂不作为数据丢失；记录为待复验问题。
- 证据：`docs/e2e/chatview-200-case-matrix-2026-12-16.md`，`results-101-125.json`、`results-126-150.json`、`results-151-175.json`。

## 观察项

### ISSUE-009 模型切换改变下一轮，但旧会话标题不变

- 原编号：`E2E-20261214-P2-06`
- 状态：观察项，低优先级。
- 用户操作：在已有会话中切换模型并发送新消息。
- 现象：新终答正常，composer 标签变成 `gpt-6-luna`，但左侧会话标题仍是上一次 prompt，没有模型标识。
- 当前判断：当前标题本来就是首条 prompt 摘要，不一定是 bug；若产品要求标题反映最新轮次模型，则需另行定义。
- 证据：TaskSpace 4 组合矩阵。

### ISSUE-021 侧栏会话标题截断后，搜索结果可见关键字与完整 marker 不一致

- 状态：观察项，P2；本轮只记录，不修复。
- 用户操作：在标签 A 发送长英文 marker `REPORT_ONLY_MULTITAB_1797236414727`，在标签 B 搜索完整 marker 或尾部数字。
- 现象：
  - 搜索确实命中了该会话，侧栏显示 `REPORT_ONLY_MULTITAB_179723641`。
  - 页面 `innerText` 不包含完整 marker，也不包含尾部 `1797236414727`；只有 DOM 里的截断文本可见。
  - 对 `REPORT_ONLY`、`MULTITAB`、`1797236414727` 等关键字，结果都指向同一个被截断标题。
- 影响：用户用完整标题或精确后缀搜索时，虽然结果正确，但视觉上无法确认是不是同一个会话；自动化断言也会因为文本截断误判。
- 当前判断：这是侧栏标题 `truncate` 展示与搜索关键字匹配之间的可见性差异，不一定是搜索失败；若产品要求“所见即所搜”，需要让搜索结果提供完整标题的 `title`/tooltip 或可复制文本。
- 证据：Ego Lite TaskSpace 19，脚本目录 `C:\Users\WWZ\ego\cute-report-only-20261214\`；
  `05-multitab-search-sync.mjs`、`06-multitab-search-confirm.mjs`、`08-search-dom-detail.mjs`。

## 已修复问题

### ISSUE-010 新建任务首条消息后刷新不恢复主区会话

- 原编号：`P0-BUG-01`
- 状态：已修复；2026-12-11/12 复验通过。
- 历史现象：新建任务 → 发首条消息 → 刷新后回欢迎页；左侧有会话标题，但主区必须手动点左侧会话才能恢复。
- 根因：后端先建 session、再建 run，中间 `session 已存在、runs 为空` 窗口被 `isHistoryDetailEmpty(detail)` 当成空会话，清掉 `cute.viewedSession.v1:*`。
- 修复：提交首条消息时立即写显式已提交会话状态；恢复只认 `detail.sessionId`；0-run 会话继续渲染 ChatView 加载态。
- 复验：`autoRestored=true`、`welcomeOnly=false`、`error=false`。
- 证据：`round-07-p0-refresh-fast.mjs`、`docs/e2e/chatview-product-matrix-2026-12-11.md`。
- 注意：极端运行中/队列/树刷新仍出现 ISSUE-001，不代表本历史修复被完全否定，而是覆盖场景不足。

### ISSUE-011 500 行会话导航轨窗口锚点错误

- 原编号：`P1-BUG-02`
- 状态：已修复；2026-12-11/12 复验通过。
- 历史现象：500 行会话滚到顶部后，导航轨只有 `0–119`，跳不到 `380–499`。
- 根因：`resolveMarkWindow` 手写 120 条窗口，窗口外刻度没有 DOM；导航轨高度也只覆盖 120 行，形成死锁。
- 修复：改为 `@tanstack/react-virtual` 全量虚拟化，真实刻度带 `data-turn-index`，`Home/End` 可跨窗口跳转。
- 复验：`spacerHeight=16032`、尾部刻度 `462–499`、第 0 轮跳第 499 轮 `activeIndex=499`。
- 证据：`round-11-load-all.mjs`、`round-13-p1-user-jump.mjs`、`docs/e2e/chatview-product-matrix-2026-12-11.md`。

### ISSUE-018 子 Agent 过程页工具组折叠态随挂载时机变化

- 原编号：`E2E-20261214-P2-08`
- 状态：已修复；2026-12-14 单测通过。
- 用户操作：子 Agent 运行中打开预览，或完成/刷新后再打开同一份过程页。
- 现象：有时能直接看到 `Write` / `Bash`，有时只看到 `执行了 2 个步骤（2 个工具）`。
- 根因：`ToolGroup` 只用组件内部 `useState(defaultOpen)`；运行中挂载会保持展开，
  完成后再挂载则默认收起。同一份数据因挂载时机不同而表现不同。
- 修复：工具组折叠态按 `tool-group:<sessionId>:<rowId>` 写入模块级持久表；
  子 Agent 详情预览默认展开已完成轮次的工具组。
- 验证：`ToolGroup.test.tsx`、`ConversationTurnView.test.tsx` 通过。

## 测试限制与脚本问题

### TL-01 不要点击隐藏的 `turn-nav-desc-*`

- 状态：测试限制，不是产品 bug。
- 现象：Ego 点击隐藏容器里的描述 span 会超时。
- 正确做法：hover 导航轨后点击真实刻度 `a[data-tick]`。
- 证据：`e2e/cases/chatview/README.md`、`docs/e2e/chatview-product-matrix-2026-12-11.md`。

### TL-02 长会话入口定位失败

- 状态：测试限制，不是产品 bug。
- 现象：续测中侧栏标题被截断/虚拟化，按文本和 aria-label 都未找到 `LONG_NAV_COMBO` 或“很长很长”入口。
- 影响：本轮未产生新的长会话导航结论；旧修复仍以 TaskSpace 26/27 证据为准。
- 证据：`round-12-long-nav-combo.mjs`、`round-13-list-titles.mjs`、`round-14-find-long-session.mjs`、`round-15-long-existing-nav.mjs`、`round-16-long-by-aria.mjs`。

### TL-03 Ego `page.fill()` 不接受 `label` 选项

- 状态：脚本问题，已修正。
- 现象：`TypeError: page.fill received unknown option: label`。
- 正确做法：`fill(selector, value)`；只有 pointer 动作支持 `label`。
- 证据：`round-03-live-combo.mjs` 初次执行失败记录。

### TL-04 复杂选择器触发 Ego 桥接错误

- 状态：脚本问题，已绕过。
- 现象：复杂 `:has-text()` 选择器在组合动作中触发 `Object reference chain is too long`。
- 正确做法：使用原生 DOM `page.evaluate()` 定位并 `button.click()`，先检查页面状态再重试。
- 证据：`round-03-live-combo.mjs`、`round-04-inspect.mjs`、`round-05-live-combo-continue.mjs`。

### TL-05 `page.bringToFront()` 不是 Ego API

- 状态：脚本问题，已绕过。
- 正确做法：Ego 不提供 `bringToFront()`；多标签验收改为读取每个页面最终状态。
- 证据：`round-10-final-boundaries.mjs`、`round-11-final-state.mjs`。

### TL-06 HITL 选项按钮不是精确文本“继续”

- 状态：脚本问题，已修正。
- 正确做法：选项按钮实际文本包含序号与说明，用归一化文本 `继续确认继续执行` 定位，再点击“提交”。
- 证据：`round-08-hitl-submit.mjs`、`round-09-hitl-select-submit.mjs`。

### TL-07 队列“编辑”与会话“撤销并编辑”同名

- 状态：脚本定位问题；产品侧建议补 aria-label 或 data-testid。
- 正确做法：先在“待处理消息/已暂停”容器内定位按钮，再点击“编辑/继续/取消”。
- 证据：`round-05-queue-actions.mjs`、`round-06-queue-actions-precise.mjs`、`round-08-queue-actions-clean.mjs`。

### TL-11 运行中停止按钮文本可能不是“停止”

- 状态：脚本定位问题，不是产品故障。
- 现象：在刚提交长任务的 900ms 窗口内，用 `button.textContent.trim() === "停止"` 找不到按钮；脚本因此没有真正停止。页面随后正常完成，后续 marker 只作为指导线索进入思考，未形成独立下一轮。
- 正确做法：用 `css:button[aria-label='停止']` 或快照里的真实按钮名定位，并在点击后断言“已停止”。
- 证据：`06-stop-immediate-resend.mjs`；本轮未有效覆盖“停止后立即重发”，不能作为 ISSUE-013 新证据。

### TL-12 百轮脚本中的短 prompt 命中“工作中”后刷新过早

- 状态：脚本时序问题，不作为产品 bug。
- 现象：第 5/15/25/55/75/85 组在 marker 刚进入“工作中”后就刷新，刷新后精确 marker 或 `HUNDRED_Rxx_` 前缀已经从可见文本消失；这些轮次没有等待终答真正收口。
- 正确做法：短 prompt 场景必须等待终答复制/复盘区域出现，或至少等待“工作中/正在推进任务”消失后再刷新。
- 证据：`cute-hundred-rounds-20261214/results-*.json`，`short-prompt-marker-missing-after-refresh` 共 6 次。

### TL-13 百轮 stop-refresh 场景没有队列时应检查“已停止”文案

- 状态：脚本断言问题，不作为产品 bug。
- 现象：第 20/40/60/80 组把“没有队列”判成异常；实际场景只是单条短任务停止后刷新，没有队列消息，预期应检查“已停止”或任务终态。
- 证据：`cute-hundred-rounds-20261214/results-*.json`，`stopped-queue-not-visible` 1 次、`stopped-state-not-visible` 3 次。

### TL-08 HITL 选项“点击蓝色”不是“提交答案”

- 状态：脚本认知问题，已确认现有产品行为。
- 现象：点击 `2 蓝色 选择蓝色` 只选中选项，页面仍显示“需要你的帮助”；必须再点击底部“提交”才会继续 run。
- 正确做法：先选中选项，再点击 `loc=role:button[name='提交']`，最后等待 marker/终答出现。
- 证据：`10-hitl-refresh-answer.mjs`、`11-hitl-select-submit.mjs`；提交后终答为“你选择了蓝色。”并包含目标 marker。

### TL-09 文件预览用例必须先切回含文件卡的会话

- 状态：脚本定位问题，不是产品故障。
- 现象：当前 p1 已切换到新 HITL 会话，页面没有 `121-v3-a.txt` 打开按钮；脚本点击失败后继续采样，自然看不到预览与 `hello-a`。
- 正确做法：先用搜索 `121`，等待侧栏出现“这是 121 验收测试 v3”，用 `text=` 点击可见会话文本；点击后用 `waitForSelector` 等右侧工作区出现文件卡，再执行刷新/预览刷新。
- 证据：`12-file-preview-cache.mjs`、`13-file-preview-correct.mjs`、`14-file-preview-final.mjs`；`13` 用按钮名定位该会话失败，`14` 搜索“验收测试 v3”后 `text=这是 121 验收测试 v3` 超时，仍未覆盖文件缓存场景，后续需改成从 DOM 中取真实可见会话节点。
- 2026-12-14 第二轮补测：TaskSpace 20 已通过 DOM 点击搜索结果中的“这是 121 验收测试。”会话打开 `121-a.txt / 121-b.txt`，并完成打开、页面刷新、预览刷新流程。证据：`cute-report-only-2-20261214/02~08`。该轮发现用 `body.innerText` 判断预览内容会被终答表格里的 `hello-a/hello-b` 干扰，需读右侧预览区的精确文本节点。

### TL-10 正文文件链接打开原始内容新标签，不是右侧预览

- 状态：产品边界/脚本认知，已记录。
- 现象：点击终答表格中的 `121-a.txt` 链接，Ego 报告新开页面 `p2`，URL 是 `/api/agent/workspace/.../content?path=121-a.txt...`；右侧工作区活动标签仍是 `121-b.txt`。
- 正确做法：要测右侧预览，用文件卡的“打开”按钮；正文链接按普通下载/原始内容链接处理。
- 证据：`09-preview-by-link.mjs`。

## 非缺陷 / 产品边界

- 多标签页同一会话视口不同步是历史设计：A 停在 500 行顶部、B 打开尾部，数据一致即可，不要求滚动位置同步。
- 新开标签页按冷启动设计进入欢迎页；旧标签页保留当前树会话。续测 ISSUE-004 关注的是 A 页新建会话后 B 页不即时跟随，不是这个冷启动边界。
- 三层 Agent 树历史验收中，左侧会话列表只展示根和两个二层节点；第三个孙层通过顶部/会话树面板和右侧下钻查看，旧报告没有记为 FAIL。续测 ISSUE-007 关注的是刷新后该入口不稳定。

## 建议处理顺序

1. ISSUE-001、ISSUE-002、ISSUE-012 已修复并完成复验，不再排入待修列表。
2. 再修 ISSUE-005：撤销重发导致结果丢失，是数据可见性问题。
3. 继续复验 ISSUE-003，确认运行中发送、停止后 HELD choice、显式继续三条路径一致。
4. 处理 ISSUE-004：定义多标签页的新会话与当前会话广播规则。
5. 产品确认 ISSUE-006 的计数口径；复验 ISSUE-007、ISSUE-008。
6. ISSUE-009 暂不修复，除非产品要求标题跟随最新轮次模型。
7. ISSUE-013（停止后空轨迹）与刷新恢复状态展示相邻，可优先处理；ISSUE-016 需要确认复盘列表的“最终结果”语义。
8. ISSUE-004 与 ISSUE-007 仍需继续复验；ISSUE-012 已从 4/100 复现降为 0/100。
9. 200 组矩阵结论：ISSUE-001 与 ISSUE-013 为高频稳定问题；`reload-marker-missing` 与 `live-marker-missing` 暂列疑似等待不足，需单独延长观察窗口复验，不直接判数据丢失。
