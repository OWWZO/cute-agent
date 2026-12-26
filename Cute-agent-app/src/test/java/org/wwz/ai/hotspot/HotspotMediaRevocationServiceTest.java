package org.wwz.ai.hotspot;

import org.junit.Test;
import org.wwz.ai.application.hotspot.publication.HotspotMediaRevocationService;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaDisplayRepository;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

public class HotspotMediaRevocationServiceTest {

    private static final String IMAGE = "https://img.test/cover.png";
    private static final String HASH = HotspotJson.sha256(IMAGE);

    @Test
    public void stoppingUnsharedMediaRevokesIt() {
        Fixture f = new Fixture();
        when(f.repository.listDisplays("a-1")).thenReturn(Map.of(HASH, IMAGE));
        when(f.repository.listDisplayedHashesElsewhere(anyCollection(), eq("a-1")))
                .thenReturn(Set.of());

        f.service.recordShownMedia("a-1", article().build(), false, true,
                List.of(), Instant.parse("2026-12-26T00:00:00Z"));

        verify(f.repository).deleteDisplays("a-1", List.of(HASH));
        verify(f.repository).revoke(eq(List.of(HASH)),
                eq(Instant.parse("2026-12-26T00:00:00Z").plusSeconds(60L * 24 * 3600)));
    }

    @Test
    public void stoppingSharedMediaKeepsItUnrevoked() {
        Fixture f = new Fixture();
        when(f.repository.listDisplays("a-1")).thenReturn(Map.of(HASH, IMAGE));
        when(f.repository.listDisplayedHashesElsewhere(anyCollection(), eq("a-1")))
                .thenReturn(Set.of(HASH));

        f.service.recordShownMedia("a-1", article().build(), false, true,
                List.of(), Instant.now());

        verify(f.repository).deleteDisplays("a-1", List.of(HASH));
        verify(f.repository, never()).revoke(anyCollection(), any());
    }

    @Test
    public void startingToShowMediaClearsRevocation() {
        Fixture f = new Fixture();
        when(f.repository.listDisplays("a-1")).thenReturn(Map.of());

        f.service.recordShownMedia("a-1",
                article().cover(Map.of("url", IMAGE)).build(), true, true,
                List.of(), Instant.now());

        verify(f.repository).insertDisplays("a-1", Map.of(HASH, IMAGE));
        verify(f.repository).deleteRevocations(Set.of(HASH));
    }

    @Test
    public void strippedMediaIsNotRecordedAsShown() {
        Fixture f = new Fixture();
        when(f.repository.listDisplays("a-1")).thenReturn(Map.of());
        when(f.repository.listTranslationBodyHtml("a-1", 1)).thenReturn(List.of());
        Article article = article()
                .bodyHtml("<p>正文</p><img src=\"" + IMAGE + "\">")
                .build();

        f.service.recordShownMedia("a-1", article, true, true,
                List.of(IMAGE), Instant.now());

        verify(f.repository, never()).insertDisplays(anyString(), any());
    }

    private static Article.ArticleBuilder article() {
        return Article.builder()
                .id("a-1")
                .sourceId("s-1")
                .revision(1)
                .bodyHtml("<p>正文</p>");
    }

    private static final class Fixture {
        private final HotspotMediaDisplayRepository repository =
                mock(HotspotMediaDisplayRepository.class);
        private final HotspotMediaRevocationService service =
                new HotspotMediaRevocationService(repository);

        private Fixture() {
            when(repository.listTranslationBodyHtml(anyString(), anyInt()))
                    .thenReturn(List.of());
        }
    }
}
