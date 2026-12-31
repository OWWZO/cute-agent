package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;

import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 子会话按自己的 sessionId 独立成链，与主会话同构。
 *
 * <p>父派发子 Agent 与用户从会话树点进子会话续聊，读写的是同一份记忆。</p>
 */
public class SubAgentContextChainKeyTest {

    @Test
    public void hasPersistedMemoryMustQueryChildSessionId() {
        SessionContextChainService contextChain = mock(SessionContextChainService.class);
        when(contextChain.loadReadyMessages(anyString(), any()))
                .thenReturn(List.of(Message.userMessage("prior", null)));
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        runner.setSessionContextChainService(contextChain);

        Assert.assertTrue(runner.hasPersistedMemory("sub_agent-1"));

        ArgumentCaptor<String> sessionId = ArgumentCaptor.forClass(String.class);
        verify(contextChain).loadReadyMessages(sessionId.capture(), any());
        Assert.assertEquals("必须用子会话自己的 sessionId 查，不能挂在父会话名下",
                "sub_agent-1", sessionId.getValue());
    }

    @Test
    public void hasPersistedMemoryReturnsFalseWhenNoRows() {
        SessionContextChainService contextChain = mock(SessionContextChainService.class);
        when(contextChain.loadReadyMessages(anyString(), any())).thenReturn(List.of());
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        runner.setSessionContextChainService(contextChain);

        Assert.assertFalse(runner.hasPersistedMemory("sub_agent-2"));
    }

    @Test
    public void hasPersistedMemoryToleratesBlankAndMissingService() {
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        runner.setSessionContextChainService(null);
        Assert.assertFalse("未注入服务时不得抛异常", runner.hasPersistedMemory("sub_agent-3"));

        SessionContextChainService contextChain = mock(SessionContextChainService.class);
        runner.setSessionContextChainService(contextChain);
        Assert.assertFalse(runner.hasPersistedMemory(""));
        Assert.assertFalse(runner.hasPersistedMemory(null));
    }
}
