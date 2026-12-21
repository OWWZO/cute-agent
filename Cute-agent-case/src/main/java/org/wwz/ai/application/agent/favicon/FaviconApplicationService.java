package org.wwz.ai.application.agent.favicon;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconResolver;
import org.wwz.ai.domain.agent.conversation.favicon.FaviconResource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.stream.Stream;

/**
 * 站点图标应用服务：内存缓存 + 本地磁盘持久化 + 同域名并发合并。
 *
 * <p>成功结果缓存 24 小时并落盘（Java 重启后仍可命中），失败结果只在内存缓存 10 分钟，
 * 内存最多保留 512 个域名。同一域名的并发请求共享一次真实解析。</p>
 */
@Service
public class FaviconApplicationService {

    private static final long POSITIVE_TTL_MS = Duration.ofHours(24).toMillis();
    private static final long NEGATIVE_TTL_MS = Duration.ofMinutes(10).toMillis();
    private static final int MAX_ENTRIES = 512;
    private static final int MAX_DISK_ICON_BYTES = 512 * 1024;

    private final FaviconResolver faviconResolver;
    private final Path cacheDir;
    private final Map<String, CacheEntry> cache = Collections.synchronizedMap(
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CacheEntry> eldest) {
                    return size() > MAX_ENTRIES;
                }
            });
    private final ConcurrentHashMap<String, CompletableFuture<Optional<FaviconResource>>> inFlight =
            new ConcurrentHashMap<>();

    public FaviconApplicationService(FaviconResolver faviconResolver,
                                     @Value("${cute.favicon-cache-dir:data/favicon-cache}") String cacheDir) {
        this.faviconResolver = faviconResolver;
        this.cacheDir = Path.of(cacheDir).toAbsolutePath().normalize();
        pruneExpiredDiskEntries();
    }

    public Optional<FaviconResource> resolve(String domain) {
        String key = normalizeKey(domain);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        CacheEntry cached = cache.get(key);
        if (cached != null && cached.expiresAt() > now) {
            return cached.resource();
        }

        CompletableFuture<Optional<FaviconResource>> mine = new CompletableFuture<>();
        CompletableFuture<Optional<FaviconResource>> running = inFlight.putIfAbsent(key, mine);
        if (running != null) {
            return await(running);
        }
        try {
            Optional<FaviconResource> resolved = load(key);
            long ttl = resolved.isPresent() ? POSITIVE_TTL_MS : NEGATIVE_TTL_MS;
            cache.put(key, new CacheEntry(resolved, System.currentTimeMillis() + ttl));
            mine.complete(resolved);
            return resolved;
        } catch (RuntimeException e) {
            Optional<FaviconResource> empty = Optional.empty();
            cache.put(key, new CacheEntry(empty, System.currentTimeMillis() + NEGATIVE_TTL_MS));
            mine.complete(empty);
            return empty;
        } finally {
            inFlight.remove(key, mine);
        }
    }

    private static String normalizeKey(String domain) {
        String key = domain == null ? "" : domain.trim().toLowerCase(Locale.ROOT);
        while (key.endsWith(".")) {
            key = key.substring(0, key.length() - 1);
        }
        return key;
    }

    private static Optional<FaviconResource> await(
            CompletableFuture<Optional<FaviconResource>> running) {
        try {
            return running.get();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (ExecutionException e) {
            return Optional.empty();
        }
    }

    private Optional<FaviconResource> load(String key) {
        Optional<FaviconResource> disk = readDisk(key);
        if (disk != null) {
            return disk;
        }
        Optional<FaviconResource> resolved;
        try {
            resolved = faviconResolver.resolve(key);
        } catch (RuntimeException e) {
            resolved = Optional.empty();
        }
        if (resolved.isPresent()) {
            writeDisk(key, resolved.get());
        }
        return resolved;
    }

    private Optional<FaviconResource> readDisk(String key) {
        Path meta = metaPath(key);
        Path data = dataPath(key);
        if (!Files.isRegularFile(meta) || !Files.isRegularFile(data)) {
            return null;
        }
        try {
            List<String> lines = Files.readAllLines(meta, StandardCharsets.UTF_8);
            if (lines.size() < 2) {
                deleteQuietly(meta, data);
                return null;
            }
            long expiresAt = Long.parseLong(lines.get(1).trim());
            if (expiresAt <= System.currentTimeMillis()) {
                deleteQuietly(meta, data);
                return null;
            }
            String contentType = lines.get(0).trim();
            byte[] bytes = Files.readAllBytes(data);
            if (contentType.isEmpty() || bytes.length == 0 || bytes.length > MAX_DISK_ICON_BYTES) {
                deleteQuietly(meta, data);
                return null;
            }
            return Optional.of(new FaviconResource(bytes, contentType));
        } catch (IOException | NumberFormatException e) {
            deleteQuietly(meta, data);
            return null;
        }
    }

    private void writeDisk(String key, FaviconResource resource) {
        try {
            Files.createDirectories(cacheDir);
            Path meta = metaPath(key);
            Path data = dataPath(key);
            Path dataTmp = cacheDir.resolve(data.getFileName() + ".tmp");
            Path metaTmp = cacheDir.resolve(meta.getFileName() + ".tmp");
            Files.write(dataTmp, resource.bytes());
            Files.writeString(
                    metaTmp,
                    resource.contentType() + "\n"
                            + (System.currentTimeMillis() + POSITIVE_TTL_MS) + "\n",
                    StandardCharsets.UTF_8);
            moveReplacing(dataTmp, data);
            moveReplacing(metaTmp, meta);
        } catch (IOException | RuntimeException ignore) {
            // 磁盘缓存是加速层，写失败不影响本次图标返回。
        }
    }

    private static void moveReplacing(Path source, Path target) throws IOException {
        try {
            Files.move(source, target,
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(source, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private void pruneExpiredDiskEntries() {
        if (!Files.isDirectory(cacheDir)) {
            return;
        }
        List<Path> metas;
        try (Stream<Path> files = Files.list(cacheDir)) {
            metas = files
                    .filter(path -> path.getFileName().toString().endsWith(".meta"))
                    .toList();
        } catch (IOException e) {
            return;
        }
        long now = System.currentTimeMillis();
        for (Path meta : metas) {
            String name = meta.getFileName().toString();
            Path data = cacheDir.resolve(name.substring(0, name.length() - ".meta".length()) + ".bin");
            try {
                List<String> lines = Files.readAllLines(meta, StandardCharsets.UTF_8);
                long expiresAt = lines.size() >= 2 ? Long.parseLong(lines.get(1).trim()) : 0L;
                if (expiresAt <= now) {
                    deleteQuietly(meta, data);
                }
            } catch (IOException | NumberFormatException e) {
                deleteQuietly(meta, data);
            }
        }
    }

    private static void deleteQuietly(Path... paths) {
        for (Path path : paths) {
            if (path == null) {
                continue;
            }
            try {
                Files.deleteIfExists(path);
            } catch (IOException ignore) {
                // 清理失败不影响缓存读取。
            }
        }
    }

    private Path metaPath(String key) {
        return cacheDir.resolve(hash(key) + ".meta");
    }

    private Path dataPath(String key) {
        return cacheDir.resolve(hash(key) + ".bin");
    }

    private static String hash(String key) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(key.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private record CacheEntry(Optional<FaviconResource> resource, long expiresAt) {
    }
}
