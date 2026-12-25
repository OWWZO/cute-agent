package org.wwz.ai.infrastructure.hotspot.media;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.publication.HotspotImageProxyPort;
import org.wwz.ai.domain.hotspot.publication.HotspotMediaRepository;
import org.wwz.ai.infrastructure.hotspot.source.OutboundUrlGuard;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

@Slf4j
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class ImageProxyService implements HotspotImageProxyPort {

    static final long MAX_CACHE_SECONDS = 30L * 24 * 3600;
    private static final int MAX_UPSTREAM_BYTES = 16 * 1024 * 1024;
    private static final Map<String, Integer> WIDTHS = Map.of(
            "avatar-48", 48,
            "avatar", 96,
            "card", 640,
            "thumb", 320,
            "reading", 960,
            "image-1200", 1200);
    private static final List<String> MODES = List.of(
            "avatar-48", "avatar", "card", "thumb", "reading", "full",
            "image-1200", "gif-video", "x-video");

    private final HotspotProperties properties;
    private final HotspotMediaRepository mediaRepository;
    private final UpstreamFetcher fetcher;
    private final Path cacheDir;
    private final OutboundUrlGuard outboundGuard;
    private final AtomicLong budgetDay = new AtomicLong();
    private final AtomicLong budgetCount = new AtomicLong();

    @Autowired
    public ImageProxyService(HotspotProperties properties, HotspotMediaRepository mediaRepository) {
        this(properties, mediaRepository, new DefaultUpstreamFetcher(properties));
    }

    public ImageProxyService(HotspotProperties properties, HotspotMediaRepository mediaRepository,
                             UpstreamFetcher fetcher) {
        this.properties = properties;
        this.mediaRepository = mediaRepository;
        this.fetcher = fetcher;
        this.cacheDir = Path.of(properties.getMedia().getCacheDir() == null
                ? "./runtime/hotspot/media" : properties.getMedia().getCacheDir());
        this.outboundGuard = new OutboundUrlGuard();
    }

    @Override
    public ProxyResponse proxy(ProxyRequest request) {
        Verification verification = verify(request.url(), request.mode(), request.exp(),
                request.sig(), request.now().getEpochSecond());
        if (!verification.ok()) {
            String body = verification.status() == 400 ? "invalid query\n" : "forbidden\n";
            String cacheControl = verification.status() == 403
                    ? "public, max-age=300, s-maxage=300" : "no-store";
            ProxyResponse error = ProxyResponse.error(verification.status(),
                    verification.sigHeader(), cacheControl, body);
            return error;
        }
        String urlHash = sha256Hex(verification.url());
        if (mediaRepository != null && mediaRepository.isRevoked(urlHash, request.now())) {
            deleteCached(verification.url(), verification.mode());
            return ProxyResponse.error(410, "revoked", "no-store", "gone\n");
        }

        String mode = verification.mode();
        String cacheKey = cacheKey(verification.url(), mode);
        byte[] prepared;
        String contentType;
        boolean fromCache = false;
        CachedFile cached = readCache(cacheKey, request.now());
        if (cached != null) {
            prepared = cached.bytes();
            contentType = cached.contentType();
            fromCache = true;
        } else {
            if (!allowUpstreamBudget(request.now())) {
                return ProxyResponse.error(503, "valid", "no-store; Retry-After: 60",
                        "Image proxy is busy; try again later");
            }
            try {
                FetchedMedia upstream = fetcher.fetch(verification.url());
                if (upstream == null || upstream.body() == null
                        || upstream.body().length > MAX_UPSTREAM_BYTES) {
                    throw new IOException("upstream image is empty or too large");
                }
                String sourceType = detectContentType(upstream.contentType(), upstream.body());
                if (!"gif-video".equals(mode) && !"x-video".equals(mode)
                        && !isSupportedImage(sourceType, upstream.body())) {
                    return ProxyResponse.error(415, "valid",
                            imageCacheControl(request.exp(), request.now()), "Unsupported image format");
                }
                PreparedBytes rendered = render(upstream.body(), sourceType, mode);
                prepared = rendered.bytes();
                contentType = rendered.contentType();
                writeCache(cacheKey, prepared, contentType);
            } catch (RuntimeException | IOException e) {
                log.warn("Hotspot image proxy upstream failed for {}: {}", urlHash, e.getMessage());
                return ProxyResponse.error(502, "valid",
                        imageCacheControl(request.exp(), request.now()),
                        "Upstream image unavailable");
            }
        }

        if (mediaRepository != null && mediaRepository.isRevoked(urlHash, request.now())) {
            deleteCached(verification.url(), mode);
            return ProxyResponse.error(410, "revoked", "no-store", "gone\n");
        }

        String etag = "\"" + sha256Hex(prepared) + "\"";
        long remaining = remainingSeconds(request.exp(), request.now());
        String cacheControl = remaining > 0
                ? "public, max-age=" + remaining + ", s-maxage=" + remaining
                : "no-store";
        byte[] body = request.head() ? null : prepared;
        long contentLength = prepared.length;
        String contentRange = null;
        int status = 200;
        String range = request.range();
        if (range != null && !range.isBlank()) {
            Range parsed = parseRange(range, prepared.length);
            if (parsed == null) {
                return new ProxyResponse(416, "text/plain; charset=utf-8", null, 0,
                        etag, "no-store", "bytes */" + prepared.length, "bytes",
                        "valid", "Range Not Satisfiable");
            }
            byte[] slice = java.util.Arrays.copyOfRange(prepared, parsed.start(), parsed.end() + 1);
            contentRange = "bytes " + parsed.start() + "-" + parsed.end() + "/" + prepared.length;
            contentLength = slice.length;
            body = request.head() ? null : slice;
            status = 206;
        }
        return new ProxyResponse(status, contentType, body, contentLength, etag, cacheControl,
                contentRange, "bytes", "valid", null);
    }

    @Override
    public void prepare(String url, String mode, Instant now) {
        if (isBlank(url) || !url.matches("(?i)^https?://.+")) {
            return;
        }
        String rendition = isBlank(mode) ? "card" : mode.trim();
        if (rendition.endsWith("-avif")) {
            rendition = rendition.substring(0, rendition.length() - 5);
        }
        if (!MODES.contains(rendition)) {
            return;
        }
        String urlHash = sha256Hex(url);
        Instant at = now == null ? Instant.now() : now;
        if (mediaRepository != null && mediaRepository.isRevoked(urlHash, at)) {
            return;
        }
        String cacheKey = cacheKey(url, rendition);
        if (readCache(cacheKey, at) != null) {
            return;
        }
        if (!allowUpstreamBudget(at)) {
            return;
        }
        try {
            FetchedMedia upstream = fetcher.fetch(url);
            if (upstream == null || upstream.body() == null
                    || upstream.body().length > MAX_UPSTREAM_BYTES) {
                return;
            }
            String sourceType = detectContentType(upstream.contentType(), upstream.body());
            if (!"gif-video".equals(rendition) && !"x-video".equals(rendition)
                    && !isSupportedImage(sourceType, upstream.body())) {
                return;
            }
            PreparedBytes rendered = render(upstream.body(), sourceType, rendition);
            writeCache(cacheKey, rendered.bytes(), rendered.contentType());
        } catch (RuntimeException | IOException e) {
            log.warn("Hotspot media prepare failed for {}: {}", urlHash, e.getMessage());
        }
    }

    public Verification verify(String url, String mode, String exp, String sig, long nowEpoch) {
        if (isBlank(url) || isBlank(mode) || isBlank(exp) || isBlank(sig)) {
            return new Verification(false, 400, "missing", "invalid", null, null);
        }
        if (!exp.matches("\\d{9,11}")) {
            return new Verification(false, 400, "bad-exp", "invalid", null, null);
        }
        long expiry = Long.parseLong(exp);
        if (expiry <= nowEpoch) {
            return new Verification(false, 403, "expired", "expired", null, null);
        }
        if (!url.matches("(?i)^https?://.+")) {
            return new Verification(false, 400, "bad-url", "invalid", null, null);
        }
        boolean avif = mode.endsWith("-avif");
        String rendition = avif ? mode.substring(0, mode.length() - 5) : mode;
        if (!MODES.contains(rendition)) {
            return new Verification(false, 403, "bad-mode", "invalid", null, null);
        }
        String secret = properties.getMedia().getSignSecret();
        if (secret == null || secret.isBlank()) {
            return new Verification(false, 403, "no-secret", "invalid", null, null);
        }
        String expected = sign(secret, url, rendition, exp);
        String given = sig.toLowerCase();
        boolean matches = (given.length() == 16 && given.equals(expected.substring(0, 16)))
                || (given.length() == 64 && given.equals(expected));
        if (!matches) {
            return new Verification(false, 403, "bad-signature", "invalid", null, null);
        }
        return new Verification(true, 200, null, "valid", url, rendition);
    }

    public static String sign(String secret, String url, String mode, String exp) {
        try {
            javax.crypto.Mac mac = javax.crypto.Mac.getInstance("HmacSHA256");
            mac.init(new javax.crypto.spec.SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(
                    (url + "|" + mode + "|" + exp).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String mediaHash(String url) {
        return sha256Hex(url);
    }

    public void clearUpstreamBudget() {
        budgetDay.set(0);
        budgetCount.set(0);
    }

    private boolean allowUpstreamBudget(Instant now) {
        int limit = properties.getMedia().getUpstreamBudgetPerDay();
        if (limit <= 0) {
            return true;
        }
        long today = LocalDate.ofInstant(now, ZoneOffset.UTC).toEpochDay();
        long previous = budgetDay.get();
        if (previous != today && budgetDay.compareAndSet(previous, today)) {
            budgetCount.set(0);
        }
        return budgetCount.incrementAndGet() <= limit;
    }

    private PreparedBytes render(byte[] original, String contentType, String mode) throws IOException {
        boolean videoMode = "gif-video".equals(mode) || "x-video".equals(mode);
        if (videoMode) {
            if (contentType.startsWith("video/")) {
                return new PreparedBytes(original, contentType);
            }
            throw new IOException("not a video");
        }
        Integer width = WIDTHS.get(mode);
        if ("full".equals(mode) || width == null) {
            return new PreparedBytes(original, contentType);
        }
        BufferedImage image = ImageIO.read(new ByteArrayInputStream(original));
        if (image == null) {
            throw new IOException("unsupported image bytes");
        }
        if (image.getWidth() <= width) {
            return new PreparedBytes(original, contentType);
        }
        int height = Math.max(1, (int) Math.round(image.getHeight() * (width / (double) image.getWidth())));
        boolean jpeg = "image/jpeg".equals(contentType) || "image/jpg".equals(contentType);
        BufferedImage scaled = new BufferedImage(width, height,
                jpeg ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
        Graphics2D graphics = scaled.createGraphics();
        try {
            if (jpeg) {
                graphics.setColor(Color.WHITE);
                graphics.fillRect(0, 0, width, height);
            }
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                    RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING,
                    RenderingHints.VALUE_RENDER_QUALITY);
            graphics.drawImage(image, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String format = jpeg ? "jpg" : "png";
        if (!ImageIO.write(scaled, format, out)) {
            out.reset();
            format = "png";
            if (!ImageIO.write(scaled, format, out)) {
                throw new IOException("no image writer available");
            }
        }
        return new PreparedBytes(out.toByteArray(),
                "jpg".equals(format) ? "image/jpeg" : "image/png");
    }

    private static boolean isSupportedImage(String contentType, byte[] body) {
        if (contentType.startsWith("image/")) {
            return true;
        }
        return body.length >= 12 && ((body[0] & 0xff) == 0x89 && body[1] == 0x50)
                || (body.length >= 3 && (body[0] & 0xff) == 0xff && (body[1] & 0xff) == 0xd8)
                || (body.length >= 12 && body[0] == 'R' && body[1] == 'I'
                && body[2] == 'F' && body[3] == 'F' && body[8] == 'W' && body[9] == 'E'
                && body[10] == 'B' && body[11] == 'P');
    }

    private static String detectContentType(String contentType, byte[] body) {
        if (contentType != null && contentType.contains("/")) {
            return contentType.split(";")[0].trim().toLowerCase();
        }
        if (body.length >= 3 && (body[0] & 0xff) == 0xff && (body[1] & 0xff) == 0xd8) {
            return "image/jpeg";
        }
        if (body.length >= 12 && body[0] == 'R' && body[1] == 'I' && body[8] == 'W') {
            return "image/webp";
        }
        if (body.length >= 6 && body[0] == 'G' && body[1] == 'I' && body[2] == 'F') {
            return "image/gif";
        }
        return "image/png";
    }

    private String imageCacheControl(String exp, Instant now) {
        long remaining = remainingSeconds(exp, now);
        return remaining > 0 ? "public, max-age=" + remaining + ", s-maxage=" + remaining : "no-store";
    }

    private static long remainingSeconds(String exp, Instant now) {
        long expiry = Long.parseLong(exp);
        return Math.max(0L, Math.min(MAX_CACHE_SECONDS, expiry - now.getEpochSecond()));
    }

    private String cacheKey(String url, String mode) {
        return sha256Hex(mode + "|" + url);
    }

    private CachedFile readCache(String key, Instant now) {
        try {
            Path body = cacheDir.resolve(key + ".bin");
            Path meta = cacheDir.resolve(key + ".type");
            if (!Files.isRegularFile(body) || !Files.isRegularFile(meta)) {
                return null;
            }
            Instant expires = Files.getLastModifiedTime(body).toInstant()
                    .plus(Duration.ofDays(Math.max(1, properties.getMedia().getTtlDays())));
            if (!expires.isAfter(now)) {
                Files.deleteIfExists(body);
                Files.deleteIfExists(meta);
                return null;
            }
            return new CachedFile(Files.readAllBytes(body),
                    Files.readString(meta, StandardCharsets.UTF_8).trim());
        } catch (IOException e) {
            return null;
        }
    }

    private void writeCache(String key, byte[] body, String contentType) {
        try {
            Files.createDirectories(cacheDir);
            Path target = cacheDir.resolve(key + ".bin");
            Path temp = target.resolveSibling(target.getFileName() + ".tmp");
            Files.write(temp, body);
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
            Files.writeString(cacheDir.resolve(key + ".type"), contentType, StandardCharsets.UTF_8);
            trimCache();
        } catch (IOException e) {
            log.warn("Hotspot media cache write failed: {}", e.getMessage());
        }
    }

    private void trimCache() {
        long max = properties.getMedia().getMaxTotalBytes();
        if (max <= 0) {
            return;
        }
        try (var stream = Files.list(cacheDir)) {
            List<Path> files = stream.filter(Files::isRegularFile)
                    .filter(path -> path.getFileName().toString().endsWith(".bin"))
                    .sorted(java.util.Comparator.comparing(path -> {
                        try {
                            return Files.getLastModifiedTime(path).toInstant();
                        } catch (IOException e) {
                            return Instant.EPOCH;
                        }
                    }))
                    .toList();
            long total = 0;
            for (Path file : files) {
                total += Files.size(file);
            }
            for (Path file : files) {
                if (total <= max) {
                    break;
                }
                long size = Files.size(file);
                Files.deleteIfExists(file);
                String name = file.getFileName().toString();
                Files.deleteIfExists(cacheDir.resolve(name.substring(0, name.length() - 4) + ".type"));
                total -= size;
            }
        } catch (IOException ignored) {
            // cache trimming is best effort
        }
    }

    private void deleteCached(String url, String mode) {
        String key = cacheKey(url, mode);
        try {
            Files.deleteIfExists(cacheDir.resolve(key + ".bin"));
            Files.deleteIfExists(cacheDir.resolve(key + ".type"));
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static Range parseRange(String header, int size) {
        if (!header.startsWith("bytes=") || header.contains(",")) {
            return null;
        }
        String spec = header.substring(6).trim();
        int dash = spec.indexOf('-');
        if (dash < 0) {
            return null;
        }
        String left = spec.substring(0, dash);
        String right = spec.substring(dash + 1);
        try {
            long start;
            long end;
            if (left.isEmpty()) {
                if (right.isEmpty()) {
                    return null;
                }
                long suffix = Long.parseLong(right);
                if (suffix <= 0) {
                    return null;
                }
                start = Math.max(0, size - suffix);
                end = size - 1;
            } else {
                start = Long.parseLong(left);
                end = right.isEmpty() ? size - 1 : Long.parseLong(right);
            }
            if (size == 0 || start < 0 || start >= size || end < start) {
                return null;
            }
            end = Math.min(end, size - 1);
            return new Range((int) start, (int) end);
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static String sha256Hex(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String sha256Hex(String value) {
        return sha256Hex(value.getBytes(StandardCharsets.UTF_8));
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    public record Verification(boolean ok, int status, String reason, String sigHeader,
                               String url, String mode) {
    }

    public record FetchedMedia(byte[] body, String contentType) {
    }

    public interface UpstreamFetcher {
        FetchedMedia fetch(String url) throws IOException;
    }

    private record PreparedBytes(byte[] bytes, String contentType) {
    }

    private record Range(int start, int end) {
    }

    private record CachedFile(byte[] bytes, String contentType) {
    }

    private static final class DefaultUpstreamFetcher implements UpstreamFetcher {
        private final HotspotProperties properties;
        private final OutboundUrlGuard guard = new OutboundUrlGuard();

        private DefaultUpstreamFetcher(HotspotProperties properties) {
            this.properties = properties;
        }

        @Override
        public FetchedMedia fetch(String url) throws IOException {
            guard.resolve(url, java.util.Set.of());
            HttpClient client = HttpClient.newBuilder()
                    .followRedirects(HttpClient.Redirect.NORMAL)
                    .connectTimeout(Duration.ofSeconds(8))
                    .build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(Duration.ofSeconds(20))
                    .header("User-Agent", "Mozilla/5.0 (compatible; AIHotspot/1.0)")
                    .GET()
                    .build();
            try {
                HttpResponse<byte[]> response = client.send(request,
                        HttpResponse.BodyHandlers.ofByteArray());
                if (response.statusCode() < 200 || response.statusCode() >= 300) {
                    throw new IOException("upstream status " + response.statusCode());
                }
                String contentType = response.headers().firstValue("Content-Type").orElse(null);
                return new FetchedMedia(response.body(), contentType);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IOException("interrupted", e);
            }
        }
    }
}
