package org.wwz.ai.application.agent.stream;

import org.junit.Assert;
import org.junit.Test;

import java.util.HashMap;
import java.util.Map;

public class AgentStreamProjectionPruneKeyTest {

    @Test
    public void resolvesDeepSearchToolCallIdFromEventData() {
        Map<String, Object> eventData = new HashMap<>();
        eventData.put("messageType", "deep_search");
        eventData.put("toolCallId", "call-deep");

        Assert.assertEquals(
                "tool:call-deep",
                AgentStreamProjection.resolvePruneGroupKey(eventData)
        );
    }
}
