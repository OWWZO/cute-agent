package org.wwz.ai.application.hotspot.operations;

import com.alibaba.fastjson.JSON;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.hotspot.admin.port.HotspotAdminPort;
import org.wwz.ai.domain.hotspot.operations.port.HotspotBackupDumper;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/**
 * 每日备份：数据库逻辑备份 + 上传文件/预渲染清单，本地保留 14 天。
 */
@Service
public class HotspotBackupService {

    public static final String LAST_KEY = "backup.last";
    private static final Logger log = LoggerFactory.getLogger(HotspotBackupService.class);
    private static final DateTimeFormatter STAMP = DateTimeFormatter
            .ofPattern("yyyyMMddHHmm").withZone(ZoneOffset.UTC);

    private final HotspotProperties properties;
    private final HotspotAdminPort adminPort;
    private final HotspotBackupDumper dumper;

    public HotspotBackupService(HotspotProperties properties, HotspotAdminPort adminPort,
                                HotspotBackupDumper dumper) {
        this.properties = properties;
        this.adminPort = adminPort;
        this.dumper = dumper;
    }

    public Map<String, Object> runBackup(Instant now) throws IOException {
        Path dir = Path.of(properties.getBackup().getDir());
        Files.createDirectories(dir);
        String stamp = STAMP.format(now);
        String dbName = databaseName();
        Path dump = dir.resolve(dbName + "-" + stamp + ".sql");
        try {
            dumper.dump(dump, properties.getDatasource().getUrl(),
                    properties.getDatasource().getUsername(),
                    properties.getDatasource().getPassword());
        } catch (IOException | RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("database backup failed: " + e.getMessage(), e);
        }

        List<Map<String, Object>> entries = new ArrayList<>();
        collectFiles(Path.of(properties.getMedia().getCacheDir()), "media", entries);
        collectFiles(Path.of(properties.getPrerender().getOutputDir()), "prerender", entries);
        Path manifest = dir.resolve(dbName + "-manifest-" + stamp + ".json");
        Map<String, Object> manifestBody = new LinkedHashMap<>();
        manifestBody.put("at", now.toString());
        manifestBody.put("database", dbName);
        manifestBody.put("files", entries);
        Files.writeString(manifest, JSON.toJSONString(manifestBody, true));

        Path files = dir.resolve(dbName + "-files-" + stamp + ".zip");
        boolean hasFiles = !entries.isEmpty();
        if (hasFiles) {
            writeArchive(files, entries);
        } else {
            Files.deleteIfExists(files);
        }

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("at", now.toString());
        summary.put("database", dbName);
        summary.put("directory", dir.toAbsolutePath().toString());
        summary.put("dump", describe(dump));
        summary.put("files", hasFiles ? describe(files) : null);
        summary.put("manifest", describe(manifest));
        summary.put("fileCount", entries.size());
        summary.put("retentionDays", properties.getBackup().getRetentionDays());
        adminPort.saveSetting(LAST_KEY, summary, "backup");
        int pruned = pruneOld(dir, now);
        summary.put("pruned", pruned);
        return summary;
    }

    public Optional<Object> lastBackup() {
        return adminPort.findSetting(LAST_KEY);
    }

    private void collectFiles(Path root, String prefix, List<Map<String, Object>> entries)
            throws IOException {
        if (root == null || !Files.isDirectory(root)) {
            return;
        }
        try (Stream<Path> stream = Files.walk(root)) {
            for (Path file : stream.filter(Files::isRegularFile).sorted().toList()) {
                Map<String, Object> entry = new LinkedHashMap<>();
                entry.put("path", prefix + "/" + root.relativize(file).toString().replace('\\', '/'));
                entry.put("bytes", Files.size(file));
                entry.put("sha256", sha256(file));
                entries.add(entry);
            }
        }
    }

    private void writeArchive(Path archive, List<Map<String, Object>> entries) throws IOException {
        try (OutputStream out = Files.newOutputStream(archive);
             ZipOutputStream zip = new ZipOutputStream(out)) {
            for (Map<String, Object> entry : entries) {
                String relative = String.valueOf(entry.get("path"));
                Path source = sourceOf(relative);
                zip.putNextEntry(new ZipEntry(relative));
                Files.copy(source, zip);
                zip.closeEntry();
            }
        }
    }

    private Path sourceOf(String relative) {
        if (relative.startsWith("media/")) {
            return Path.of(properties.getMedia().getCacheDir())
                    .resolve(relative.substring("media/".length()));
        }
        if (relative.startsWith("prerender/")) {
            return Path.of(properties.getPrerender().getOutputDir())
                    .resolve(relative.substring("prerender/".length()));
        }
        throw new IllegalArgumentException("unknown backup prefix: " + relative);
    }

    private int pruneOld(Path dir, Instant now) throws IOException {
        int days = Math.max(1, properties.getBackup().getRetentionDays());
        Instant cutoff = now.minus(Duration.ofDays(days));
        List<Path> candidates;
        try (Stream<Path> stream = Files.list(dir)) {
            candidates = stream.filter(Files::isRegularFile)
                    .filter(path -> {
                        String name = path.getFileName().toString();
                        return name.endsWith(".sql") || name.endsWith(".zip")
                                || name.endsWith(".json");
                    })
                    .sorted(Comparator.comparing(path -> path.getFileName().toString()))
                    .toList();
        }
        int removed = 0;
        for (Path path : candidates) {
            if (Files.getLastModifiedTime(path).toInstant().isBefore(cutoff)) {
                Files.deleteIfExists(path);
                removed++;
            }
        }
        return removed;
    }

    private String databaseName() {
        String url = properties.getDatasource().getUrl();
        if (url == null || url.isBlank()) {
            return "hotspot";
        }
        String clean = url;
        int query = clean.indexOf('?');
        if (query >= 0) {
            clean = clean.substring(0, query);
        }
        int slash = clean.lastIndexOf('/');
        String name = slash >= 0 ? clean.substring(slash + 1) : clean;
        name = name.replaceAll("[^A-Za-z0-9]+", "-").toLowerCase();
        return name.isBlank() ? "hotspot" : name;
    }

    private static Map<String, Object> describe(Path path) throws IOException {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("name", path.getFileName().toString());
        row.put("bytes", Files.size(path));
        row.put("sha256", sha256(path));
        return row;
    }

    private static String sha256(Path path) throws IOException {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream in = Files.newInputStream(path)) {
                byte[] buffer = new byte[8192];
                int read;
                while ((read = in.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
