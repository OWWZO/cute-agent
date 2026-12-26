package org.wwz.ai.domain.hotspot.publication;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.hotspot.model.EditorialOverride;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.types.hotspot.enums.BodyMode;
import org.wwz.ai.types.hotspot.enums.FactRole;
import org.wwz.ai.types.hotspot.enums.Visibility;

import java.time.Instant;

public class PublicationPolicyTest {

    @Test
    public void publicVisibilityRequiresEligibilityAndVisibleTime() {
        Instant now = Instant.parse("2026-12-23T00:00:00Z");
        Assert.assertTrue(PublicationPolicy.isPubliclyVisible(publication().build(), now));
        Assert.assertFalse(PublicationPolicy.isPubliclyVisible(publication().eligible(false).build(), now));
        Assert.assertFalse(PublicationPolicy.isPubliclyVisible(
                publication().visibleAfter(now.plusSeconds(1)).build(), now));
        Assert.assertTrue(PublicationPolicy.isPubliclyVisible(
                publication().visibleAfter(now).build(), now));
    }

    @Test
    public void editorialOverrideWinsOverPublicationVisibility() {
        Publication publication = publication().build();
        EditorialOverride withdrawn = EditorialOverride.builder()
                .articleId("article-1")
                .visibility(Visibility.WITHDRAWN)
                .build();

        Assert.assertEquals(Visibility.WITHDRAWN, PublicationPolicy.effectiveVisibility(publication, withdrawn));
        Assert.assertTrue(PublicationPolicy.isWithdrawn(publication, withdrawn));
        Assert.assertFalse(PublicationPolicy.isPubliclyVisible(
                publication, withdrawn, Instant.parse("2026-12-23T00:00:00Z")));
    }

    @Test
    public void fullBodyRequiresSiteFulltextAndNoSuppression() {
        Publication publication = publication().build();
        Source fulltextSource = Source.builder().id("source-1").siteFulltext(true).build();
        Source summarySource = Source.builder().id("source-2").siteFulltext(false).build();

        Assert.assertTrue(PublicationPolicy.canShowFullBody(publication, fulltextSource, null));
        Assert.assertFalse(PublicationPolicy.canShowFullBody(publication, summarySource, null));
        Assert.assertFalse(PublicationPolicy.canShowFullBody(
                publication().suppressOriginal(true).build(), fulltextSource, null));
    }

    @Test
    public void syndicationRequiresFullBodyAndNoSuppression() {
        Assert.assertTrue(PublicationPolicy.canSyndicate(publication().build()));
        Assert.assertFalse(PublicationPolicy.canSyndicate(publication().suppressOriginal(true).build()));
        Assert.assertFalse(PublicationPolicy.canSyndicate(publication().bodyMode(BodyMode.SUMMARY).build()));
        Assert.assertFalse(PublicationPolicy.canSyndicate(publication().eligible(false).build()));
    }

    @Test
    public void invariantsRejectInvalidSuppressionAndAllowWithdrawnEligible() {
        assertInvalid(publication().suppressOriginal(true).build());
        PublicationPolicy.validateInvariants(
                publication().visibility(Visibility.WITHDRAWN).eligible(true).build());
    }

    @Test
    public void onlyPrimaryAndReportCountAsStoryEvidence() {
        Assert.assertTrue(PublicationPolicy.countsAsStoryEvidence(FactRole.PRIMARY));
        Assert.assertTrue(PublicationPolicy.countsAsStoryEvidence(FactRole.REPORT));
        Assert.assertFalse(PublicationPolicy.countsAsStoryEvidence(FactRole.MENTION));
    }

    private static Publication.PublicationBuilder publication() {
        return Publication.builder()
                .articleId("article-1")
                .visibility(Visibility.PUBLIC)
                .eligible(true)
                .selected(true)
                .seat(true)
                .bodyMode(BodyMode.FULL)
                .suppressOriginal(false)
                .syndicate(true);
    }

    private static void assertInvalid(Publication publication) {
        try {
            PublicationPolicy.validateInvariants(publication);
            Assert.fail("expected invariant violation");
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
