package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.Map;

public class ToolExecutionPipelineSubAgentIdentityTest {

    @Test
    public void structuredObservationPromotesChildIdentityOntoOutcome() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("childSessionId", "sub_agent-1");
        data.put("childRequestId", "child-req-1");

        ToolExecutionOutcome outcome = ToolExecutionPipeline.attachSubAgentIdentity(
                ToolExecutionOutcome.success("", ModelContent.text(""), null),
                ToolResultPayload.fromData(data));

        Assert.assertEquals("sub_agent-1", outcome.getChildSessionId());
        Assert.assertEquals("child-req-1", outcome.getChildRequestId());
    }

    @Test
    public void ordinaryToolResultKeepsIdentityEmpty() {
        ToolExecutionOutcome outcome = ToolExecutionPipeline.attachSubAgentIdentity(
                ToolExecutionOutcome.success("ok", ModelContent.text("ok"), null),
                ToolResultPayload.fromData(Map.of("tool", "workspace_read")));

        Assert.assertNull(outcome.getChildSessionId());
        Assert.assertNull(outcome.getChildRequestId());
    }
}
