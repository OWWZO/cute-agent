package org.wwz.ai.domain.agent.runtime.tool.factory;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationFormatter;

/**
 * 投影器覆盖契约：从真实装配结果枚举本地工具，任何遗漏都让测试失败。
 */
public class ToolObservationCoverageTest {

    @Test
    public void everyAssembledLocalToolHasModelProjector() {
        ToolCollection tools = MaximalToolCollectionFixture.build();

        Assert.assertTrue("expected a non-trivial tool set", tools.toolNames().size() > 10);
        for (String name : tools.toolNames()) {
            Assert.assertTrue("missing observation projector: " + name,
                    ToolObservationFormatter.supports(name));
        }
    }
}
