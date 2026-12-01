package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.OpaquePayload;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;

import java.util.List;
import java.util.Map;

public class ResponsesContinuationCodecTest {

    private final ResponsesContinuationCodec codec = new ResponsesContinuationCodec();

    @Test
    public void capturesAndRestoresOrderedOpaqueParts() {
        LLMSettings settings = settings("gpt-main");
        AssistantMessage output = AssistantMessage.builder()
                .parts(List.of(
                        new ReasoningPart("hidden thought", "summary",
                                new OpaquePayload("openai.responses", "encrypted_content", "encrypted"),
                                Map.of("itemId", "rs_1", "itemStatus", "completed")),
                        new ToolCallPart(
                                new AssistantMessage.ToolCall("call_1", "function", "read", "{\"path\":\"a\"}"),
                                new OpaquePayload("openai.responses", "function_call", "opaque"),
                                Map.of("itemId", "fc_1"))))
                .build();

        String state = codec.capture(new ChatResponse(List.of(new Generation(output))), settings);
        List<MessagePart> restored = codec.restore(state, settings);

        Assert.assertEquals(2, restored.size());
        Assert.assertTrue(restored.get(0) instanceof ReasoningPart);
        Assert.assertEquals("encrypted", restored.get(0).payload().data());
        Assert.assertTrue(restored.get(1) instanceof ToolCallPart);
        Assert.assertEquals("call_1", ((ToolCallPart) restored.get(1)).toolCall().id());
    }

    @Test
    public void skipsBlankTextOnlyState() {
        LLMSettings settings = settings("gpt-main");
        AssistantMessage output = AssistantMessage.builder()
                .content("")
                .build();

        String state = codec.capture(new ChatResponse(List.of(new Generation(output))), settings);

        Assert.assertNull(state);
    }

    @Test(expected = IllegalStateException.class)
    public void failsClosedWhenModelChanged() {
        LLMSettings settings = settings("gpt-main");
        AssistantMessage output = AssistantMessage.builder()
                .reasoning(new ReasoningPart("thought", null,
                        new OpaquePayload("openai.responses", "encrypted_content", "encrypted"),
                        Map.of("itemId", "rs_1")))
                .build();
        String state = codec.capture(new ChatResponse(List.of(new Generation(output))), settings);

        codec.restore(state, settings("gpt-other"));
    }

    @Test(expected = IllegalStateException.class)
    public void failsClosedWhenJsonIsCorrupt() {
        codec.restore("{not-json", settings("gpt-main"));
    }

    @Test(expected = IllegalStateException.class)
    public void failsClosedWhenItemsAreMissing() {
        codec.restore("""
                {"version":1,"protocol":"responses","apiId":"api-1","model":"gpt-main"}
                """, settings("gpt-main"));
    }

    @Test(expected = IllegalStateException.class)
    public void failsClosedWhenProtocolDoesNotMatchRequest() {
        codec.restore("""
                {"version":1,"protocol":"chat_completions","apiId":"api-1","model":"gpt-main","items":[]}
                """, settings("gpt-main"));
    }

    private static LLMSettings settings(String model) {
        return LLMSettings.builder()
                .model(model)
                .apiId("api-1")
                .apiMode(ApiMode.RESPONSES.value())
                .build();
    }
}
