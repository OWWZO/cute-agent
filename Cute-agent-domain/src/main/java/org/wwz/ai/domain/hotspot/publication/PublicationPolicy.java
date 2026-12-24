package org.wwz.ai.domain.hotspot.publication;

import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;

/**
 * 唯一公开读取规则：所有公开出口都必须调用这里，不允许各自拼可见性条件。
 */
public final class PublicationPolicy {

    private PublicationPolicy() {
    }

    public static Visibility effectiveVisibility(Publication publication, EditorialOverride override) {
        if (override != null && override.getVisibility() != null) {
            return override.getVisibility();
        }
        return publication.getVisibility();
    }

    public static boolean isWithdrawn(Publication publication, EditorialOverride override) {
        return effectiveVisibility(publication, override) == Visibility.WITHDRAWN;
    }

    public static boolean isPubliclyVisible(Publication publication, EditorialOverride override, Instant now) {
        Visibility visibility = effectiveVisibility(publication, override);
        if (visibility == Visibility.WITHDRAWN || !publication.isEligible()) {
            return false;
        }
        return publication.getVisibleAfter() == null || !publication.getVisibleAfter().isAfter(now);
    }

    public static boolean isPubliclyVisible(Publication publication, Instant now) {
        return isPubliclyVisible(publication, null, now);
    }

    public static boolean isSelectedSeat(Publication publication, EditorialOverride override) {
        return isPubliclyVisible(publication, override, Instant.now())
                && publication.isSelected()
                && publication.isSeat();
    }

    public static boolean canShowFullBody(Publication publication, Source source, EditorialOverride override) {
        return effectiveVisibility(publication, override) == Visibility.PUBLIC
                && isPubliclyVisible(publication, override, Instant.now())
                && publication.getBodyMode() == BodyMode.FULL
                && !publication.isSuppressOriginal()
                && source != null
                && source.isSiteFulltext();
    }

    public static boolean canSyndicate(Publication publication) {
        return publication.getVisibility() == Visibility.PUBLIC
                && publication.isEligible()
                && publication.isSyndicate()
                && publication.getBodyMode() == BodyMode.FULL
                && !publication.isSuppressOriginal();
    }

    public static boolean countsAsStoryEvidence(FactRole role) {
        return role == FactRole.PRIMARY || role == FactRole.REPORT;
    }

    public static void validateInvariants(Publication publication) {
        if (publication.isSuppressOriginal()
                && (publication.getBodyMode() != BodyMode.SUMMARY || publication.isSyndicate())) {
            throw new IllegalArgumentException(
                    "suppress_original=1 requires body_mode='summary' and syndicate=0");
        }
        if (publication.getVisibility() == Visibility.WITHDRAWN && publication.isEligible()) {
            throw new IllegalArgumentException("withdrawn publication cannot be eligible");
        }
    }
}
