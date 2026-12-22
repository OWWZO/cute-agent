# 子智能体目录历史完整性与树配额修复计划

> 2026-12-22 核查确认已实现/已被后续重构覆盖（文档状态未回填），归档。

Status: proposed
Date: 2026-11-21
Scope: 多轮会话中“子智能体目录只显示最新一轮”、直接子节点配额错误阻塞后续派发，以及失败子 Agent 被显示为“已完成”的状态投影问题。

## 1. 目标

1. 同一个会话第一轮派发的子 Agent，在第二轮、刷新页面、切换会话后仍能从“子智能体目录”看到。
2. 子智能体目录展示当前会话树中的全部后代，不只依赖当前内存中的 `chatList`。
3. 直接子节点限制只统计当前仍存活的直接子节点，不把历史已完成节点永久计入。
4. 保留单树安全上限，允许长会话跨多轮继续派发：
   - `MAX_DIRECT_CHILDREN = 100`
   - `MAX_ALIVE_AGENTS_PER_TREE = 40`
   - `MAX_AGENTS_PER_TREE = 200`
5. 失败或取消的子 Agent 不再显示为“已完成”。
6. 保持现有按轮懒加载 replay 的策略，不为目录一次性加载全部历史 run 的大 replay。

## 2. 已确认事实

### 2.1 数据库没有丢历史子 Agent

以 `session-1795251301759-3452` 为例，账本中存在 5 个不同的子会话：

- `sub_d99f5fd13d024ba0`
- `sub_d995518192da4709`
- `sub_27a71ecd0d9a4242`
- `sub_f6599e82a24c4c69`
- `sub_99d6a50ff60343e2`

最新一轮派发失败的实际返回是：

```text
Agent 执行失败：单个 Agent 的直接子节点已达上限 5
```

这说明历史子会话仍在数据库里，问题是目录读取口径和配额统计口径。

### 2.2 目录只依赖前端 chatList

“子智能体目录”和右上角“智能体”面板共用 `collectSubAgentRoster`，数据来源是：

```text
conversation.chatList
```

相关位置：

- `ui/src/components/ChatView/index.tsx:1503`
- `ui/src/utils/chat/subAgentRoster.ts:31`
- `ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx:102`

### 2.3 历史首屏只详细回放最后一个 turn

当前历史恢复只对最后一个 turn 补齐 replay，其它旧轮次保留轻量摘要壳：

- `ui/src/pages/Home/sessionBootstrap.ts:121`
- `ui/src/pages/Home/index.tsx:814`

摘要壳没有完整的 Agent 工具卡，因此 `collectSubAgentRoster` 只能看到最新一轮。目录表现成“新一轮覆盖旧一轮”，实际是旧轮次没有进入当前前端名册数据源。

### 2.4 直接子节点配额按累计值计算

`RuntimeBackgroundTaskRegistry` 当前使用 `directChildren` 保存历史直接子节点集合：

- `Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java:153`

终态释放只从 `aliveTreeAgents` 移除，不从直接子节点集合移除：

- `RuntimeBackgroundTaskRegistry.java:185`

因此第一批 5 个 Agent 完成后，仍然长期占满 `MAX_DIRECT_CHILDREN`。

### 2.5 工具调用 ID 不是覆盖原因

账本中不同轮次的 Agent `toolCallId` 均唯一，例如：

```text
chatcmpl-tool-b02d077e5232645a
chatcmpl-tool-b54d121ba7584dba
chatcmpl-tool-9c74c048f62412b9
chatcmpl-tool-97... 
```

因此不是前端按 `toolCallId` 去重把旧轮次合并掉。

## 3. 方案概览

### 3.1 配额语义

| 限制 | 新值 | 语义 |
|---|---:|---|
| `MAX_DIRECT_CHILDREN` | `100` | 同一个父 Agent 当前存活的直接子节点上限 |
| `MAX_ALIVE_AGENTS_PER_TREE` | `40` | 单棵会话树当前同时存活的 Agent 上限 |
| `MAX_AGENTS_PER_TREE` | `200` | 单棵会话树累计创建过的唯一 Agent 上限 |
| `MAX_DELEGATION_DEPTH` | `3` | 保持不变 |
| `MAX_CLOSING_TURNS` | `5` | 保持不变 |

