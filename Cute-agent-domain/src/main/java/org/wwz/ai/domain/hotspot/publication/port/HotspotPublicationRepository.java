package org.wwz.ai.domain.hotspot.publication.port;

import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;

import java.util.Optional;

public interface HotspotPublicationRepository {

    Optional<Article> findArticle(String articleId);

    Optional<Source> findSource(String sourceId);

    Optional<Analysis> findLatestAnalysis(String articleId);

    Optional<EditorialOverride> findOverride(String articleId);

    Optional<Publication> findPublication(String articleId);

    void upsertPublication(Publication publication);

    void upsertSearchDocument(String articleId, String title, String summary,
                              String bodyText, String searchText);

    void incrementCacheVersion(String scope);
}
