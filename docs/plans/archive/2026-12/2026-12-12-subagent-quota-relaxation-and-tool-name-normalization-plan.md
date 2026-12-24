# 子 Agent 配额放宽与工具名最小归一化计划

> 2026-12-22 计划审计确认已完成，归档。

- 日期：2026-12-12
- 状态：已实施（2026-12-12）
- 目标：取消两条不合理硬限制；让 `Bash`、`Workspace_read?` 这类低风险工具名错误直接命中已注册工具。
- 范围：`Cute-agent-domain` 为主，少量文档同步。
- 非目标：不新增配额提示、不自动纠正有歧义工具名、不改全局并发上限、不改数据库。

## 0. 背景与根因

最新一轮 personal agent 调研中，根 Agent 在已完成 20 个子 Agent 后继续尝试派发 OS 生态、Agent-native/国内产品两路，连续收到：

```text
单树累计子 Agent 已达上限 20
```

随后根 Agent 自己补完剩余两路。该任务最终交付成功，但编排过程出现明显退化。

同时出现 `Bash` 与 `Workspace_read?` 两次 `Unknown tool`。当前 `ToolCollection` 已经能给出 `Did you mean` 候选，但不会执行候选，所以仍然记为失败工具调用。

本计划只处理这两类问题：

1. 取消“单树累计 20 个子 Agent”和“单个 Agent 直系子节点 5 个”两条硬拒绝。
2. 在工具执行入口做低风险工具名归一化：统一小写、去掉末尾问号，然后按已注册白名单精确命中后执行。

## 1. 实施假设

- 用户明确要求：**去掉两条硬限制**、**只做最小归一化**、**先不要做其他修复**。
- “单树累计 20 个”取消后，`knownTreeAgents` 仍可保留为统计/去重数据结构，但不得再触发硬拒绝。
- “直系子节点 5 个”取消后，`directChildren` / `childParents` 仍可保留用于关系维护，但不得再触发硬拒绝。
- “同时存活 10 个”和“树深 2 层”作为后续调整值。
- 工具名归一化只允许改变字符串形态，不允许改变语义：
  - 允许：`Bash` → `bash`、`Workspace_read?` → `workspace_read`。
  - 允许：`SkillView` → `skill_view` 这类 CamelCase 转 snake_case，但必须唯一命中；歧义不猜。
  - 禁止：多个候选时自动选择。

## 2. 成功标准

### 2.1 子 Agent 配额

- `reserveTreeAgent` 在第 21 个、50 个、100 个不同 agentId 到来时，不再因累计数量拒绝。
- 同一父节点下第 6 个、第 20 个不同子节点不再因“直系子节点 5 个”拒绝。
- 只要 `aliveTreeAgents` 未满 8，派发仍然允许。
- `aliveTreeAgents` 达到 10 时，仍然拒绝：`单树同时存活子 Agent 已达上限 10`。
- 已验证/已有测试继续保证：同一个 agentId 复用不重复消耗资源；终态释放存活名额；创建失败可回滚。
- 树深 2 的限制不受影响。

### 2.2 工具名归一化

- 注册工具 `bash` 时，调用 `Bash` 直接执行成功，不再返回 `UNKNOWN_TOOL`。
- 注册工具 `workspace_read` 时，调用 `Workspace_read?` 直接执行成功，不再返回 `UNKNOWN_TOOL`。
- 工具名带首尾空格时先 trim，再归一化。
- 注册工具为 `skill_view` 时，调用 `SkillView` 直接执行；存在多个候选时仍失败并只返回提示。
- 未注册工具仍然返回结构化失败，错误码仍为 `UNKNOWN_TOOL`。
- 白名单仍然生效：归一化后的工具名不在当前 `toolDispatchWhitelist` 中时，必须按原拒绝逻辑处理，不得借归一化越权。

## 3. 修改点

