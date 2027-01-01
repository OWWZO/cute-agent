package org.wwz.ai.infrastructure.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.HotspotOperationsRepository;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotOperationsRepositoryAdapter implements HotspotOperationsRepository {

    private static final String MODULE_ONLY = "participation_mode = 'isolated' "
            + "AND COALESCE(JSON_LENGTH(uses), 0) > 0";

    private final JdbcTemplate jdbc;

    public HotspotOperationsRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public SourceHealthSummary sourceHealthSummary(Instant weekSince) {
        List<ModuleSource> modules = jdbc.query("""
                SELECT uses, health FROM hotspot_source
                WHERE enabled = 1 AND %s
                ORDER BY id
                """.formatted(MODULE_ONLY), (rs, rowNum) ->
                new ModuleSource(strings(rs.getString("uses")),
                        "failing".equals(rs.getString("health"))));
        long[] counts = new long[4];
        jdbc.query("""
                SELECT
                  COALESCE(SUM(enabled = 1), 0) AS enabled,
                  COALESCE(SUM(enabled = 1 AND health = 'failing'), 0) AS failing,
                  COALESCE(SUM(enabled = 1 AND health = 'degraded'), 0) AS degraded,
                  COALESCE(SUM(created_at >= ?), 0) AS added
                FROM hotspot_source
                WHERE NOT (%s)
                """.formatted(MODULE_ONLY), rs -> {
            counts[0] = rs.getLong("enabled");
            counts[1] = rs.getLong("failing");
            counts[2] = rs.getLong("degraded");
            counts[3] = rs.getLong("added");
        }, utc(weekSince));
        return new SourceHealthSummary(counts[0], counts[1], counts[2], counts[3], modules);
    }

    @Override
    public ArticleWeekSummary articleWeekSummary(Instant weekSince, Instant prevSince) {
        long[] counts = new long[3];
        jdbc.query("""
                SELECT
                  COALESCE(SUM(discovered_at >= ?), 0) AS week,
                  COALESCE(SUM(discovered_at >= ? AND discovered_at < ?), 0) AS prev,
                  (SELECT COUNT(*) FROM hotspot_publication p
                   WHERE p.selected = 1 AND p.visibility <> 'withdrawn'
                     AND p.discovered_at >= ?) AS selected
                FROM hotspot_article
                WHERE discovered_at >= ?
                  AND source_id NOT IN (SELECT id FROM hotspot_source WHERE %s)
                """.formatted(MODULE_ONLY), rs -> {
            counts[0] = rs.getLong("week");
            counts[1] = rs.getLong("prev");
            counts[2] = rs.getLong("selected");
        }, utc(weekSince), utc(prevSince), utc(weekSince), utc(weekSince), utc(prevSince));
        return new ArticleWeekSummary(counts[0], counts[1], counts[2]);
    }

    @Override
    public List<SourceChange> sourceChangesSince(Instant since) {
        return jdbc.query("""
                SELECT s.id, s.name, s.enabled, s.participation_mode, s.uses,
                       a.actor, a.reason, a.created_at, a.`before`, a.`after`
                FROM runtime_events a
                JOIN hotspot_source s ON a.subject = CONCAT('source:', s.id) COLLATE utf8mb4_unicode_ci
                WHERE a.event_kind = 'audit' AND a.action = 'source.update' AND a.created_at >= ?
                ORDER BY a.created_at, a.event_seq
                """, (rs, rowNum) -> {
            List<String> uses = strings(rs.getString("uses"));
            boolean moduleOnly = "isolated".equals(rs.getString("participation_mode"))
                    && !uses.isEmpty();
            return new SourceChange(rs.getString("id"), rs.getString("name"),
                    rs.getBoolean("enabled"), moduleOnly, uses, rs.getString("actor"),
                    rs.getString("reason"), instant(rs.getObject("created_at")),
                    rs.getString("before"), rs.getString("after"));
        }, utc(since));
    }

    @Override
    public List<XRenameCandidate> listXRenameCandidates(Instant quietBefore) {
        return jdbc.query("""
                SELECT s.id, s.name, s.config, recent.tweet_ids, recent.last_discovered
                FROM hotspot_source s
                JOIN (
                  SELECT source_id, MAX(discovered_at) AS last_discovered,
                         SUBSTRING_INDEX(GROUP_CONCAT(tweet_id ORDER BY discovered_at DESC,
                                                      published_at DESC SEPARATOR ','), ',', 3) AS tweet_ids
                  FROM (
                    SELECT source_id, discovered_at, published_at,
                           COALESCE(JSON_UNQUOTE(JSON_EXTRACT(x_post, '$.tweetId')),
                                    CASE WHEN identity_key LIKE 'x:%'
                                         THEN SUBSTRING(identity_key, 3) END) AS tweet_id
                    FROM hotspot_article
                    WHERE x_post IS NOT NULL OR identity_key LIKE 'x:%'
                  ) posts
                  WHERE tweet_id IS NOT NULL AND tweet_id <> ''
                  GROUP BY source_id
                ) recent ON recent.source_id = s.id
                WHERE s.enabled = 1 AND s.kind = 'x_search'
                  AND JSON_UNQUOTE(JSON_EXTRACT(s.config, '$.query')) REGEXP '(from:|@)[A-Za-z0-9_]+'
                  AND recent.last_discovered < ?
                ORDER BY s.id
                """, (rs, rowNum) -> {
            JSONObject config = parseObject(rs.getString("config"));
            List<String> tweets = new ArrayList<>();
            String raw = rs.getString("tweet_ids");
            if (raw != null && !raw.isBlank()) {
                for (String id : raw.split(",")) {
                    if (!id.isBlank()) {
                        tweets.add(id.trim());
                    }
                }
            }
            return new XRenameCandidate(rs.getString("id"), rs.getString("name"),
                    config.getString("query"), config.getString("xUserId"), tweets);
        }, utc(quietBefore));
    }

    @Override
    public void applyXRename(String sourceId, String query, String name, String xUserId,
                             String oldHandle) {
        if (xUserId == null || xUserId.isBlank()) {
            jdbc.update("""
                    UPDATE hotspot_source
                    SET config = JSON_SET(config, '$.query', ?), name = ?, updated_at = UTC_TIMESTAMP(3)
                    WHERE id = ?
                    """, query, name, sourceId);
            return;
        }
        jdbc.update("""
                UPDATE hotspot_source
                SET config = JSON_SET(config, '$.query', ?, '$.xUserId', ?),
                    name = ?, updated_at = UTC_TIMESTAMP(3)
                WHERE id = ?
                """, query, xUserId, name, sourceId);
        jdbc.update("""
                UPDATE hotspot_article
                SET x_post = JSON_SET(x_post, '$.authorUserId', ?)
                WHERE source_id = ? AND x_post IS NOT NULL
                  AND JSON_UNQUOTE(JSON_EXTRACT(x_post, '$.authorUserId')) IS NULL
                  AND LOWER(COALESCE(JSON_UNQUOTE(JSON_EXTRACT(x_post, '$.handle')), '')) = ?
                """, xUserId, sourceId, oldHandle.toLowerCase());
    }

    @Override
    public void pinXUserId(String sourceId, String xUserId) {
        if (xUserId == null || xUserId.isBlank()) {
            return;
        }
        jdbc.update("""
                UPDATE hotspot_source
                SET config = JSON_SET(config, '$.xUserId', ?), updated_at = UTC_TIMESTAMP(3)
                WHERE id = ? AND JSON_UNQUOTE(JSON_EXTRACT(config, '$.xUserId')) IS NULL
                """, xUserId, sourceId);
    }

    private static JSONObject parseObject(String raw) {
        if (raw == null || raw.isBlank()) {
            return new JSONObject();
        }
        try {
            JSONObject object = JSON.parseObject(raw);
            return object == null ? new JSONObject() : object;
        } catch (RuntimeException ignored) {
            return new JSONObject();
        }
    }

    private static List<String> strings(String raw) {
        if (raw == null || raw.isBlank()) {
            return List.of();
        }
        try {
            JSONArray array = JSON.parseArray(raw);
            List<String> out = new ArrayList<>();
            if (array != null) {
                for (Object value : array) {
                    if (value != null) {
                        out.add(String.valueOf(value));
                    }
                }
            }
            return out;
        } catch (RuntimeException ignored) {
            return List.of();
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
}
