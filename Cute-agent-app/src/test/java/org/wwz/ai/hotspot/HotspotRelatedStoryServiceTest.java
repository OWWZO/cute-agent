package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.events.HotspotRelatedStoryService;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.BridgeDecisionRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactArticleRecord;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.FactRecord;
import org.wwz.ai.domain.hotspot.model.Story;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public class HotspotRelatedStoryServiceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T04:00:00Z");

    @Test
    public void twoFirmBridgeReportsLinkStoriesBidirectionally() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        stubBase(events);
        List<BridgeDecisionRecord> decisions = List.of(
                decision("a-1", "new-story", 20L),
                decision("a-2", "new-story", 20L));
        Mockito.when(events.listBridgeDecisions(Mockito.any())).thenReturn(decisions);
        Mockito.when(events.listFactArticlesByArticle("a-1"))
                .thenReturn(List.of(new FactArticleRecord(10L, "a-1", "primary", null, false, NOW)));
        Mockito.when(events.listFactArticlesByArticle("a-2"))
                .thenReturn(List.of(new FactArticleRecord(10L, "a-2", "report", null, false, NOW)));
        HotspotRelatedStoryService service = new HotspotRelatedStoryService(events);

        HotspotRelatedStoryService.ReconcileResult result = service.reconcile(NOW);

        Assert.assertEquals(1, result.linkedPairs());
        Mockito.verify(events).saveStoryLink(1L, 2L, "related");
        Mockito.verify(events).saveStoryLink(2L, 1L, "related");
    }

    @Test
    public void legacyVerdictNamesNoLongerCountAsBridgeEvidence() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        stubBase(events);
        Mockito.when(events.listBridgeDecisions(Mockito.any())).thenReturn(List.of(
                decision("a-1", "AUTO_MERGE", 20L),
                decision("a-2", "GRAY_STORY_ACCEPTED", 20L)));
        HotspotRelatedStoryService service = new HotspotRelatedStoryService(events);

        HotspotRelatedStoryService.ReconcileResult result = service.reconcile(NOW);

        Assert.assertEquals(0, result.linkedPairs());
        Mockito.verify(events, Mockito.never()).saveStoryLink(Mockito.anyLong(), Mockito.anyLong(),
                Mockito.anyString());
    }

    private static void stubBase(HotspotEventRepository events) {
        Mockito.when(events.groupingEvidenceValid(Mockito.anyString())).thenReturn(true);
        Mockito.when(events.listRoundupStartedStoryIds()).thenReturn(List.of());
        Mockito.when(events.findFact(10L)).thenReturn(Optional.of(fact(10L, 1L)));
        Mockito.when(events.findFact(20L)).thenReturn(Optional.of(fact(20L, 2L)));
        Mockito.when(events.findStoryById(1L)).thenReturn(Optional.of(story(1L)));
        Mockito.when(events.findStoryById(2L)).thenReturn(Optional.of(story(2L)));
    }

    private static BridgeDecisionRecord decision(String articleId, String verdict, long otherFactId) {
        return new BridgeDecisionRecord(articleId, 10L, 1L, verdict,
                List.of(new java.util.LinkedHashMap<>(java.util.Map.of(
                        "id", otherFactId,
                        "score", 0.9,
                        "relation", "SAME_STORY",
                        "confidence", 0.9))), NOW);
    }

    private static FactRecord fact(long id, long storyId) {
        return new FactRecord(id, "fact-" + id, storyId, "事实 " + id, null, null,
                null, null, NOW, false, NOW, NOW);
    }

    private static Story story(long id) {
        return Story.builder().id(id).publicId("story-" + id).title("事件 " + id)
                .firstReportAt(NOW).latestAt(NOW).createdAt(NOW).updatedAt(NOW).build();
    }
}
