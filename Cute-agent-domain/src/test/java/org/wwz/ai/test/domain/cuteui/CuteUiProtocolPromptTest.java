package org.wwz.ai.test.domain.cuteui;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiResources;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssembler;
import org.wwz.ai.domain.agent.runtime.prompt.PromptAssemblyContext;
import org.wwz.ai.domain.agent.runtime.prompt.UiProtocolMode;

public class CuteUiProtocolPromptTest {

    @Test
    public void cuteUiPromptIsInjectedOnlyWhenSelected() {
        String prompt = PromptAssembler.assemble(PromptAssemblyContext.builder()
                .uiProtocol(UiProtocolMode.CUTEUI)
                .build()).systemPrompt();

        Assert.assertTrue(prompt.contains(AgentPrompt.CUTEUI_PROTOCOL_MARKER));
        Assert.assertFalse(prompt.contains(AgentPrompt.OPENUI_PROTOCOL_MARKER));
        Assert.assertTrue(prompt.contains("```cute-ui"));
        Assert.assertTrue(prompt.contains("function Block()"));
        Assert.assertTrue(prompt.contains("get_ui_components"));
        Assert.assertTrue(prompt.contains("交付前自检"));
        Assert.assertTrue(prompt.contains("必须先调用一次 `get_ui_components`"));
        Assert.assertFalse(prompt.contains("# generated from cuteui@"));
    }

    @Test
    public void cuteUiProtocolInjectionIsIdempotent() {
        String once = AgentPrompt.ensureCuteUiProtocol("base prompt");
        String twice = AgentPrompt.ensureCuteUiProtocol(once);

        Assert.assertEquals(once, twice);
        Assert.assertEquals(1, countOccurrences(twice, AgentPrompt.CUTEUI_PROTOCOL_MARKER));
    }

    @Test
    public void residentPromptKeepsExtendedComponentsOutOfSystemContext() {
        String resident = CuteUiResources.residentPrompt();
        String index = CuteUiResources.componentsIndex();
        String catalog = CuteUiResources.componentsCatalog();

        Assert.assertTrue(resident.contains("MetricCard("));
        Assert.assertFalse(resident.contains("\nSegmentedControl("));
        Assert.assertTrue(index.contains("RadioGroup("));
        Assert.assertFalse(index.contains("SegmentedControl("));
        Assert.assertTrue(catalog.contains("RadioGroup("));
        Assert.assertFalse(catalog.contains("SegmentedControl("));
        Assert.assertFalse(catalog.contains("EntityList("));
        Assert.assertTrue(catalog.contains("color 只能是"));
        Assert.assertTrue(catalog.contains("strokeWidth/opacity 必须是数字"));
    }

    @Test
    public void protocolModeParsesConfigAndSessionMarker() {
        Assert.assertEquals(UiProtocolMode.CUTEUI, UiProtocolMode.parse("openui"));
        Assert.assertEquals(UiProtocolMode.CUTEUI, UiProtocolMode.parse("cute-ui"));
        Assert.assertEquals(UiProtocolMode.NONE, UiProtocolMode.parse("none"));
        Assert.assertEquals(
                UiProtocolMode.CUTEUI,
                UiProtocolMode.fromPrompt(AgentPrompt.CUTEUI_PROTOCOL_MARKER, UiProtocolMode.CUTEUI));
        Assert.assertEquals(
                UiProtocolMode.CUTEUI,
                UiProtocolMode.fromPrompt("plain", UiProtocolMode.CUTEUI));
        Assert.assertFalse(UiProtocolMode.protocolChanged(
                AgentPrompt.OPENUI_PROTOCOL_MARKER, UiProtocolMode.CUTEUI));
        Assert.assertFalse(UiProtocolMode.protocolChanged(
                AgentPrompt.CUTEUI_PROTOCOL_MARKER, UiProtocolMode.CUTEUI));
        Assert.assertFalse(UiProtocolMode.protocolChanged(
                "plain prompt", UiProtocolMode.CUTEUI));
    }

    private static int countOccurrences(String text, String needle) {
        int count = 0;
        int from = 0;
        while ((from = text.indexOf(needle, from)) >= 0) {
            count++;
            from += needle.length();
        }
        return count;
    }
}
