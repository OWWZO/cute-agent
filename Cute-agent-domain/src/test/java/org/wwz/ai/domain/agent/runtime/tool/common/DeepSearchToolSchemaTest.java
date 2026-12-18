package org.wwz.ai.domain.agent.runtime.tool.common;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Map;

public class DeepSearchToolSchemaTest {

    @Test
    public void reportFileNameIsOptionalWithDefault() {
        Map<String, Object> parameters = new DeepSearchTool().toParams();

        Assert.assertEquals(List.of("query"), parameters.get("required"));
        Map<?, ?> properties = (Map<?, ?>) parameters.get("properties");
        Map<?, ?> reportFileName = (Map<?, ?>) properties.get("reportFileName");
        Assert.assertTrue(String.valueOf(reportFileName.get("default"))
                .matches("深度搜索报告-\\d{9}\\.md"));
        Assert.assertTrue(String.valueOf(reportFileName.get("description")).contains("可选"));
    }
}
