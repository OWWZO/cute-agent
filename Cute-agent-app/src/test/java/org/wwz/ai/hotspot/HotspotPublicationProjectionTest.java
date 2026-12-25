package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.publication.HotspotSelectedSyncService;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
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
        Assert.assertFalse(publication.isEligible());
        Assert.assertFalse(publication.isSelected());
        Assert.assertFalse(publication.isIndexable());
        Assert.assertFalse(publication.isSeat() && publication.isSelected());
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
        verify(f.sync).sync("a-2");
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
        private Optional<Membership> membership = Optional.empty();
        private List<SeatMember> members = List.of();

        private Fixture() {
            when(repository.findOverride(any())).thenReturn(Optional.empty());
            when(repository.findPublication(any())).thenReturn(Optional.empty());
            when(repository.findMembership(any())).thenAnswer(inv -> membership);
            when(repository.listSeatMembers(anyLong())).thenAnswer(inv -> members);
        }

        private Publication rebuild() {
            when(repository.findArticle("a-1")).thenReturn(Optional.ofNullable(
                    article.getId().equals("a-1") ? article : article("a-1", source.getId()).build()));
            when(repository.findArticle("a-2")).thenReturn(Optional.ofNullable(
                    article.getId().equals("a-2") ? article : article("a-2", source.getId()).build()));
            when(repository.findSource(any())).thenReturn(Optional.of(source));
            String articleId = article.getId();
            when(repository.findLatestAnalysis(articleId)).thenReturn(Optional.of(analysis));
            service.rebuild(articleId);
            ArgumentCaptor<Publication> captor = ArgumentCaptor.forClass(Publication.class);
            verify(repository).upsertPublication(captor.capture());
            return captor.getValue();
        }
    }
}
