# 033：移除工作区「动态」伪模式 — 实施交接书

> 交接对象：接手实现的 Agent  
> 项目：`D:\Java Code\ai-agent\Reactor-agent`  
> 参照：`D:\zcode\zcode\ZCode-main` 的工作区 side-pane tabs 设计  
> 当前分支：`master`（工作区有未提交修改；不要重置/覆盖）  
> 本文档创建于 2026-10-16。`plans/` 被 `.gitignore` 忽略，是本地交接文件。

---

## 1. 用户目标与验收口径

用户看到右侧工作区在没有真实预览内容时仍显示一个「动态」tab；选中它会展示一张空状态卡，文案为「动态 / 任务执行过程将在这里实时展示」。用户明确认为它没用，要求：

1. 删除 tab 条中的「动态」入口。
2. 删除这张空状态卡以及空的动态页面。
3. 当本来要进入「动态」空页面时，不要再打开/保留右侧工作区；没有任何真实 tab 时应直接收起右侧工作区。
4. 不要因此丢失用户点击工具卡后查看工具执行内容的能力。用户已在澄清问题中选择：**将原动态跟随改成一个真实的「任务预览 tab」**；和文件、source、子智能体 tab 使用同一套 tab 挂载机制。
5. 首先保证文件预览、工具 source/diff、子智能体详情、子智能体目录的现有功能不回归。

验收标准：
- 新会话初始右侧工作区关闭，不出现「动态」tab 或动态空态。
- 点击普通工具卡的工作区入口后打开 `任务` tab；任务详情/产物跟随数据变化，重复点同一任务只激活原 tab。
- 关闭最后一个真实 tab 后，右侧工作区自动收起；不能留下空白占位面板。
- 点击文件、工具卡文件 chip、子智能体条目/目录仍能打开对应 tab；同类 tab 幂等行为不变。
- 无活动 tab 时，「标签页列表」和批量关闭 UI 不应形成空工作区；再次通过有效入口打开 tab 时工作区应正常显示。

## 2. 已确认的产品决策（不可擅自改向）

- 采用**真实任务预览 tab**，不是只删按钮留一个隐藏 follow mode，也不是彻底禁止从工具卡打开预览。
- 「动态」空态不再出现；无 tab → 收起工作区。
- 不做拖拽排序、不做 Ctrl/Cmd+W、不做最近关闭、不做跨刷新恢复。
- `…` 批量菜单保留「关闭其他标签」「关闭所有标签」；关闭其他后保留并激活当前 tab。
- tab 宽度继续保留 Reactor 当前最小 `110px`，不强行降到 ZCode 的 60px。
- 不加新依赖。

## 3. 当前实现基线（先读，再改）

### 3.1 已经存在且应保留

上一轮子智能体 UI 工作已在工作树中，包含：

- `ui/src/components/ActionView/workspaceFiles.ts`：`WorkspaceTab` 当前已有 `file` / `source` / `agent` / `agent-directory`，`workspaceTabKey()`、幂等键、`openedAt`。
- `ui/src/components/ActionView/ActionView.tsx`：tab 容器、文件/source/agent/目录渲染；最左「标签页列表」浮层；tab 条最右 `…` 菜单；中键关闭、焦点策略、标题 tooltip、patch diff 徽章。
- `ui/src/components/ActionView/WorkspaceTabOverview.tsx`：搜索列表浮层。
- `ui/src/components/ActionView/workspaceTabsModel.ts`、`workspaceTabDisplay.ts`、`WorkspaceTabIcon.tsx`、`TabTitleTooltip.tsx`。
- 子智能体 UI：`ChatView/SubAgentsPanel.tsx`、`Dialogue/SubAgentDirectoryPanel.tsx`、`utils/chat/subAgentRoster.ts` 等。
- `docs/zcode-tool-ui/README.md` §10-11 有上一轮 UI 决策；应补充本次「动态 → 任务 tab」并更新过时描述。

