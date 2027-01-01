package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.operations.HotspotCleanupService;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.infrastructure.hotspot.operations.HotspotRetentionRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * T133：保留策略按 data-model 第 6 节清理历史数据、压缩回执与通知载荷，并清理派生缓存。
 */
public class CleanupRetentionTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotRetentionRepositoryAdapter repository;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        repository = new HotspotRetentionRepositoryAdapter(dataSource);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        for (String table : java.util.List.of("scheduler_job_runs", "scheduler_job_runs",
                "hotspot_ingest_event", "hotspot_story_heat_hourly", "hotspot_grouping_decision",
                "memory_embeddings", "runtime_outbox", "runtime_work_items",
                "feed_interactions", "feed_interaction_restrictions", "runtime_work_items",
                "hotspot_media_revocation", "runtime_llm_calls")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    public void dailyCleanupAppliesAllRetentionPolicies() throws Exception {
        Instant now = Instant.parse("2026-12-23T03:15:00Z");
        Path media = Files.createTempDirectory("hotspot-cleanup-media");
        Path feedbackDir = media.resolve("feedback");
        Path ogDir = media.resolve("og");
        Files.createDirectories(feedbackDir);
        Files.createDirectories(ogDir);
        Path oldImage = media.resolve("old.bin");
        Files.writeString(oldImage, "old");
        Files.setLastModifiedTime(oldImage, FileTime.from(now.minus(Duration.ofDays(8))));
        Path newImage = media.resolve("new.bin");
        Files.writeString(newImage, "new");
        Files.setLastModifiedTime(newImage, FileTime.from(now.minus(Duration.ofDays(1))));
        Path oldOg = ogDir.resolve("old.png");
        Files.writeString(oldOg, "old");
        Files.setLastModifiedTime(oldOg, FileTime.from(now.minus(Duration.ofDays(8))));
        Path oldScreenshot = feedbackDir.resolve("shot.png");
        Files.writeString(oldScreenshot, "shot");

        jdbc.update("INSERT INTO scheduler_job_runs (job, started_at, status) VALUES ('ok-old', ?, 'ok')",
                utc(now.minus(Duration.ofDays(31))));
        jdbc.update("INSERT INTO scheduler_job_runs (job, started_at, status) VALUES ('failed-60d', ?, 'failed')",
                utc(now.minus(Duration.ofDays(60))));
        jdbc.update("INSERT INTO scheduler_job_runs (job, started_at, status) VALUES ('failed-91d', ?, 'failed')",
                utc(now.minus(Duration.ofDays(91))));
        jdbc.update("INSERT INTO scheduler_job_runs (job, started_at, status) VALUES ('running-old', ?, 'running')",
                utc(now.minus(Duration.ofDays(120))));

        jdbc.update("INSERT INTO scheduler_job_runs (source_id, started_at, status) VALUES ('s1', ?, 'ok')",
                utc(now.minus(Duration.ofDays(40))));
        jdbc.update("INSERT INTO scheduler_job_runs (source_id, started_at, status) VALUES ('s1', ?, 'ok')",
                utc(now.minus(Duration.ofDays(2))));
        jdbc.update("INSERT INTO scheduler_job_runs (source_id, started_at, status) VALUES ('s2', ?, 'ok')",
                utc(now.minus(Duration.ofDays(40))));

        jdbc.update("INSERT INTO hotspot_ingest_event (client, kind, status, created_at) VALUES ('c','items','ok',?)",
                utc(now.minus(Duration.ofDays(91))));
        jdbc.update("INSERT INTO hotspot_ingest_event (client, kind, status, created_at) VALUES ('c','items','ok',?)",
                utc(now.minus(Duration.ofDays(89))));
        jdbc.update("INSERT INTO hotspot_story_heat_hourly (story_id, `hour`, heat) VALUES (1, ?, 1)",
                utc(now.minus(Duration.ofDays(31))));
        jdbc.update("INSERT INTO hotspot_grouping_decision (article_id, verdict, created_at) VALUES ('a','NEW_FACT',?)",
                utc(now.minus(Duration.ofDays(91))));
        jdbc.update("""
                INSERT INTO memory_embeddings (kind, ref_id, model, text_hash, created_at)
                VALUES ('article', 'a1', 'm', 'h', ?)
                """, utc(now.minus(Duration.ofDays(66))));
        jdbc.update("""
                INSERT INTO memory_embeddings (kind, ref_id, model, text_hash, created_at)
                VALUES ('article', 'a2', 'm', 'h', ?)
                """, utc(now.minus(Duration.ofDays(64))));

        jdbc.update("""
                INSERT INTO runtime_outbox (projection_kind, target_key, subject_kind, subject_id,
                    dedupe_key, status, attempts, payload, sent_at, created_at, updated_at)
                VALUES ('hotspot_delivery','t','selected','s1','d1','sent',1,'{"a":1}',?,?,?)
                """, utc(now.minus(Duration.ofDays(61))), utc(now.minus(Duration.ofDays(61))),
                utc(now.minus(Duration.ofDays(61))));
        jdbc.update("INSERT INTO runtime_work_items (work_class, lease_key, holder, expires_at) VALUES ('delivery_lease','l','h',?)",
                utc(now.minus(Duration.ofMinutes(1))));
        jdbc.update("INSERT INTO feed_interaction_restrictions (source_hash, expires_at) VALUES ('b1', ?)",
                utc(now.minus(Duration.ofDays(1))));
        jdbc.update("INSERT INTO runtime_work_items (work_class, source_hash, expires_at) VALUES ('feedback_submission','b2', ?)",
                utc(now.minus(Duration.ofDays(1))));
        jdbc.update("INSERT INTO hotspot_media_revocation (url_hash, expires_at) VALUES ('m1', ?)",
                utc(now.minus(Duration.ofDays(1))));

        jdbc.update("""
                INSERT INTO feed_interactions (content, kind, source_hash, screenshot_key, created_at)
                VALUES ('反馈', 'bug', 'h1', 'shot.png', ?)
                """, utc(now.minus(Duration.ofDays(9))));
        jdbc.update("""
                INSERT INTO runtime_llm_calls (logical_key, service, purpose, status, response,
                    completed_at, created_at, updated_at)
                VALUES ('col-1','jina','source_detail','completed','{"data":1}',?,?,?)
                """, utc(now.minus(Duration.ofDays(4))), utc(now.minus(Duration.ofDays(4))),
                utc(now.minus(Duration.ofDays(4))));
        jdbc.update("""
                INSERT INTO runtime_llm_calls (logical_key, service, purpose, status, response,
                    completed_at, created_at, updated_at)
                VALUES ('chat-1','llm','analyze','completed','{"content":"answer","usage":{"t":1}}',?,?,?)
                """, utc(now.minus(Duration.ofDays(31))), utc(now.minus(Duration.ofDays(31))),
                utc(now.minus(Duration.ofDays(31))));

        HotspotProperties properties = new HotspotProperties();
        properties.getMedia().setCacheDir(media.toString());
        HotspotCleanupService service = new HotspotCleanupService(repository,
                new InMemoryAdminPort(), properties);
        Map<String, Integer> result = service.cleanup(now);

        Assert.assertEquals(2, count("SELECT COUNT(*) FROM scheduler_job_runs WHERE run_kind = 'job'"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM scheduler_job_runs WHERE run_kind = 'fetch' AND source_id='s1'"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM scheduler_job_runs WHERE run_kind = 'fetch' AND source_id='s2'"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_ingest_event"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM hotspot_story_heat_hourly"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM hotspot_grouping_decision"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM memory_embeddings WHERE kind IS NOT NULL"));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT payload FROM runtime_outbox WHERE dedupe_key='d1'", String.class)
                .contains("_archived"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'delivery_lease'"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM feed_interaction_restrictions WHERE restriction_kind = 'feedback_ban'"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'feedback_submission'"));
        Assert.assertEquals(0, count("SELECT COUNT(*) FROM hotspot_media_revocation"));
        Assert.assertNull(jdbc.queryForObject(
                "SELECT screenshot_key FROM feed_interactions WHERE source_hash='h1'", String.class));
        Assert.assertFalse(Files.exists(oldScreenshot));
        Assert.assertFalse(Files.exists(oldImage));
        Assert.assertTrue(Files.exists(newImage));
        Assert.assertFalse(Files.exists(oldOg));
        Assert.assertTrue(jdbc.queryForObject(
                "SELECT response FROM runtime_llm_calls WHERE logical_key='col-1'", String.class)
                .contains("_archived"));
        String slim = jdbc.queryForObject(
                "SELECT response FROM runtime_llm_calls WHERE logical_key='chat-1'", String.class);
        Assert.assertTrue(slim.contains("answer"));
        Assert.assertFalse(slim.contains("usage"));
        Assert.assertNotNull(result.get("deletedJobRuns"));
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private static final class InMemoryAdminPort implements HotspotAdminPort {
        private final Map<String, Object> values = new HashMap<>();

        @Override
        public void saveAudit(String actor, String action, String subject, String reason,
                              Object before, Object after, String requestId) {
        }

        @Override
        public Optional<Object> findSetting(String key) {
            return Optional.ofNullable(values.get(key));
        }

        @Override
        public void saveSetting(String key, Object value, String updatedBy) {
            values.put(key, value);
        }
    }
}
