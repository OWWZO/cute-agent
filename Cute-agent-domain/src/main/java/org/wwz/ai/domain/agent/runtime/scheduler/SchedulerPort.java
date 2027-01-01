package org.wwz.ai.domain.agent.runtime.scheduler;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Scheduler 域端口（spec 034 第 9 批接线，第 7 批建表）。
 * <p>cron 定义登记进 scheduler_jobs、变更写 scheduler_cron_mutations 审计；
 * 定时唤醒登记进 scheduler_scheduled_resume_registrations/state，到期由唤醒任务
 * 认领后写 mailbox 并触发判活；终态信号写 scheduler_terminal_signals 防重复通知。
 * 执行器仍是 Spring {@code @Scheduled}，本端口只做登记、审计与唤醒，不替代执行。</p>
 */
public interface SchedulerPort {

    /**
     * 登记或更新一条 cron 定义（同 owner + job_name 幂等）。
     * 首次登记写 mutation_kind=create，cron/时区/状态变化写 update，无变化不写审计。
     *
     * @return job_id（由 owner + job_name 确定性派生，系统任务 owner 为空）
     */
    String registerCronJob(String ownerUserId, String jobName, String cronExpr,
                           String timezone, String payloadJson);

    /** 停用一条 cron 定义并写 mutation_kind=disable 审计；不存在返回 false。 */
    boolean disableCronJob(String ownerUserId, String jobName);

    /**
     * 登记一次定时唤醒：到 resumeAt 后把 payload 作为外部事件写入目标会话 mailbox 并判活。
     * payloadJson 须含 sessionId 与 summary，agentId 原样保存在 payload 中。
     *
     * @return registration_id
     */
    String registerScheduledResume(String ownerUserId, String agentId,
                                   LocalDateTime resumeAt, String payloadJson);

    /**
     * 认领到期唤醒（state pending → claimed，attempt_count+1）。
     * 并发认领只有一个成功，失败者不返回该条，保证只触发一次。
     */
    List<ScheduledResume> claimDueResumes(LocalDateTime now, int limit);

    /** 唤醒投递收口：成功 state=delivered，失败 state=failed（不再自动重试）。 */
    void completeResume(String registrationId, boolean delivered);

    /**
     * 记录终态信号（work_id + signal_kind 唯一）。
     *
     * @return true 表示首次记录；false 表示已记录过，调用方不要重复通知
     */
    boolean recordTerminalSignal(String ownerUserId, String workId, String signalKind);

    /** 终态通知已投递后回填 delivered_at；重复调用不覆盖首次时间。 */
    void markTerminalSignalDelivered(String workId, String signalKind);
}
