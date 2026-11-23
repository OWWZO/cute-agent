package org.wwz.ai.infrastructure.mcp.client;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpProgressEvent;

import java.util.ArrayList;
import java.util.List;

public class McpProgressRouterTest {

    @Test
    public void routesByTokenAndUnregisters() {
        McpProgressRouter router = new McpProgressRouter();
        List<McpProgressEvent> events = new ArrayList<>();
        McpProgressRouter.Registration first = router.register(
                "token-1", "mcp-1", "call-1", events::add);
        McpProgressRouter.Registration second = router.register(
                "token-2", "mcp-1", "call-2", events::add);

        router.onProgress("token-1", 3d, 10d, "working");
        Assert.assertEquals(1, events.size());
        Assert.assertEquals("call-1", events.get(0).toolCallId());
        Assert.assertEquals(30d, events.get(0).percent(), 0.001);

        router.onProgress("token-2", 8d, 10d, "working too");
        Assert.assertEquals(2, events.size());
        Assert.assertEquals("call-2", events.get(1).toolCallId());

        first.close();
        router.onProgress("token-1", 4d, 10d, "late");
        Assert.assertEquals(2, events.size());
        second.close();
    }

    @Test
    public void ignoresUnknownTokensAndListenerFailures() {
        McpProgressRouter router = new McpProgressRouter();
        router.onProgress("missing", 1d, 2d, "ignored");
        router.register("boom", "mcp", "call", event -> {
            throw new IllegalStateException("progress consumer failed");
        });
        router.onProgress("boom", 1d, 2d, "still safe");
    }
}
