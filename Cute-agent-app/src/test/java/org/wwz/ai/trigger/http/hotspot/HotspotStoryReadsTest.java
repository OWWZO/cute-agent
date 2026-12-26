package org.wwz.ai.trigger.http.hotspot;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.HeatPoint;
import org.wwz.ai.api.hotspot.site.HotspotSiteDtos.StoryDetail;
import org.wwz.ai.application.hotspot.publication.HotspotStoryQueryService;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.PublicItem;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.SourceClock;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryDigestSnapshot;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StoryHeatRow;
import org.wwz.ai.domain.hotspot.publication.HotspotPublicQueryRepository.StorySignalRow;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

public class HotspotStoryReadsTest {

    private PublicOutletTestFixture fixture;
    private HotspotStoryQueryService service;

    @Before
    public void setUp() {
        fixture = new PublicOutletTestFixture();
        service = new HotspotStoryQueryService(fixture, fixture.properties(),
                HotspotTopicCatalog.empty());
    }

    @Test
    public void digestRequiresSavedSnapshotAndMatchingInputs() {
        Instant now = Instant.now();
        PublicItem first = fixture.item("item-1", "标题一", true, "public", now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "标题二", true, "public", now.minus(Duration.ofHours(2)));
        Story story = fixture.addStory("story-1", "事件", List.of(first, second), "AI 综述");
        StoryDigestSnapshot snapshot = fixture.storyDigests.get(story.getId());

        Assert.assertEquals("AI 综述", service.detail("story-1").digest());

        fixture.storyDigests.remove(story.getId());
        Assert.assertNull(service.detail("story-1").digest());

        fixture.storyDigests.put(story.getId(), new StoryDigestSnapshot(
                snapshot.version(), snapshot.digest(), snapshot.articleIds(), "stale-inputs"));
        Assert.assertNull(service.detail("story-1").digest());

        fixture.storyDigests.put(story.getId(), snapshot);
        fixture.items.removeIf(item -> "item-2".equals(item.getArticleId()));
        Assert.assertNull(service.detail("story-1").digest());
    }

    @Test
    public void heatSeriesExcludesLateSourcesAndRecomputes() {
        Instant now = Instant.now();
        Instant hour = now.truncatedTo(ChronoUnit.HOURS);
        PublicItem first = fixture.item("item-1", "标题一", true, "public", now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "标题二", true, "public", now.minus(Duration.ofHours(2)));
        Story story = fixture.addStory("story-1", "事件", List.of(first, second), "AI 综述");

        fixture.storyHeatHours.put(story.getId(), List.of(
                new StoryHeatRow(hour.minus(Duration.ofHours(2)), 0d, 0),
                new StoryHeatRow(hour.minus(Duration.ofHours(1)), 0d, 0)));
        fixture.storySignals.put(story.getId(), List.of(
                new StorySignalRow("source:a", "editorial", "source-a",
                        hour.minus(Duration.ofHours(2)), now.minus(Duration.ofDays(10))),
                new StorySignalRow("source:b", "editorial", "source-b",
                        hour.minus(Duration.ofHours(2)), now.minus(Duration.ofHours(1)))));

        List<HeatPoint> heat = service.detail("story-1").heat();

        Assert.assertEquals(2, heat.size());
        Assert.assertEquals(10.0d, heat.get(0).heat(), 0.001d);
        Assert.assertEquals(1, heat.get(0).participants());
        Assert.assertEquals(9.7d, heat.get(1).heat(), 0.001d);
        Assert.assertEquals(1, heat.get(1).participants());
    }

    @Test
    public void observationCompleteReflectsSourceClockLag() {
        Instant now = Instant.now();
        PublicItem first = fixture.item("item-1", "标题一", true, "public", now.minus(Duration.ofHours(1)));
        PublicItem second = fixture.item("item-2", "标题二", true, "public", now.minus(Duration.ofHours(2)));
        Story story = fixture.addStory("story-1", "事件", List.of(first, second), "AI 综述");
        fixture.storySignals.put(story.getId(), List.of(
                new StorySignalRow("source:source-1", "editorial", "source-1",
                        now.minus(Duration.ofHours(1)), now.minus(Duration.ofDays(10)))));
        fixture.sourceClocks.add(new SourceClock("source-1", now.minus(Duration.ofHours(3)), 30));

        StoryDetail lagging = service.detail("story-1");
        Assert.assertFalse(lagging.whyHot().observationComplete());

        fixture.sourceClocks.clear();
        fixture.sourceClocks.add(new SourceClock("source-1", now, 30));
        StoryDetail current = service.detail("story-1");
        Assert.assertTrue(current.whyHot().observationComplete());
    }
}
