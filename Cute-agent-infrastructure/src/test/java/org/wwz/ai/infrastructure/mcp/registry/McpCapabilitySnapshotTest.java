package org.wwz.ai.infrastructure.mcp.registry;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;

import java.util.LinkedHashSet;
import java.util.Set;

public class McpCapabilitySnapshotTest {

    @Test
    public void missingRequiredCapabilityKeepsServiceInactive() {
        McpCapabilitySnapshot snapshot = new McpCapabilitySnapshot(
                "filesystem",
                "2026-07-28",
                Set.of(McpCapability.TOOLS),
                Set.of(McpCapability.RESOURCES));

        Assert.assertFalse(snapshot.active());
        Assert.assertEquals(Set.of(McpCapability.RESOURCES), snapshot.missingRequired());
    }

    @Test
    public void snapshotIsImmutableAndInFlightSafe() {
        Set<McpCapability> declared = new LinkedHashSet<>();
        declared.add(McpCapability.TOOLS);
        McpCapabilitySnapshot snapshot = new McpCapabilitySnapshot(
                "filesystem", "MODERN", declared, Set.of());

        declared.add(McpCapability.RESOURCES);

        Assert.assertTrue(snapshot.active());
        Assert.assertEquals(Set.of(McpCapability.TOOLS), snapshot.declared());
    }
}
