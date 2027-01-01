package org.wwz.ai.infrastructure.hotspot.operations;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.HotspotRetentionRepository;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class HotspotRetentionRepositoryAdapter implements HotspotRetentionRepository {

    private final JdbcTemplate jdbc;

    public HotspotRetentionRepositoryAdapter(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public int deleteJobRuns(Instant normalBefore, Instant failedBefore) {
        return jdbc.update("""
                DELETE FROM scheduler_job_runs
                WHERE run_kind = 'job' AND status <> 'running' AND started_at < ?
                  AND (status <> 'failed' OR started_at < ?)
                """, utc(normalBefore), utc(failedBefore));
    }

    @Override
    public int deleteFetchRuns(Instant before) {
        return jdbc.update("""
                DELETE f FROM scheduler_job_runs f
                JOIN (SELECT source_id, MAX(started_at) max_started
                        FROM scheduler_job_runs WHERE run_kind = 'fetch'
                        GROUP BY source_id) latest
                  ON latest.source_id = f.source_id
                WHERE f.run_kind = 'fetch' AND f.status <> 'running' AND f.started_at < ?
                  AND f.started_at < latest.max_started
                """, utc(before));
    }

    @Override
    public int deleteIngestEvents(Instant before) {
        return jdbc.update("DELETE FROM hotspot_ingest_event WHERE created_at < ?", utc(before));
    }

    @Override
    public int deleteStoryHeat(Instant before) {
        return jdbc.update("DELETE FROM hotspot_story_heat_hourly WHERE `hour` < ?", utc(before));
    }

    @Override
    public int deleteGroupingDecisions(Instant before) {
        return jdbc.update("DELETE FROM hotspot_grouping_decision WHERE created_at < ?", utc(before));
    }

    @Override
    public int deleteEmbeddings(Instant before) {
        return jdbc.update("DELETE FROM memory_embeddings WHERE kind IS NOT NULL AND created_at < ?", utc(before));
    }

    @Override
    public int compactDeliveryPayloads(Instant before) {
        return jdbc.update("""
                UPDATE runtime_outbox SET payload = JSON_OBJECT('_archived', true)
                WHERE projection_kind = 'hotspot_delivery' AND status IN ('sent', 'skipped')
                  AND COALESCE(sent_at, updated_at) < ?
                  AND payload IS NOT NULL
                  AND (JSON_EXTRACT(payload, '$._archived') IS NULL
                       OR JSON_EXTRACT(payload, '$._archived') <> true)
                """, utc(before));
    }

    @Override
    public int deleteExpiredDeliveryLeases(Instant now) {
        return jdbc.update("DELETE FROM runtime_work_items WHERE work_class = 'delivery_lease' AND expires_at < ?", utc(now));
    }

    @Override
    public int deleteExpiredFeedbackBans(Instant now) {
        return jdbc.update("DELETE FROM feed_interaction_restrictions WHERE restriction_kind = 'feedback_ban' AND expires_at IS NOT NULL AND expires_at < ?",
                utc(now));
    }

    @Override
    public int deleteExpiredFeedbackSubmissionStates(Instant now) {
        return jdbc.update("DELETE FROM runtime_work_items WHERE work_class = 'feedback_submission' AND expires_at < ?", utc(now));
    }

    @Override
    public int deleteExpiredMediaRevocations(Instant now) {
        return jdbc.update("DELETE FROM hotspot_media_revocation WHERE expires_at < ?", utc(now));
    }

    @Override
    public int compactReceiptResponses(Instant before, Instant collectionBefore) {
        int collections = jdbc.update("""
                UPDATE runtime_llm_calls
                SET response = JSON_OBJECT('_archived', true),
                    status = 'completed',
                    completed_at = COALESCE(completed_at, received_at, updated_at)
                WHERE logical_key IS NOT NULL AND (
                    (status = 'completed' AND COALESCE(completed_at, created_at) < ?)
                    OR (status = 'received' AND COALESCE(received_at, updated_at) < ?
                        AND (service <> 'jina'
                             OR purpose IN ('source_listing', 'source_detail', 'body_fallback')))
                )
                  AND (service = 'jina'
                       OR (service = 'socialdata'
                           AND purpose IN ('source_fetch', 'x_rename_check', 'monitor.scan', 'monitor.lookback'))
                       OR (service = 'dajiala' AND purpose = 'mp_history'))
                  AND purpose NOT LIKE 'eval_%'
                  AND response IS NOT NULL
                  AND (JSON_EXTRACT(response, '$._archived') IS NULL
                       OR JSON_EXTRACT(response, '$._archived') <> true)
                """, utc(collectionBefore), utc(collectionBefore));
        int slimmed = jdbc.update("""
                UPDATE runtime_llm_calls
                SET response = CASE
                    WHEN JSON_CONTAINS_PATH(response, 'one', '$.content')
                        THEN JSON_OBJECT('content',
                            JSON_UNQUOTE(JSON_EXTRACT(response, '$.content')))
                    ELSE JSON_OBJECT('_archived', true)
                END
                WHERE logical_key IS NOT NULL AND status IN ('completed', 'received')
                  AND COALESCE(completed_at, created_at) < ?
                  AND response IS NOT NULL
                  AND JSON_EXTRACT(response, '$._archived') IS NULL
                  AND (JSON_CONTAINS_PATH(response, 'one', '$.content') = 0
                       OR JSON_LENGTH(JSON_KEYS(response)) > 1)
                """, utc(before));
        return collections + slimmed;
    }

    @Override
    public int pruneDerivedCache(List<Path> dirs, Instant before, long maxBytes) {
        Map<String, CacheGroup> groups = new LinkedHashMap<>();
        for (Path dir : dirs) {
            if (dir == null || !Files.isDirectory(dir)) {
                continue;
            }
            try (Stream<Path> stream = Files.list(dir)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    String name = file.getFileName().toString();
                    if (name.startsWith(".")) {
                        continue;
                    }
                    String stem = file.getParent().resolve(stripCacheSuffix(name)).toString();
                    CacheGroup group = groups.computeIfAbsent(stem, key -> new CacheGroup());
                    group.files.add(file);
                    group.bytes += Files.size(file);
                    Instant modified = Files.getLastModifiedTime(file).toInstant();
                    if (group.modifiedAt == null || modified.isAfter(group.modifiedAt)) {
                        group.modifiedAt = modified;
                    }
                }
            } catch (IOException ignored) {
                // 目录不可读时跳过，不影响数据库清理
            }
        }
        int removed = 0;
        List<CacheGroup> live = new ArrayList<>();
        long total = 0;
        for (CacheGroup group : groups.values()) {
            if (group.modifiedAt != null && group.modifiedAt.isBefore(before)) {
                removed += deleteGroup(group);
            } else {
                live.add(group);
                total += group.bytes;
            }
        }
        if (total > maxBytes) {
            live.sort(Comparator.comparing(group -> group.modifiedAt));
            for (CacheGroup group : live) {
                if (total <= maxBytes) {
                    break;
                }
                removed += deleteGroup(group);
                total -= group.bytes;
            }
        }
        return removed;
    }

    @Override
    public int pruneFeedbackScreenshots(Instant before, Path dir) {
        int removed = 0;
        List<Map<String, Object>> rows = jdbc.queryForList("""
                SELECT id, screenshot_key, forwarded_at, created_at
                FROM feed_interactions WHERE screenshot_key IS NOT NULL
                """);
        for (Map<String, Object> row : rows) {
            Instant forwardedAt = toInstant(row.get("forwarded_at"));
            Instant createdAt = toInstant(row.get("created_at"));
            boolean forwarded = forwardedAt != null;
            boolean expired = createdAt != null && createdAt.isBefore(before);
            if (!forwarded && !expired) {
                continue;
            }
            String key = String.valueOf(row.get("screenshot_key"));
            Path file = dir.resolve(Path.of(key).getFileName().toString());
            try {
                if (Files.deleteIfExists(file)) {
                    removed++;
                }
            } catch (IOException ignored) {
                // 文件删除失败仍清掉数据库引用
            }
            jdbc.update("UPDATE feed_interactions SET screenshot_key = NULL WHERE id = ?",
                    ((Number) row.get("id")).longValue());
        }
        if (dir != null && Files.isDirectory(dir)) {
            try (Stream<Path> stream = Files.list(dir)) {
                for (Path file : stream.filter(Files::isRegularFile).toList()) {
                    FileTime modified = Files.getLastModifiedTime(file);
                    if (modified.toInstant().isBefore(before) && Files.deleteIfExists(file)) {
                        removed++;
                    }
                }
            } catch (IOException ignored) {
                // 忽略目录清理失败
            }
        }
        return removed;
    }

    private static int deleteGroup(CacheGroup group) {
        int removed = 0;
        for (Path file : group.files) {
            try {
                if (Files.deleteIfExists(file)) {
                    removed++;
                }
            } catch (IOException ignored) {
                // 忽略单个文件删除失败
            }
        }
        return removed;
    }

    private static String stripCacheSuffix(String name) {
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static Instant toInstant(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time.toInstant(ZoneOffset.UTC);
        }
        if (value instanceof java.sql.Timestamp time) {
            return time.toInstant();
        }
        if (value instanceof Instant instant) {
            return instant;
        }
        return null;
    }

    private static final class CacheGroup {
        private final List<Path> files = new ArrayList<>();
        private long bytes;
        private Instant modifiedAt;
    }
}
