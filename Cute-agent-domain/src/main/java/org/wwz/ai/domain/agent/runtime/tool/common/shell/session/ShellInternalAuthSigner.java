package org.wwz.ai.domain.agent.runtime.tool.common.shell.session;

import org.apache.commons.lang3.StringUtils;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * completion 控制面签名：与 Python {@code internal_auth.compute_signature} 同口径。
 *
 * <p>canonical = METHOD \n PATH_WITH_QUERY \n TIMESTAMP \n NONCE \n SHA256(body)。
 * domain 层保持纯函数，不依赖 Spring 或 HTTP 客户端。</p>
 */
public final class ShellInternalAuthSigner {

    private ShellInternalAuthSigner() {
    }

    public static String sign(String secret,
                              String method,
                              String pathWithQuery,
                              String timestamp,
                              String nonce,
                              String body) {
        String canonical = StringUtils.defaultString(method).trim().toUpperCase(Locale.ROOT)
                + "\n" + StringUtils.defaultString(pathWithQuery)
                + "\n" + StringUtils.defaultString(timestamp).trim()
                + "\n" + StringUtils.defaultString(nonce).trim()
                + "\n" + sha256Hex(body);
        return hmacSha256Hex(secret, canonical);
    }

    public static String sha256Hex(String payload) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return toHex(digest.digest(
                    StringUtils.defaultString(payload).getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String hmacSha256Hex(String secret, String payload) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(
                    secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return toHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("HMAC-SHA256 unavailable", e);
        }
    }

    private static String toHex(byte[] digest) {
        StringBuilder hex = new StringBuilder(digest.length * 2);
        for (byte value : digest) {
            hex.append(String.format("%02x", value));
        }
        return hex.toString();
    }
}
