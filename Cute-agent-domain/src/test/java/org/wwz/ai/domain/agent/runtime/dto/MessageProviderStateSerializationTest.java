package org.wwz.ai.domain.agent.runtime.dto;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

/**
 * Opaque Responses state must never cross the public message JSON boundary.
 */
public class MessageProviderStateSerializationTest {

    @Test
    public void shouldIgnoreProviderStateWhenSerializingMessage() throws Exception {
        Message message = Message.builder()
                .role(RoleType.ASSISTANT)
                .content("visible")
                .providerStateJson("{\"secret\":\"provider-opaque\"}")
                .build();

        String json = new ObjectMapper().writeValueAsString(message);

        Assert.assertTrue(json.contains("\"content\":\"visible\""));
        Assert.assertFalse(json.contains("providerStateJson"));
        Assert.assertFalse(json.contains("provider-opaque"));
    }
}
