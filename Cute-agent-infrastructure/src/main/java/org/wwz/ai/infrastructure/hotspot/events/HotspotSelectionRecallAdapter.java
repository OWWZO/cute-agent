package org.wwz.ai.infrastructure.hotspot.events;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.events.HotspotSelectionRecallPort;

import javax.sql.DataSource;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

/**
 * 精选卡召回直接读热点库：只走索引和主键，不调用模型，也不缓存正文。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotSelectionRecallAdapter implements HotspotSelectionRecallPort {

    private static final String REPORT_COLUMNS = """
            p.article_id, p.fact_id, p.title, p.original_title, p.summary,
            s.name AS source_name, p.first_party, p.published_at,
            a.publication_time, a.body_text,
            JSON_UNQUOTE(JSON_EXTRACT(an.output, '$.scope')) AS scope, f.conditions,
            e.vec_i8
            """;

    private static final String REPORT_JOINS = """
            FROM hotspot_publication p
            JOIN hotspot_article a ON a.id = p.article_id
            JOIN hotspot_source s ON s.id = p.source_id
            LEFT JOIN hotspot_analysis an ON an.id = p.analysis_id
            LEFT JOIN hotspot_fact f ON f.id = p.fact_id
            LEFT JOIN memory_embeddings e
                   ON e.kind = 'article' AND e.ref_id = p.article_id COLLATE utf8mb4_unicode_ci AND e.model = 'default'
            """;

    private final JdbcTemplate jdbc;

    public HotspotSelectionRecallAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public boolean factHasCard(long factId, String excludeArticleId, Instant now) {
        List<Integer> rows = jdbc.query("""
                SELECT 1 FROM hotspot_publication
                WHERE fact_id = ? AND article_id <> ?
                  AND selected = 1 AND visibility = 'public'
                  AND (visible_after IS NULL OR visible_after <= ?)
                LIMIT 1
                """, (rs, rowNum) -> 1, factId, excludeArticleId, utc(now));
        return !rows.isEmpty();
    }

    @Override
    public List<SelectedReport> selectedReports(Instant since, Instant now, String excludeArticleId) {
        return jdbc.query("SELECT " + REPORT_COLUMNS + REPORT_JOINS + """
                WHERE p.selected = 1 AND p.visibility = 'public'
                  AND p.discovered_at >= ?
                  AND p.article_id <> ?
                  AND (p.visible_after IS NULL OR p.visible_after <= ?)
                ORDER BY p.discovered_at DESC
                """, (rs, rowNum) -> map(rs), utc(since), excludeArticleId, utc(now));
    }

    @Override
    public List<SelectedReport> reportsAround(Instant from, Instant to, String excludeArticleId,
                                              Long excludeFactId, Instant now) {
        List<Object> args = new ArrayList<>();
        StringBuilder sql = new StringBuilder("SELECT ").append(REPORT_COLUMNS).append(REPORT_JOINS)
                .append("""
                        WHERE p.selected = 1 AND p.visibility = 'public'
                          AND p.timeline_at BETWEEN ? AND ?
                          AND p.article_id <> ?
                          AND (p.visible_after IS NULL OR p.visible_after <= ?)
                        """);
        args.add(utc(from));
        args.add(utc(to));
        args.add(excludeArticleId);
        args.add(utc(now));
        if (excludeFactId != null) {
            sql.append(" AND (p.fact_id IS NULL OR p.fact_id <> ?)");
            args.add(excludeFactId);
        }
        sql.append(" ORDER BY p.timeline_at DESC");
        return jdbc.query(sql.toString(), (rs, rowNum) -> map(rs), args.toArray());
    }

    private static SelectedReport map(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new SelectedReport(
                rs.getString("article_id"),
                rs.getObject("fact_id") == null ? null : rs.getLong("fact_id"),
                rs.getString("title"),
                rs.getString("original_title"),
                rs.getString("summary"),
                rs.getString("source_name"),
                rs.getBoolean("first_party"),
                instant(rs.getObject("published_at")),
                rs.getString("publication_time"),
                rs.getString("scope"),
                rs.getString("conditions"),
                rs.getString("body_text"),
                rs.getBytes("vec_i8"));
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
        if (value instanceof Timestamp timestamp) {
            return timestamp.toInstant();
        }
        return Instant.parse(String.valueOf(value));
    }
}
