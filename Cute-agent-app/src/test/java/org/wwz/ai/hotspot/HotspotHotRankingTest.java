package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.hotspot.events.HotspotHeatService;
import org.wwz.ai.application.hotspot.events.HotspotHeatService.HeatSnapshot;
import org.wwz.ai.application.hotspot.events.HotspotHeatService.Participant;
import org.wwz.ai.application.hotspot.events.HotspotHotRankingService;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository.StorySignalRecord;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceClock;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public class HotspotHotRankingTest {

    private static final Instant AT = Instant.parse("2026-12-25T00:00:00Z");

    @Test
    public void ruleVersionMatchesReference() {
        Assert.assertEquals("heat-v1-48h-halflife24h", HotspotHotRankingService.RULE_VERSION);
    }

    @Test
    public void representativeComesFromMostReportedFact() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotHeatService heatService = Mockito.mock(HotspotHeatService.class);
        Mockito.when(heatService.heatForAll(AT)).thenReturn(Map.of(1L, snapshot(
                10d, 5d, 10d, 5d, 0)));
        Mockito.when(events.findStoryById(1L)).thenReturn(Optional.of(story()));
        Mockito.when(events.listStoryReports(1L)).thenReturn(List.of(
                report("a-1", 1L, "source-1", 99, AT.minusSeconds(7200)),
                report("a-2", 2L, "source-2", 10, AT.minusSeconds(3600)),
                report("a-3", 2L, "source-3", 10, AT.minusSeconds(3600))));
        Mockito.when(events.findLatestHotRanking()).thenReturn(Optional.empty());

        new HotspotHotRankingService(events, heatService).compute(AT);

        Map<String, Object> entry = capturedEntry(events);
        Assert.assertEquals("a-2", entry.get("representativeItemId"));
        Assert.assertEquals("Source source-2", entry.get("representativeSource"));
    }

    @Test
    public void uncomparableWindowUsesComparableHeatForTrend() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotHeatService heatService = Mockito.mock(HotspotHeatService.class);
        Mockito.when(heatService.heatForAll(AT)).thenReturn(Map.of(1L, snapshot(
                100d, 50d, 80d, 0d, 1)));
        Mockito.when(events.findStoryById(1L)).thenReturn(Optional.of(story()));
        Mockito.when(events.listStoryReports(1L)).thenReturn(List.of(
                report("a-1", 1L, "source-1", 10, AT.minusSeconds(3600))));
        Mockito.when(events.findLatestHotRanking()).thenReturn(Optional.empty());

        new HotspotHotRankingService(events, heatService).compute(AT);

        Map<String, Object> entry = capturedEntry(events);
        Assert.assertEquals("unknown", entry.get("trend"));
        Assert.assertNull(entry.get("trendPct"));
        Assert.assertEquals(1000d, ((Number) entry.get("heat")).doubleValue(), 0.0001d);
    }

    @Test
    public void sourceNamesFollowLatestEditorialActivity() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotHeatService heatService = Mockito.mock(HotspotHeatService.class);
        HeatSnapshot snapshot = new HeatSnapshot(1L, 10d, 5d, 10d, 5d,
                3, 2, 1, 0, 0, 1,
                List.of(
                        new Participant("source:3", "source-3", "Latest", "editorial", "T2",
                                AT.minusSeconds(600)),
                        new Participant("source:2", "source-2", "Earlier", "editorial", "T1",
                                AT.minusSeconds(7200)),
                        new Participant("source:1", "source-1", "Signal", "signal", "T2",
                                AT.minusSeconds(300))));
        Mockito.when(heatService.heatForAll(AT)).thenReturn(Map.of(1L, snapshot));
        Mockito.when(events.findStoryById(1L)).thenReturn(Optional.of(story()));
        Mockito.when(events.listStoryReports(1L)).thenReturn(List.of(
                report("a-1", 1L, "source-2", 10, AT.minusSeconds(3600))));
        Mockito.when(events.findLatestHotRanking()).thenReturn(Optional.empty());

        new HotspotHotRankingService(events, heatService).compute(AT);

        Map<String, Object> entry = capturedEntry(events);
        Assert.assertEquals(List.of("Latest", "Earlier"), entry.get("sourceNames"));
    }

    @Test
    public void behindSourceMarksParticipantUncomparableAndHourlyIncomplete() {
        HotspotEventRepository events = Mockito.mock(HotspotEventRepository.class);
        HotspotPublicationRepository publications = Mockito.mock(HotspotPublicationRepository.class);
        Mockito.when(events.listSourceClocks()).thenReturn(List.of(
                new SourceClock("source-1", AT.minusSeconds(5 * 3600), 30)));
        Mockito.when(events.listStorySignalsSince(Mockito.any())).thenReturn(List.of(
                new StorySignalRecord(1L, "a-1", "source:source-1", "source-1",
                        "editorial", AT.minusSeconds(3600), AT.minusSeconds(10 * 86400)),
                new StorySignalRecord(1L, "a-2", "source:source-2", "source-2",
                        "signal", AT.minusSeconds(7200), AT.minusSeconds(10 * 86400))));
        Mockito.when(publications.findSource("source-1")).thenReturn(Optional.of(source(
                "source-1", ParticipationMode.EDITORIAL, Tier.T1)));
        Mockito.when(publications.findSource("source-2")).thenReturn(Optional.of(source(
                "source-2", ParticipationMode.HOT_SIGNAL, Tier.T2)));

        HotspotHeatService heatService = new HotspotHeatService(events, publications);
        HeatSnapshot snapshot = heatService.heatForAll(AT).get(1L);

        Assert.assertEquals(2, snapshot.participants());
        Assert.assertEquals(1, snapshot.behindParticipants());
        Assert.assertEquals(1, snapshot.uncomparable());
        Assert.assertEquals(0d, snapshot.heatPrevObs(), 0.0001d);
        Assert.assertTrue(snapshot.heatObs() < snapshot.heat());

        heatService.snapshotHourly(AT);
        ArgumentCaptor<Boolean> complete = ArgumentCaptor.forClass(Boolean.class);
        Mockito.verify(events).upsertStoryHeatHourly(
                Mockito.eq(1L), Mockito.any(), Mockito.anyDouble(),
                Mockito.eq(2), Mockito.eq("1"), complete.capture());
        Assert.assertFalse(complete.getValue());
    }

    private static Map<String, Object> capturedEntry(HotspotEventRepository events) {
        ArgumentCaptor<Object> entries = ArgumentCaptor.forClass(Object.class);
        Mockito.verify(events).insertHotRanking(
                Mockito.eq(AT), Mockito.eq(HotspotHotRankingService.RULE_VERSION),
                entries.capture(), Mockito.any(), Mockito.eq(true));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> list = (List<Map<String, Object>>) entries.getValue();
        Assert.assertEquals(1, list.size());
        return list.get(0);
    }

    private static HeatSnapshot snapshot(double heat, double heatPrev,
                                         double heatObs, double heatPrevObs,
                                         int uncomparable) {
        return new HeatSnapshot(1L, heat, heatPrev, heatObs, heatPrevObs,
                2, 1, 1, 0, uncomparable, 1,
                List.of(new Participant("source:source-1", "source-1", "Source 1",
                        "editorial", "T1", AT.minusSeconds(3600))));
    }

    private static Story story() {
        return Story.builder()
                .id(1L)
                .publicId("story-1")
                .title("Event")
                .firstReportAt(AT.minusSeconds(7200))
                .latestAt(AT.minusSeconds(3600))
                .build();
    }

    private static HotspotReportItem report(String articleId, long factId, String sourceId,
                                            int score, Instant timelineAt) {
        return HotspotReportItem.builder()
                .articleId(articleId)
                .title("Title " + articleId)
                .url("https://example.test/" + articleId)
                .factId(factId)
                .sourceId(sourceId)
                .sourceName("Source " + sourceId)
                .sourceTier(Tier.T2)
                .bodyMode("full")
                .score(BigDecimal.valueOf(score))
                .timelineAt(timelineAt)
                .publishedAt(timelineAt)
                .discoveredAt(timelineAt)
                .build();
    }

    private static Source source(String id, ParticipationMode mode, Tier tier) {
        return Source.builder()
                .id(id)
                .name("Source " + id)
                .participationMode(mode)
                .tier(tier)
                .createdAt(AT.minusSeconds(10 * 86400))
                .build();
    }
}
