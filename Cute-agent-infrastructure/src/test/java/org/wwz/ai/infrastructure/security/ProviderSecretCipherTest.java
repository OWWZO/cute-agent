package org.wwz.ai.infrastructure.security;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

/** 密钥引用加密、无主密钥 fail-closed 与存量明文重加密判定。 */
public class ProviderSecretCipherTest {

    @After
    public void clearMasterKey() {
        System.clearProperty("cute.secret.master-key");
    }

    @Test
    public void encryptWithMasterKeyStoresNoPlaintext() {
        System.setProperty("cute.secret.master-key", "test-master-key-for-batch6");
        ProviderSecretCipher.EncryptedSecret secret = ProviderSecretCipher.encrypt("sk-test-plain-key");
        Assert.assertEquals(ProviderSecretCipher.REF_AES_GCM, secret.secretRef());
        Assert.assertFalse(secret.secretCiphertext().contains("sk-test-plain-key"));
        Assert.assertEquals("sk-test-plain-key",
                ProviderSecretCipher.decrypt(secret.secretRef(), secret.secretCiphertext()));
        Assert.assertFalse(ProviderSecretCipher.needsReencrypt(secret.secretRef(), secret.secretCiphertext()));
    }

    @Test
    public void encryptWithoutMasterKeyFailsClosed() {
        System.setProperty("cute.secret.master-key", "");
        try {
            ProviderSecretCipher.encrypt("sk-legacy-key");
            Assert.fail("未配置主密钥时必须拒绝明文落盘");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("CUTE_SECRET_MASTER_KEY"));
        }
        try {
            ProviderSecretCipher.encryptValue("plain-config");
            Assert.fail("敏感配置值同样 fail-closed");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("CUTE_SECRET_MASTER_KEY"));
        }
    }

    @Test
    public void stockLegacyPlainDecryptsAndNeedsReencryptOnceMasterKeyConfigured() {
        String stockCiphertext = "legacy-plain:sk-legacy-key";
        Assert.assertEquals("sk-legacy-key",
                ProviderSecretCipher.decrypt("legacy-plain", stockCiphertext));
        System.setProperty("cute.secret.master-key", "");
        Assert.assertFalse(ProviderSecretCipher.needsReencrypt("legacy-plain", stockCiphertext));
        System.setProperty("cute.secret.master-key", "test-master-key-for-batch6");
        Assert.assertTrue(ProviderSecretCipher.needsReencrypt("legacy-plain", stockCiphertext));
        Assert.assertTrue(ProviderSecretCipher.needsReencryptValue("plain-app-secret"));
        String upgraded = ProviderSecretCipher.encryptValue("plain-app-secret");
        Assert.assertFalse(upgraded.contains("plain-app-secret"));
        Assert.assertEquals("plain-app-secret", ProviderSecretCipher.decryptValue(upgraded));
        Assert.assertFalse(ProviderSecretCipher.needsReencryptValue(upgraded));
    }

    @Test
    public void blankKeyStaysNull() {
        Assert.assertNull(ProviderSecretCipher.encrypt(null).secretCiphertext());
        Assert.assertNull(ProviderSecretCipher.decrypt(null, null));
    }
}
