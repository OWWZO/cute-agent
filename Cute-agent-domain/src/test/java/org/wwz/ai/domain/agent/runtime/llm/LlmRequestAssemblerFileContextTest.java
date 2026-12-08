package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;

import java.util.List;

public class LlmRequestAssemblerFileContextTest {

    @Test
    public void fileContextStaysBeforeUserQueryInOutboundMessages() {
        AgentContext context = AgentContext.builder()
                .requestId("req-llm-file-context")
                .sessionId("session-llm-file-context")
                .build();
        Message fileContext = Message.modelOnlyUserMessage(
                "<system-reminder>附件清单</system-reminder>",
                Message.MODEL_ONLY_KIND_FILE_CONTEXT);
        Message query = Message.userMessage("看看附件", null);

        LlmRequest request = new LlmRequestAssembler().build(
                context,
                "test-model",
                LLMSettings.builder().build(),
                List.of(fileContext, query),
                List.of(),
                null,
                null);

        Assert.assertEquals(2, request.getMessages().size());
        Assert.assertEquals(RoleType.USER, request.getMessages().get(0).getRole());
        Assert.assertEquals(fileContext.getContent(), request.getMessages().get(0).getContent());
        Assert.assertEquals(RoleType.USER, request.getMessages().get(1).getRole());
        Assert.assertEquals("看看附件", request.getMessages().get(1).getContent());
    }
}
