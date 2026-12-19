package org.wwz.ai.trigger.http.events;

import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 内部/通用 WebHook 共用 HMAC 验签：HMAC-SHA256(secret, timestamp + "\n" + nonce + "\n" + body)。
 */
public final class InternalEventSecurity {

    public static final String HEADER_TIMESTAMP = "X-Cute-Timestamp";
    public static final String HEADER_NONCE = "X-Cute-Nonce";
    public static final String HEADER_SIGNATURE = "X-Cute-Signature";

    private static final Map<String, Long> NONCE_CACHE = new ConcurrentHashMap<>();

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

    public static boolean verify(String timestamp,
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
        cleanup(nowSeconds, window);
        return NONCE_CACHE.putIfAbsent(nonce.trim(), nowSeconds) == null;
    }

    private static void cleanup(long nowSeconds, int windowSeconds) {
        if (NONCE_CACHE.size() < 4096) {
            return;
        }
        NONCE_CACHE.entrySet().removeIf(entry -> nowSeconds - entry.getValue() > windowSeconds);
    }
}
