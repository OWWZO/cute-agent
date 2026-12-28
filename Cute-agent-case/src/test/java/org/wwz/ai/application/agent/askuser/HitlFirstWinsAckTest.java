package org.wwz.ai.application.agent.askuser;

import org.junit.After;
import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.desktopcontrol.DesktopControlApplicationService;
import org.wwz.ai.application.agent.planmode.PlanApprovalApplicationService;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.askuser.IUserQuestionRepository;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionRecord;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionStatuses;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlRecord;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.DesktopControlStatuses;
import org.wwz.ai.domain.agent.runtime.desktopcontrol.IDesktopControlRepository;
import org.wwz.ai.domain.agent.runtime.planmode.IPlanApprovalRepository;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalRecord;
import org.wwz.ai.domain.agent.runtime.planmode.PlanApprovalStatuses;
import org.wwz.ai.types.agent.user.UserRequestContext;

import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * HITL 先到先得对外语义：三类答复 / 审批第一次 accepted，
 * 第二次（另一标签页晚到）noop + already_resolved，不报错、
 * 不产生新的 resumeRequestId、CAS 只成功一次。
 */
public class HitlFirstWinsAckTest {

    @Before
    public void setUp() {
        UserRequestContext.bind("user-1");
    }

    @After
    public void tearDown() {
        UserRequestContext.clear();
    }

    @Test
    public void askUserSecondAnswerIsNoopAlreadyResolved() {
        IUserQuestionRepository repository = Mockito.mock(IUserQuestionRepository.class);
        AtomicReference<UserQuestionRecord> record = new AtomicReference<>(
                UserQuestionRecord.builder()
                        .questionId("q-1").userId("user-1").sessionId("sess-1")
                        .status(UserQuestionStatuses.PENDING).build());
        Mockito.when(repository.findByQuestionId("q-1"))
                .thenAnswer(invocation -> Optional.of(record.get()));
        Mockito.when(repository.casAnswerPending(Mockito.eq("q-1"), Mockito.anyString(),
                        Mockito.anyMap(), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    record.get().setStatus(UserQuestionStatuses.RESUME_PENDING);
                    record.get().setResumeRequestId(invocation.getArgument(3));
                    return true;
                });
        AskUserQuestionApplicationService service = new AskUserQuestionApplicationService(
                repository, Mockito.mock(SessionProjectionService.class));

        Map<String, Object> first = service.answer("q-1", Map.of("a", "1"));
        Map<String, Object> second = service.answer("q-1", Map.of("a", "2"));

        Assert.assertEquals("accepted", first.get("ackStatus"));
        Assert.assertEquals(Boolean.TRUE, second.get("accepted"));
        Assert.assertEquals("noop", second.get("ackStatus"));
        Assert.assertEquals("already_resolved", second.get("reasonCode"));
        Assert.assertEquals(first.get("resumeRequestId"), second.get("resumeRequestId"));
        Mockito.verify(repository, Mockito.times(1)).casAnswerPending(
                Mockito.eq("q-1"), Mockito.anyString(), Mockito.anyMap(), Mockito.anyString());
    }

    @Test
    public void planApprovalSecondDecisionIsNoopAlreadyResolved() {
        IPlanApprovalRepository repository = Mockito.mock(IPlanApprovalRepository.class);
        AtomicReference<PlanApprovalRecord> record = new AtomicReference<>(
                PlanApprovalRecord.builder()
                        .approvalId("ap-1").userId("user-1").sessionId("sess-1")
                        .planContent("plan").status(PlanApprovalStatuses.PENDING).build());
        Mockito.when(repository.findByApprovalId("ap-1"))
                .thenAnswer(invocation -> Optional.of(record.get()));
        Mockito.when(repository.casDecidePending(Mockito.eq("ap-1"), Mockito.anyString(),
                        Mockito.any(), Mockito.anyString()))
                .thenAnswer(invocation -> {
                    record.get().setStatus(PlanApprovalStatuses.RESUME_PENDING);
                    record.get().setResumeRequestId(invocation.getArgument(3));
                    return true;
                });
        PlanApprovalApplicationService service = new PlanApprovalApplicationService(
                repository, Mockito.mock(SessionProjectionService.class));

        Map<String, Object> first = service.approve("ap-1", null, null);
        Map<String, Object> second = service.reject("ap-1", "late");

        Assert.assertEquals("accepted", first.get("ackStatus"));
        Assert.assertEquals("noop", second.get("ackStatus"));
        Assert.assertEquals("already_resolved", second.get("reasonCode"));
        Mockito.verify(repository, Mockito.times(1)).casDecidePending(
                Mockito.eq("ap-1"), Mockito.anyString(), Mockito.any(), Mockito.anyString());
    }

