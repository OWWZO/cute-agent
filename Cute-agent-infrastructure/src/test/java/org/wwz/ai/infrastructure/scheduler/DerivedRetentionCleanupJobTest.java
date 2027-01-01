package org.wwz.ai.infrastructure.scheduler;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * spec 034 第 10 批 T101：派生保留期清理——outbox 已投递 7 天、死信不删、
 * progress/payload fields 跟随 run/事件 30 天、旧纪元进程跳过、清理写 event 与标记。
 */
public class DerivedRetentionCleanupJobTest {

    private final LocalDateTime now = LocalDateTime.of(2027, 1, 2, 3, 45);

    @Test
    public void cleanupDeletesOnlyDerivedRowsAndWritesEventAndMarker() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WriterEpochGuard guard = mock(WriterEpochGuard.class);
        when(guard.isCurrentEpoch()).thenReturn(true);
        when(guard.claimedEpoch()).thenReturn(3L);
        when(jdbc.update(contains("DELETE FROM runtime_outbox"), any(Object[].class))).thenReturn(11);
        when(jdbc.update(contains("DELETE FROM agent_subagent_progress_message_events"),
                any(Object[].class))).thenReturn(5);
        when(jdbc.update(contains("DELETE FROM agent_subagent_progress_tool_events"),
                any(Object[].class))).thenReturn(7);
        when(jdbc.update(contains("DELETE FROM agent_subagent_progress\n"),
                any(Object[].class))).thenReturn(2);
        when(jdbc.update(contains("DELETE FROM runtime_event_payload_fields"),
                any(Object[].class))).thenReturn(13);

        DerivedRetentionCleanupJob.CleanupResult result =
                new DerivedRetentionCleanupJob(jdbc, guard).runCleanup(now);

        Assert.assertFalse(result.skippedStaleEpoch());
        Assert.assertEquals(11, result.outboxDeleted());
        Assert.assertEquals(2, result.progressDeleted());
        Assert.assertEquals(12, result.progressEventsDeleted());
        Assert.assertEquals(13, result.payloadFieldsDeleted());
        // outbox 只删已投递且过 7 天：截止时间传参核对，dead 不在删除条件内
        verify(jdbc).update(contains("state = 'delivered'"),
                org.mockito.ArgumentMatchers.eq(now.minusDays(7)),
                org.mockito.ArgumentMatchers.eq(DerivedRetentionCleanupJob.BATCH_SIZE));
        verify(jdbc, never()).update(contains("'dead'"), any(Object[].class));
        // 事实层不删
        verify(jdbc, never()).update(contains("DELETE FROM runtime_events"), any(Object[].class));
        verify(jdbc, never()).update(contains("DELETE FROM runtime_messages"), any(Object[].class));
        // 留痕：系统事件 + 维护标记
        verify(jdbc).update(contains("INSERT INTO runtime_events"), any(Object[].class));
        verify(guard).writeMarker(org.mockito.ArgumentMatchers.eq("retention_cleanup"), anyString());
    }

    @Test
    public void staleEpochProcessSkipsCleanupAndOnlyWritesMarker() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        WriterEpochGuard guard = mock(WriterEpochGuard.class);
        when(guard.isCurrentEpoch()).thenReturn(false);
        when(guard.claimedEpoch()).thenReturn(1L);

        DerivedRetentionCleanupJob.CleanupResult result =
                new DerivedRetentionCleanupJob(jdbc, guard).runCleanup(now);

        Assert.assertTrue(result.skippedStaleEpoch());
        Assert.assertEquals(0, result.outboxDeleted());
        verify(jdbc, never()).update(anyString(), any(Object[].class));
        verify(guard).writeMarker(org.mockito.ArgumentMatchers.eq("retention_cleanup_skipped"),
                contains("stale_epoch"));
    }
}
