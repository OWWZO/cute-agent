package org.wwz.ai.infrastructure.memory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;
import org.wwz.ai.domain.agent.ledger.entity.LlmUsageSummary;
import org.wwz.ai.domain.agent.memory.WorkingMemoryMessage;
import org.wwz.ai.domain.agent.memory.WorkingMemoryTurn;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.infrastructure.cute.service.impl.SessionWorkingMemoryServiceImpl;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryMessageDao;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryTurnDao;

import java.util.List;
import java.util.Map;

/**
 * 续接状态是附属信息：它查询失败不能把整段历史清空。
 */
public class SessionWorkingMemoryProviderStateIsolationTest {

    @Test
    public void providerStateFailureKeepsHistory() {
        SessionWorkingMemoryServiceImpl service = new SessionWorkingMemoryServiceImpl(
                new Turns(), new Messages(), new ExplodingLedger());

        List<Message> messages = service.loadReadyMessages("session-1", "main", "request-current");

        Assert.assertEquals("续接状态查询失败不能影响历史消息", 2, messages.size());
        Assert.assertEquals("第一轮提问", messages.get(0).getContent());
    }

    private static final class Turns implements IWorkingMemoryTurnDao {
        @Override public int insertTurn(WorkingMemoryTurn turn) { return 1; }
        @Override public Integer selectMaxTurnSeq(String sessionId, String memoryScope) { return 1; }
        @Override public WorkingMemoryTurn selectByRequestId(String requestId) { return null; }
        @Override public WorkingMemoryTurn selectLatestReadyTurn(String sessionId, String memoryScope) { return null; }
        @Override public int updateTurnStats(Long id, int messageCount, int tokenEstimate,
                                             java.time.LocalDateTime finishedAt) { return 0; }
        @Override public List<WorkingMemoryTurn> selectReadyBySessionIdAndScope(String sessionId, String memoryScope) {
            return List.of(WorkingMemoryTurn.builder().id(7L).sessionId(sessionId).memoryScope(memoryScope).build());
        }
        @Override public int markReadyInvalidBySessionIdAndScope(String sessionId, String memoryScope) { return 0; }
    }

    private static final class Messages implements IWorkingMemoryMessageDao {
        @Override public Integer selectMaxSeqNo(Long turnId) { return null; }
        @Override public int countByRunId(Long runId) { return 0; }
        @Override public int batchInsertMessages(List<WorkingMemoryMessage> records) { return records.size(); }
        @Override public List<WorkingMemoryMessage> selectBySessionIdOrdered(String sessionId) { return List.of(); }
        @Override public List<WorkingMemoryMessage> selectByTurnIds(List<Long> turnIds) {
            return List.of(
                    WorkingMemoryMessage.builder()
                            .turnId(7L).seqNo(0).role("USER").content("第一轮提问")
                            .originMessageKey("llm:11").build(),
                    WorkingMemoryMessage.builder()
                            .turnId(7L).seqNo(1).role("ASSISTANT").content("第一轮回答")
                            .originMessageKey("llm:12").build());
        }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> searchFullTextBySession(
                String sessionId, String query, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> searchFullTextByUserId(
                String userId, String query, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> scanBySession(
                String sessionId, String query, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> scanByUserId(
                String userId, String query, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.infrastructure.dao.cute.WorkingMemoryTermScanHit> scanTerms(
                String userId, String sessionId,
                List<org.wwz.ai.infrastructure.dao.cute.WorkingMemoryTermScanTerm> terms,
                List<String> roles) { return List.of(); }
        @Override public org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage selectScrollAnchor(
                String sessionId, long messageId) { return null; }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectScrollBefore(
                String sessionId, long messageId, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectScrollAfter(
                String sessionId, long messageId, int limit, List<String> roles) { return List.of(); }
        @Override public List<org.wwz.ai.domain.agent.memory.WorkingMemorySearchMessage> selectHistoryBySession(
                String sessionId) { return List.of(); }
        @Override public List<Map<String, Object>> selectRecentSessions(String userId, int limit) { return List.of(); }
        @Override public List<Map<String, Object>> selectSessionSummaries(List<String> sessionIds) { return List.of(); }
        @Override public Map<String, Object> selectSessionSummary(String sessionId) { return Map.of(); }
    }

    private static final class ExplodingLedger implements ILlmInvocationLedgerDao {
        @Override public int insertLlmInvocation(LlmInvocation invocation) { return 1; }
        @Override public int updateLlmInvocationFinish(LlmInvocation invocation) { return 1; }
        @Override public int updateLlmInvocationReconcileFinish(LlmInvocation invocation) { return 0; }
        @Override public List<LlmInvocation> queryOrphanedRunningLlmInvocations(
                java.time.LocalDateTime startedBefore, int limit) { return List.of(); }
        @Override public LlmInvocation queryById(Long id) { return null; }
        @Override public List<LlmInvocation> queryByRunId(Long runId) { return List.of(); }
        @Override public List<LlmInvocation> queryByRunIds(List<Long> runIds) { return List.of(); }
        @Override public List<LlmUsageSummary> queryUsageSummariesByRunIds(List<Long> runIds) { return List.of(); }
        @Override public List<LlmInvocation> queryProviderStatesByIds(List<Long> ids) {
            throw new IllegalStateException("ledger unavailable");
        }
        @Override public int clearProviderStateByRunId(Long runId) { return 0; }
    }
}
