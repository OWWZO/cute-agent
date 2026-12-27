package org.wwz.ai.test.domain.cuteui;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.openui.GetUiComponentsTool;

import java.util.List;
import java.util.Map;

public class CuteUiComponentToolTest {

    private static AgentContext cuteUiContext() {
        return AgentContext.builder()
                .resolvedSystemPrompt("base\n" + AgentPrompt.CUTEUI_PROTOCOL_MARKER)
                .build();
    }

    private static String query(Map<String, Object> params) {
        ToolResultPayload payload = (ToolResultPayload) new GetUiComponentsTool()
                .execute(params, cuteUiContext());
        Assert.assertEquals("目录查询不应以工具失败收场: " + payload.getErrorMsg(),
                Boolean.FALSE, payload.getFailed());
        return String.valueOf(payload.getLlmData());
    }

    @Test
    public void returnsCuteUiIndexForCuteUiSession() {
        AgentContext context = AgentContext.builder()
                .resolvedSystemPrompt("base\n" + AgentPrompt.CUTEUI_PROTOCOL_MARKER)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new GetUiComponentsTool()
                .execute(Map.of(), context);

        String data = String.valueOf(payload.getLlmData());
        Assert.assertTrue(data.contains("cute-ui 扩展组件索引"));
        Assert.assertTrue(data.contains("RadioGroup("));
        Assert.assertFalse(data.contains("SegmentedControl("));
    }

    @Test
    public void returnsCuteUiIndexForLegacyOpenUiSession() {
        AgentContext context = AgentContext.builder()
                .resolvedSystemPrompt("base\n" + AgentPrompt.OPENUI_PROTOCOL_MARKER)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new GetUiComponentsTool()
                .execute(Map.of(), context);

        String data = String.valueOf(payload.getLlmData());
        Assert.assertTrue(data.contains("RadioGroup("));
    }

    /** E2E 原始失败：query='progress' 旧实现直接工具失败；现在应给出可拼装的替代组件。 */
    @Test
    public void englishConceptQueryProgressHitsComposableAlternatives() {
        String data = query(Map.of("query", "progress"));
        Assert.assertTrue(data.contains("Steps("));
        Assert.assertTrue(data.contains("MetricCard("));
        Assert.assertFalse(data.contains("NO_MATCH"));
    }

    @Test
    public void englishConceptQueriesHit() {
        Assert.assertTrue(query(Map.of("query", "todo")).contains("Checkbox("));
        Assert.assertTrue(query(Map.of("query", "checklist")).contains("CheckBoxGroup("));
        Assert.assertTrue(query(Map.of("query", "table")).contains("Table("));
        Assert.assertTrue(query(Map.of("query", "table")).contains("EditableTable("));
        Assert.assertTrue(query(Map.of("query", "form")).contains("Form("));
        Assert.assertTrue(query(Map.of("query", "chart")).contains("Chart("));
        Assert.assertTrue(query(Map.of("query", "chart")).contains("Sparkline("));
        Assert.assertTrue(query(Map.of("query", "list")).contains("List("));
        Assert.assertTrue(query(Map.of("query", "button")).contains("Button("));
        // Input/Slider 是核心组件、不在扩展目录里，也必须能查到签名。
        Assert.assertTrue(query(Map.of("query", "input")).contains("Input("));
        Assert.assertTrue(query(Map.of("query", "slider")).contains("Slider("));
    }

    @Test
    public void chineseConceptQueriesHit() {
        Assert.assertTrue(query(Map.of("query", "进度")).contains("Steps("));
        Assert.assertTrue(query(Map.of("query", "待办清单")).contains("Checkbox("));
        Assert.assertTrue(query(Map.of("query", "表格")).contains("Table("));
        Assert.assertTrue(query(Map.of("query", "表单")).contains("Form("));
        Assert.assertTrue(query(Map.of("query", "图表")).contains("Chart("));
        Assert.assertTrue(query(Map.of("query", "输入框")).contains("Input("));
        Assert.assertTrue(query(Map.of("query", "按钮")).contains("Button("));
    }

    @Test
    public void groupNameAndCategoryAliasesHit() {
        Assert.assertTrue(query(Map.of("query", "表单与交互")).contains("Form("));
        Assert.assertTrue(query(Map.of("category", "charts")).contains("Chart("));
        Assert.assertTrue(query(Map.of("category", "表单")).contains("Form("));
        Assert.assertTrue(query(Map.of("category", "列表与卡片")).contains("List("));
    }

    @Test
    public void coreComponentByNameHits() {
        String data = query(Map.of("names", List.of("Table", "Input")));
        Assert.assertTrue(data.contains("Table(columns:"));
        Assert.assertTrue(data.contains("Input(value?:"));
    }

    @Test
    public void aliasNameLookupHits() {
        String data = query(Map.of("names", List.of("Progress")));
        Assert.assertTrue(data.contains("Steps("));
        Assert.assertFalse(data.contains("NO_MATCH"));
    }

    @Test
    public void retiredNamesResolveWithoutReportingMissing() {
        String data = query(Map.of("names", List.of("BarChart", "MiniLineChart", "Wizard", "SearchImage", "SwitchGroup")));
        Assert.assertTrue(data.contains("Chart("));
        Assert.assertTrue(data.contains("Sparkline("));
        Assert.assertTrue(data.contains("Steps("));
        Assert.assertTrue(data.contains("Image("));
        Assert.assertTrue(data.contains("CheckBoxGroup("));
        Assert.assertFalse(data.contains("未命中："));
    }

    /** 真查不到：结构化诊断（分组 + 建议 query + 全量索引入口），不是死路报错。 */
    @Test
    public void unknownQueryReturnsStructuredDiagnosticNotFailure() {
        String data = query(Map.of("query", "no-such-component-xyz"));
        Assert.assertTrue(data.contains("NO_MATCH"));
        Assert.assertTrue(data.contains("Available groups:"));
        Assert.assertTrue(data.contains("表单与交互"));
        Assert.assertTrue(data.contains("Suggested queries (English):"));
        Assert.assertTrue(data.contains("Suggested queries (中文):"));
        Assert.assertTrue(data.contains("get_ui_components() with no arguments"));
        Assert.assertTrue(data.contains("Do not invent a component"));
    }

    @Test
    public void repeatedNamesQueryInSameSessionReturnsStubAndDeltaOnly() {
        AgentContext context = cuteUiContext();
        GetUiComponentsTool tool = new GetUiComponentsTool();

        String first = String.valueOf(tool.execute(
                Map.of("names", List.of("Table", "Input")), context)
                instanceof ToolResultPayload payload ? payload.getLlmData() : "");
        Assert.assertTrue(first.contains("Table(columns:"));

        String repeat = String.valueOf(tool.execute(
                Map.of("names", List.of("Table", "Input")), context)
                instanceof ToolResultPayload payload ? payload.getLlmData() : "");
        Assert.assertTrue(repeat.contains("已加载过"));
        Assert.assertFalse(repeat.contains("Table(columns:"));

        String delta = String.valueOf(tool.execute(
                Map.of("names", List.of("Table", "Chart")), context)
                instanceof ToolResultPayload payload ? payload.getLlmData() : "");
        Assert.assertTrue(delta.contains("Chart("));
        Assert.assertFalse(delta.contains("Table(columns:"));
    }
}
