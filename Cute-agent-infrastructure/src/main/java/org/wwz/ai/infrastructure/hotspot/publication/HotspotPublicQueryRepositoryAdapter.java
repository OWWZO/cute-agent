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
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM hotspot_publication p");
        sql.append(" JOIN hotspot_source s ON s.id = p.source_id WHERE ");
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
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM hotspot_publication p");
        sql.append(" JOIN hotspot_source s ON s.id = p.source_id WHERE ");
        sql.append("p.visibility = 'public' AND p.eligible = 1"
                + " AND (p.visible_after IS NULL OR p.visible_after <= ?)");
        args.add(HotspotPublicSql.utc(query.getNow()));
        if ("selected".equals(query.getMode())) {
            sql.append(" AND p.selected = 1 AND p.seat = 1");
        }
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
                "SELECT MAX(updated_at) FROM hotspot_publication WHERE eligible = 1", Object.class);
        return HotspotPublicSql.instant(value);
    }

    private String publicScope(ItemQuery query, List<Object> args) {
        StringBuilder scope = new StringBuilder();
        if (query.isSitePool()) {
            scope.append("p.visibility = 'public' AND p.eligible = 1");
        } else {
            scope.append("p.visibility IN ('public', 'summary-only') AND p.eligible = 1");
        }
        scope.append(" AND (p.visible_after IS NULL OR p.visible_after <= ?)");
        args.add(HotspotPublicSql.utc(query.getNow()));
        if (!query.isSitePool() && "selected".equals(query.getMode())) {
            scope.append(" AND p.selected = 1 AND p.seat = 1");
        } else if (query.getQ() == null || query.getQ().isBlank()) {
            scope.append(" AND (p.score IS NULL OR p.score >= ?)");
            args.add(browseFloor);
        }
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

    private static String sortExpression(ItemQuery query) {
        if ("published".equals(query.getBy())) {
            return "COALESCE(p.published_at, p.discovered_at)";
        }
        return "selected".equals(query.getMode()) ? "p.sort_at" : "p.timeline_at";
    }

    @Override
    public Optional<PublicItem> findPublicItem(String articleId) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS
                        + " WHERE p.article_id = ? AND p.visibility IN ('public', 'summary-only')"
                        + " AND p.eligible = 1 AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))",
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
    public List<PublicItem> listIndexableItems(int limit) {
        return jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                WHERE p.visibility = 'public' AND p.eligible = 1 AND p.indexable = 1
                  AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))
                ORDER BY p.timeline_at DESC, p.article_id DESC LIMIT ?
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs), limit);
    }

    @Override
    public Optional<StoryLookup> resolveStory(String publicId) {
        if (publicId == null || publicId.isBlank() || publicId.length() > 128) {
            return Optional.empty();
        }
        List<Long> direct = jdbc.query("SELECT id FROM hotspot_story WHERE public_id = ?",
                (rs, rowNum) -> rs.getLong(1), publicId);
        Long storyId;
        if (!direct.isEmpty()) {
            storyId = direct.get(0);
        } else {
            List<Long> aliases = jdbc.query("SELECT story_id FROM hotspot_story_alias WHERE public_id = ?",
                    (rs, rowNum) -> rs.getLong(1), publicId);
            if (aliases.isEmpty()) {
                return Optional.of(StoryLookup.builder().kind(StoryLookup.Kind.NOT_FOUND).build());
            }
            storyId = aliases.get(0);
        }
        List<Story> stories = jdbc.query("SELECT * FROM hotspot_story WHERE id = ?",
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
            List<Story> next = jdbc.query("SELECT * FROM hotspot_story WHERE id = ?",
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
        List<Story> rows = jdbc.query("SELECT * FROM hotspot_story WHERE id = ?",
                (rs, rowNum) -> mapStory(rs), storyId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<PublicItem> listStoryReports(long storyId) {
        List<PublicItem> rows = jdbc.query(HotspotPublicSql.ITEM_COLUMNS + """
                WHERE f.story_id = ?
                  AND p.visibility IN ('public', 'summary-only') AND p.eligible = 1
                  AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))
                ORDER BY p.timeline_at DESC, p.article_id DESC
                """, (rs, rowNum) -> HotspotPublicSql.mapItem(rs), storyId);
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
                FROM hotspot_story_link l
                JOIN hotspot_story st ON st.id = l.other_id
                WHERE l.story_id = ? AND st.merged_into IS NULL
                ORDER BY st.latest_at DESC, st.id DESC
                """, (rs, rowNum) -> new StoryLinkRecord(
                rs.getLong("other_id"), rs.getString("public_id"),
                rs.getString("title"), rs.getString("relation")), storyId);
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
        sql.append(") AND p.visibility IN ('public', 'summary-only') AND p.eligible = 1"
                + " AND (p.visible_after IS NULL OR p.visible_after <= ?)");
        args.add(HotspotPublicSql.utc(query.getNow()));
        appendFilters(query, sql, args);
        sql.append(" ORDER BY p.timeline_at DESC, p.article_id DESC LIMIT ?");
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
                "SELECT id FROM hotspot_fact WHERE public_id = ?",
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
                       st.first_report_at, st.latest_at,
                       COUNT(DISTINCT p.article_id) AS report_count,
                       COUNT(DISTINCT p.source_id) AS source_count
                FROM hotspot_story st
                JOIN hotspot_fact f ON f.story_id = st.id
                JOIN hotspot_publication p ON (p.fact_id = f.id OR p.story_id = st.id)
                WHERE st.merged_into IS NULL
                  AND p.visibility = 'public' AND p.eligible = 1
                  AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))
                GROUP BY st.id
                ORDER BY st.latest_at DESC, st.id DESC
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
                SELECT COUNT(DISTINCT st.id)
                FROM hotspot_story st
                JOIN hotspot_fact f ON f.story_id = st.id
                JOIN hotspot_publication p ON (p.fact_id = f.id OR p.story_id = st.id)
                WHERE st.merged_into IS NULL
                  AND p.visibility = 'public' AND p.eligible = 1
                  AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))
                """, Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public long countEnabledSources() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hotspot_source WHERE enabled = 1", Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public Map<String, Integer> countEnabledSourcesByKind() {
        Map<String, Integer> out = new java.util.LinkedHashMap<>();
        jdbc.query("SELECT kind, COUNT(*) AS n FROM hotspot_source WHERE enabled = 1"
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
                FROM hotspot_source WHERE enabled = 1
                ORDER BY tier ASC, name ASC LIMIT ?
                """, (rs, rowNum) -> new SourceSummary(
                rs.getString("id"), rs.getString("name"), rs.getString("kind"),
                rs.getString("tier"), rs.getString("participation_mode")), limit);
    }

    @Override
    public long countDailies() {
        Long count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM hotspot_report WHERE kind = 'daily'", Long.class);
        return count == null ? 0L : count;
    }

    @Override
    public List<Report> listReports(ReportKind kind, int limit) {
        return jdbc.query("SELECT * FROM hotspot_report WHERE kind = ? ORDER BY `key` DESC LIMIT ?",
                (rs, rowNum) -> mapReport(rs), kind.value(), limit);
    }

    @Override
    public Optional<Report> findReport(ReportKind kind, String key) {
        List<Report> rows = jdbc.query("SELECT * FROM hotspot_report WHERE kind = ? AND `key` = ?",
                (rs, rowNum) -> mapReport(rs), kind.value(), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<Report> findLatestReport(ReportKind kind) {
        List<Report> rows = jdbc.query(
                "SELECT * FROM hotspot_report WHERE kind = ? ORDER BY `key` DESC LIMIT 1",
                (rs, rowNum) -> mapReport(rs), kind.value());
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public Optional<HotRankingRecord> findLatestHotRanking() {
        List<HotRankingRecord> rows = jdbc.query("""
                SELECT id, computed_at, rule_version, entries, evidence
                FROM hotspot_hot_ranking WHERE published = 1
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
                JOIN hotspot_selected_state ss ON ss.article_id = p.article_id AND ss.in_set = 1
                WHERE p.visibility IN ('public', 'summary-only') AND p.eligible = 1
                  AND p.selected = 1 AND p.seat = 1
                  AND (p.visible_after IS NULL OR p.visible_after <= ?)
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
    public long maxSelectedLedgerSeq() {
        Long value = jdbc.queryForObject("SELECT COALESCE(MAX(seq), 0) FROM hotspot_selected_ledger",
                Long.class);
        return value == null ? 0L : value;
    }

    @Override
    public List<SelectedLedgerRow> listSelectedLedgerAfter(long seq, int limit) {
        return jdbc.query("""
                SELECT seq, article_id, op, changed_at, payload
                FROM hotspot_selected_ledger WHERE seq > ? ORDER BY seq ASC LIMIT ?
                """, (rs, rowNum) -> new SelectedLedgerRow(
                rs.getLong("seq"), rs.getString("article_id"), rs.getString("op"),
                HotspotPublicSql.instant(rs.getObject("changed_at")), rs.getString("payload")),
                seq, limit);
    }

    @Override
    public Optional<SelectedStateRow> findSelectedState(String articleId) {
        List<SelectedStateRow> rows = jdbc.query("""
                SELECT article_id, in_set, payload_hash, last_seq
                FROM hotspot_selected_state WHERE article_id = ?
                """, (rs, rowNum) -> new SelectedStateRow(
                rs.getString("article_id"), rs.getBoolean("in_set"),
                rs.getString("payload_hash"), rs.getLong("last_seq")), articleId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public long appendSelectedLedger(String articleId, String op, String payload, Instant changedAt) {
        List<Long> latest = jdbc.query(
                "SELECT seq FROM hotspot_selected_ledger ORDER BY seq DESC LIMIT 1 FOR UPDATE",
                (rs, rowNum) -> rs.getLong(1));
        long seq = latest.isEmpty() ? 1L : latest.get(0) + 1L;
        jdbc.update("""
                INSERT INTO hotspot_selected_ledger (seq, article_id, op, changed_at, payload)
                VALUES (?, ?, ?, ?, ?)
                """, seq, articleId, op,
                HotspotPublicSql.utc(changedAt == null ? Instant.now() : changedAt), payload);
        return seq;
    }

    @Override
    public void upsertSelectedState(String articleId, boolean inSet, String payloadHash, long lastSeq) {
        jdbc.update("""
                INSERT INTO hotspot_selected_state (article_id, in_set, payload_hash, last_seq)
                VALUES (?, ?, ?, ?)
                ON DUPLICATE KEY UPDATE in_set = VALUES(in_set),
                    payload_hash = VALUES(payload_hash), last_seq = VALUES(last_seq)
                """, articleId, inSet, payloadHash, lastSeq);
    }

    @Override
    public long currentCacheVersion(String scope) {
        List<Long> rows = jdbc.query(
                "SELECT version FROM hotspot_cache_version WHERE scope = ?",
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
