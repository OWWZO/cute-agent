package org.wwz.ai.hotspot;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.hotspot.events.HotspotDigestGate;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Story;
import org.wwz.ai.domain.hotspot.reports.HotspotReportItem;
import org.wwz.ai.types.hotspot.enums.FactRole;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public class HotspotDigestGateTest {

    @Test
    public void correctedExistingDigestRewritesImmediately() {
        Fixture f = new Fixture();
        f.story = Story.builder().id(7L).title("事件").digest("旧综述").build();

        HotspotDigestGate.Decision decision = f.gate.evaluate(7L, true, Instant.now());

        Assert.assertTrue(decision.enqueue());
        Assert.assertEquals(0, decision.delaySeconds());
        Assert.assertEquals("corrected", decision.reason());
    }

    @Test
    public void correctedFirstMultiSourceDoesNotDebounce() {
        Fixture f = new Fixture();
        f.story = Story.builder().id(7L).title("事件").build();

        HotspotDigestGate.Decision decision = f.gate.evaluate(7L, true, Instant.now());

        Assert.assertTrue(decision.enqueue());
        Assert.assertEquals(0, decision.delaySeconds());
        Assert.assertEquals("first-multi-source", decision.reason());
    }

    @Test
    public void ordinaryFirstMultiSourceStillDebounces() {
        Fixture f = new Fixture();
        f.story = Story.builder().id(7L).title("事件").build();

        HotspotDigestGate.Decision decision = f.gate.evaluate(7L, Instant.now());

        Assert.assertTrue(decision.enqueue());
        Assert.assertEquals(HotspotDigestGate.DEBOUNCE_SECONDS, decision.delaySeconds());
        Assert.assertEquals("first-multi-source", decision.reason());
    }

    private static final class Fixture {
        private final HotspotEventRepository events = mock(HotspotEventRepository.class);
        private final HotspotJobQueuePort queue = mock(HotspotJobQueuePort.class);
        private final HotspotDigestGate gate = new HotspotDigestGate(events, queue);
        private Story story;

        private Fixture() {
            when(events.findStoryById(7L)).thenAnswer(inv -> Optional.ofNullable(story));
            when(events.listStoryReports(7L)).thenReturn(List.of(
                    HotspotReportItem.builder().articleId("a-1").sourceId("s-1")
                            .factRole(FactRole.REPORT).build(),
                    HotspotReportItem.builder().articleId("a-2").sourceId("s-2")
                            .factRole(FactRole.REPORT).build()));
        }
    }
}
