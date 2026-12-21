package org.wwz.ai.test.domain.tool.mcp;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolNameRegistry;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolNamePolicy;

import java.util.List;

/**
 * 片段内不能残留 "__"，否则 (server=a__b, tool=c) 与 (server=a, tool=b__c) 会解析成同一个 FQ 名。
 */
public class McpToolNamePolicySegmentTest {

    @Test
    public void underscoreRunsAreCollapsed() {
        Assert.assertEquals("a_b", McpToolNamePolicy.normalizeSegment("a__b"));
        Assert.assertEquals("a_b_c", McpToolNamePolicy.normalizeSegment("a___b__c"));
    }

    @Test
    public void ambiguousPairsProduceDistinctQualifiedNames() {
        String left = McpToolNamePolicy.buildQualifiedName("a__b", "c");
        String right = McpToolNamePolicy.buildQualifiedName("a", "b__c");

        Assert.assertNotEquals(left, right);
        Assert.assertEquals("a_b", McpToolNamePolicy.parseServerKey(left));
        Assert.assertEquals("a", McpToolNamePolicy.parseServerKey(right));
    }

    @Test
    public void safeNamesAreUnchanged() {
        Assert.assertEquals("server-1", McpToolNamePolicy.normalizeSegment("server-1"));
        Assert.assertEquals("mcp__server-1__read_file",
                McpToolNamePolicy.buildQualifiedName("server-1", "read_file"));
    }

    /**
     * 纯中文服务名替换后只剩 "_"，会和 FQ 名的 "__" 分隔符粘连，
     * 必须回退成稳定的 ASCII 片段，且首尾不能留下下划线。
     */
    @Test
    public void nonAsciiSegmentFallsBackToStableAscii() {
        String server = McpToolNamePolicy.normalizeSegment("高德地图");
        Assert.assertFalse(server.startsWith("_"));
        Assert.assertFalse(server.endsWith("_"));
        Assert.assertEquals(server, McpToolNamePolicy.normalizeSegment("高德地图"));
        Assert.assertTrue(server.matches("s[0-9a-f]{12}"));
        Assert.assertNotEquals(server, McpToolNamePolicy.normalizeSegment("百度地图"));

        String qualified = McpToolNamePolicy.buildQualifiedName("高德地图", "maps_weather");
        Assert.assertEquals(server, McpToolNamePolicy.parseServerKey(qualified));
        Assert.assertTrue(McpToolNamePolicy.isQualifiedName(qualified));
    }

    @Test
    public void longNamesWithSamePrefixStayDistinctAndWithinLimit() {
        String prefix = "same_prefix_".repeat(8);
        String first = McpToolNamePolicy.normalizeSegment(prefix + "alpha");
        String second = McpToolNamePolicy.normalizeSegment(prefix + "beta");

        Assert.assertNotEquals(first, second);
        Assert.assertTrue(first.length() <= 64);
        Assert.assertTrue(second.length() <= 64);
        Assert.assertFalse(first.endsWith("_"));
        Assert.assertFalse(second.endsWith("_"));
        Assert.assertTrue(first.matches(".+-[0-9a-f]{8}"));
    }

    @Test
    public void registryGivesCollidingToolsDistinctNames() {
        McpToolNameRegistry registry = new McpToolNameRegistry();
        // 同一 server 下两个不同原始名归一化后都是 a_b，必须拿到不同的模型可见名。
        List<McpToolInfo> resolved = registry.replaceMcp("mcp-1", List.of(
                McpToolInfo.builder().mcpId("mcp-1").name("ignored")
                        .serverKey("demo").originalName("a__b").build(),
                McpToolInfo.builder().mcpId("mcp-1").name("ignored")
                        .serverKey("demo").originalName("a_b").build()));

        String left = resolved.get(0).getName();
        String right = resolved.get(1).getName();
        Assert.assertNotEquals(left, right);
        Assert.assertEquals("mcp__demo__a_b", left);
        Assert.assertEquals("a__b", resolved.get(0).getOriginalName());
        Assert.assertEquals("a_b", resolved.get(1).getOriginalName());
        Assert.assertEquals(left, registry.register("mcp-1", "demo", "a__b"));
        Assert.assertEquals(2, registry.snapshot().size());
    }
}
