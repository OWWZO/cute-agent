package org.wwz.ai.infrastructure.mcp.registry;

import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.model.valobj.AiClientToolMcpVO;
import org.wwz.ai.domain.agent.runtime.tool.mcp.model.McpCapability;
import org.wwz.ai.infrastructure.adapter.repository.AgentRepository;
import org.wwz.ai.infrastructure.mcp.client.McpClientFactory;
import org.wwz.ai.infrastructure.mcp.client.McpClientRuntime;
import reactor.core.Disposable;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class McpRegistryRefreshTest {

    @Test
    public void refreshServiceReplacesOnlyTheRequestedRuntime() throws Exception {
        McpRegistry registry = new McpRegistry();
        AgentRepository repository = Mockito.mock(AgentRepository.class);
        McpClientFactory runtimeFactory = Mockito.mock(McpClientFactory.class);
        McpSyncClient syncClient = Mockito.mock(McpSyncClient.class);

        AiClientToolMcpVO target = mcp("target");
        AiClientToolMcpVO untouched = mcp("other");
        Mockito.when(repository.queryEnabledAiClientToolMcpVOList())
                .thenReturn(List.of(target, untouched));
        Mockito.when(runtimeFactory.createRuntime(Mockito.any()))
                .thenAnswer(invocation -> McpClientRuntime.builder()
                        .descriptor(invocation.getArgument(0))
                        .syncClient(syncClient)
                        .build());

        setField(registry, "repository", repository);
        setField(registry, "runtimeFactory", runtimeFactory);
        setField(registry, "cooldownManager", new McpCooldownManager());

        registry.reload();
        Mockito.clearInvocations(runtimeFactory);

        registry.refreshService("target");

        Mockito.verify(runtimeFactory, Mockito.times(1)).createRuntime(Mockito.any());
        Assert.assertEquals("ACTIVE", registry.runtimeStatus("target").state());
        Assert.assertEquals("ACTIVE", registry.runtimeStatus("other").state());
    }

    @Test
    public void refreshServiceReleasesTheReplacedRuntimesModernSubscription() throws Exception {
        McpRegistry registry = new McpRegistry();
        AgentRepository repository = Mockito.mock(AgentRepository.class);
        McpClientFactory runtimeFactory = Mockito.mock(McpClientFactory.class);
        McpSyncClient syncClient = Mockito.mock(McpSyncClient.class);
        Disposable subscription = Mockito.mock(Disposable.class);
        Mockito.when(subscription.isDisposed()).thenReturn(false);

        AiClientToolMcpVO target = mcp("target");
        Mockito.when(repository.queryEnabledAiClientToolMcpVOList())
                .thenReturn(List.of(target));
        Mockito.when(runtimeFactory.createRuntime(Mockito.any()))
                .thenAnswer(invocation -> McpClientRuntime.builder()
                        .descriptor(invocation.getArgument(0))
                        .syncClient(syncClient)
                        .build());

        setField(registry, "repository", repository);
        setField(registry, "runtimeFactory", runtimeFactory);
        setField(registry, "cooldownManager", new McpCooldownManager());

        registry.reload();
        Map<String, McpClientRuntime> runtimeCache = runtimeCache(registry);
        runtimeCache.get("target").setModernSubscription(subscription);

        registry.refreshService("target");

        Mockito.verify(subscription, Mockito.times(1)).dispose();
    }

    @Test
    public void inFlightSnapshotRemainsStableWhenCatalogSetChanges() {
        Set<McpCapability> mutable = new java.util.LinkedHashSet<>();
        mutable.add(McpCapability.TOOLS);
        McpCapabilitySnapshot inFlight = new McpCapabilitySnapshot(
                "target", "MODERN", mutable, Set.of());

        mutable.add(McpCapability.RESOURCES);

        Assert.assertEquals(Set.of(McpCapability.TOOLS), inFlight.declared());
        Assert.assertTrue(inFlight.active());
    }

    private static AiClientToolMcpVO mcp(String id) {
        return AiClientToolMcpVO.builder()
                .mcpId(id)
                .mcpName(id)
                .transportType("sse")
                .clientScope("SHARED")
                .cooldownSeconds(60)
                .build();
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
}
