package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.workspace.AbstractWorkspacePathTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceAccessException;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

public class AbstractWorkspacePathToolTest {

    @Test
    public void missingWritablePathReportsReceivedKeys() {
        Map<String, Object> params = new LinkedHashMap<>();
        params.put("intent", "write report");
        params.put("content", "x");

        String message = missingPathMessage(() -> new ProbeTool().writablePath(params));

        Assert.assertTrue(message.contains("received keys"));
        Assert.assertTrue(message.contains("intent"));
        Assert.assertTrue(message.contains("required: [path]"));
    }

    @Test
    public void missingAllowedPathMentionsFilePathAlias() {
        String message = missingPathMessage(
                () -> new ProbeTool().allowedPath(Map.of("content", "x")));

        Assert.assertTrue(message.contains("received keys"));
        Assert.assertTrue(message.contains("required: [path] or [file_path]"));
    }

    private static String missingPathMessage(Runnable action) {
        try {
            action.run();
            Assert.fail("expected WorkspaceAccessException");
            return "";
        } catch (WorkspaceAccessException e) {
            return e.getMessage();
        }
    }

    private static final class ProbeTool extends AbstractWorkspacePathTool {

        private ProbeTool() {
            super(null, null);
        }

        Path writablePath(Map<String, Object> params) {
            return requireWritablePath(params, null);
        }

        Path allowedPath(Map<String, Object> params) {
            return requireAllowedPath(params, null);
        }

        @Override
        public String getName() {
            return "probe";
        }

        @Override
        public String getDescription() {
            return "probe";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return null;
        }
    }
}
