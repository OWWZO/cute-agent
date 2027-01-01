package org.wwz.ai.infrastructure.hotspot.content;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.content.HotspotTranslationRepository;
import org.wwz.ai.domain.hotspot.model.Analysis;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.operations.HotspotIngestRepository;
import org.wwz.ai.types.hotspot.enums.AnalysisOrigin;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.GroupingStatus;
import org.wwz.ai.types.hotspot.enums.ProcessingState;
import org.wwz.ai.types.hotspot.enums.Relevance;
import org.wwz.ai.types.hotspot.enums.TranslationOutcome;

import javax.sql.DataSource;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotContentRepositoryAdapter
        implements HotspotContentRepository, HotspotTranslationRepository, HotspotIngestRepository {

    private static final Pattern QUOTE_TWEET_ID = Pattern.compile("/status(?:es)?/([0-9]+)");

    private final JdbcTemplate jdbc;

    public HotspotContentRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public Optional<Article> findArticleByIdentityKey(String identityKey) {
        return one("SELECT * FROM feed_articles WHERE identity_key = ? LIMIT 1", identityKey);
    }

    @Override
    public Optional<Article> findArticleById(String articleId) {
        return one("SELECT * FROM feed_articles WHERE id = ? LIMIT 1", articleId);
    }

    private Optional<Article> one(String sql, String arg) {
        var rows = jdbc.query(sql, ARTICLE_MAPPER, arg);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void insertArticle(Article article) {
        jdbc.update("""
                INSERT INTO feed_articles (
                    id, source_id, identity_key, url, title, author, language,
                    published_at, published_at_claim, publication_time, discovered_at, source_updated_at,
                    timeline_at, backfill, backfill_reason, revision, content_hash, excerpt,
                    body_text, body_html, body_status, media, x_post, x_article, raw, cover,
                    grouped_at, processing_state, processing_error, processing_queued_at,
                    processing_attempts, processing_retry_at, processing_attempt_tag,
                    grouping_status, grouping_receipt_id, grouping_error,
                    selection_adds_value, selection_value_reason, created_at, updated_at
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                article.getId(), article.getSourceId(), article.getIdentityKey(), article.getUrl(),
                article.getTitle(), article.getAuthor(), article.getLanguage(),
                utc(article.getPublishedAt()), utc(article.getPublishedAtClaim()),
                article.getPublicationTime(), utc(article.getDiscoveredAt()),
                utc(article.getSourceUpdatedAt()), utc(article.getTimelineAt()),
                article.isBackfill(), article.getBackfillReason(), article.getRevision(),
                article.getContentHash(), article.getExcerpt(), article.getBodyText(), article.getBodyHtml(),
                value(article.getBodyStatus()), article.getMedia() == null ? "[]" : json(article.getMedia()),
                jsonOrNull(article.getXPost()), jsonOrNull(article.getXArticle()), jsonOrNull(article.getRaw()),
                jsonOrNull(article.getCover()), utc(article.getGroupedAt()),
                value(article.getProcessingState()), article.getProcessingError(),
                utc(article.getProcessingQueuedAt()), article.getProcessingAttempts(),
                utc(article.getProcessingRetryAt()), article.getProcessingAttemptTag(),
                value(article.getGroupingStatus()), article.getGroupingReceiptId(), article.getGroupingError(),
                article.getSelectionAddsValue(), article.getSelectionValueReason(),
                utc(article.getCreatedAt() == null ? Instant.now() : article.getCreatedAt()),
                utc(article.getUpdatedAt() == null ? Instant.now() : article.getUpdatedAt()));
    }

    @Override
    public void updateArticle(Article article) {
        jdbc.update("""
                UPDATE feed_articles SET
                    url=?, title=?, author=?, language=?, published_at=?, published_at_claim=?,
                    publication_time=?, discovered_at=?, source_updated_at=?, timeline_at=?,
                    backfill=?, backfill_reason=?, revision=?, content_hash=?, excerpt=?, body_text=?,
                    body_html=?, body_status=?, media=?, x_post=?, x_article=?, raw=?, cover=?,
                    grouped_at=?, processing_state=?, processing_error=?, processing_queued_at=?,
                    processing_attempts=?, processing_retry_at=?, processing_attempt_tag=?,
                    grouping_status=?, grouping_receipt_id=?, grouping_error=?,
                    selection_adds_value=?, selection_value_reason=?, updated_at=?
                WHERE id=?
                """,
                article.getUrl(), article.getTitle(), article.getAuthor(), article.getLanguage(),
                utc(article.getPublishedAt()), utc(article.getPublishedAtClaim()),
                article.getPublicationTime(), utc(article.getDiscoveredAt()),
                utc(article.getSourceUpdatedAt()), utc(article.getTimelineAt()),
                article.isBackfill(), article.getBackfillReason(), article.getRevision(),
                article.getContentHash(), article.getExcerpt(), article.getBodyText(), article.getBodyHtml(),
                value(article.getBodyStatus()), article.getMedia() == null ? "[]" : json(article.getMedia()),
                jsonOrNull(article.getXPost()), jsonOrNull(article.getXArticle()), jsonOrNull(article.getRaw()),
                jsonOrNull(article.getCover()), utc(article.getGroupedAt()),
                value(article.getProcessingState()), article.getProcessingError(),
                utc(article.getProcessingQueuedAt()), article.getProcessingAttempts(),
                utc(article.getProcessingRetryAt()), article.getProcessingAttemptTag(),
                value(article.getGroupingStatus()), article.getGroupingReceiptId(), article.getGroupingError(),
                article.getSelectionAddsValue(), article.getSelectionValueReason(),
                utc(article.getUpdatedAt() == null ? Instant.now() : article.getUpdatedAt()),
                article.getId());
    }

    @Override
    public void insertArticleRevision(String articleId, int revision, String contentHash,
                                      String title, String bodyText, Instant createdAt) {
        jdbc.update("""
                INSERT INTO feed_article_revisions (article_id, revision, content_hash, title, body_text, created_at)
                VALUES (?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE content_hash=VALUES(content_hash), title=VALUES(title), body_text=VALUES(body_text)
                """, articleId, revision, contentHash, title, bodyText, utc(createdAt));
    }

    @Override
    public void addArticleDiscovery(String articleId, String sourceId, String via, Instant discoveredAt) {
        jdbc.update("""
                INSERT IGNORE INTO ingest_discoveries (article_id, source_id, via, discovered_at)
                VALUES (?,?,?,?)
                """, articleId, sourceId, via, utc(discoveredAt));
    }

    @Override
    public Optional<Analysis> findLatestAnalysis(String articleId) {
        var rows = jdbc.query("SELECT * FROM feed_analyses WHERE article_id = ? ORDER BY id DESC LIMIT 1",
                ANALYSIS_MAPPER, articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void insertAnalysis(Analysis analysis) {
        jdbc.update("""
                INSERT INTO feed_analyses (
                    article_id, input_revision, origin, model, prompt_version, receipt_ids,
                    relevance, category, tags, subjects, title_zh, summary_zh, reason_zh,
                    score, selected, output, created_at
                ) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                """,
                analysis.getArticleId(), analysis.getInputRevision(), value(analysis.getOrigin()),
                analysis.getModel(), analysis.getPromptVersion(), jsonOrNull(analysis.getReceiptIds()),
                value(analysis.getRelevance()), analysis.getCategory(),
                analysis.getTags() == null ? "[]" : json(analysis.getTags()),
                analysis.getSubjects() == null ? "[]" : json(analysis.getSubjects()),
                analysis.getTitleZh(), analysis.getSummaryZh(), analysis.getReasonZh(),
                analysis.getScore(), analysis.getSelected(), jsonOrNull(analysis.getOutput()),
                utc(analysis.getCreatedAt() == null ? Instant.now() : analysis.getCreatedAt()));
    }

    @Override
    public int countJudgedBetween(Instant start, Instant end) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_analyses WHERE created_at >= ? AND created_at < ?",
                Integer.class, utc(start), utc(end));
        return count == null ? 0 : count;
    }

    @Override
    public List<PendingGrouping> listPendingGrouping(Instant createdBefore, int limit) {
        return jdbc.query("""
                SELECT a.id, s.participation_mode, a.revision
                FROM feed_articles a
                JOIN ingest_sources s ON s.id = a.source_id
                WHERE a.grouping_status = 'pending' AND a.created_at < ?
                  AND NOT EXISTS (
                    SELECT 1 FROM runtime_work_items j
                    WHERE j.queue IN ('events.group', 'events.group-signal')
                      AND j.status IN ('pending', 'running')
                      AND j.dedupe_key COLLATE utf8mb4_0900_ai_ci IN (CONCAT('group:', a.id, ':', a.revision),
                                           CONCAT('article:', a.id, ':', a.revision, ':group-signal'),
                                           a.id))
                  AND (
                    (s.participation_mode = 'editorial' AND a.processing_state = 'analyzed' AND EXISTS (
                        SELECT 1 FROM feed_analyses an
                        WHERE an.article_id = a.id AND an.input_revision = a.revision AND an.relevance = 'pass'))
                    OR (s.participation_mode = 'hot_signal' AND a.processing_state = 'skipped'
                        AND (a.backfill = 0 OR (a.published_at IS NOT NULL
                             AND TIMESTAMPDIFF(SECOND, a.published_at, a.discovered_at) <= 172800)))
                  )
                ORDER BY a.created_at, a.id
                LIMIT ?
                """, (rs, rowNum) -> new PendingGrouping(rs.getString(1),
                !"editorial".equalsIgnoreCase(rs.getString(2)), rs.getInt(3)), utc(createdBefore), limit);
    }

    @Override
    public List<String> listUnpublishedAnalyzedEditorial(Instant updatedBefore, int limit) {
        return jdbc.query("""
                SELECT a.id FROM feed_articles a
                JOIN ingest_sources s ON s.id = a.source_id
                JOIN feed_analyses an ON an.article_id = a.id AND an.input_revision = a.revision
                WHERE a.grouping_status = 'pending' AND a.processing_state = 'analyzed'
                  AND s.participation_mode = 'editorial' AND an.relevance = 'pass'
                  AND a.updated_at < ?
                  AND NOT EXISTS (SELECT 1 FROM feed_publications p WHERE p.article_id = a.id)
                ORDER BY an.selected DESC, a.updated_at, a.id
                LIMIT ?
                """, (rs, rowNum) -> rs.getString(1), utc(updatedBefore), limit);
    }

    @Override
    public List<String> listUnprocessedIds(Instant createdBefore, Instant now,
                                           Instant queuedStaleBefore, int limit) {
        return jdbc.queryForList("""
                SELECT a.id FROM feed_articles a
                WHERE (a.processing_state = 'new'
                  OR (a.processing_state = 'failed' AND a.processing_attempts < 12))
                  AND a.created_at < ?
                  AND (a.processing_retry_at IS NULL OR a.processing_retry_at <= ?)
                  AND (a.processing_queued_at IS NULL OR a.processing_queued_at < ?)
                  AND NOT EXISTS (
                    SELECT 1 FROM runtime_work_items j
                    WHERE j.queue IN ('content.analyze', 'content.extract-body', 'events.group-signal')
                      AND j.status IN ('pending', 'running')
                      AND j.dedupe_key COLLATE utf8mb4_0900_ai_ci IN (CONCAT('article:', a.id, ':', a.revision, ':analyze'),
                                           CONCAT('article:', a.id, ':', a.revision, ':extract'),
                                           CONCAT('article:', a.id, ':', a.revision, ':group-signal')))
                ORDER BY a.discovered_at ASC, a.id ASC
                LIMIT ?
                """, String.class, utc(createdBefore), utc(now), utc(queuedStaleBefore), limit);
    }

    @Override
    public List<String> listSelectedArticleIdsNeedingTranslation(int limit) {
        return jdbc.query("""
                SELECT a.id FROM feed_articles a
                JOIN feed_publications p ON p.article_id = a.id
                LEFT JOIN feed_content_variants t ON t.article_id = a.id AND t.lang = 'zh'
                LEFT JOIN runtime_work_items ta ON ta.work_class = 'translation' AND ta.article_id = a.id COLLATE utf8mb4_unicode_ci
                WHERE p.selected = 1 AND p.visibility = 'public'
                  AND (a.language IS NULL OR LOWER(a.language) NOT LIKE 'zh%')
                  AND (t.article_id IS NULL OR t.complete = 0)
                  AND (ta.article_id IS NULL OR ta.attempts < 3)
                ORDER BY p.timeline_at DESC
                LIMIT ?
                """, (rs, rowNum) -> rs.getString(1), limit);
    }

    @Override
    public Optional<TranslationRecord> find(String articleId, String lang, int revision) {
        var rows = jdbc.query("""
                SELECT article_id, lang, revision, title, body_html, body_text, complete, origin
                FROM feed_content_variants WHERE article_id=? AND lang=? AND revision=?
                """, (rs, rowNum) -> new TranslationRecord(
                rs.getString("article_id"), rs.getString("lang"), rs.getInt("revision"),
                rs.getString("title"), rs.getString("body_html"), rs.getString("body_text"),
                rs.getBoolean("complete"), rs.getString("origin")), articleId, lang, revision);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void save(TranslationRecord translation) {
        jdbc.update("""
                INSERT INTO feed_content_variants
                    (source_kind, source_key, locale, variant_kind, variant_text,
                     article_id, lang, revision, title, body_html, body_text, complete, origin)
                VALUES ('article', ?, ?, 'translation', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE revision=VALUES(revision), title=VALUES(title),
                    body_html=VALUES(body_html), body_text=VALUES(body_text),
                    complete=VALUES(complete), origin=VALUES(origin),
                    variant_text=VALUES(variant_text)
                """, translation.articleId(), translation.lang(), translation.bodyText(),
                translation.articleId(), translation.lang(), translation.revision(),
                translation.title(), translation.bodyHtml(), translation.bodyText(),
                translation.complete(), translation.origin());
    }

    @Override
    public Optional<AttemptRecord> findAttempt(String articleId) {
        var rows = jdbc.query("""
                SELECT article_id, revision, attempts, outcome, reason, updated_at
                FROM runtime_work_items WHERE work_class = 'translation' AND article_id=?
                """, (rs, rowNum) -> new AttemptRecord(rs.getString("article_id"),
                rs.getInt("revision"), rs.getInt("attempts"), rs.getString("outcome"),
                rs.getString("reason"), instant(rs.getObject("updated_at"))), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void saveAttempt(AttemptRecord attempt) {
        jdbc.update("""
                INSERT INTO runtime_work_items
                    (work_id, owner_user_id, source, work_class, state, attempt_count,
                     article_id, revision, attempts, outcome, reason, created_at, updated_at)
                VALUES (UUID(), NULL, 'scheduler', 'translation',
                        CASE WHEN ? IN ('succeeded', 'success', 'ok') THEN 'completed'
                             WHEN ? IN ('failed', 'error') THEN 'failed' ELSE 'queued' END,
                        ?, ?, ?, ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE revision=VALUES(revision), attempts=VALUES(attempts),
                    attempt_count=VALUES(attempt_count), state=VALUES(state),
                    outcome=VALUES(outcome), reason=VALUES(reason), updated_at=VALUES(updated_at)
                """, attempt.outcome(), attempt.outcome(), attempt.attempts(), attempt.articleId(),
                attempt.revision(), attempt.attempts(), attempt.outcome(), attempt.reason(),
                utc(attempt.updatedAt() == null ? Instant.now() : attempt.updatedAt()),
                utc(attempt.updatedAt() == null ? Instant.now() : attempt.updatedAt()));
    }

    @Override
    public Optional<QuoteTranslationRecord> findQuote(String tweetId) {
        var rows = jdbc.query("""
                SELECT tweet_id, text_hash, text_zh, origin FROM feed_content_variants WHERE tweet_id=?
                """, (rs, rowNum) -> new QuoteTranslationRecord(rs.getString("tweet_id"),
                rs.getString("text_hash"), rs.getString("text_zh"), rs.getString("origin")), tweetId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public void saveQuote(QuoteTranslationRecord translation) {
        jdbc.update("""
                INSERT INTO feed_content_variants
                    (source_kind, source_key, locale, variant_kind, variant_text,
                     tweet_id, text_hash, text_zh, origin)
                VALUES ('tweet', ?, 'zh', 'quote_translation', ?, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE text_hash=VALUES(text_hash), text_zh=VALUES(text_zh),
                    origin=VALUES(origin), variant_text=VALUES(variant_text)
                """, translation.tweetId(), translation.textZh(),
                translation.tweetId(), translation.textHash(), translation.textZh(), translation.origin());
    }

    @Override
    public List<QuotedPost> listQuotesNeedingTranslation(Instant since, int limit) {
        List<QuotedPost> out = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        jdbc.query("""
                SELECT a.x_post, qt.text_hash, qt.text_zh
                FROM feed_publications p
                JOIN feed_articles a ON a.id = p.article_id
                LEFT JOIN feed_content_variants qt
                  ON qt.tweet_id = JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.quoted.tweetId'))
                WHERE p.channel = 'x' AND p.selected = 1 AND p.visibility = 'public'
                  AND p.body_mode = 'full' AND p.discovered_at > ?
                  AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.quoted.text')), '') <> ''
                ORDER BY p.discovered_at DESC
                LIMIT ?
                """, rs -> {
            JSONObject post;
            try {
                post = JSON.parseObject(rs.getString("x_post"));
            } catch (RuntimeException e) {
                post = null;
            }
            JSONObject quoted = post == null ? null : post.getJSONObject("quoted");
            if (quoted == null) {
                return;
            }
            String tweetId = quoted.getString("tweetId");
            if (tweetId == null || tweetId.isBlank()) {
                String url = quoted.getString("url");
                if (url != null) {
                    Matcher matcher = QUOTE_TWEET_ID.matcher(url);
                    tweetId = matcher.find() ? matcher.group(1) : null;
                }
            }
            if (tweetId == null || tweetId.isBlank() || !seen.add(tweetId)) {
                return;
            }
            String hash = rs.getString("text_hash");
            String zh = rs.getString("text_zh");
            if (hash == null) {
                Optional<QuoteTranslationRecord> existing = findQuote(tweetId);
                if (existing.isPresent()) {
                    hash = existing.get().textHash();
                    zh = existing.get().textZh();
                }
            }
            out.add(new QuotedPost(tweetId, quoted.getString("text"), hash, zh,
                    findOwnQuoteTranslation(tweetId)));
        }, utc(since), limit);
        return out;
    }

    private String findOwnQuoteTranslation(String tweetId) {
        List<String> rows = jdbc.query("""
                SELECT tr.body_text FROM feed_articles o
                JOIN feed_content_variants tr ON tr.article_id = o.id AND tr.lang = 'zh'
                  AND tr.revision >= o.revision
                WHERE o.identity_key = ? AND tr.complete = 1
                  AND COALESCE(tr.body_text, '') <> ''
                  AND COALESCE(JSON_UNQUOTE(JSON_EXTRACT(o.x_article, '$.text')), '') = ''
                LIMIT 1
                """, (rs, rowNum) -> rs.getString(1), "x:" + tweetId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public void insertEvent(String client, String kind, String status, Object summary, String error) {
        jdbc.update("""
                INSERT INTO ingest_events (client, kind, status, summary, error)
                VALUES (?,?,?,?,?)
                """, client, kind, status, jsonOrNull(summary), error);
    }

    private static final RowMapper<Article> ARTICLE_MAPPER = (rs, rowNum) -> Article.builder()
            .id(rs.getString("id"))
            .sourceId(rs.getString("source_id"))
            .identityKey(rs.getString("identity_key"))
            .url(rs.getString("url"))
            .title(rs.getString("title"))
            .author(rs.getString("author"))
            .language(rs.getString("language"))
            .publishedAt(instant(rs.getObject("published_at")))
            .publishedAtClaim(instant(rs.getObject("published_at_claim")))
            .publicationTime(rs.getString("publication_time"))
            .discoveredAt(instant(rs.getObject("discovered_at")))
            .sourceUpdatedAt(instant(rs.getObject("source_updated_at")))
            .timelineAt(instant(rs.getObject("timeline_at")))
            .backfill(Boolean.TRUE.equals(rs.getObject("backfill")))
            .backfillReason(rs.getString("backfill_reason"))
            .revision(rs.getInt("revision"))
            .contentHash(rs.getString("content_hash"))
            .excerpt(rs.getString("excerpt"))
            .bodyText(rs.getString("body_text"))
            .bodyHtml(rs.getString("body_html"))
            .bodyStatus(parse(BodyStatus.class, rs.getString("body_status")))
            .media(parseJson(rs.getString("media")))
            .xPost(parseJson(rs.getString("x_post")))
            .xArticle(parseJson(rs.getString("x_article")))
            .raw(parseJson(rs.getString("raw")))
            .cover(parseJson(rs.getString("cover")))
            .groupedAt(instant(rs.getObject("grouped_at")))
            .processingState(parse(ProcessingState.class, rs.getString("processing_state")))
            .processingError(rs.getString("processing_error"))
            .processingQueuedAt(instant(rs.getObject("processing_queued_at")))
            .processingAttempts(rs.getInt("processing_attempts"))
            .processingRetryAt(instant(rs.getObject("processing_retry_at")))
            .processingAttemptTag(rs.getString("processing_attempt_tag"))
            .groupingStatus(parse(GroupingStatus.class, rs.getString("grouping_status")))
            .groupingReceiptId((Long) rs.getObject("grouping_receipt_id"))
            .groupingError(rs.getString("grouping_error"))
            .selectionAddsValue((Boolean) rs.getObject("selection_adds_value"))
            .selectionValueReason(rs.getString("selection_value_reason"))
            .createdAt(instant(rs.getObject("created_at")))
            .updatedAt(instant(rs.getObject("updated_at")))
            .build();

    private static final RowMapper<Analysis> ANALYSIS_MAPPER = (rs, rowNum) -> Analysis.builder()
            .id(rs.getLong("id"))
            .articleId(rs.getString("article_id"))
            .inputRevision(rs.getInt("input_revision"))
            .origin(parse(AnalysisOrigin.class, rs.getString("origin")))
            .model(rs.getString("model"))
            .promptVersion(rs.getString("prompt_version"))
            .receiptIds(parseJson(rs.getString("receipt_ids")))
            .relevance(parse(Relevance.class, rs.getString("relevance")))
            .category(rs.getString("category"))
            .tags(parseJson(rs.getString("tags")))
            .subjects(parseJson(rs.getString("subjects")))
            .titleZh(rs.getString("title_zh"))
            .summaryZh(rs.getString("summary_zh"))
            .reasonZh(rs.getString("reason_zh"))
            .score(rs.getBigDecimal("score"))
            .selected((Boolean) rs.getObject("selected"))
            .output(parseJson(rs.getString("output")))
            .createdAt(instant(rs.getObject("created_at")))
            .build();

    private static Object jsonOrNull(Object value) {
        return value == null ? null : json(value);
    }

    private static String json(Object value) {
        return JSON.toJSONString(value);
    }

    private static Object parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return JSON.parse(value);
        } catch (RuntimeException e) {
            return value;
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant instant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return null;
    }

    private static String value(Object enumValue) {
        if (enumValue == null) {
            return null;
        }
        try {
            return (String) enumValue.getClass().getMethod("value").invoke(enumValue);
        } catch (ReflectiveOperationException e) {
            return String.valueOf(enumValue);
        }
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(value) || String.valueOf(constant).equalsIgnoreCase(value)) {
                return constant;
            }
            try {
                if (value.equals(constant.getClass().getMethod("value").invoke(constant))) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // continue
            }
        }
        return null;
    }
}
