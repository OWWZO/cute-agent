package org.wwz.ai.domain.hotspot.content;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface HotspotTranslationRepository {

    Optional<TranslationRecord> find(String articleId, String lang, int revision);

    void save(TranslationRecord translation);

    Optional<AttemptRecord> findAttempt(String articleId);

    void saveAttempt(AttemptRecord attempt);

    Optional<QuoteTranslationRecord> findQuote(String tweetId);

    void saveQuote(QuoteTranslationRecord translation);

    List<QuotedPost> listQuotesNeedingTranslation(Instant since, int limit);

    record TranslationRecord(String articleId, String lang, int revision, String title,
                             String bodyHtml, String bodyText, boolean complete, String origin) {
    }

    record AttemptRecord(String articleId, int revision, int attempts, String outcome,
                         String reason, Instant updatedAt) {
    }

    record QuoteTranslationRecord(String tweetId, String textHash, String textZh, String origin) {
    }

    record QuotedPost(String tweetId, String text, String textHash, String textZh, String ownZh) {
    }
}
