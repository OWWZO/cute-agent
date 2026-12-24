package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.operations.port.HotspotBackupDumper;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

public class HotspotBackupServiceTest {

    @Test
    public void backupWritesDumpArchiveManifestAndPrunesOldFiles() throws Exception {
        Path root = Files.createTempDirectory("hotspot-backup-test");
        Path backups = root.resolve("backups");
        Path media = root.resolve("media");
        Path prerender = root.resolve("prerender");
        Files.createDirectories(media);
        Files.createDirectories(prerender);
        Files.writeString(media.resolve("a.bin"), "image");
        Files.writeString(prerender.resolve("index.html"), "<html>");

        HotspotProperties properties = new HotspotProperties();
        properties.getDatasource().setUrl("jdbc:mysql://127.0.0.1:3306/hotspot_db");
        properties.getBackup().setDir(backups.toString());
        properties.getBackup().setRetentionDays(14);
        properties.getMedia().setCacheDir(media.toString());
        properties.getPrerender().setOutputDir(prerender.toString());
        InMemoryAdminPort adminPort = new InMemoryAdminPort();
        HotspotBackupDumper dumper = (target, url, username, password) ->
                Files.writeString(target, "-- dump\n", StandardCharsets.UTF_8);
        HotspotBackupService service = new HotspotBackupService(properties, adminPort, dumper);

        Instant now = Instant.parse("2026-12-23T03:30:00Z");
        Files.createDirectories(backups);
        Path old = backups.resolve("hotspot-db-20261201-0330.sql");
        Files.writeString(old, "old");
        Files.setLastModifiedTime(old, FileTime.from(now.minus(Duration.ofDays(15))));
        Path recent = backups.resolve("hotspot-db-20261220-0330.sql");
        Files.writeString(recent, "recent");
        Files.setLastModifiedTime(recent, FileTime.from(now.minus(Duration.ofDays(2))));

        Map<String, Object> summary = service.runBackup(now);

        Assert.assertEquals("hotspot-db", summary.get("database"));
        Map<String, Object> dump = (Map<String, Object>) summary.get("dump");
        Assert.assertTrue(Files.isRegularFile(backups.resolve(String.valueOf(dump.get("name")))));
        Map<String, Object> files = (Map<String, Object>) summary.get("files");
        Assert.assertNotNull(files);
        Assert.assertTrue(Files.size(backups.resolve(String.valueOf(files.get("name")))) > 0);
        Map<String, Object> manifest = (Map<String, Object>) summary.get("manifest");
        JSONObject manifestJson = JSON.parseObject(Files.readString(
                backups.resolve(String.valueOf(manifest.get("name")))));
        Assert.assertEquals(2, manifestJson.getJSONArray("files").size());
        Assert.assertFalse(Files.exists(old));
        Assert.assertTrue(Files.exists(recent));
        Assert.assertNotNull(adminPort.values.get(HotspotBackupService.LAST_KEY));
        Assert.assertEquals(1, summary.get("pruned"));
    }

    @Test
    public void backupWithoutAttachmentsSkipsFileArchive() throws Exception {
        Path root = Files.createTempDirectory("hotspot-backup-empty");
        HotspotProperties properties = new HotspotProperties();
        properties.getDatasource().setUrl("jdbc:mysql://127.0.0.1:3306/hotspot_db");
        properties.getBackup().setDir(root.resolve("backups").toString());
        properties.getMedia().setCacheDir(root.resolve("no-media").toString());
        properties.getPrerender().setOutputDir(root.resolve("no-prerender").toString());
        InMemoryAdminPort adminPort = new InMemoryAdminPort();
        HotspotBackupDumper dumper = (target, url, username, password) ->
                Files.writeString(target, "-- dump\n");
        HotspotBackupService service = new HotspotBackupService(properties, adminPort, dumper);

        Map<String, Object> summary = service.runBackup(Instant.parse("2026-12-23T03:30:00Z"));

        Assert.assertNull(summary.get("files"));
        Assert.assertEquals(0, summary.get("fileCount"));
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
