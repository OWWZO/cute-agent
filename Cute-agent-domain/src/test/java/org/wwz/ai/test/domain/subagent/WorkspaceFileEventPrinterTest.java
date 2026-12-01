package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.WorkspaceFileUiEventPort;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.WorkspaceFileEventPrinter;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public class WorkspaceFileEventPrinterTest {

    @Test
    public void fileEventPublishesToRootSessionBusAndStaysInChildStream() {
        RecordingPrinter child = new RecordingPrinter();
        RecordingPort port = new RecordingPort();
        Printer relay = WorkspaceFileEventPrinter.wrap(
                child, port, "root-session", "sub_agent-1", "sub:agent-1:req",
                "parent-tool-1", "agent-1", "general-purpose", false);

        relay.send("file", filePayload());

        Assert.assertEquals(1, child.events.size());
        Map<?, ?> childEvent = (Map<?, ?>) child.events.get(0).message;
        Assert.assertNull("隔离子会话流拿到原始事件，不注入根会话身份",
                childEvent.get("rootSessionId"));
        Assert.assertEquals(1, port.events.size());
        Map<String, Object> published = port.events.get(0);
        Assert.assertEquals("root-session", port.rootSessionIds.get(0));
        Assert.assertEquals("file", published.get("messageType"));
        Assert.assertEquals(Boolean.TRUE, published.get("workspaceOnly"));
        Assert.assertEquals("root-session", published.get("rootSessionId"));
        Assert.assertEquals("sub_agent-1", published.get("producerSessionId"));
        Assert.assertEquals("parent-tool-1", published.get("parentToolUseId"));
        Assert.assertEquals("agent-1", published.get("subAgentId"));
    }

    @Test
    public void parentFallbackFileEventIsMarkedWorkspaceOnly() {
        RecordingPrinter parent = new RecordingPrinter();
        RecordingPort port = new RecordingPort();
        Printer relay = WorkspaceFileEventPrinter.wrap(
                parent, port, "root-session", "sub_agent-1", "sub:agent-1:req",
                "parent-tool-1", "agent-1", "general-purpose", true);

        relay.send("file", filePayload());

        Assert.assertEquals(1, parent.events.size());
        Map<?, ?> parentEvent = (Map<?, ?>) parent.events.get(0).message;
        Assert.assertEquals(Boolean.TRUE, parentEvent.get("workspaceOnly"));
        Assert.assertEquals(Boolean.TRUE, parent.events.get(0).extra.get("workspaceOnly"));
        Assert.assertEquals(1, port.events.size());
    }

    @Test
    public void nonFileEventStaysInChildStreamAndIsNotPublished() {
        RecordingPrinter child = new RecordingPrinter();
        RecordingPort port = new RecordingPort();
        Printer relay = WorkspaceFileEventPrinter.wrap(
                child, port, "root-session", "sub_agent-1", "sub:agent-1:req",
                "parent-tool-1", "agent-1", "general-purpose", false);

        relay.send("tool_thought", "private child process");

        Assert.assertEquals(1, child.events.size());
        Assert.assertTrue(port.events.isEmpty());
    }

    @Test
    public void nestedSubAgentUsesRootSessionScope() {
        RecordingPrinter child = new RecordingPrinter();
        RecordingPort port = new RecordingPort();
        Printer relay = WorkspaceFileEventPrinter.wrap(
                child, port, "root-session", "sub_grandchild", "sub:grandchild:req",
                "parent-tool-2", "grandchild", "general-purpose", false);

        relay.send("file", filePayload());

        Assert.assertEquals("root-session", port.rootSessionIds.get(0));
        Assert.assertEquals("sub_grandchild", port.events.get(0).get("producerSessionId"));
    }

    private static Map<String, Object> filePayload() {
        Map<String, Object> fileInfo = new LinkedHashMap<>();
        fileInfo.put("fileName", "data/result.csv");
        fileInfo.put("relativePath", "data/result.csv");
        fileInfo.put("ossUrl", "https://files.example/result.csv");
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("fileInfo", List.of(fileInfo));
        return payload;
    }

    private static final class RecordingPort implements WorkspaceFileUiEventPort {
        private final List<String> rootSessionIds = new ArrayList<>();
        private final List<Map<String, Object>> events = new ArrayList<>();

        @Override
        public void publish(String rootSessionId, Map<String, Object> fileEventData) {
            rootSessionIds.add(rootSessionId);
            events.add(fileEventData);
        }
    }

    private static final class RecordingPrinter implements Printer {
        private final List<SendCall> events = new ArrayList<>();

        @Override
        public void send(String messageId,
                         String messageType,
                         Object message,
                         String digitalEmployee,
                         Boolean isFinal) {
            send(messageId, messageType, message, null, digitalEmployee, isFinal);
        }

        @Override
        public void send(String messageId,
                         String messageType,
                         Object message,
                         Map<String, Object> extraResultMap,
                         String digitalEmployee,
                         Boolean isFinal) {
            events.add(new SendCall(messageId, messageType, message, extraResultMap, isFinal));
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(AgentType agentType) {
        }
    }

    private record SendCall(String messageId,
                            String messageType,
                            Object message,
                            Map<String, Object> extra,
                            Boolean isFinal) {
    }
}
