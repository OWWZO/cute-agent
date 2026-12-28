package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository.AdaptiveRow;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceHealth;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotSourceCadenceTest {

    private static final Instant NOW = Instant.parse("2026-12-26T04:25:00Z");

    @Test
    public void adaptiveIntervalsMatchOriginalCadenceRules() {
        HotspotSourceRepository repository = mock(HotspotSourceRepository.class);
        when(repository.listAdaptiveRows(NOW)).thenReturn(List.of(
                row(source("t1", Tier.T1, ParticipationMode.EDITORIAL, SourceKind.RSS, 60,
                        Map.of("feedUrl", "https://a.test/rss")), 2.0, false, false),
                row(source("rss", Tier.T2, ParticipationMode.EDITORIAL, SourceKind.RSS, 30,
                        Map.of("feedUrl", "https://b.test/rss")), 2.0, false, false),
                row(source("hot", Tier.T2, ParticipationMode.HOT_SIGNAL, SourceKind.X_SEARCH, 120,
                        Map.of("query", "ai")), 0.1, true, false),
                row(source("dormant", Tier.T2, ParticipationMode.EDITORIAL, SourceKind.RSS, 60,
                        Map.of("feedUrl", "https://c.test/rss")), 0.0, true, true),
                row(source("jina", Tier.T2, ParticipationMode.EDITORIAL, SourceKind.WEB_LIST, 30,
                        Map.of("url", "https://r.jina.ai/https://d.test/list")), 0.1, false, false),
                row(source("official", Tier.T1_5, ParticipationMode.EDITORIAL, SourceKind.RSS, 30,
                        Map.of("feedUrl", "https://e.test/rss", "publisherRole", "organization")),
                        0.0, true, true)));
        when(repository.updateInterval(any(), anyInt(), eq(NOW))).thenReturn(1);
        HotspotSourceCollectService service = service(repository, mockAdapter());

        int updated = service.adaptIntervals(NOW);

        Assert.assertEquals(6, updated);
        verify(repository).updateInterval("t1", 10, NOW);
        verify(repository).updateInterval("rss", 60, NOW);
        verify(repository).updateInterval("hot", 360, NOW);
        verify(repository).updateInterval("dormant", 1440, NOW);
        verify(repository).updateInterval("jina", 120, NOW);
        verify(repository).updateInterval("official", 60, NOW);
    }

    @Test
    public void successUsesConfiguredIntervalEvenWithoutNewItems() {
        Fixture f = new Fixture();
        when(f.repository.findById("s-1")).thenReturn(Optional.of(f.source));
        when(f.adapter.fetch(any(), anyBoolean())).thenReturn(SourceFetchResult.builder()
                .candidates(List.of()).cursor(Map.of("last", 1)).build());

        f.service.collect("s-1", false);

        Source updated = f.capturedUpdate();
        Assert.assertEquals(SourceHealth.OK, updated.getHealth());
        Assert.assertEquals(updated.getLastFetchAt().plus(Duration.ofMinutes(30)),
                updated.getNextFetchAt());
        Assert.assertEquals(0, updated.getFailCount());
    }

    @Test
    public void budgetFailureKeepsCountAndRetriesInFifteenMinutes() {
        Fixture f = new Fixture();
        f.source = withFailCount(f.source, 2, SourceHealth.DEGRADED);
        when(f.repository.findById("s-1")).thenReturn(Optional.of(f.source));
        when(f.adapter.fetch(any(), anyBoolean())).thenThrow(
                new HotspotException(HotspotErrorCode.BUDGET_EXHAUSTED, "budget"));

        f.service.collect("s-1", false);

        Source updated = f.capturedUpdate();
        Assert.assertEquals(2, updated.getFailCount());
        Assert.assertEquals(SourceHealth.DEGRADED, updated.getHealth());
        Assert.assertEquals(updated.getLastFetchAt().plus(Duration.ofMinutes(15)),
                updated.getNextFetchAt());
    }

    @Test
    public void genericFailuresBackOffWithOriginalFormulaAndThreshold() {
        Fixture f = new Fixture();
        when(f.repository.findById("s-1")).thenReturn(Optional.of(f.source));
        when(f.adapter.fetch(any(), anyBoolean())).thenThrow(new IllegalStateException("boom"));

        f.service.collect("s-1", false);

        Source first = f.capturedUpdate();
        Assert.assertEquals(1, first.getFailCount());
        Assert.assertEquals(SourceHealth.DEGRADED, first.getHealth());
        Assert.assertEquals(first.getLastFetchAt().plus(Duration.ofMinutes(60)),
                first.getNextFetchAt());

        Fixture fifth = new Fixture();
        fifth.source = withFailCount(fifth.source, 4, SourceHealth.OK);
        when(fifth.repository.findById("s-1")).thenReturn(Optional.of(fifth.source));
        when(fifth.adapter.fetch(any(), anyBoolean())).thenThrow(new IllegalStateException("boom"));

        fifth.service.collect("s-1", false);

        Source last = fifth.capturedUpdate();
        Assert.assertEquals(5, last.getFailCount());
        Assert.assertEquals(SourceHealth.FAILING, last.getHealth());
        Assert.assertEquals(last.getLastFetchAt().plus(Duration.ofMinutes(180)),
                last.getNextFetchAt());
    }

    @Test
    public void oneBadCandidateDoesNotFailWholeSource() {
        HotspotSourceRepository repository = mock(HotspotSourceRepository.class);
        HotspotArticleUpsertService articleService = mock(HotspotArticleUpsertService.class);
        HotspotSourceAdapter adapter = mockAdapter();
        Source source = Source.builder()
                .id("s-1").name("来源").kind(SourceKind.RSS).tier(Tier.T2)
                .participationMode(ParticipationMode.EDITORIAL)
                .intervalMinutes(30).enabled(true).health(SourceHealth.OK)
                .config(Map.of("feedUrl", "https://source.test/rss")).build();
        when(repository.findById("s-1")).thenReturn(Optional.of(source));
        when(repository.insertFetchRun(eq("s-1"), any())).thenReturn(1L);
        SourceCandidate bad = SourceCandidate.builder()
                .url("https://source.test/bad").title("bad").publishedAt(NOW).build();
        SourceCandidate good = SourceCandidate.builder()
                .url("https://source.test/good").title("good").publishedAt(NOW).build();
        when(adapter.fetch(any(), anyBoolean())).thenReturn(SourceFetchResult.builder()
                .candidates(List.of(bad, good)).cursor(Map.of()).build());
        when(articleService.upsert(any(), eq(bad), any()))
                .thenThrow(new IllegalStateException("bad candidate"));
        when(articleService.upsert(any(), eq(good), any()))
                .thenReturn(HotspotArticleUpsertService.UpsertResult.builder()
                        .created(true).build());
        HotspotSourceCollectService service = new HotspotSourceCollectService(repository,
                articleService, mock(HotspotJobQueuePort.class), List.of(adapter));

        var result = service.collect("s-1", false);

        Assert.assertEquals(1, result.getCreated());
        ArgumentCaptor<Source> captor = ArgumentCaptor.forClass(Source.class);
        verify(repository).update(captor.capture());
        Assert.assertEquals(SourceHealth.OK, captor.getValue().getHealth());
        Assert.assertEquals(0, captor.getValue().getFailCount());
    }

    @Test
    public void providerTimeoutsBackOffFurtherAfterRepeatedFailures() {
        Fixture f = new Fixture();
        f.source = withFailCount(f.source, 5, SourceHealth.FAILING);
        when(f.repository.findById("s-1")).thenReturn(Optional.of(f.source));
        when(f.adapter.fetch(any(), anyBoolean()))
                .thenThrow(new IllegalStateException("Connect timed out"));

        f.service.collect("s-1", false);

        Source updated = f.capturedUpdate();
        Assert.assertEquals(6, updated.getFailCount());
        // interval 30 分钟，连续失败第 6 次熔断到 3 倍间隔。
        Assert.assertEquals(updated.getLastFetchAt().plus(Duration.ofMinutes(90)),
                updated.getNextFetchAt());
    }

    @Test
    public void xCollectionLearnsNumericUserIdFromOwnPost() {
        HotspotSourceRepository repository = mock(HotspotSourceRepository.class);
        HotspotArticleUpsertService articleService = mock(HotspotArticleUpsertService.class);
        HotspotSourceAdapter adapter = mock(HotspotSourceAdapter.class);
        when(adapter.kind()).thenReturn(SourceKind.X_SEARCH);
        when(articleService.upsert(any(), any(), any()))
                .thenReturn(HotspotArticleUpsertService.UpsertResult.builder().build());
        Source xSource = Source.builder()
                .id("x-1").name("OpenAI").kind(SourceKind.X_SEARCH).tier(Tier.T1)
                .participationMode(ParticipationMode.EDITORIAL)
                .intervalMinutes(30).enabled(true).health(SourceHealth.OK)
                .config(Map.of("query", "from:openai -filter:replies")).build();
        when(repository.findById("x-1")).thenReturn(Optional.of(xSource));
        when(repository.insertFetchRun(eq("x-1"), any())).thenReturn(1L);
        SourceCandidate candidate = SourceCandidate.builder()
                .url("https://x.com/openai/status/123").title("t")
                .identityKey("x:123").bodyText("t").bodyStatus(BodyStatus.OK)
                .publishedAt(NOW)
                .xPost(Map.of("tweetId", "123", "handle", "openai", "authorUserId", "42"))
                .build();
        when(adapter.fetch(any(), anyBoolean())).thenReturn(SourceFetchResult.builder()
                .candidates(List.of(candidate)).cursor(Map.of()).build());
        HotspotSourceCollectService service = new HotspotSourceCollectService(repository,
                articleService, mock(HotspotJobQueuePort.class), List.of(adapter));

        service.collect("x-1", false);

        ArgumentCaptor<Source> captor = ArgumentCaptor.forClass(Source.class);
        verify(repository).update(captor.capture());
        Map<?, ?> config = (Map<?, ?>) captor.getValue().getConfig();
        Assert.assertEquals("42", config.get("xUserId"));
    }

    private static AdaptiveRow row(Source source, double perDay, boolean dormant14,
                                   boolean dormant30) {
        return new AdaptiveRow(source, perDay, dormant14, dormant30);
    }

    private static Source source(String id, Tier tier, ParticipationMode mode, SourceKind kind,
                                 int interval, Object config) {
        return Source.builder()
                .id(id).name(id).tier(tier).participationMode(mode).kind(kind)
                .intervalMinutes(interval).config(config).enabled(true).build();
    }

    private static Source withFailCount(Source source, int failCount, SourceHealth health) {
        return Source.builder()
                .id(source.getId()).name(source.getName()).kind(source.getKind())
                .tier(source.getTier()).participationMode(source.getParticipationMode())
                .intervalMinutes(source.getIntervalMinutes()).config(source.getConfig())
                .enabled(source.isEnabled()).failCount(failCount).health(health).build();
    }

    private static HotspotSourceAdapter mockAdapter() {
        HotspotSourceAdapter adapter = mock(HotspotSourceAdapter.class);
        when(adapter.kind()).thenReturn(SourceKind.RSS);
        return adapter;
    }

    private static HotspotSourceCollectService service(HotspotSourceRepository repository,
                                                       HotspotSourceAdapter adapter) {
        return new HotspotSourceCollectService(repository,
                mock(HotspotArticleUpsertService.class), mock(HotspotJobQueuePort.class),
                List.of(adapter));
    }

    private static final class Fixture {
        private final HotspotSourceRepository repository = mock(HotspotSourceRepository.class);
        private final HotspotSourceAdapter adapter = mockAdapter();
        private final HotspotSourceCollectService service = service(repository, adapter);
        private Source source = Source.builder()
                .id("s-1").name("来源").kind(SourceKind.RSS).tier(Tier.T2)
                .participationMode(ParticipationMode.EDITORIAL)
                .intervalMinutes(30).enabled(true).health(SourceHealth.OK)
                .config(Map.of("feedUrl", "https://source.test/rss")).build();

        private Fixture() {
            when(repository.insertFetchRun(eq("s-1"), any())).thenReturn(1L);
        }

        private Source capturedUpdate() {
            ArgumentCaptor<Source> captor = ArgumentCaptor.forClass(Source.class);
            verify(repository).update(captor.capture());
            return captor.getValue();
        }
    }
}