`MAX_AGENTS_PER_TREE` 仍为累计限制，用于防止无限扩张；`MAX_DIRECT_CHILDREN` 和 `MAX_ALIVE_AGENTS_PER_TREE` 必须可随终态释放。

### 3.2 目录数据源

目录采用“双源合并”：

```text
会话树接口 getSessionTree()
        +
当前实时子 Agent 名册 collectSubAgentRoster()
        ↓
统一的子智能体目录条目
```

会话树负责历史完整性；实时名册负责运行状态、进度和最新摘要。

### 3.3 状态事实来源

状态按以下优先级判断：

1. 显式 `failed / errorMsg / ok=false / CANCELLED`
2. 会话树或 run 仍为 `RUNNING`
3. 只有明确的 `SUCCESS / COMPLETED`

父 Agent 工具调用已经结束，不等于子 Agent 成功完成。

## 4. 实施步骤

### Step 1：更新树限制常量

验证目标：配置值与产品确认一致。

修改：

`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentTreeLimits.java`

目标值：

```java
public static final int MAX_DELEGATION_DEPTH = 3;
public static final int MAX_AGENTS_PER_TREE = 200;
public static final int MAX_ALIVE_AGENTS_PER_TREE = 40;
public static final int MAX_DIRECT_CHILDREN = 100;
public static final int MAX_CLOSING_TURNS = 5;
```

增加常量守卫测试，避免后续无意修改产品确认值。

### Step 2：修正直接子节点配额语义

验证目标：历史已完成子节点不再占用直接子节点名额。

建议在 `RuntimeBackgroundTaskRegistry` 中增加：

```java
private final Map<String, Set<String>> aliveDirectChildren = new HashMap<>();
private final Map<String, String> parentByAgent = new HashMap<>();
```

`reserveTreeAgent` 的行为调整为：

1. 使用 `knownTreeAgents` 统计累计唯一 Agent，上限 200。
2. 使用 `aliveTreeAgents` 统计整树存活 Agent，上限 40。
3. 使用 `aliveDirectChildren` 统计父 Agent 的存活直接子节点，上限 100。
4. 只有三个限制都通过时才保留预占。
5. 任意一步失败时回滚本次新增的累计、存活和父子映射。

`releaseTreeAgent` 的行为调整为：

1. 从 `aliveTreeAgents` 移除当前 Agent。
2. 根据 `parentByAgent` 找到父 Agent。
3. 从 `aliveDirectChildren[parent]` 移除当前 Agent。
4. 不从 `knownTreeAgents` 移除，累计上限继续有效。

`recordHydratedTreeIdentity` 的行为调整为：

1. 所有历史任务都进入 `knownTreeAgents`。
2. 只有 `status=running` 的任务进入 `aliveTreeAgents`。
3. 只有 `status=running` 且存在 `parentAgentId` 的任务进入 `aliveDirectChildren`。
4. 终态历史任务不能占用直接子节点存活名额。

必须覆盖并发和重复唤醒：

1. 两次并发的 `reserveTreeAgent` 不能同时超额成功。
2. 同一个 `agentId` 的 resume 不重复消耗累计名额。
3. resume 后重新占用一个存活直接子节点名额。
4. 完成、失败、停止、丢失四条终态路径都必须释放直接子节点名额。

### Step 3：确认树字段已经落库

验证目标：持久化层可以恢复父子关系，不只依赖进程内 map。

现有迁移：

`db/migrations/20261120_multi_level_subagent_tree.sql`

包含：

- `parent_agent_id`
- `owner_agent_id`
- `root_session_id`
- `delegation_depth`
- `phase`
- `execution_mode`
- `closing_turn_count`

实施前必须先检查目标数据库是否已经执行该迁移。