### 3.2 当前未完成 WIP（已有代码，但未闭环）

接手时 `ActionView/workspaceFiles.ts` 已新增：

- `WorkspaceTaskTab`：`kind: "task"`，字段 `key/taskKey/title/fallbackTask/openedAt`。
- `taskTabKey(taskKey)`、`isTaskTab()`。
- `resolveWorkspacePaneMode(tab?)` 已改为只看选中 tab，空值返回 `"empty"`。

`ActionView/ActionView.tsx` 已部分改动：

- 去掉了 `panelMode` state 和 `FilePreview` import。
- 去掉了 tab 条里的「动态」按钮和最底部的 FilePreview fallback（现尾部应只渲染 `paneMode` 命中的真实内容）。
- 已有 `OpenTaskTabPayload`、`pendingTaskTab` / `renderTaskTab` / `onTabsChange` props 的定义或半成品，以及 `openTaskInTab()`。
- 当前 `ActionView` 仍需检查 imports、`useImperativeHandle`、所有分支与 props 是否一致。`changeActionView` 目前是无操作 stub，应决定删 API 还是为剩余调用提供安全兼容。

`ChatView/index.tsx` 已部分改动：

- `changeTask()` 已开始构造 `{taskKey, title, task}` 写入 `pendingTaskTab` 并打开右侧。
- 已添加 `pendingTaskTab` / `workspaceTabCount` state 的半成品。
- 仍未完成：ActionView ref 类型导出、`renderTaskTab`、消费 pending tab、tab count 上报和最后一个 tab 关闭时收起右侧、完整去除旧 activeTask/follow 引用。

### 3.3 当前编译状态（重要）

最近一次 `npx tsc -b` 当前有以下错误（接手后先重新跑，行号可能变化）：

1. `ChatView/index.tsx` 从 `@/components/ActionView` 导入 `OpenTaskTabPayload`，但 `ActionView/index.tsx` 尚未导出它。
2. `pendingTaskTab`、`workspaceTabCount` 声明后没有完成消费/读取。
3. `refreshTask` 局部函数不再使用（Follow 移除后残留）。
4. `resolvePreviewTitle` 在 `ChatView/index.tsx` 未导入。
5. `<ActionView>` 仍传 `activeTask`、`streamTask`，但 props 已移除；且 `activeTask` 变量已删除导致 TS 错误。
6. `workspaceFiles.test.ts` 曾部分更新 pane-mode 测试，须重跑确认已修好。当前结果是后续重写了一半，需检查是否还有未声明 helper/import。

**不要宣称此 WIP 已完成。当前分支因上述错误不能通过 typecheck。**

## 4. 必须实现的端到端流程

### 4.1 点击工具卡 → 创建/激活任务预览 tab

1. 工具卡点击回调仍通过 `Dialogue` / `AgentStepTimeline` 传到 `ChatView.changeTask(task, chat)`；不要另造第二条点击链。
2. `changeTask`：先运行 `canOpenTaskWorkspacePanel(task)`，Structured Data-only / 不可预览任务仍早退；用 `getTaskStableKey(task)` 得到稳定非空 `taskKey`；调用 `openRightWorkspace()`；写 `pendingTaskTab`，并记录任务标题与 fallbackTask；更新 active run state。
3. `ActionView` 挂载后消费 pending（与 `pendingAgentTab` 同样的一次性通道）：`openTaskInTab(payload)`，调用 `taskTabKey(taskKey)` 幂等创建/替换；同 key 复用原 tab 的 `openedAt`；激活该 tab；通知父组件 pending 已消费。
4. `ActionView` 的 selected tab 命中 `kind:"task"` 时调用 `renderTaskTab(tab)`。
5. `ChatView.renderTaskTab` 必须按 taskKey 从最新的数据中回找任务，优先级建议：
   - 当前合并/渲染后的 `conversation.chatList`（按 `getTaskStableKey()` 比较）；
   - 当前 `taskList` / `workspaceStreamTask`；
   - `tab.fallbackTask`。
   对多轮同 key 的冲突，优先当前/最新任务；不要仅使用打开瞬间的闭包快照。
