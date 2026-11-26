package org.wwz.ai.infrastructure.mcp.registry;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.askuser.UserInputRequiredException;
import org.wwz.ai.infrastructure.mcp.client.McpClientRuntime;
import org.wwz.ai.infrastructure.mcp.client.McpClientScopeResolver;
import org.wwz.ai.infrastructure.mcp.model.McpServerDescriptor;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * MCP 的「需要用户补充输入」是控制流信号，不是失败：必须原样上抛且不能触发冷却。
 */
public class McpRegistryInputRequiredTest {

    @Test
    public void inputRequiredSignalPropagatesWithoutCooldown() throws Exception {
        McpRegistry registry = new McpRegistry();
        McpCooldownManager cooldownManager = new McpCooldownManager();
        UserInputRequiredException signal = new UserInputRequiredException(
                List.of(Map.of("question", "请补充仓库地址")), "call-1");

        io.modelcontextprotocol.modern.client.McpAsyncClient modernClient =
                Mockito.mock(io.modelcontextprotocol.modern.client.McpAsyncClient.class);
        Mockito.when(modernClient.tool(Mockito.anyString())).thenThrow(signal);

        McpClientRuntime runtime = McpClientRuntime.builder()
                .descriptor(McpServerDescriptor.builder()
                        .mcpId("target")
                        .serverKey("target")
                        .transportType(McpServerDescriptor.TRANSPORT_TYPE_SSE)
                        .negotiatedProtocol("MODERN-2026")
                        .cooldownSeconds(60)
                        .build())
                .modernAsyncClient(modernClient)
                .build();

        setField(registry, "cooldownManager", cooldownManager);
        setField(registry, "clientScopeResolver", new McpClientScopeResolver());
        runtimeCache(registry).put("target", runtime);
        toolCache(registry).put("target", List.of());

        UserInputRequiredException thrown = Assert.assertThrows(
                UserInputRequiredException.class,
                () -> registry.callTool("target", "need_input", Map.of()));

        Assert.assertSame(signal, thrown);
        Assert.assertNull("HITL 信号不能把服务打成冷却", cooldownManager.state("target"));
    }

    @Test
    public void cancellationDoesNotEnterCooldown() throws Exception {
        McpRegistry registry = new McpRegistry();
        McpCooldownManager cooldownManager = new McpCooldownManager();

        io.modelcontextprotocol.modern.client.McpAsyncClient modernClient =
                Mockito.mock(io.modelcontextprotocol.modern.client.McpAsyncClient.class);
        Mockito.when(modernClient.tool(Mockito.anyString()))
                .thenThrow(new java.util.concurrent.CancellationException("stopped"));

        McpClientRuntime runtime = McpClientRuntime.builder()
                .descriptor(McpServerDescriptor.builder()
                        .mcpId("target")
                        .serverKey("target")
                        .transportType(McpServerDescriptor.TRANSPORT_TYPE_SSE)
                        .negotiatedProtocol("MODERN-2026")
                        .cooldownSeconds(60)
                        .build())
                .modernAsyncClient(modernClient)
                .build();

        setField(registry, "cooldownManager", cooldownManager);
        setField(registry, "clientScopeResolver", new McpClientScopeResolver());
        runtimeCache(registry).put("target", runtime);
        toolCache(registry).put("target", List.of());

        Assert.assertThrows(
                java.util.concurrent.CancellationException.class,
                () -> registry.callTool("target", "slow_tool", Map.of()));

        Assert.assertNull("用户取消不是服务故障", cooldownManager.state("target"));
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, McpClientRuntime> runtimeCache(McpRegistry registry) throws Exception {
        Field field = McpRegistry.class.getDeclaredField("runtimeCache");
        field.setAccessible(true);
        return (Map<String, McpClientRuntime>) field.get(registry);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, List<org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo>> toolCache(
            McpRegistry registry) throws Exception {
        Field field = McpRegistry.class.getDeclaredField("toolCache");
        field.setAccessible(true);
        return (Map<String, List<org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpToolInfo>>) field.get(registry);
    }
}
