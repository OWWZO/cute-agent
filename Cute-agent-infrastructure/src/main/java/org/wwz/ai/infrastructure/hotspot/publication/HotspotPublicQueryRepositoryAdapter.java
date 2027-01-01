package org.wwz.ai.infrastructure.hotspot.publication;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.GroupPoolRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.TimelineGroup;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.infrastructure.hotspot.search.HotspotSearchRepository;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.StoryOrigin;

import javax.sql.DataSource;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotPublicQueryRepositoryAdapter implements HotspotPublicQueryRepository {

    private final JdbcTemplate jdbc;
    private final int browseFloor;
    private final HotspotSearchRepository searchRepository;

    public HotspotPublicQueryRepositoryAdapter(DataSource dataSource) {
        this(dataSource, null, null);
    }

    public HotspotPublicQueryRepositoryAdapter(DataSource dataSource, HotspotIndustryPack industry) {
        this(dataSource, industry, null);
    }

    @Autowired
    public HotspotPublicQueryRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource,
                                               HotspotIndustryPack industry,
                                               HotspotSearchRepository searchRepository) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.browseFloor = industry == null || industry.getSelection() == null
                ? 40 : industry.getSelection().getBrowseFloor();
        this.searchRepository = searchRepository == null
                ? new HotspotSearchRepository(dataSource, HotspotTopicCatalog.empty(), industry)
                : searchRepository;
    }

    @Override
    public List<PublicItem> listPublicItems(ItemQuery query) {
        if (query.getQ() != null && !query.getQ().isBlank()) {
            return searchRepository.search(query);
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS).append(" WHERE ");
        sql.append(publicScope(query, args));
        appendFilters(query, sql, args);
        if (query.isSitePool()) {
            if (query.getAfterSortAt() != null) {
                sql.append(" AND (p.timeline_at < ? OR (p.timeline_at = ? AND p.article_id < ?))");
                args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
                args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
                args.add(query.getAfterArticleId());
            }
            sql.append(" ORDER BY p.timeline_at DESC, p.article_id DESC LIMIT ? OFFSET ?");
            args.add(query.getLimit());
            args.add(Math.max(0, query.getOffset()));
            return jdbc.query(sql.toString(),
                    (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
        }
        String expression = sortExpression(query);
        sql.append(" AND ").append(expression).append(" >= ? AND ").append(expression).append(" <= ?");
        args.add(HotspotPublicSql.utc(query.getWindowStart()));
        args.add(HotspotPublicSql.utc(query.getNow()));
        if (query.getAfterSortAt() != null) {
            sql.append(" AND (").append(expression).append(" < ? OR (")
                    .append(expression).append(" = ? AND p.article_id < ?))");
            args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
            args.add(HotspotPublicSql.utc(query.getAfterSortAt()));
            args.add(query.getAfterArticleId());
        }
        sql.append(" ORDER BY ").append(expression).append(" DESC, p.article_id DESC LIMIT ?");
        args.add(query.getLimit());
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public List<PublicItem> searchPublicItems(ItemQuery query) {
        return searchRepository.search(query);
    }

    @Override
    public long countPublicItems(ItemQuery query) {
        if (query.getQ() != null && !query.getQ().isBlank()) {
            return searchRepository.count(query);
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM feed_publications p");
        sql.append(" JOIN ingest_sources s ON s.id = p.source_id WHERE ");
        sql.append(publicScope(query, args));
        appendFilters(query, sql, args);
        if (!query.isSitePool()) {
            String expression = sortExpression(query);
            sql.append(" AND ").append(expression).append(" >= ? AND ")
                    .append(expression).append(" <= ?");
            args.add(HotspotPublicSql.utc(query.getWindowStart()));
            args.add(HotspotPublicSql.utc(query.getNow()));
        }
        Long count = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    @Override
    public long countTodayPublicItems(ItemQuery query) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM feed_publications p");
        sql.append(" JOIN ingest_sources s ON s.id = p.source_id WHERE ");
        sql.append(publicScope(query, args));
        appendFilters(query, sql, args);
        ZoneId beijing = ZoneId.of("Asia/Shanghai");
        Instant dayStart = LocalDate.ofInstant(query.getNow(), beijing)
                .atStartOfDay(beijing).toInstant();
        sql.append(" AND p.timeline_at >= ? AND p.timeline_at <= ?");
        args.add(HotspotPublicSql.utc(dayStart));
        args.add(HotspotPublicSql.utc(query.getNow()));
        Long count = jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
        return count == null ? 0L : count;
    }

    @Override
    public Instant maxPublicUpdatedAt() {
        Object value = jdbc.queryForObject(
                "SELECT MAX(updated_at) FROM feed_publications WHERE eligible = 1", Object.class);
        return HotspotPublicSql.instant(value);
    }

    private String publicScope(ItemQuery query, List<Object> args) {
        boolean search = query.getQ() != null && !query.getQ().isBlank();
        boolean selected = "selected".equals(query.getMode());
        if (selected) {
            StringBuilder scope = new StringBuilder(
                    "p.visibility = 'public' AND p.selected = 1 AND p.visible_after <= ?");
            args.add(HotspotPublicSql.utc(query.getNow()));
            if (!query.isSitePool()) {
                scope.append(" AND p.seat = 1");
            }
            return scope.toString();
        }
        if (search) {
            return listedScope(query.getNow(), args);
        }
        return browsedScope(query, args);
    }

    private static String listedScope(Instant now, List<Object> args) {
        args.add(HotspotPublicSql.utc(now));
        return "p.visibility = 'public' AND p.eligible = 1"
                + " AND (p.selected = 0 OR p.visible_after <= ?)";
    }

    private String browsedScope(ItemQuery query, List<Object> args) {
        StringBuilder scope = new StringBuilder(listedScope(query.getNow(), args));
        scope.append(" AND (p.score IS NULL OR p.score >= ?)");
        args.add(browseFloor);
        return scope.toString();
    }

    private static void appendFilters(ItemQuery query, StringBuilder sql, List<Object> args) {
        if (query.getCategory() != null) {
            sql.append(" AND p.category = ?");
            args.add(query.getCategory());
        }
        List<String> parts = new ArrayList<>();
        List<Object> filterArgs = new ArrayList<>();
        HotspotPublicSql.appendItemFilters(query, parts, filterArgs);
        for (String part : parts) {
            sql.append(" AND ").append(part);
        }
        args.addAll(filterArgs);
    }

    private static String appendTimelineFilters(ItemQuery query, List<Object> args) {
        StringBuilder sql = new StringBuilder();
        if (query.getCategory() != null) {
            sql.append(" AND p.category = ?");
            args.add(query.getCategory());
        }
        List<String> parts = new ArrayList<>();
        List<Object> filterArgs = new ArrayList<>();
        HotspotPublicSql.appendItemFilters(query, parts, filterArgs);
        for (String part : parts) {
            sql.append(" AND ").append(part);
        }
        args.addAll(filterArgs);
        return sql.toString();
    }

    private static List<Long> parseLongs(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<Long> out = new ArrayList<>();
        for (String part : value.split(",")) {
            if (!part.isBlank()) {
                out.add(Long.parseLong(part.trim()));
            }
        }
        return List.copyOf(out);
    }

    private static List<String> parseStrings(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : value.split(",")) {
            if (!part.isBlank()) {
                out.add(part.trim());
            }
        }
        return List.copyOf(out);
    }

    private static String sortExpression(ItemQuery query) {
        if ("published".equals(query.getBy())) {
            return "COALESCE(p.published_at, p.discovered_at)";
        }
        return "selected".equals(query.getMode()) ? "p.sort_at" : "p.timeline_at";
    }

    @Override
    public Optional<PublicItem> findPublicItem(String articleId) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS
                        + " WHERE p.article_id = ? AND p.visibility = 'public' AND p.eligible = 1"
                        + " AND (p.selected = 0 OR p.visible_after <= NOW(3))",
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<PublicItem> findItem(String articleId) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS
                        + " WHERE p.article_id = ?",
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> listSelectedItemsByIds(List<String> articleIds, ItemQuery query) {
        if (articleIds == null || articleIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(articleIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(articleIds.size(), "?"));
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS)
                .append(" WHERE p.article_id IN (").append(placeholders).append(")")
                .append(" AND p.visibility = 'public' AND p.selected = 1 AND p.visible_after <= ?");
        args.add(HotspotPublicSql.utc(query.getNow()));
        sql.append(appendTimelineFilters(query, args));
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public List<TimelineGroup> listTimelineGroups(ItemQuery query) {
        List<Object> args = new ArrayList<>();
        args.add(HotspotPublicSql.utc(query.getNow()));
        String filters = appendTimelineFilters(query, args);
        String sql = """
                WITH base AS (
                  SELECT p.article_id, p.fact_id AS base_fact_id, p.sort_at, p.timeline_at, p.discovered_at,
                    CASE WHEN p.fact_id IS NOT NULL
                      AND EXISTS (SELECT 1 FROM feed_fact_articles fa
                                  WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id
                                    AND fa.role <> 'mention')
                      AND NOT EXISTS (SELECT 1 FROM feed_analyses ca
                                      WHERE ca.id = p.analysis_id
                                        AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                    THEN p.fact_id END AS fact_id,
                    EXISTS (SELECT 1 FROM feed_analyses ca
                            WHERE ca.id = p.analysis_id
                              AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite') AS digest
                  FROM feed_publications p
                  JOIN ingest_sources s ON s.id = p.source_id
                  WHERE p.visibility = 'public' AND p.selected = 1 AND p.visible_after <= ?
                """ + filters + """

                ),
                fact_cards AS (
                  SELECT fact_id, MIN(COALESCE(sort_at, timeline_at, discovered_at)) AS anchor_at
                  FROM base WHERE fact_id IS NOT NULL GROUP BY fact_id
                ),
                fact_rows AS (
                  SELECT c.fact_id, c.anchor_at,
                    CASE WHEN f.story_id IS NULL THEN CONCAT('f', c.fact_id)
                         ELSE CONCAT('s', f.story_id, ':',
                           DATE_FORMAT(CONVERT_TZ(c.anchor_at, '+00:00', '+08:00'), '%Y-%m-%d')) END AS gk
                  FROM fact_cards c JOIN feed_facts f ON f.id = c.fact_id
                ),
                loose AS (
                  SELECT b.article_id, COALESCE(b.sort_at, b.timeline_at, b.discovered_at) AS anchor_at,
                    CASE WHEN b.digest THEN CONCAT('s', (
                      SELECT CASE WHEN COUNT(DISTINCT df.story_id) = 1 AND COUNT(*) = COUNT(df.story_id)
                                  THEN MIN(df.story_id) END
                      FROM feed_fact_articles dfa JOIN feed_facts df ON df.id = dfa.fact_id
                      WHERE dfa.article_id = b.article_id), ':',
                      DATE_FORMAT(CONVERT_TZ(COALESCE(b.sort_at, b.timeline_at, b.discovered_at),
                        '+00:00', '+08:00'), '%Y-%m-%d')) END AS host
                  FROM base b WHERE b.fact_id IS NULL
                ),
                members AS (
                  SELECT r.gk, r.anchor_at, r.fact_id, NULL AS digest_id FROM fact_rows r
                  UNION ALL
                  SELECT COALESCE(h.gk, CONCAT('a', l.article_id)) AS gk, l.anchor_at,
                         NULL AS fact_id,
                         CASE WHEN h.gk IS NOT NULL THEN l.article_id END AS digest_id
                  FROM loose l
                  LEFT JOIN (SELECT DISTINCT gk FROM fact_rows) h ON h.gk = l.host
                )
                SELECT gk, MIN(anchor_at) AS anchor_at,
                       GROUP_CONCAT(DISTINCT fact_id ORDER BY fact_id) AS facts,
                       GROUP_CONCAT(DISTINCT digest_id ORDER BY digest_id) AS digests
                FROM members GROUP BY gk
                ORDER BY anchor_at DESC, gk COLLATE utf8mb4_bin DESC
                """;
        return jdbc.query(sql, (rs, rowNum) -> new TimelineGroup(
                rs.getString("gk"),
                HotspotPublicSql.instant(rs.getObject("anchor_at")),
                parseLongs(rs.getString("facts")),
                parseStrings(rs.getString("digests"))), args.toArray());
    }

    @Override
    public List<PublicItem> listTimelineEvidence(List<Long> factIds, ItemQuery query) {
        if (factIds == null || factIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(factIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(factIds.size(), "?"));
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS)
                .append(" WHERE p.fact_id IN (").append(placeholders).append(")")
                .append(" AND p.visibility = 'public' AND p.selected = 1 AND p.visible_after <= ?")
                .append(" AND EXISTS (SELECT 1 FROM feed_fact_articles fa")
                .append(" WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id")
                .append(" AND fa.role <> 'mention')")
                .append(" AND NOT EXISTS (SELECT 1 FROM feed_analyses ca")
                .append(" WHERE ca.id = p.analysis_id")
                .append(" AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')");
        args.add(HotspotPublicSql.utc(query.getNow()));
        sql.append(appendTimelineFilters(query, args));
        sql.append(" ORDER BY p.timeline_at DESC, p.article_id ASC");
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public List<GroupPoolRow> listTimelinePoolReports(List<Long> factIds, ItemQuery query) {
        if (factIds == null || factIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(factIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(factIds.size(), "?"));
        StringBuilder sql = new StringBuilder("""
                SELECT DISTINCT f.id AS fact_id, p.article_id, p.source_id, p.timeline_at
                FROM feed_facts f
                JOIN feed_fact_articles fa ON fa.fact_id = f.id
                JOIN feed_publications p ON p.article_id = fa.article_id
                JOIN ingest_sources s ON s.id = p.source_id
                WHERE f.id IN (""").append(placeholders).append(")")
                .append(" AND fa.role <> 'mention'")
                .append(" AND NOT EXISTS (SELECT 1 FROM feed_analyses ca")
                .append(" WHERE ca.id = p.analysis_id")
                .append(" AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')")
                .append(" AND p.visibility = 'public' AND p.eligible = 1")
                .append(" AND (p.selected = 0 OR p.visible_after <= ?)");
        args.add(HotspotPublicSql.utc(query.getNow()));
        sql.append(appendTimelineFilters(query, args));
        sql.append(" ORDER BY p.timeline_at DESC, p.article_id ASC");
        return jdbc.query(sql.toString(), (rs, rowNum) -> new GroupPoolRow(
                rs.getLong("fact_id"),
                rs.getString("article_id"),
                rs.getString("source_id"),
                HotspotPublicSql.instant(rs.getObject("timeline_at"))), args.toArray());
    }

    @Override
    public List<PublicItem> listIndexableItems(int limit) {
        return jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                WHERE p.visibility = 'public' AND p.eligible = 1 AND p.indexable = 1
                  AND (p.selected = 0 OR p.visible_after <= NOW(3))
                ORDER BY p.timeline_at DESC, p.article_id DESC LIMIT ?
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs), limit);
    }

    @Override
    public Optional<StoryLookup> resolveStory(String publicId) {
        if (publicId == null || publicId.isBlank() || publicId.length() > 128) {
            return Optional.empty();
        }
        List<Long> direct = jdbc.query("SELECT id FROM feed_stories WHERE public_id = ?",
                (rs, rowNum) -> rs.getLong(1), publicId);
        Long storyId;
        if (!direct.isEmpty()) {
            storyId = direct.get(0);
        } else {
            List<Long> aliases = jdbc.query("SELECT story_id FROM feed_story_aliases WHERE public_id = ?",
                    (rs, rowNum) -> rs.getLong(1), publicId);
            if (aliases.isEmpty()) {
                return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
            }
            storyId = aliases.get(0);
        }
        List<Story> stories = jdbc.query("SELECT * FROM feed_stories WHERE id = ?",
                (rs, rowNum) -> mapStory(rs), storyId);
        if (stories.isEmpty()) {
            return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
        }
        Story current = stories.get(0);
        if (current.getMergedInto() == null) {
            return Optional.of(StoryLookup.builder()
                    .kind(StoryLookup.Kind.FOUND)
                    .storyId(current.getId())
                    .publicId(current.getPublicId())
                    .build());
        }
        Long targetId = current.getMergedInto();
        for (int depth = 0; depth < 16 && targetId != null; depth++) {
            List<Story> next = jdbc.query("SELECT * FROM feed_stories WHERE id = ?",
                    (rs, rowNum) -> mapStory(rs), targetId);
            if (next.isEmpty()) {
                return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
            }
            Story target = next.get(0);
            if (target.getMergedInto() == null) {
                return Optional.of(StoryLookup.builder()
                        .kind(StoryLookup.Kind.MERGED)
                        .storyId(target.getId())
                        .publicId(target.getPublicId())
                        .targetPublicId(target.getPublicId())
                        .build());
            }
            targetId = target.getMergedInto();
        }
        return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
    }

    @Override
    public Optional<Story> findStory(long storyId) {
        List<Story> rows = jdbc.query("SELECT * FROM feed_stories WHERE id = ?",
                (rs, rowNum) -> mapStory(rs), storyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> listStoryReports(long storyId) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                JOIN feed_fact_articles story_fa ON story_fa.article_id = p.article_id
                JOIN feed_facts story_f ON story_f.id = story_fa.fact_id
                WHERE story_f.story_id = ?
                  AND p.visibility = 'public' AND s.participation_mode = 'editorial'
                  AND (p.selected = 0 OR p.visible_after <= NOW(3))
                ORDER BY p.article_id ASC,
                  CASE story_fa.role WHEN 'primary' THEN 0 WHEN 'report' THEN 1 ELSE 2 END ASC,
                  story_f.id ASC
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs), storyId);
        Map<String, PublicItem> deduped = new java.util.LinkedHashMap<>();
        for (PublicItem row : rows) {
            deduped.putIfAbsent(row.getArticleId(), row);
        }
        return List.copyOf(deduped.values());
    }

    @Override
    public List<PublicItem> listStoryCoverCandidates(long storyId, String leadArticleId,
                                                     Instant now) {
        return jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                WHERE f.story_id = ?
                  AND p.visibility = 'public' AND p.eligible = 1
                  AND (p.selected = 0 OR p.visible_after <= ?)
                  AND p.body_mode <> 'summary'
                ORDER BY CASE WHEN p.article_id = ? THEN 0 ELSE 1 END ASC,
                  p.first_party DESC, COALESCE(p.score, 0) DESC, p.article_id ASC
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs),
                storyId, HotspotPublicSql.utc(now), leadArticleId);
    }

    @Override
    public List<PublicItem> listStoryFollowupReports(long storyId, Instant now) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                WHERE f.story_id = ? AND st.merged_into IS NULL
                  AND p.story_id = st.id
                  AND p.visibility = 'public' AND p.selected = 1
                  AND p.visible_after <= ?
                  AND EXISTS (
                      SELECT 1 FROM feed_fact_articles fa
                      WHERE fa.fact_id = p.fact_id AND fa.article_id = p.article_id
                        AND fa.role <> 'mention'
                  )
                  AND NOT EXISTS (SELECT 1 FROM feed_analyses ca
                                  WHERE ca.id = p.analysis_id
                                    AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                ORDER BY p.timeline_at DESC, p.article_id DESC
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs), storyId,
                HotspotPublicSql.utc(now));
        Map<String, PublicItem> deduped = new java.util.LinkedHashMap<>();
        for (PublicItem row : rows) {
            deduped.putIfAbsent(row.getArticleId(), row);
        }
        return List.copyOf(deduped.values());
    }

    @Override
    public List<StoryLinkRecord> listStoryLinks(long storyId) {
        return jdbc.query("""
                SELECT l.other_id, st.public_id, st.title, l.relation
                FROM feed_story_links l
                JOIN feed_stories st ON st.id = l.other_id
                WHERE l.story_id = ? AND st.merged_into IS NULL
                ORDER BY st.latest_at DESC, st.id DESC
                LIMIT 8
                """, (rs, rowNum) -> new StoryLinkRecord(
                rs.getLong("other_id"), rs.getString("public_id"),
                rs.getString("title"), rs.getString("relation")), storyId);
    }

    @Override
    public List<StoryLinkRecord> listVisibleStoryLinks(long storyId, Instant now) {
        return jdbc.query("""
                WITH judged AS (
                  SELECT DISTINCT l.other_id, d.id AS decision_id, d.article_id, d.fact_id
                  FROM feed_story_links l
                  JOIN feed_facts own ON own.story_id IN (l.story_id, l.other_id)
                  JOIN feed_grouping_decisions d ON d.fact_id = own.id
                  JOIN JSON_TABLE(
                    CASE WHEN JSON_TYPE(d.candidates) = 'ARRAY' THEN d.candidates ELSE JSON_ARRAY() END,
                    '$[*]' COLUMNS (
                      fact_id BIGINT PATH '$.id',
                      relation VARCHAR(32) PATH '$.relation',
                      confidence DOUBLE PATH '$.confidence'
                    )
                  ) candidate_json ON TRUE
                  JOIN feed_facts candidate ON candidate.id = candidate_json.fact_id
                  WHERE l.story_id = ?
                    AND d.verdict IN ('same-fact', 'same-card', 'same-url',
                                      'new-fact-in-story', 'new-story')
                    AND candidate_json.relation IN ('SAME_OCCURRENCE', 'SAME_STORY')
                    AND candidate_json.confidence >= 0.8
                    AND ((own.story_id = l.story_id AND candidate.story_id = l.other_id)
                      OR (own.story_id = l.other_id AND candidate.story_id = l.story_id))
                ),
                latest AS (
                  SELECT d.article_id, MAX(d.id) AS decision_id
                  FROM feed_grouping_decisions d
                  WHERE d.article_id IN (SELECT article_id FROM judged)
                    AND d.verdict <> 'kept'
                  GROUP BY d.article_id
                ),
                evidence AS (
                  SELECT j.other_id, j.article_id,
                    MAX(CASE WHEN j.decision_id = latest.decision_id
                      AND p.article_id IS NOT NULL AND p.visibility = 'public'
                      AND s.participation_mode = 'editorial'
                      AND (p.selected = 0 OR p.visible_after <= ?)
                      AND COALESCE((SELECT JSON_UNQUOTE(JSON_EXTRACT(la.output, '$.scope'))
                                    FROM feed_analyses la
                                    WHERE la.article_id = j.article_id
                                    ORDER BY la.input_revision DESC, la.id DESC LIMIT 1), '') <> 'composite'
                      AND EXISTS (SELECT 1 FROM feed_fact_articles fa
                                  WHERE fa.article_id = j.article_id AND fa.fact_id = j.fact_id
                                    AND fa.role IN ('primary', 'report'))
                      THEN 1 ELSE 0 END) AS valid
                  FROM judged j
                  JOIN latest ON latest.article_id = j.article_id
                  LEFT JOIN feed_publications p ON p.article_id = j.article_id
                  LEFT JOIN ingest_sources s ON s.id = p.source_id
                  GROUP BY j.other_id, j.article_id
                )
                SELECT l.other_id, st.public_id, st.title, l.relation
                FROM feed_story_links l
                JOIN feed_stories st ON st.id = l.other_id AND st.merged_into IS NULL
                LEFT JOIN evidence ev ON ev.other_id = l.other_id
                WHERE l.story_id = ?
                  AND EXISTS (
                    SELECT 1 FROM feed_facts f
                    JOIN feed_fact_articles fa ON fa.fact_id = f.id
                    JOIN feed_publications p ON p.article_id = fa.article_id
                    JOIN ingest_sources s ON s.id = p.source_id
                    WHERE f.story_id = st.id AND fa.role <> 'mention'
                      AND p.visibility = 'public' AND s.participation_mode = 'editorial'
                      AND (p.selected = 0 OR p.visible_after <= ?)
                      AND NOT EXISTS (SELECT 1 FROM feed_analyses ca
                                      WHERE ca.id = p.analysis_id
                                        AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                  )
                GROUP BY l.other_id, st.public_id, st.title, l.relation, st.latest_at, st.id
                HAVING l.relation <> 'related'
                    OR COUNT(ev.article_id) = 0
                    OR MIN(ev.valid) = 1
                    OR SUM(ev.valid) >= 2
                ORDER BY st.latest_at DESC, st.id DESC
                LIMIT 8
                """, (rs, rowNum) -> new StoryLinkRecord(
                rs.getLong("other_id"), rs.getString("public_id"),
                rs.getString("title"), rs.getString("relation")),
                storyId, HotspotPublicSql.utc(now), storyId, HotspotPublicSql.utc(now));
    }

    @Override
    public List<StorySignalRow> listStorySignals(long storyId, Instant now) {
        return jdbc.query("""
                SELECT
                  CASE
                    WHEN s.signal_group_id IS NOT NULL AND s.signal_group_id <> ''
                      THEN CONCAT('group:', s.signal_group_id)
                    WHEN s.owner_entity_id IS NOT NULL AND s.owner_entity_id <> ''
                      THEN CONCAT('owner:', s.owner_entity_id)
                    ELSE CONCAT('source:', s.id)
                  END AS participant_key,
                  CASE WHEN s.participation_mode = 'editorial' THEN 'editorial' ELSE 'signal' END AS kind,
                  s.id AS source_id,
                  ss.observed_at,
                  s.created_at AS source_since
                FROM feed_story_signals ss
                JOIN feed_articles a ON a.id = ss.article_id
                JOIN ingest_sources s ON s.id = a.source_id
                LEFT JOIN feed_publications p ON p.article_id = ss.article_id
                WHERE ss.story_id = ? AND ss.observed_at <= ?
                  AND s.participation_mode <> 'isolated'
                  AND COALESCE(p.visibility, 'public') <> 'withdrawn'
                  AND NOT EXISTS (SELECT 1 FROM feed_editorial_overrides eo
                                  WHERE eo.article_id = ss.article_id AND eo.visibility = 'withdrawn')
                  AND NOT EXISTS (SELECT 1 FROM feed_grouping_overrides go
                                  WHERE go.article_id = ss.article_id AND go.mode = 'standalone')
                  AND (s.participation_mode <> 'editorial' OR EXISTS (
                        SELECT 1 FROM feed_fact_articles fa
                        JOIN feed_facts f ON f.id = fa.fact_id
                        JOIN feed_publications p2 ON p2.article_id = fa.article_id
                        WHERE fa.article_id = ss.article_id AND f.story_id = ss.story_id
                          AND fa.role <> 'mention'
                          AND NOT EXISTS (SELECT 1 FROM feed_analyses ca
                                          WHERE ca.id = p2.analysis_id
                                            AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                  ))
                ORDER BY ss.observed_at ASC
                """, (rs, rowNum) -> new StorySignalRow(
                rs.getString("participant_key"), rs.getString("kind"),
                rs.getString("source_id"),
                HotspotPublicSql.instant(rs.getObject("observed_at")),
                HotspotPublicSql.instant(rs.getObject("source_since"))),
                storyId, HotspotPublicSql.utc(now));
    }

    @Override
    public List<StoryHeatRow> listStoryHeatHours(long storyId, Instant from, Instant to) {
        return jdbc.query("""
                SELECT `hour`, heat, participants
                FROM feed_story_heat_hourly
                WHERE story_id = ? AND complete = 1 AND `hour` > ? AND `hour` <= ?
                ORDER BY `hour` ASC
                """, (rs, rowNum) -> new StoryHeatRow(
                HotspotPublicSql.instant(rs.getObject("hour")),
                rs.getDouble("heat"), rs.getInt("participants")),
                storyId, HotspotPublicSql.utc(from), HotspotPublicSql.utc(to));
    }

    @Override
    public List<SourceClock> listSourceClocks() {
        return jdbc.query("""
                SELECT id, last_ok_at, interval_minutes
                FROM ingest_sources
                WHERE enabled = 1 AND kind IN ('rss', 'web_list', 'json_list', 'x_search')
                """, (rs, rowNum) -> new SourceClock(
                rs.getString("id"), HotspotPublicSql.instant(rs.getObject("last_ok_at")),
                rs.getInt("interval_minutes")));
    }

    @Override
    public List<StoryParticipantFace> listStoryParticipantFaces(List<Long> storyIds) {
        if (storyIds == null || storyIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(storyIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(storyIds.size(), "?"));
        return jdbc.query("""
                SELECT ss.story_id, s.id AS source_id, s.name,
                  CASE WHEN s.icon_url IS NOT NULL THEN s.icon_url ELSE (
                    SELECT JSON_UNQUOTE(JSON_EXTRACT(a.x_post, '$.avatarUrl'))
                    FROM feed_story_signals ss2
                    JOIN feed_articles a ON a.id = ss2.article_id
                    WHERE ss2.story_id = ss.story_id AND ss2.source_id = s.id
                      AND a.x_post IS NOT NULL
                      AND JSON_CONTAINS_PATH(a.x_post, 'one', '$.avatarUrl')
                      AND NOT EXISTS (SELECT 1 FROM feed_publications p
                                      WHERE p.article_id = a.id
                                        AND (p.suppress_original = 1 OR p.visibility <> 'public'))
                    ORDER BY a.discovered_at DESC, a.id DESC LIMIT 1
                  ) END AS icon
                FROM (SELECT DISTINCT story_id, source_id
                      FROM feed_story_signals WHERE story_id IN (%s)) ss
                JOIN ingest_sources s ON s.id = ss.source_id
                """.formatted(placeholders), (rs, rowNum) -> new StoryParticipantFace(
                rs.getLong("story_id"), rs.getString("source_id"),
                rs.getString("name"), rs.getString("icon")), args.toArray());
    }

    @Override
    public Optional<StoryDigestSnapshot> findStoryDigest(long storyId, int digestVersion) {
        List<StoryDigestSnapshot> rows = jdbc.query("""
                SELECT version, digest, article_ids, inputs_hash
                FROM feed_story_digests
                WHERE story_id = ? AND (version = ? OR ? = 0)
                ORDER BY version DESC LIMIT 1
                """, (rs, rowNum) -> new StoryDigestSnapshot(
                rs.getInt("version"), rs.getString("digest"),
                HotspotPublicSql.stringList(HotspotPublicSql.parseJson(rs.getString("article_ids"))),
                rs.getString("inputs_hash")),
                storyId, digestVersion, digestVersion);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> listFactReports(List<Long> factIds, ItemQuery query) {
        if (factIds == null || factIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS);
        sql.append(" WHERE p.fact_id IN (");
        for (int i = 0; i < factIds.size(); i++) {
            sql.append(i == 0 ? "?" : ",?");
            args.add(factIds.get(i));
        }
        sql.append(") AND p.visibility = 'public' AND p.eligible = 1"
                + " AND (p.selected = 0 OR p.visible_after <= ?)");
        args.add(HotspotPublicSql.utc(query.getNow()));
        sql.append(" AND NOT EXISTS (SELECT 1 FROM feed_analyses ca"
                + " WHERE ca.id = p.analysis_id"
                + " AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')");
        sql.append(" AND EXISTS ("
                + "SELECT 1 FROM feed_fact_articles fa WHERE fa.fact_id = p.fact_id"
                + " AND fa.article_id = p.article_id AND fa.role <> 'mention')");
        appendFilters(query, sql, args);
        sql.append(" ORDER BY p.timeline_at DESC, p.article_id ASC LIMIT ?");
        args.add(Math.max(1, query.getLimit()));
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public Optional<Long> resolveFactId(String publicFactId) {
        if (publicFactId == null || publicFactId.isBlank() || publicFactId.length() > 128) {
            return Optional.empty();
        }
        List<Long> rows = jdbc.query(
                "SELECT id FROM feed_facts WHERE public_id = ?",
                (rs, rowNum) -> rs.getLong(1), publicFactId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> findItemsByIds(List<String> articleIds) {
        if (articleIds == null || articleIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>(articleIds);
        String placeholders = String.join(",", java.util.Collections.nCopies(articleIds.size(), "?"));
        return jdbc.query(HotspotPublicSql.ITEM_COLUMNS
                        + " WHERE p.article_id IN (" + placeholders + ")",
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public List<StoryArchiveRow> listPublicStories(int limit, int offset) {
        return jdbc.query("""
                SELECT st.id, st.public_id, st.title, st.summary, st.digest,
                       members.first_report_at,
                       COALESCE(members.latest_at, st.latest_at) AS latest_at,
                       members.report_count, members.source_count
                FROM feed_stories st
                JOIN (
                    SELECT f.story_id,
                           COUNT(DISTINCT p.article_id) AS report_count,
                           COUNT(DISTINCT p.source_id) AS source_count,
                           MIN(CASE WHEN fa.role <> 'mention'
                                     AND NOT EXISTS (
                                         SELECT 1 FROM feed_analyses ca
                                         WHERE ca.id = p.analysis_id
                                           AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')
                                    THEN COALESCE(p.published_at, p.discovered_at) END) AS first_report_at,
                           MAX(COALESCE(p.published_at, p.discovered_at)) AS latest_at
                    FROM feed_facts f
                    JOIN feed_fact_articles fa ON fa.fact_id = f.id
                    JOIN feed_publications p ON p.article_id = fa.article_id
                    JOIN ingest_sources s ON s.id = p.source_id
                    WHERE p.visibility = 'public' AND s.participation_mode = 'editorial'
                      AND (p.selected = 0 OR p.visible_after <= NOW(3))
                    GROUP BY f.story_id
                ) members ON members.story_id = st.id
                WHERE st.merged_into IS NULL
                  AND members.source_count >= 2
                  AND EXISTS (
                      SELECT 1 FROM feed_facts f2
                      JOIN feed_fact_articles fa2 ON fa2.fact_id = f2.id
                      JOIN feed_publications p2 ON p2.article_id = fa2.article_id
                      JOIN ingest_sources s2 ON s2.id = p2.source_id
                      WHERE f2.story_id = st.id AND fa2.role <> 'mention'
                        AND NOT EXISTS (
                            SELECT 1 FROM feed_analyses ca2
                            WHERE ca2.id = p2.analysis_id
                              AND JSON_UNQUOTE(JSON_EXTRACT(ca2.output, '$.scope')) = 'composite')
                        AND p2.visibility = 'public' AND p2.eligible = 1
                        AND (p2.selected = 0 OR p2.visible_after <= NOW(3)))
                ORDER BY COALESCE(members.latest_at, st.latest_at) DESC, st.id DESC
                LIMIT ? OFFSET ?
                """, (rs, rowNum) -> new StoryArchiveRow(
                rs.getLong("id"), rs.getString("public_id"), rs.getString("title"),
                rs.getString("summary"), rs.getString("digest"),
                HotspotPublicSql.instant(rs.getObject("first_report_at")),
                HotspotPublicSql.instant(rs.getObject("latest_at")),
                rs.getInt("report_count"), rs.getInt("source_count")), limit, offset);
    }

    @Override
    public long countPublicStories() {
        Long count = jdbc.queryForObject("""
                SELECT COUNT(*)
                FROM feed_stories st
                JOIN (
                    SELECT f.story_id, COUNT(DISTINCT p.source_id) AS source_count
                    FROM feed_facts f
                    JOIN feed_fact_articles fa ON fa.fact_id = f.id
                    JOIN feed_publications p ON p.article_id = fa.article_id
                    JOIN ingest_sources s ON s.id = p.source_id
                    WHERE p.visibility = 'public' AND s.participation_mode = 'editorial'
                      AND (p.selected = 0 OR p.visible_after <= NOW(3))
                    GROUP BY f.story_id
                ) members ON members.story_id = st.id
                WHERE st.merged_into IS NULL AND members.source_count >= 2
                  AND EXISTS (
                      SELECT 1 FROM feed_facts f2
                      JOIN feed_fact_articles fa2 ON fa2.fact_id = f2.id
                      JOIN feed_publications p2 ON p2.article_id = fa2.article_id
                      JOIN ingest_sources s2 ON s2.id = p2.source_id
                      WHERE f2.story_id = st.id AND fa2.role <> 'mention'
                        AND NOT EXISTS (
                            SELECT 1 FROM feed_analyses ca2
                            WHERE ca2.id = p2.analysis_id
                              AND JSON_UNQUOTE(JSON_EXTRACT(ca2.output, '$.scope')) = 'composite')
                        AND p2.visibility = 'public' AND p2.eligible = 1
                        AND (p2.selected = 0 OR p2.visible_after <= NOW(3)))
                """, Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public List<HotRankingEvidence> listHotRankingEvidence(List<String> storyPublicIds,
                                                           List<String> representativeItemIds,
                                                           Instant now) {
        if (storyPublicIds == null || storyPublicIds.isEmpty()
                || representativeItemIds == null || representativeItemIds.isEmpty()) {
            return List.of();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT st.public_id, p.article_id, st.title AS story_title, p.url,
                       s.name AS source_name,
                       (SELECT MAX(COALESCE(p3.published_at, p3.discovered_at))
                        FROM feed_facts f3
                        JOIN feed_fact_articles fa3 ON fa3.fact_id = f3.id
                        JOIN feed_publications p3 ON p3.article_id = fa3.article_id
                        JOIN ingest_sources s3 ON s3.id = p3.source_id
                        WHERE f3.story_id = st.id AND fa3.role <> 'mention'
                          AND NOT EXISTS (SELECT 1 FROM feed_analyses ca3
                                          WHERE ca3.id = p3.analysis_id
                                            AND JSON_UNQUOTE(JSON_EXTRACT(ca3.output, '$.scope')) = 'composite')
                          AND p3.visibility = 'public' AND p3.eligible = 1
                          AND (p3.selected = 0 OR p3.visible_after <= ?)) AS latest_at
                FROM feed_facts f
                JOIN feed_stories st ON st.id = f.story_id
                JOIN feed_fact_articles fa ON fa.fact_id = f.id
                JOIN feed_publications p ON p.article_id = fa.article_id
                JOIN ingest_sources s ON s.id = p.source_id
                WHERE st.merged_into IS NULL
                  AND st.public_id IN (""");
        args.add(HotspotPublicSql.utc(now));
        for (int i = 0; i < storyPublicIds.size(); i++) {
            sql.append(i == 0 ? "?" : ",?");
            args.add(storyPublicIds.get(i));
        }
        sql.append(") AND p.article_id IN (");
        for (int i = 0; i < representativeItemIds.size(); i++) {
            sql.append(i == 0 ? "?" : ",?");
            args.add(representativeItemIds.get(i));
        }
        sql.append(") AND fa.role <> 'mention'"
                + " AND NOT EXISTS (SELECT 1 FROM feed_analyses ca"
                + " WHERE ca.id = p.analysis_id"
                + " AND JSON_UNQUOTE(JSON_EXTRACT(ca.output, '$.scope')) = 'composite')"
                + " AND p.visibility = 'public' AND p.eligible = 1"
                + " AND (p.selected = 0 OR p.visible_after <= ?)"
                + " ORDER BY st.id, p.article_id, (fa.role = 'primary') DESC, f.id");
        args.add(HotspotPublicSql.utc(now));
        List<HotRankingEvidence> rows = jdbc.query(sql.toString(),
                (rs, rowNum) -> new HotRankingEvidence(
                        rs.getString("public_id"), rs.getString("article_id"),
                        rs.getString("story_title"), rs.getString("url"),
                        rs.getString("source_name"),
                        HotspotPublicSql.instant(rs.getObject("latest_at"))),
                args.toArray());
        Map<String, HotRankingEvidence> deduped = new java.util.LinkedHashMap<>();
        for (HotRankingEvidence row : rows) {
            deduped.putIfAbsent(row.storyPublicId() + ":" + row.articleId(), row);
        }
        return List.copyOf(deduped.values());
    }

    @Override
    public Map<Long, SeatHolder> findSeatHolders(List<Long> factIds, Instant now) {
        if (factIds == null || factIds.isEmpty()) {
            return Map.of();
        }
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("""
                SELECT p.fact_id, p.article_id, p.title
                FROM feed_publications p
                WHERE p.fact_id IN (""");
        for (int i = 0; i < factIds.size(); i++) {
            sql.append(i == 0 ? "?" : ",?");
            args.add(factIds.get(i));
        }
        sql.append(") AND p.visibility = 'public' AND p.selected = 1 AND p.seat = 1"
                + " AND p.visible_after <= ?");
        args.add(HotspotPublicSql.utc(now));
        Map<Long, SeatHolder> out = new java.util.LinkedHashMap<>();
        jdbc.query(sql.toString(), rs -> {
            out.putIfAbsent(rs.getLong("fact_id"),
                    new SeatHolder(rs.getString("article_id"), rs.getString("title")));
        }, args.toArray());
        return Map.copyOf(out);
    }

    @Override
    public List<ItemRelatedStory> listItemRelatedStories(String articleId) {
        return jdbc.query("""
                SELECT DISTINCT st.public_id, st.title
                FROM feed_fact_articles fa
                JOIN feed_facts f ON f.id = fa.fact_id
                JOIN feed_stories st ON st.id = f.story_id
                WHERE fa.article_id = ? AND fa.role <> 'mention'
                  AND st.merged_into IS NULL
                ORDER BY st.public_id ASC
                LIMIT 6
                """, (rs, rowNum) -> new ItemRelatedStory(
                rs.getString("public_id"), rs.getString("title")), articleId);
    }

    @Override
    public long countEnabledSources() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM ingest_sources WHERE enabled = 1", Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public Map<String, Integer> countEnabledSourcesByKind() {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT kind, COUNT(*) AS n FROM ingest_sources WHERE enabled = 1"
                        + " GROUP BY kind ORDER BY kind",
                rs -> {
                    out.put(rs.getString("kind"), rs.getInt("n"));
                });
        return out;
    }

    @Override
    public List<SourceSummary> listEnabledSources(int limit) {
        return jdbc.query("""
                SELECT id, name, kind, tier, participation_mode
                FROM ingest_sources WHERE enabled = 1
                ORDER BY tier ASC, name ASC LIMIT ?
                """, (rs, rowNum) -> new SourceSummary(
                rs.getString("id"), rs.getString("name"), rs.getString("kind"),
                rs.getString("tier"), rs.getString("participation_mode")), limit);
    }

    @Override
    public long countDailies() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_reports WHERE kind = 'daily'", Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public List<Report> listReports(ReportKind kind, int limit) {
        return jdbc.query("SELECT * FROM feed_reports WHERE kind = ? ORDER BY `key` DESC LIMIT ?",
                (rs, rowNum) -> mapReport(rs), kind.value(), limit);
    }

    @Override
    public List<Report> listReportsAscending(ReportKind kind) {
        return jdbc.query("SELECT * FROM feed_reports WHERE kind = ? ORDER BY `key` ASC",
                (rs, rowNum) -> mapReport(rs), kind.value());
    }

    @Override
    public Optional<Report> findReport(ReportKind kind, String key) {
        List<Report> rows = jdbc.query("SELECT * FROM feed_reports WHERE kind = ? AND `key` = ?",
                (rs, rowNum) -> mapReport(rs), kind.value(), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public long countReportsUpTo(ReportKind kind, String key) {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM feed_reports WHERE kind = ? AND `key` <= ?",
                Long.class, kind.value(), key);
        return count == null ? 0L : count;
    }

    @Override
    public ReportNeighbors findReportNeighbors(ReportKind kind, String key) {
        String prev = firstString("SELECT `key` FROM feed_reports WHERE kind = ? AND `key` < ?"
                + " ORDER BY `key` DESC LIMIT 1", kind.value(), key);
        String next = firstString("SELECT `key` FROM feed_reports WHERE kind = ? AND `key` > ?"
                + " ORDER BY `key` ASC LIMIT 1", kind.value(), key);
        return new ReportNeighbors(prev, next);
    }

    private String firstString(String sql, Object... args) {
        List<String> rows = jdbc.query(sql, (rs, rowNum) -> rs.getString(1), args);
        return rows.isEmpty() ? null : rows.get(0);
    }

    @Override
    public Optional<Report> findLatestReport(ReportKind kind) {
        List<Report> rows = jdbc.query(
                "SELECT * FROM feed_reports WHERE kind = ? ORDER BY `key` DESC LIMIT 1",
                (rs, rowNum) -> mapReport(rs), kind.value());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<HotRankingRecord> findLatestHotRanking() {
        List<HotRankingRecord> rows = jdbc.query("""
                SELECT id, computed_at, rule_version, entries, evidence
                FROM feed_rankings WHERE published = 1
                ORDER BY computed_at DESC, id DESC LIMIT 1
                """, (rs, rowNum) -> new HotRankingRecord(
                rs.getLong("id"), HotspotPublicSql.instant(rs.getObject("computed_at")),
                rs.getString("rule_version"), HotspotPublicSql.parseJson(rs.getString("entries")),
                HotspotPublicSql.parseJson(rs.getString("evidence"))));
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> listSelectedItems(int limit, String afterArticleId, Instant now) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder(HotspotPublicSql.ITEM_COLUMNS);
        sql.append("""
                JOIN feed_surface_state ss ON ss.article_id = p.article_id AND ss.in_set = 1
                WHERE p.visibility = 'public' AND p.selected = 1 AND p.seat = 1
                  AND p.visible_after <= ?
                """);
        args.add(HotspotPublicSql.utc(now));
        if (afterArticleId != null && !afterArticleId.isBlank()) {
            sql.append(" AND p.article_id > ?");
            args.add(afterArticleId);
        }
        sql.append(" ORDER BY p.article_id ASC LIMIT ?");
        args.add(limit);
        return jdbc.query(sql.toString(),
                (rs, rowNum) -> HotspotPublicSql.mapItem(rs), args.toArray());
    }

    @Override
    public List<SelectedSnapshotRow> listSelectedSnapshotRows(long watermark,
                                                              String afterArticleId,
                                                              int limit, Instant now) {
        return jdbc.query("""
                SELECT latest.article_id,
                       CASE
                         WHEN p.suppress_original = 1
                           OR EXISTS (SELECT 1 FROM feed_selection_events rem
                                      WHERE rem.article_id = latest.article_id
                                        AND rem.seq > latest.seq AND rem.op = 'remove')
                           OR EXISTS (SELECT 1 FROM feed_analyses an
                                      WHERE an.article_id = latest.article_id
                                        AND JSON_UNQUOTE(JSON_EXTRACT(an.output, '$.suppressOriginal')) = 'true')
                           OR EXISTS (SELECT 1 FROM runtime_events al
                                      WHERE al.event_kind = 'audit' AND al.subject = CONCAT('content:', latest.article_id)
                                        AND JSON_UNQUOTE(JSON_EXTRACT(al.`after`, '$.suppressOriginal')) = 'true')
                         THEN cur.payload
                         ELSE latest.payload
                       END AS payload
                FROM (
                    SELECT article_id, seq, op, payload
                    FROM (
                        SELECT l.article_id, l.seq, l.op, l.payload,
                               ROW_NUMBER() OVER (PARTITION BY l.article_id ORDER BY l.seq DESC) AS rn
                        FROM feed_selection_events l
                        WHERE l.seq <= ? AND l.article_id > ?
                    ) ranked
                    WHERE rn = 1
                ) latest
                JOIN feed_surface_state st
                  ON st.article_id = latest.article_id AND st.in_set = 1
                JOIN feed_publications p
                  ON p.article_id = latest.article_id
                 AND p.visibility = 'public' AND p.selected = 1 AND p.seat = 1
                 AND p.visible_after <= ?
                JOIN feed_selection_events cur
                  ON cur.seq = st.last_seq AND cur.op = 'upsert'
                WHERE latest.op = 'upsert'
                ORDER BY latest.article_id ASC
                LIMIT ?
                """, (rs, rowNum) -> new SelectedSnapshotRow(
                rs.getString("article_id"), rs.getString("payload")),
                watermark, afterArticleId == null ? "" : afterArticleId,
                HotspotPublicSql.utc(now), limit);
    }

    @Override
    public Optional<String> findCurrentSelectedPayload(String articleId, Instant now) {
        List<String> rows = jdbc.query("""
                SELECT l.payload
                FROM feed_surface_state st
                JOIN feed_publications p
                  ON p.article_id = st.article_id
                 AND p.visibility = 'public' AND p.selected = 1 AND p.seat = 1
                 AND p.visible_after <= ?
                JOIN feed_selection_events l
                  ON l.seq = st.last_seq AND l.op = 'upsert'
                WHERE st.article_id = ? AND st.in_set = 1
                """, (rs, rowNum) -> rs.getString("payload"),
                HotspotPublicSql.utc(now), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.ofNullable(rows.get(0));
    }

    @Override
    public long maxSelectedLedgerSeq() {
        Long value = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) FROM feed_selection_events",
                Long.class);
        return value == null ? 0L : value;
    }

    @Override
    public String selectedLedgerEpoch() {
        List<String> rows = jdbc.query(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(`value`, '$.epoch')) FROM user_preferences"
                        + " WHERE preference_scope = 'hotspot_setting'"
                        + " AND `key` = 'selected_ledger_epoch'",
                (rs, rowNum) -> rs.getString(1));
        if (!rows.isEmpty() && rows.get(0) != null && !rows.get(0).isBlank()) {
            return rows.get(0);
        }
        String epoch = Long.toUnsignedString(java.util.concurrent.ThreadLocalRandom.current().nextLong(), 36)
                .substring(0, 6);
        jdbc.update("INSERT IGNORE INTO user_preferences "
                + "(preference_id, owner_user_id, preference_key, preference_value_json, "
                + "preference_scope, `key`, `value`) VALUES (UUID(), NULL, 'selected_ledger_epoch', "
                + "JSON_OBJECT('epoch', ?), 'hotspot_setting', 'selected_ledger_epoch', "
                + "JSON_OBJECT('epoch', ?))", epoch, epoch);
        List<String> again = jdbc.query(
                "SELECT JSON_UNQUOTE(JSON_EXTRACT(`value`, '$.epoch')) FROM user_preferences"
                        + " WHERE preference_scope = 'hotspot_setting'"
                        + " AND `key` = 'selected_ledger_epoch'",
                (rs, rowNum) -> rs.getString(1));
        return again.isEmpty() ? epoch : again.get(0);
    }

    @Override
    public List<SelectedLedgerRow> listSelectedLedgerAfter(long seq, int limit) {
        return jdbc.query("""
                SELECT seq, article_id, op, changed_at, payload
                FROM feed_selection_events WHERE seq > ? ORDER BY seq ASC LIMIT ?
                """, (rs, rowNum) -> new SelectedLedgerRow(
                rs.getLong("seq"), rs.getString("article_id"), rs.getString("op"),
                HotspotPublicSql.instant(rs.getObject("changed_at")), rs.getString("payload")),
                seq, limit);
    }

    @Override
    public Optional<SelectedStateRow> findSelectedState(String articleId) {
        List<SelectedStateRow> rows = jdbc.query("""
                SELECT article_id, in_set, payload_hash, last_seq
                FROM feed_surface_state WHERE article_id = ?
                """, (rs, rowNum) -> new SelectedStateRow(
                rs.getString("article_id"), rs.getBoolean("in_set"),
                rs.getString("payload_hash"), rs.getLong("last_seq")), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public long appendSelectedLedger(String articleId, String op, String payload, Instant changedAt) {
        List<Long> latest = jdbc.query(
                "SELECT seq FROM feed_selection_events ORDER BY seq DESC LIMIT 1 FOR UPDATE",
                (rs, rowNum) -> rs.getLong(1));
        long seq = latest.isEmpty() ? 1L : latest.get(0) + 1L;
        jdbc.update("""
                INSERT INTO feed_selection_events (seq, article_id, op, changed_at, payload)
                VALUES (?, ?, ?, ?, ?)
                """, seq, articleId, op,
                HotspotPublicSql.utc(changedAt == null ? Instant.now() : changedAt), payload);
        return seq;
    }

    @Override
    public void redactSelectedLedgerPayloads(String articleId, String payload, long beforeSeq) {
        jdbc.update("""
                UPDATE feed_selection_events SET payload = ?
                WHERE article_id = ? AND op = 'upsert' AND seq < ?
                """, payload, articleId, beforeSeq);
    }

    @Override
    public void upsertSelectedState(String articleId, boolean inSet, String payloadHash, long lastSeq) {
        jdbc.update("""
                INSERT INTO feed_surface_state
                    (surface_key, item_key, state_json, sort_no, article_id, in_set, payload_hash, last_seq)
                VALUES ('hotspot_selected', ?, JSON_OBJECT('inSet', ?, 'payloadHash', ?, 'lastSeq', ?),
                        0, ?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE in_set = VALUES(in_set),
                    payload_hash = VALUES(payload_hash), last_seq = VALUES(last_seq),
                    state_json = VALUES(state_json)
                """, articleId, inSet, payloadHash, lastSeq,
                articleId, inSet, payloadHash, lastSeq);
    }

    @Override
    public long currentCacheVersion(String scope) {
        List<Long> rows = jdbc.query(
                "SELECT version FROM runtime_derived_versions WHERE scope = ?",
                (rs, rowNum) -> rs.getLong(1), scope);
        return rows.isEmpty() ? 0L : rows.get(0);
    }

    private static Story mapStory(ResultSet rs) throws SQLException {
        return Story.builder()
                .id(rs.getLong("id"))
                .publicId(rs.getString("public_id"))
                .title(rs.getString("title"))
                .firstReportAt(HotspotPublicSql.instant(rs.getObject("first_report_at")))
                .latestAt(HotspotPublicSql.instant(rs.getObject("latest_at")))
                .digest(rs.getString("digest"))
                .digestUpdatedAt(HotspotPublicSql.instant(rs.getObject("digest_updated_at")))
                .digestVersion(rs.getInt("digest_version"))
                .summary(rs.getString("summary"))
                .mergedInto(rs.getObject("merged_into") == null ? null : rs.getLong("merged_into"))
                .version(rs.getInt("version"))
                .origin(parseStoryOrigin(rs.getString("origin")))
                .createdAt(HotspotPublicSql.instant(rs.getObject("created_at")))
                .updatedAt(HotspotPublicSql.instant(rs.getObject("updated_at")))
                .build();
    }

    private static Report mapReport(ResultSet rs) throws SQLException {
        return Report.builder()
                .id(rs.getLong("id"))
                .kind(parseReportKind(rs.getString("kind")))
                .key(rs.getString("key"))
                .windowStart(HotspotPublicSql.instant(rs.getObject("window_start")))
                .windowEnd(HotspotPublicSql.instant(rs.getObject("window_end")))
                .content(HotspotPublicSql.parseJson(rs.getString("content")))
                .generatedAt(HotspotPublicSql.instant(rs.getObject("generated_at")))
                .issueNumber(rs.getObject("issue_number") == null
                        ? null : rs.getInt("issue_number"))
                .revision(rs.getInt("revision"))
                .createdAt(HotspotPublicSql.instant(rs.getObject("created_at")))
                .updatedAt(HotspotPublicSql.instant(rs.getObject("updated_at")))
                .build();
    }

    private static ReportKind parseReportKind(String value) {
        for (ReportKind kind : ReportKind.values()) {
            if (kind.value().equalsIgnoreCase(value)) {
                return kind;
            }
        }
        return null;
    }

    private static StoryOrigin parseStoryOrigin(String value) {
        for (StoryOrigin origin : StoryOrigin.values()) {
            if (origin.value().equalsIgnoreCase(value)) {
                return origin;
            }
        }
        return null;
    }

}
