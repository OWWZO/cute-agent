package org.wwz.ai.test.domain.cuteui;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.openui.GetUiComponentsTool;

import java.util.Map;

public class CuteUiComponentToolTest {

    @Test
    public void returnsCuteUiIndexForCuteUiSession() {
        AgentContext context = AgentContext.builder()
                .resolvedSystemPrompt("base\n" + AgentPrompt.CUTEUI_PROTOCOL_MARKER)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new GetUiComponentsTool()
                .execute(Map.of(), context);

        String data = String.valueOf(payload.getLlmData());
        Assert.assertTrue(data.contains("cute-ui 扩展组件索引"));
        Assert.assertTrue(data.contains("SegmentedControl("));
    }

    @Test
    public void returnsOpenUiIndexForLegacySession() {
        AgentContext context = AgentContext.builder()
                .resolvedSystemPrompt("base\n" + AgentPrompt.OPENUI_PROTOCOL_MARKER)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new GetUiComponentsTool()
                .execute(Map.of(), context);

        String data = String.valueOf(payload.getLlmData());
        Assert.assertTrue(data.contains("Component index beyond the core set"));
        Assert.assertFalse(data.contains("cute-ui 扩展组件索引"));
    }
}