6. 用已有 `FilePreview` 做真实内容渲染（推荐 ChatView render prop 返回 `<FilePreview taskItem={liveTask} taskList={sessionFileTasks} className="h-full" />`）。`FilePreview` 内部保留 carousel 和 ActionPanel 路由；不要复制一套工具预览逻辑。
7. `FilePreview` 的空任务分支必须不再显示「动态」空卡。可删 `EmptyState` 并 `return null`，或其他不显示占位的空策略；关键是任何正常情况下都不出现截图里的卡。

### 4.2 删除真正的 follow mode / 所有旧引用

全仓搜索并收敛：

- `ActionViewItemEnum.follow`、`actionViewOptions` 中的「动态」、`defaultActiveActionView`（先确认其它消费点）。
- `ActionView` 的 `panelMode` / `setPanelMode`、动态按钮、`FilePreview` fallback。
- `ChatView.onPrepareStreamingWorkspace`、`changeTask` 中 `changeActionView(follow)` / “自动跟随”描述。
- `activeTask` state、refreshTask 的任务刷新逻辑、`activeTask/streamTask` props —— 只有当它们不再被别的代码使用时删除。
- `ActionViewRef.changeActionView()` 无操作 stub。若 `layout.test.tsx` mock 还需要此方法，更新 mock；不要保留一个永久 no-op API 除非有真实外部调用需要短期兼容。
- `FilePreview.EmptyState` 内的「动态 / 任务执行过程将在这里实时展示」。
- 工具注释、README §10/§11 中“动态按钮/跟随模式”旧叙述。

搜索时注意：`ActionViewItemEnum.file/browser` 或 `actionViewOptions` 可能是其它遗留 API；只有确认无消费者再删除整个 enum/导出，不要为这次 UI 改动顺便破坏外部引用。

### 4.3 无 tab 时收起右侧工作区

- `ActionView` 的 `onTabsChange(count)` 已有半成品。完成后每次 tab 数变化（包括首次挂载）上报。
- ChatView 侧**不要在初始 `count===0` 时马上关闭**：首次打开工作区时 pendingTaskTab/pendingAgentTab 可能在同一挂载周期稍后 effect 才创建 tab。用 `hadWorkspaceTabsRef` 或 `previousCount` 只识别 **`>0 → 0`** 的转变，初始 0 忽略；处理 0 时调用现有 `closeActionView()`（或等价行为：`setWorkspaceOpenRequested(false)`、`changeActionStatus(false)`、`setIsRightCollapsed(true)`）。
- 如果 `closeAllTabs()` 一次删到 0，也应自动收起。
- 如果打开一个 pending tab 与「最后一个 tab 正关闭」并发，检查 pending intent，不能收起新 tab。
- `hasWorkspaceContent`/`hasWorkspaceLayout`：加入 `pendingTaskTab`，移除纯 follow/activeTask 造成的空工作区入口；保留 `showAction`、文件预览、agent/目录、thinking、desktop 等真实工作区内容。
- `closeActionView`/`closeMobileWorkspace` 必须清理 pendingTaskTab，防止用户手动关闭后旧 pending 被下一次 ActionView mount 意外消费。

### 4.4 首次打开、切会话与重复 tab 的生命周期

- `conversation.id` 变化 effect：清 `pendingTaskTab`、reset tab count sentinel。ActionView 的 key 仍按 conversation.id，所以 tab state 不跨会话。
- `onPrepareStreamingWorkspace`：删 follow reset；新一轮开始时**不要**自动打开空任务 tab。仅用户点击某个工具卡才显式创建 task tab（除非代码已经有明确产品行为需要自动展示真实 preview task，先核对再决定）。
- 当前已存在的文件/agent/目录 tab 不要因为新一轮或 session artifact 列表暂时为空而误删；按旧文件 tab 清理规则审查 effect。task tab 的关闭应走同一个 `closeTab(key)`，激活关闭后优先右邻、末位回左邻。

