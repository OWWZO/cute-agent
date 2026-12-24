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
                   p.tags, p.score, p.selected, p.seat, p.eligible, p.visibility, p.body_mode,
                   p.suppress_original, p.syndicate, p.indexable, p.source_id,
                   s.name AS source_name, s.kind AS source_kind, s.tier AS source_tier,
                   s.participation_mode, p.channel, p.first_party, p.url, p.published_at,
                   p.discovered_at, p.timeline_at, p.sort_at, p.visible_after,
                   a.title AS article_title, a.author, a.language, a.body_text, a.body_html,
                   a.cover, a.media, st.public_id AS story_public_id, st.title AS story_title,
                   COALESCE(p.story_id, f.story_id) AS resolved_story_id, p.fact_id,
                   f.public_id AS fact_public_id, p.revision, p.search_text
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
                .eligible(rs.getBoolean("eligible"))
                .visibility(rs.getString("visibility"))
                .bodyMode(rs.getString("body_mode"))
                .suppressOriginal(rs.getBoolean("suppress_original"))
                .syndicate(rs.getBoolean("syndicate"))
                .indexable(rs.getBoolean("indexable"))
                .sourceId(rs.getString("source_id"))
                .sourceName(rs.getString("source_name"))
                .sourceKind(rs.getString("source_kind"))
                .sourceTier(rs.getString("source_tier"))
                .participationMode(rs.getString("participation_mode"))
                .channel(rs.getString("channel"))
                .firstParty(rs.getBoolean("first_party"))
                .url(rs.getString("url"))
                .publishedAt(instant(rs.getObject("published_at")))
                .discoveredAt(instant(rs.getObject("discovered_at")))
                .timelineAt(instant(rs.getObject("timeline_at")))
                .sortAt(instant(rs.getObject("sort_at")))
                .visibleAfter(instant(rs.getObject("visible_after")))
                .articleTitle(rs.getString("article_title"))
                .author(rs.getString("author"))
                .language(rs.getString("language"))
                .bodyText(rs.getString("body_text"))
                .bodyHtml(rs.getString("body_html"))
                .cover(rs.getString("cover"))
                .media(parseJson(rs.getString("media")))
                .storyPublicId(rs.getString("story_public_id"))
                .storyTitle(rs.getString("story_title"))
                .storyId(rs.getObject("resolved_story_id") == null
                        ? null : rs.getLong("resolved_story_id"))
                .factId(rs.getObject("fact_id") == null ? null : rs.getLong("fact_id"))
                .factPublicId(rs.getString("fact_public_id"))
                .revision(rs.getInt("revision"))
                .searchText(rs.getString("search_text"))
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
