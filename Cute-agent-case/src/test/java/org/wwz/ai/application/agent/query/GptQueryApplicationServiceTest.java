package org.wwz.ai.application.agent.query;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.run.AgentRunLaunchGate;
import org.wwz.ai.application.agent.stream.SessionProjectionRegistry;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.conversation.SessionTitleApplicationService;
import org.wwz.ai.application.agent.query.mapper.AgentExecutionCommandMapper;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskCompletionEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.entity.DialogueRun;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.command.AgentExecutionCommand;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.prompt.PlanSolvePrompt;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

public class GptQueryApplicationServiceTest {

    @Test
    public void duplicatePersistedSubmitDoesNotDispatchAnotherRun() {
        GptQueryApplicationService service = new GptQueryApplicationService();
        AgentExecutionCommand command = request();
        AgentExecutionCommandMapper mapper = Mockito.mock(AgentExecutionCommandMapper.class);
        Mockito.when(mapper.toExecutionCommand(Mockito.any(), Mockito.any()))
                .thenReturn(command);
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        Mockito.when(authorization.ensureSessionAccessible("user-1", "session-1", "hello"))
                .thenReturn(DialogueSession.builder().sessionId("session-1").build());
        IExecutionLedgerReadRepository repository = Mockito.mock(IExecutionLedgerReadRepository.class);
        Mockito.when(repository.queryRunSummaryByRequestId("request-1"))
                .thenReturn(DialogueRun.builder()
                        .requestId("request-1")
                        .sessionId("session-1")
                        .build());
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        setField(service, "agentExecutionCommandMapper", mapper);
        setField(service, "conversationSessionAuthorizationService", authorization);
        setField(service, "executionLedgerReadRepository", repository);
        setField(service, "activeAgentRunRegistry", registry);

        var result = service.submitAgentQuery(GptQueryCommand.builder().build());

        Assert.assertTrue(result.isAccepted());
        // 幂等命中不能注册/派发第二轮；注册表为空即证明没有走 begin + scheduleDispatch。
        Assert.assertTrue(registry.find("request-1").isEmpty());
    }

    @Test
    public void promptBindingMigratesLegacyUiProtocolSnapshot() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        IExecutionLedgerWriteRepository writeRepository =
                Mockito.mock(IExecutionLedgerWriteRepository.class);
        SubAgentRegistry subAgentRegistry = Mockito.mock(SubAgentRegistry.class);
        Mockito.when(subAgentRegistry.find("general-purpose")).thenReturn(Optional.of(
                SubAgentDefinition.builder()
                        .agentType("general-purpose")
                        .systemPrompt("通用助手")
                        .allowedTools(Set.of("*"))
                        .build()));
        CuteConfig config = new CuteConfig();
        config.setUiProtocol("cuteui");
        setField(service, "executionLedgerWriteRepository", writeRepository);
        setField(service, "subAgentRegistry", subAgentRegistry);
        setField(service, "cuteConfig", config);

        DialogueSession session = DialogueSession.builder()
                .sessionId("session-protocol")
                .userId("user-1")
                .sessionKind("conversation")
                .runCount(1)
                .collaborationMode("normal")
                .promptSnapshot("base\n" + AgentPrompt.OPENUI_PROTOCOL_MARKER)
                .promptVersion("v1")
                .promptHash("hash")
                .build();
        AgentExecutionCommand request = AgentExecutionCommand.builder().build();

        Method method = GptQueryApplicationService.class.getDeclaredMethod(
                "applyPromptBinding", DialogueSession.class, AgentExecutionCommand.class);
        method.setAccessible(true);
        method.invoke(service, session, request);

