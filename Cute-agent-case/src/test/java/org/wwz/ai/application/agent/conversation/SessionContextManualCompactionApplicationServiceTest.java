package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;
import org.wwz.ai.application.agent.authorization.ConversationSessionAuthorizationService;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService;
import org.wwz.ai.domain.agent.runtime.cancel.ActiveAgentRunRegistry;
import org.wwz.ai.domain.agent.runtime.llm.ContextUsageBreakdownItem;
import org.wwz.ai.types.agent.exception.AgentConcurrentRunException;

import java.util.List;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;

public class SessionContextManualCompactionApplicationServiceTest {

    private final ConversationSessionAuthorizationService authorization =
            Mockito.mock(ConversationSessionAuthorizationService.class);
    private final ActiveAgentRunRegistry registry = new ActiveAgentRunRegistry();
    private final SessionContextCompactionService compaction =
            Mockito.mock(SessionContextCompactionService.class);
    private final SessionProjectionService projection =
            Mockito.mock(SessionProjectionService.class);
    private final SessionContextManualCompactionApplicationService service =
            new SessionContextManualCompactionApplicationService(
                    authorization, registry, compaction, projection);

    @Test
    public void rejectsWithConcurrentWhenRunActive() {
        registry.begin("req-active", "session-1", "user-1");
        Assert.assertThrows(AgentConcurrentRunException.class,
                () -> service.compact("user-1", "session-1"));
        Mockito.verify(compaction, Mockito.never())
                .compactNow(anyString(), anyString(), anyString());
    }

    @Test
    public void rejectsWithConcurrentWhenAlreadyCompacting() {
        Assert.assertTrue(registry.tryBeginCompaction("session-1", "compact-other"));
        Assert.assertThrows(AgentConcurrentRunException.class,
                () -> service.compact("user-1", "session-1"));
        registry.endCompaction("session-1", "compact-other");
    }

    @Test
    public void compactsAndPublishesRefreshedUsageKeepingFixedSegments() {
        ConversationSessionState.ContextUsage previous =
                ConversationSessionState.ContextUsage.builder()
                        .max(200_000)
                        .used(53_000)
                        .sys(3_000)
                        .tools(10_000)
                        .history(40_000)
                        .source("measured")
                        .breakdown(List.of(
                                ContextUsageBreakdownItem.builder()
                                        .source("system_prompt").tokens(3_000).build(),
                                ContextUsageBreakdownItem.builder()
                                        .source("messages").tokens(40_000).build(),
                                ContextUsageBreakdownItem.builder()
                                        .source("system_tool_schemas").tokens(10_000).build()))
                        .build();
        Mockito.when(projection.currentContextUsage("session-1")).thenReturn(previous);
        Mockito.when(compaction.compactNow(eq("session-1"), eq("main"), anyString()))
                .thenReturn(new SessionContextCompactionService.ManualCompactionOutcome(
                        true, "full-llm", 40_000, 5_000, "manual"));

        SessionContextManualCompactionApplicationService.ManualCompactionResult result =
                service.compact("user-1", "session-1");

        Assert.assertTrue(result.compacted());
        Assert.assertEquals(40_000, result.beforeTokens());
        Assert.assertEquals(5_000, result.afterTokens());
        ConversationSessionState.ContextUsage usage = result.contextUsage();
        Assert.assertEquals(Integer.valueOf(200_000), usage.getMax());
        Assert.assertEquals(Integer.valueOf(3_000), usage.getSys());
        Assert.assertEquals(Integer.valueOf(10_000), usage.getTools());
        Assert.assertEquals(Integer.valueOf(5_000), usage.getHistory());
        Assert.assertEquals(Integer.valueOf(18_000), usage.getUsed());
        Assert.assertEquals("estimate", usage.getSource());
        // breakdown 固定段保留、对话段换新值
        Assert.assertEquals(3, usage.getBreakdown().size());
        Assert.assertTrue(usage.getBreakdown().stream().anyMatch(item ->
                "messages".equals(item.getSource()) && item.getTokens() == 5_000));
        Assert.assertTrue(usage.getBreakdown().stream().anyMatch(item ->
                "system_prompt".equals(item.getSource()) && item.getTokens() == 3_000));
        ArgumentCaptor<ConversationSessionState.ContextUsage> captor =
                ArgumentCaptor.forClass(ConversationSessionState.ContextUsage.class);
        Mockito.verify(projection).publishContextUsage(eq("session-1"), captor.capture());
        Assert.assertEquals(usage, captor.getValue());
        // 占位已释放，后续可开新 run
        Assert.assertFalse(registry.isCompacting("session-1"));
        registry.begin("req-after", "session-1", "user-1");
    }

    @Test
    public void noOpKeepsPreviousUsageAndDoesNotPublish() {
        ConversationSessionState.ContextUsage previous =
                ConversationSessionState.ContextUsage.builder()
                        .max(200_000).used(1_000).history(1_000).source("measured").build();
        Mockito.when(projection.currentContextUsage("session-1")).thenReturn(previous);
        Mockito.when(compaction.compactNow(eq("session-1"), eq("main"), anyString()))
                .thenReturn(new SessionContextCompactionService.ManualCompactionOutcome(
                        false, null, 800, 800, "nothing-to-compact"));

        SessionContextManualCompactionApplicationService.ManualCompactionResult result =
                service.compact("user-1", "session-1");

        Assert.assertFalse(result.compacted());
        Assert.assertEquals("nothing-to-compact", result.reason());
        Assert.assertSame(previous, result.contextUsage());
        Mockito.verify(projection, Mockito.never())
                .publishContextUsage(anyString(), Mockito.any());
        Assert.assertFalse(registry.isCompacting("session-1"));
    }
}
