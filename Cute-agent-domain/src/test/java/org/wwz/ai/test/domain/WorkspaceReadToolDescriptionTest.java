package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;

public class WorkspaceReadToolDescriptionTest {

    @Test
    public void descriptionRequiresWorkspaceReadForImageInspection() {
        String description = new WorkspaceReadTool(null, null).getDescription();

        Assert.assertTrue(description.contains("`file_path` is required"));
        Assert.assertTrue(description.contains("workspace-internal absolute"));
        Assert.assertTrue(description.contains("Binary files, PDF and video files are rejected explicitly."));
    }

    @Test
    public void editDescriptionExplainsLiteralBackslashWriting() {
        String description = new WorkspaceEditTool(null, null).getDescription();

        Assert.assertTrue(description.contains("`old_string` must match the file exactly"));
        Assert.assertTrue(description.contains("`replace_all: true` replaces every occurrence"));
    }
}
