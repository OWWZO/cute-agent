package org.wwz.ai.application.agent.run;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.agent.stream.AgentSessionEventBus;
import org.wwz.ai.application.agent.stream.AgentSessionStreamFrame;
import org.wwz.ai.domain.agent.adapter.port.BackgroundTaskUiSettlementEvent;

import java.util.ArrayList;
import java.util.List;

public class BackgroundTaskUiSettlementAdapterTest {

    @Test
    public void publishesOnlyCardSettlementFields() {
        List<AgentSessionStreamFrame> frames = new ArrayList<>();
        AgentSessionEventBus bus = new AgentSessionEventBus() {
            @Override
            public void publish(String sessionId, AgentSessionStreamFrame frame) {
                frames.add(frame);
            }
        };
        BackgroundTaskUiSettlementAdapter adapter = new BackgroundTaskUiSettlementAdapter(bus);

        adapter.publishSettled(new BackgroundTaskUiSettlementEvent(
                "session-1", "parent-req", "tool-1", "task-1", "completed", null,
                "child-session", "child-req", 1780000000000L));

        Assert.assertEquals(1, frames.size());
        AgentSessionStreamFrame frame = frames.get(0);
        Assert.assertEquals("background_task_settled", frame.getPackageType());
        Assert.assertEquals("background.task.settled", frame.getEventType());
        Assert.assertEquals("parent-req", frame.getReqId());
        Assert.assertFalse(frame.isFinished());
        Assert.assertEquals("completed", frame.getResultMap().get("status"));
        Assert.assertEquals("tool-1", frame.getResultMap().get("parentToolUseId"));
        Assert.assertEquals("child-req", frame.getResultMap().get("childRequestId"));
        Assert.assertEquals(1780000000000L, frame.getResultMap().get("finishedAt"));
    }
}
