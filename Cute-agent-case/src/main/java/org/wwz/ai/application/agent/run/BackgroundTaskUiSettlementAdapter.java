package org.wwz.ai.application.agent.run;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementEvent;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementPort;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemProjection;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把后台任务终态发布成会话级轻量控制帧，只更新父工具卡。
 */
@Service
@RequiredArgsConstructor
public class BackgroundTaskUiSettlementAdapter implements BackgroundTaskUiSettlementPort {

    private final AgentSessionEventBus agentSessionEventBus;

    @Override
    public void publishSettled(BackgroundTaskUiSettlementEvent event) {
        if (event == null || event.sessionId() == null || event.sessionId().isBlank()) {
            return;
        }
        Map<String, Object> resultMap = new LinkedHashMap<>();
        putIfPresent(resultMap, "parentRequestId", event.parentRequestId());
        putIfPresent(resultMap, "parentToolUseId", event.parentToolUseId());
        putIfPresent(resultMap, "taskId", event.taskId());
        putIfPresent(resultMap, "status", event.status());
        putIfPresent(resultMap, "errorMsg", event.errorMsg());
        putIfPresent(resultMap, "childSessionId", event.childSessionId());
        putIfPresent(resultMap, "childRequestId", event.childRequestId());
        if (event.finishedAt() != null) {
            resultMap.put("finishedAt", event.finishedAt());
        }
        agentSessionEventBus.publish(event.sessionId(), AgentSessionStreamFrame.builder()
                .reqId(event.parentRequestId())
                .packageType("background_task_settled")
                .protocolVersion(TimelineItemProjection.PROTOCOL_VERSION)
                .eventType("background.task.settled")
                .runId(event.parentRequestId())
                .status(event.status())
                .finished(false)
                .responseType("text")
                .resultMap(resultMap)
                .build());
    }

    private static void putIfPresent(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }
}
