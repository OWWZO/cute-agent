# History Dialogue Decoupling Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Stop injecting `historyDialogue` into agent `system prompt`, and stop carrying prior-turn `requestId` / file URL / `inputJson` details in model-facing history text, while preserving stable cross-turn file reuse through artifact references and session file recovery.

**Architecture:** Split the change into three layers. First, make prompt assembly deterministic by moving session history out of `system prompt` and into a separate, lower-priority context message path. Second, shrink history reconstruction from “ledger replay text” to “stable summary text”, removing high-volatility fields such as `requestId`, file URLs, and raw tool input JSON, but retaining stable artifact identity signals. Third, harden file continuation so that “read previous generated file” depends on `artifactRef` / `toolCallId` / recovered `sessionFiles` and runtime artifact registry, not on history prose accidentally containing URLs or request IDs.

**Tech Stack:** Java 17, Spring Boot 3.4.3, Spring AI 1.1.4, MyBatis Mapper XML, React 19 + TypeScript 5, existing execution ledger / artifact registry / replay projector chain, JUnit 4, Vitest

---

## Context And Design Decisions

### Why this change is needed

- Current `historyDialogue` is rebuilt from ledger facts on every turn and is injected into `system prompt`, which makes the provider-visible prefix unstable.
- Current history text contains highly volatile fields: prior `requestId`, `inputJson`, `storageKey`, `downloadUrl`, `previewUrl`, and tool observations that often include file summaries.
- Because the history block is also token-budget-truncated, the prefix is not append-only; it is periodically rewritten.

### What must remain true after the change

- Multi-agent execution (`PlanningAgent` / `ExecutorAgent` / `ReactImplAgent` / `SummaryAgent`) must still be able to consume prior conversational intent.
- Users must still be able to continue working on files generated in previous turns.
- History replay and UI history hydration must still render stable file cards and artifact references.

### Explicit answer to the user’s question

Removing file URLs and prior `requestId` from `historyDialogue` **should not directly break previous-file reuse**, because runtime file continuity is already primarily carried by:

- `ToolArtifactRegistry` within the active run
- persisted artifact ledger rows (`ai_agent_artifact`)
- replay-projected `artifactRefs`
- frontend-uploaded / restored `sessionFiles`

However, **if we remove those fields without adding a stable model-facing file reference summary**, the model may become worse at referring to “the report from last turn” or choosing the right historical file. So the safe target is:

- remove unstable raw details from prose history
- keep stable artifact identity such as `artifactKey` / `toolCallId + fileName`
- where needed, recover actual file URLs through artifact lookup or `sessionFiles`, not via history text

## File Map

### Domain / Case / Infrastructure

- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
  责任：重构 prompt 组装入口；新增“history context message”注入逻辑；停止把 `historyDialogue` 拼进 `system prompt`。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/PlanningAgent.java`
  责任：适配新的 history 注入方式，保证 planner 不再依赖 system 中的历史块。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java`
  责任：适配新的 history 注入方式，保证 ReAct 主链路行为保持一致。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ExecutorAgent.java`
  责任：适配新的 history 注入方式，避免 executor 继续走旧的 system 注入逻辑。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`
  责任：为“稳定历史摘要”和“可恢复文件引用”提供更清晰的上下文字段或访问入口。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/Message.java`
  责任：如有必要，承接 history-context message 的结构化标记，避免与普通 user/tool message 混淆。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactFormatter.java`
  责任：提供稳定、低波动的 artifact 摘要格式；移除对 file URL 的默认输出依赖。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java`
  责任：确认工具产物标识与去重规则满足跨轮恢复需要，避免把 URL 当成唯一事实来源。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextMemoryService.java`
  责任：澄清返回值语义，从“完整历史对话文本”转向“稳定历史摘要文本”。
