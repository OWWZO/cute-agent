package org.wwz.ai.domain.agent.runtime.tool.common;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;
import java.util.Map;

public class DeepSearchToolSchemaTest {

    @Test
    public void reportFileNameIsRequired() {
        Map<String, Object> parameters = new DeepSearchTool().toParams();

        Assert.assertEquals(List.of("query", "reportFileName"), parameters.get("required"));
        Map<?, ?> properties = (Map<?, ?>) parameters.get("properties");
        Map<?, ?> reportFileName = (Map<?, ?>) properties.get("reportFileName");
        Assert.assertFalse(reportFileName.containsKey("default"));
        Assert.assertTrue(String.valueOf(reportFileName.get("description")).contains("必填"));
        Assert.assertTrue(String.valueOf(reportFileName.get("description")).contains("省略 .md"));
        Assert.assertTrue(String.valueOf(reportFileName.get("description")).contains("补全后总长度不超过20个字符"));
    }
}
