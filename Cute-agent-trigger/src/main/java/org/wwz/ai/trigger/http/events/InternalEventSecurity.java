package org.wwz.ai.trigger.http.events;

import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * 内部/通用 WebHook 共用 HMAC 验签：HMAC-SHA256(secret, timestamp + "\n" + nonce + "\n" + body)。
 */
public final class InternalEventSecurity {

    public static final String HEADER_TIMESTAMP = "X-Cute-Timestamp";
    public static final String HEADER_NONCE = "X-Cute-Nonce";
    public static final String HEADER_SIGNATURE = "X-Cute-Signature";
    public static final String SOURCE_INTERNAL = "internal";

    /** 单进程 nonce 账本上限；超过后按最早写入淘汰，避免被大量请求撑爆内存。 */
    private static final int MAX_NONCE_ENTRIES = 10_000;
    /** key = source + "|" + nonce，按写入顺序保存便于超限淘汰。 */
    private static final Map<String, Long> NONCE_CACHE = new LinkedHashMap<>();

    private InternalEventSecurity() {
    }

    public static String signHex(String secret,
                                 String timestamp,
                                 String nonce,
                                 String rawBody) {
        return hmacSha256Hex(secret, timestamp + "\n" + nonce + "\n"
                + StringUtils.defaultString(rawBody));
    }

    public static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            byte[] digest = mac.doFinal(
                    StringUtils.defaultString(payload).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(digest.length * 2);
            for (byte value : digest) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    /**
     * 内部管理面签名：HMAC-SHA256(secret, METHOD\nPATH_WITH_QUERY\nTIMESTAMP\nNONCE\nSHA256(body))。
     *
     * <p>与 Python {@code cute_tool.util.internal_auth.compute_signature} 逐字节一致；
     * 方法/路径参与签名后，签名不能从 ingest 端点搬到 completion 控制面。</p>
     */
    public static String signScopedHex(String secret,
                                       String method,
                                       String pathWithQuery,
                                       String timestamp,
                                       String nonce,
                                       String rawBody) {
        String bodyHash = sha256Hex(StringUtils.defaultString(rawBody));
        String canonical = StringUtils.defaultString(method).trim().toUpperCase(Locale.ROOT)
                + "\n" + StringUtils.defaultString(pathWithQuery)
                + "\n" + StringUtils.defaultString(timestamp).trim()
                + "\n" + StringUtils.defaultString(nonce).trim()
                + "\n" + bodyHash;
        return hmacSha256Hex(secret, canonical);
    }

    public static String sha256Hex(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(
                    StringUtils.defaultString(payload).getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(hash.length * 2);
            for (byte value : hash) {
                hex.append(String.format("%02x", value));
            }
            return hex.toString();
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    /** 校验内部管理面签名；成功后按来源登记 nonce，防同一请求重放。 */
    public static boolean verifyScoped(String source,
                                       String secret,
                                       String method,
                                       String pathWithQuery,
                                       String timestamp,
                                       String nonce,
                                       String signature,
                                       String rawBody,
                                       int windowSeconds) {
        if (StringUtils.isBlank(secret) || StringUtils.isBlank(timestamp)
                || StringUtils.isBlank(nonce) || StringUtils.isBlank(signature)) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        int window = Math.max(1, windowSeconds);
        if (Math.abs(nowSeconds - ts) > window) {
            return false;
        }
        String expected = signScopedHex(
                secret, method, pathWithQuery, timestamp, nonce, rawBody);
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            return false;
        }
        return acceptNonce(source, nonce, nowSeconds, window);
    }

    public static boolean verify(String source,
                                 String timestamp,
                                 String nonce,
                                 String signature,
                                 String rawBody,
                                 String secret,
                                 int windowSeconds) {
        if (StringUtils.isBlank(secret) || StringUtils.isBlank(timestamp)
                || StringUtils.isBlank(nonce) || StringUtils.isBlank(signature)) {
            return false;
        }
        long ts;
        try {
            ts = Long.parseLong(timestamp.trim());
        } catch (NumberFormatException e) {
            return false;
        }
        long nowSeconds = System.currentTimeMillis() / 1000L;
        int window = Math.max(1, windowSeconds);
        if (Math.abs(nowSeconds - ts) > window) {
            return false;
        }
        String expected = signHex(secret, timestamp.trim(), nonce.trim(), rawBody);
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase().getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            return false;
        }
        return acceptNonce(source, nonce, nowSeconds, window);
    }

    /**
     * 每次验签后按时间窗口清理过期 nonce，并登记本次 nonce。
     * 不同来源使用独立命名空间：内部管理与 WebHook 同 nonce 互不影响。
     */
    private static boolean acceptNonce(String source, String nonce, long nowSeconds, int windowSeconds) {
        String key = StringUtils.defaultIfBlank(source, "unknown") + "|" + nonce.trim();
        synchronized (NONCE_CACHE) {
            long cutoff = nowSeconds - windowSeconds;
            NONCE_CACHE.entrySet().removeIf(entry -> entry.getValue() < cutoff);
            if (NONCE_CACHE.containsKey(key)) {
                return false;
            }
            while (NONCE_CACHE.size() >= MAX_NONCE_ENTRIES) {
                Iterator<Map.Entry<String, Long>> iterator = NONCE_CACHE.entrySet().iterator();
                if (!iterator.hasNext()) {
                    break;
                }
                iterator.next();
                iterator.remove();
            }
            NONCE_CACHE.put(key, nowSeconds);
            return true;
        }
    }
}
