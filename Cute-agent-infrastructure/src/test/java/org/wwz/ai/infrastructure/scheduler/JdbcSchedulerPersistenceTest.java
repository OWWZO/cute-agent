package org.wwz.ai.infrastructure.scheduler;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.wwz.ai.domain.agent.runtime.scheduler.ScheduledResume;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * spec 034 第 9 批 scheduler 接线：cron 登记审计、resume 认领 CAS、终态信号防重复。
 */
public class JdbcSchedulerPersistenceTest {

    @Test
    public void registerCronJobFirstTimeWritesCreateMutation() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of());
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        String jobId = persistence.registerCronJob(null, "memory-distill-nightly",
                "0 30 3 * * *", "Asia/Shanghai", "{\"source\":\"test\"}");

        Assert.assertNotNull(jobId);
        verify(jdbc).update(contains("INSERT INTO scheduler_jobs"),
                eq(jobId), eq(null), eq("memory-distill-nightly"),
                eq("0 30 3 * * *"), eq("Asia/Shanghai"), eq("{\"source\":\"test\"}"));
        verify(jdbc).update(contains("INSERT INTO scheduler_cron_mutations"),
                anyString(), eq(jobId), eq(null), eq("create"), eq(null), anyString());
    }

    @Test
    public void registerCronJobUnchangedWritesNoMutation() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of(
                "cron_expr", "0 30 3 * * *", "timezone", "Asia/Shanghai", "status", "active")));
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        persistence.registerCronJob(null, "memory-distill-nightly",
                "0 30 3 * * *", "Asia/Shanghai", null);

        verify(jdbc, never()).update(contains("scheduler_cron_mutations"),
                any(Object[].class));
        verify(jdbc, never()).update(contains("UPDATE scheduler_jobs"),
                any(Object[].class));
    }

    @Test
    public void registerCronJobChangedWritesUpdateMutationWithBeforeAfter() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.queryForList(anyString(), any(Object[].class))).thenReturn(List.of(Map.of(
                "cron_expr", "0 0 3 * * *", "timezone", "Asia/Shanghai", "status", "active")));
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        persistence.registerCronJob("user-1", "job-a", "0 30 3 * * *", "Asia/Shanghai", null);

        ArgumentCaptor<String> before = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> after = ArgumentCaptor.forClass(String.class);
        verify(jdbc).update(contains("INSERT INTO scheduler_cron_mutations"),
                anyString(), anyString(), eq("user-1"), eq("update"),
                before.capture(), after.capture());
        Assert.assertTrue(before.getValue().contains("0 0 3 * * *"));
        Assert.assertTrue(after.getValue().contains("0 30 3 * * *"));
    }

    @Test
    public void claimDueResumesOnlyReturnsCasWinners() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        Map<String, Object> row1 = new java.util.HashMap<>();
        row1.put("registration_id", "reg-1");
        row1.put("owner_user_id", "user-1");
        row1.put("agent_id", "agent-1");
        row1.put("payload_json", "{\"sessionId\":\"sess-1\"}");
        Map<String, Object> row2 = new java.util.HashMap<>(row1);
        row2.put("registration_id", "reg-2");
        when(jdbc.queryForList(anyString(), any(Object[].class)))
                .thenReturn(List.of(row1, row2));
        when(jdbc.update(contains("scheduler_scheduled_resume_state"), eq("reg-1")))
                .thenReturn(1);
        when(jdbc.update(contains("scheduler_scheduled_resume_state"), eq("reg-2")))
                .thenReturn(0);
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        List<ScheduledResume> claimed = persistence.claimDueResumes(LocalDateTime.now(), 20);

        Assert.assertEquals(1, claimed.size());
        Assert.assertEquals("reg-1", claimed.get(0).getRegistrationId());
        verify(jdbc, times(1)).update(
                contains("UPDATE scheduler_scheduled_resume_registrations"), eq("reg-1"));
    }

    @Test
    public void terminalSignalFirstRecordWinsSecondIsDuplicate() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.update(contains("INSERT IGNORE INTO scheduler_terminal_signals"),
                anyString(), eq(null), eq("task-1"), eq("completed")))
                .thenReturn(1, 0);
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        Assert.assertTrue(persistence.recordTerminalSignal(null, "task-1", "completed"));
        Assert.assertFalse(persistence.recordTerminalSignal(null, "task-1", "completed"));
    }

    @Test
    public void registerScheduledResumeWritesRegistrationAndState() {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        JdbcSchedulerPersistence persistence = new JdbcSchedulerPersistence(jdbc);

        String registrationId = persistence.registerScheduledResume(
                "user-1", "agent-plain", LocalDateTime.now().plusHours(1),
                "{\"sessionId\":\"sess-1\",\"summary\":\"hi\"}");

        Assert.assertNotNull(registrationId);
        verify(jdbc).update(contains("INSERT INTO scheduler_scheduled_resume_registrations"),
                eq(registrationId), eq("user-1"), anyString(), any(), anyString());
        verify(jdbc).update(contains("INSERT INTO scheduler_scheduled_resume_state"),
                eq(registrationId));
    }
}
