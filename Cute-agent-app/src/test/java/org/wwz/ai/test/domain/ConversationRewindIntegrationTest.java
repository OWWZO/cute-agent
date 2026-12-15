package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.conversation.ConversationRewindApplicationService;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunFinishRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunStartRecord;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;

import java.time.LocalDateTime;

/**
 * 撤销后的会话汇总重算：标题来源、剩余轮次与最后活跃时间必须一致。
 */
public class ConversationRewindIntegrationTest {

    @Test
    public void rewindRestoresFirstInputTitleFromRemainingRuns() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime firstStarted = LocalDateTime.of(2026, 5, 2, 10, 0);
        LocalDateTime firstFinished = firstStarted.plusMinutes(1);
        LocalDateTime secondStarted = LocalDateTime.of(2026, 5, 2, 11, 0);
        Long firstRun = createFinishedRun(ctx, "req-1", "s1", "turn-1", "第一个问题", firstStarted, firstFinished);
        Long secondRun = createFinishedRun(ctx, "req-2", "s1", "turn-2", "第二个问题",
                secondStarted, secondStarted.plusMinutes(1));
        Assert.assertNotNull(firstRun);
        Assert.assertNotNull(secondRun);

        DialogueSession session = sessionInStore(ctx, "s1");
        session.setTitle("AI 生成标题");
        session.setTitleSource("generated");
        session.setTitleRequestId("req-2");
        session.setTitleGeneratedAt(secondStarted.plusMinutes(2));

        ConversationRewindApplicationService service =
                new ConversationRewindApplicationService(ctx.readRepository, ctx.writeRepository);
        service.rewindLastTurn("s1", "req-2");

        DialogueSession updated = ctx.sessionDao.queryBySessionId("s1");
        Assert.assertEquals("第一个问题", updated.getTitle());
        Assert.assertEquals("first_input", updated.getTitleSource());
        Assert.assertNull(updated.getTitleRequestId());
        Assert.assertNull(updated.getTitleGeneratedAt());
        Assert.assertEquals(Integer.valueOf(1), updated.getRunCount());
        Assert.assertEquals(firstFinished, updated.getLastActiveAt());
        Assert.assertEquals(updated.getLastActiveAt(), updated.getUpdateTime());
    }

    @Test
    public void rewindLastRemainingTurnResetsGeneratedTitleToDefault() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime started = LocalDateTime.of(2026, 5, 2, 10, 0);
        createFinishedRun(ctx, "req-only", "s2", "turn-only", "唯一的问题", started, started.plusMinutes(1));
        DialogueSession session = sessionInStore(ctx, "s2");
        session.setTitle("AI 生成标题");
        session.setTitleSource("generated");
        session.setTitleRequestId("req-only");
        session.setTitleGeneratedAt(started.plusMinutes(2));

        ConversationRewindApplicationService service =
                new ConversationRewindApplicationService(ctx.readRepository, ctx.writeRepository);
        service.rewindLastTurn("s2", "req-only");

        DialogueSession updated = ctx.sessionDao.queryBySessionId("s2");
        Assert.assertEquals(ExecutionLedgerConstants.DEFAULT_SESSION_TITLE, updated.getTitle());
        Assert.assertEquals("default", updated.getTitleSource());
        Assert.assertEquals(Integer.valueOf(0), updated.getRunCount());
        Assert.assertNull(updated.getTitleRequestId());
        Assert.assertNull(updated.getTitleGeneratedAt());
    }

    @Test
    public void rewindKeepsCustomTitleAndSource() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ctx = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        LocalDateTime started = LocalDateTime.of(2026, 5, 2, 10, 0);
        createFinishedRun(ctx, "req-custom", "s3", "turn-custom", "原始问题", started, started.plusMinutes(1));
        DialogueSession session = sessionInStore(ctx, "s3");
        session.setTitle("用户自定义标题");
        session.setTitleSource("custom");

        ConversationRewindApplicationService service =
                new ConversationRewindApplicationService(ctx.readRepository, ctx.writeRepository);
        service.rewindLastTurn("s3", "req-custom");

        DialogueSession updated = ctx.sessionDao.queryBySessionId("s3");
        Assert.assertEquals("用户自定义标题", updated.getTitle());
        Assert.assertEquals("custom", updated.getTitleSource());
    }

    private Long createFinishedRun(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                   String requestId,
                                   String sessionId,
                                   String turnId,
                                   String query,
                                   LocalDateTime startedAt,
                                   LocalDateTime finishedAt) {
        Long runId = ctx.recorder.createRun(DialogueRunStartRecord.builder()
                .runUid(requestId)
                .requestId(requestId)
                .turnId(turnId)
                .sessionId(sessionId)
                .userId("user-test")
                .entryAgent(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                .queryText(query)
                .startedAt(startedAt)
                .build());
        ctx.recorder.finishRun(DialogueRunFinishRecord.builder()
                .runId(runId)
                .requestId(requestId)
                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                .finalSummaryText("完成:" + requestId)
                .finishedAt(finishedAt)
                .build());
        return runId;
    }

    private DialogueSession sessionInStore(ExecutionLedgerFixtureFactory.LedgerTestContext ctx,
                                          String sessionId) {
        return ctx.store.sessions.values().stream()
                .filter(session -> sessionId.equals(session.getSessionId()))
                .findFirst()
                .orElseThrow();
    }
}
