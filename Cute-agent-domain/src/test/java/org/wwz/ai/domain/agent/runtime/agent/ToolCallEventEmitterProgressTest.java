package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent;

public class ToolCallEventEmitterProgressTest {

    @Test
    public void progressMustMatchTheOwningToolCallId() {
        ToolCall command = ToolCall.builder().id("call-a").build();

        Assert.assertTrue(ToolCallEventEmitter.matchesToolCallId(command, progress("call-a")));
        Assert.assertFalse(ToolCallEventEmitter.matchesToolCallId(command, progress("call-b")));
        Assert.assertFalse(ToolCallEventEmitter.matchesToolCallId(command, progress(null)));
    }

    @Test
    public void blankCommandIdNeverAcceptsProgress() {
        Assert.assertFalse(ToolCallEventEmitter.matchesToolCallId(
                ToolCall.builder().id("").build(), progress("call-a")));
    }

    @Test
    public void itemIdTakesPriorityOverToolCallId() {
        ToolCall command = ToolCall.builder().id("call-a").itemId("item-a").build();

        Assert.assertTrue(ToolCallEventEmitter.matchesToolCallId(command,
                new McpProgressEvent("mcp", "call-b", "token", "working", 1d, 2d, null, "item-a")));
        Assert.assertFalse(ToolCallEventEmitter.matchesToolCallId(command,
                new McpProgressEvent("mcp", "call-a", "token", "working", 1d, 2d, null, "item-b")));
    }

    private static McpProgressEvent progress(String toolCallId) {
        return new McpProgressEvent(
                "mcp", toolCallId, "token", "working", 1d, 2d, null);
    }
}
