package org.wwz.ai.application.agent.stream;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.WorkspaceFileUiEventPort;
import org.wwz.ai.domain.agent.ledger.timeline.TimelineItemProjection;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 把子 Agent 的 workspace 文件事件发布成根会话级控制帧。
 *
 * <p>帧只更新左侧文件列表，不进入时间线、不携带 eventSeq、不进入回放缓冲。
 * 漏帧由重连后的 {@code /files} 对齐兜底。</p>
 */
@Service
@RequiredArgsConstructor
public class WorkspaceFileUiEventAdapter implements WorkspaceFileUiEventPort {

    private final AgentSessionEventBus agentSessionEventBus;

    @Override
    public void publish(String rootSessionId, Map<String, Object> fileEventData) {
        if (rootSessionId == null || rootSessionId.isBlank()
                || fileEventData == null || fileEventData.isEmpty()) {
            return;
        }
        Map<String, Object> resultMap = new LinkedHashMap<>();
        resultMap.put("eventData", new LinkedHashMap<>(fileEventData));
        agentSessionEventBus.publish(rootSessionId, AgentSessionStreamFrame.builder()
                .reqId(rootSessionId)
                .packageType("workspace_file")
                .protocolVersion(TimelineItemProjection.PROTOCOL_VERSION)
                .eventType("workspace.file")
                .runId(rootSessionId)
                .status("running")
                .finished(false)
                .responseType("text")
                .resultMap(resultMap)
                .build());
    }
}
