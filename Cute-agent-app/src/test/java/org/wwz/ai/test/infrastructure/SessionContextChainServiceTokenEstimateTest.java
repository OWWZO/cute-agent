package org.wwz.ai.test.infrastructure;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.cute.service.impl.SessionContextChainServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 上下文条目 token_estimate 按正文估算写入（spec 034 第 2 批）。 */
public class SessionContextChainServiceTokenEstimateTest {

    @Test
    public void tokenEstimateWrittenPerContextItem() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        when(chainDao.queryAgentIdentity("session-1"))
                .thenReturn(Map.of("agentId", "agent-1", "ownerUserId", "user-1"));
        when(chainDao.lockCurrentContextSeq("agent-1")).thenReturn(0L);

        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                chainDao, mock(IContextCompactionDao.class), null);
        Assert.assertTrue(service.persistTurn("session-1", "req-1", 7L, "react",
                List.of(Message.userMessage("hello world hello", null),
                        Message.assistantMessage("answer answer", null))));

        ArgumentCaptor<Integer> tokens = ArgumentCaptor.forClass(Integer.class);
        verify(chainDao, times(2)).insertContextItem(anyString(), anyString(), anyString(),
                anyString(), anyLong(), anyString(), anyString(), any(), anyString(), anyString(),
                any(), anyString(), anyString(), tokens.capture(), any());
        Assert.assertTrue(tokens.getAllValues().stream().allMatch(t -> t > 0));
    }
}
