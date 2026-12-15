package org.wwz.ai.infrastructure.mcp.registry;

import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.model.valobj.AiClientToolMcpVO;
import org.wwz.ai.infrastructure.adapter.repository.AgentRepository;
import org.wwz.ai.infrastructure.mcp.client.McpClientFactory;
import org.wwz.ai.infrastructure.mcp.client.McpClientRuntime;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public class McpRegistryCooldownProbeTest {

    @Test
    public void successfulProbeRefreshesOnlyTheCoolingServiceAndClearsCooldown() throws Exception {
        ProbeHarness harness = new ProbeHarness();
        AtomicInteger creates = new AtomicInteger();
        McpSyncClient syncClient = Mockito.mock(McpSyncClient.class);
        Mockito.when(harness.factory.createRuntime(Mockito.any()))
                .thenAnswer(invocation -> {
                    if (creates.getAndIncrement() == 0) {
                        throw new IllegalStateException("connection refused");
                    }
                    return McpClientRuntime.builder()
                            .descriptor(invocation.getArgument(0))
                            .syncClient(syncClient)
                            .build();
                });

        harness.registry.reload();
        Assert.assertNotNull(harness.cooldown.state("target"));
        Assert.assertEquals(1, harness.probes.size());

        harness.probes.get(0).run();

        Assert.assertNull(harness.cooldown.state("target"));
        Assert.assertEquals("ACTIVE", harness.registry.runtimeStatus("target").state());
        Mockito.verify(harness.executor, Mockito.times(1)).schedule(
                Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.eq(TimeUnit.MILLISECONDS));
    }

    @Test
    public void failedProbeReschedulesAnotherSingleServiceProbe() throws Exception {
        ProbeHarness harness = new ProbeHarness();
        Mockito.when(harness.factory.createRuntime(Mockito.any()))
                .thenThrow(new IllegalStateException("connection refused"));

        harness.registry.reload();
        Assert.assertEquals(1, harness.probes.size());

        harness.probes.get(0).run();

        Assert.assertNotNull(harness.cooldown.state("target"));
        Assert.assertEquals(2, harness.probes.size());
        Mockito.verify(harness.executor, Mockito.times(2)).schedule(
                Mockito.any(Runnable.class), Mockito.anyLong(), Mockito.eq(TimeUnit.MILLISECONDS));
    }

    @Test
    public void reloadAndToolListingSkipCoolingService() throws Exception {
        ProbeHarness harness = new ProbeHarness();
        AtomicInteger creates = new AtomicInteger();
        Mockito.when(harness.factory.createRuntime(Mockito.any()))
                .thenAnswer(invocation -> {
                    creates.incrementAndGet();
                    throw new IllegalStateException("connection refused");
                });

        harness.registry.reload();
        Assert.assertEquals(1, creates.get());
        Assert.assertNotNull(harness.cooldown.state("target"));

        harness.registry.reload();
        harness.registry.listGlobalEnabledTools();
        harness.registry.runtimeStatus("target");

        Assert.assertEquals(1, creates.get());
        Assert.assertEquals(1, harness.probes.size());
        Assert.assertNotNull(harness.cooldown.state("target"));
    }

    private static final class ProbeHarness {
        private final McpRegistry registry = new McpRegistry();
        private final AgentRepository repository = Mockito.mock(AgentRepository.class);
        private final McpClientFactory factory = Mockito.mock(McpClientFactory.class);
        private final McpCooldownManager cooldown = new McpCooldownManager();
        private final ScheduledExecutorService executor = Mockito.mock(ScheduledExecutorService.class);
        private final List<Runnable> probes = new ArrayList<>();

        private ProbeHarness() throws Exception {
            AiClientToolMcpVO target = AiClientToolMcpVO.builder()
                    .mcpId("target")
                    .mcpName("target")
                    .transportType("sse")
                    .clientScope("SHARED")
                    .cooldownSeconds(30)
                    .build();
            Mockito.when(repository.queryEnabledAiClientToolMcpVOList()).thenReturn(List.of(target));
            ScheduledFuture<?> future = Mockito.mock(ScheduledFuture.class);
            Mockito.when(future.isDone()).thenReturn(false);
            Mockito.when(executor.schedule(Mockito.any(Runnable.class), Mockito.anyLong(),
                            Mockito.eq(TimeUnit.MILLISECONDS)))
                    .thenAnswer(invocation -> {
                        probes.add(invocation.getArgument(0));
                        return future;
                    });
            McpCooldownProbeScheduler scheduler = new McpCooldownProbeScheduler(executor);
            setField(registry, "repository", repository);
            setField(registry, "runtimeFactory", factory);
            setField(registry, "cooldownManager", cooldown);
            setField(registry, "cooldownProbeScheduler", scheduler);
        }
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }
}
