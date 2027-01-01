package org.wwz.ai.config.scheduler;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONObject;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskWakePort;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxItem;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPayloads;
import org.wwz.ai.domain.agent.runtime.inbox.SessionInboxPort;
import org.wwz.ai.domain.agent.runtime.scheduler.ScheduledResume;
import org.wwz.ai.domain.agent.runtime.scheduler.SchedulerPort;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 定时唤醒投递（spec 034 第 9 批）：认领到期的 scheduler_scheduled_resume 登记，
 * 写目标会话 mailbox（EXTERNAL_EVENT，source=scheduler）后判活唤醒。
 * 认领 CAS 保证只触发一次；投递失败收口 failed，不自动重试。
 */
@Slf4j
@Component
public class ScheduledResumeWakeJob {

    private final ObjectProvider<SchedulerPort> schedulerPortProvider;
    private final ObjectProvider<SessionInboxPort> sessionInboxPortProvider;
    private final ObjectProvider<BackgroundTaskWakePort> wakePortProvider;

    public ScheduledResumeWakeJob(ObjectProvider<SchedulerPort> schedulerPortProvider,
                                  ObjectProvider<SessionInboxPort> sessionInboxPortProvider,
                                  @Qualifier("backgroundTaskWakePort") ObjectProvider<BackgroundTaskWakePort> wakePortProvider) {
        this.schedulerPortProvider = schedulerPortProvider;
        this.sessionInboxPortProvider = sessionInboxPortProvider;
        this.wakePortProvider = wakePortProvider;
    }

    @Scheduled(fixedDelay = 30_000L, initialDelay = 60_000L)
    public void wakeDueResumes() {
        SchedulerPort scheduler = schedulerPortProvider.getIfAvailable();
        SessionInboxPort inbox = sessionInboxPortProvider.getIfAvailable();
        if (scheduler == null || inbox == null) {
            return;
        }
        List<ScheduledResume> due = scheduler.claimDueResumes(LocalDateTime.now(), 20);
        for (ScheduledResume resume : due) {
            deliver(scheduler, inbox, resume);
        }
    }

    private void deliver(SchedulerPort scheduler, SessionInboxPort inbox, ScheduledResume resume) {
        boolean delivered = false;
        try {
            JSONObject payload = StringUtils.isBlank(resume.getPayloadJson())
                    ? new JSONObject()
                    : JSON.parseObject(resume.getPayloadJson());
            String sessionId = payload == null ? null : payload.getString("sessionId");
            if (StringUtils.isBlank(sessionId)) {
                log.warn("scheduled resume missing sessionId registration={}",
                        resume.getRegistrationId());
                return;
            }
            String summary = StringUtils.defaultIfBlank(payload.getString("summary"),
                    "定时唤醒到期");
            SessionInboxItem item = inbox.offer(SessionInboxItem.builder()
                    .sessionId(sessionId.trim())
                    .kind(SessionInboxItem.KIND_EXTERNAL_EVENT)
                    .visibility(SessionInboxItem.VISIBILITY_MODEL_ONLY)
                    .state(SessionInboxItem.STATE_PENDING)
                    .idempotencyKey("sched-resume:" + resume.getRegistrationId())
                    .payloadJson(SessionInboxPayloads.externalEvent(
                            resume.getRegistrationId(), "scheduler", "scheduled.resume",
                            summary, resume.getPayloadJson(), "INTERNAL",
                            System.currentTimeMillis()))
                    .build());
            delivered = item != null;
            if (delivered) {
                BackgroundTaskWakePort wake = wakePortProvider.getIfAvailable();
                if (wake != null) {
                    wake.onInboxChanged(sessionId.trim());
                }
            }
        } catch (RuntimeException e) {
            log.warn("scheduled resume deliver failed registration={}: {}",
                    resume.getRegistrationId(), e.getMessage());
        } finally {
            scheduler.completeResume(resume.getRegistrationId(), delivered);
        }
    }
}