### 3.1 `SubAgentTreeLimits.java`

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/subagent/SubAgentTreeLimits.java`

变更：

- 删除 `MAX_AGENTS_PER_TREE = 20`。
- 删除 `MAX_DIRECT_CHILDREN = 5`。
- 保留 `MAX_DELEGATION_DEPTH = 2`。
- 保留 `MAX_ALIVE_AGENTS_PER_TREE = 10`。
- 保留 `MAX_CLOSING_TURNS = 5`。
- 更新类注释：明确累计数量和直系节点数不再是硬配额，目前硬约束只保留树深、同时存活、收尾轮。

注意：这一步会直接让引用这两个常量的测试编译失败，因此必须与测试同步修改，不能只改常量表。

### 3.2 `RuntimeBackgroundTaskRegistry.java`

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tasklist/RuntimeBackgroundTaskRegistry.java`

变更：

1. `reserveTreeAgent` 删除累计数量拒绝分支：
   - 删除 `known.size() > SubAgentTreeLimits.MAX_AGENTS_PER_TREE` 判断。
   - `knownTreeAgents` 继续记录 agentId，供“同一个 agentId 复活不重复消耗资源”的逻辑参考。
   - 删除对应 deny 文案：`单树累计子 Agent 已达上限 20`。

2. `reserveTreeAgent` 删除直系节点数量拒绝分支：
   - 删除 `activeDirectChildren > SubAgentTreeLimits.MAX_DIRECT_CHILDREN` 判断。
   - `directChildren` / `childParents` 继续维护父子关系，供回滚和 hydrate 使用。
   - 删除对应 deny 文案：`单个 Agent 的直接子节点已达上限 5`。

3. 保留 `alive.size() > SubAgentTreeLimits.MAX_ALIVE_AGENTS_PER_TREE` 判断。

4. 简化回滚：
   - `rollbackTreeAgent` 只负责撤销本次 alive 预占。
   - 保留 `knownTreeAgents` 与 `childParents` 的一致性维护，但不再因为累计/直系名额回滚。
   - 注释同步改成：“累计名额与直接子节点数量不再作为硬限制，只有存活名额会被预占和释放。”

5. `hydrateRestoredTask` 继续恢复 alive 名额和关系信息；不再恢复任何累计/直系配额语义。

### 3.3 `ToolCollection.java`

文件：`Cute-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/tool/ToolCollection.java`

目标：在 `executeResolved` 的未知工具分支之前，增加一个最小归一化解析步骤。

建议实现顺序：

1. 取入参 `name`。
2. `trim`。
3. 统一小写：`toLowerCase(Locale.ROOT)`。
4. 去掉结尾的一个或多个 `?`，再 `trim`。
5. 如果归一化后的名字与原名字不同，并且归一化后的名字在以下任一集合中精确存在：
   - `toolMap`
   - `mcpToolMap`
   - `deferredToolCatalog`
   - 当前上下文白名单 `context.getToolDispatchWhitelist()`（白名单存在时才检查）
6. 则用归一化后的名字继续执行：
   - 记录一条 debug/info 日志：原始名、归一化名、requestId。
   - 不再返回 `UNKNOWN_TOOL`。
   - 不把自动纠正结果写进模型可见文本，避免提示词噪音。
7. 如果归一化后仍未命中，则走原有 `unknownToolCandidates` 和 `ToolResultPayload.failureFrom` 逻辑。

必须保持的边界：

- 不做下划线/连字符/空格删除。
- 不做无唯一匹配的 CamelCase → snake_case 拆词。
- 不做编辑距离猜测。
- 多个候选时不自动选。
- 不修改工具参数。
- 不修改 `unknownToolCandidates` 的候选规则。

### 3.4 工具名归一化的调用位置

优先放在 `executeResolved` 入口处、白名单检查之前。原因：

- `denyIfNotWhitelisted(name, effective)` 当前按原始名字判断；若不先归一化，`Bash` 会先被白名单拒绝，根本到不了执行分支。
- 归一化必须先过白名单，避免借大小写或问号绕过子 Agent 工具范围。

