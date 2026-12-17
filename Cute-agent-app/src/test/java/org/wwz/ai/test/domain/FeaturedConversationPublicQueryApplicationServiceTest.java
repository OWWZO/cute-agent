package org.wwz.ai.test.domain;

import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.featured.FeaturedConversationPublicQueryApplicationService;
import org.wwz.ai.application.agent.conversation.ConversationSnapshot;
import org.wwz.ai.application.agent.conversation.SessionProjectionService;
import org.wwz.ai.application.agent.conversation.ConversationSessionState;
import org.wwz.ai.domain.agent.ledger.ExecutionLedgerQueryService;
import org.wwz.ai.domain.agent.ledger.IFeaturedConversationRepository;
import org.wwz.ai.domain.agent.ledger.entity.FeaturedConversation;
import org.wwz.ai.domain.agent.ledger.replay.ConversationHistoryReplayService;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.List;

/**
 * 精品 canonical 行的发布状态测试。
 */
public class FeaturedConversationPublicQueryApplicationServiceTest {

    @Test(expected = IllegalArgumentException.class)
    public void shouldRejectOfflineFeaturedBeforeRowLookup() {
        IFeaturedConversationRepository featuredRepository = Mockito.mock(IFeaturedConversationRepository.class);
        ExecutionLedgerQueryService ledgerQueryService = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replayService = Mockito.mock(ConversationHistoryReplayService.class);
        FeaturedConversationPublicQueryApplicationService service =
                new FeaturedConversationPublicQueryApplicationService(
                        featuredRepository,
                        ledgerQueryService,
                        replayService
                );

        Mockito.when(featuredRepository.queryByFeaturedId("featured-offline"))
                .thenReturn(FeaturedConversation.builder()
                        .featuredId("featured-offline")
                        .sessionId("session-001")
                        .status("OFFLINE")
                        .build());

        service.querySessionRows("featured-offline", 20, null);

        Mockito.verifyNoInteractions(ledgerQueryService, replayService);
    }

    @Test
    public void shouldRejectChildSessionOutsidePublishedFeaturedSession() {
        IFeaturedConversationRepository featuredRepository = Mockito.mock(IFeaturedConversationRepository.class);
        ExecutionLedgerQueryService ledgerQueryService = Mockito.mock(ExecutionLedgerQueryService.class);
        ConversationHistoryReplayService replayService = Mockito.mock(ConversationHistoryReplayService.class);
        SessionProjectionService projectionService = Mockito.mock(SessionProjectionService.class);
        FeaturedConversationPublicQueryApplicationService service =
                new FeaturedConversationPublicQueryApplicationService(
                        featuredRepository,
                        ledgerQueryService,
                        replayService
                );
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "sessionProjectionService", projectionService);

        Mockito.when(featuredRepository.queryByFeaturedId("featured-online"))
                .thenReturn(FeaturedConversation.builder()
                        .featuredId("featured-online")
                        .sessionId("session-001")
                        .status("ONLINE")
                        .build());
        Mockito.when(projectionService.querySnapshot("session-001", 20, null))
                .thenReturn(ConversationSnapshot.builder()
                        .sessionId("session-001")
                        .status(ConversationRowStatus.COMPLETED)
                        .rows(List.of())
                        .state(ConversationSessionState.builder()
                                .subagents(ConversationSessionState.Subagents.builder()
                                        .childSessionIds(List.of("sub-allowed"))
                                        .running(List.of())
                                        .endedTotal(1)
                                        .revision(1)
                                        .build())
                                .build())
                        .build());

        ConversationSnapshot result = service.queryChildSessionRows(
                "featured-online", "sub-denied", 20, null);

        org.junit.Assert.assertNull(result);
        Mockito.verify(projectionService, Mockito.never())
                .querySnapshot("sub-denied", 20, null);
    }
}
