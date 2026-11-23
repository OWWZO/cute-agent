package org.wwz.ai.test.spring.ai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.OpaquePayload;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryProjector;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.infrastructure.llm.springai.ResponsesContinuationCodec;
import org.wwz.ai.infrastructure.llm.springai.SpringAiMessageMapper;

import java.lang.reflect.Field;
import java.util.List;
import java.util.Map;

/**
 * Responses HITL resume 的跨层契约：
 * provider opaque state 从响应捕获、经过 working memory 持久化/恢复，再被下一轮请求原样还原。
 */
public class ResponsesHitlResumeIntegrationTest {

    @Test
    public void resumeRestoresReasoningAndToolPartsBeforeAppendingToolResult() throws Exception {
        LLMSettings settings = settings();
        ResponsesContinuationCodec codec = new ResponsesContinuationCodec();
        ChatResponse response = responseWithReasoningAndToolCall();
        String providerState = codec.capture(response, settings);

        Message assistant = Message.fromToolCalls("", null, List.of(
                ToolCall.builder()
                        .id("call-hitl")
                        .type("function")
                        .function(ToolCall.Function.builder()
                                .name("AskUserQuestion")
                                .arguments("{\"question\":\"继续吗\"}")
                                .build())
                        .build()));
        assistant.setProviderStateJson(providerState);

        WorkingMemoryProjector projector = new WorkingMemoryProjector();
        List<WorkingMemoryMessage> persisted = projector.project(
                List.of(
                        assistant,
                        Message.toolMessage("用户回答：继续", "call-hitl", null)),
                "session-hitl", "request-resume", 1L);

        List<Message> hydrated = projector.hydrate(persisted);
        Assert.assertEquals(2, hydrated.size());
        Assert.assertEquals(providerState, hydrated.get(0).getProviderStateJson());
        Assert.assertEquals("call-hitl", hydrated.get(1).getToolCallId());

        SpringAiMessageMapper mapper = new SpringAiMessageMapper();
        setField(mapper, "responsesContinuationCodec", codec);
        setField(mapper, "cuteConfig", new CuteConfig());
        List<org.springframework.ai.chat.messages.Message> converted = mapper.convert(
                List.of(
                        LlmMessage.builder()
                                .role(RoleType.ASSISTANT)
                                .content("")
                                .providerStateJson(hydrated.get(0).getProviderStateJson())
                                .toolCalls(List.of(LlmToolCall.builder()
                                        .id("call-hitl")
                                        .type("function")
                                        .name("AskUserQuestion")
                                        .arguments("{\"question\":\"继续吗\"}")
                                        .build()))
                                .build(),
                        LlmMessage.builder()
                                .role(RoleType.TOOL)
                                .content("用户回答：继续")
                                .toolCallId("call-hitl")
                                .build()),
                settings);

        Assert.assertEquals(2, converted.size());
        AssistantMessage restored = (AssistantMessage) converted.get(0);
        int reasoningIndex = -1;
        int toolCallIndex = -1;
        for (int i = 0; i < restored.getParts().size(); i++) {
            if (restored.getParts().get(i) instanceof ReasoningPart) {
                reasoningIndex = i;
            }
            if (restored.getParts().get(i) instanceof ToolCallPart) {
                toolCallIndex = i;
            }
        }
        Assert.assertTrue(reasoningIndex >= 0);
        Assert.assertTrue(toolCallIndex > reasoningIndex);
        Assert.assertTrue(converted.get(1) instanceof ToolResponseMessage);
        Assert.assertEquals("call-hitl",
                ((ToolResponseMessage) converted.get(1)).getResponses().get(0).id());
    }

    @Test(expected = IllegalStateException.class)
    public void resumeFailsClosedWhenStoredResponsesStateBelongsToAnotherModel() {
        ResponsesContinuationCodec codec = new ResponsesContinuationCodec();
        String providerState = codec.capture(responseWithReasoningAndToolCall(), settings());

        SpringAiMessageMapper mapper = new SpringAiMessageMapper();
        setField(mapper, "responsesContinuationCodec", codec);
        setField(mapper, "cuteConfig", new CuteConfig());
        mapper.convert(List.of(LlmMessage.builder()
                        .role(RoleType.ASSISTANT)
                        .providerStateJson(providerState)
                        .build()),
                LLMSettings.builder()
                        .apiId("api-1")
                        .model("gpt-other")
                        .apiMode(ApiMode.RESPONSES.value())
                        .build());
    }

    private static ChatResponse responseWithReasoningAndToolCall() {
        AssistantMessage output = AssistantMessage.builder()
                .parts(List.of(
                        new ReasoningPart("先确认用户意图", "summary",
                                new OpaquePayload("openai.responses", "encrypted_content", "opaque-reasoning"),
                                Map.of("itemId", "rs-1")),
                        new ToolCallPart(
                                new AssistantMessage.ToolCall(
                                        "call-hitl", "function", "AskUserQuestion",
                                        "{\"question\":\"继续吗\"}"),
                                new OpaquePayload("openai.responses", "function_call", "opaque-tool"),
                                Map.of("itemId", "fc-1"))))
                .build();
        return new ChatResponse(List.of(new Generation(output)));
    }

    private static LLMSettings settings() {
        return LLMSettings.builder()
                .apiId("api-1")
                .model("gpt-main")
                .apiMode(ApiMode.RESPONSES.value())
                .build();
    }

    private static void setField(Object target, String name, Object value) {
        try {
            Field field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }
}
