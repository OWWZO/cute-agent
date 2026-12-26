package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository.Membership;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository.SeatMember;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.PublicationChannel;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 发布投影关键分支：仅摘要 X 帖隐藏原文、分析撤回、每事实席位按代表优先级结算。
 */
public class HotspotPublicationProjectionTest {

    @Test
    public void summaryOnlyXPostSuppressesOriginalAndStripsImages() {
        Fixture f = new Fixture();
        f.source = source("x-search", SourceKind.X_SEARCH, Tier.T2);
        f.article = article("a-1", "x-search")
                .xPost(Map.of("tweetId", "100", "text", "OpenAI ships GPT-5.4"))
                .build();
        f.analysis = analysis("a-1", Map.of(
                "summaryOnly", true,
                "strippedImages", List.of("https://img.test/a.png")))
                .selected(true)
                .build();

        Publication publication = f.rebuild();

        Assert.assertEquals(PublicationChannel.X, publication.getChannel());
        Assert.assertTrue(publication.isSuppressOriginal());
        Assert.assertEquals(BodyMode.SUMMARY, publication.getBodyMode());
        Assert.assertFalse(publication.isSyndicate());
        Assert.assertEquals(List.of(), publication.getStrippedImages());
        Assert.assertNotNull(publication.getSummary());
    }

