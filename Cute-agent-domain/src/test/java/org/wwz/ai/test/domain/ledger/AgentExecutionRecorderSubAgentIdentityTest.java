package org.wwz.ai.test.domain.ledger;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerReadRepository;
import org.wwz.ai.domain.agent.ledger.IExecutionLedgerWriteRepository;
import org.wwz.ai.domain.agent.ledger.impl.AgentExecutionRecorderImpl;
import org.wwz.ai.domain.agent.ledger.tooloutput.ToolOutputWriter;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 派发身份绑定只服务展示：写入失败必须 fail-open，不能阻断子 Agent 启动。
 */
public class AgentExecutionRecorderSubAgentIdentityTest {

    private final IExecutionLedgerWriteRepository repository =
            mock(IExecutionLedgerWriteRepository.class);
    private final IExecutionLedgerReadRepository readRepository =
            mock(IExecutionLedgerReadRepository.class);
    private final AgentExecutionRecorderImpl recorder =
            new AgentExecutionRecorderImpl(readRepository, repository, mock(ToolOutputWriter.class));

    @Test
    public void bindsParentCardWithChildIdentity() {
        when(repository.updateToolInvocationChildIdentity(9L, "call-1", "sub_1", "sub:1"))
                .thenReturn(1);

        int affected = recorder.bindSubAgentChildIdentity(9L, "call-1", "sub_1", "sub:1");

        Assert.assertEquals(1, affected);
        verify(repository).updateToolInvocationChildIdentity(9L, "call-1", "sub_1", "sub:1");
    }

    @Test
    public void incompleteIdentityIsNoOp() {
        Assert.assertEquals(0, recorder.bindSubAgentChildIdentity(null, "call-1", "sub_1", "sub:1"));
        Assert.assertEquals(0, recorder.bindSubAgentChildIdentity(9L, " ", "sub_1", "sub:1"));
        Assert.assertEquals(0, recorder.bindSubAgentChildIdentity(9L, "call-1", "", "sub:1"));

        verifyNoInteractions(repository);
    }

    @Test
    public void repositoryFailureIsSwallowed() {
        when(repository.updateToolInvocationChildIdentity(eq(9L), anyString(), anyString(), anyString()))
                .thenThrow(new IllegalStateException("db down"));

        Assert.assertEquals(0, recorder.bindSubAgentChildIdentity(9L, "call-1", "sub_1", "sub:1"));
    }
}
