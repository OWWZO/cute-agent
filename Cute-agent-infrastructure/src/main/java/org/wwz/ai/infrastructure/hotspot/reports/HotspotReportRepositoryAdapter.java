package org.wwz.ai.infrastructure.hotspot.reports;

import com.alibaba.fastjson.JSON;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.wwz.ai.domain.hotspot.model.Report;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import javax.sql.DataSource;
import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotReportRepositoryAdapter implements HotspotReportRepository {

    private final JdbcTemplate jdbc;

    public HotspotReportRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public Optional<Report> find(ReportKind kind, String key) {
        List<Report> rows = jdbc.query(
                "SELECT * FROM hotspot_report WHERE kind=? AND `key`=?",
                (rs, rowNum) -> mapReport(rs), kind.value(), key);
        return rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
    }

    @Override
    public List<Report> listDailies(String startKey, String endKey) {
        return jdbc.query("""
                SELECT * FROM hotspot_report
                WHERE kind='daily' AND `key`>=? AND `key`<=? ORDER BY `key`
                """, (rs, rowNum) -> mapReport(rs), startKey, endKey);
    }

    @Override
    public List<String> listKeys(ReportKind kind) {
        return jdbc.query("SELECT `key` FROM hotspot_report WHERE kind=? ORDER BY `key` DESC",
                (rs, rowNum) -> rs.getString(1), kind.value());
    }

    @Override
    public List<HotspotReportItem> listCandidates(Instant start, Instant end, boolean selectedOnly) {
        String sql = """
                SELECT p.article_id, p.title, p.summary, p.url, p.category, p.tags, p.score,
                       p.selected, p.eligible, p.backfill, p.timeline_at, p.published_at,
                       p.source_id, s.name AS source_name, s.kind AS source_kind, s.tier AS source_tier,
                       s.participation_mode, p.first_party,
                       f.id AS fact_id, f.public_id AS fact_public_id, f.title AS fact_title,
                       f.conditions AS fact_conditions, fa.role AS fact_role,
                       st.id AS story_id, st.public_id AS story_public_id, st.title AS story_title
                FROM hotspot_publication p
                JOIN hotspot_source s ON s.id = p.source_id
                LEFT JOIN hotspot_fact f ON f.id = p.fact_id
                LEFT JOIN hotspot_fact_article fa ON fa.fact_id = f.id AND fa.article_id = p.article_id
                LEFT JOIN hotspot_story st ON st.id = COALESCE(f.story_id, p.story_id)
                WHERE p.visibility='public' AND p.eligible=1 AND p.backfill=0
                  AND (p.visible_after IS NULL OR p.visible_after <= NOW(3))
                  AND p.timeline_at >= ? AND p.timeline_at < ?
                """ + (selectedOnly ? " AND p.selected=1" : "")
                + " ORDER BY p.timeline_at, p.article_id";
        return jdbc.query(sql, (rs, rowNum) -> mapItem(rs), utc(start), utc(end));
    }

    @Override
    public List<HotspotReportItem> listItemsByArticleIds(List<String> articleIds) {
        if (articleIds == null || articleIds.isEmpty()) {
            return List.of();
        }
        String marks = String.join(",", articleIds.stream().map(id -> "?").toList());
        List<Object> args = new ArrayList<>(articleIds);
        return jdbc.query("""
                SELECT p.article_id, p.title, p.summary, p.url, p.category, p.tags, p.score,
                       p.selected, p.eligible, p.backfill, p.timeline_at, p.published_at,
                       p.source_id, s.name AS source_name, s.kind AS source_kind, s.tier AS source_tier,
                       s.participation_mode, p.first_party,
                       f.id AS fact_id, f.public_id AS fact_public_id, f.title AS fact_title,
                       f.conditions AS fact_conditions, fa.role AS fact_role,
                       st.id AS story_id, st.public_id AS story_public_id, st.title AS story_title
                FROM hotspot_publication p
                JOIN hotspot_source s ON s.id = p.source_id
                LEFT JOIN hotspot_fact f ON f.id = p.fact_id
                LEFT JOIN hotspot_fact_article fa ON fa.fact_id = f.id AND fa.article_id = p.article_id
                LEFT JOIN hotspot_story st ON st.id = COALESCE(f.story_id, p.story_id)
                WHERE p.article_id IN (%s) AND p.visibility='public' AND p.eligible=1
                ORDER BY p.timeline_at, p.article_id
                """.formatted(marks), (rs, rowNum) -> mapItem(rs), args.toArray());
    }

    @Override
    @Transactional(transactionManager = "hotspotTransactionManager", rollbackFor = Exception.class)
    public Report save(Report report, String reason) {
        Optional<Report> existing = find(report.getKind(), report.getKey());
        if (existing.isPresent() && (reason == null || reason.isBlank())) {
            return existing.get();
        }
        Instant now = Instant.now();
        if (existing.isEmpty()) {
            Integer nextIssue = jdbc.queryForObject(
                    "SELECT COALESCE(MAX(issue_number), 0) + 1 FROM hotspot_report WHERE kind=?",
                    Integer.class, report.getKind().value());
            int issueNumber = report.getIssueNumber() != null && report.getIssueNumber() > 0
                    ? report.getIssueNumber() : (nextIssue == null ? 1 : nextIssue);
            final String sql = """
                    INSERT INTO hotspot_report
                        (kind, `key`, window_start, window_end, content, generated_at, issue_number,
                         revision, created_at, updated_at)
                    VALUES (?,?,?,?,?,?,?,?,?,?)
                    """;
            GeneratedKeyHolder keyHolder = new GeneratedKeyHolder();
            jdbc.update(connection -> {
                PreparedStatement ps = connection.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS);
                ps.setString(1, report.getKind().value());
                ps.setString(2, report.getKey());
                ps.setObject(3, utc(report.getWindowStart()));
                ps.setObject(4, utc(report.getWindowEnd()));
                ps.setString(5, json(report.getContent()));
                ps.setObject(6, utc(report.getGeneratedAt() == null ? now : report.getGeneratedAt()));
                ps.setInt(7, issueNumber);
                ps.setInt(8, 1);
                ps.setObject(9, utc(now));
                ps.setObject(10, utc(now));
                return ps;
            }, keyHolder);
            Number id = keyHolder.getKey();
            incrementCacheVersions();
            return find(report.getKind(), report.getKey()).orElseGet(() -> Report.builder()
                    .id(id == null ? null : id.longValue())
                    .kind(report.getKind())
                    .key(report.getKey())
                    .windowStart(report.getWindowStart())
                    .windowEnd(report.getWindowEnd())
                    .content(report.getContent())
                    .generatedAt(report.getGeneratedAt() == null ? now : report.getGeneratedAt())
                    .issueNumber(issueNumber)
                    .revision(1)
                    .createdAt(now)
                    .updatedAt(now)
                    .build());
        }
        Report current = existing.get();
        jdbc.update("""
                INSERT INTO hotspot_report_revision (report_id, revision, content, generated_at, reason)
                VALUES (?,?,?,?,?)
                ON DUPLICATE KEY UPDATE content=VALUES(content), generated_at=VALUES(generated_at), reason=VALUES(reason)
                """, current.getId(), current.getRevision(), json(current.getContent()),
                utc(current.getGeneratedAt()), reason);
        int nextRevision = current.getRevision() + 1;
        jdbc.update("""
                UPDATE hotspot_report SET window_start=?, window_end=?, content=?, generated_at=?,
                    revision=?, updated_at=? WHERE id=?
                """, utc(report.getWindowStart()), utc(report.getWindowEnd()), json(report.getContent()),
                utc(now), nextRevision, utc(now), current.getId());
        incrementCacheVersions();
        return find(report.getKind(), report.getKey()).orElseThrow();
    }

    private void incrementCacheVersions() {
        jdbc.update("""
                INSERT INTO hotspot_cache_version (scope, version, updated_at)
                VALUES ('reports', 1, NOW(3)) ON DUPLICATE KEY UPDATE version=version+1, updated_at=NOW(3)
                """);
        jdbc.update("""
                INSERT INTO hotspot_cache_version (scope, version, updated_at)
                VALUES ('all', 1, NOW(3)) ON DUPLICATE KEY UPDATE version=version+1, updated_at=NOW(3)
                """);
    }

    private static Report mapReport(java.sql.ResultSet rs) throws java.sql.SQLException {
        return Report.builder()
                .id(rs.getLong("id"))
                .kind(parse(ReportKind.class, rs.getString("kind")))
                .key(rs.getString("key"))
                .windowStart(instant(rs.getObject("window_start")))
                .windowEnd(instant(rs.getObject("window_end")))
                .content(parseJson(rs.getString("content")))
                .generatedAt(instant(rs.getObject("generated_at")))
                .issueNumber((Integer) rs.getObject("issue_number"))
                .revision(rs.getInt("revision"))
                .createdAt(instant(rs.getObject("created_at")))
                .updatedAt(instant(rs.getObject("updated_at")))
                .build();
    }

    private static HotspotReportItem mapItem(java.sql.ResultSet rs) throws java.sql.SQLException {
        return HotspotReportItem.builder()
                .articleId(rs.getString("article_id"))
                .title(rs.getString("title"))
                .summary(rs.getString("summary"))
                .url(rs.getString("url"))
                .category(rs.getString("category"))
                .tags(parseJson(rs.getString("tags")))
                .score(rs.getBigDecimal("score"))
                .selected(Boolean.TRUE.equals(rs.getObject("selected")))
                .eligible(Boolean.TRUE.equals(rs.getObject("eligible")))
                .backfill(Boolean.TRUE.equals(rs.getObject("backfill")))
                .timelineAt(instant(rs.getObject("timeline_at")))
                .publishedAt(instant(rs.getObject("published_at")))
                .sourceId(rs.getString("source_id"))
                .sourceName(rs.getString("source_name"))
                .sourceKind(parse(SourceKind.class, rs.getString("source_kind")))
                .sourceTier(parse(Tier.class, rs.getString("source_tier")))
                .participationMode(parse(ParticipationMode.class, rs.getString("participation_mode")))
                .firstParty(Boolean.TRUE.equals(rs.getObject("first_party")))
                .factId((Long) rs.getObject("fact_id"))
                .factPublicId(rs.getString("fact_public_id"))
                .factTitle(rs.getString("fact_title"))
                .factConditions(rs.getString("fact_conditions"))
                .factRole(parse(FactRole.class, rs.getString("fact_role")))
                .storyId((Long) rs.getObject("story_id"))
                .storyPublicId(rs.getString("story_public_id"))
                .storyTitle(rs.getString("story_title"))
                .build();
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
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return null;
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        if (value == null) {
            return null;
        }
        for (E constant : type.getEnumConstants()) {
            if (constant.name().equalsIgnoreCase(value)) {
                return constant;
            }
            try {
                Object wire = constant.getClass().getMethod("value").invoke(constant);
                if (value.equals(wire)) {
                    return constant;
                }
            } catch (ReflectiveOperationException ignored) {
                // continue
            }
        }
        return null;
    }
}
