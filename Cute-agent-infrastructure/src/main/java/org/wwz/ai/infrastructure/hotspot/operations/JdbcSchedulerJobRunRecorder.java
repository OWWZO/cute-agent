package org.wwz.ai.infrastructure.hotspot.operations;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.operations.port.SchedulerJobRunPort;

import javax.sql.DataSource;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.UUID;

/**
 * scheduler_job_runs 写入适配器（热点数据源，管理端 listJobRuns 同源读取）。
 * job 列填任务名、status 为 completed/failed、detail 为结果 JSON；
 * 时间按热点池 UTC 口径落库。系统任务 owner 为空。
 */
@Component
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
public class JdbcSchedulerJobRunRecorder implements SchedulerJobRunPort {

    private final JdbcTemplate jdbc;

    public JdbcSchedulerJobRunRecorder(@Qualifier("hotspotDataSource") DataSource dataSource) {
        this.jdbc = new JdbcTemplate(dataSource);
    }

    @Override
    public void record(String job, String status, Instant startedAt, Instant finishedAt,
                       String detailJson, String error) {
        jdbc.update("""
                INSERT INTO scheduler_job_runs
                    (job_run_id, job, status, scheduled_at, started_at, finished_at, detail, error)
                VALUES (?, ?, ?, ?, ?, ?, CAST(? AS JSON), ?)
                """, UUID.randomUUID().toString(), job, status,
                utc(startedAt), utc(startedAt), utc(finishedAt),
                detailJson == null || detailJson.isBlank() ? "{}" : detailJson, error);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