        Assert.assertTrue(request.getPromptSnapshot().contains(AgentPrompt.CUTEUI_PROTOCOL_MARKER));
        Assert.assertFalse(request.getPromptSnapshot().contains(AgentPrompt.OPENUI_PROTOCOL_MARKER));
        Mockito.verify(writeRepository).updateSessionRuntimeBinding(
                Mockito.eq("session-protocol"),
                Mockito.eq("general-purpose"),
                Mockito.eq("normal"),
                Mockito.anyString(),
                Mockito.anyString(),
                Mockito.contains(AgentPrompt.CUTEUI_PROTOCOL_MARKER));
    }

    @Test
    public void persistedRequestIdIsTreatedAsAlreadyAccepted() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        IExecutionLedgerReadRepository repository = Mockito.mock(IExecutionLedgerReadRepository.class);
        Mockito.when(repository.queryRunSummaryByRequestId("request-1"))
                .thenReturn(DialogueRun.builder()
                        .requestId("request-1")
                        .sessionId("session-1")
                        .build());
        setField(service, "executionLedgerReadRepository", repository);

        Assert.assertTrue(alreadyPersisted(service, "request-1", "session-1"));
    }

    @Test
    public void persistedRequestIdInAnotherSessionIsRejected() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        IExecutionLedgerReadRepository repository = Mockito.mock(IExecutionLedgerReadRepository.class);
        Mockito.when(repository.queryRunSummaryByRequestId("request-1"))
                .thenReturn(DialogueRun.builder()
                        .requestId("request-1")
                        .sessionId("session-other")
                        .build());
        setField(service, "executionLedgerReadRepository", repository);

        try {
            alreadyPersisted(service, "request-1", "session-1");
            Assert.fail("requestId 跨会话复用必须拒绝");
        } catch (java.lang.reflect.InvocationTargetException e) {
            Assert.assertTrue(e.getCause()
                    instanceof org.wwz.ai.types.agent.exception.AgentConcurrentRunException);
        }
    }

    @Test
    public void unknownRequestIdIsNotDuplicate() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        IExecutionLedgerReadRepository repository = Mockito.mock(IExecutionLedgerReadRepository.class);
        setField(service, "executionLedgerReadRepository", repository);

        Assert.assertFalse(alreadyPersisted(service, "request-new", "session-1"));
    }

    @Test
    public void projectionSetupFailureReleasesActiveRun() throws Exception {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        GptQueryApplicationService service = service(registry, new SessionProjectionRegistry() {
            @Override
            public void register(String sessionId, org.wwz.ai.application.agent.stream.AgentStreamProjection stream) {
                throw new IllegalStateException("registry unavailable");
            }
        }, new AgentRunLaunchGate(0));
        RecordingWakePort wakePort = new RecordingWakePort();
        setField(service, "backgroundTaskWakePort", wakePort);
        AgentExecutionCommand request = request();
        registry.begin(request.getRequestId(), request.getSessionId(), request.getUserId());

        try {
            schedule(service, request);
            Assert.fail("投影登记失败必须向上抛出");
        } catch (InvocationTargetException e) {
            Assert.assertTrue(e.getCause() instanceof IllegalStateException);
        }
        Assert.assertTrue(registry.find(request.getRequestId()).isEmpty());
        Assert.assertEquals(1, wakePort.settleCount);
        Assert.assertEquals("session-1", wakePort.sessionId);
        Assert.assertEquals("request-1", wakePort.requestId);
    }

    @Test
    public void deferredRuntimeFailureReleasesActiveRun() throws Exception {
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        GptQueryApplicationService service =
                service(registry, new SessionProjectionRegistry(), new AgentRunLaunchGate(0));
        RecordingWakePort wakePort = new RecordingWakePort();
        setField(service, "backgroundTaskWakePort", wakePort);
        AgentExecutionCommand request = request();
        registry.begin(request.getRequestId(), request.getSessionId(), request.getUserId());

        schedule(service, request);

        Assert.assertTrue(registry.find(request.getRequestId()).isEmpty());
        Assert.assertEquals(1, wakePort.settleCount);
        Assert.assertEquals("session-1", wakePort.sessionId);
        Assert.assertEquals("request-1", wakePort.requestId);
    }

    @Test
    public void firstTurnBindsSelectedAgentAndSnapshotsNormalPrompt() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        SubAgentRegistry registry = registryWithDataAgent();
        setField(service, "subAgentRegistry", registry);
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .sessionId("session-normal")
                .collaborationMode("normal")
                .mainAgentKey("data-analysis")
                .build();
        DialogueSession session = DialogueSession.builder()
                .sessionId("session-normal")
                .collaborationMode("normal")
                .runCount(0)
                .build();

        bindPrompt(service, session, request);

        Assert.assertEquals("data-analysis", request.getMainAgentKey());
        Assert.assertEquals("normal", request.getCollaborationMode());
        Assert.assertEquals(AgentType.REACT.getValue(), request.getAgentType());
        Assert.assertTrue(request.getPromptSnapshot().contains("数据分析职责"));
        Assert.assertTrue(request.getPromptSnapshot().contains(
                AgentPrompt.USER_FACING_REPLY_CONTRACT_MARKER));
        Assert.assertFalse(request.getPromptSnapshot().contains(
                PlanSolvePrompt.ORCHESTRATION_MARKER));
    }

    @Test
    public void firstTurnBindsClusterCoordinatorWithWorkerCatalog() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        setField(service, "subAgentRegistry", registryWithDataAgent());
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .sessionId("session-cluster")
                .collaborationMode("cluster")
                .build();
        DialogueSession session = DialogueSession.builder()
                .sessionId("session-cluster")
                .collaborationMode("cluster")
                .runCount(0)
                .build();

        bindPrompt(service, session, request);

        Assert.assertNull(request.getMainAgentKey());
        Assert.assertEquals("cluster", request.getCollaborationMode());
        Assert.assertEquals(AgentType.PLAN_SOLVE.getValue(), request.getAgentType());
        Assert.assertTrue(request.getPromptSnapshot().contains(PlanSolvePrompt.ORCHESTRATION_MARKER));
        Assert.assertTrue(request.getPromptSnapshot().contains("`data-analysis`: 数据分析"));
    }

    @Test
    public void subAgentSessionUsesItsOwnAgentIdentity() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        setField(service, "subAgentRegistry", registryWithDataAgent());
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .sessionId("session-child")
                .build();
        DialogueSession session = DialogueSession.builder()
                .sessionId("session-child")
                .sessionKind("subagent")
                .subAgentType("data-analysis")
                .collaborationMode("normal")
                .runCount(0)
                .build();

        bindPrompt(service, session, request);

        Assert.assertEquals("data-analysis", request.getMainAgentKey());
        Assert.assertEquals(AgentType.REACT.getValue(), request.getAgentType());
        Assert.assertTrue(request.getPromptSnapshot().contains("数据分析职责"));
        Assert.assertTrue(request.getPromptSnapshot().contains(
                AgentPrompt.USER_FACING_REPLY_CONTRACT_MARKER));
    }

    @Test
    public void persistFailureReleasesClaimAndSkipsHeldReleaseAndDispatch() {
        SubmitFixture fixture = submitFixture();
        Mockito.when(fixture.recorder.createRun(Mockito.any())).thenReturn(null);

        UserRequestContext.bind("user-1");
        try {
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.service.submitSessionQuery(
                            "session-1", "hello", null, "req-persist-fail", "cmd-1"));
        } finally {
            UserRequestContext.clear();
        }

        Assert.assertTrue(fixture.registry.find("req-persist-fail").isEmpty());
        Mockito.verifyNoInteractions(fixture.inbox);
        Mockito.verifyNoInteractions(fixture.titleService);
        Mockito.verifyNoInteractions(fixture.launchGate);
    }

    @Test
    public void afterPersistFailureSameRequestIdCanBeRetried() {
        SubmitFixture fixture = submitFixture();
        Mockito.when(fixture.recorder.createRun(Mockito.any())).thenReturn(null, 42L);

        UserRequestContext.bind("user-1");
        try {
            Assert.assertThrows(IllegalStateException.class,
                    () -> fixture.service.submitSessionQuery(
                            "session-1", "hello", null, "req-retry", "cmd-1"));
            var result = fixture.service.submitSessionQuery(
                    "session-1", "hello", null, "req-retry", "cmd-1");
            Assert.assertTrue(result.isAccepted());
        } finally {
            UserRequestContext.clear();
        }

        Mockito.verify(fixture.recorder, Mockito.times(2)).createRun(Mockito.any());
        Mockito.verify(fixture.inbox).releaseHeldUserMessages("session-1", null);
        Mockito.verify(fixture.launchGate).defer(Mockito.eq("req-retry"), Mockito.eq("session-1"), Mockito.any());
    }

    @Test
    public void persistAcceptedRunReturnsAndPublishesLedgerRunId() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        Mockito.when(recorder.createRun(Mockito.any())).thenReturn(42L);
        setField(service, "agentExecutionRecorder", recorder);
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-persist-id")
                .sessionId("session-1")
                .userId("user-1")
                .query("hello")
                .build();

        Method method = GptQueryApplicationService.class
                .getDeclaredMethod("persistAcceptedRun", AgentExecutionCommand.class, String.class);
        method.setAccessible(true);
        Long runId = (Long) method.invoke(service, request, "user-1");

        Assert.assertEquals(Long.valueOf(42L), runId);
        Assert.assertEquals(Long.valueOf(42L), request.getLedgerRunId());
        Mockito.verify(recorder).createRun(Mockito.any());
    }

    @Test
    public void dispatchFailureSettlesAcceptedRunByKnownRunId() throws Exception {
        GptQueryApplicationService service = new GptQueryApplicationService();
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        registry.begin("req-dispatch-fail", "session-1", "user-1");
        setField(service, "agentExecutionRecorder", recorder);
        setField(service, "activeAgentRunRegistry", registry);
        AgentExecutionCommand request = AgentExecutionCommand.builder()
                .requestId("req-dispatch-fail")
                .sessionId("session-1")
                .ledgerRunId(55L)
                .build();

        Method method = GptQueryApplicationService.class.getDeclaredMethod(
                "settleAcceptedRunIfNeeded", AgentExecutionCommand.class, Throwable.class);
        method.setAccessible(true);
        method.invoke(service, request, new IllegalStateException("dispatch failed"));

        ArgumentCaptor<DialogueRunFinishRecord> captor =
                ArgumentCaptor.forClass(DialogueRunFinishRecord.class);
        Mockito.verify(recorder).finishRun(captor.capture());
        Assert.assertEquals(Long.valueOf(55L), captor.getValue().getRunId());
        Assert.assertEquals("req-dispatch-fail", captor.getValue().getRequestId());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_FAILED),
                captor.getValue().getStatus());
        Assert.assertEquals("RUN_DISPATCH_FAILED", captor.getValue().getErrorCode());
    }

    private static GptQueryApplicationService service(ActiveAgentRunRegistry registry,
                                                      SessionProjectionRegistry projections,
                                                      AgentRunLaunchGate gate) {
        GptQueryApplicationService service = new GptQueryApplicationService();
        setField(service, "handlerMap", Map.of());
        setField(service, "dispatchExecutor", null);
        setField(service, "activeAgentRunRegistry", registry);
        setField(service, "agentRunLaunchGate", gate);
        setField(service, "sessionProjectionRegistry", projections);
        return service;
    }

    private static SubmitFixture submitFixture() {
        GptQueryApplicationService service = new GptQueryApplicationService();
        IExecutionLedgerReadRepository readRepository = Mockito.mock(IExecutionLedgerReadRepository.class);
        IExecutionLedgerWriteRepository writeRepository = Mockito.mock(IExecutionLedgerWriteRepository.class);
        ConversationSessionAuthorizationService authorization =
                Mockito.mock(ConversationSessionAuthorizationService.class);
        AgentExecutionRecorder recorder = Mockito.mock(AgentExecutionRecorder.class);
        ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
        SessionInboxPort inbox = Mockito.mock(SessionInboxPort.class);
        SessionTitleApplicationService titleService = Mockito.mock(SessionTitleApplicationService.class);
        AgentRunLaunchGate launchGate = Mockito.mock(AgentRunLaunchGate.class);
        SessionProjectionRegistry projectionRegistry = Mockito.mock(SessionProjectionRegistry.class);
        SubAgentRegistry subAgentRegistry = Mockito.mock(SubAgentRegistry.class);
        ConversationSessionPreferencesApplicationService preferences =
                Mockito.mock(ConversationSessionPreferencesApplicationService.class);
        DialogueSession session = DialogueSession.builder()
                .sessionId("session-1")
                .userId("user-1")
                .sessionKind("conversation")
                .runCount(0)
                .collaborationMode("normal")
                .promptSnapshot("snapshot")
                .promptVersion("v1")
                .promptHash("hash")
                .build();
        Mockito.when(readRepository.querySessionEntity("session-1")).thenReturn(session);
        Mockito.when(readRepository.queryRunSummaryByRequestId(Mockito.anyString())).thenReturn(null);
        Mockito.when(authorization.ensureInteractiveSessionAccessible("user-1", "session-1"))
                .thenReturn(session);
        Mockito.when(authorization.resolveRunUserId("user-1", session)).thenReturn("user-1");
        Mockito.when(subAgentRegistry.find("general-purpose")).thenReturn(Optional.of(
                SubAgentDefinition.builder()
                        .agentType("general-purpose")
                        .systemPrompt("通用助手")
                        .allowedTools(Set.of("*"))
                        .build()));
        setField(service, "executionLedgerReadRepository", readRepository);
        setField(service, "executionLedgerWriteRepository", writeRepository);
        setField(service, "conversationSessionAuthorizationService", authorization);
        setField(service, "agentExecutionRecorder", recorder);
        setField(service, "activeAgentRunRegistry", registry);
        setField(service, "sessionInboxPort", inbox);
        setField(service, "sessionTitleApplicationService", titleService);
        setField(service, "agentRunLaunchGate", launchGate);
        setField(service, "sessionProjectionRegistry", projectionRegistry);
        setField(service, "subAgentRegistry", subAgentRegistry);
        setField(service, "conversationSessionPreferencesApplicationService", preferences);
        setField(service, "handlerMap", Map.of());
        setField(service, "dispatchExecutor", null);
        return new SubmitFixture(service, recorder, registry, inbox, titleService, launchGate);
    }

    private record SubmitFixture(GptQueryApplicationService service,
                                 AgentExecutionRecorder recorder,
                                 ActiveAgentRunRegistry registry,
                                 SessionInboxPort inbox,
                                 SessionTitleApplicationService titleService,
                                 AgentRunLaunchGate launchGate) {
    }

    private static void schedule(GptQueryApplicationService service, AgentExecutionCommand request) throws Exception {
        Method method = GptQueryApplicationService.class
                .getDeclaredMethod("scheduleDispatch", AgentExecutionCommand.class, String.class);
        method.setAccessible(true);
        method.invoke(service, request, request.getUserId());
    }

    private static boolean alreadyPersisted(GptQueryApplicationService service,
                                            String requestId,
                                            String sessionId) throws Exception {
        Method method = GptQueryApplicationService.class
                .getDeclaredMethod("alreadyPersistedRun", String.class, String.class);
        method.setAccessible(true);
        return (boolean) method.invoke(service, requestId, sessionId);
    }

    private static AgentExecutionCommand request() {
        return AgentExecutionCommand.builder()
                .requestId("request-1")
                .sessionId("session-1")
                .userId("user-1")
                .query("hello")
                .isStream(true)
                .build();
    }

    private static void bindPrompt(GptQueryApplicationService service,
                                   DialogueSession session,
                                   AgentExecutionCommand request) throws Exception {
        Method method = GptQueryApplicationService.class.getDeclaredMethod(
                "applyPromptBinding", DialogueSession.class, AgentExecutionCommand.class);
        method.setAccessible(true);
        method.invoke(service, session, request);
    }

    private static SubAgentRegistry registryWithDataAgent() {
        SubAgentRegistry registry = new SubAgentRegistry();
        registry.register(SubAgentDefinition.builder()
                .agentType("data-analysis")
                .whenToUse("数据分析")
                .systemPrompt("数据分析职责")
                .allowedTools(Set.of("*"))
                .build());
        return registry;
    }

    private static void setField(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static final class RecordingWakePort implements BackgroundTaskWakePort {
        private int settleCount;
        private String sessionId;
        private String requestId;

        @Override
        public boolean onBackgroundTaskCompleted(BackgroundTaskCompletionEvent event) {
            return false;
        }

        @Override
        public void onRunSettled(String sessionId) {
            settleCount++;
            this.sessionId = sessionId;
        }

        @Override
        public void onRunSettled(String sessionId, String requestId) {
            settleCount++;
            this.sessionId = sessionId;
            this.requestId = requestId;
        }
    }
}