伪代码：

```java
String resolvedName = normalizeForExecution(name);
if (!resolvedName.equals(name)) {
    log.debug("normalized tool name requestId={} from={} to={}", requestId, name, resolvedName);
}
String deny = denyIfNotWhitelisted(resolvedName, effective);
if (deny != null) {
    return deny;
}
```

如果选择放在未知工具分支之后，则必须确保白名单逻辑也能识别归一化名；本计划不推荐这种方式，因为会分散规则。

## 4. 测试计划

### 4.1 删除/改写旧配额测试

文件：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tasklist/SubAgentTreeQuotaTest.java`

变更：

- 删除/改写以下测试，因为它们断言被取消的硬限制：
  - `rejectsSixthDirectChildBeforeTaskCreation`
  - `terminalDirectChildrenReleaseSlotForNewDispatch` 中关于第 6 个被拒绝的断言
- 新增测试：
  - `allowsMoreThanTwentyUniqueAgentsInOneTree`：连续 reserve 21 个不同 agentId 全成功。
  - `allowsMoreThanFiveDirectChildren`：同一 parent reserve 6 个不同 agentId 全成功。
  - 保留/调整 `aliveSlotReturnsAfterTerminal`：第 11 个在 10 个存活时仍拒绝，释放后可成功。
  - 保留/调整 `waitingTasksKeepAliveSlotUntilTerminal`。
  - 保留/调整 `terminalTransitionReleasesAliveSlotWithoutCallerCleanup`。
  - 保留 `resumeSameAgentDoesNotConsumeCumulativeSlotAgain`，但注释改成“复用 agentId 不重复占用 alive 名额”。

文件：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/subagent/SubAgentDispatchTest.java`

变更：

- 找到第 189 行附近使用 `MAX_DIRECT_CHILDREN` 的测试。
- 改为使用一个新的小常量或固定数量，验证“多个直系子节点都能派发”，不再断言第 6 个被拒绝。
- 不要引入对已删除常量的引用。

### 4.2 工具名归一化测试

文件：`Cute-agent-domain/src/test/java/org/wwz/ai/test/domain/tool/ToolCollectionUnknownToolHintTest.java`

新增/改写：

- `camelCaseNameExecutesLowerCaseTool`：注册 `bash`，调用 `Bash`，断言返回 `"executed"`，且不是 `ToolResultPayload` 失败。
- `questionMarkSuffixExecutesRegisteredTool`：注册 `workspace_read`，调用 `Workspace_read?`，断言返回 `"executed"`。
- `whitespaceAroundNameExecutesRegisteredTool`：注册 `workspace_read`，调用 `"  workspace_read  "`，断言成功。
- `camelCaseNameExecutesRegisteredSnakeCaseTool`：注册 `skill_view`，调用 `SkillView`，断言执行成功。
- `normalizedNameStillRespectsWhitelist`：注册 `bash`，上下文白名单为空或不包含 `bash`，调用 `Bash`，断言被白名单拒绝，不执行。

保留现有 `unrelatedNameHasNoCandidates` 测试，确保未注册工具仍失败。

### 4.3 回归测试命令

实施后按从窄到宽顺序执行：

```powershell
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=SubAgentTreeQuotaTest
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=SubAgentDispatchTest
mvn -pl Cute-agent-domain -am test -DskipTests=false -Dtest=ToolCollectionUnknownToolHintTest,ToolCollectionWhitelistTest
mvn -pl Cute-agent-domain -am test -DskipTests=false
```

若根 POM 默认跳过测试，必须显式带 `-DskipTests=false`。

## 5. 文档同步范围

本轮会改变硬上限语义，必须同步文档，不能只改代码。

### 5.1 必改

- `docs/architecture/subagent-runtime-invariants.md`
  - §概述：从“树深 3、全树 20、活跃 8、直系 5、收尾 5”改为“树深 2、同时存活 10、收尾 5”。
  - §关键不变量：删除“全树数量、直系子节点数是硬上限”。
  - 增加：“累计创建数与直系数量只保留为运行统计/关系信息，不再拒绝派发。”

