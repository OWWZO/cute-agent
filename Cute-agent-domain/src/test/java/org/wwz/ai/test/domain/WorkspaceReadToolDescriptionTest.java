package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceEditTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceReadTool;

public class WorkspaceReadToolDescriptionTest {

    @Test
    public void descriptionRequiresWorkspaceReadForImageInspection() {
        String description = new WorkspaceReadTool(null, null).getDescription();

        Assert.assertTrue(description.contains(
                "需要查看截图/图片内容时，必须调用 workspace_read 读取图片路径；不要用 shell 代替。"));
    }

    @Test
    public void editDescriptionExplainsLiteralBackslashWriting() {
        String description = new WorkspaceEditTool(null, null).getDescription();

        Assert.assertTrue(description.contains(
                "new_string 按字面写入，不解析反斜杠转义；需要换行请直接写真实换行。"));
    }
}
