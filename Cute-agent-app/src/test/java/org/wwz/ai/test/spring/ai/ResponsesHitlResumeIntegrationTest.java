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
import org.wwz.ai.domain.agent.memory.SessionWorkingMemoryService;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryProjector;
import org.wwz.ai.domain.agent.memory.WorkingMemoryScopes;
import org.wwz.ai.domain.agent.memory.WorkingMemoryTurn;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmToolCall;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.infrastructure.cute.service.impl.SessionWorkingMemoryServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryMessageDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryTurnDao;
import org.wwz.ai.infrastructure.llm.springai.ResponsesContinuationCodec;
import org.wwz.ai.infrastructure.llm.springai.SpringAiMessageMapper;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.LinkedHashMap;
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
                        .build()), "llm:17");

        WorkingMemoryProjector projector = new WorkingMemoryProjector();
        List<WorkingMemoryMessage> persisted = projector.project(
                List.of(
                        assistant,
                        Message.toolMessage("用户回答：继续", "call-hitl", null)),
                "session-hitl", "request-resume", 1L);
        Assert.assertEquals("llm:17", persisted.get(0).getOriginMessageKey());

        InMemoryMemory memory = new InMemoryMemory();
        SessionWorkingMemoryService service = new SessionWorkingMemoryServiceImpl(
                memory.turnDao, memory.messageDao, memory.llmDao);
        Assert.assertTrue(service.persistTurn("session-hitl", WorkingMemoryScopes.MAIN,
                "request-resume", 1L, "react", List.of(assistant,
                        Message.toolMessage("用户回答：继续", "call-hitl", null))));
        memory.llmDao.states.put(17L, providerState);

        List<Message> hydrated = service.loadReadyMessages("session-hitl",
                WorkingMemoryScopes.MAIN, "request-next");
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

    private static final class InMemoryMemory {
        private final List<WorkingMemoryTurn> turns = new ArrayList<>();
        private final Map<Long, List<WorkingMemoryMessage>> rows = new LinkedHashMap<>();
        private final IWorkingMemoryTurnDao turnDao = new IWorkingMemoryTurnDao() {
            @Override
            public int insertTurn(WorkingMemoryTurn turn) {
                turn.setId((long) turns.size() + 1);
                turns.add(turn);
                return 1;
            }

            @Override
            public Integer selectMaxTurnSeq(String sessionId, String memoryScope) {
                return turns.stream()
                        .filter(turn -> sessionId.equals(turn.getSessionId())
                                && memoryScope.equals(turn.getMemoryScope()))
                        .map(WorkingMemoryTurn::getTurnSeq)
                        .max(Integer::compareTo)
                        .orElse(null);
            }

            @Override
            public WorkingMemoryTurn selectByRequestId(String requestId) {
                return turns.stream()
                        .filter(turn -> requestId.equals(turn.getRequestId()))
                        .findFirst()
                        .orElse(null);
            }

            @Override
            public WorkingMemoryTurn selectLatestReadyTurn(String sessionId, String memoryScope) {
                return turns.stream()
                        .filter(turn -> sessionId.equals(turn.getSessionId())
                                && memoryScope.equals(turn.getMemoryScope())
                                && turn.getStatus() == WorkingMemoryTurn.STATUS_READY)
                        .max(java.util.Comparator.comparing(WorkingMemoryTurn::getTurnSeq))
                        .orElse(null);
            }

            @Override
            public int updateTurnStats(Long id, int messageCount, int tokenEstimate,
                                       java.time.LocalDateTime finishedAt) {
                for (WorkingMemoryTurn turn : turns) {
                    if (id.equals(turn.getId())) {
                        turn.setMessageCount(messageCount);
                        turn.setTokenEstimate(tokenEstimate);
                        turn.setFinishedAt(finishedAt);
                        return 1;
                    }
                }
                return 0;
            }

            @Override
            public List<WorkingMemoryTurn> selectReadyBySessionIdAndScope(String sessionId, String memoryScope) {
                return turns.stream()
                        .filter(turn -> sessionId.equals(turn.getSessionId())
                                && memoryScope.equals(turn.getMemoryScope())
                                && turn.getStatus() == WorkingMemoryTurn.STATUS_READY)
                        .toList();
            }

            @Override
            public int markReadyInvalidBySessionIdAndScope(String sessionId, String memoryScope) {
                int updated = 0;
                for (WorkingMemoryTurn turn : turns) {
                    if (sessionId.equals(turn.getSessionId())
                            && memoryScope.equals(turn.getMemoryScope())
                            && turn.getStatus() == WorkingMemoryTurn.STATUS_READY) {
                        turn.setStatus(WorkingMemoryTurn.STATUS_INVALID);
                        updated++;
                    }
                }
                return updated;
            }
        };
        private final IWorkingMemoryMessageDao messageDao = new IWorkingMemoryMessageDao() {
            @Override
            public Integer selectMaxSeqNo(Long turnId) {
                return rows.getOrDefault(turnId, List.of()).stream()
                        .map(WorkingMemoryMessage::getSeqNo)
                        .max(Integer::compareTo)
                        .orElse(null);
            }

            @Override
            public int countByRunId(Long runId) {
                return (int) rows.values().stream()
                        .flatMap(List::stream)
                        .filter(row -> runId.equals(row.getRunId()))
                        .count();
            }

            @Override
            public int batchInsertMessages(List<WorkingMemoryMessage> records) {
                for (WorkingMemoryMessage row : records) {
                    rows.computeIfAbsent(row.getTurnId(), ignored -> new ArrayList<>()).add(row);
                }
                return records.size();
            }

            @Override
            public List<WorkingMemoryMessage> selectBySessionIdOrdered(String sessionId) {
                return List.of();
            }

            @Override
            public List<WorkingMemoryMessage> selectByTurnIds(List<Long> turnIds) {
                List<WorkingMemoryMessage> result = new ArrayList<>();
                for (Long turnId : turnIds) {
                    result.addAll(rows.getOrDefault(turnId, List.of()));
                }
                return result;
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> searchFullTextBySession(
                    String sessionId, String query, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> searchFullTextByUserId(
                    String userId, String query, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> scanBySession(
                    String sessionId, String query, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> scanByUserId(
                    String userId, String query, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.infrastructure.dao.cute.WorkingMemoryTermScanHit> scanTerms(
                    String userId, String sessionId,
                    List<org.wwz.ai.infrastructure.dao.cute.WorkingMemoryTermScanTerm> terms,
                    List<String> roles) {
                return List.of();
            }

            @Override
            public org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage selectScrollAnchor(
                    String sessionId, long messageId) {
                return null;
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectScrollBefore(
                    String sessionId, long messageId, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectScrollAfter(
                    String sessionId, long messageId, int limit, List<String> roles) {
                return List.of();
            }

            @Override
            public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectHistoryBySession(
                    String sessionId) {
                return List.of();
            }

            @Override
            public List<Map<String, Object>> selectRecentSessions(String userId, int limit) {
                return List.of();
            }

            @Override
            public List<Map<String, Object>> selectSessionSummaries(List<String> sessionIds) {
                return List.of();
            }

            @Override
            public Map<String, Object> selectSessionSummary(String sessionId) {
                return Map.of();
            }
        };
        private final InMemoryLlmDao llmDao = new InMemoryLlmDao();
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