- `docs/architecture/runtime/subagent-spawn.md`
  - 找到“单个父 Agent 最多同时保留 5 个直接子节点”段落，改成“不再限制直系子节点数量；同时存活上限为 10”。
  - 保留 `status=rejected` 对并发满、树深满的语义说明。

- `docs/reference/tools-and-subagents.md`
  - 找到“单个父 Agent 最多 5 个直接子节点”条目，删除/改写。
  - §未知工具候选说明后补充：“调用前仅做 trim、小写化、去除末尾问号的保守归一化；归一化后仍须命中白名单与注册表。”

- `docs/reference/tool-catalog.md`
  - 找到 `Agent` 工具说明里“5 个直接子节点上限”一句，改为“同时存活上限与树深限制见子 Agent 契约文档”。

### 5.2 视实现结果决定是否改

- `docs/COVERAGE-MATRIX.md`
  - 若新增了“工具名最小归一化”作为稳定契约，则补一行覆盖。
  - 若只是在既有 `ToolCollection` 契约内补充，可不新增条目，但最终回复写“文档无影响”不适用；至少上文四处必改。

- `docs/DOCS-VERSION.md`
  - 普通任务不提升全局 `docs_code_baseline`。

## 6. 验收清单

实施完成后逐项确认：

- [ ] `SubAgentTreeLimits` 中已无 `MAX_AGENTS_PER_TREE` 与 `MAX_DIRECT_CHILDREN`。
- [ ] `RuntimeBackgroundTaskRegistry.reserveTreeAgent` 不再因累计数量或直系节点数量拒绝。
- [ ] `RuntimeBackgroundTaskRegistry.rollbackTreeAgent` 不再重复处理已删除的累计/直系配额语义。
- [ ] 同时存活 10 的限制仍然生效并有测试覆盖。
- [ ] `Bash`、`Workspace_read?` 能直接执行已注册工具。
- [ ] `SkillView` 能唯一匹配 `skill_view` 并执行；歧义名不执行。
- [ ] 白名单越权风险有测试覆盖。
- [ ] 四个必改文档完成同步。
- [ ] 文档检查命令通过：`powershell -NoProfile -ExecutionPolicy Bypass -File scripts\check-docs.ps1`。
- [ ] 由修改代码的 Agent 自查当前 diff，确认“没有新的高价值代码簇需要沉淀”。

## 7. 明确不做的内容

- 不做 Agent 配额快照返回。
- 不做派发前预算预检。
- 不做 `retryable=true/false` 提示。
- 不做无唯一匹配的 CamelCase → snake_case 自动拆词。
- 不做编辑距离纠错。
- 不改 `MAX_ALIVE_AGENTS_PER_TREE = 10`。
- 不改 `MAX_DELEGATION_DEPTH = 2`。
- 不改 `MAX_CLOSING_TURNS = 5`。
- 不改 `SubAgentConcurrencyGate` 的全局并发 4。
- 不改前端和数据库 schema。

## 8. 实施结果

- 已删除 `MAX_AGENTS_PER_TREE`、`MAX_DIRECT_CHILDREN` 及对应拒绝分支；`RuntimeBackgroundTaskRegistry` 只保留同树同时存活预占。
- 工具执行入口已加入精确名优先的最小归一化：`trim`、去末尾问号、大小写不敏感唯一匹配、CamelCase 转 snake_case 唯一匹配；白名单仍按归一化后的名字校验。
- 已同步 `AgentDispatchTool` 描述、前端 `isRejectedDispatch` 对“同时存活上限”的识别，以及相关架构/参考文档。
- 目标测试通过；`Cute-agent-domain` 全量测试仍有 8 个与本次无关的既有失败（时间线 `resultMap` 信封移除后的旧断言与 OpenUI 资源断言）。
