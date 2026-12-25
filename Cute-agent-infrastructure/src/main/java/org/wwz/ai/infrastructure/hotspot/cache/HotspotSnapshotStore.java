package org.wwz.ai.infrastructure.hotspot.cache;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * L0 磁盘快照：数据库或进程缓存不可用时，公开响应仍可从上次成功结果恢复。
 */
@Slf4j
@Component
public class HotspotSnapshotStore {

    private final Path directory;
    private final boolean enabled;

    public HotspotSnapshotStore(HotspotProperties properties) {
        this.directory = Path.of(properties.getCache().getL0Dir() == null
                ? "./runtime/hotspot/l0" : properties.getCache().getL0Dir());
        this.enabled = properties.getCache().isL0Enabled();
    }

    public Optional<Snapshot> read(String key, Instant now) {
        return read(key, now, 0L);
    }

    /**
     * 降级读取：允许 expiresAt 之后 graceSeconds 内继续使用。读取本身不删除文件，
     * 否则一次过期读就会把降级兜底清掉。
     */
    public Optional<Snapshot> readStale(String key, Instant now, long graceSeconds) {
        return read(key, now, graceSeconds);
    }

    private Optional<Snapshot> read(String key, Instant now, long graceSeconds) {
        if (!enabled) {
            return Optional.empty();
        }
        Path file = file(key);
        if (!Files.isRegularFile(file)) {
            return Optional.empty();
        }
        try {
            JSONObject root = JSON.parseObject(Files.readString(file, StandardCharsets.UTF_8));
            if (root == null) {
                return Optional.empty();
            }
            Instant expiresAt = Instant.parse(root.getString("expiresAt"));
            if (expiresAt.plusSeconds(Math.max(0L, graceSeconds)).isBefore(now)) {
                return Optional.empty();
            }
            String bodyBase64 = root.getString("body");
            byte[] body = bodyBase64 == null
                    ? new byte[0] : Base64.getDecoder().decode(bodyBase64);
            return Optional.of(new Snapshot(key, root.getString("scope"),
                    root.getString("contentType"), root.getString("etag"), expiresAt, body,
                    readVersions(root)));
        } catch (Exception e) {
            log.warn("Hotspot L0 snapshot read failed for {}: {}", key, e.getMessage());
            return Optional.empty();
        }
    }

    public void write(String key, String scope, String contentType, String etag,
                      Instant expiresAt, byte[] body, Map<String, Long> versions) {
        if (!enabled || expiresAt == null || !expiresAt.isAfter(Instant.now())) {
            return;
        }
        try {
            Files.createDirectories(directory);
            JSONObject root = new JSONObject();
            root.put("scope", scope);
            root.put("contentType", contentType);
            root.put("etag", etag);
            root.put("expiresAt", expiresAt.toString());
            root.put("body", Base64.getEncoder().encodeToString(body == null ? new byte[0] : body));
            root.put("versions", versions);
            Path target = file(key);
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.writeString(temp, root.toJSONString(), StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException e) {
            log.warn("Hotspot L0 snapshot write failed for {}: {}", key, e.getMessage());
        }
    }

    public void delete(String key) {
        if (!enabled) {
            return;
        }
        try {
            Files.deleteIfExists(file(key));
        } catch (IOException e) {
            log.warn("Hotspot L0 snapshot delete failed for {}: {}", key, e.getMessage());
        }
    }

    private static Map<String, Long> readVersions(JSONObject root) {
        JSONObject versionObject = root.getJSONObject("versions");
        if (versionObject == null) {
            return null;
        }
        Map<String, Long> versions = new HashMap<>();
        for (String scope : versionObject.keySet()) {
            Object version = versionObject.get(scope);
            if (!(version instanceof Number number)) {
                throw new IllegalArgumentException("Invalid hotspot cache version for " + scope);
            }
            versions.put(scope, number.longValue());
        }
        return Map.copyOf(versions);
    }

    private Path file(String key) {
        return directory.resolve(sha256(key) + ".json");
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return java.util.HexFormat.of().formatHex(
                    digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public record Snapshot(String key, String scope, String contentType, String etag,
                           Instant expiresAt, byte[] body, Map<String, Long> versions) {
    }
}
