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

    /**
     * 图表质量契约：柱顶裁切/无数值标签曾连续两轮复现，生成指引必须钉死
     * 数值轴留白、柱顶标签与版式参数，模型写 matplotlib 代码时就在工具描述里看到。
     */
    @Test
    public void descriptionCarriesChartQualityContract() {
        String description = new CodeExecutionTool().getDescription();
        // 数值轴上限至少为最大值 1.15 倍，禁止手写小于最大值的 ylim 把柱顶裁掉
        Assert.assertTrue(description.contains("1.15"));
        Assert.assertTrue(description.contains("ylim"));
        // 柱顶数值标签
        Assert.assertTrue(description.contains("bar_label"));
        // 版式：尺寸、分辨率与防裁切
        Assert.assertTrue(description.contains("figsize"));
        Assert.assertTrue(description.contains("dpi"));
        Assert.assertTrue(description.contains("tight_layout") || description.contains("bbox_inches"));
        // 保存前自检断言
        Assert.assertTrue(description.contains("assert"));
    }

    @Test
    public void descriptionCarriesCwdContract() {
        String description = new CodeExecutionTool().getDescription();
        Assert.assertTrue(description.contains("裸文件名在 Home 根找"));
        Assert.assertTrue(description.contains("workspace_cd 只影响 workspace_*"));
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
