package org.wwz.ai.domain.agent.ledger.timeline;

import org.junit.Assert;
import org.junit.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class StreamPayloadResolverTest {

    @Test
    public void resolvedViewReadsFlatFields() {
        Map<String, Object> outer = new LinkedHashMap<>();
        outer.put("messageType", "tool_call");
        outer.put("toolName", "Inner");
        outer.put("toolCallId", "call-1");

        StreamPayloadResolver.Resolved resolved = StreamPayloadResolver.resolve(outer);

        Assert.assertEquals("Inner", resolved.flattened().get("toolName"));
        Assert.assertEquals("call-1", resolved.flattened().get("toolCallId"));
        Assert.assertEquals("tool_call", resolved.logicalType());
    }

    @Test
    public void toolResultMapIsReadableAsItsOwnLayer() {
        Map<String, Object> toolResult = new LinkedHashMap<>();
        toolResult.put("toolName", "Bash");
        toolResult.put("toolCallId", "call-2");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("messageType", "tool_result");
        payload.put("toolResult", toolResult);
        Map<String, Object> eventData = new LinkedHashMap<>(payload);

        StreamPayloadResolver.Resolved resolved = StreamPayloadResolver.resolve(eventData);

        Assert.assertEquals("Bash", resolved.text("toolName"));
        Assert.assertEquals("call-2", resolved.text("toolCallId"));
    }

    @Test
    public void stageReadsExplicitStageWithoutToolResultLayers() {
        Map<String, Object> nested = new LinkedHashMap<>();
        nested.put("messageType", "search");
        nested.put("searchResult", Map.of("query", List.of("新能源汽车")));

        Map<String, Object> eventData = new LinkedHashMap<>();
        eventData.put("messageType", "deep_search");
        eventData.put("toolName", "deep_search");
        eventData.put("stage", nested);
        eventData.put("toolResult", Map.of("messageType", "tool_result", "toolName", "Bash"));

        Map<String, Object> stage = StreamPayloadResolver.stage(eventData);

        Assert.assertEquals("search", stage.get("messageType"));
        Assert.assertEquals("deep_search", stage.get("toolName"));
        Assert.assertEquals(Map.of("query", List.of("新能源汽车")), stage.get("searchResult"));
        Assert.assertFalse(stage.containsKey("resultMap"));
    }
}
