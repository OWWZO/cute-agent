package org.wwz.ai.infrastructure.security;

import lombok.extern.slf4j.Slf4j;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * Provider API Key 落盘加密（spec 034 第 6 批）。
 * <p>runtime_providers 只存密钥引用（secret_ref）与密文（secret_ciphertext），不存明文。
 * 主密钥来自环境变量 {@code CUTE_SECRET_MASTER_KEY}（或系统属性
 * {@code cute.secret.master-key}，供测试注入）；任意长度口令经 SHA-256 派生 AES-256 密钥，
 * AES-GCM 加密，密文格式 {@code v1:<base64(iv+ciphertext)>}，secret_ref 为 {@code aes-gcm:v1}。
 * <p>未配置主密钥时退化为 {@code legacy-plain} 引用（迁移搬运与本地开发兼容），
 * 配置主密钥后仓储读取时自动重加密回写，落盘明文随之清零。
 */
@Slf4j
public final class ProviderSecretCipher {

    public static final String REF_AES_GCM = "aes-gcm:v1";
    public static final String REF_LEGACY_PLAIN = "legacy-plain";
    private static final String LEGACY_PREFIX = "legacy-plain:";
    private static final String V1_PREFIX = "v1:";
    private static final int IV_BYTES = 12;
    private static volatile boolean warnedNoMasterKey;

    private ProviderSecretCipher() {
    }

    /** 加密结果：密钥引用 + 密文。 */
    public record EncryptedSecret(String secretRef, String secretCiphertext) {
    }

    public static boolean hasMasterKey() {
        return masterKey() != null;
    }

    public static EncryptedSecret encrypt(String plainApiKey) {
        if (plainApiKey == null || plainApiKey.isBlank()) {
            return new EncryptedSecret(null, null);
        }
        byte[] key = masterKey();
        if (key == null) {
            if (!warnedNoMasterKey) {
                warnedNoMasterKey = true;
                log.warn("未配置 CUTE_SECRET_MASTER_KEY，provider API Key 以 legacy-plain 引用落盘；"
                        + "配置主密钥后首次读取自动重加密");
            }
            return new EncryptedSecret(REF_LEGACY_PLAIN, LEGACY_PREFIX + plainApiKey);
        }
        try {
            byte[] iv = new byte[IV_BYTES];
            new SecureRandom().nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] encrypted = cipher.doFinal(plainApiKey.getBytes(StandardCharsets.UTF_8));
            byte[] joined = new byte[iv.length + encrypted.length];
            System.arraycopy(iv, 0, joined, 0, iv.length);
            System.arraycopy(encrypted, 0, joined, iv.length, encrypted.length);
            return new EncryptedSecret(REF_AES_GCM,
                    V1_PREFIX + Base64.getEncoder().encodeToString(joined));
        } catch (Exception e) {
            throw new IllegalStateException("provider API Key 加密失败", e);
        }
    }

    public static String decrypt(String secretRef, String secretCiphertext) {
        if (secretCiphertext == null || secretCiphertext.isBlank()) {
            return null;
        }
        if (secretCiphertext.startsWith(LEGACY_PREFIX)) {
            return secretCiphertext.substring(LEGACY_PREFIX.length());
        }
        if (!secretCiphertext.startsWith(V1_PREFIX)) {
            // 未知格式按历史明文兼容读取，避免配置整体不可用；回写时会被加密。
            return secretCiphertext;
        }
        byte[] key = masterKey();
        if (key == null) {
            throw new IllegalStateException(
                    "provider API Key 已加密但未配置主密钥 CUTE_SECRET_MASTER_KEY，无法解密");
        }
        try {
            byte[] joined = Base64.getDecoder().decode(secretCiphertext.substring(V1_PREFIX.length()));
            byte[] iv = new byte[IV_BYTES];
            System.arraycopy(joined, 0, iv, 0, IV_BYTES);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
                    new GCMParameterSpec(128, iv));
            byte[] plain = cipher.doFinal(joined, IV_BYTES, joined.length - IV_BYTES);
            return new String(plain, StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException("provider API Key 解密失败（主密钥不匹配或密文损坏）", e);
        }
    }

    /** 是否为待重加密的明文引用（已配置主密钥时仓储回写清零）。 */
    public static boolean needsReencrypt(String secretRef, String secretCiphertext) {
        return hasMasterKey() && secretCiphertext != null
                && !secretCiphertext.startsWith(V1_PREFIX);
    }

    private static byte[] masterKey() {
        String raw = System.getProperty("cute.secret.master-key");
        if (raw == null) {
            raw = System.getenv("CUTE_SECRET_MASTER_KEY");
        }
        // system property present but blank = explicitly no master key
        // (keeps tests hermetic when the env var is configured).
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(raw.trim().getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("主密钥派生失败", e);
        }
    }
}
