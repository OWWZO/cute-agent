package org.wwz.ai.infrastructure.hotspot.publication;

import com.alibaba.fastjson.JSON;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.ItemQuery;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * 公开读取层共享的列、行映射与 JSON 辅助，确保站点 API 与 API v1/RSS 看到同一份公开投影。
 */
public final class HotspotPublicSql {

    public static final String ITEM_FROM = """
            FROM hotspot_publication p
            JOIN hotspot_source s ON s.id = p.source_id
            LEFT JOIN hotspot_article a ON a.id = p.article_id
            LEFT JOIN hotspot_fact f ON f.id = p.fact_id
            LEFT JOIN hotspot_story st ON st.id = COALESCE(p.story_id, f.story_id)
                AND st.merged_into IS NULL
            """;

    public static final String ITEM_COLUMNS = """
            SELECT p.article_id, p.title, p.original_title, p.summary, p.reason, p.category,
                   p.tags, p.score, p.selected, p.seat, p.backfill, p.eligible, p.visibility, p.body_mode,
                   p.suppress_original, p.stripped_images, p.syndicate, p.indexable, p.source_id,
                   p.analysis_id,
                   s.name AS source_name, s.kind AS source_kind, s.tier AS source_tier,
                   s.icon_url AS source_icon,
                   s.participation_mode,
                   JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.publisherRole')) AS publisher_role,
                   s.owner_entity_id, f.subject AS fact_subject, f.action AS fact_action,
                   f.object AS fact_object,
                   CASE WHEN p.suppress_original = 1 THEN NULL
                        ELSE f.conditions END AS fact_conditions,
                   CASE WHEN p.suppress_original = 1 THEN NULL ELSE (
                       SELECT fa.evidence FROM hotspot_fact_article fa
                       WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id
                       ORDER BY CASE fa.role WHEN 'primary' THEN 0 WHEN 'report' THEN 1 ELSE 2 END,
                         fa.fact_id LIMIT 1
                   ) END AS fact_evidence,
                   CASE WHEN p.suppress_original = 1 THEN NULL ELSE (
                       SELECT JSON_EXTRACT(an.output, '$.fact')
                       FROM hotspot_analysis an WHERE an.id = p.analysis_id
                   ) END AS fact_structured,
                   p.channel, p.first_party, p.url, p.published_at,
                   a.publication_time,
                   CASE WHEN p.published_at = a.published_at
                             AND CHAR_LENGTH(a.publication_time) = 10
                        THEN a.publication_time END AS published_day,
                   p.discovered_at, p.timeline_at, p.sort_at, p.visible_after,
                   a.title AS article_title, a.author, a.language, a.revision AS article_revision,
                   a.body_text, a.body_html, a.body_status,
                   CASE WHEN p.suppress_original = 1 THEN NULL ELSE a.x_post END AS x_post,
                   CASE WHEN p.body_mode = 'full'
                        THEN JSON_REMOVE(a.x_article, '$.html') END AS x_article,
                   CASE WHEN p.body_mode = 'full'
                        THEN JSON_UNQUOTE(JSON_EXTRACT(a.x_article, '$.html')) END AS x_article_html,
                   CASE WHEN p.suppress_original = 0 AND s.kind = 'x_search' AND (
                       (JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.xUserId')) IS NOT NULL
                        AND JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.authorUserId')) IS NOT NULL
                        AND JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.xUserId'))
                            = JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.authorUserId')))
                       OR ((JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.xUserId')) IS NULL
                            OR JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.authorUserId')) IS NULL)
                           AND LOWER(SUBSTRING(REGEXP_SUBSTR(JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.query')),
                               'from:[A-Za-z0-9_]{1,15}', 1, 1, 'i'), 6))
                               = LOWER(NULLIF(JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.handle')), '')))
                   ) THEN s.icon_url END AS author_avatar_url,
                   a.cover, a.media, st.public_id AS story_public_id, st.title AS story_title,
                   COALESCE(p.story_id, f.story_id) AS resolved_story_id, p.fact_id,
                   f.public_id AS fact_public_id, p.revision, p.search_text,
                   p.seo_indexed_at,
                   CASE WHEN p.fact_id IS NOT NULL
                        AND NOT EXISTS (SELECT 1 FROM hotspot_analysis ca
                                        WHERE ca.id = p.analysis_id
                                          AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                        THEN COALESCE((SELECT fa.role FROM hotspot_fact_article fa
                                       WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id
                                       ORDER BY CASE fa.role WHEN 'primary' THEN 0 WHEN 'report' THEN 1 ELSE 2 END,
                                         fa.fact_id LIMIT 1), 'mention')
                        ELSE 'mention' END AS fact_role,
                   (st.id IS NOT NULL AND (
                       SELECT COUNT(DISTINCT p2.source_id)
                       FROM hotspot_fact f2
                       JOIN hotspot_fact_article fa2 ON fa2.fact_id = f2.id
                       JOIN hotspot_publication p2 ON p2.article_id = fa2.article_id
                       JOIN hotspot_source s2 ON s2.id = p2.source_id
                       WHERE f2.story_id = st.id
                         AND p2.visibility = 'public'
                         AND s2.participation_mode = 'editorial'
                         AND (p2.selected = 0 OR p2.visible_after <= NOW(3))
                   ) >= 2) AS story_indexable,
                   EXISTS (SELECT 1 FROM hotspot_editorial_override o
                           WHERE o.article_id = p.article_id AND o.visibility = 'withdrawn')
                       AS has_withdrawn_override
            """ + ITEM_FROM;

