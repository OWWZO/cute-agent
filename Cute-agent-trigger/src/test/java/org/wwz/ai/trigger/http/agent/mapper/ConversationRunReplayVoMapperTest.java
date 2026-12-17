package org.wwz.ai.trigger.http.agent.mapper;

import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.junit.Assert;

public class ConversationRunReplayVoMapperTest {

    @Test
    public void statusLabelUsesStablePublicValues() {
        Assert.assertEquals("SUCCESS",
                ConversationRunReplayVoMapper.toStatusLabel(ExecutionLedgerConstants.STATUS_SUCCESS));
        Assert.assertEquals("WAITING_INPUT",
                ConversationRunReplayVoMapper.toStatusLabel(ExecutionLedgerConstants.STATUS_WAITING_INPUT));
        Assert.assertEquals("RUNNING", ConversationRunReplayVoMapper.toStatusLabel(null));
    }
}
