package org.wwz.ai.infrastructure.cute.service.impl;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;

import java.util.List;
import java.util.Map;

/** FR-012：owner 为空或历史 'unknown' 兜底时上下文链 fail-closed，不读写。 */
public class SessionContextChainUnknownOwnerTest {

    @Test
    public void unknownOwnerCannotLoadMessages() {
        IContextChainDao dao = Mockito.mock(IContextChainDao.class);
        Mockito.when(dao.queryAgentIdentity("s1"))
                .thenReturn(Map.of("agentId", "a1", "ownerUserId", "unknown"));
        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                dao, Mockito.mock(IContextCompactionDao.class),
                Mockito.mock(ILlmInvocationLedgerDao.class));

        Assert.assertTrue(service.loadReadyMessages("s1", "r1").isEmpty());
        Mockito.verify(dao, Mockito.never()).selectAssemblyRows(
                Mockito.anyString(), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.anyString());
    }

    @Test
    public void blankOwnerCannotAppendMessages() {
        IContextChainDao dao = Mockito.mock(IContextChainDao.class);
        Mockito.when(dao.queryAgentIdentity("s1")).thenReturn(null);
        Mockito.when(dao.querySessionOwner("s1"))
                .thenReturn(Map.of("rootSessionId", "s1", "sessionKind", "conversation"));
        SessionContextChainServiceImpl service = new SessionContextChainServiceImpl(
                dao, Mockito.mock(IContextCompactionDao.class),
                Mockito.mock(ILlmInvocationLedgerDao.class));

        boolean appended = service.appendTurnMessages("s1", "r1", 1L, "main",
                List.of(Message.userMessage("hi", null)));

        Assert.assertFalse(appended);
        Mockito.verify(dao, Mockito.never()).insertAgentIdentityIfAbsent(
                Mockito.anyString(), Mockito.anyString(), Mockito.anyString(),
                Mockito.anyString(), Mockito.anyString());
        Mockito.verify(dao, Mockito.never()).insertRuntimeStateIfAbsent(
                Mockito.anyString(), Mockito.anyString());
    }
}
