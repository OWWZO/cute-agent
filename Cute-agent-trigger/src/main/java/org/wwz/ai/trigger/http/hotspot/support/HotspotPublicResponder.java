package org.wwz.ai.trigger.http.hotspot.support;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.dao.DataAccessException;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.hotspot.publication.HotspotPublicException;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort;
import org.wwz.ai.domain.hotspot.publication.HotspotResponseCachePort.CachedResponse;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * 公开出口统一响应：缓存优先读取、数据库短暂不可用时回退 stale/L0 快照、弱 ETag/304 与 CORS。
 */
@Component
public class HotspotPublicResponder {

    private static final Logger log = LoggerFactory.getLogger(HotspotPublicResponder.class);

    private static final String PUBLIC_METHODS = "GET, HEAD, OPTIONS";
    private static final String PUBLIC_CORS_HEADERS =
            "Accept, If-None-Match, If-Modified-Since";
    private static final String PUBLIC_EXPOSE_HEADERS =
            "ETag, Last-Modified, Retry-After, X-Request-Id, Link, X-Hotspot-Degraded";
    /** 降级响应的标记头：读者仍拿到内容，但客户端/网关不缓存它。 */
    public static final String DEGRADED_HEADER = "X-Hotspot-Degraded";
    private static final String DEGRADED_CACHE_CONTROL = "public, max-age=0, must-revalidate";
    private final HotspotResponseCachePort cache;
    private final ObjectMapper objectMapper;
    /**
     * 按内容年龄分档的缓存策略（详情页、报告页）只有加载后才知道，
     * 命中缓存时用它还原真实 TTL，避免历史内容被降成新内容的缓存时长。
     */
    private final ConcurrentHashMap<String, CacheSpec> specsByKey = new ConcurrentHashMap<>();
    private static final int MAX_TRACKED_SPECS = 20_000;

    public HotspotPublicResponder(HotspotResponseCachePort cache, ObjectMapper objectMapper) {
        this.cache = cache;
        this.objectMapper = objectMapper;
    }

    /**
     * 公开 JSON 读：先读进程/L0 缓存，未命中才执行数据库查询；
     * 数据库短暂不可用时回退到 stale 快照，没有快照才让异常交给 503。
     */
    public ResponseEntity<byte[]> json(HttpServletRequest request, CacheSpec spec,
                                       String etagPrefix, Supplier<Object> payload,
                                       boolean cors) {
        return serve(request, spec, "application/json; charset=utf-8", etagPrefix,
                () -> serialize(payload.get()), cors, true);
    }

    public ResponseEntity<byte[]> text(HttpServletRequest request, CacheSpec spec,
                                       String contentType, String etagPrefix,
                                       Supplier<String> text, boolean cors, boolean vary) {
        return serve(request, spec, contentType, etagPrefix, () -> {
            String value = text.get();
            return value == null ? new byte[0] : value.getBytes(StandardCharsets.UTF_8);
        }, cors, vary);
    }

    /**
     * 需要按内容年龄决定 TTL 的公开 JSON 读：缓存未命中时先加载 payload，再由 specOf 决定策略。
     */
    public ResponseEntity<byte[]> jsonAged(HttpServletRequest request, CacheSpec base,
                                           String etagPrefix, Supplier<Object> payload,
                                           Function<Object, CacheSpec> specOf, boolean cors) {
        String contentType = "application/json; charset=utf-8";
        Instant now = Instant.now();
        String key = base.key();
        boolean cacheable = cache != null && key != null && base.ttlSeconds() > 0;
        if (cacheable) {
            Optional<CachedResponse> fresh = cache.get(key, now);
            if (fresh.isPresent()) {
                return respond(request, specsByKey.getOrDefault(key, base), fresh.get(),
                        contentType, cors, true, false, now);
            }
        }
        Object value;
        try {
            value = payload.get();
        } catch (DataAccessException e) {
            return staleOrThrow(request, base, contentType, cors, true, e);
        }
        CacheSpec resolved = specOf.apply(value);
        byte[] body = serialize(value);
        CachedResponse entry = new CachedResponse(key, resolved.scope(), body, contentType,
                weakEtag(etagPrefix, body), now.plusSeconds(Math.max(0L, resolved.ttlSeconds())));
        if (cacheable) {
            if (specsByKey.size() > MAX_TRACKED_SPECS) {
                specsByKey.clear();
            }
            specsByKey.put(key, resolved);
            cache.put(entry);
        }
        return respond(request, resolved, entry, contentType, cors, true, false, now);
    }

