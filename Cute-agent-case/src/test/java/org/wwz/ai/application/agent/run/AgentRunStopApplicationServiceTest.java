package org.wwz.ai.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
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

    private static final class RecordingPrinter implements Printer {
        private int resultCount;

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
