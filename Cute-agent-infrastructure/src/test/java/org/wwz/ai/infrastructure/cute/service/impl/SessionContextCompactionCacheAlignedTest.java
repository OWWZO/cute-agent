package org.wwz.ai.infrastructure.cute.service.impl;

import org.junit.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.wwz.ai.domain.agent.memory.CompactionBudget;
import org.wwz.ai.domain.agent.memory.CompactionPrompt;
import org.wwz.ai.domain.agent.memory.SessionContextCompactionService.LtmFlushParity;
import org.wwz.ai.domain.agent.memory.ltm.LtmOwner;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;
import static org.mockito.Mockito.mock;

public class SessionContextCompactionCacheAlignedTest {

    @Test
    public void cacheAlignedRequestKeepsHistoryAndAppendsInstructionLast() {
        List<Message> history = List.of(
                Message.userMessage("fix the build", null),
                Message.assistantMessage("looking at it", null),
                Message.userMessage("also keep AB-123", null));
        ToolCollection tools = new ToolCollection();
        LtmFlushParity parity = LtmFlushParity.of(
                "gpt-5-codex", "parent system prompt", tools, LtmOwner.session("s1"));

        SessionContextCompactionServiceImpl.CacheAlignedRequest request =
                service().buildCacheAlignedRequest(history, "compact now", parity);

        assertEquals("gpt-5-codex", request.model());
        assertEquals(RoleType.SYSTEM, request.system().getRole());
        assertEquals("parent system prompt", request.system().getContent());
        assertSame(tools, request.tools());
        assertEquals(history.size() + 1, request.messages().size());
        assertEquals(history, request.messages().subList(0, history.size()));

        Message last = request.messages().get(request.messages().size() - 1);
        assertEquals(RoleType.USER, last.getRole());
        assertEquals("compact now", last.getContent());
        assertEquals("the instruction must only exist once, at the tail", 1,
                request.messages().stream()
                        .filter(message -> "compact now".equals(message.getContent()))
                        .count());
    }

    @Test
    public void missingParentToolsBecomeEmptyCollection() {
        LtmFlushParity parity = LtmFlushParity.of(
                "gpt-5-codex", "parent system prompt", null, LtmOwner.session("s1"));

        SessionContextCompactionServiceImpl.CacheAlignedRequest request =
                service().buildCacheAlignedRequest(List.of(), "compact now", parity);

        assertNotNull(request.tools());
        assertTrue(request.tools().getToolMap().isEmpty());
        assertTrue(request.tools().getMcpToolMap().isEmpty());
    }

    @Test
    public void cacheAlignedInstructionCarriesCheckpointContract() {
        String first = CompactionPrompt.getCacheAlignedInstruction(4000, false);
        assertTrue(first.contains("Do NOT call any tools"));
        assertTrue(first.contains("## Goal"));
        assertTrue(first.contains("## Constraints & Preferences"));
        assertTrue(first.contains("## Active State"));
        assertTrue(first.contains("under 4000 characters"));
        assertFalse(first.contains("already contains an earlier checkpoint"));

        String iterative = CompactionPrompt.getCacheAlignedInstruction(0, true);
        assertTrue(iterative.contains("already contains an earlier checkpoint"));
    }

    @Test
    public void parentPromptReuseRequiresModelAndSystem() {
        ToolCollection tools = new ToolCollection();
        LtmOwner owner = LtmOwner.session("s1");

        assertFalse(SessionContextCompactionServiceImpl.canReuseParentPrompt(null));
        assertFalse(SessionContextCompactionServiceImpl.canReuseParentPrompt(
                LtmFlushParity.of(null, "system", tools, owner)));
        assertFalse(SessionContextCompactionServiceImpl.canReuseParentPrompt(
                LtmFlushParity.of("gpt-5-codex", " ", tools, owner)));
        assertTrue(SessionContextCompactionServiceImpl.canReuseParentPrompt(
                LtmFlushParity.of("gpt-5-codex", "system", tools, owner)));
    }

    @Test
    public void legacyParityWithoutModelFallsBackToSerializedMiddle() {
        LtmFlushParity legacy = LtmFlushParity.of(
                "system", new ToolCollection(), LtmOwner.session("s1"));

        assertNull(legacy.parentModel());
        assertFalse(SessionContextCompactionServiceImpl.canReuseParentPrompt(legacy));
    }

    private static SessionContextCompactionServiceImpl service() {
        @SuppressWarnings("unchecked")
        ObjectProvider<CuteRuntimeDependencies> provider = mock(ObjectProvider.class);
        return new SessionContextCompactionServiceImpl(
                provider, null, null, CompactionBudget.defaults(), null);
    }
}