    private ResponseEntity<byte[]> serve(HttpServletRequest request, CacheSpec spec,
                                         String contentType, String etagPrefix,
                                         Supplier<byte[]> loader, boolean cors, boolean vary) {
        Instant now = Instant.now();
        String key = spec.key();
        boolean cacheable = cache != null && key != null && spec.ttlSeconds() > 0;
        if (cacheable) {
            Optional<CachedResponse> fresh = cache.get(key, now);
            if (fresh.isPresent()) {
                return respond(request, spec, fresh.get(), contentType, cors, vary, false, now);
            }
        }
        byte[] body;
        try {
            body = loader.get();
        } catch (DataAccessException e) {
            return staleOrThrow(request, spec, contentType, cors, vary, e);
        }
        CachedResponse entry = new CachedResponse(key, spec.scope(), body, contentType,
                weakEtag(etagPrefix, body), now.plusSeconds(Math.max(0L, spec.ttlSeconds())));
        if (cacheable) {
            cache.put(entry);
        }
        return respond(request, spec, entry, contentType, cors, vary, false, now);
    }

    private ResponseEntity<byte[]> staleOrThrow(HttpServletRequest request, CacheSpec spec,
                                                String contentType, boolean cors, boolean vary,
                                                RuntimeException failure) {
        Instant now = Instant.now();
        if (cache != null && spec.key() != null) {
            Optional<CachedResponse> stale = cache.getStale(spec.key(), now);
            if (stale.isPresent()) {
                return respond(request, spec, stale.get(), contentType, cors, vary, true, now);
            }
        }
        log.warn("Hotspot public read failed: {}", failure.getMessage(), failure);
        throw failure;
    }

    private ResponseEntity<byte[]> respond(HttpServletRequest request, CacheSpec spec,
                                           CachedResponse entry, String contentType,
                                           boolean cors, boolean vary, boolean degraded,
                                           Instant now) {
        String type = entry.contentType() == null || entry.contentType().isBlank()
                ? contentType : entry.contentType();
        String cacheControl = degraded
                ? DEGRADED_CACHE_CONTROL
                : cacheControl(spec, now, entry.expiresAt());
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(200)
                .contentType(MediaType.parseMediaType(type))
                .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                .header(HttpHeaders.ETAG, entry.etag());
        if (degraded) {
            builder.header(DEGRADED_HEADER, "stale");
        }
        if (vary) {
            builder.header(HttpHeaders.VARY, "Accept-Encoding");
        }
        if (cors) {
            applyCors(builder);
        }
        if (etagMatches(request.getHeader(HttpHeaders.IF_NONE_MATCH), entry.etag())) {
            return builder.build();
        }
        if (isHead(request)) {
            builder.header(HttpHeaders.CONTENT_LENGTH, String.valueOf(entry.body().length));
            return builder.build();
        }
        return builder.body(entry.body());
    }

    private byte[] serialize(Object payload) {
        try {
            return objectMapper.writeValueAsBytes(payload);
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize public response", e);
        }
    }

    public ResponseEntity<byte[]> noStoreJson(Object payload) {
        try {
            return ResponseEntity.status(200)
                    .contentType(MediaType.APPLICATION_JSON)
                    .cacheControl(CacheControl.noStore())
                    .body(objectMapper.writeValueAsBytes(payload));
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize response", e);
        }
    }

    public ResponseEntity<byte[]> problem(HotspotPublicException exception,
                                          HttpServletRequest request) {
        return problem(exception, request, "no-store");
    }

