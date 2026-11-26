package org.wwz.ai.domain.agent.runtime.tool.common;

import org.junit.Assert;
import org.junit.Test;

/**
 * code_execution 转发给 Runner 之前，workspaceFile 必须在本侧收敛。
 */
public class CodeExecutionToolValidationTest {

    @Test
    public void rejectsWorkspaceFileTraversal() {
        Assert.assertNull(CodeExecutionTool.validateWorkspaceFile(" "));
        Assert.assertEquals("scripts/run.py", CodeExecutionTool.validateWorkspaceFile("scripts/run.py"));
        assertWorkspaceFileRejected("../secret.py");
        assertWorkspaceFileRejected("a/../../secret.py");
        assertWorkspaceFileRejected("/etc/passwd");
        assertWorkspaceFileRejected("C:\\Windows\\win.ini");
    }

    private static void assertWorkspaceFileRejected(String value) {
        try {
            CodeExecutionTool.validateWorkspaceFile(value);
            Assert.fail("should reject: " + value);
        } catch (IllegalArgumentException expected) {
            Assert.assertNotNull(expected.getMessage());
        }
    }
}
