package org.wwz.ai.hotspot;

import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.application.hotspot.admin.HotspotAdminContentService;
import org.wwz.ai.application.hotspot.admin.HotspotAuditService;
import org.wwz.ai.application.hotspot.job.HotspotQueues;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.reports.HotspotReportClassificationCorrector;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminRepository;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotAdminContentServiceTest {

    @Test
    public void contentCorrectionQueuesStoryDigest() {
        Fixture f = new Fixture();
        f.after = f.after.toBuilder().revision(2).build();

        f.service.override("a-1", body(Map.of("title", "人工标题")), "admin", "req-1");

        verify(f.queue).enqueue(eq(HotspotQueues.EVENTS_DIGEST), eq("story:99"),
                any(), eq(0), eq(5), any());
        verify(f.corrector, never()).correct(anyString(), anyString());
    }

    @Test
    public void classificationOnlyCorrectionDoesNotQueueDigest() {
        Fixture f = new Fixture();
        f.after = f.after.toBuilder().revision(2).build();

        f.service.override("a-1", body(Map.of("category", "ai-models")), "admin", "req-2");

        verify(f.corrector).correct("a-1", "人工纠正");
        verify(f.queue, never()).enqueue(anyString(), anyString(), any(), anyInt(), anyInt(), any());
    }

    @Test
    public void seoDecisionRebuildsPublicationProjection() {
        Fixture f = new Fixture();

        f.service.seo("a-1", Map.of("indexed", true, "reason", "标记索引"),
                "admin", "req-3");

        verify(f.publications, atLeastOnce()).findArticleForUpdate("a-1");
        verify(f.admin).updatePublicationSeo(eq("a-1"), eq(true), any());
        verify(f.publicationService).rebuild("a-1");
    }

    @Test
    public void overrideKeepsExplicitNullScore() {
        Fixture f = new Fixture();
        f.after = f.after.toBuilder().revision(2).build();
        Map<String, Object> fields = new HashMap<>();
        fields.put("score", null);

        f.service.override("a-1", body(fields), "admin", "req-4");

        ArgumentCaptor<Object> captor = ArgumentCaptor.forClass(Object.class);
        verify(f.admin).upsertOverride(eq("a-1"), captor.capture(), any(), anyString(), anyString(),
                eq(0), any());
        Map<?, ?> saved = (Map<?, ?>) captor.getValue();
        assertTrue(saved.containsKey("score"));
        assertNull(saved.get("score"));
    }

    @Test
    public void overrideRejectsNullForNonNullableField() {
        Fixture f = new Fixture();
        Map<String, Object> fields = new HashMap<>();
        fields.put("title", null);

        try {
            f.service.override("a-1", body(fields), "admin", "req-5");
            fail("expected invalid request");
        } catch (HotspotException e) {
            assertEquals(HotspotErrorCode.INVALID_REQUEST, e.getErrorCode());
        }
    }

    @Test
    public void overrideRejectsOverlongTitleAndTooManyTags() {
        Fixture f = new Fixture();
        try {
            f.service.override("a-1", body(Map.of("title", "标".repeat(301))), "admin", "req-6");
            fail("expected invalid request");
        } catch (HotspotException e) {
            assertEquals(HotspotErrorCode.INVALID_REQUEST, e.getErrorCode());
        }
        java.util.List<String> tags = new java.util.ArrayList<>();
        for (int i = 0; i < 21; i++) {
            tags.add("tag-" + i);
        }
        try {
            f.service.override("a-1", body(Map.of("tags", tags)), "admin", "req-7");
            fail("expected invalid request");
        } catch (HotspotException e) {
            assertEquals(HotspotErrorCode.INVALID_REQUEST, e.getErrorCode());
        }
    }

    private static Map<String, Object> body(Map<String, Object> fields) {
        return Map.of("version", 0, "reason", "人工纠正", "fields", fields);
    }

    private static final class Fixture {
        private final HotspotAdminRepository admin = mock(HotspotAdminRepository.class);
        private final HotspotContentRepository content = mock(HotspotContentRepository.class);
        private final HotspotPublicationRepository publications =
                mock(HotspotPublicationRepository.class);
        private final HotspotPublicationService publicationService =
                mock(HotspotPublicationService.class);
        private final HotspotJobQueuePort queue = mock(HotspotJobQueuePort.class);
        private final HotspotReportClassificationCorrector corrector =
                mock(HotspotReportClassificationCorrector.class);
        private final HotspotAdminContentService service = new HotspotAdminContentService(
                admin, content, publications, publicationService,
                mock(HotspotAuditService.class), queue);
        private Publication before = Publication.builder()
                .articleId("a-1")
                .revision(1)
                .storyId(99L)
                .build();
        private Publication after = Publication.builder()
                .articleId("a-1")
                .revision(1)
                .storyId(99L)
                .build();

        private Fixture() {
            service.setReportClassificationCorrector(corrector);
            Article article = Article.builder().id("a-1").sourceId("s-1").title("原标题").build();
            when(content.findArticleById("a-1")).thenReturn(Optional.of(
                    article));
            when(publications.findArticleForUpdate("a-1")).thenReturn(Optional.of(article));
            when(publications.findOverride("a-1")).thenReturn(Optional.empty());
            when(admin.upsertOverride(eq("a-1"), any(), any(), anyString(), anyString(),
                    eq(0), any())).thenReturn(true);
            when(publicationService.rebuild("a-1")).thenAnswer(inv -> after);
            when(publications.findPublication("a-1"))
                    .thenReturn(Optional.of(before), Optional.of(after));
        }
    }
}
