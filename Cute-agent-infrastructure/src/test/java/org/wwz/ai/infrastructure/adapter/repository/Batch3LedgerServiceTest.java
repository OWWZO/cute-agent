package org.wwz.ai.infrastructure.adapter.repository;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.infrastructure.dao.cute.IRuntimeLedgerDao;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * spec 034 第 3 批 T036：子 Agent 唤醒轮次/审批沿用、指导排队合并、
 * 恢复判定、跨 owner 查询带 owner 条件、整树取消范围。
 */
public class Batch3LedgerServiceTest {

    @Test
    public void wakeIncrementsRunNoAndReusesPreviousApproval() {
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.queryMaxSpawnRunNo("child-1")).thenReturn(2);
        Batch3LedgerService service = new Batch3LedgerService(dao);

        int runNo = service.wakeSpawn("owner-1", "parent-1", "child-1",
                "sess-parent", "sess-child", "req-p", "req-c", "general", "继续做");

        Assert.assertEquals(3, runNo);
        ArgumentCaptor<Integer> runNoCaptor = ArgumentCaptor.forClass(Integer.class);
        ArgumentCaptor<Integer> reuseCaptor = ArgumentCaptor.forClass(Integer.class);
        verify(dao).insertSpawn(anyString(), eq("owner-1"), eq("parent-1"), eq("child-1"),
                eq("sess-parent"), eq("sess-child"), eq("req-p"), eq("req-c"),
                isNull(), eq("general"), eq("继续做"), eq("running"),
                runNoCaptor.capture(), reuseCaptor.capture());
        Assert.assertEquals(Integer.valueOf(3), runNoCaptor.getValue());
        Assert.assertEquals(Integer.valueOf(2), reuseCaptor.getValue());
    }

    @Test
    public void firstSpawnHasNoApprovalReuse() {
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.queryMaxSpawnRunNo("child-new")).thenReturn(null);
        Batch3LedgerService service = new Batch3LedgerService(dao);

        int runNo = service.wakeSpawn("owner-1", "parent-1", "child-new",
                "sess-parent", "sess-child", "req-p", "req-c", "general", "首派");

        Assert.assertEquals(1, runNo);
        verify(dao).insertSpawn(anyString(), eq("owner-1"), eq("parent-1"), eq("child-new"),
                eq("sess-parent"), eq("sess-child"), eq("req-p"), eq("req-c"),
                isNull(), eq("general"), eq("首派"), eq("running"), eq(1), isNull());
    }

    @Test
    public void guidanceQueueReturnsPositionAndDrainMergesOnce() {
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.countQueuedGuidance("sess-1", "child-1")).thenReturn(2);
        when(dao.queryQueuedGuidance("sess-1", "child-1")).thenReturn(List.of(
                Map.of("legacy_id", 11L, "payload_json", "{\"guidance\":\"先查日志\"}"),
                Map.of("legacy_id", 12L, "payload_json", "{\"guidance\":\"再改配置\"}")));
        Batch3LedgerService service = new Batch3LedgerService(dao);

        Assert.assertEquals(2, service.queueGuidance("owner-1", "sess-1", "child-1", "再改配置"));
        String merged = service.drainMergedGuidance("sess-1", "child-1");
        Assert.assertNotNull(merged);
        Assert.assertTrue(merged.contains("先查日志"));
        Assert.assertTrue(merged.contains("再改配置"));
        verify(dao).markGuidanceMerged(List.of(11L, 12L));
    }

    @Test
    public void drainGuidanceForAgentMergesQueuedWithoutSession() {
        // 运行中子 Agent loop 边界按 agentId drain，不依赖 send_message/父会话。
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.queryQueuedGuidanceByAgent("child-1")).thenReturn(List.of(
                Map.of("legacy_id", 21L, "payload_json", "{\"guidance\":\"先停手查日志\"}"),
                Map.of("legacy_id", 22L, "payload_json", "{\"guidance\":\"再改配置\"}")));
        Batch3LedgerService service = new Batch3LedgerService(dao);

        String merged = service.drainMergedGuidanceForAgent("child-1");

        Assert.assertNotNull(merged);
        Assert.assertTrue(merged.contains("先停手查日志"));
        Assert.assertTrue(merged.contains("再改配置"));
        verify(dao).markGuidanceMerged(List.of(21L, 22L));
        Assert.assertNull(service.drainMergedGuidanceForAgent(" "));
    }

    @Test
    public void mergeGuidanceSingleReturnsOriginal() {
        Assert.assertEquals("只有一条", Batch3LedgerService.mergeGuidanceTexts(List.of("只有一条")));
        Assert.assertNull(Batch3LedgerService.mergeGuidanceTexts(List.of()));
    }

    @Test
    public void recoveryDecisionCoversTerminalLeaseAndGeneration() {
        LocalDateTime now = LocalDateTime.of(2027, 1, 1, 0, 0);
        Assert.assertEquals(org.wwz.ai.domain.agent.ledger.RecoveryDecision.TERMINAL,
                org.wwz.ai.domain.agent.ledger.RecoveryDecision.decide("completed", null, null, now, 1, 1));
        Assert.assertEquals(org.wwz.ai.domain.agent.ledger.RecoveryDecision.CONTINUE,
                org.wwz.ai.domain.agent.ledger.RecoveryDecision.decide("running", now.plusMinutes(1), null, now, 2, 2));
        Assert.assertEquals(org.wwz.ai.domain.agent.ledger.RecoveryDecision.TAKEOVER,
                org.wwz.ai.domain.agent.ledger.RecoveryDecision.decide("running", now.minusMinutes(1), null, now, 2, 2));
        Assert.assertEquals(org.wwz.ai.domain.agent.ledger.RecoveryDecision.TAKEOVER,
                org.wwz.ai.domain.agent.ledger.RecoveryDecision.decide("running", now.plusMinutes(5), null, now, 1, 2));
        Assert.assertEquals(org.wwz.ai.domain.agent.ledger.RecoveryDecision.CONTINUE,
                org.wwz.ai.domain.agent.ledger.RecoveryDecision.decide("running", null, now.minusSeconds(30), now, 2, 2));
    }

    @Test
    public void listSpawnsPassesOwnerToDao() {
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.querySpawnsByParentSession("owner-1", "sess-1", 200))
                .thenReturn(List.of(Map.of("child_agent_id", "child-1")));
        when(dao.querySpawnsByParentSession("owner-2", "sess-1", 200))
                .thenReturn(List.of());
        Batch3LedgerService service = new Batch3LedgerService(dao);

        Assert.assertEquals(1, service.listSpawns("owner-1", "sess-1").size());
        Assert.assertTrue(service.listSpawns("owner-2", "sess-1").isEmpty());
        verify(dao).querySpawnsByParentSession(eq("owner-2"), eq("sess-1"), anyInt());
    }

    @Test
    public void descendantIdsForTreeCancel() {
        IRuntimeLedgerDao dao = mock(IRuntimeLedgerDao.class);
        when(dao.queryDescendantAgentIds("root")).thenReturn(List.of("child-1", "grandchild-1"));
        Batch3LedgerService service = new Batch3LedgerService(dao);
        Assert.assertEquals(List.of("child-1", "grandchild-1"), service.descendantAgentIds("root"));
    }
}
