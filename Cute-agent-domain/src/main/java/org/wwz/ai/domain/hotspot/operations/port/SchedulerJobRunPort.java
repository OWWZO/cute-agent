package org.wwz.ai.domain.hotspot.operations.port;

import java.time.Instant;

/**
 * cron 执行可观测端口：每次定时任务执行落一条 scheduler_job_runs 记录
 * （job 名、起止时间、结果状态、详情 JSON、错误），供管理端按 job 查询。
 * 记录失败不得影响任务本身，调用方捕获异常只记日志。
 */
public interface SchedulerJobRunPort {

    void record(String job, String status, Instant startedAt, Instant finishedAt,
                String detailJson, String error);
}
