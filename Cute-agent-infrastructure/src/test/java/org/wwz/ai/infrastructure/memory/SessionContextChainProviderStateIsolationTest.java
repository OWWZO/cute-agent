package org.wwz.ai.infrastructure.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.cute.service.impl.SessionContextChainServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 续接状态是附属信息：它查询失败不能把整段装配历史清空（spec 034 第 2 批）。
 */
public class SessionContextChainProviderStateIsolationTest {

    @Test
    public void providerStateFailureKeepsHistory() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        when(chainDao.queryAgentIdentity("session-1"))
                .thenReturn(Map.of("agentId", "agent-1", "ownerUserId", "user-1"));
        when(chainDao.selectAssemblyRows(anyString(), anyString(), any(), any(), anyString()))
                .thenReturn(List.of(
                        ContextChainMessage.builder().seq(1L).role("USER").content("第一轮提问")
                                .originMessageKey("llm:11").visibility("ALL").build(),
                        ContextChainMessage.builder().seq(2L).role("ASSISTANT").content("第一轮回答")
                                .originMessageKey("llm:12").visibility("ALL").build()));
        ILlmInvocationLedgerDao exploding = mock(ILlmInvocationLedgerDao.class);
        when(exploding.queryProviderStatesByIds(anyList()))
                .thenThrow(new RuntimeException("provider state boom"));

        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                chainDao, mock(IContextCompactionDao.class), exploding);
        List<Message> messages = service.loadReadyMessages("session-1", "request-current");

        Assert.assertEquals("续接状态查询失败不能影响历史消息", 2, messages.size());
        Assert.assertEquals("第一轮提问", messages.get(0).getContent());
    }
}
