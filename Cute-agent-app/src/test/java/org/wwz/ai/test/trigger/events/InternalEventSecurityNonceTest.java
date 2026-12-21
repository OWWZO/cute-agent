package org.wwz.ai.test.trigger.events;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.trigger.http.events.InternalEventSecurity;

import java.util.UUID;

public class InternalEventSecurityNonceTest {

    @Test
    public void sameNonceFromDifferentSourcesDoesNotBlockEachOther() {
        String secret = "shared-secret";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = "nonce-" + UUID.randomUUID();
        String body = "{}";
        String signature = InternalEventSecurity.signHex(secret, timestamp, nonce, body);

        Assert.assertTrue(InternalEventSecurity.verify(
                "internal", timestamp, nonce, signature, body, secret, 300));
        Assert.assertTrue("WebHook 同 nonce 不应被内部面占用",
                InternalEventSecurity.verify(
                        "generic", timestamp, nonce, signature, body, secret, 300));
        Assert.assertFalse("同一来源重放必须拒绝",
                InternalEventSecurity.verify(
                        "internal", timestamp, nonce, signature, body, secret, 300));
        Assert.assertFalse("同一来源重放必须拒绝",
                InternalEventSecurity.verify(
                        "generic", timestamp, nonce, signature, body, secret, 300));
    }

    @Test
    public void expiredNonceCanBeReusedAfterWindow() throws Exception {
        String secret = "expiry-secret";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = "expiry-" + UUID.randomUUID();
        String body = "{}";
        String signature = InternalEventSecurity.signHex(secret, timestamp, nonce, body);

        Assert.assertTrue(InternalEventSecurity.verify(
                "generic", timestamp, nonce, signature, body, secret, 1));
        Thread.sleep(2_100);
        String freshTimestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String freshSignature = InternalEventSecurity.signHex(secret, freshTimestamp, nonce, body);
        Assert.assertTrue("过期后 nonce 应被清理并允许复用",
                InternalEventSecurity.verify(
                        "generic", freshTimestamp, nonce, freshSignature, body, secret, 1));
    }

    @Test
    public void nonceCacheEvictsOldestEntriesWhenFull() {
        String secret = "cap-secret";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String body = "{}";
        String firstNonce = "cap-first-" + UUID.randomUUID();
        String firstSignature = InternalEventSecurity.signHex(secret, timestamp, firstNonce, body);
        Assert.assertTrue(InternalEventSecurity.verify(
                "generic", timestamp, firstNonce, firstSignature, body, secret, 300));

        for (int index = 0; index < 10_000; index++) {
            String nonce = "cap-" + index + "-" + UUID.randomUUID();
            String signature = InternalEventSecurity.signHex(secret, timestamp, nonce, body);
            Assert.assertTrue(InternalEventSecurity.verify(
                    "generic", timestamp, nonce, signature, body, secret, 300));
        }

        Assert.assertTrue("超限后最早写入的 nonce 应被淘汰",
                InternalEventSecurity.verify(
                        "generic", timestamp, firstNonce, firstSignature, body, secret, 300));
    }
}