    private HotspotPublicSql() {
    }

    public static PublicItem mapItem(ResultSet rs) throws SQLException {
        return PublicItem.builder()
                .articleId(rs.getString("article_id"))
                .title(rs.getString("title"))
                .originalTitle(rs.getString("original_title"))
                .summary(rs.getString("summary"))
                .reason(rs.getString("reason"))
                .category(rs.getString("category"))
                .tags(stringList(parseJson(rs.getString("tags"))))
                .score(rs.getBigDecimal("score"))
                .selected(rs.getBoolean("selected"))
                .seat(rs.getBoolean("seat"))
                .backfill(rs.getBoolean("backfill"))
                .eligible(rs.getBoolean("eligible"))
                .visibility(rs.getString("visibility"))
                .bodyMode(rs.getString("body_mode"))
                .suppressOriginal(rs.getBoolean("suppress_original"))
                .strippedImages(parseJson(rs.getString("stripped_images")))
                .syndicate(rs.getBoolean("syndicate"))
                .indexable(rs.getBoolean("indexable"))
                .sourceId(rs.getString("source_id"))
                .sourceName(rs.getString("source_name"))
                .sourceIcon(rs.getString("source_icon"))
                .authorAvatarUrl(rs.getString("author_avatar_url"))
                .sourceKind(rs.getString("source_kind"))
                .sourceTier(rs.getString("source_tier"))
                .participationMode(rs.getString("participation_mode"))
                .channel(rs.getString("channel"))
                .firstParty(rs.getBoolean("first_party"))
                .url(rs.getString("url"))
                .publishedAt(instant(rs.getObject("published_at")))
                .publicationTime(rs.getString("publication_time"))
                .publishedDay(rs.getString("published_day"))
                .discoveredAt(instant(rs.getObject("discovered_at")))
                .timelineAt(instant(rs.getObject("timeline_at")))
                .sortAt(instant(rs.getObject("sort_at")))
                .visibleAfter(instant(rs.getObject("visible_after")))
                .articleTitle(rs.getString("article_title"))
                .author(rs.getString("author"))
                .language(rs.getString("language"))
                .articleRevision(rs.getInt("article_revision"))
                .bodyText(rs.getString("body_text"))
                .bodyHtml(rs.getString("body_html"))
                .bodyStatus(rs.getString("body_status"))
                .xArticleHtml(rs.getString("x_article_html"))
                .xPost(parseJson(rs.getString("x_post")))
                .xArticle(parseJson(rs.getString("x_article")))
                .cover(parseJson(rs.getString("cover")))
                .media(parseJson(rs.getString("media")))
                .storyPublicId(rs.getString("story_public_id"))
                .storyTitle(rs.getString("story_title"))
                .storyId(rs.getObject("resolved_story_id") == null
                        ? null : rs.getLong("resolved_story_id"))
                .factId(rs.getObject("fact_id") == null ? null : rs.getLong("fact_id"))
                .factPublicId(rs.getString("fact_public_id"))
                .revision(rs.getInt("revision"))
                .searchText(rs.getString("search_text"))
                .analysisId(rs.getObject("analysis_id") == null ? null : rs.getLong("analysis_id"))
                .hasWithdrawnOverride(rs.getBoolean("has_withdrawn_override"))
                .seoIndexedAt(instant(rs.getObject("seo_indexed_at")))
                .storyIndexable(rs.getBoolean("story_indexable"))
                .factRole(rs.getString("fact_role"))
                .publisherRole(rs.getString("publisher_role"))
                .ownerEntityId(rs.getString("owner_entity_id"))
                .factSubject(rs.getString("fact_subject"))
                .factAction(rs.getString("fact_action"))
                .factObject(rs.getString("fact_object"))
                .factConditions(rs.getString("fact_conditions"))
                .factEvidence(parseJson(rs.getString("fact_evidence")))
                .factStructured(parseJson(rs.getString("fact_structured")))
                .build();
    }

    public static List<String> stringList(Object value) {
        if (value instanceof List<?> list) {
            List<String> out = new ArrayList<>();
            for (Object item : list) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
            return List.copyOf(out);
        }
        return List.of();
    }

    public static Object parseJson(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return JSON.parse(value);
        } catch (RuntimeException e) {
            return value;
        }
    }

    public static void appendItemFilters(ItemQuery query, List<String> parts, List<Object> args) {
        String channel = query.getChannel();
        if (channel != null && !channel.isBlank() && !"all".equals(channel)) {
            if ("firstParty".equals(channel)) {
                parts.add("s.tier = 'T1'");
            } else if ("news".equals(channel) || "x".equals(channel)) {
                parts.add("p.channel = ?");
                args.add(channel);
            }
        }
        if (query.getTag() != null && !query.getTag().isBlank()) {
            parts.add("JSON_CONTAINS(p.tags, JSON_QUOTE(?))");
            args.add(query.getTag().trim());
        }
    }

    public static LocalDateTime utc(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    public static Instant instant(Object value) {
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return null;
    }
}