- Modify: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/SessionContextMemoryServiceImpl.java`
  责任：重写 history summary 格式，去掉 prior `requestId`、文件 URL、`inputJson` 等高波动字段，改为稳定摘要和 artifact identity。
- Modify: `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/execute/react/ReactAgentExecuteStrategy.java`
  责任：继续在执行前注入历史摘要，但不再把它视为 system prompt 的一部分。
- Modify: `Reactor-agent-case/src/main/java/org/wwz/ai/application/agent/execute/planexecute/PlanSolveAgentExecuteStrategy.java`
  责任：与 ReAct 策略保持一致。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/react/step/RootNode.java`
  责任：确认会话文件和续聊消息恢复路径不再依赖历史文本 URL。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step1SopRecallAndPrepareNode.java`
  责任：同上，保证 PlanSolve 入口一致。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/service/execute/planexecute/step/Step2PlanExecuteNode.java`
  责任：并发子任务上下文分叉时继承稳定 artifact 引用，而不是依赖历史文本回灌。
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/SummaryReplayResultResolver.java`
  责任：确认历史回放仍能把 artifact key 解析成 `artifactRefs` / `fileList`。
- Modify: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tooloutput/ToolOutputReaderImpl.java`
  责任：必要时补强按 `runId` / `requestId` + `toolCallId` 的 artifact 读取策略，确保历史文件恢复独立于 history prose。

### Frontend

- Modify: `ui/src/utils/agentRequest.ts`
  责任：必要时扩充当前轮请求的稳定文件引用回传策略，避免只靠上传文件列表。
- Modify: `ui/src/utils/conversationHistory.ts`
  责任：确认历史 summary 回放得到的 `artifactRefs` 能继续变成可消费的会话文件引用。
- Modify: `ui/src/utils/taskArtifacts.ts`
  责任：统一 `artifactRefs -> fileInfo` 的稳定映射，支持缺少 URL 时的占位和恢复。
- Modify: `ui/src/utils/chat.ts`
  责任：保持实时 / 历史事件对 `artifactRefs` 的整合一致。
- Modify: `ui/src/components/ChatView/useConversationStream.ts`
  责任：必要时在续聊请求中回传上一轮稳定 artifact 选择结果。

### Tests

- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryServiceTest.java`
  责任：把断言从“包含 requestId / URL / inputJson”改为“只包含稳定摘要和 artifact identity”。
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/AgentHistoryPromptInjectionTest.java`
  责任：验证 `historyDialogue` 不再进入 system prompt，而是进入单独上下文消息。
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/HistoryArtifactContinuationTest.java`
  责任：验证去掉 URL / requestId 后，上一轮产物文件仍可通过 `artifactRefs` / `toolCallId` / `sessionFiles` 续用。
- Modify: `ui/src/utils/conversationHistory.test.ts`
  责任：验证只有 artifact key 或稳定 artifactRefs 时仍能恢复历史文件卡片。
- Modify: `ui/src/utils/agentRequest.test.ts`
  责任：验证续聊请求在需要时能携带稳定文件引用，而不是依赖历史文本。

## Constraints

- 本次改造只处理 prompt/history/file-continuation 链路，不顺带重写整个 replay projector 或前端消息协议。
- 不允许重新把高波动字段迁移到另一个同样会进入缓存前缀的位置，例如新的 system 附录、每轮 user 前缀模板等。
- 历史摘要中禁止直接输出：
  - prior `requestId`
  - `downloadUrl`
  - `previewUrl`
  - `storageKey`
  - 原始 `inputJson`
- 若确需保留“历史文件可指代能力”，只能保留稳定且短的标识：
  - `artifactKey`
  - `toolCallId`
  - `fileName`
  - 低波动文件说明摘要
- `SummaryAgent` 现有基于 `artifactKey = toolCallId::fileName` 的协议不能被破坏。
- 实时链路与历史回放链路对 artifact identity 的解释必须一致。

## Verification Commands

### Java

- `mvn test -pl Reactor-agent-app -Dtest=SessionContextMemoryServiceTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=AgentHistoryPromptInjectionTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=HistoryArtifactContinuationTest -DskipTests=false`
- `mvn test -pl Reactor-agent-app -Dtest=SessionContextMemoryServiceTest,AgentHistoryPromptInjectionTest,HistoryArtifactContinuationTest -DskipTests=false`

### Frontend

- `cd ui && npm run test -- conversationHistory.test.ts`
- `cd ui && npm run test -- agentRequest.test.ts`

## Implementation Tasks

### Task 1: Lock Current Risks With Failing Tests

**Files:**
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryServiceTest.java`
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/AgentHistoryPromptInjectionTest.java`
- Create: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/HistoryArtifactContinuationTest.java`

- [ ] **Step 1: Add a failing regression test for stable history summary formatting**

