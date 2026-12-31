package org.wwz.ai.test.domain.execute;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.ArtifactRecordCommand;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationBatchStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ltm.LtmTurnSyncSupport;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.ReActAgent;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.cancel.RunControl;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.service.execute.support.ReactTurnCloseSupport;
import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * React / PlanSolve 成功轮的收口顺序。
 * <p>
 * closeSuccessfulTurn 是成功轮的必经之路：发 result 事件、结束 ledger run、
 * 投影 context chain、同步 LTM、落 workspace read-state。任何一步顺序错乱
 * 都会造成前端拿不到终答或下一轮上下文缺失，但它此前零测试覆盖。
 */
public class ReactTurnCloseSupportTest {

    @Test
    public void sendsResultEventWithTaskSummaryAndArtifactPayload() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);

        new ReactTurnCloseSupport().closeSuccessfulTurn(
                context, null, "任务完成：已生成报告", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertEquals("result", printer.messageType);
        Map<String, Object> payload = (Map<String, Object>) printer.message;
        Assert.assertEquals("任务完成：已生成报告", payload.get("taskSummary"));
        // 终答 payload 只带 taskSummary 与点名 keys，不附 fileList
        Assert.assertFalse(payload.containsKey("fileList"));
    }

    @Test
    public void finishesLedgerRunAsSuccessWithSummary() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);
        context.activateLedgerRun(77L, "req-close-1");

        new ReactTurnCloseSupport().closeSuccessfulTurn(
                context, null, "已完成", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertTrue("收口必须结束 ledger run", context.isTurnClosed());
    }

    @Test
    public void blankFinalAnswerIsNormalizedToEmptyString() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);

        new ReactTurnCloseSupport().closeSuccessfulTurn(context, null, null, ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Map<String, Object> payload = (Map<String, Object>) printer.message;
        Assert.assertNotNull(payload);
        Assert.assertEquals("", payload.get("taskSummary"));
    }

    @Test
    public void nullAgentContextFailsFast() {
        try {
            new ReactTurnCloseSupport().closeSuccessfulTurn(
                    null, null, "x", ExecutionLedgerConstants.ENTRY_AGENT_REACT);
            Assert.fail("agentContext 为 null 必须立即失败，不能静默跳过收口");
        } catch (IllegalStateException expected) {
            // 期望：收口缺上下文是编程错误
        }
    }

    @Test
    public void persistsContextChainWhenExecutorPresent() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);
        context.activateLedgerRun(88L, "req-close-1");
        RecordingContextChainService memory = new RecordingContextChainService();
        ReactTurnCloseSupport support = supportWith(memory);

        StubExecutor executor = new StubExecutor();
        executor.getMemory().addMessage(Message.userMessage("问题", null));

        support.closeSuccessfulTurn(context, executor, "答复", ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE);

        Assert.assertEquals(1, memory.persistedScopes.size());
        Assert.assertEquals("req-close-1", memory.persistedScopes.get(0)[1]);
        Assert.assertEquals(ExecutionLedgerConstants.ENTRY_AGENT_PLAN_SOLVE, memory.persistedScopes.get(0)[3]);
    }

    @Test
    public void skipsContextChainWhenExecutorAbsent() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);
        RecordingContextChainService memory = new RecordingContextChainService();
        ReactTurnCloseSupport support = supportWith(memory);

        support.closeSuccessfulTurn(context, null, "答复", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertTrue("无 executor 时不得写空 delta", memory.persistedScopes.isEmpty());
    }

    @Test
    public void ltmSyncToleratesMissingRuntimeDependencies() {
        // LTM 同步失败不应阻断收口：result 与 ledger 终态已经发出
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = AgentContext.builder()
                .requestId("req-close-3")
                .sessionId("session-close-3")
                .printer(printer)
                .build();
        new ReactTurnCloseSupport().closeSuccessfulTurn(
                context, new StubExecutor(), "答复", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertEquals("result", printer.messageType);
        Assert.assertTrue(context.isTurnClosed());
    }

    @Test
    public void finishesLedgerRunBeforePersistingContextChain() {
        // 顺序很重要：finishRun 先落 run 终态，context chain 再作为下一轮 prompt 投影。
        // 反过来会让 delta 挂在尚未结束的 run 上，下一轮 hydrate 读到半轮上下文。
        RecordingContextChainService memory = new RecordingContextChainService();
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);
        context.activateLedgerRun(99L, "req-close-1");
        memory.observe(context);
        ReactTurnCloseSupport support = new ReactTurnCloseSupport();
        org.springframework.test.util.ReflectionTestUtils.setField(
                support, "sessionContextChainService", memory);

        StubExecutor executor = new StubExecutor();
        executor.getMemory().addMessage(Message.userMessage("问题", null));
        support.closeSuccessfulTurn(context, executor, "答复", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertEquals(1, memory.turnClosedAtPersist.size());
        Assert.assertTrue("persistContextChain 必须发生在 finishRun 之后",
                memory.turnClosedAtPersist.get(0));
    }

    @Test
    public void inboxAckFailureDoesNotFailSuccessfulTurnAndStillMarksNotifications() {
        RecordingPrinter printer = new RecordingPrinter();
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        Mockito.when(inbox.ackDelivered(
                Mockito.anyString(), Mockito.anyCollection(), Mockito.anyString()))
                .thenThrow(new IllegalStateException("db down"));
        AgentContext context = AgentContext.builder()
                .requestId("req-close-ack")
                .sessionId("session-close-ack")
                .printer(printer)
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .sessionInboxPort(inbox)
                        .build())
                .build();
        context.control().addConsumedInboxItemIds(Set.of(1L));
        RuntimeBackgroundTask task = context.requireBackgroundTasks()
                .registerLocalAgent("后台任务", "general-purpose", "scan");
        context.control().addConsumedBackgroundNotifications(Set.of(task.getId()));

        RecordingContextChainService memory = new RecordingContextChainService();
        ReactTurnCloseSupport support = supportWith(memory);
        StubExecutor executor = new StubExecutor();
        executor.getMemory().addMessage(Message.userMessage("问题", null));

        support.closeSuccessfulTurn(context, executor, "答复", ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Assert.assertEquals("result", printer.messageType);
        Assert.assertTrue(context.isTurnClosed());
        Assert.assertTrue(task.getNotified());
        Mockito.verify(inbox).releaseClaimsForRetry(
                "session-close-ack", "req-close-ack", Set.of(1L),
                "INBOX_ACK_INCOMPLETE", "Inbox 消息 ACK 不完整，等待重试");
    }

    @Test
    public void memoryPersistFailureReleasesClaimedInboxItemsForRetry() {
        RecordingPrinter printer = new RecordingPrinter();
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        AgentContext context = AgentContext.builder()
                .requestId("req-close-persist-failed")
                .sessionId("session-close-persist-failed")
                .printer(printer)
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .sessionInboxPort(inbox)
                        .build())
                .claimedInboxItems(List.of(org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem.builder()
                        .id(9L)
                        .kind(org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem.KIND_USER_MESSAGE)
                        .build()))
                .build();
        context.control().markInboxItemClaimed(9L);
        RecordingContextChainService memory = new RecordingContextChainService();
        memory.persistResult = false;
        ReactTurnCloseSupport support = supportWith(memory);

        support.closeSuccessfulTurn(context, new StubExecutor(), "答复",
                ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        Mockito.verify(inbox).releaseClaimsForRetry(
                "session-close-persist-failed", "req-close-persist-failed", Set.of(9L),
                "CONTEXT_CHAIN_PERSIST_FAILED", "上下文链落库失败，Inbox 消息未投递");
        Mockito.verify(inbox, Mockito.never()).ackDelivered(
                Mockito.anyString(), Mockito.anyCollection(), Mockito.anyString());
    }

    @Test
    public void failedTurnReleasesClaimsWithoutAckingThem() {
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        AgentContext context = AgentContext.builder()
                .requestId("req-close-failed")
                .sessionId("session-close-failed")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .sessionInboxPort(inbox)
                        .build())
                .build();
        context.control().markInboxItemClaimed(11L);

        new ReactTurnCloseSupport().closeFailedTurn(
                context, "执行失败", "TEST_FAILED", "测试错误");

        Mockito.verify(inbox).releaseClaimsForRetry(
                "session-close-failed", "req-close-failed", Set.of(11L),
                "TEST_FAILED", "测试错误");
        Mockito.verify(inbox, Mockito.never()).ackDelivered(
                Mockito.anyString(), Mockito.anyCollection(), Mockito.anyString());
    }

    @Test
    public void failedTurnPublishesTerminalFailureFrame() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentContext context = contextWith(printer);

        new ReactTurnCloseSupport().closeFailedTurn(
                context, "大模型请求失败，请稍后重试", "LLM_THINK_FAILED", "provider detail");

        Assert.assertEquals("result", printer.messageType);
        Assert.assertTrue(printer.message instanceof Map<?, ?>);
        Map<?, ?> payload = (Map<?, ?>) printer.message;
        Assert.assertEquals("failed", payload.get("status"));
        Assert.assertEquals("LLM_THINK_FAILED", payload.get("errorCode"));
        Assert.assertEquals("provider detail", payload.get("errorMsg"));
    }

    @Test
    public void cancelledSuccessCloseWritesStoppedAndNeverSuccessFallback() {
        RecordingPrinter printer = new RecordingPrinter();
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        RunCancellation cancellation = new RunCancellation();
        cancellation.cancel(RunCancellation.REASON_USER_STOP);
        AgentContext context = AgentContext.builder()
                .requestId("req-stop-1")
                .sessionId("session-stop-1")
                .printer(printer)
                .executionRecorder(recorder)
                .control(new RunControl().withCancellation(cancellation))
                .build();
        context.activateLedgerRun(77L, "req-stop-1");

        new ReactTurnCloseSupport().closeSuccessfulTurn(
                context,
                null,
                "任务已执行完成，但未能生成面向用户的最终说明。",
                ExecutionLedgerConstants.ENTRY_AGENT_REACT);

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        Mockito.verify(recorder).finishRun(captor.capture());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_STOPPED),
                captor.getValue().getStatus());
        Assert.assertEquals(ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER,
                captor.getValue().getFinalSummaryText());
        Assert.assertEquals(ReactTurnCloseSupport.STOPPED_USER_FACING_ANSWER,
                printer.message);
        Assert.assertTrue(context.isStopNotified());
    }

    // ---------- fixtures ----------

    private static ReactTurnCloseSupport supportWith(SessionContextChainService memory) {
        ReactTurnCloseSupport support = new ReactTurnCloseSupport();
        org.springframework.test.util.ReflectionTestUtils.setField(
                support, "sessionContextChainService", memory);
        return support;
    }

    private static AgentContext contextWith(Printer printer) {
        return AgentContext.builder()
                .requestId("req-close-1")
                .sessionId("session-close-1")
                .userId("user-1")
                .query("q")
                .printer(printer)
                .build();
    }

    private static final class RecordingPrinter implements Printer {
        private String messageType;
        private Object message;
        private Map<String, Object> extraResultMap;

        @Override
        public void send(String messageId, String messageType, Object message,
                         String digitalEmployee, Boolean isFinal) {
            this.messageType = messageType;
            this.message = message;
        }

        @Override
        public void send(String messageId, String messageType, Object message,
                         Map<String, Object> extraResultMap, String digitalEmployee,
                         Boolean isFinal) {
            this.messageType = messageType;
            this.message = message;
            this.extraResultMap = extraResultMap;
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(org.wwz.ai.domain.agent.runtime.enums.AgentType agentType) {
        }
    }

    /** 只提供 closeSuccessfulTurn 用到的东西：memory delta 与类型身份。 */
    private static final class StubExecutor extends ReActAgent {
        private StubExecutor() {
        }

        @Override
        public boolean think() {
            return false;
        }

        @Override
        public String act() {
            return "";
        }
    }

    private static final class RecordingContextChainService implements SessionContextChainService {
        private final List<Object[]> persistedScopes = new ArrayList<>();
        private final List<Boolean> turnClosedAtPersist = new ArrayList<>();
        private boolean persistResult = true;
        private AgentContext observed;

        private void observe(AgentContext context) {
            this.observed = context;
        }

        @Override
        public List<Message> loadReadyMessages(String sessionId, String currentRequestId) {
            return List.of();
        }

        @Override
        public boolean appendTurnMessages(String sessionId, String requestId, Long runId,
                                          String entryAgent, List<Message> turnMessages) {
            persistedScopes.add(new Object[]{sessionId, requestId, runId, entryAgent});
            turnClosedAtPersist.add(observed != null && observed.isTurnClosed());
            return persistResult;
        }

        @Override
        public String applyCompaction(String sessionId, String triggerRequestId, String compactRequestId,
                                      List<Message> original, List<Message> result, String strategy,
                                      int tokensBefore, int tokensAfter, int thresholdTokens,
                                      String modelName, String errorMessage) {
            return compactRequestId;
        }
    }
}
