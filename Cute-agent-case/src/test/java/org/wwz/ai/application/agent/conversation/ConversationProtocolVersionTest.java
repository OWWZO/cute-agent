package org.wwz.ai.application.agent.conversation;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.conversation.ConversationRow;

public class ConversationProtocolVersionTest {

    @Test
    public void protocolVersionMatchesCurrentMajor() {
        Assert.assertEquals("3.0", ConversationProtocol.VERSION);
        Assert.assertEquals(3, ConversationProtocol.MAJOR);
        Assert.assertTrue(ConversationProtocol.isCompatible(ConversationRow.PROTOCOL_VERSION));
        Assert.assertTrue(ConversationProtocol.isCompatible("3.1"));
    }

    @Test
    public void rejectsPreviousMajorAndInvalidVersions() {
        Assert.assertFalse(ConversationProtocol.isCompatible("2.0"));
        Assert.assertFalse(ConversationProtocol.isCompatible("4.0"));
        Assert.assertFalse(ConversationProtocol.isCompatible("not-a-version"));
    }

    @Test
    public void treatsMissingVersionAsCurrentForLegacyCallers() {
        Assert.assertTrue(ConversationProtocol.isCompatible(null));
        Assert.assertTrue(ConversationProtocol.isCompatible(""));
    }
}