    @Test
    public void desktopControlSecondCompleteIsNoopAlreadyResolved() {
        IDesktopControlRepository repository = Mockito.mock(IDesktopControlRepository.class);
        AtomicReference<DesktopControlRecord> record = new AtomicReference<>(
                DesktopControlRecord.builder()
                        .controlId("dc-1").userId("user-1").sessionId("sess-1")
                        .status(DesktopControlStatuses.PENDING).build());
        Mockito.when(repository.findByControlId("dc-1"))
                .thenAnswer(invocation -> Optional.of(record.get()));
        Mockito.when(repository.casResumePending(Mockito.eq("dc-1"), Mockito.anyString(),
                        Mockito.anyString()))
                .thenAnswer(invocation -> {
                    record.get().setStatus(DesktopControlStatuses.RESUME_PENDING);
                    record.get().setResumeRequestId(invocation.getArgument(2));
                    return true;
                });
        DesktopControlApplicationService service = new DesktopControlApplicationService(
                repository, Mockito.mock(RemoteHttpPort.class), Mockito.mock(CuteConfig.class),
                Mockito.mock(SessionProjectionService.class));

        Map<String, Object> first = service.complete("dc-1");
        Map<String, Object> second = service.complete("dc-1");

        Assert.assertEquals("accepted", first.get("ackStatus"));
        Assert.assertEquals("noop", second.get("ackStatus"));
        Assert.assertEquals("already_resolved", second.get("reasonCode"));
        Mockito.verify(repository, Mockito.times(1)).casResumePending(
                Mockito.eq("dc-1"), Mockito.anyString(), Mockito.anyString());
    }

    @Test
    public void answerAfterCancelIsNoopAndCancelRefusalCarriesReason() {
        IUserQuestionRepository repository = Mockito.mock(IUserQuestionRepository.class);
        UserQuestionRecord cancelled = UserQuestionRecord.builder()
                .questionId("q-2").userId("user-1").sessionId("sess-1")
                .status(UserQuestionStatuses.CANCELLED).build();
        Mockito.when(repository.findByQuestionId("q-2")).thenReturn(Optional.of(cancelled));
        Mockito.when(repository.findByQuestionId("q-missing")).thenReturn(Optional.empty());
        Mockito.when(repository.casCancel(Mockito.anyString(), Mockito.anyString()))
                .thenReturn(false);
        AskUserQuestionApplicationService service = new AskUserQuestionApplicationService(
                repository, Mockito.mock(SessionProjectionService.class));

        Map<String, Object> lateAnswer = service.answer("q-2", Map.of("a", "1"));
        Assert.assertEquals(Boolean.TRUE, lateAnswer.get("accepted"));
        Assert.assertEquals("noop", lateAnswer.get("ackStatus"));
        Assert.assertEquals("already_resolved", lateAnswer.get("reasonCode"));
        Assert.assertNull("晚到答复不得产生 resumeRequestId", lateAnswer.get("resumeRequestId"));

        Map<String, Object> cancelResolved = service.cancel("q-2", "user_cancelled");
        Assert.assertEquals(Boolean.FALSE, cancelResolved.get("cancelled"));
        Assert.assertEquals("noop", cancelResolved.get("ackStatus"));
        Assert.assertEquals("already_resolved", cancelResolved.get("reasonCode"));

        Map<String, Object> cancelMissing = service.cancel("q-missing", "user_cancelled");
        Assert.assertEquals(Boolean.FALSE, cancelMissing.get("cancelled"));
        Assert.assertEquals("rejected", cancelMissing.get("ackStatus"));
        Assert.assertEquals("not_found", cancelMissing.get("reasonCode"));
    }
}
