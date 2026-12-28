package org.wwz.ai.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tasklist.SessionBackgroundTaskHub;
import org.wwz.ai.domain.agent.runtime.tasklist.StreamSettlePolicy;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;

import java.util.List;
import java.util.Map;

public class AgentRunStopApplicationServiceTest {

    @Test
    public void ledgerFailureMustNotSkipStreamCompletion() {
        boolean previousDefer = StreamSettlePolicy.deferBackgroundSettle();
        StreamSettlePolicy.setDeferBackgroundSettle(false);
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-ledger", "sess-stop-ledger", "user-1");
            AgentContext context = AgentContext.builder()
                    .requestId("req-stop-ledger")
                    .sessionId("sess-stop-ledger")
                    .userId("user-1")
                    .executionRecorder(new ThrowingRecorder())
                    .build();
            context.activateLedgerRun(9L, "req-stop-ledger");
            run.setAgentContext(context);
            RecordingStream stream = new RecordingStream();
            run.setStream(stream);

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-stop-ledger", "req-stop-ledger");

            Assert.assertEquals(Boolean.TRUE, result.get("stopped"));
            Assert.assertTrue("ledger 写失败仍必须关闭 run 的输出流", stream.completed);
            Assert.assertTrue("run 的内存终态仍应收口", context.control().isTurnClosed());
        } finally {
            launchGate.shutdown();
            StreamSettlePolicy.setDeferBackgroundSettle(previousDefer);
        }
    }

    @Test
    public void stopChildCancelsOnlyThatChildRun() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun parent = registry.begin(
                    "req-parent", "sess-parent", "user-1");
            parent.setAgentContext(AgentContext.builder()
                    .requestId("req-parent")
                    .sessionId("sess-parent")
                    .userId("user-1")
                    .build());
            ActiveAgentRunRegistry.ActiveRun child = registry.begin(
                    "req-child", "sub_child", "user-1");
            AgentContext childContext = AgentContext.builder()
                    .requestId("req-child")
                    .sessionId("sub_child")
                    .userId("user-1")
                    .build();
            childContext.setTreeIdentity("sess-parent", 1, null, null);
            child.setAgentContext(childContext);

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stopChild("sess-parent", "sub_child", "req-child", "child");

            Assert.assertEquals(Boolean.TRUE, result.get("stopped"));
            Assert.assertTrue("子 run 取消令牌必须被置位",
                    child.getCancellation().isCancelled());
            Assert.assertFalse("父 run 不得被连带取消",
                    parent.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopChildRejectsChildFromAnotherTree() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun child = registry.begin(
                    "req-foreign-child", "sub_foreign", "user-2");
            AgentContext childContext = AgentContext.builder()
                    .requestId("req-foreign-child")
                    .sessionId("sub_foreign")
                    .userId("user-2")
                    .build();
            childContext.setTreeIdentity("sess-other", 1, null, null);
            child.setAgentContext(childContext);

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stopChild("sess-parent", "sub_foreign", "req-foreign-child", "foreign");

            Assert.assertEquals(Boolean.FALSE, result.get("stopped"));
            Assert.assertFalse(child.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void userStopClosesStreamEvenWhenBackgroundTaskRunning() {
        // deferBackgroundSettle 只管正常完成留流；用户 stop 必须无条件关流，
        // 不能被 backgroundRunning 挡住（shell 孤儿 run 停止无效的根因之一）。
        boolean previousDefer = StreamSettlePolicy.deferBackgroundSettle();
        StreamSettlePolicy.setDeferBackgroundSettle(true);
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        String sessionId = "sess-stop-bg";
        String requestId = "req-stop-bg";
        try {
            SessionBackgroundTaskHub.evict(sessionId);
            SessionBackgroundTaskHub.getOrCreate(sessionId, requestId, null)
                    .registerShellSession("sh_bg", "sleep 60", sessionId, requestId, null, sessionId, sessionId, 0);
            Assert.assertTrue(SessionBackgroundTaskHub.hasRunning(sessionId, requestId));
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    requestId, sessionId, "user-1");
            AgentContext context = AgentContext.builder()
                    .requestId(requestId)
                    .sessionId(sessionId)
                    .userId("user-1")
                    .build();
            run.setAgentContext(context);
            RecordingStream stream = new RecordingStream();
            run.setStream(stream);

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stop(sessionId, requestId);

            Assert.assertEquals(Boolean.TRUE, result.get("stopped"));
            Assert.assertTrue("后台任务在飞时用户停止也必须关流", stream.completed);
        } finally {
            SessionBackgroundTaskHub.evict(sessionId);
            launchGate.shutdown();
            StreamSettlePolicy.setDeferBackgroundSettle(previousDefer);
        }
    }

    @Test
    public void alreadyNotifiedStopDoesNotSendDuplicateResult() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-notified", "sess-stop-notified", "user-1");
            RecordingPrinter printer = new RecordingPrinter();
            AgentContext context = AgentContext.builder()
                    .requestId("req-stop-notified")
                    .sessionId("sess-stop-notified")
                    .userId("user-1")
                    .printer(printer)
                    .build();
            context.markStopNotified();
            run.setAgentContext(context);

            new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-stop-notified", "req-stop-notified");

            Assert.assertEquals(0, printer.resultCount);
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopPersistsStoppedAnswerSoRefreshKeepsSameConclusion() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-summary", "sess-stop-summary", "user-1");
            CapturingRecorder recorder = new CapturingRecorder();
            AgentContext context = AgentContext.builder()
                    .requestId("req-stop-summary")
                    .sessionId("sess-stop-summary")
                    .userId("user-1")
                    .executionRecorder(recorder)
                    .build();
            context.activateLedgerRun(11L, "req-stop-summary");
            run.setAgentContext(context);

            new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-stop-summary", "req-stop-summary");

            Assert.assertNotNull("停止必须写账本终态", recorder.finishRecord);
            Assert.assertEquals(ExecutionLedgerConstants.STATUS_STOPPED,
                    recorder.finishRecord.getStatus().intValue());
            Assert.assertEquals(ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER,
                    recorder.finishRecord.getFinalSummaryText());
            Assert.assertEquals("USER_STOP", recorder.finishRecord.getErrorCode());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopResultCarriesExplicitStoppedRunStatus() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-status", "sess-stop-status", "user-1");
            RecordingPrinter printer = new RecordingPrinter();
            AgentContext context = AgentContext.builder()
                    .requestId("req-stop-status")
                    .sessionId("sess-stop-status")
                    .userId("user-1")
                    .printer(printer)
                    .build();
            run.setAgentContext(context);

            new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-stop-status", "req-stop-status");

            Assert.assertEquals("stopped", printer.resultRunStatus);
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopBeforeContextSettlesLedgerAndRefreshesProjection() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-early", "sess-stop-early", "user-1");
            RecordingStream stream = new RecordingStream();
            run.setStream(stream);
            CapturingRecorder recorder = new CapturingRecorder();
            IExecutionLedgerReadRepository ledger =
                    Mockito.mock(IExecutionLedgerReadRepository.class);
            Mockito.when(ledger.queryRunByRequestId("req-stop-early"))
                    .thenReturn(DialogueRun.builder()
                            .id(21L)
                            .status(ExecutionLedgerConstants.STATUS_RUNNING)
                            .build());
            SessionProjectionService projection =
                    Mockito.mock(SessionProjectionService.class);

            new AgentRunStopApplicationService(
                    registry, launchGate, recorder, ledger, projection)
                    .stop("sess-stop-early", "req-stop-early");

            Assert.assertNotNull(recorder.finishRecord);
            Assert.assertEquals(ExecutionLedgerConstants.STATUS_STOPPED,
                    recorder.finishRecord.getStatus().intValue());
            Mockito.verify(projection).resync("sess-stop-early");
            Assert.assertTrue("账本已收口时可以安全关闭输出流", stream.completed);
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopBeforeLedgerRowKeepsStreamForRunLoopToSettle() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun run = registry.begin(
                    "req-stop-before-ledger", "sess-stop-before-ledger", "user-1");
            RecordingStream stream = new RecordingStream();
            run.setStream(stream);
            IExecutionLedgerReadRepository ledger =
                    Mockito.mock(IExecutionLedgerReadRepository.class);
            Mockito.when(ledger.queryRunByRequestId("req-stop-before-ledger"))
                    .thenReturn(null);

            new AgentRunStopApplicationService(
                    registry,
                    launchGate,
                    new CapturingRecorder(),
                    ledger,
                    Mockito.mock(SessionProjectionService.class))
                    .stop("sess-stop-before-ledger", "req-stop-before-ledger");

            Assert.assertFalse(
                    "账本行还没创建时不能提前断流，否则 run 循环的停止结果无处可发",
                    stream.completed);
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopWithoutActiveRunSettlesRunningLedgerOrphan() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            CapturingRecorder recorder = new CapturingRecorder();
            IExecutionLedgerReadRepository ledger =
                    Mockito.mock(IExecutionLedgerReadRepository.class);
            Mockito.when(ledger.queryRunByRequestId("req-orphan-running"))
                    .thenReturn(DialogueRun.builder()
                            .id(31L)
                            .status(ExecutionLedgerConstants.STATUS_RUNNING)
                            .build());
            SessionProjectionService projection =
                    Mockito.mock(SessionProjectionService.class);

            Map<String, Object> result = new AgentRunStopApplicationService(
                    registry, launchGate, recorder, ledger, projection)
                    .stop("sess-orphan-running", "req-orphan-running");

            Assert.assertEquals(Boolean.TRUE, result.get("stopped"));
            Assert.assertNotNull("内存无执行体时也必须按账本补停止", recorder.finishRecord);
            Assert.assertEquals(ExecutionLedgerConstants.STATUS_STOPPED,
                    recorder.finishRecord.getStatus().intValue());
            Assert.assertEquals("USER_STOP", recorder.finishRecord.getErrorCode());
            Mockito.verify(projection).resync("sess-orphan-running");
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopWithoutActiveRunKeepsAlreadyTerminalLedgerStatus() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            CapturingRecorder recorder = new CapturingRecorder();
            IExecutionLedgerReadRepository ledger =
                    Mockito.mock(IExecutionLedgerReadRepository.class);
            Mockito.when(ledger.queryRunByRequestId("req-orphan-terminal"))
                    .thenReturn(DialogueRun.builder()
                            .id(32L)
                            .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                            .build());
            SessionProjectionService projection =
                    Mockito.mock(SessionProjectionService.class);

            Map<String, Object> result = new AgentRunStopApplicationService(
                    registry, launchGate, recorder, ledger, projection)
                    .stop("sess-orphan-terminal", "req-orphan-terminal");

            Assert.assertEquals(Boolean.TRUE, result.get("stopped"));
            Assert.assertNull("已终态不能被 stop 覆盖", recorder.finishRecord);
            Mockito.verify(projection).resync("sess-orphan-terminal");
        } finally {
            launchGate.shutdown();
        }
    }


    @Test
    public void lateStopWithExpectedForegroundDoesNotKillNewRun() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            registry.begin("req-old", "sess-late", "user-1");
            registry.end("req-old");
            ActiveAgentRunRegistry.ActiveRun current =
                    registry.begin("req-new", "sess-late", "user-1");

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-late", "req-old", "req-old");

            Assert.assertEquals(Boolean.FALSE, result.get("stopped"));
            Assert.assertEquals("stale", result.get("status"));
            Assert.assertEquals("foreground_changed", result.get("reasonCode"));
            Assert.assertEquals("req-new", result.get("activeRequestId"));
            Assert.assertFalse("迟到 stop 不得误杀新一轮",
                    current.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void lateStopReResolvedToNewRunStillStaleWhenExpectedIsOld() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun current =
                    registry.begin("req-new", "sess-reresolved", "user-1");

            // 迟到请求的目标被重新解析成新一轮编号，但期望前台仍是旧轮。
            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-reresolved", "req-new", "req-old");

            Assert.assertEquals(Boolean.FALSE, result.get("stopped"));
            Assert.assertEquals("stale", result.get("status"));
            Assert.assertFalse(current.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopForFinishedRunWhileNewRunActiveIsStaleWithoutExpected() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            ActiveAgentRunRegistry.ActiveRun current =
                    registry.begin("req-new", "sess-legacy-late", "user-1");

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stop("sess-legacy-late", "req-old");

            Assert.assertEquals(Boolean.FALSE, result.get("stopped"));
            Assert.assertEquals("stale", result.get("status"));
            Assert.assertEquals("foreground_changed", result.get("reasonCode"));
            Assert.assertFalse(current.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void duplicateStopIsNoopAlreadyStopped() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            registry.begin("req-dup-stop", "sess-dup-stop", "user-1");
            AgentRunStopApplicationService service =
                    new AgentRunStopApplicationService(registry, launchGate);

            Map<String, Object> first = service.stop("sess-dup-stop", "req-dup-stop", "req-dup-stop");
            Map<String, Object> second = service.stop("sess-dup-stop", "req-dup-stop", "req-dup-stop");

            Assert.assertEquals("accepted", first.get("status"));
            Assert.assertEquals(Boolean.TRUE, second.get("stopped"));
            Assert.assertEquals("noop", second.get("status"));
            Assert.assertEquals("already_stopped", second.get("reasonCode"));
        } finally {
            launchGate.shutdown();
        }
    }

    @Test
    public void stopChildResolvedToNewerChildRunIsStale() {
        AgentRunLaunchGate launchGate = new AgentRunLaunchGate(0);
        try {
            ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
            registry.begin("req-parent", "sess-parent-stale", "user-1");
            ActiveAgentRunRegistry.ActiveRun child =
                    registry.begin("req-child-new", "sub_child_stale", "user-1");
            AgentContext childContext = AgentContext.builder()
                    .requestId("req-child-new")
                    .sessionId("sub_child_stale")
                    .userId("user-1")
                    .build();
            childContext.setTreeIdentity("sess-parent-stale", 1, null, null);
            child.setAgentContext(childContext);

            Map<String, Object> result = new AgentRunStopApplicationService(registry, launchGate)
                    .stopChild("sess-parent-stale", "sub_child_stale", null, "child",
                            "req-child-old");

            Assert.assertEquals(Boolean.FALSE, result.get("stopped"));
            Assert.assertEquals("stale", result.get("status"));
            Assert.assertEquals("foreground_changed", result.get("reasonCode"));
            Assert.assertFalse("同会话新一轮子 run 不得被迟到 stop-child 误杀",
                    child.getCancellation().isCancelled());
        } finally {
            launchGate.shutdown();
        }
    }

    private static final class RecordingPrinter implements Printer {
        private int resultCount;
        private String resultRunStatus;

        @Override
        public void send(String messageId, String messageType, Object message,
                         String digitalEmployee, Boolean isFinal) {
            if ("result".equals(messageType)) {
                resultCount++;
            }
        }

        @Override
        public void send(String messageId, String messageType, Object message,
                         Map<String, Object> extraResultMap, String digitalEmployee,
                         Boolean isFinal) {
            if ("result".equals(messageType)) {
                resultCount++;
                resultRunStatus = extraResultMap == null
                        ? null
                        : String.valueOf(extraResultMap.get("runStatus"));
            }
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(org.wwz.ai.domain.agent.runtime.enums.AgentType agentType) {
        }
    }

    private static final class RecordingStream implements AgentMessageStream {
        private boolean completed;

        @Override
        public void send(Object payload) {
        }

        @Override
        public void complete() {
            completed = true;
        }

        @Override
        public void completeWithError(Throwable throwable) {
            completed = true;
        }

        @Override
        public void onAbort(Runnable abortHandler) {
        }

        @Override
        public boolean isAborted() {
            return false;
        }
    }

    private static class ThrowingRecorder implements AgentExecutionRecorder {
        @Override
        public Long createRun(DialogueRunStartRecord record) {
            return null;
        }

        @Override
        public DialogueRun queryRunById(Long runId) {
            return null;
        }

        @Override
        public void finishRun(DialogueRunFinishRecord record) {
            throw new IllegalStateException("ledger unavailable");
        }

        @Override
        public Long createLlmInvocation(LlmInvocationStartRecord record) {
            return null;
        }

        @Override
        public void finishLlmInvocation(LlmInvocationFinishRecord record) {
        }

        @Override
        public Map<String, Long> createToolInvocations(ToolInvocationBatchStartRecord record) {
            return Map.of();
        }

        @Override
        public Map<String, Long> createToolInvocationsWithoutTimeline(ToolInvocationBatchStartRecord record) {
            return Map.of();
        }

        @Override
        public void finishToolInvocation(ToolInvocationFinishRecord record) {
        }

        @Override
        public void finishToolInvocationWithoutTimeline(ToolInvocationFinishRecord record) {
        }

        @Override
        public void finishLlmInvocationWithoutTimeline(LlmInvocationFinishRecord record) {
        }

        @Override
        public void finishRunWithoutTimeline(DialogueRunFinishRecord record) {
        }

        @Override
        public void recordArtifacts(List<ArtifactRecordCommand> records) {
        }

        @Override
        public void recordArtifactsOrThrow(List<ArtifactRecordCommand> records) {
        }
    }

    private static final class CapturingRecorder extends ThrowingRecorder {
        private DialogueRunFinishRecord finishRecord;

        @Override
        public void finishRun(DialogueRunFinishRecord record) {
            finishRecord = record;
        }
    }
}