## 5. 任务 tab 展示与搜索补齐（本次 WIP 容易漏的点）

新增 task tab 后所有 tab UI 都要识别它：

- `workspaceTabDisplay.ts::resolveWorkspaceTabDisplay()`：`kind:"task"` 当前没有显式分支，会被误 cast 成文件；加 task 展示名（payload.title）、task 类型词（如「任务预览」/ tool name）、hint（可选的工具名/时间）和图标 spec。不要把任务 preview 强行显示成文件扩展名角标。
- `WorkspaceTabOverview` 搜索应可搜任务标题、工具名/类型词。
- 活跃任务 tab 的图标 / title tooltip / 搜索浮层与 tab 条共用 display resolver；不另写一份 task 判定。
- 空 tabs 状态：`ActionView` 不要渲染动态文本，也不要留下“动态”占位；父级负责隐藏 panel。

## 6. 文件清单与改动边界

### 必改

- `ui/src/components/ActionView/ActionView.tsx` — 新 task tab 分支、删除 follow tab/mode/fallback、pending consumption、empty pane。
- `ui/src/components/ActionView/workspaceFiles.ts` — `WorkspaceTaskTab` 类型与 key 已有 WIP；核对 TS 类型、`WorkspaceTab` union / `workspaceTabKey` / `resolveWorkspacePaneMode` 完整性。
- `ui/src/components/ActionView/index.tsx` — 导出 `ActionViewRef` / `OpenTaskTabPayload`（当前 OpenTask 未导出）。
- `ui/src/components/ActionView/FilePreview.tsx` — 删除旧动态 EmptyState 文案/空卡。
- `ui/src/components/ActionView/workspaceTabDisplay.ts` — task tab 展示分支。
- `ui/src/components/ActionView/WorkspaceTabOverview.tsx` — 确认 task row/search/display 正常。
- `ui/src/components/ChatView/index.tsx` — `changeTask` pending tab、live task render prop、tab count→close、清 pending，删除 activeTask/follow 逻辑和错误 props。
- `ui/src/utils/constants.ts` / `ui/src/utils/enums.ts` — 移除「动态」选项/枚举的前提是全仓搜索确认无其它使用。
- `ui/src/components/ChatView/layout.test.tsx` 与 `ui/src/components/ActionView/workspaceFiles.test.ts` — 更新接口 mock、pane mode/empty 的语义测试。
- `docs/zcode-tool-ui/README.md` — 更新 §10-11 的动态/follow 叙述，追加本次决策和限制。

### 避免越界

当前工作树还有同日较早的独立改动：后端 `032` ledger 修复（3 个 Java 文件 + domain test + migration）、同步/后台子智能体卡 UI（ChatView/SubAgentsPanel 等）。**不要回滚、重写或混入本任务交接范围**。本次只接着完成工作区「动态 → 真实 task tab」改造。

## 7. 定向测试与验证顺序

1. 先 `cd "D:/Java Code/ai-agent/Reactor-agent/ui" && npx tsc -b`，清完目前提到的所有类型错误。
2. 定向 vitest（一次跑相关 suite）：
   - `src/components/ActionView/workspaceFiles.test.ts`
   - `src/components/ActionView/workspaceTabsModel.test.ts`
   - `src/components/ActionView/workspaceTabDisplay.test.ts`
   - `src/components/ActionView/WorkspaceTabOverview.test.tsx`
   - `src/components/Dialogue/AgentDetailPanel.test.tsx`
   - `src/components/ChatView/layout.test.tsx`
   - 新增 task tab handler / model 测试（至少覆盖同 task 幂等、不同 task 不同 key、类型分派、空态、最后 tab 收起 sentinel 初始 0 不触发）。
