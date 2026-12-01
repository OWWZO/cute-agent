package org.wwz.ai.application.agent.stream;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mockito;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class WorkspaceFileUiEventAdapterTest {

    @Test
    public void publishesWorkspaceFileControlFrameToRootSession() {
        AgentSessionEventBus bus = Mockito.mock(AgentSessionEventBus.class);
        WorkspaceFileUiEventAdapter adapter = new WorkspaceFileUiEventAdapter(bus);
        Map<String, Object> fileEventData = new LinkedHashMap<>();
        fileEventData.put("messageType", "file");
        fileEventData.put("workspaceOnly", Boolean.TRUE);
        fileEventData.put("fileInfo", List.of(Map.of(
                "fileName", "result.csv",
                "relativePath", "data/result.csv"
        )));

        adapter.publish("root-session", fileEventData);

        ArgumentCaptor<String> sessionCaptor = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<AgentSessionStreamFrame> frameCaptor =
                ArgumentCaptor.forClass(AgentSessionStreamFrame.class);
        Mockito.verify(bus).publish(sessionCaptor.capture(), frameCaptor.capture());
        Assert.assertEquals("root-session", sessionCaptor.getValue());
        AgentSessionStreamFrame frame = frameCaptor.getValue();
        Assert.assertEquals("workspace_file", frame.getPackageType());
        Assert.assertEquals("workspace.file", frame.getEventType());
        Assert.assertEquals("running", frame.getStatus());
        Assert.assertFalse(frame.isFinished());
        Assert.assertEquals(0L, frame.getEventSeq());
        @SuppressWarnings("unchecked")
        Map<String, Object> eventData =
                (Map<String, Object>) frame.getResultMap().get("eventData");
        Assert.assertEquals("file", eventData.get("messageType"));
        Assert.assertEquals("root-session", frame.getReqId());
    }

    @Test
    public void ignoresBlankSessionOrEmptyEvent() {
        AgentSessionEventBus bus = Mockito.mock(AgentSessionEventBus.class);
        WorkspaceFileUiEventAdapter adapter = new WorkspaceFileUiEventAdapter(bus);

        adapter.publish(" ", Map.of("messageType", "file"));
        adapter.publish("root-session", Map.of());

        Mockito.verifyNoInteractions(bus);
    }
}
