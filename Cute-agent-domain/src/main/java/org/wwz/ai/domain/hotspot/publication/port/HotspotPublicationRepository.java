package org.wwz.ai.domain.hotspot.publication.port;

import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Optional;
import java.util.List;

public interface HotspotPublicationRepository {

    Optional<Article> findArticle(String articleId);

    Optional<Article> findArticleForUpdate(String articleId);

    Optional<Source> findSource(String sourceId);

    Optional<Analysis> findLatestAnalysis(String articleId);

    Optional<EditorialOverride> findOverride(String articleId);

    Optional<Publication> findPublication(String articleId);

    List<String> listArticleIdsBySource(String sourceId);

    Optional<Membership> findMembership(String articleId);

    List<SeatMember> listSeatMembers(long factId);

    void lockFacts(List<Long> factIds);

    void lockReportCandidatesShared();

    void updateSeat(String articleId, boolean seat);

    Instant minFoldableTimelineForFact(long factId, String excludeArticleId);

    void upsertPublication(Publication publication);

    void upsertSearchDocument(String articleId, String title, String summary,
                              String bodyText, String searchText);

    void deleteSearchDocument(String articleId);

    Optional<Instant> findFirstSelectedLedgerUpsertAt(String articleId);

    boolean hasDailyReportForWindowWithoutArticle(String articleId, LocalDate day, Instant effectiveAt);

    void incrementCacheVersion(String scope);

    void markGroupingComplete(String articleId, Instant groupedAt);

    boolean hasSelectedState(String articleId);

    record Membership(Long factId, Long storyId) {
    }

    record SeatMember(String articleId, String sourceId, BodyMode bodyMode, BigDecimal score,
                      Instant timelineAt, boolean seat, boolean holds, Tier sourceTier,
                      String publisherRole, String ownerEntityId, String factSubject) {
    }
}