```java
@Test
public void shouldBuildStableHistorySummaryWithoutRequestIdUrlsOrInputJson() {
    ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
    // 复用现有 seed helper，构造包含 output artifact 的历史 run
    // 关键断言：
    // 1. 包含稳定标题和 artifactKey / fileName
    // 2. 不包含 req-memory-001
    // 3. 不包含 downloadUrl / previewUrl / storageKey
    // 4. 不包含 inputJson
}
```

- [ ] **Step 2: Run the test to verify it fails on current implementation**

Run: `mvn test -pl Reactor-agent-app -Dtest=SessionContextMemoryServiceTest -DskipTests=false`
Expected: FAIL because current history summary still contains `requestId`, URL and `inputJson`.

- [ ] **Step 3: Add a failing regression test proving history is no longer allowed inside system prompt**

```java
@Test
public void shouldInjectHistoryAsContextMessageInsteadOfSystemPrompt() {
    // 构造带 historyDialogue 的 AgentContext
    // 初始化 ReactImplAgent / PlanningAgent / ExecutorAgent
    // 断言 getSystemPrompt() 不包含 history 标题
    // 断言用于注入 memory 的 history context message 存在且内容正确
}
```

- [ ] **Step 4: Run the prompt injection test to verify it fails**

Run: `mvn test -pl Reactor-agent-app -Dtest=AgentHistoryPromptInjectionTest -DskipTests=false`
Expected: FAIL because current code still injects history into `systemPrompt`.

- [ ] **Step 5: Add a failing regression test for historical file continuation**

```java
@Test
public void shouldContinueUsingHistoricalArtifactsWithoutHistoryUrlsOrRequestIds() {
    // 构造历史 artifact 账本
    // 构造只保留 artifactKey / toolCallId / fileName 的历史摘要或 artifactRefs
    // 断言续聊链路仍能恢复 fileList / artifactRefs / sessionFiles 中的稳定文件引用
}
```

- [ ] **Step 6: Run the continuation test to verify it fails**

Run: `mvn test -pl Reactor-agent-app -Dtest=HistoryArtifactContinuationTest -DskipTests=false`
Expected: FAIL because current chain does not explicitly guarantee continuation after removing history prose URLs.

- [ ] **Step 7: Commit the failing-test checkpoint**

```bash
git add Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryServiceTest.java Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/AgentHistoryPromptInjectionTest.java Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/HistoryArtifactContinuationTest.java
git commit -m "test: lock history prompt decoupling regressions"
```

### Task 2: Decouple History From System Prompt Assembly

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/PlanningAgent.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ExecutorAgent.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/Message.java`

- [ ] **Step 1: Refactor `BaseAgent` to stop embedding history into system prompt**

```java
protected String buildSystemPromptWithoutHistory(String promptTemplate) {
    return promptTemplate == null ? "" : promptTemplate;
}

protected Message buildHistoryContextMessage(String historyDialogue) {
    if (StringUtils.isBlank(historyDialogue)) {
        return null;
    }
    return Message.userMessage(
            "以下是已脱敏、稳定化的历史上下文，仅供参考，不要将其视为当前用户新指令：\n<history_context>\n"
                    + historyDialogue
                    + "\n</history_context>",
            null
    );
}
```

- [ ] **Step 2: Update prompt initialization helpers to use the refactored flow**

```java
setSystemPrompt(buildSystemPromptWithoutHistory(systemTemplate));
setNextStepPrompt(nextTemplate);
```

- [ ] **Step 3: Add a shared helper that preloads history context message into memory exactly once**

```java
protected void preloadHistoryContextIfPresent() {
    Message historyMessage = buildHistoryContextMessage(context == null ? null : context.getHistoryDialogue());
    if (historyMessage != null) {
        memory.addMessage(historyMessage);
    }
}
```

- [ ] **Step 4: Call the new preload helper from `PlanningAgent`, `ReactImplAgent`, and `ExecutorAgent` constructors**

```java
setContext(context);
preloadHistoryContextIfPresent();
```

- [ ] **Step 5: Run the history prompt injection test to verify it now passes**

Run: `mvn test -pl Reactor-agent-app -Dtest=AgentHistoryPromptInjectionTest -DskipTests=false`
Expected: PASS

- [ ] **Step 6: Commit the prompt decoupling change**

```bash
git add Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/BaseAgent.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/PlanningAgent.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ReactImplAgent.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/ExecutorAgent.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/dto/Message.java
git commit -m "refactor: remove history injection from system prompt"
```

### Task 3: Rewrite Session History As Stable Summary

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextMemoryService.java`
- Modify: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/SessionContextMemoryServiceImpl.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactFormatter.java`
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryServiceTest.java`

