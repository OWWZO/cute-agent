package org.wwz.ai.hotspot;

import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.notify.HotspotDeliveryService;
import org.wwz.ai.application.hotspot.operations.HotspotBackupService;
import org.wwz.ai.application.hotspot.operations.HotspotCleanupService;
import org.wwz.ai.application.hotspot.operations.HotspotDiscoveryPushService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService;
import org.wwz.ai.application.hotspot.site.HotspotDiscoveryService.DiscoveryEntry;
import org.wwz.ai.domain.hotspot.notify.HotspotNotifier;
import org.wwz.ai.infrastructure.hotspot.admin.HotspotAdminRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotAuditLogMapper;
import org.wwz.ai.infrastructure.hotspot.dao.admin.HotspotSettingMapper;
import org.wwz.ai.infrastructure.hotspot.notify.HotspotDeliveryRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.operations.HotspotDiscoveryPushStateRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.operations.HotspotRetentionRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.NotifyKind;

import javax.sql.DataSource;
import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * T136：运维恢复全链路——备份可恢复、清理保留期、通知幂等和搜索引擎推送状态持久化。
 */
public class OperationsRecoveryTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotAdminRepositoryAdapter admin;
    private HttpServer server;
    private String baseUrl;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        SqlSessionTemplate session = newSqlSession(dataSource);
        admin = new HotspotAdminRepositoryAdapter(
                session.getMapper(HotspotAuditLogMapper.class),
                session.getMapper(HotspotSettingMapper.class),
                dataSource);
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        for (String table : List.of("user_preferences", "runtime_work_items",
                "runtime_outbox", "scheduler_delivery_targets", "hotspot_ingest_event",
                "user_preferences", "runtime_events")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @After
    public void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void backupIsRestorableAndRecorded() throws Exception {
        Path root = Files.createTempDirectory("hotspot-ops-backup");
        HotspotProperties properties = new HotspotProperties();
        properties.getDatasource().setUrl("jdbc:mysql://127.0.0.1:3306/hotspot_ops");
        properties.getBackup().setDir(root.resolve("backups").toString());
        properties.getMedia().setCacheDir(root.resolve("media").toString());
        properties.getPrerender().setOutputDir(root.resolve("prerender").toString());
        String probeSql = "INSERT INTO user_preferences (`key`, `value`, `updated_by`) "
                + "VALUES ('backup.restore.probe', '{\"ok\":true}', 'test');";
        HotspotBackupService service = new HotspotBackupService(properties, admin,
                (target, url, username, password) -> Files.writeString(target, probeSql));

        Map<String, Object> summary = service.runBackup(Instant.parse("2026-12-23T03:30:00Z"));
        Map<String, Object> dump = (Map<String, Object>) summary.get("dump");
        Path dumpFile = root.resolve("backups").resolve(String.valueOf(dump.get("name")));
        Assert.assertTrue(Files.isRegularFile(dumpFile));
        Assert.assertTrue(admin.findSetting(HotspotBackupService.LAST_KEY).isPresent());

        jdbc.update("DELETE FROM user_preferences WHERE `key` = 'backup.restore.probe'");
        jdbc.execute(Files.readString(dumpFile));
        Assert.assertTrue(admin.findSetting("backup.restore.probe").isPresent());
    }

    @Test
    public void cleanupRemovesRowsPastRetention() {
        Instant now = Instant.parse("2026-12-23T03:15:00Z");
        jdbc.update("INSERT INTO hotspot_ingest_event (client, kind, status, created_at) "
                + "VALUES ('c','items','ok',?)", utc(now.minus(Duration.ofDays(91))));
        jdbc.update("INSERT INTO hotspot_ingest_event (client, kind, status, created_at) "
                + "VALUES ('c','items','ok',?)", utc(now.minus(Duration.ofDays(10))));
        HotspotProperties properties = new HotspotProperties();
        Path media = Path.of(System.getProperty("java.io.tmpdir"), "hotspot-ops-media");
        properties.getMedia().setCacheDir(media.toString());
        HotspotCleanupService service = new HotspotCleanupService(
                new HotspotRetentionRepositoryAdapter(dataSource), admin, properties);

        Map<String, Integer> result = service.cleanup(now);

        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_ingest_event"));
        Assert.assertEquals(1, result.get("deletedIngestEvents").intValue());
        Assert.assertTrue(admin.findSetting(HotspotCleanupService.LAST_KEY).isPresent());
    }

    @Test
    public void notificationIdempotencySurvivesRepeatedDeliveries() {
        jdbc.update("""
                INSERT INTO scheduler_delivery_targets (`key`, purpose, kind, enabled, enabled_at)
                VALUES ('log', 'alert', 'log', 1, ?)
                """, utc(Instant.now()));
        AtomicInteger sends = new AtomicInteger();
        HotspotNotifier notifier = new HotspotNotifier() {
            @Override
            public NotifyKind kind() {
                return NotifyKind.LOG;
            }

            @Override
            public boolean enabled() {
                return true;
            }

            @Override
            public Result send(String configRef, String targetKey, Object payload) {
                sends.incrementAndGet();
                return new Result(Status.SENT, "ok");
            }
        };
        HotspotDeliveryService service = new HotspotDeliveryService(
                new HotspotDeliveryRepositoryAdapter(dataSource), List.of(notifier));

        service.deliver("alert", "alert", "a1", "ops-dedupe", Map.of("title", "告警"));
        service.deliver("alert", "alert", "a1", "ops-dedupe", Map.of("title", "告警"));

        Assert.assertEquals(1, sends.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_outbox WHERE projection_kind = 'runtime_outbox'"));
    }

    @Test
    public void discoveryPushStateIsPersistedAndSecondIndexNowRunIsEmpty() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/indexnow", exchange -> {
            exchange.getRequestBody().readAllBytes();
            byte[] body = "{}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, body.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(body);
            }
        });
        server.start();

        HotspotProperties properties = new HotspotProperties();
        properties.setSiteUrl("https://hotspot.test");
        properties.getDiscoveryPush().setIndexNowEnabled(true);
        properties.getDiscoveryPush().setIndexNowKey("abcdef0123456789abcdef0123456789");
        properties.getDiscoveryPush().setIndexNowEndpoint(baseUrl + "/indexnow");
        HotspotDiscoveryService discovery = Mockito.mock(HotspotDiscoveryService.class);
        Mockito.when(discovery.discoveryEntries(Mockito.any())).thenReturn(List.of(
                new DiscoveryEntry("/hotspot", null, null),
                new DiscoveryEntry("/hotspot/items/a1", "1", Instant.parse("2026-12-23T00:00:00Z"))));
        HotspotDiscoveryPushService service = new HotspotDiscoveryPushService(
                discovery, properties,
                new HotspotDiscoveryPushStateRepositoryAdapter(dataSource), admin);

        HotspotDiscoveryPushService.PushResult first = service.submitIndexNow(Instant.now());
        Assert.assertEquals("sent", first.status());
        Assert.assertEquals(2, first.urls());
        Assert.assertEquals(1, count(
                "SELECT COUNT(*) FROM user_preferences WHERE preference_scope = 'discovery_push' AND `key`='indexnow.watermark'"));

        HotspotDiscoveryPushService.PushResult second = service.submitIndexNow(Instant.now());
        Assert.assertEquals("empty", second.status());
        Assert.assertEquals(0, second.urls());

        HotspotDiscoveryPushService.PushResult baseline = service.submitBaiduPush(Instant.now());
        Assert.assertEquals("baseline", baseline.status());
        Assert.assertEquals(1, count(
                "SELECT COUNT(*) FROM user_preferences WHERE preference_scope = 'discovery_push' AND `key`='baidu-push.state'"));
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
