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
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 上下文链增量追加（spec 034 第 2 批）：seq 由 runtime_state 行锁串行分配，
 * 后续段接在已落库 seq 之后；正文写 runtime_messages、条目写 agent_context_items。
 */
public class SessionContextChainIncrementalAppendTest {

    @Test
    public void laterAppendContinuesAfterPersistedSeq() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        when(chainDao.queryAgentIdentity("session-1"))
                .thenReturn(Map.of("agentId", "agent-1", "ownerUserId", "user-1"));
        when(chainDao.lockCurrentContextSeq("agent-1")).thenReturn(0L, 2L);

        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                chainDao, mock(IContextCompactionDao.class), null);

        Assert.assertTrue(service.appendTurnMessages("session-1", "req-1", 7L, "react",
                List.of(Message.userMessage("first", null), Message.assistantMessage("a1", null))));
        Assert.assertTrue(service.appendTurnMessages("session-1", "req-1", 7L, "react",
                List.of(Message.userMessage("second", null))));

        ArgumentCaptor<Long> seqs = ArgumentCaptor.forClass(Long.class);
        verify(chainDao, times(3)).insertContextItem(anyString(), eq("user-1"), eq("session-1"),
                eq("agent-1"), seqs.capture(), anyString(), eq("req-1"), eq("7"),
                anyString(), anyString(), any(), anyString(), anyString(), anyInt(), any());
        Assert.assertEquals(List.of(1L, 2L, 3L), seqs.getAllValues());
        verify(chainDao, times(3)).insertRuntimeMessage(anyString(), eq("user-1"), eq("session-1"),
                eq("agent-1"), eq("req-1"), eq("7"), anyString(), anyString(), anyString(),
                any(), anyInt(), anyString());
        verify(chainDao).advanceRuntimeState(eq("agent-1"), eq(2L), org.mockito.ArgumentMatchers.notNull());
        verify(chainDao).advanceRuntimeState(eq("agent-1"), eq(3L), anyString());
    }

    @Test
    public void retryWithSameOriginsDoesNotDuplicateRows() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        when(chainDao.queryAgentIdentity("session-1"))
                .thenReturn(Map.of("agentId", "agent-1", "ownerUserId", "user-1"));
        when(chainDao.lockCurrentContextSeq("agent-1")).thenReturn(2L);
        when(chainDao.selectOriginKeysByRequest("agent-1", "user-1", "req-1"))
                .thenReturn(List.of("req-1:0", "req-1:1"));
        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                chainDao, mock(IContextCompactionDao.class), null);
        Message user = Message.userMessage("first", null);
        user.setOriginMessageKey("req-1:0");
        Message assistant = Message.assistantMessage("a1", null);
        assistant.setOriginMessageKey("req-1:1");

        Assert.assertTrue(service.appendTurnMessages("session-1", "req-1", 7L, "react",
                List.of(user, assistant)));
        verify(chainDao, org.mockito.Mockito.never()).insertContextItem(anyString(), anyString(),
                anyString(), anyString(), anyLong(), anyString(), anyString(), any(), anyString(),
                anyString(), any(), anyString(), anyString(), anyInt(), any());
    }

    @Test
    public void appendWithoutSessionFailsClosed() {
        IContextChainDao chainDao = mock(IContextChainDao.class);
        when(chainDao.queryAgentIdentity("session-x")).thenReturn(null);
        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                chainDao, mock(IContextCompactionDao.class), null);
        Assert.assertFalse(service.appendTurnMessages("session-x", "req-1", 7L, "react",
                List.of(Message.userMessage("hi", null))));
        verify(chainDao, org.mockito.Mockito.never()).insertContextItem(anyString(), anyString(),
                anyString(), anyString(), anyLong(), anyString(), anyString(), any(), anyString(),
                anyString(), any(), anyString(), anyString(), anyInt(), any());
    }
}
