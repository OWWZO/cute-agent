package org.wwz.ai.infrastructure.security;

import org.junit.After;
import org.junit.Assert;
import org.junit.Test;

/** spec 034 第 6 批 T069：密钥引用加密、legacy 兼容与重加密判定。 */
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
    public void legacyPlainMigratesAndNeedsReencryptOnceMasterKeyConfigured() {
        System.setProperty("cute.secret.master-key", "");
        ProviderSecretCipher.EncryptedSecret legacy = ProviderSecretCipher.encrypt("sk-legacy-key");
        Assert.assertEquals(ProviderSecretCipher.REF_LEGACY_PLAIN, legacy.secretRef());
        Assert.assertEquals("sk-legacy-key",
                ProviderSecretCipher.decrypt(legacy.secretRef(), legacy.secretCiphertext()));
        Assert.assertFalse(ProviderSecretCipher.needsReencrypt(legacy.secretRef(), legacy.secretCiphertext()));
        System.setProperty("cute.secret.master-key", "test-master-key-for-batch6");
        Assert.assertTrue(ProviderSecretCipher.needsReencrypt(legacy.secretRef(), legacy.secretCiphertext()));
        ProviderSecretCipher.EncryptedSecret upgraded = ProviderSecretCipher.encrypt("sk-legacy-key");
        Assert.assertFalse(upgraded.secretCiphertext().contains("sk-legacy-key"));
    }

    @Test
    public void blankKeyStaysNull() {
        Assert.assertNull(ProviderSecretCipher.encrypt(null).secretCiphertext());
        Assert.assertNull(ProviderSecretCipher.decrypt(null, null));
    }
}