3. `npx eslint` **只对这次改动文件**运行。禁止 `eslint --fix src/components/ActionView/` 全目录：此前误改过 BrowserList/FileList/filePreviewModel.test.ts（已回滚）。
4. 全量 `npx vitest run`：上次完成前基线是 **907 passed / 2 failed**（`GeneralInput/index.test.tsx` 断言「深度思考」、`WorkspaceMRag/utils.test.ts` toolBaseUrl）；这是背景基线，不得把它们归因本任务。
5. 生产 build 用非仓库 dist，例如 `npx vite build --mode production --outDir "D:/tmp/reactor-ui-handover-verify" --emptyOutDir`。项目当前 `dist` 有大量文件，直接清空默认输出路径会被 SAFE_DELETE_BULK_CONFIRM_REQUIRED 守卫挡住。
6. 启动 Web 手工验收：无 tab 时右侧收起；点普通工具卡开 task tab；点击动态卡/agent/file 打开各自 tab；点 X 关到最后一个时右侧收起；目录/子 agent/工具 diff 仍能打开、切换、关闭；开着 overview 时行内关闭只关 tab、不关浮层；无「动态」按钮和空卡。

## 8. 重要故障/实现注意点

- `ChatView/index.tsx` 当前 `resolvePreviewTitle(task)` 未导入（可从 `ActionView/filePreviewModel.ts` 导入，但确认函数参数类型支持 `CHAT.Task`；必要时基于 `getTaskFiles(task)` 获取 primary file）。
- `onTabsChange` initial 0 的 race：ActionView 挂载时 pending tab 消费 effect 可能晚于上报 0。父级必须用 `hadTabs`/previousCount 只在确实经历过 `>0` 后 `>0→0` 才收起。不要把“首次挂载 count=0”当作关闭命令。
- 同一 `useEffect` 管理 pending 消费与 tab count 时注意 effect 顺序和状态 batching；不能出现 pendingTaskTab 已设、工作区刚打开却因 count 初始 0 被收起。
- `workspaceTabKey()` 当前通过 `(tab as {kind?:string}).kind` 分辨带 kind 的 tab；task union 加入后要确保有 `kind:"task"` 分支，file tab 仍走 `workspaceFileKey()`。
- `ActionView` 的 `selectedTab` 在 openTabs 空但 selectedKey stale 时目前回退逻辑会访问末项；为 `paneMode="empty"` 补好安全分支，tab strip、overview、菜单等只在有 tab 时渲染。
- 目前 `changeActionView` 是 no-op stub；全仓只见 ActionView 和 `layout.test.tsx` mock 等引用。核查后优先删掉接口、enum follow 与死配置；如果保留，注释要说明为何，不能让新代码继续依赖伪模式。

## 9. 当前验证快照

- 在本次 follow→task 部分 WIP **之前**：`tsc -b` 通过；ActionView 定向 41/41 通过；全量 UI 907 pass / 2 个既有基线失败；生产 Vite build 通过（1m39s，存在既有 chunk >500KB warning）。
- 本次部分 WIP 后：`tsc -b` **失败**，错误至少包含 OpenTaskTabPayload 未导出、pendingTaskTab/workspaceTabCount 未消费、refreshTask 未使用、resolvePreviewTitle 未导入、ChatView 仍传已从 ActionViewProps 删除的 activeTask/streamTask。必须先完成实现修复后再报告完成。
- `plans/` 被 `.gitignore` 忽略。本交接书位于 `plans/033-remove-dynamic-workspace-handover.md`，不属于代码修改；当前无需其他 Agent 承担后端 ledger 修复。

## 10. 建议给接手 Agent 的执行指令

> 先读完整交接书和指定文件，优先修复当前 TS 失败，再按 §4 实现任务预览 tab、按 §4.3 收起空工作区；不要重做 §3.1 已完成 UI tab 浮层/搜索/子智能体移植。每个阶段跑 tsc 与定向 vitest；全部通过后更新 README §10-11，检查 `git diff` 确保没有碰后端 ledger 或其它无关基线文件，最后汇报真实验证结果与未完成项。
