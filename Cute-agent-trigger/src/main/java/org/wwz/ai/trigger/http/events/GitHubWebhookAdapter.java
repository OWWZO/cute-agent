package org.wwz.ai.trigger.http.events;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.events.InboundEvent;
import org.wwz.ai.trigger.config.EventGatewayProperties;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;

/**
 * GitHub WebHook 适配器：校验 X-Hub-Signature-256，按事件类型提取白名单字段。
 */
@Component
public class GitHubWebhookAdapter implements ExternalEventAdapter {

    /** 与 ai_agent_external_event.summary 的 VARCHAR(1024) 对齐。 */
    private static final int MAX_SUMMARY_CHARS = 1024;

    private final EventGatewayProperties properties;

    public GitHubWebhookAdapter(EventGatewayProperties properties) {
        this.properties = properties;
    }

    @Override
    public String source() {
        return InboundEvent.SOURCE_GITHUB;
    }

    @Override
    public InboundEvent adapt(WebhookRequest request) {
        String secret = properties.getGithubSecret();
        if (StringUtils.isBlank(secret)) {
            throw new WebhookException(401, "github webhook secret is not configured");
        }
        verifySignature(request, secret);
        String eventName = StringUtils.trimToNull(request.header("x-github-event"));
        if (eventName == null) {
            throw new WebhookException(400, "missing X-GitHub-Event header");
        }
        JSONObject body;
        try {
            body = JSON.parseObject(request.rawBody());
        } catch (Exception e) {
            throw new WebhookException(400, "invalid JSON body");
        }
        if (body == null) {
            throw new WebhookException(400, "empty JSON body");
        }
        String delivery = StringUtils.trimToNull(request.header("x-github-delivery"));
        if (delivery == null) {
            delivery = InternalEventSecurity.hmacSha256Hex(secret, request.rawBody()).substring(0, 32);
        }
        String repo = StringUtils.defaultString(body.getJSONObject("repository") == null
                ? null : body.getJSONObject("repository").getString("full_name"));
        String sender = body.getJSONObject("sender") == null
                ? null : body.getJSONObject("sender").getString("login");

        JSONObject payload = new JSONObject();
        payload.put("repo", repo);
        payload.put("sender", sender);
        String summary;
        switch (eventName) {
            case "push" -> {
                String ref = body.getString("ref");
                String branch = ref == null ? null : ref.replaceFirst("^refs/heads/", "");
                String message = null;
                JSONArray commits = body.getJSONArray("commits");
                if (commits != null && !commits.isEmpty()) {
                    message = commits.getJSONObject(0).getString("message");
                } else if (body.getJSONObject("head_commit") != null) {
                    message = body.getJSONObject("head_commit").getString("message");
                }
                payload.put("branch", branch);
                payload.put("ref", ref);
                payload.put("before", body.getString("before"));
                payload.put("after", body.getString("after"));
                payload.put("message", message);
                payload.put("url", body.getString("compare"));
                payload.put("pusher", body.getJSONObject("pusher") == null
                        ? null : body.getJSONObject("pusher").getString("name"));
                summary = joined("[GitHub] ", repo, " push by ", payload.getString("pusher"),
                        " to ", branch, ": ", message);
            }
            case "pull_request" -> {
                JSONObject pr = body.getJSONObject("pull_request");
                payload.put("action", body.getString("action"));
                payload.put("number", pr == null ? null : pr.getInteger("number"));
                payload.put("title", pr == null ? null : pr.getString("title"));
                payload.put("url", pr == null ? null : pr.getString("html_url"));
                payload.put("state", pr == null ? null : pr.getString("state"));
                summary = joined("[GitHub] ", repo, " PR #", payload.get("number"),
                        " ", payload.getString("action"), ": ", payload.getString("title"));
            }
            case "issues" -> {
                JSONObject issue = body.getJSONObject("issue");
                payload.put("action", body.getString("action"));
                payload.put("number", issue == null ? null : issue.getInteger("number"));
                payload.put("title", issue == null ? null : issue.getString("title"));
                payload.put("url", issue == null ? null : issue.getString("html_url"));
                payload.put("state", issue == null ? null : issue.getString("state"));
                summary = joined("[GitHub] ", repo, " issue #", payload.get("number"),
                        " ", payload.getString("action"), ": ", payload.getString("title"));
            }
            case "workflow_run" -> {
                JSONObject run = body.getJSONObject("workflow_run");
                payload.put("action", body.getString("action"));
                payload.put("workflow", run == null ? null : run.getString("name"));
                payload.put("conclusion", run == null ? null : run.getString("conclusion"));
                payload.put("url", run == null ? null : run.getString("html_url"));
                payload.put("branch", run == null ? null : run.getString("head_branch"));
                summary = joined("[GitHub] ", repo, " workflow ", payload.getString("workflow"),
                        " ", payload.getString("conclusion"));
            }
            default -> {
                payload.put("action", body.getString("action"));
                summary = "[GitHub] " + repo + " event " + eventName;
            }
        }
        return InboundEvent.builder()
                .eventId("github-" + delivery)
                .idempotencyKey("github:" + delivery)
                .source(InboundEvent.SOURCE_GITHUB)
                .type("github." + eventName)
                .occurredAtMs(System.currentTimeMillis())
                .summary(boundedSummary(summary))
                .payloadJson(payload.toJSONString())
                .trustLevel(InboundEvent.TRUST_UNTRUSTED_EXTERNAL)
                .deliveryMode(InboundEvent.DELIVERY_INBOX_ONLY)
                .build();
    }

    private void verifySignature(WebhookRequest request, String secret) {
        String signature = request.header("x-hub-signature-256");
        if (StringUtils.isBlank(signature) || !signature.toLowerCase(Locale.ROOT).startsWith("sha256=")) {
            throw new WebhookException(401, "missing or invalid X-Hub-Signature-256");
        }
        String expected = "sha256=" + InternalEventSecurity.hmacSha256Hex(secret, request.rawBody());
        boolean matched = MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.trim().toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        if (!matched) {
            throw new WebhookException(401, "github webhook signature mismatch");
        }
    }

    private static String joined(Object... parts) {
        StringBuilder sb = new StringBuilder();
        for (Object part : parts) {
            if (part != null) {
                sb.append(part);
            }
        }
        return sb.toString();
    }

    private static String boundedSummary(String summary) {
        if (summary == null || summary.length() <= MAX_SUMMARY_CHARS) {
            return summary;
        }
        return summary.substring(0, MAX_SUMMARY_CHARS - 1) + "…";
    }
}
