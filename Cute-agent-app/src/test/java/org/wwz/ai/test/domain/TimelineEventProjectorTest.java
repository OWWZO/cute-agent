package org.wwz.ai.test.domain;

import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineEventProjector;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItem;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * spec 034 第 5 批：timeline 由 runtime_events 投影重建的折叠语义。
 */
public class TimelineEventProjectorTest {

    private static TimelineItem event(long seq, String runId, String itemId,
                                      String phase, String status, long orderKey) {
        return TimelineItem.builder()
                .id(seq)
                .sessionId("s1")
                .runId(runId)
                .itemId(itemId)
                .kind("TOOL_CALL")
                .phase(phase)
                .status(status)
                .orderKey(orderKey)
                .subOrder(0)
                .updatedSeq(seq)
                .sourceType("TOOL")
                .deleted(0)
                .build();
    }

    @Test
    public void foldRebuildsLatestStateWithTerminalStickiness() {
        List<TimelineItem> folded = TimelineEventProjector.fold(List.of(
                event(1, "r1", "tool:a", "INTERMEDIATE", "RUNNING", 10),
                event(2, "r1", "tool:a", "SUMMARY", "COMPLETED", 10),
                event(3, "r1", "tool:a", "INTERMEDIATE", "RUNNING", 99)));

        assertEquals(1, folded.size());
        assertEquals("COMPLETED", folded.get(0).getStatus());
        assertEquals(Long.valueOf(10L), folded.get(0).getOrderKey());
    }

    @Test
    public void finalPhaseIsSticky() {
        List<TimelineItem> folded = TimelineEventProjector.fold(List.of(
                event(1, "r1", "llm:1", "FINAL", "COMPLETED", 5),
                event(2, "r1", "llm:1", "SUMMARY", "COMPLETED", 5)));

        assertEquals("FINAL", folded.get(0).getPhase());
    }

    @Test
    public void tombstoneRemovesWholeRun() {
        TimelineItem tombstone = TimelineItem.builder()
                .id(9L)
                .sessionId("s1")
                .runId("r1")
                .kind(TimelineEventProjector.DELETED_KIND)
                .updatedSeq(9L)
                .build();
        List<TimelineItem> folded = TimelineEventProjector.fold(List.of(
                event(1, "r1", "tool:a", "INTERMEDIATE", "COMPLETED", 10),
                event(2, "r2", "tool:b", "INTERMEDIATE", "COMPLETED", 20),
                tombstone));

        assertEquals(1, folded.size());
        assertEquals("r2", folded.get(0).getRunId());
    }

    @Test
    public void orderingByRunThenOrderKeyWithZeroLast() {
        List<TimelineItem> folded = TimelineEventProjector.fold(List.of(
                event(1, "r1", "tool:zero", "INTERMEDIATE", "RUNNING", 0),
                event(2, "r1", "tool:b", "INTERMEDIATE", "RUNNING", 20),
                event(3, "r1", "tool:a", "INTERMEDIATE", "RUNNING", 10)));

        assertEquals(List.of("tool:a", "tool:b", "tool:zero"),
                folded.stream().map(TimelineItem::getItemId).toList());
    }

    @Test
    public void emptyEventsFoldToEmpty() {
        assertTrue(TimelineEventProjector.fold(List.of()).isEmpty());
        assertTrue(TimelineEventProjector.fold(null).isEmpty());
    }
}
