package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class ToolExecutionPipelineMcpCooldownTest {

    @Test
    public void marksCooldownTextAsFailedAndPreservesRetryDetail() {
        String message = "MCP_COOLDOWN: MCP service filesystem is cooling down; retry after 2026-11-22T12:01:00Z";

        ToolResultPayload payload = ToolExecutionPipeline.normalizeToolResultPayload(null, "mcp__filesystem__write_file", message);

        assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        assertEquals(message, payload.getErrorMsg());
    }
}
