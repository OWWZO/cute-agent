package org.wwz.ai.domain.agent.runtime.scheduler;

import lombok.Builder;
import lombok.Value;

import java.time.LocalDateTime;

/**
 * 一条已认领的定时唤醒登记（scheduler_scheduled_resume_registrations）。
 * payloadJson 含 sessionId、agentId、summary 等投递信息。
 */
@Value
@Builder
public class ScheduledResume {

    String registrationId;
    String ownerUserId;
    String agentId;
    LocalDateTime resumeAt;
    String payloadJson;
    int attemptCount;
}