2026-11-21 当前本地库的 `ai_agent_background_task` 尚未包含这些列，直接启动新代码会导致树身份无法完整持久化。计划中应把“确认或执行已有迁移”作为验收前置条件，不新增重复列的第二份迁移。

### Step 4：新增目录历史索引 Hook

验证目标：目录不再依赖“历史轮次是否已经懒加载 replay”。

建议新增：

```text
ui/src/pages/Home/useSubAgentDirectory.ts
```

职责：

1. 以当前 `conversation.sessionId` 调用 `conversationHistoryApi.getSessionTree()`。
2. 使用 `buildSessionTree` 找到当前会话自己的子树。
3. 把 `ConversationSessionItem` 映射成目录条目。
4. 在 `sessionTreeRevision` 变化时重新拉取。
5. 请求失败时保留实时名册，不阻塞目录。

映射字段：

| 目录字段 | 会话树来源 |
|---|---|
| `id` | `sessionId` 或可用的 `latestRequestId` |
| `name` | `title` |
| `meta` | `subAgentType` |
| `childSessionId` | `sessionId` |
| `childRequestId` | `latestRequestId` |
| `startedAtMs` | `startedAt` |
| `endedAtMs` | `lastActiveAt` |
| `summary` | `latestSummaryText` |
| `state` | `status` 与失败计数归一化 |

当用户从系统侧栏重命名子会话时，`title` 应作为目录名称的首选。

### Step 5：合并会话树与实时名册

验证目标：一轮 5 个、二轮 4 个时目录显示 9 个，且同一个子 Agent 不重复。

建议新增纯函数：

```text
ui/src/utils/chat/subAgentDirectory.ts
```

输入：

```ts
buildSubAgentDirectory({
  treeItems,
  liveRoster,
  currentSessionId,
})
```

合并规则：

1. 以 `childSessionId` 作为主要去重键。
2. 没有 `childSessionId` 时回退到 `toolCallId` 或 `agentId`。
3. 实时名册中的条目优先覆盖树条目的状态、摘要和运行信息。
4. 树中历史条目只补缺失项，不覆盖实时状态。
5. 只展示当前会话的子树；从子会话进入时，不展示兄弟节点。
6. 运行中优先，已结束按结束时间倒序，与当前目录一致。
7. 目录条目必须保留 `childSessionId`，保证点击可以打开历史子会话。

### Step 6：接入 ChatView 与目录面板

验证目标：页面刷新、切换会话、进入第二轮后目录仍显示全部历史 Agent。

修改点：

- `ui/src/components/ChatView/index.tsx`
- `ui/src/components/Dialogue/SubAgentDirectoryPanel.tsx`
- 必要时给 ChatView 增加 `sessionTreeRevision` 入参

接入方式：

1. `Home` 继续维护现有 `sessionTreeRevision`。
2. 每轮结束、子会话新增、`SendMessage` 唤醒后递增 revision。
3. ChatView 使用该 revision 刷新目录树。
4. 将合并后的 `directoryItems` 传给 `SubAgentDirectoryPanel`。
5. 右上角“智能体”面板可继续使用实时名册；右侧“子智能体目录”使用完整历史目录。

如果要求右上角面板也显示历史总数，可复用同一份合并结果，但运行中列表仍只展示运行中条目。

### Step 7：修正失败状态投影

验证目标：失败或取消的 Agent 不再显示“已完成”。

调整 `projectSubAgentItems` 和目录树的统一状态映射：

```text
errorMsg 非空                 -> fail
ok === false                  -> fail
status 为 FAILED/CANCELLED    -> fail
status 为 RUNNING             -> run
status 为 SUCCESS/COMPLETED   -> done
未知或缺少状态                 -> 按会话最近状态判定
```

需要覆盖：

- 后台 Agent ACK 先返回 `running`，随后父账本结算为 `failed`。
- 同步 Agent 工具调用结束但结果为失败。
- 用户停止后状态为 `CANCELLED`。
- 会话树中 `failedRunCount > 0` 且最近 run 失败。

## 5. 测试计划

### 5.1 后端配额测试

文件：

`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java`

新增：

