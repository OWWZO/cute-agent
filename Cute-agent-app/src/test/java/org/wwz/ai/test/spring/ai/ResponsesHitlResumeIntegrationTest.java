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
import org.wwz.ai.domain.agent.memory.SessionContextChainService;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.ContextMessageProjector;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.infrastructure.cute.service.impl.SessionContextChainServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IContextChainDao;
import org.wwz.ai.infrastructure.dao.cute.IContextCompactionDao;
import org.wwz.ai.infrastructure.llm.springai.ResponsesContinuationCodec;
import org.wwz.ai.infrastructure.llm.springai.SpringAiMessageMapper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Responses HITL resume 的跨层契约：
 * provider opaque state 从响应捕获、经过 context chain 持久化/恢复，再被下一轮请求原样还原。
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
                        .build()), "llm:17");

        ContextMessageProjector projector = new ContextMessageProjector();
        List<ContextChainMessage> persisted = projector.project(
                List.of(
                        assistant,
                        Message.toolMessage("用户回答：继续", "call-hitl", null)),
                "session-hitl", "request-resume", 1L);
        Assert.assertEquals("llm:17", persisted.get(0).getOriginMessageKey());

        InMemoryMemory memory = new InMemoryMemory();
        SessionContextChainService service = new SessionContextChainServiceImpl(
                memory.chainDao, memory.compactionDao, memory.llmDao);
        Assert.assertTrue(service.persistTurn("session-hitl", "request-resume", 1L, "react", List.of(assistant,
                        Message.toolMessage("用户回答：继续", "call-hitl", null))));
        memory.llmDao.states.put(17L, providerState);

        List<Message> hydrated = service.loadReadyMessages("session-hitl",
                "request-next");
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

    /** 捕获 append 的双写并按装配口径回放，验证 HITL resume 按 seq 范围装配。 */
    private static final class InMemoryMemory {
        private final List<ContextChainMessage> rows = new ArrayList<>();
        private final Map<String, Object[]> bodies = new LinkedHashMap<>();
        private final IContextCompactionDao compactionDao =
                org.mockito.Mockito.mock(IContextCompactionDao.class);
        private final IContextChainDao chainDao = buildChainDao();
        private final InMemoryLlmDao llmDao = new InMemoryLlmDao();

        private IContextChainDao buildChainDao() {
            IContextChainDao dao = org.mockito.Mockito.mock(IContextChainDao.class);
            org.mockito.Mockito.when(dao.queryAgentIdentity(org.mockito.ArgumentMatchers.anyString()))
                    .thenReturn(Map.of("agentId", "agent-hitl", "ownerUserId", "root"));
            org.mockito.Mockito.when(dao.lockCurrentContextSeq(org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(invocation -> (long) rows.size());
            org.mockito.Mockito.when(dao.insertRuntimeMessage(
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.anyInt(), org.mockito.ArgumentMatchers.anyString()))
                    .thenAnswer(invocation -> {
                        bodies.put(invocation.getArgument(0), invocation.getArguments());
                        return 1;
                    });
            org.mockito.Mockito.when(dao.insertContextItem(
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyLong(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyInt(),
                            org.mockito.ArgumentMatchers.any()))
                    .thenAnswer(invocation -> {
                        Object[] body = bodies.get(invocation.getArgument(8));
                        com.alibaba.fastjson.JSONObject variant =
                                ContextMessageProjector.parseVariant(invocation.getArgument(12));
                        rows.add(ContextChainMessage.builder()
                                .contextItemId(invocation.getArgument(0))
                                .ownerUserId(invocation.getArgument(1))
                                .sessionId(invocation.getArgument(2))
                                .agentId(invocation.getArgument(3))
                                .seq(invocation.getArgument(4))
                                .itemKind(invocation.getArgument(5))
                                .requestId(invocation.getArgument(6))
                                .runId(invocation.getArgument(7))
                                .role(String.valueOf(invocation.getArgument(9)).toUpperCase(
                                        java.util.Locale.ROOT))
                                .content(body == null ? null : (String) body[8])
                                .contentBlocksJson(body == null ? null : (String) body[9])
                                .messageKind(variant == null ? null
                                        : variant.getString("messageKind"))
                                .visibility(variant == null ? null
                                        : variant.getString("visibility"))
                                .originMessageKey(variant == null ? null
                                        : variant.getString("originMessageKey"))
                                .reasoningContent(variant == null ? null
                                        : variant.getString("reasoningContent"))
                                .toolCallId(variant == null ? null
                                        : variant.getString("toolCallId"))
                                .toolCallsJson(variant == null ? null
                                        : variant.getString("toolCallsJson"))
                                .variantJson(invocation.getArgument(12))
                                .tokenEstimate(invocation.getArgument(13))
                                .build());
                        return 1;
                    });
            org.mockito.Mockito.when(dao.selectAssemblyRows(
                            org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString(),
                            org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.any(),
                            org.mockito.ArgumentMatchers.any()))
                    .thenAnswer(invocation -> {
                        String currentRequestId = invocation.getArgument(4);
                        return rows.stream()
                                .filter(row -> currentRequestId == null
                                        || !currentRequestId.equals(row.getRequestId()))
                                .sorted(java.util.Comparator.comparing(ContextChainMessage::getSeq))
                                .toList();
                    });
            return dao;
        }
    }

    private static final class InMemoryLlmDao implements ILlmInvocationLedgerDao {
        private final Map<Long, String> states = new LinkedHashMap<>();

        @Override
        public List<LlmInvocation> queryOrphanedRunningLlmInvocations(
                java.time.LocalDateTime startedBefore, int limit) {
            return List.of();
        }

        @Override
        public int updateLlmInvocationReconcileFinish(LlmInvocation invocation) {
            return 0;
        }

        @Override
        public int insertLlmInvocation(LlmInvocation invocation) {
            return 1;
        }

        @Override
        public int updateLlmInvocationFinish(LlmInvocation invocation) {
            return 1;
        }

        @Override
        public LlmInvocation queryById(Long id) {
            return null;
        }

        @Override
        public List<LlmInvocation> queryByRunId(Long runId) {
            return List.of();
        }

        @Override
        public List<LlmInvocation> queryByRunIds(List<Long> runIds) {
            return List.of();
        }

        @Override
        public List<org.wwz.ai.domain.agent.ledger.entity.LlmUsageSummary> queryUsageSummariesByRunIds(
                List<Long> runIds) {
            return List.of();
        }

        @Override
        public List<LlmInvocation> queryProviderStatesByIds(List<Long> ids) {
            List<LlmInvocation> result = new ArrayList<>();
            for (Long id : ids) {
                if (states.containsKey(id)) {
                    result.add(LlmInvocation.builder()
                            .id(id)
                            .providerStateJson(states.get(id))
                            .build());
                }
            }
            return result;
        }

        @Override
        public int clearProviderStateByRunId(Long runId) {
            int size = states.size();
            states.clear();
            return size;
        }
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