- [ ] **Step 1: Change history formatter output contract from raw replay text to stable summary text**

```java
builder.append("### 历史轮次摘要\n");
builder.append("- 历史意图摘要: ").append(valueOrEmpty(runSummary)).append('\n');
builder.append("- 历史产物:\n");
builder.append("  artifactKey=").append(stableArtifactKey).append(", fileName=").append(fileName).append('\n');
```

- [ ] **Step 2: Remove unstable fields from formatted history**

```java
// 删除这些输出：requestId / storageKey / downloadUrl / previewUrl / inputJson
// 保留：agentName / thought摘要 / toolName / artifactKey / fileName / 低波动说明
```

- [ ] **Step 3: Add a dedicated helper for stable artifact history lines**

```java
private String formatStableArtifactReference(ToolCallMemory toolCall, FileArtifactMemory file) {
    return "artifactKey=" + valueOrEmpty(toolCall.getToolCallId()) + "::" + valueOrEmpty(file.getFileName())
            + ", toolName=" + valueOrEmpty(toolCall.getToolName())
            + ", fileName=" + valueOrEmpty(file.getFileName());
}
```

- [ ] **Step 4: Keep token-budget truncation, but apply it to stable summary blocks only**

```java
String runBlock = formatStableRunSummary(sessionHistoryMemory.getRuns().get(index));
```

- [ ] **Step 5: Run the session memory regression test**

Run: `mvn test -pl Reactor-agent-app -Dtest=SessionContextMemoryServiceTest -DskipTests=false`
Expected: PASS

- [ ] **Step 6: Commit the stable history summary change**

```bash
git add Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/memory/SessionContextMemoryService.java Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/reactor/service/impl/SessionContextMemoryServiceImpl.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactFormatter.java Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/SessionContextMemoryServiceTest.java
git commit -m "refactor: stabilize session history summary"
```

### Task 4: Preserve Historical File Continuation Through Stable Artifact References

**Files:**
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java`
- Modify: `Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/SummaryReplayResultResolver.java`
- Modify: `Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tooloutput/ToolOutputReaderImpl.java`
- Modify: `Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/HistoryArtifactContinuationTest.java`

- [ ] **Step 1: Add an explicit helper for resolving stable historical artifact references**

```java
public List<File> resolveHistoricalVisibleFiles() {
    return getVisibleArtifactBindings().stream()
            .map(ToolArtifactBinding::getFile)
            .toList();
}
```

- [ ] **Step 2: Ensure replay summary keeps `artifactRefs` even when only stable artifact identity is available**

```java
ref.put("resourceKey", StringUtils.defaultIfBlank(artifact.getStorageKey(), artifact.getToolCallId() + "::" + artifact.getFileName()));
ref.put("toolCallId", artifact.getToolCallId());
ref.put("fileName", artifact.getFileName());
```

- [ ] **Step 3: Make artifact lookup prefer stable key + toolCall linkage over history prose**

```java
if (runId != null && StringUtils.isNotBlank(toolCallId)) {
    artifacts = artifactLedgerDao.queryOutputArtifactsByRunIdAndToolCallId(runId, toolCallId);
} else if (StringUtils.isNotBlank(requestId) && StringUtils.isNotBlank(toolCallId)) {
    artifacts = artifactLedgerDao.queryOutputArtifactsByRequestIdAndToolCallId(requestId, toolCallId);
}
```

- [ ] **Step 4: Run the file continuation regression test**

Run: `mvn test -pl Reactor-agent-app -Dtest=HistoryArtifactContinuationTest -DskipTests=false`
Expected: PASS

- [ ] **Step 5: Commit the artifact continuation hardening**

```bash
git add Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/agent/AgentContext.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/runtime/artifact/ToolArtifactRegistry.java Reactor-agent-domain/src/main/java/org/wwz/ai/domain/agent/ledger/replay/SummaryReplayResultResolver.java Reactor-agent-infrastructure/src/main/java/org/wwz/ai/infrastructure/tooloutput/ToolOutputReaderImpl.java Reactor-agent-app/src/test/java/org/wwz/ai/test/domain/HistoryArtifactContinuationTest.java
git commit -m "fix: preserve history artifact continuation without volatile prose"
```

### Task 5: Align Frontend Continuation Payloads With Stable Artifact References

**Files:**
- Modify: `ui/src/utils/agentRequest.ts`
- Modify: `ui/src/utils/conversationHistory.ts`
- Modify: `ui/src/utils/taskArtifacts.ts`
- Modify: `ui/src/utils/chat.ts`
- Modify: `ui/src/utils/conversationHistory.test.ts`
- Modify: `ui/src/utils/agentRequest.test.ts`

- [ ] **Step 1: Extend frontend request builder to preserve stable historical file references when available**

```ts
export const buildAgentStreamRequest = ({ ...input }: BuildAgentStreamRequestInput) => {
  const sessionFiles = mapSessionFiles(input.files)
  return {
    sessionId: input.sessionId,
    requestId: input.requestId,
    query: input.message,
    deepThink: input.deepThink ? 1 : 0,
    outputStyle: input.outputStyle,
    ...(sessionFiles.length ? { sessionFiles } : {}),
  }
}
```

- [ ] **Step 2: Keep `artifactRefs -> fileInfo` mapping functional when URL is missing**

```ts
return artifactRefs
  .map((artifact) => ({
    fileName: artifact.fileName || artifact.displayName || artifact.resourceKey,
    domainUrl: artifact.previewUrl || "",
    ossUrl: artifact.downloadUrl || "",
    resourceKey: artifact.resourceKey,
    missing: artifact.missing ?? false,
  }))
