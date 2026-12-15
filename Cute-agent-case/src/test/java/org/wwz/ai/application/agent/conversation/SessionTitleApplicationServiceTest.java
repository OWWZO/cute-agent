package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.conversation.SessionTitleGenerator;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.types.agent.config.SessionTitleProperties;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 标题调度资格与写回守卫。
 */
public class SessionTitleApplicationServiceTest {

    private final IExecutionLedgerWriteRepository writeRepository =
            Mockito.mock(IExecutionLedgerWriteRepository.class);
    private final SessionTitleGenerator generator = Mockito.mock(SessionTitleGenerator.class);
    private final AgentSessionEventBus eventBus = Mockito.mock(AgentSessionEventBus.class);
    private final SessionProjectionService sessionProjectionService =
            Mockito.mock(SessionProjectionService.class);
    private final ConversationSessionAuthorizationService authorizationService =
            Mockito.mock(ConversationSessionAuthorizationService.class);
    private final SessionTitleProperties properties = new SessionTitleProperties();
    private SessionTitleApplicationService service;

    @Before
    public void setUp() {
        service = new SessionTitleApplicationService(
                writeRepository,
                generator,
                properties,
                eventBus,
                sessionProjectionService,
                authorizationService,
                Runnable::run);
    }

    @Test
    public void generatesAndPublishesOnFirstConversationRun() {
        Mockito.when(writeRepository.querySessionBySessionId("s1"))
                .thenReturn(session("s1", "conversation", 1, "req-1", "first_input"));
        Mockito.when(generator.generate(Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.anyInt(), Mockito.anyInt(), Mockito.anyLong()))
                .thenReturn(Optional.of("订单接口排查"));
        Mockito.when(writeRepository.updateSessionGeneratedTitle(
                        Mockito.eq("s1"), Mockito.eq("req-1"), Mockito.eq("订单接口排查"),
                        Mockito.any(LocalDateTime.class)))
                .thenReturn(1);

        service.maybeSchedule("s1", "req-1", "帮我分析订单接口为什么超时", "user");

        Mockito.verify(writeRepository).updateSessionGeneratedTitle(
                Mockito.eq("s1"), Mockito.eq("req-1"), Mockito.eq("订单接口排查"),
                Mockito.any(LocalDateTime.class));
        ArgumentCaptor<AgentSessionStreamFrame> frame =
                ArgumentCaptor.forClass(AgentSessionStreamFrame.class);
        Mockito.verify(eventBus).publish(Mockito.eq("s1"), frame.capture());
        Assert.assertEquals("session_title", frame.getValue().getPackageType());
        Assert.assertEquals("订单接口排查", frame.getValue().getResultMap().get("title"));
        Assert.assertEquals("generated", frame.getValue().getResultMap().get("titleSource"));
        Mockito.verify(sessionProjectionService)
                .publishSessionTitleNotice("s1", "订单接口排查", "generated");
    }

    @Test
    public void skipsWhenTitleSourceIsNotAutoWritable() {
        for (String source : new String[]{"generated", "delegated", "custom"}) {
            Mockito.when(writeRepository.querySessionBySessionId("s1"))
                    .thenReturn(session("s1", "conversation", 1, "req-1", source));

            service.maybeSchedule("s1", "req-1", "帮我分析订单接口为什么超时", "user");

            Mockito.verifyNoInteractions(generator);
        }
    }

    @Test
    public void skipsSubAgentWithDelegatedTitle() {
        Mockito.when(writeRepository.querySessionBySessionId("sub_1"))
                .thenReturn(session("sub_1", "subagent", 1, "req-sub", "delegated"));

        service.maybeSchedule("sub_1", "req-sub", "你是代码审查专家，请审查以下文件", "subagent");

        Mockito.verifyNoInteractions(generator);
    }

    @Test
    public void generatesForSubAgentOnlyWhenTitleIsDefault() {
        Mockito.when(writeRepository.querySessionBySessionId("sub_2"))
                .thenReturn(session("sub_2", "subagent", 1, "req-sub-2", "default"));
        Mockito.when(generator.generate(Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.anyInt(), Mockito.anyInt(), Mockito.anyLong()))
                .thenReturn(Optional.of("子智能体任务"));
        Mockito.when(writeRepository.updateSessionGeneratedTitle(
                        Mockito.eq("sub_2"), Mockito.eq("req-sub-2"), Mockito.eq("子智能体任务"),
                        Mockito.any(LocalDateTime.class)))
                .thenReturn(1);

        service.maybeSchedule("sub_2", "req-sub-2", "你是代码审查专家，请审查以下文件", "subagent");

        Mockito.verify(writeRepository).updateSessionGeneratedTitle(
                Mockito.eq("sub_2"), Mockito.eq("req-sub-2"), Mockito.eq("子智能体任务"),
                Mockito.any(LocalDateTime.class));
    }

