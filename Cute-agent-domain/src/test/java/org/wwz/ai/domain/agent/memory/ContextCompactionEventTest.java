package org.wwz.ai.domain.agent.memory;

import org.junit.Assert;
import org.junit.Test;

/**
 * 检查点只记摘要与被替代范围，不保存压缩前后正文副本。
 */
public class ContextCompactionEventTest {

    @Test
    public void checkpointCarriesSummaryAndReplacedRangeOnly() {
        ContextCompactionEvent event = ContextCompactionEvent.builder()
                .compactionId("c-1")
                .sessionId("s-1")
                .status(ContextCompactionEvent.STATUS_COMPLETED)
                .summaryText("摘要：决定用方案A")
                .replacedFirstSeq(2L)
                .replacedLastSeq(9L)
                .firstKeptSeq(10L)
                .tokensBefore(1200)
                .tokensAfter(300)
                .build();

        Assert.assertEquals("completed", event.getStatus());
        Assert.assertEquals(Long.valueOf(2L), event.getReplacedFirstSeq());
        Assert.assertEquals(Long.valueOf(9L), event.getReplacedLastSeq());
        Assert.assertEquals(Long.valueOf(10L), event.getFirstKeptSeq());
        Assert.assertTrue(event.getTokensBefore() > event.getTokensAfter());
    }
}