1. `completedDirectChildrenDoNotBlockNextTurn`
   - 创建 5 个直接子 Agent。
   - 全部完成。
   - 再创建 4 个直接子 Agent。
   - 全部成功。

2. `directChildLimitCountsAliveOnly`
   - 到达 `MAX_DIRECT_CHILDREN`。
   - 完成一个。
   - 新子 Agent 立即可创建。

3. `aliveTreeLimitUsesForty`
   - 第 40 个成功。
   - 第 41 个失败。
   - 释放一个后第 41 个可成功。

4. `cumulativeTreeLimitUsesTwoHundred`
   - 唯一 Agent 累计达到 200 后拒绝。
   - 同一 `agentId` resume 不增加累计数。

5. `concurrentReserveCannotExceedAliveDirectLimit`
   - 多线程同时抢占最后名额。
   - 最终成功数不超过上限。

6. `terminalTransitionsReleaseDirectSlot`
   - 分别覆盖 complete、fail、stop、lost。

### 5.2 前端目录测试

新增：

`ui/src/utils/chat/subAgentDirectory.test.ts`

覆盖：

1. 历史 5 个 + 实时 4 个，合并后是 9 个。
2. 相同 `childSessionId` 只出现一次。
3. 实时条目覆盖历史条目的运行状态和摘要。
4. 当前查看子会话时只显示自己的后代。
5. 历史条目没有 replay 时仍能渲染。
6. 点击历史条目仍能通过 `childSessionId` 打开详情。

修改：

`ui/src/components/Dialogue/SubAgentDirectoryPanel.test.tsx`

新增：

1. 失败条目进入“已结束”且状态为“失败”。
2. 全部历史 + 当前轮条目数量正确。

### 5.3 状态投影测试

修改：

`ui/src/utils/chat/agentRuntimeProjector.test.ts`

新增：

- `errorMsg` 存在但父工具卡已结束时，状态仍为 `fail`。
- `CANCELLED` 不显示为完成。
- `run_in_background` ACK 的早期 `run` 状态在终态帧后变为 `fail` 或 `done`。

## 6. 验证命令

后端 domain 测试：

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=SubAgentTreeQuotaTest,SubAgentControlIsolationTest,SubAgentRunnerLifecycleTest
```

前端相关测试：

```powershell
cd ui
pnpm exec vitest run src/utils/chat/subAgentDirectory.test.ts src/components/Dialogue/SubAgentDirectoryPanel.test.tsx src/utils/chat/agentRuntimeProjector.test.ts
pnpm exec tsc -b
```

## 7. 验收场景

使用同一个主会话连续执行：

1. 第一轮派发 5 个子 Agent。
2. 等待 5 个全部结束。
3. 第二轮再派发 4 个子 Agent。
4. 刷新页面。
5. 切换到其它会话，再切回来。

验收标准：

1. 第二轮 4 个不会因为历史 5 个而失败。
2. 目录显示 9 个不同子 Agent，不重复。
3. 刷新后仍显示 9 个。
4. 运行中的 Agent 实时更新，已结束的不消失。
5. 失败 Agent 显示失败，不显示“已完成”。
6. 点击任一历史 Agent 可以打开对应子会话。
7. 第 41 个同时存活 Agent 被拒绝；累计第 201 个唯一 Agent 被拒绝。

## 8. 风险与约束

1. 当前工作区已有大量未提交改动，实施时只修改本计划列出的文件，不撤回无关改动。
2. `ai_agent_background_task` 的树字段迁移必须先确认，否则跨轮 hydrate 和配额恢复不完整。
3. 目录历史索引只走会话树，不加载全量 run replay，避免长会话首屏下载量失控。
4. 实时名册与树条目合并必须以 `childSessionId` 为主键，不能只按标题去重，因为不同子 Agent 可能使用相同的泛化标题。
5. 直接子节点限制改为存活限制后，累计安全上限仍然存在，不能被视为无限派发。
6. 失败状态修正必须保持现有“运行中 / 已结束”分组不变，只修正状态事实和文案。