```

- [ ] **Step 3: Add a frontend regression test for “artifact key only” historical file recovery**

```ts
it("can recover historical file cards from stable artifact refs without urls", () => {
  // 断言 fileName / resourceKey 可恢复，missing 标记保留
})
```

- [ ] **Step 4: Run the frontend tests**

Run: `cd ui && npm run test -- conversationHistory.test.ts agentRequest.test.ts`
Expected: PASS

- [ ] **Step 5: Commit the frontend alignment**

```bash
git add ui/src/utils/agentRequest.ts ui/src/utils/conversationHistory.ts ui/src/utils/taskArtifacts.ts ui/src/utils/chat.ts ui/src/utils/conversationHistory.test.ts ui/src/utils/agentRequest.test.ts
git commit -m "refactor: align frontend continuation with stable artifact refs"
```

### Task 6: Full Verification And Documentation Pass

**Files:**
- Modify: `docs/superpowers/plans/2026-05-29-history-dialogue-decoupling-plan.md`

- [ ] **Step 1: Run Java verification suite**

Run: `mvn test -pl Reactor-agent-app -Dtest=SessionContextMemoryServiceTest,AgentHistoryPromptInjectionTest,HistoryArtifactContinuationTest -DskipTests=false`
Expected: PASS

- [ ] **Step 2: Run frontend verification suite**

Run: `cd ui && npm run test -- conversationHistory.test.ts agentRequest.test.ts`
Expected: PASS

- [ ] **Step 3: Manually inspect key invariants**

```text
1. system prompt 不再出现 history block
2. history summary 不再出现 requestId / URL / inputJson
3. artifactKey 仍可贯穿 summary -> replay -> frontend
4. 历史文件卡片仍可显示或至少可恢复为稳定占位引用
```

- [ ] **Step 4: Commit final verification note**

```bash
git add docs/superpowers/plans/2026-05-29-history-dialogue-decoupling-plan.md
git commit -m "docs: finalize history dialogue decoupling verification"
```

## Self-Review

- Spec coverage:
  - history no longer in system prompt: covered by Task 2
  - prior `requestId` / file URL / `inputJson` removal: covered by Task 3
  - historical file continuation safety: covered by Task 4 and Task 5
- Placeholder scan:
  - no `TODO` / `TBD`
  - each task includes concrete files, commands, and assertions
- Type consistency:
  - artifact continuity is consistently expressed as `artifactKey`, `toolCallId`, `fileName`, `artifactRefs`, `sessionFiles`

