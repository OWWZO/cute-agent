package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.Plan;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationView;
import org.wwz.ai.domain.agent.ledger.model.ArtifactView;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamResult;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayFactBundle;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayTiming;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.FileToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.PlanningToolOutput;
import org.wwz.ai.domain.agent.ledger.model.tooloutput.ToolFileRef;
import org.wwz.ai.domain.agent.ledger.replay.ReplayProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.ToolInvocationProjectorRegistry;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DefaultToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DeepSearchToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.FileToolInvocationProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.PlanningToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * ReplayProjector 回归。
 * 验证共享回放入口会按 invocation 顺序委托 registry，而不是自己硬编码工具分支。
 */
public class ReplayProjectorTest {

    private final ReplayProjector replayProjector = new ReplayProjector(
            new ToolInvocationProjectorRegistry(
                    List.of(
                            new FileToolInvocationProjector(),
                            new PlanningToolInvocationProjector(),
                            new DeepSearchToolInvocationProjector(),
                            new DefaultToolInvocationProjector()
                    ),
                    new DefaultToolInvocationProjector()
            )
    );

    @Test
    public void shouldProjectBundleByToolNameAndInvocationOrder() {
        ToolInvocationView fileInvocation = ToolInvocationView.builder()
                .id(1L)
                .toolCallId("tool-call-file-001")
                .toolName("file_tool")
                .structuredOutput(FileToolOutput.builder()
                        .command("get")
                        .primaryFileName("report.md")
                        .fileRefs(List.of(ToolFileRef.builder().fileName("report.md").build()))
                        .build())
                .build();
        ToolInvocationView plainInvocation = ToolInvocationView.builder()
                .id(2L)
                .toolCallId("tool-call-plain-001")
                .toolName("read_tool")
                .modelContentJson(ModelContent.text("hello").toJson())
                .build();
        ArtifactView artifact = ArtifactView.builder()
                .toolInvocationId(1L)
                .toolCallId("tool-call-file-001")
                .fileName("report.md")
                .downloadUrl("https://file.example.com/report.md")
                .previewUrl("https://file.example.com/preview/report.md")
                .storageKey("artifact-report")
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(fileInvocation, plainInvocation))
                .artifacts(List.of(artifact))
                .build());

        Assert.assertEquals(2, events.size());
        Assert.assertEquals("file", outerMessageType(events.get(0)));
        Assert.assertEquals("tool_result", outerMessageType(events.get(1)));
        Assert.assertNotEquals(events.get(0).getTaskId(), events.get(1).getTaskId());
        Assert.assertEquals("读取文件", nestedResultMap(events.get(0)).get("command"));
        Assert.assertEquals("hello", toolResult(events.get(1)).get("toolResult"));
    }

    @Test
    public void shouldProjectLedgerToolTimingInFrameWithoutStructuredToolTiming() {
        LocalDateTime startedAt = LocalDateTime.of(2026, 5, 2, 12, 1, 0);
        LocalDateTime finishedAt = startedAt.plusNanos(275_000_000L);
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(3L)
                .toolCallId("tool-call-timing-001")
                .toolName("read_tool")
                .modelContentJson(ModelContent.text("ok").toJson())
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .durationMs(275L)
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .toolInvocations(List.of(invocation))
                .build());

        Assert.assertEquals(1, frames.size());
        ReplayTiming timing = frameTiming(frames.get(0));
        Assert.assertEquals(startedAt, timing.getStartedAt());
        Assert.assertEquals(finishedAt, timing.getFinishedAt());
        Assert.assertEquals(Long.valueOf(275L), timing.getDurationMs());
        Assert.assertEquals(ReplayTiming.SOURCE_LEDGER, timing.getSource());
        Assert.assertFalse(toolResult(frames.get(0)).containsKey("timing"));
    }

    @Test
    public void shouldInferToolTimingWhenLedgerDurationIsAbsent() {
        LocalDateTime startedAt = LocalDateTime.of(2026, 5, 2, 12, 2, 0);
        LocalDateTime finishedAt = startedAt.plusNanos(425_000_000L);
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(4L)
                .toolCallId("tool-call-timing-002")
                .toolName("read_tool")
                .modelContentJson(ModelContent.text("ok").toJson())
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(invocation))
                .build());

        Assert.assertEquals(1, events.size());
        Assert.assertEquals(Long.valueOf(425L), events.get(0).getTiming().getDurationMs());
        Assert.assertEquals(ReplayTiming.SOURCE_INFERRED, events.get(0).getTiming().getSource());
    }

    @Test
    public void shouldProjectLedgerLlmTimingInFrame() {
        LocalDateTime startedAt = LocalDateTime.of(2026, 5, 2, 12, 3, 0);
        LocalDateTime finishedAt = startedAt.plusNanos(910_000_000L);
        LlmInvocationView invocation = LlmInvocationView.builder()
                .id(5L)
                .invocationSeq(1)
                .agentName("executor")
                .toolCallCount(0)
                .responseText("任务已完成")
                .startedAt(startedAt)
                .finishedAt(finishedAt)
                .durationMs(910L)
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(invocation))
                .build());

        Assert.assertEquals(1, frames.size());
        ReplayTiming timing = frameTiming(frames.get(0));
        Assert.assertEquals(startedAt, timing.getStartedAt());
        Assert.assertEquals(finishedAt, timing.getFinishedAt());
        Assert.assertEquals(Long.valueOf(910L), timing.getDurationMs());
        Assert.assertEquals(ReplayTiming.SOURCE_LEDGER, timing.getSource());
    }

    @Test
    public void shouldProjectReasoningForPureLlmHistory() {
        LlmInvocationView invocation = LlmInvocationView.builder()
                .id(51L)
                .invocationSeq(1)
                .agentName(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .toolCallCount(0)
                .reasoningContent("先分析问题，再给出结论")
                .responseText("最终答复")
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .llmInvocations(List.of(invocation))
                .build());

        Assert.assertEquals(2, events.size());
        Assert.assertEquals("llm_reasoning", plainResultMap(events.get(0)).get("messageType"));
        Assert.assertEquals("先分析问题，再给出结论",
                plainResultMap(events.get(0)).get("reasoningContent"));
        Assert.assertEquals("react:1:reasoning", events.get(0).getMessageId());
        Assert.assertEquals("agent_stream", plainResultMap(events.get(1)).get("messageType"));
        Assert.assertEquals("最终答复", plainResultMap(events.get(1)).get("result"));
    }

    @Test
    public void shouldPreserveIndependentDurationsForConcurrentTools() {
        LocalDateTime base = LocalDateTime.of(2026, 5, 2, 12, 4, 0);
        LlmInvocationView executor = LlmInvocationView.builder()
                .id(6L)
                .invocationSeq(1)
                .agentName("react")
                .toolCallCount(3)
                .responseText("")
                .build();
        ToolInvocationView firstTool = concurrentTool(61L, 0, "tool-call-concurrent-a", base, 110L);
        ToolInvocationView secondTool = concurrentTool(62L, 1, "tool-call-concurrent-b", base.plusNanos(20_000_000L), 220L);
        ToolInvocationView thirdTool = concurrentTool(63L, 2, "tool-call-concurrent-c", base.plusNanos(40_000_000L), 330L);

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(executor))
                .toolInvocations(List.of(thirdTool, firstTool, secondTool))
                .build());

        Assert.assertEquals(3, frames.size());
        Assert.assertEquals(List.of(110L, 220L, 330L), frames.stream()
                .map(this::frameTiming)
                .map(ReplayTiming::getDurationMs)
                .toList());
        Assert.assertEquals(List.of(
                ReplayTiming.SOURCE_LEDGER,
                ReplayTiming.SOURCE_LEDGER,
                ReplayTiming.SOURCE_LEDGER
        ), frames.stream().map(this::frameTiming).map(ReplayTiming::getSource).toList());
    }

    @Test
    public void shouldMapAgentNamesAndAppendStoppedSummaryFallback() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 12, 0, 0);
        DialogueRunView run = DialogueRunView.builder()
                .requestId("req-replay-001")
                .status(ExecutionLedgerConstants.STATUS_STOPPED)
                .finalSummaryText("已按用户要求停止，并保留当前结论")
                .startedAt(now.minusMinutes(1))
                .finishedAt(now)
                .build();
        LlmInvocationView planningInvocation = LlmInvocationView.builder()
                .invocationSeq(1)
                .agentName("planning")
                .responseText("先拆分执行计划")
                .finishedAt(now.minusSeconds(30))
                .build();
        LlmInvocationView executorInvocation = LlmInvocationView.builder()
                .invocationSeq(2)
                .agentName("executor")
                .responseText("准备执行搜索工具")
                .finishedAt(now.minusSeconds(20))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .run(run)
                .llmInvocations(List.of(planningInvocation, executorInvocation))
                .build());

        Assert.assertEquals(3, frames.size());
        Assert.assertEquals("plan_thought", eventMessageType(frames.get(0)));
        Assert.assertEquals("tool_thought", eventMessageType(frames.get(1)));
        Assert.assertEquals("tool_thought", frameResultMap(frames.get(1)).get("messageType"));
        Assert.assertEquals("result", eventMessageType(frames.get(2)));
        Assert.assertEquals("result", frameResultMap(frames.get(2)).get("messageType"));
        Assert.assertEquals("先拆分执行计划", frameResultMap(frames.get(0)).get("planThought"));
        Assert.assertEquals("准备执行搜索工具", frameResultMap(frames.get(1)).get("toolThought"));
        Assert.assertEquals("已按用户要求停止，并保留当前结论", frameResultMap(frames.get(2)).get("result"));
    }

    @Test
    public void shouldIgnoreInternalToolExtractDuringReplayProjection() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 12, 10, 0);
        LlmInvocationView internalToolExtractInvocation = LlmInvocationView.builder()
                .invocationSeq(1)
                .agentName("executor")
                .callKind(ExecutionLedgerConstants.CALL_KIND_INTERNAL_TOOL_EXTRACT)
                .responseText("extracted page summary")
                .finishedAt(now.minusSeconds(5))
                .build();
        LlmInvocationView executorInvocation = LlmInvocationView.builder()
                .invocationSeq(2)
                .agentName("executor")
                .callKind(ExecutionLedgerConstants.CALL_KIND_ASK)
                .responseText("准备执行搜索工具")
                .finishedAt(now)
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(internalToolExtractInvocation, executorInvocation))
                .build());

        Assert.assertEquals(1, frames.size());
        Assert.assertEquals("tool_thought", eventMessageType(frames.get(0)));
        Assert.assertEquals("tool_thought", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("准备执行搜索工具", frameResultMap(frames.get(0)).get("toolThought"));
    }

    @Test
    public void shouldProjectPlanningToolInvocationAsPlanAndTask() {
        ToolInvocationView planningInvocation = ToolInvocationView.builder()
                .id(10L)
                .toolCallId("tool-call-plan-001")
                .toolName("planning")
                .inputJson("{\"command\":\"create\",\"title\":\"调研计划\",\"steps\":[\"执行顺序1. 信息收集：搜集资料\",\"执行顺序2. 输出总结：整理结论\"]}")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(LocalDateTime.of(2026, 5, 2, 15, 0, 0))
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(planningInvocation))
                .build());

        Assert.assertEquals(2, events.size());
        Assert.assertEquals("plan", events.get(0).getMessageType());
        Assert.assertEquals("调研计划", plainResultMap(events.get(0)).get("title"));
        Assert.assertEquals("task", events.get(1).getMessageType());
        Assert.assertEquals("task", plainResultMap(events.get(1)).get("messageType"));
        Assert.assertEquals("信息收集：搜集资料", plainResultMap(events.get(1)).get("task"));
    }

    @Test
    public void shouldPreferStructuredPlanningOutputOverLegacyInputJson() {
        ToolInvocationView planningInvocation = ToolInvocationView.builder()
                .id(11L)
                .toolCallId("tool-call-plan-002")
                .toolName("planning")
                .inputJson("{\"command\":\"create\",\"title\":\"旧标题\",\"steps\":[\"旧步骤\"]}")
                .structuredOutput(PlanningToolOutput.builder()
                        .command("update")
                        .afterPlan(Plan.builder()
                                .title("重排后的计划")
                                .steps(List.of("步骤一", "新步骤A", "新步骤B"))
                                .stepStatus(List.of("completed", "in_progress", "not_started"))
                                .notes(List.of("已完成", "", ""))
                                .build())
                        .currentStep("新步骤A")
                        .currentStepIndex(1)
                        .autoAdvanced(true)
                        .autoFinished(false)
                        .build())
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(LocalDateTime.of(2026, 5, 2, 15, 10, 0))
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(planningInvocation))
                .build());

        Assert.assertEquals(2, events.size());
        Assert.assertEquals("plan", events.get(0).getMessageType());
        Assert.assertEquals("重排后的计划", plainResultMap(events.get(0)).get("title"));
        Assert.assertEquals("11", String.valueOf(plainResultMap(events.get(0)).get("plannerRoundId")));
        Assert.assertEquals("task", events.get(1).getMessageType());
        Assert.assertEquals("新步骤A", plainResultMap(events.get(1)).get("task"));
        Assert.assertEquals("11", String.valueOf(plainResultMap(events.get(1)).get("plannerRoundId")));
    }

    @Test
    public void shouldNotProjectPhantomTaskWhenPlanningOutputIsAlreadyFinished() {
        ToolInvocationView planningInvocation = ToolInvocationView.builder()
                .id(12L)
                .toolCallId("tool-call-plan-003")
                .toolName("planning")
                .structuredOutput(PlanningToolOutput.builder()
                        .command("mark_step")
                        .afterPlan(Plan.builder()
                                .title("已完成计划")
                                .steps(List.of("步骤一"))
                                .stepStatus(List.of("completed"))
                                .notes(List.of("全部完成"))
                                .build())
                        .currentStep("")
                        .currentStepIndex(null)
                        .autoAdvanced(false)
                        .autoFinished(true)
                        .build())
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(LocalDateTime.of(2026, 5, 2, 15, 20, 0))
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(planningInvocation))
                .build());

        Assert.assertEquals(1, events.size());
        Assert.assertEquals("plan", events.get(0).getMessageType());
        Assert.assertEquals("已完成计划", plainResultMap(events.get(0)).get("title"));
    }

    @Test
    public void shouldIgnoreLegacyInvalidMarkStepIndexDuringFallbackReplay() {
        ToolInvocationView createInvocation = ToolInvocationView.builder()
                .id(13L)
                .toolCallId("tool-call-plan-004")
                .toolName("planning")
                .inputJson("{\"command\":\"create\",\"title\":\"旧计划\",\"steps\":[\"执行顺序1. 第一步\"]}")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(LocalDateTime.of(2026, 5, 2, 15, 30, 0))
                .build();
        ToolInvocationView invalidMarkStepInvocation = ToolInvocationView.builder()
                .id(14L)
                .toolCallId("tool-call-plan-005")
                .toolName("planning")
                .inputJson("{\"command\":\"mark_step\",\"step_index\":1,\"step_status\":\"completed\"}")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finishedAt(LocalDateTime.of(2026, 5, 2, 15, 31, 0))
                .build();

        List<ProjectedReplayEvent> events = replayProjector.projectHistory(ReplayFactBundle.builder()
                .toolInvocations(List.of(createInvocation, invalidMarkStepInvocation))
                .build());

        Assert.assertEquals(4, events.size());
        Assert.assertEquals("plan", events.get(0).getMessageType());
        Assert.assertEquals("task", events.get(1).getMessageType());
        Assert.assertEquals("plan", events.get(2).getMessageType());
        Assert.assertEquals("task", events.get(3).getMessageType());
        Assert.assertEquals("旧计划", plainResultMap(events.get(2)).get("title"));
        Assert.assertEquals("第一步", plainResultMap(events.get(3)).get("task"));
        Assert.assertEquals("13", String.valueOf(plainResultMap(events.get(0)).get("plannerRoundId")));
        Assert.assertEquals("14", String.valueOf(plainResultMap(events.get(2)).get("plannerRoundId")));
    }

    @Test
    public void shouldProjectExecutorNoToolLlmAsTaskSummary() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 16, 0, 0);
        LlmInvocationView executorInvocation = LlmInvocationView.builder()
                .invocationSeq(3)
                .agentName("executor")
                .toolCallCount(0)
                .responseText("本轮任务已完成")
                .finishedAt(now)
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(executorInvocation))
                .build());

        Assert.assertEquals(1, frames.size());
        Assert.assertEquals("task_summary", eventMessageType(frames.get(0)));
        Assert.assertEquals("task_summary", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("本轮任务已完成", frameResultMap(frames.get(0)).get("taskSummary"));
    }

    @Test
    public void shouldInterleaveThoughtAndToolByLlmInvocation() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 17, 0, 0);
        LlmInvocationView firstExecutor = LlmInvocationView.builder()
                .id(101L)
                .invocationSeq(1)
                .agentName("executor")
                .toolCallCount(1)
                .responseText("先搜索第一批资料")
                .startedAt(now.minusSeconds(40))
                .finishedAt(now.minusSeconds(35))
                .build();
        LlmInvocationView secondExecutor = LlmInvocationView.builder()
                .id(102L)
                .invocationSeq(2)
                .agentName("executor")
                .toolCallCount(1)
                .responseText("再读取第二批资料")
                .startedAt(now.minusSeconds(25))
                .finishedAt(now.minusSeconds(20))
                .build();
        ToolInvocationView firstTool = ToolInvocationView.builder()
                .id(201L)
                .llmInvocationId(101L)
                .toolCallId("tool-call-1")
                .toolName("read_tool")
                .inputJson("{\"query\":\"第一批\"}")
                .modelContentJson(ModelContent.text("第一批结果").toJson())
                .startedAt(now.minusSeconds(34))
                .finishedAt(now.minusSeconds(30))
                .build();
        ToolInvocationView secondTool = ToolInvocationView.builder()
                .id(202L)
                .llmInvocationId(102L)
                .toolCallId("tool-call-2")
                .toolName("read_tool")
                .inputJson("{\"query\":\"第二批\"}")
                .modelContentJson(ModelContent.text("第二批结果").toJson())
                .startedAt(now.minusSeconds(19))
                .finishedAt(now.minusSeconds(15))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(firstExecutor, secondExecutor))
                .toolInvocations(List.of(firstTool, secondTool))
                .build());

        Assert.assertEquals(4, frames.size());
        Assert.assertEquals("tool_thought", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(1)).get("messageType"));
        Assert.assertEquals("tool_thought", frameResultMap(frames.get(2)).get("messageType"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(3)).get("messageType"));
        Assert.assertEquals(eventTaskId(frames.get(0)), eventTaskId(frames.get(1)));
        Assert.assertEquals(eventTaskId(frames.get(2)), eventTaskId(frames.get(3)));
        Assert.assertEquals(eventTaskId(frames.get(1)), eventTaskId(frames.get(2)));
    }

    @Test
    public void shouldProjectFoldedSubagentArtifactOnParentToolFrame() {
        ToolInvocationView parentAgentInvocation = ToolInvocationView.builder()
                .id(701L)
                .toolCallId("call-parent-agent")
                .toolName("Agent")
                .modelContentJson(ModelContent.text("子 Agent 已完成").toJson())
                .build();
        ArtifactView foldedArtifact = ArtifactView.builder()
                .toolInvocationId(701L)
                .toolCallId("call-child-write")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .fileName("agent-report.html")
                .storageKey("workspace/agent-report.html")
                .downloadUrl("https://files.test/agent-report.html")
                .previewUrl("https://files.test/agent-report.html")
                .metadataJson("{\"relativePath\":\"async-html/agent-report.html\"}")
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .toolInvocations(List.of(parentAgentInvocation))
                .artifacts(List.of(foldedArtifact))
                .build());

        Assert.assertEquals(1, frames.size());
        Assert.assertEquals(1, frameArtifactRefs(frames.get(0)).size());
        Assert.assertEquals("agent-report.html", frameArtifactRefs(frames.get(0)).get(0).get("fileName"));
        Assert.assertEquals("async-html/agent-report.html",
                frameArtifactRefs(frames.get(0)).get(0).get("relativePath"));
    }

    @Test
    public void shouldShareTaskIdForParallelToolsWithoutProcessText() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 17, 10, 0);
        LlmInvocationView executor = LlmInvocationView.builder()
                .id(111L)
                .invocationSeq(1)
                .agentName("react")
                .toolCallCount(2)
                .responseText("")
                .startedAt(now.minusSeconds(20))
                .finishedAt(now.minusSeconds(15))
                .build();
        ToolInvocationView firstTool = ToolInvocationView.builder()
                .id(211L)
                .llmInvocationId(111L)
                .toolCallId("tool-call-a")
                .toolName("read_tool")
                .inputJson("{\"query\":\"A\"}")
                .modelContentJson(ModelContent.text("A").toJson())
                .startedAt(now.minusSeconds(14))
                .finishedAt(now.minusSeconds(12))
                .build();
        ToolInvocationView secondTool = ToolInvocationView.builder()
                .id(212L)
                .llmInvocationId(111L)
                .toolCallId("tool-call-b")
                .toolName("read_tool")
                .inputJson("{\"query\":\"B\"}")
                .modelContentJson(ModelContent.text("B").toJson())
                .startedAt(now.minusSeconds(11))
                .finishedAt(now.minusSeconds(9))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(executor))
                .toolInvocations(List.of(firstTool, secondTool))
                .build());

        Assert.assertEquals(2, frames.size());
        Assert.assertEquals("tool_result", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(1)).get("messageType"));
        Assert.assertEquals(eventTaskId(frames.get(0)), eventTaskId(frames.get(1)));
    }

    @Test
    public void shouldShareTaskIdWhenOnlyReasoningContentThenTools() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 17, 15, 0);
        LlmInvocationView executor = LlmInvocationView.builder()
                .id(121L)
                .invocationSeq(1)
                .agentName("react")
                .toolCallCount(1)
                .reasoningContent("先读一下文件")
                .responseText("")
                .startedAt(now.minusSeconds(10))
                .finishedAt(now.minusSeconds(8))
                .build();
        ToolInvocationView tool = ToolInvocationView.builder()
                .id(221L)
                .llmInvocationId(121L)
                .toolCallId("tool-call-read")
                .toolName("read_tool")
                .inputJson("{\"path\":\"a.md\"}")
                .modelContentJson(ModelContent.text("ok").toJson())
                .startedAt(now.minusSeconds(7))
                .finishedAt(now.minusSeconds(5))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(executor))
                .toolInvocations(List.of(tool))
                .build());

        Assert.assertEquals(2, frames.size());
        Assert.assertEquals("llm_reasoning", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(1)).get("messageType"));
        Assert.assertEquals(eventTaskId(frames.get(0)), eventTaskId(frames.get(1)));
    }

    @Test
    public void shouldProjectSubAgentThoughtNestedUnderParent() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 17, 40, 0);
        LlmInvocationView parentLlm = LlmInvocationView.builder()
                .id(301L)
                .invocationSeq(1)
                .agentName("react")
                .toolCallCount(1)
                .responseText("派发子智能体调研")
                .startedAt(now.minusSeconds(60))
                .finishedAt(now.minusSeconds(55))
                .build();
        LlmInvocationView subAgentLlm = LlmInvocationView.builder()
                .id(302L)
                .invocationSeq(2)
                .agentName("subagent:Explore")
                .toolCallCount(1)
                .responseText("子智能体内部思考，不应出现在主时间线")
                .startedAt(now.minusSeconds(50))
                .finishedAt(now.minusSeconds(40))
                .build();
        ToolInvocationView parentAgentTool = ToolInvocationView.builder()
                .id(401L)
                .llmInvocationId(301L)
                .toolCallId("parent-agent-call")
                .toolName("Agent")
                .inputJson("{\"subagent_type\":\"Explore\",\"description\":\"scan controllers\"}")
                .modelContentJson(ModelContent.text("status=completed\nagentType=Explore\n\n扫描完成").toJson())
                .startedAt(now.minusSeconds(54))
                .finishedAt(now.minusSeconds(20))
                .build();
        ToolInvocationView nestedTool = ToolInvocationView.builder()
                .id(402L)
                .llmInvocationId(302L)
                .toolCallId("child-grep-call")
                .toolName("workspace_grep")
                .agentName("subagent:Explore")
                .parentToolCallId("parent-agent-call")
                .subAgentId("abc123subagent")
                .subAgentType("Explore")
                .subAgentDescription("scan controllers")
                .inputJson("{\"pattern\":\"Controller\"}")
                .modelContentJson(ModelContent.text("found 3 files").toJson())
                .startedAt(now.minusSeconds(45))
                .finishedAt(now.minusSeconds(35))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(parentLlm, subAgentLlm))
                .toolInvocations(List.of(parentAgentTool, nestedTool))
                .build());

        Assert.assertEquals(4, frames.size());
        Assert.assertEquals("agent_stream", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(1)).get("messageType"));
        Assert.assertEquals("Agent", toolResult(frames.get(1)).get("toolName"));
        // 子 agent 正文仍是 tool_thought：只有 react 主 agent 才走 agent_stream 行模型
        Assert.assertEquals("tool_thought", frameResultMap(frames.get(2)).get("messageType"));
        Assert.assertEquals("子智能体内部思考，不应出现在主时间线", frameResultMap(frames.get(2)).get("toolThought"));
        Assert.assertEquals("parent-agent-call", frameResultMap(frames.get(2)).get("parentToolUseId"));
        Assert.assertEquals("tool_result", frameResultMap(frames.get(3)).get("messageType"));
        Assert.assertEquals("workspace_grep", toolResult(frames.get(3)).get("toolName"));
        Assert.assertEquals("parent-agent-call", frameResultMap(frames.get(3)).get("parentToolUseId"));
        Assert.assertEquals("abc123subagent", frameResultMap(frames.get(3)).get("subAgentId"));
        // 同 task 组才能被前端挂到 Agent.children
        Assert.assertEquals(eventTaskId(frames.get(1)), eventTaskId(frames.get(2)));
        Assert.assertEquals(eventTaskId(frames.get(1)), eventTaskId(frames.get(3)));
    }

    @Test
    public void shouldExposePlannerRoundIdOnPlanningThoughtReplayFrame() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 17, 30, 0);
        LlmInvocationView planningInvocation = LlmInvocationView.builder()
                .id(901L)
                .invocationSeq(1)
                .agentName("planning")
                .responseText("先规划执行路线")
                .finishedAt(now)
                .build();
        ToolInvocationView planningToolInvocation = ToolInvocationView.builder()
                .id(1001L)
                .llmInvocationId(901L)
                .toolCallId("tool-call-plan-round-001")
                .toolName("planning")
                .inputJson("{\"command\":\"create\",\"title\":\"执行路线\",\"steps\":[\"步骤一\"]}")
                .finishedAt(now.plusSeconds(1))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .llmInvocations(List.of(planningInvocation))
                .toolInvocations(List.of(planningToolInvocation))
                .build());

        Assert.assertEquals(3, frames.size());
        Assert.assertEquals("plan_thought", eventMessageType(frames.get(0)));
        Assert.assertEquals("1001", String.valueOf(frameResultMap(frames.get(0)).get("plannerRoundId")));
    }

    @Test
    public void shouldKeepSummaryDelimiterForFrontendFileMatching() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 18, 0, 0);
        DialogueRunView run = DialogueRunView.builder()
                .requestId("req-summary-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .build();
        LlmInvocationView summaryInvocation = LlmInvocationView.builder()
                .id(301L)
                .invocationSeq(3)
                .agentName("summary")
                .responseText("""
                        最终结论已整理完成
                        $$$
                        report.html、checklist.md
                        """)
                .finishedAt(now)
                .build();
        ArtifactView reportArtifact = ArtifactView.builder()
                .toolInvocationId(401L)
                .toolCallId("call-report-001")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .fileName("report.html")
                .storageKey("artifact-report-html")
                .downloadUrl("https://file.example.com/report.html")
                .previewUrl("https://file.example.com/preview/report.html")
                .build();
        ArtifactView checklistArtifact = ArtifactView.builder()
                .toolInvocationId(402L)
                .toolCallId("call-check-001")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .fileName("checklist.md")
                .storageKey("artifact-checklist-md")
                .downloadUrl("https://file.example.com/checklist.md")
                .previewUrl("https://file.example.com/preview/checklist.md")
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .run(run)
                .llmInvocations(List.of(summaryInvocation))
                .artifacts(List.of(reportArtifact, checklistArtifact))
                .build());

        Assert.assertEquals(1, frames.size());
        Assert.assertEquals("result", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertTrue(String.valueOf(frameResultMap(frames.get(0)).get("result")).contains("$$$"));
        Assert.assertTrue(String.valueOf(frameResultMap(frames.get(0)).get("result")).contains("report.html"));
        Assert.assertEquals(List.of("report.html", "checklist.md"), frameResultMap(frames.get(0)).get("artifactKeys"));
        Assert.assertTrue(frameFileList(frames.get(0)).isEmpty());
        Assert.assertTrue(frameArtifactRefs(frames.get(0)).isEmpty());
    }

    @Test
    public void nestedSubAgentResultMustNotSuppressMainRunSummary() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 20, 10, 0);
        DialogueRunView run = DialogueRunView.builder()
                .requestId("req-nested-result-summary")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("主 Agent 最终结论")
                .startedAt(now.minusMinutes(3))
                .finishedAt(now)
                .build();
        LlmInvocationView subagentLlm = LlmInvocationView.builder()
                .id(701L)
                .agentName("subagent:Explore")
                .responseText("子 Agent 内部终答")
                .toolCallCount(0)
                .startedAt(now.minusMinutes(2))
                .finishedAt(now.minusMinutes(1))
                .build();
        ToolInvocationView nestedTool = ToolInvocationView.builder()
                .id(702L)
                .llmInvocationId(701L)
                .toolCallId("child-tool-1")
                .toolName("workspace_grep")
                .parentToolCallId("parent-agent-call")
                .subAgentType("Explore")
                .subAgentId("abc123subagent")
                .modelContentJson(ModelContent.text("matched").toJson())
                .startedAt(now.minusMinutes(2))
                .finishedAt(now.minusMinutes(1))
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .run(run)
                .llmInvocations(List.of(subagentLlm))
                .toolInvocations(List.of(nestedTool))
                .build());

        boolean hasMainSummary = frames.stream().anyMatch(frame ->
                "主 Agent 最终结论".equals(frameResultMap(frame).get("result")));
        Assert.assertTrue(hasMainSummary);
        boolean hasNestedResult = frames.stream().anyMatch(frame ->
                "result".equals(frameResultMap(frame).get("messageType"))
                        && "parent-agent-call".equals(frameResultMap(frame).get("parentToolUseId")));
        Assert.assertTrue(hasNestedResult);
    }

    @Test
    public void shouldKeepRunSummaryFallbackDelimiterForFrontendFileMatching() {
        LocalDateTime now = LocalDateTime.of(2026, 5, 2, 19, 0, 0);
        DialogueRunView run = DialogueRunView.builder()
                .requestId("req-summary-fallback-001")
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("""
                        请优先查看生成结果
                        $$$
                        result.md
                        """)
                .startedAt(now.minusMinutes(2))
                .finishedAt(now)
                .build();
        ArtifactView resultArtifact = ArtifactView.builder()
                .toolInvocationId(501L)
                .toolCallId("call-report-002")
                .artifactRole(ExecutionLedgerConstants.ARTIFACT_ROLE_OUTPUT)
                .visibility(ExecutionLedgerConstants.VISIBILITY_VISIBLE)
                .fileName("result.md")
                .storageKey("artifact-result-md")
                .downloadUrl("https://file.example.com/result.md")
                .previewUrl("https://file.example.com/preview/result.md")
                .build();

        List<AgentStreamResult> frames = replayProjector.projectHistoryFrames(ReplayFactBundle.builder()
                .run(run)
                .artifacts(List.of(resultArtifact))
                .build());

        Assert.assertEquals(1, frames.size());
        Assert.assertEquals("result", frameResultMap(frames.get(0)).get("messageType"));
        Assert.assertTrue(String.valueOf(frameResultMap(frames.get(0)).get("result")).contains("$$$"));
        Assert.assertTrue(String.valueOf(frameResultMap(frames.get(0)).get("result")).contains("result.md"));
        Assert.assertEquals(List.of("result.md"), frameResultMap(frames.get(0)).get("artifactKeys"));
        Assert.assertTrue(frameFileList(frames.get(0)).isEmpty());
        Assert.assertTrue(frameArtifactRefs(frames.get(0)).isEmpty());
    }

    @SuppressWarnings("unchecked")
    private String outerMessageType(ProjectedReplayEvent event) {
        return String.valueOf(((Map<String, Object>) event.getResultMap()).get("messageType"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> nestedResultMap(ProjectedReplayEvent event) {
        return (Map<String, Object>) event.getResultMap();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> plainResultMap(ProjectedReplayEvent event) {
        return (Map<String, Object>) event.getResultMap();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toolResult(ProjectedReplayEvent event) {
        return (Map<String, Object>) ((Map<String, Object>) event.getResultMap()).get("toolResult");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> toolResult(AgentStreamResult frame) {
        Object value = frameResultMap(frame).get("toolResult");
        return value instanceof Map<?, ?> ? (Map<String, Object>) value : Map.of();
    }

    private ReplayTiming frameTiming(AgentStreamResult frame) {
        Object value = ((Map<String, Object>) frame.getEventData().get("eventData")).get("timing");
        Assert.assertTrue(value instanceof ReplayTiming);
        return (ReplayTiming) value;
    }

    private ToolInvocationView concurrentTool(Long id,
                                              int dispatchIndex,
                                              String toolCallId,
                                              LocalDateTime startedAt,
                                              long durationMs) {
        return ToolInvocationView.builder()
                .id(id)
                .dispatchIndex(dispatchIndex)
                .toolCallId(toolCallId)
                .toolName("read_tool")
                .modelContentJson(ModelContent.text(toolCallId).toJson())
                .startedAt(startedAt)
                .finishedAt(startedAt.plusNanos(durationMs * 1_000_000L))
                .durationMs(durationMs)
                .build();
    }

    @SuppressWarnings("unchecked")
    private String eventMessageType(AgentStreamResult frame) {
        return String.valueOf(((Map<String, Object>) frame.getEventData().get("eventData")).get("messageType"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> frameResultMap(AgentStreamResult frame) {
        return (Map<String, Object>) frame.getEventData().get("eventData");
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> frameFileList(AgentStreamResult frame) {
        Object fileList = frameResultMap(frame).get("fileList");
        return fileList instanceof List<?> ? (List<Map<String, Object>>) fileList : List.of();
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> frameArtifactRefs(AgentStreamResult frame) {
        Object artifactRefs = ((Map<String, Object>) frame.getEventData().get("eventData")).get("artifactRefs");
        return artifactRefs instanceof List<?> ? (List<Map<String, Object>>) artifactRefs : List.of();
    }

    @SuppressWarnings("unchecked")
    private String eventTaskId(AgentStreamResult frame) {
        return String.valueOf(((Map<String, Object>) frame.getEventData().get("eventData")).get("taskId"));
    }

}
