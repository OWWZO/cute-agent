package org.wwz.ai.domain.agent.ledger.model;

import org.apache.commons.lang3.StringUtils;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.Base64;

/**
 * 已结束子 Agent 目录的 keyset 游标：{@code (endedAt, childSessionId)}。
 */
public final class SubagentDirectoryCursor {

    private final LocalDateTime endedAt;
    private final String childSessionId;

    private SubagentDirectoryCursor(LocalDateTime endedAt, String childSessionId) {
        this.endedAt = endedAt;
        this.childSessionId = childSessionId;
    }

    public static SubagentDirectoryCursor of(LocalDateTime endedAt, String childSessionId) {
        if (endedAt == null || StringUtils.isBlank(childSessionId)) {
            return null;
        }
        return new SubagentDirectoryCursor(endedAt, childSessionId.trim());
    }

    public static SubagentDirectoryCursor decode(String encoded) {
        if (StringUtils.isBlank(encoded)) {
            return null;
        }
        try {
            String raw = new String(
                    Base64.getUrlDecoder().decode(encoded.trim()),
                    StandardCharsets.UTF_8);
            int separator = raw.indexOf('\n');
            if (separator <= 0 || separator >= raw.length() - 1) {
                throw new IllegalArgumentException("missing cursor fields");
            }
            LocalDateTime endedAt = LocalDateTime.parse(raw.substring(0, separator));
            String childSessionId = raw.substring(separator + 1).trim();
            if (childSessionId.isEmpty()) {
                throw new IllegalArgumentException("missing childSessionId");
            }
            return new SubagentDirectoryCursor(endedAt, childSessionId);
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("子 Agent 目录游标无效", e);
        }
    }

    public String encode() {
        String raw = endedAt + "\n" + childSessionId;
        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    public LocalDateTime getEndedAt() {
        return endedAt;
    }

    public String getChildSessionId() {
        return childSessionId;
    }
}
