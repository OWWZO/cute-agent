package org.wwz.ai.test.trigger.events;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.trigger.config.EventGatewayProperties;
import org.wwz.ai.trigger.http.events.GenericWebhookAdapter;
import org.wwz.ai.trigger.http.events.GitHubWebhookAdapter;
import org.wwz.ai.trigger.http.events.InternalEventSecurity;
import org.wwz.ai.trigger.http.events.WebhookException;
import org.wwz.ai.trigger.http.events.WebhookRequest;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

public class EventGatewayAdaptersTest {

    @Test
    public void internalSignatureVerifiesBodyAndRejectsReplay() {
        String secret = "test-secret";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = UUID.randomUUID().toString();
        String body = "{\"hello\":\"world\"}";
        String signature = InternalEventSecurity.signHex(secret, timestamp, nonce, body);

        Assert.assertTrue(InternalEventSecurity.verify(
                InternalEventSecurity.SOURCE_INTERNAL,
                timestamp, nonce, signature, body, secret, 300));
        Assert.assertFalse(InternalEventSecurity.verify(
                InternalEventSecurity.SOURCE_INTERNAL,
                timestamp, nonce, signature, body + " ", secret, 300));
        Assert.assertFalse(InternalEventSecurity.verify(
                InternalEventSecurity.SOURCE_INTERNAL,
                timestamp, nonce, signature, body, secret, 300));
        Assert.assertFalse(InternalEventSecurity.verify(
                InternalEventSecurity.SOURCE_INTERNAL,
                String.valueOf(System.currentTimeMillis() / 1000L - 1000),
                nonce + "-2", signature, body, secret, 300));
    }

    @Test
    public void githubPushWebhookIsAdaptedWithWhitelistFields() {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setGithubSecret("gh-secret");
        GitHubWebhookAdapter adapter = new GitHubWebhookAdapter(properties);
        String body = "{"
                + "\"ref\":\"refs/heads/main\","
                + "\"before\":\"aaa\",\"after\":\"bbb\","
                + "\"repository\":{\"full_name\":\"owner/repo\"},"
                + "\"pusher\":{\"name\":\"alice\"},"
                + "\"commits\":[{\"message\":\"fix bug\"}],"
                + "\"secret_field\":\"should not leak\""
                + "}";
        Map<String, String> headers = new HashMap<>();
        headers.put("X-GitHub-Event", "push");
        headers.put("X-GitHub-Delivery", "delivery-1");
        headers.put("X-Hub-Signature-256",
                "sha256=" + InternalEventSecurity.hmacSha256Hex("gh-secret", body));

        InboundEvent event = adapter.adapt(WebhookRequest.of(headers, body));
        Assert.assertEquals("github", event.getSource());
        Assert.assertEquals("github.push", event.getType());
        Assert.assertEquals("github:delivery-1", event.getIdempotencyKey());
        Assert.assertEquals(InboundEvent.TRUST_UNTRUSTED_EXTERNAL, event.getTrustLevel());
        Assert.assertTrue(event.getSummary().contains("owner/repo"));
        Assert.assertTrue(event.getSummary().contains("fix bug"));
        Assert.assertTrue(event.getPayloadJson().contains("owner/repo"));
        Assert.assertFalse(event.getPayloadJson().contains("should not leak"));
        Assert.assertNull(event.getSubjectSessionId());
    }

    @Test
    public void githubBadSignatureIsRejected() {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setGithubSecret("gh-secret");
        GitHubWebhookAdapter adapter = new GitHubWebhookAdapter(properties);
        Map<String, String> headers = new HashMap<>();
        headers.put("X-GitHub-Event", "push");
        headers.put("X-Hub-Signature-256", "sha256=" + "0".repeat(64));
        try {
            adapter.adapt(WebhookRequest.of(headers, "{}"));
            Assert.fail("expected 401");
        } catch (WebhookException e) {
            Assert.assertEquals(401, e.statusCode());
        }
    }

    @Test
    public void githubSummaryIsBoundedToColumnLength() {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setGithubSecret("gh-secret");
        GitHubWebhookAdapter adapter = new GitHubWebhookAdapter(properties);
        String hugeMessage = "m".repeat(5_000);
        String body = "{"
                + "\"ref\":\"refs/heads/main\","
                + "\"repository\":{\"full_name\":\"owner/repo\"},"
                + "\"pusher\":{\"name\":\"alice\"},"
                + "\"commits\":[{\"message\":\"" + hugeMessage + "\"}]"
                + "}";
        Map<String, String> headers = new HashMap<>();
        headers.put("X-GitHub-Event", "push");
        headers.put("X-GitHub-Delivery", "delivery-huge");
        headers.put("X-Hub-Signature-256",
                "sha256=" + InternalEventSecurity.hmacSha256Hex("gh-secret", body));

        InboundEvent event = adapter.adapt(WebhookRequest.of(headers, body));

        Assert.assertTrue(event.getSummary().length() <= 1024);
        Assert.assertTrue(event.getSummary().endsWith("…"));
    }

    @Test
    public void genericWebhookReusesHmacProtocolAndRejectsBadSignature() {
        EventGatewayProperties properties = new EventGatewayProperties();
        properties.setGenericSecret("generic-secret");
        GenericWebhookAdapter adapter = new GenericWebhookAdapter(properties);
        String body = "{\"type\":\"ci.failed\",\"summary\":\"build 1 failed\","
                + "\"payload\":{\"build\":\"1\",\"sessionId\":\"sess-hacked\"}}";
        String timestamp = String.valueOf(System.currentTimeMillis() / 1000L);
        String nonce = UUID.randomUUID().toString();
        Map<String, String> headers = new HashMap<>();
        headers.put("X-Cute-Timestamp", timestamp);
        headers.put("X-Cute-Nonce", nonce);
        headers.put("X-Cute-Signature",
                InternalEventSecurity.signHex("generic-secret", timestamp, nonce, body));
        headers.put("X-Cute-Event-Id", "ci-evt-1");

        InboundEvent event = adapter.adapt(WebhookRequest.of(headers, body));
        Assert.assertEquals("generic", event.getSource());
        Assert.assertEquals("ci.failed", event.getType());
        Assert.assertEquals("ci-evt-1", event.getIdempotencyKey());
        Assert.assertNull(event.getSubjectSessionId());
        Assert.assertEquals(InboundEvent.TRUST_UNTRUSTED_EXTERNAL, event.getTrustLevel());

        headers.put("X-Cute-Nonce", UUID.randomUUID().toString());
        try {
            adapter.adapt(WebhookRequest.of(headers, body));
            Assert.fail("expected 401");
        } catch (WebhookException e) {
            Assert.assertEquals(401, e.statusCode());
        }
    }
}