    public ResponseEntity<byte[]> problem(HotspotPublicException exception,
                                          HttpServletRequest request,
                                          String cacheControl) {
        if (exception.code() == HotspotPublicException.Code.MERGED) {
            return ResponseEntity.status(308)
                    .header(HttpHeaders.LOCATION, exception.location() == null
                            ? "/" : exception.location())
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .build();
        }
        if (exception.code() == HotspotPublicException.Code.REDIRECT) {
            return ResponseEntity.status(307)
                    .header(HttpHeaders.LOCATION, exception.location() == null
                            ? "/" : exception.location())
                    .header(HttpHeaders.CACHE_CONTROL, "public, max-age=60")
                    .build();
        }
        int status = statusOf(exception.code());
        String code = codeOf(exception.code());
        String type = "/problems/" + code.replace('_', '-');
        String title = titleOf(exception.code());
        Integer retryAfter = exception.retryAfterSeconds();
        if (retryAfter == null) {
            retryAfter = defaultRetryAfter(exception.code());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", type);
        body.put("title", title);
        body.put("status", status);
        body.put("detail", exception.getMessage());
        body.put("code", code);
        body.put("requestId", requestId(request));
        if (retryAfter != null) {
            body.put("retryAfter", retryAfter);
        }
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .header(HttpHeaders.CACHE_CONTROL, cacheControl);
        if (retryAfter != null) {
            builder.header(HttpHeaders.RETRY_AFTER, String.valueOf(retryAfter));
        }
        try {
            return builder.body(objectMapper.writeValueAsBytes(body));
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize problem", e);
        }
    }

    public ResponseEntity<byte[]> problem(int status, String code, String title, String detail,
                                          HttpServletRequest request, String cacheControl) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "/problems/" + code.replace('_', '-'));
        body.put("title", title);
        body.put("status", status);
        body.put("detail", detail);
        body.put("code", code);
        body.put("requestId", requestId(request));
        try {
            return ResponseEntity.status(status)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header(HttpHeaders.CACHE_CONTROL, cacheControl)
                    .body(objectMapper.writeValueAsBytes(body));
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize problem", e);
        }
    }

    public ResponseEntity<byte[]> methodNotAllowed(HttpServletRequest request, String allow) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", "/problems/method-not-allowed");
        body.put("title", "Method not allowed");
        body.put("status", 405);
        body.put("detail", "Only " + allow + " are supported.");
        body.put("code", "method_not_allowed");
        body.put("requestId", requestId(request));
        try {
            return ResponseEntity.status(405)
                    .header(HttpHeaders.ALLOW, allow)
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .header(HttpHeaders.CACHE_CONTROL, "no-store")
                    .body(objectMapper.writeValueAsBytes(body));
        } catch (Exception e) {
            throw new IllegalStateException("failed to serialize problem", e);
        }
    }

    public ResponseEntity<Void> options(String allow, boolean cors, String cacheControl) {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(204)
                .header(HttpHeaders.ALLOW, allow);
        if (cacheControl != null) {
            builder.header(HttpHeaders.CACHE_CONTROL, cacheControl);
        }
        if (cors) {
            applyCors(builder);
        }
        return builder.build();
    }

    public static void applyCors(ResponseEntity.BodyBuilder builder) {
        builder.header(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "*")
                .header(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, PUBLIC_METHODS)
                .header(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, PUBLIC_CORS_HEADERS)
                .header(HttpHeaders.ACCESS_CONTROL_EXPOSE_HEADERS, PUBLIC_EXPOSE_HEADERS)
                .header(HttpHeaders.ACCESS_CONTROL_MAX_AGE, "86400");
    }

    public static String weakEtag(String prefix, byte[] body) {
        String hash = sha256Prefix(body);
        return "W/" + "\"" + (prefix == null || prefix.isBlank() ? "" : prefix + "-") + hash + "\"";
    }

    public static boolean etagMatches(String ifNoneMatch, String etag) {
        if (ifNoneMatch == null || ifNoneMatch.isBlank() || etag == null) {
            return false;
        }
        String normalized = stripWeak(etag.trim());
        for (String candidate : ifNoneMatch.split(",")) {
            String value = candidate.trim();
            if ("*".equals(value) || stripWeak(value).equals(normalized)) {
                return true;
            }
        }
        return false;
    }

    public static String requestId(HttpServletRequest request) {
        String existing = request.getHeader("X-Request-Id");
        if (existing != null && !existing.isBlank()) {
            return existing;
        }
        return UUID.randomUUID().toString().replace("-", "").substring(0, 16);
    }

    private static String cacheControl(CacheSpec spec, Instant now, Instant expiresAt) {
        if (spec.noStore()) {
            return "no-store";
        }
        long remaining = Math.max(0L, Duration.between(now, expiresAt).getSeconds());
        if (remaining == 0 && spec.maxAge() > 0) {
            return "no-store";
        }
        StringBuilder value = new StringBuilder("public, max-age=")
                .append(spec.maxAge() > 0 ? Math.min(spec.maxAge(), remaining) : 0);
        if (spec.sMaxAge() > 0) {
            value.append(", s-maxage=").append(Math.min(spec.sMaxAge(), remaining));
        }
        if (spec.mustRevalidate()) {
            value.append(", must-revalidate");
        }
        return value.toString();
    }

    private static String codeOf(HotspotPublicException.Code code) {
        return switch (code) {
            case INVALID_REQUEST -> "invalid_request";
            case INVALID_CURSOR -> "invalid_cursor";
            case SNAPSHOT_REQUIRED -> "snapshot_required";
            case NOT_FOUND -> "not_found";
            case SEARCH_BUSY, TEMPORARILY_UNAVAILABLE -> "temporarily_unavailable";
            case MERGED -> "moved_permanently";
            case WITHDRAWN -> "withdrawn";
            case REDIRECT -> "redirect";
        };
    }

    private static int statusOf(HotspotPublicException.Code code) {
        return switch (code) {
            case INVALID_REQUEST, INVALID_CURSOR -> 400;
            case NOT_FOUND -> 404;
            case WITHDRAWN -> 410;
            case REDIRECT -> 307;
            case SNAPSHOT_REQUIRED -> 409;
            case SEARCH_BUSY, TEMPORARILY_UNAVAILABLE -> 503;
            case MERGED -> 308;
        };
    }

    private static String titleOf(HotspotPublicException.Code code) {
        return switch (code) {
            case INVALID_REQUEST -> "Bad request";
            case INVALID_CURSOR -> "Invalid cursor";
            case NOT_FOUND -> "Not found";
            case WITHDRAWN -> "Gone";
            case REDIRECT -> "Redirect";
            case SNAPSHOT_REQUIRED -> "Snapshot required";
            case SEARCH_BUSY -> "Search busy";
            case TEMPORARILY_UNAVAILABLE -> "Temporarily unavailable";
            case MERGED -> "Moved permanently";
        };
    }

    private static Integer defaultRetryAfter(HotspotPublicException.Code code) {
        return switch (code) {
            case SEARCH_BUSY -> 5;
            case TEMPORARILY_UNAVAILABLE -> 30;
            default -> null;
        };
    }

    private static boolean isHead(HttpServletRequest request) {
        return "HEAD".equalsIgnoreCase(request.getMethod());
    }

    private static String stripWeak(String value) {
        String trimmed = value.trim();
        if (trimmed.regionMatches(true, 0, "W/", 0, 2)) {
            return trimmed.substring(2).trim();
        }
        return trimmed;
    }

    private static String sha256Prefix(byte[] body) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(body == null ? new byte[0] : body);
            return HexFormat.of().formatHex(digest).substring(0, 16);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public record CacheSpec(String key, String scope, long ttlSeconds, int maxAge, int sMaxAge,
                            boolean mustRevalidate, boolean noStore) {

        public static CacheSpec cached(String key, String scope, int ttlSeconds, int maxAge,
                                       int sMaxAge, boolean mustRevalidate) {
            return new CacheSpec(key, scope, ttlSeconds, maxAge, sMaxAge, mustRevalidate, false);
        }

        public static CacheSpec none() {
            return new CacheSpec(null, null, 0, 0, 0, false, true);
        }
    }
}
