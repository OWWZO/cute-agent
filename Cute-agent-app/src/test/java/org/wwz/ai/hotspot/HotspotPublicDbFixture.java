package org.wwz.ai.hotspot;

import org.springframework.jdbc.core.JdbcTemplate;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 公开出口数据库测试夹具：只写入公开投影测试所需的最小行。
 */
public class HotspotPublicDbFixture {

    private final JdbcTemplate jdbc;

    public HotspotPublicDbFixture(DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    public void insertSource(String id, String name, boolean syndicateFulltext) {
        jdbc.update("""
                INSERT INTO hotspot_source
                    (id, name, kind, config, tags, tier, participation_mode,
                     site_fulltext, syndicate_fulltext, enabled, health)
                VALUES (?, ?, 'rss', '{}', '[]', 'T1', 'editorial', 1, ?, 1, 'ok')
                """, id, name, syndicateFulltext ? 1 : 0);
    }

    public void insertArticle(String id, String sourceId, String title, String url,
                              String bodyText, String bodyHtml, Instant publishedAt) {
        Instant discovered = publishedAt.plusSeconds(60);
        Instant timeline = publishedAt.plusSeconds(120);
        jdbc.update("""
                INSERT INTO hotspot_article
                    (id, source_id, identity_key, url, title, published_at, discovered_at,
                     timeline_at, body_text, body_html, media, processing_state, grouping_status)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, '[]', 'published', 'done')
                """, id, sourceId, "src:" + id, url, title, utc(publishedAt), utc(discovered),
                utc(timeline), bodyText, bodyHtml);
    }

    public void insertStory(long id, String publicId, String title, String digest,
                            Instant latestAt) {
        jdbc.update("""
                INSERT INTO hotspot_story
                    (id, public_id, title, first_report_at, latest_at, digest,
                     digest_updated_at, summary, version, origin)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 1, 'model')
                """, id, publicId, title, utc(latestAt.minusSeconds(3600)), utc(latestAt),
                digest, utc(latestAt), digest);
    }

    public void insertFact(long id, String publicId, long storyId, String title) {
        jdbc.update("""
                INSERT INTO hotspot_fact (id, public_id, story_id, title)
                VALUES (?, ?, ?, ?)
                """, id, publicId, storyId, title);
    }

    public void insertPublication(String articleId, String sourceId, String visibility,
                                  boolean selected, boolean eligible, String title,
                                  String summary, String reason, String category, double score,
                                  Instant publishedAt, Long storyId, Long factId,
                                  String bodyMode, boolean syndicate, boolean indexable,
                                  String url) {
        Instant discovered = publishedAt.plusSeconds(60);
        Instant timeline = publishedAt.plusSeconds(120);
        jdbc.update("""
                INSERT INTO hotspot_publication
                    (article_id, revision, visibility, eligible, selected, seat, title,
                     original_title, summary, reason, category, tags, score, source_id,
                     channel, first_party, url, published_at, discovered_at, timeline_at,
                     sort_at, visible_after, body_mode, suppress_original, syndicate, indexable,
                     story_id, fact_id, search_text)
                VALUES (?, 1, ?, ?, ?, ?, ?, ?, ?, ?, ?, '["openai"]', ?, ?, 'news', 0, ?,
                        ?, ?, ?, ?, ?, ?, 0, ?, ?, ?, ?, ?)
                """, articleId, visibility, eligible ? 1 : 0, selected ? 1 : 0, selected ? 1 : 0,
                title, "Original " + title, summary, reason, category, score, sourceId, url,
                utc(publishedAt), utc(discovered), utc(timeline), utc(timeline),
                selected ? utc(timeline) : null, bodyMode,
                syndicate ? 1 : 0, indexable ? 1 : 0, storyId, factId, title + " " + summary);
        if (factId != null) {
            jdbc.update("""
                    INSERT INTO hotspot_fact_article (fact_id, article_id, role, evidence, manual)
                    VALUES (?, ?, 'primary', '{}', 0)
                    """, factId, articleId);
        }
    }

    public void updateVisibility(String articleId, String visibility, boolean eligible) {
        jdbc.update("UPDATE hotspot_publication SET visibility = ?, eligible = ?"
                + " WHERE article_id = ?", visibility, eligible ? 1 : 0, articleId);
    }

    public void insertDailyReport(String date, String contentJson, Instant generatedAt) {
        Instant windowEnd = ReportCalendarSupport.beijingAt(date, 8, 0);
        Instant windowStart = windowEnd.minusSeconds(24 * 3600);
        jdbc.update("""
                INSERT INTO hotspot_report
                    (kind, `key`, window_start, window_end, content, generated_at, revision)
                VALUES ('daily', ?, ?, ?, ?, ?, 1)
                """, date, utc(windowStart), utc(windowEnd), contentJson, utc(generatedAt));
    }

    public void insertHotRanking(String entriesJson, Instant computedAt) {
        jdbc.update("""
                INSERT INTO hotspot_hot_ranking
                    (computed_at, rule_version, entries, evidence, published)
                VALUES (?, 'rule-v1', ?, '{}', 1)
                """, utc(computedAt), entriesJson);
    }

    public JdbcTemplate jdbc() {
        return jdbc;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static final class ReportCalendarSupport {
        private static Instant beijingAt(String date, int hour, int minute) {
            return java.time.LocalDate.parse(date).atTime(hour, minute)
                    .atZone(java.time.ZoneId.of("Asia/Shanghai")).toInstant();
        }
    }
}
