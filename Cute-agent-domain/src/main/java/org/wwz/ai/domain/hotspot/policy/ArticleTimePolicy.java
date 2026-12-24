package org.wwz.ai.domain.hotspot.policy;

import java.time.Duration;
import java.time.Instant;

/**
 * 旧文 48 小时、回填和不可信发布时间规则。
 */
public final class ArticleTimePolicy {

    public static final Duration OLD_ARTICLE_THRESHOLD = Duration.ofHours(48);
    public static final Duration FUTURE_CLAIM_TOLERANCE = Duration.ofHours(1);

    private ArticleTimePolicy() {
    }

    public static boolean isBackfill(Instant publishedAt, Instant discoveredAt) {
        if (publishedAt == null || discoveredAt == null) {
            return false;
        }
        return Duration.between(publishedAt, discoveredAt).compareTo(OLD_ARTICLE_THRESHOLD) > 0;
    }

    public static Instant trustedPublishedAt(Instant publishedAtClaim, Instant now) {
        if (publishedAtClaim == null) {
            return null;
        }
        if (publishedAtClaim.isAfter(now.plus(FUTURE_CLAIM_TOLERANCE))) {
            return null;
        }
        return publishedAtClaim;
    }

    public static Instant timelineAt(Instant publishedAt, Instant discoveredAt, boolean backfill) {
        if (backfill && publishedAt != null) {
            return publishedAt;
        }
        return discoveredAt;
    }
}