    @Test
    public void withdrawnAnalysisWithdrawsPublication() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of("withdrawn", true)).selected(true).build();

        Publication publication = f.rebuild();

        Assert.assertEquals(Visibility.WITHDRAWN, publication.getVisibility());
        Assert.assertTrue("池资格只由来源、相关性和文案决定，不随撤回改写", publication.isEligible());
        Assert.assertTrue(publication.isSelected());
        Assert.assertFalse(publication.isIndexable());
        Assert.assertTrue(publication.isSeat());
        verify(f.repository, never()).deleteSearchDocument("a-1");
    }

    @Test
    public void factSeatGoesToHigherPriorityRepresentative() {
        Fixture f = new Fixture();
        f.source = source("s-2", SourceKind.RSS, Tier.T2);
        f.article = article("a-2", "s-2").build();
        f.analysis = analysis("a-2", Map.of()).selected(true).build();
        f.membership = Optional.of(new Membership(10L, 20L));
        Instant earlier = Instant.now().minusSeconds(3600);
        f.members = List.of(
                new SeatMember("a-1", "s-1", BodyMode.FULL, new BigDecimal("90"), earlier,
                        true, true, Tier.T1, null, null, null),
                new SeatMember("a-2", "s-2", BodyMode.FULL, new BigDecimal("80"), Instant.now(),
                        true, true, Tier.T2, null, null, null));

        Publication publication = f.rebuild();

        Assert.assertFalse("T1 代表占席位，本条目让出席位", publication.isSeat());
        verify(f.repository).updateSeat("a-2", false);
        verify(f.sync).sync("a-2", false);
    }

    @Test
    public void undatedBackfillIsNotEligible() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").backfill(true).publishedAt(null).build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();

        Publication publication = f.rebuild();

        Assert.assertFalse(publication.isEligible());
        Assert.assertFalse(publication.isSelectionCandidate());
        Assert.assertFalse(publication.isSelected());
    }

    @Test
    public void visibleAfterUsesLedgerHistoryAndMissedDailyReportCheck() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();
        Instant prior = Instant.now().minusSeconds(30);
        when(f.repository.findFirstSelectedLedgerUpsertAt("a-1")).thenReturn(Optional.of(prior));
        when(f.repository.hasDailyReportForWindowWithoutArticle(any(), any(), any())).thenReturn(false);

        Publication publication = f.rebuild();

        Assert.assertEquals(prior, publication.getVisibleAfter());

        when(f.repository.hasDailyReportForWindowWithoutArticle(any(), any(), any())).thenReturn(true);
        Publication missed = f.rebuild();
        Assert.assertTrue(missed.getVisibleAfter().isAfter(prior));
    }

    @Test
    public void visibleAfterKeepsExistingSelectionTimestamp() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();
        Instant fixed = Instant.parse("2026-12-20T00:00:00Z");
        Publication existing = Publication.builder()
                .articleId("a-1")
                .selected(true)
                .visibleAfter(fixed)
                .revision(1)
                .title("OpenAI 发布 GPT-5.4")
                .summary("GPT-5.4 发布")
                .sourceId("s-1")
                .build();
        when(f.repository.findPublication("a-1")).thenReturn(Optional.of(existing));

        Publication publication = f.rebuild();

        Assert.assertEquals(fixed, publication.getVisibleAfter());
    }

    @Test
    public void rebuildLocksArticleAndFactsBeforeSeatSettlement() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();
        f.membership = Optional.of(new Membership(10L, 20L));
        f.members = List.of(
                new SeatMember("a-1", "s-1", BodyMode.FULL, new BigDecimal("86.3"),
                        Instant.now(), true, true, Tier.T1, null, null, null));

        f.rebuild();

        verify(f.repository).findArticleForUpdate("a-1");
        verify(f.repository).lockFacts(List.of(10L));
        verify(f.repository).lockReportCandidatesShared();
    }

    @Test
    public void explicitNullScoreOverrideClearsAnalysisScore() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();
        JSONObject fields = new JSONObject();
        fields.put("score", null);
        f.override = Optional.of(EditorialOverride.builder()
                .articleId("a-1")
                .fields(fields)
                .version(1)
                .build());

        Publication publication = f.rebuild();

        Assert.assertNull(publication.getScore());
    }

    @Test
    public void strippedImagesOnSummaryNewsDoNotCountAsReduced() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of(
                "strippedImages", List.of("https://img.test/new.png")))
                .selected(true)
                .build();
        Publication projected = f.rebuild();
        f.existing = projected.toBuilder()
                .strippedImages(List.of())
                .bodyMode(BodyMode.SUMMARY)
                .selected(true)
                .build();
        when(f.repository.findPublication("a-1")).thenReturn(Optional.of(f.existing));

        HotspotPublicationService.RebuildOutcome outcome = f.rebuildDetailed();

        Assert.assertFalse(outcome.reduced());
    }

    @Test
    public void changeKindIsDetailOnFirstSelectionAndContentAfterwards() {
        Fixture f = new Fixture();
        f.source = source("s-1", SourceKind.RSS, Tier.T1);
        f.article = article("a-1", "s-1").build();
        f.analysis = analysis("a-1", Map.of()).selected(true).build();
        Publication projected = f.rebuild();
        Publication waiting = projected.toBuilder()
                .selected(false)
                .reason(null)
                .indexable(false)
                .visibleAfter(null)
                .build();
        f.existing = waiting;
        when(f.repository.findPublication("a-1")).thenReturn(Optional.of(waiting));
        when(f.repository.hasSelectedState("a-1")).thenReturn(false);

        HotspotPublicationService.RebuildOutcome first = f.rebuildDetailed();

        Assert.assertTrue(first.changed());
        Assert.assertEquals("detail", first.changeKind());

        f.existing = projected.toBuilder().title("OpenAI 发布 GPT-5.4（更新）").build();
        when(f.repository.findPublication("a-1")).thenReturn(Optional.of(f.existing));
        when(f.repository.hasSelectedState("a-1")).thenReturn(true);

        HotspotPublicationService.RebuildOutcome later = f.rebuildDetailed();

        Assert.assertTrue(later.changed());
        Assert.assertEquals("content", later.changeKind());
    }

    private static Source source(String id, SourceKind kind, Tier tier) {
        return Source.builder()
                .id(id)
                .name("来源-" + id)
                .kind(kind)
                .tier(tier)
                .participationMode(ParticipationMode.EDITORIAL)
                .siteFulltext(true)
                .syndicateFulltext(true)
                .enabled(true)
                .build();
    }

    private static Article.ArticleBuilder article(String id, String sourceId) {
        Instant now = Instant.now();
        return Article.builder()
                .id(id)
                .sourceId(sourceId)
                .url("https://source.test/" + id)
                .title("OpenAI 发布 GPT-5.4")
                .language("zh")
                .publishedAt(now.minusSeconds(600))
                .discoveredAt(now.minusSeconds(300))
                .timelineAt(now.minusSeconds(300))
                .bodyText("正文内容")
                .bodyStatus(BodyStatus.OK)
                .revision(1)
                .groupingStatus(GroupingStatus.COMPLETE)
                .selectionAddsValue(true);
    }

    private static Analysis.AnalysisBuilder analysis(String articleId, Map<String, Object> output) {
        return Analysis.builder()
                .id(1L)
                .articleId(articleId)
                .inputRevision(1)
                .relevance(Relevance.PASS)
                .titleZh("OpenAI 发布 GPT-5.4")
                .summaryZh("GPT-5.4 发布")
                .reasonZh("值得关注")
                .score(new BigDecimal("86.25"))
                .tags(List.of("openai"))
                .subjects(List.of("OpenAI"))
                .output(output)
                .createdAt(Instant.now().minusSeconds(400));
    }

    private static final class Fixture {
        private final HotspotPublicationRepository repository = mock(HotspotPublicationRepository.class);
        private final HotspotSelectedSyncService sync = mock(HotspotSelectedSyncService.class);
        private final HotspotPublicationService service = new HotspotPublicationService(repository, sync);
        private Source source;
        private Article article;
        private Analysis analysis;
        private Optional<EditorialOverride> override = Optional.empty();
        private Optional<Membership> membership = Optional.empty();
        private List<SeatMember> members = List.of();
        private Publication existing;

        private Fixture() {
            when(repository.findOverride(any())).thenAnswer(inv -> override);
            when(repository.findPublication(any())).thenAnswer(inv -> Optional.ofNullable(existing));
            when(repository.findMembership(any())).thenAnswer(inv -> membership);
            when(repository.listSeatMembers(anyLong())).thenAnswer(inv -> members);
        }

        private Publication rebuild() {
            return rebuildDetailed().publication();
        }

        private HotspotPublicationService.RebuildOutcome rebuildDetailed() {
            when(repository.findArticleForUpdate("a-1")).thenReturn(Optional.ofNullable(
                    article.getId().equals("a-1") ? article : article("a-1", source.getId()).build()));
            when(repository.findArticleForUpdate("a-2")).thenReturn(Optional.ofNullable(
                    article.getId().equals("a-2") ? article : article("a-2", source.getId()).build()));
            when(repository.findSource(any())).thenReturn(Optional.of(source));
            String articleId = article.getId();
            when(repository.findLatestAnalysis(articleId)).thenReturn(Optional.of(analysis));
            return service.rebuildDetailed(articleId, null);
        }
    }
}
