package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.WorkspaceOnlyPrinter;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public class WorkspaceOnlyPrinterTest {

    @Test
    public void marksFallbackFileEventsAsWorkspaceOnlyWithoutPublishingAnyRootEvent() {
        List<Map<String, Object>> sent = new ArrayList<>();
        Printer delegate = new Printer() {
            @Override
            public void send(String messageId, String messageType, Object message,
                             String digitalEmployee, Boolean isFinal) {
                send(messageId, messageType, message, null, digitalEmployee, isFinal);
            }

            @Override
            public void send(String messageId, String messageType, Object message,
                             Map<String, Object> extraResultMap,
                             String digitalEmployee, Boolean isFinal) {
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) message;
                sent.add(payload);
            }

            @Override
            public void close() {
            }

            @Override
            public void updateAgentType(AgentType agentType) {
            }
        };
        Printer printer = WorkspaceOnlyPrinter.wrap(
                delegate, "root-1", "child-1", "req-1", "tool-1", "agent-1", "researcher");

        printer.send("m1", "file", Map.of("relativePath", "out/report.md"), "parent", false);

        Assert.assertEquals(1, sent.size());
        Assert.assertEquals(Boolean.TRUE, sent.get(0).get("workspaceOnly"));
        Assert.assertEquals("root-1", sent.get(0).get("rootSessionId"));
        Assert.assertEquals("out/report.md", sent.get(0).get("relativePath"));
    }
}
