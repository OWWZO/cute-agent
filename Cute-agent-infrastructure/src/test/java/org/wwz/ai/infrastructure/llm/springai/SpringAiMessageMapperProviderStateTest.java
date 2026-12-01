package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;

import java.lang.reflect.Field;
import java.util.List;

public class SpringAiMessageMapperProviderStateTest {

    private final ResponsesContinuationCodec codec = new ResponsesContinuationCodec();
    private SpringAiMessageMapper mapper;

    @Before
    public void setUp() throws Exception {
        mapper = new SpringAiMessageMapper();
        setField(mapper, "responsesContinuationCodec", codec);
        setField(mapper, "cuteConfig", new CuteConfig());
    }

    @Test
    public void blankProviderStateDoesNotHideDomainToolCall() {
        AssistantMessage converted = convert(LlmMessage.builder()
                .role(RoleType.ASSISTANT)
                .content("")
                .providerStateJson(blankTextState())
                .toolCalls(List.of(toolCall("call_1", "{\"path\":\"a\"}")))
                .build());

        Assert.assertEquals(1, converted.getToolCalls().size());
        Assert.assertEquals("call_1", converted.getToolCalls().get(0).id());
        Assert.assertEquals("{\"path\":\"a\"}", converted.getToolCalls().get(0).arguments());
        Assert.assertTrue(converted.getParts().stream()
                .noneMatch(part -> part instanceof TextPart text
                        && (text.text() == null || text.text().isBlank())));
    }

    @Test
    public void providerReasoningIsKeptAndMissingDomainToolCallIsAdded() {
        AssistantMessage converted = convert(LlmMessage.builder()
                .role(RoleType.ASSISTANT)
                .content("我先看一下文件。")
                .reasoningContent("先确认文件是否存在")
                .providerStateJson(reasoningState("先确认文件是否存在"))
                .toolCalls(List.of(toolCall("call_1", "{\"path\":\"a\"}")))
                .build());

        Assert.assertEquals("我先看一下文件。", converted.getText());
        Assert.assertEquals(1, converted.getReasoning().size());
        Assert.assertEquals(1, converted.getToolCalls().size());
        Assert.assertEquals("call_1", converted.getToolCalls().get(0).id());
        Assert.assertTrue(indexOfPart(converted, TextPart.class)
                < indexOfPart(converted, ToolCallPart.class));
        Assert.assertTrue(indexOfPart(converted, ReasoningPart.class)
                < indexOfPart(converted, ToolCallPart.class));
    }

    @Test
    public void domainToolCallReplacesPartialProviderCallAndKeepsOpaquePayload() {
        AssistantMessage converted = convert(LlmMessage.builder()
                .role(RoleType.ASSISTANT)
                .providerStateJson(partialToolCallState())
                .toolCalls(List.of(toolCall("call_1", "{\"path\":\"a\"}")))
                .build());

        Assert.assertEquals(1, converted.getToolCalls().size());
        Assert.assertEquals("{\"path\":\"a\"}", converted.getToolCalls().get(0).arguments());
        ToolCallPart toolCallPart = converted.getParts().stream()
                .filter(ToolCallPart.class::isInstance)
                .map(ToolCallPart.class::cast)
                .findFirst()
                .orElseThrow();
        Assert.assertEquals("fc_1", toolCallPart.attributes().get("itemId"));
        Assert.assertEquals("opaque", toolCallPart.payload().data());
    }

    @Test
    public void staleProviderToolCallIsDroppedWhenDomainHasToolCalls() {
        AssistantMessage converted = convert(LlmMessage.builder()
                .role(RoleType.ASSISTANT)
                .providerStateJson(partialToolCallState())
                .toolCalls(List.of(toolCall("call_2", "{\"path\":\"b\"}")))
                .build());

        Assert.assertEquals(1, converted.getToolCalls().size());
        Assert.assertEquals("call_2", converted.getToolCalls().get(0).id());
    }

    @Test
    public void providerOnlyToolCallIsKeptForHitlResume() {
        AssistantMessage converted = convert(LlmMessage.builder()
                .role(RoleType.ASSISTANT)
                .providerStateJson(partialToolCallState())
                .build());

        Assert.assertEquals(1, converted.getToolCalls().size());
        Assert.assertEquals("call_1", converted.getToolCalls().get(0).id());
    }

    @Test
    public void blankProviderStateKeepsToolCallBeforeToolResponse() {
        List<org.springframework.ai.chat.messages.Message> converted = mapper.convert(List.of(
                LlmMessage.builder()
                        .role(RoleType.ASSISTANT)
                        .content("")
                        .providerStateJson(blankTextState())
                        .toolCalls(List.of(toolCall("call_1", "{\"path\":\"a\"}")))
                        .build(),
                LlmMessage.builder()
                        .role(RoleType.TOOL)
                        .content("文件内容")
                        .toolCallId("call_1")
                        .build()), settings());

        Assert.assertEquals(2, converted.size());
        AssistantMessage assistant = (AssistantMessage) converted.get(0);
        Assert.assertEquals(1, assistant.getToolCalls().size());
        Assert.assertEquals("call_1", assistant.getToolCalls().get(0).id());
        Assert.assertTrue(converted.get(1) instanceof ToolResponseMessage);
        Assert.assertEquals("call_1",
                ((ToolResponseMessage) converted.get(1)).getResponses().get(0).id());
    }

    private AssistantMessage convert(LlmMessage message) {
        List<org.springframework.ai.chat.messages.Message> converted =
                mapper.convert(List.of(message), settings());
        Assert.assertEquals(1, converted.size());
        return (AssistantMessage) converted.get(0);
    }

    private static LlmToolCall toolCall(String id, String arguments) {
        return LlmToolCall.builder()
                .id(id)
                .type("function")
                .name("read")
                .arguments(arguments)
                .build();
    }

    private static LLMSettings settings() {
        return LLMSettings.builder()
                .model("gpt-main")
                .apiId("api-1")
                .apiMode(ApiMode.RESPONSES.value())
                .build();
    }

    private static String blankTextState() {
        return """
                {"version":1,"protocol":"responses","apiId":"api-1","model":"gpt-main","items":[{"type":"text","text":""}]}
                """;
    }

    private static String reasoningState(String reasoning) {
        return """
                {"version":1,"protocol":"responses","apiId":"api-1","model":"gpt-main","items":[{"type":"reasoning","text":"%s","summary":""}]}
                """.formatted(reasoning);
    }

    private static String partialToolCallState() {
        return """
                {"version":1,"protocol":"responses","apiId":"api-1","model":"gpt-main","items":[{"type":"tool_call","id":"call_1","toolCallType":"function","name":"read","arguments":"{\\"pa","payload":{"provider":"openai.responses","kind":"function_call","data":"opaque"},"attributes":{"itemId":"fc_1"}}]}
                """;
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private static int indexOfPart(AssistantMessage message, Class<? extends MessagePart> type) {
        List<MessagePart> parts = message.getParts();
        for (int i = 0; i < parts.size(); i++) {
            if (type.isInstance(parts.get(i))) {
                return i;
            }
        }
        return -1;
    }
}
