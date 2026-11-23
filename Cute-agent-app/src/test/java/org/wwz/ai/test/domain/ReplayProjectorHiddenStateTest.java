package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.DialogueRunView;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.LlmInvocationView;
import org.wwz.ai.domain.agent.ledger.model.replay.ProjectedReplayEvent;
import org.wwz.ai.domain.agent.ledger.model.replay.ReplayFactBundle;
import org.wwz.ai.domain.agent.ledger.replay.ReplayProjector;
import org.wwz.ai.domain.agent.ledger.replay.projector.ToolInvocationProjectorRegistry;
import org.wwz.ai.domain.agent.ledger.replay.projector.impl.DefaultToolInvocationProjector;

import java.time.LocalDateTime;
import java.util.List;

public class ReplayProjectorHiddenStateTest {

    @Test
    public void historyReplayDoesNotExposeHiddenProtocolOrPreviewFields() {
        LocalDateTime now = LocalDateTime.of(2026, 11, 23, 14, 0);
        ReplayProjector projector = new ReplayProjector(
                new ToolInvocationProjectorRegistry(
                        List.of(), new DefaultToolInvocationProjector()));

        List<ProjectedReplayEvent> events = projector.projectHistory(
                ReplayFactBundle.builder()
                        .run(DialogueRunView.builder()
                                .requestId("req-hidden-state")
                                .status(ExecutionLedgerConstants.STATUS_SUCCESS)
                                .finalSummaryText("最终结论")
                                .startedAt(now.minusMinutes(1))
                                .finishedAt(now)
                                .build())
                        .llmInvocations(List.of(LlmInvocationView.builder()
                                .id(1L)
                                .agentName(ExecutionLedgerConstants.ENTRY_AGENT_REACT)
                                .responseText("过程")
                                .startedAt(now.minusSeconds(30))
                                .finishedAt(now)
                                .build()))
                        .build());

        Assert.assertFalse(events.isEmpty());
        for (ProjectedReplayEvent event : events) {
            String json = JSON.toJSONString(event.getResultMap());
            Assert.assertFalse(json.contains("providerStateJson"));
            Assert.assertFalse(json.contains("requestState"));
            Assert.assertFalse(json.contains("tool_call_delta"));
            Assert.assertFalse(json.contains("progressText"));
            Assert.assertFalse(json.contains("progressPercent"));
        }
    }
}
