package org.wwz.ai.test.domain.askuser;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.AskUserQuestionToolInvocationProjector;
import org.wwz.ai.domain.agent.runtime.stream.AgentStreamAccumulator;
import org.wwz.ai.domain.agent.runtime.askuser.IUserQuestionRepository;
import org.wwz.ai.domain.agent.runtime.askuser.UserQuestionRecord;

import java.util.List;
import java.util.Map;
import java.util.Optional;

public class AskUserQuestionToolInvocationProjectorTest {

    @Test
    public void projectsQuestionInputAndAnswerAsAskUserEvent() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(3L)
                .toolCallId("tool-call-ask-001")
                .toolName("AskUserQuestion")
                .inputJson("{\"questions\":[{\"question\":\"选框架？\",\"options\":[{\"label\":\"React\"}]}]}")
                .modelContentJson(ModelContent.text("{\"questions\":[{\"question\":\"选框架？\",\"options\":[{\"label\":\"React\"}]}],\"answers\":{\"选框架？\":\"React\"},\"questionId\":\"uq_1\"}").toJson())
                .build();

        List<ProjectedReplayEvent> events = new AskUserQuestionToolInvocationProjector()
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> response = castMap(events.get(0).getResultMap());
        Map<String, Object> payload = response;
        Assert.assertEquals("ask_user_question", payload.get("messageType"));
        Assert.assertEquals("answered", payload.get("status"));
        Assert.assertEquals("uq_1", payload.get("questionId"));
        Assert.assertTrue(payload.get("input") instanceof Map);
        Assert.assertEquals("React", castMap(payload.get("answers")).get("选框架？"));
    }

    @Test
    public void usesPersistedAnsweredStateWhenOriginalObservationIsWaiting() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .toolCallId("tool-call-ask-002")
                .toolName("AskUserQuestion")
                .inputJson("{\"questions\":[{\"question\":\"选框架？\"}]}")
                .modelContentJson(ModelContent.text("{\"questions\":[{\"question\":\"选框架？\"}],\"status\":\"waiting_user_input\",\"questionId\":\"uq_2\"}").toJson())
                .build();
        IUserQuestionRepository repository = new IUserQuestionRepository() {
            @Override
            public Optional<UserQuestionRecord> findByQuestionId(String questionId) {
                return Optional.of(UserQuestionRecord.builder()
                        .questionId(questionId)
                        .status("ANSWERED")
                        .answers(Map.of("选框架？", "React"))
                        .questions(List.of(Map.of("question", "选框架？")))
                        .build());
            }

            @Override public boolean insertIfAbsent(UserQuestionRecord record) { return true; }
            @Override public Optional<UserQuestionRecord> findByResumeRequestId(String resumeRequestId) { return Optional.empty(); }
            @Override public List<UserQuestionRecord> listOpenBySessionId(String sessionId) { return List.of(); }
            @Override public boolean hasOpenBySessionId(String sessionId) { return false; }
            @Override public boolean casAnswerPending(String questionId, String userId, Map<String, String> answers, String resumeRequestId) { return false; }
            @Override public boolean casClaimResume(String resumeRequestId, String userId) { return false; }
            @Override public boolean markStatus(String questionId, String status) { return false; }
            @Override public boolean casCancel(String questionId, String userId) { return false; }
        };

        List<ProjectedReplayEvent> events = new AskUserQuestionToolInvocationProjector(repository)
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> response = castMap(events.get(0).getResultMap());
        Map<String, Object> payload = response;
        Assert.assertEquals("answered", payload.get("status"));
        Assert.assertEquals("React", castMap(payload.get("answers")).get("选框架？"));
    }

    @Test
    public void findsPersistedStateByToolInvocationWhenWaitingObservationHasNoQuestionId() {
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(7L)
                .sessionId("s1")
                .toolCallId("tool-call-ask-003")
                .toolName("AskUserQuestion")
                .inputJson("{\"questions\":[{\"question\":\"选框架？\"}]}")
                .modelContentJson(ModelContent.text("{\"status\":\"waiting_user_input\"}").toJson())
                .build();
        UserQuestionRecord persisted = UserQuestionRecord.builder()
                .questionId("uq_3")
                .toolInvocationId(7L)
                .status("ANSWERED")
                .answers(Map.of("选框架？", "React"))
                .questions(List.of(Map.of("question", "选框架？")))
                .build();
        IUserQuestionRepository repository = new IUserQuestionRepository() {
            @Override public Optional<UserQuestionRecord> findByQuestionId(String questionId) { return Optional.empty(); }
            @Override public boolean insertIfAbsent(UserQuestionRecord record) { return true; }
            @Override public Optional<UserQuestionRecord> findByResumeRequestId(String resumeRequestId) { return Optional.empty(); }
            @Override public List<UserQuestionRecord> listOpenBySessionId(String sessionId) { return List.of(persisted); }
            @Override public boolean hasOpenBySessionId(String sessionId) { return false; }
            @Override public boolean casAnswerPending(String questionId, String userId, Map<String, String> answers, String resumeRequestId) { return false; }
            @Override public boolean casClaimResume(String resumeRequestId, String userId) { return false; }
            @Override public boolean markStatus(String questionId, String status) { return false; }
            @Override public boolean casCancel(String questionId, String userId) { return false; }
        };

        List<ProjectedReplayEvent> events = new AskUserQuestionToolInvocationProjector(repository)
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Map<String, Object> response = castMap(events.get(0).getResultMap());
        Map<String, Object> payload = response;
        Assert.assertEquals("answered", payload.get("status"));
        Assert.assertEquals("uq_3", payload.get("questionId"));
        Assert.assertEquals("React", castMap(payload.get("answers")).get("选框架？"));
    }

    @Test
    public void replaySurvivesWhenYieldStateLookupThrows() {
        // 历史回放不能因附属状态读失败而中断：读不到就按 observation 里的痕迹投影
        ToolInvocationView invocation = ToolInvocationView.builder()
                .id(9L)
                .sessionId("s-boom")
                .toolCallId("tool-call-ask-009")
                .toolName("AskUserQuestion")
                .inputJson("{\"questions\":[{\"question\":\"选框架？\"}]}")
                .modelContentJson(ModelContent.text("{\"questionId\":\"uq_9\",\"status\":\"waiting_user_input\"}").toJson())
                .build();
        IUserQuestionRepository repository = new IUserQuestionRepository() {
            @Override public Optional<UserQuestionRecord> findByQuestionId(String questionId) {
                throw new IllegalStateException("ledger read failed");
            }
            @Override public boolean insertIfAbsent(UserQuestionRecord record) { return true; }
            @Override public Optional<UserQuestionRecord> findByResumeRequestId(String resumeRequestId) { return Optional.empty(); }
            @Override public List<UserQuestionRecord> listOpenBySessionId(String sessionId) {
                throw new IllegalStateException("ledger read failed");
            }
            @Override public boolean hasOpenBySessionId(String sessionId) { return false; }
            @Override public boolean casAnswerPending(String questionId, String userId, Map<String, String> answers, String resumeRequestId) { return false; }
            @Override public boolean casClaimResume(String resumeRequestId, String userId) { return false; }
            @Override public boolean markStatus(String questionId, String status) { return false; }
            @Override public boolean casCancel(String questionId, String userId) { return false; }
        };

        List<ProjectedReplayEvent> events = new AskUserQuestionToolInvocationProjector(repository)
                .project(invocation, List.of(), new AgentStreamAccumulator());

        Assert.assertEquals(1, events.size());
        Map<String, Object> payload = castMap(events.get(0).getResultMap());
        Assert.assertEquals("ask_user_question", payload.get("messageType"));
        Assert.assertEquals("pending", payload.get("status"));
        Assert.assertEquals("uq_9", payload.get("questionId"));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> castMap(Object value) {
        return (Map<String, Object>) value;
    }
}