    @Test
    public void skipsSecondRunShortInputAndBackgroundWake() {
        Mockito.when(writeRepository.querySessionBySessionId("s2"))
                .thenReturn(session("s2", "conversation", 2, "req-2", "first_input"));
        Mockito.when(writeRepository.querySessionBySessionId("s3"))
                .thenReturn(session("s3", "conversation", 1, "req-3", "first_input"));
        Mockito.when(writeRepository.querySessionBySessionId("s4"))
                .thenReturn(session("s4", "conversation", 1, "req-4", "first_input"));

        service.maybeSchedule("s2", "req-2", "第二轮的问题足够长了吧", "user");
        service.maybeSchedule("s3", "req-3", "你好", "user");
        service.maybeSchedule("s4", "req-4", "后台任务已完成继续处理", "background_task");

        Mockito.verifyNoInteractions(generator);
    }

    @Test
    public void skipsPublishWhenWriteBackGuardRejects() {
        Mockito.when(writeRepository.querySessionBySessionId("s5"))
                .thenReturn(session("s5", "conversation", 1, "req-5", "first_input"));
        Mockito.when(generator.generate(Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.anyInt(), Mockito.anyInt(), Mockito.anyLong()))
                .thenReturn(Optional.of("订单接口排查"));
        Mockito.when(writeRepository.updateSessionGeneratedTitle(
                        Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                        Mockito.any(LocalDateTime.class)))
                .thenReturn(0);

        service.maybeSchedule("s5", "req-5", "帮我分析订单接口为什么超时", "user");

        Mockito.verifyNoInteractions(eventBus);
        Mockito.verifyNoInteractions(sessionProjectionService);
    }

    @Test
    public void generationFailureDoesNotThrow() {
        Mockito.when(writeRepository.querySessionBySessionId("s6"))
                .thenReturn(session("s6", "conversation", 1, "req-6", "first_input"));
        Mockito.when(generator.generate(Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.anyInt(), Mockito.anyInt(), Mockito.anyLong()))
                .thenThrow(new IllegalStateException("timeout"));

        service.maybeSchedule("s6", "req-6", "帮我分析订单接口为什么超时", "user");

        Mockito.verify(writeRepository, Mockito.never()).updateSessionGeneratedTitle(
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.any(LocalDateTime.class));
    }

    @Test
    public void differentRequestIdCanScheduleWhilePreviousTaskIsStillInFlight() {
        List<Runnable> queued = new ArrayList<>();
        SessionTitleApplicationService asyncService = new SessionTitleApplicationService(
                writeRepository,
                generator,
                properties,
                eventBus,
                sessionProjectionService,
                authorizationService,
                queued::add);
        DialogueSession oldRun = session("s7", "conversation", 1, "req-old", "first_input");
        DialogueSession newRun = session("s7", "conversation", 1, "req-new", "first_input");
        Mockito.when(writeRepository.querySessionBySessionId("s7"))
                .thenReturn(oldRun, oldRun, newRun, oldRun, newRun);
        Mockito.when(generator.generate(Mockito.anyString(), Mockito.any(), Mockito.anyString(),
                        Mockito.anyInt(), Mockito.anyInt(), Mockito.anyLong()))
                .thenReturn(Optional.empty());

        asyncService.maybeSchedule("s7", "req-old", "帮我分析订单接口为什么超时", "user");
        asyncService.maybeSchedule("s7", "req-old", "帮我分析订单接口为什么超时", "user");
        asyncService.maybeSchedule("s7", "req-new", "帮我重新分析这个问题", "user");

        Assert.assertEquals("同一 requestId 去重，但新 requestId 必须能调度", 2, queued.size());
        queued.forEach(Runnable::run);
    }

    private DialogueSession session(String sessionId,
                                    String kind,
                                    int runCount,
                                    String latestRequestId,
                                    String titleSource) {
        return DialogueSession.builder()
                .sessionId(sessionId)
                .sessionKind(kind)
                .title("占位标题")
                .titleSource(titleSource)
                .runCount(runCount)
                .latestRequestId(latestRequestId)
                .build();
    }
}
