package org.wwz.ai.test.trigger.events;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.common.shell.session.ShellInternalAuthSigner;
import org.wwz.ai.trigger.http.events.InternalEventSecurity;

public class InternalEventSecurityScopedTest {

    @Test
    public void scopedSignatureMatchesPythonVector() {
        String signature = ShellInternalAuthSigner.sign(
                "test-secret",
                "GET",
                "/v1/shell/completions/pending?limit=100",
                "1700000000",
                "nonce-abc",
                "");

        Assert.assertEquals(
                "1c6e356e132be707ef32357a54def64b271435359375def01a988272b48653e6",
                signature);
        Assert.assertEquals(
                signature,
                InternalEventSecurity.signScopedHex(
                        "test-secret",
                        "GET",
                        "/v1/shell/completions/pending?limit=100",
                        "1700000000",
                        "nonce-abc",
                        ""));
    }

    @Test
    public void scopedSignatureBindsMethodPathAndBody() {
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String signature = InternalEventSecurity.signScopedHex(
                "secret", "POST", "/v1/shell/completions/1/ack", timestamp, "n-1", "{}");

        Assert.assertTrue(InternalEventSecurity.verifyScoped(
                InternalEventSecurity.SOURCE_INTERNAL,
                "secret", "POST", "/v1/shell/completions/1/ack",
                timestamp, "n-1", signature, "{}", 300));
        Assert.assertFalse(InternalEventSecurity.verifyScoped(
                InternalEventSecurity.SOURCE_INTERNAL,
                "secret", "GET", "/v1/shell/completions/1/ack",
                timestamp, "n-2", signature, "{}", 300));
        Assert.assertFalse(InternalEventSecurity.verifyScoped(
                InternalEventSecurity.SOURCE_INTERNAL,
                "secret", "POST", "/v1/shell/completions/2/ack",
                timestamp, "n-3", signature, "{}", 300));
        Assert.assertFalse(InternalEventSecurity.verifyScoped(
                InternalEventSecurity.SOURCE_INTERNAL,
                "secret", "POST", "/v1/shell/completions/1/ack",
                timestamp, "n-4", signature, "{ }", 300));
    }
}
