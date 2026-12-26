package org.wwz.ai.test.domain.openui;

import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.openui.GetUiComponentsTool;
import org.wwz.ai.domain.agent.runtime.tool.common.openui.OpenUiCatalogLoadStateStore;
import org.wwz.ai.domain.agent.runtime.tool.state.AgentStatePaths;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentContextFactory;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * get_ui_components 只读目录工具：返回扩展组件文本，且不重复收录常驻组件。
 */
public class GetUiComponentsToolTest {

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Test
    public void shouldExposeSelectionParameterSchema() {
        GetUiComponentsTool tool = new GetUiComponentsTool();

        Assert.assertEquals("get_ui_components", tool.getName());

        Map<?, ?> parameters = (Map<?, ?>) tool.toParams();
        Assert.assertEquals("object", parameters.get("type"));
        Assert.assertEquals(List.of(), parameters.get("required"));
        Assert.assertEquals(Set.of("query", "category", "names"),
                ((Map<?, ?>) parameters.get("properties")).keySet());
    }

    @Test
    public void shouldReturnCompactIndexAsPlainText() {
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(Map.of(), null);

        Assert.assertFalse(result.getFailed());
        Assert.assertTrue(result.getLlmData() instanceof String);
        String index = (String) result.getLlmData();

        Assert.assertTrue(index.contains("Map("));
        Assert.assertTrue(index.contains("Svg("));
        Assert.assertTrue(index.contains("HtmlView("));
        // 常驻组件不应在扩展目录里重复出现（避免模型看到两份签名）。
        Assert.assertFalse(index.contains("Col(children"));
        Assert.assertFalse(index.contains("Title(text"));
        // 索引不带描述，完整定义按需取。
        Assert.assertFalse(index.contains("Street map fitted"));
        Assert.assertTrue(index.length() < 20_000);
    }

    @Test
    public void shouldReturnIndexWhenContextIsNull() {
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(Map.of(), null);

        String index = (String) result.getLlmData();
        Assert.assertEquals(index, result.getToolResult());
        Assert.assertEquals(index, result.getModelContent().text());
    }

    @Test
    public void shouldReturnFullDefinitionByName() {
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(
                Map.of("names", List.of("HeatmapChart")), null);

        Assert.assertEquals(Boolean.FALSE, result.getFailed());
        String text = (String) result.getLlmData();
        Assert.assertTrue(text.contains("HeatmapChart(data:"));
        Assert.assertTrue(text.contains("Grid of values"));
        Assert.assertFalse(text.contains("Map(markers"));
    }

    @Test
    public void shouldReportMissingNamesAlongsideMatchingSignatures() throws Exception {
        AgentContext context = newContext("req-cuteui", "session-cuteui");
        context.setResolvedSystemPrompt(AgentPrompt.CUTEUI_PROTOCOL_MARKER);
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(
                Map.of("names", List.of("Svg", "Rect", "Circle", "SvgLabelMissing")), context);
        String text = (String) result.getLlmData();
        Assert.assertTrue(text.contains("Svg("));
        Assert.assertTrue(text.contains("Rect("));
        Assert.assertTrue(text.contains("Circle("));
        Assert.assertTrue(text.contains("未命中：SvgLabelMissing"));
        Assert.assertTrue(text.contains("Stack"));
    }

    @Test
    public void shouldReturnFullDefinitionsByCategory() {
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(
                Map.of("category", "Charts (2D)"), null);

        Assert.assertEquals(Boolean.FALSE, result.getFailed());
        String text = (String) result.getLlmData();
        Assert.assertTrue(text.contains("### Charts (2D)"));
        Assert.assertTrue(text.contains("BarChart("));
        Assert.assertFalse(text.contains("HtmlView("));
    }

    @Test
    public void shouldReturnDiagnosticForUnknownQuery() {
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool().execute(
                Map.of("query", "no-such-component"), null);

        // 查不到是正常搜索结果：结构化诊断而非工具失败，避免模型放弃输出界面。
        Assert.assertEquals(Boolean.FALSE, result.getFailed());
        String text = (String) result.getLlmData();
        Assert.assertTrue(text.contains("NO_MATCH"));
        Assert.assertTrue(text.contains("Available groups:"));
        Assert.assertTrue(text.contains("Layout"));
        Assert.assertTrue(text.contains("Suggested queries"));
        Assert.assertTrue(text.contains("get_ui_components() with no arguments"));
    }

    @Test
    public void shouldStubResultAndObservationOnRepeatedCallInSameContext() throws Exception {
        AgentContext context = newContext("req-repeat", "session-openui");
        GetUiComponentsTool tool = new GetUiComponentsTool(new OpenUiCatalogLoadStateStore());

        ToolResultPayload first = (ToolResultPayload) tool.execute(Map.of(), context);
        ToolResultPayload second = (ToolResultPayload) tool.execute(Map.of(), context);

        String catalog = (String) first.getLlmData();
        Assert.assertEquals(catalog, first.getModelContent().text());
        Assert.assertEquals(catalog, second.getLlmData());
        // 去重时返回值本身就是提示：模型、落库、前端三处消费同一份数据。
        Assert.assertEquals(GetUiComponentsTool.ALREADY_LOADED_OBSERVATION, second.getToolResult());
        Assert.assertEquals(GetUiComponentsTool.ALREADY_LOADED_OBSERVATION, second.getModelContent().text());
        Assert.assertEquals(second.getModelContent().text(), second.getToolResult());
        Assert.assertTrue(context.getLoadedOpenUiCatalogVersion() != null);
        Assert.assertTrue(Files.isRegularFile(storeFile("session-openui")));
    }

    @Test
    public void shouldHydrateSidecarOnNextTurn() throws Exception {
        AgentContext firstTurn = newContext("req-turn-1", "session-openui");
        new GetUiComponentsTool(new OpenUiCatalogLoadStateStore()).execute(Map.of(), firstTurn);

        AgentContext nextTurn = newContext("req-turn-2", "session-openui");
        new OpenUiCatalogLoadStateStore().hydrate(nextTurn);
        ToolResultPayload result = (ToolResultPayload) new GetUiComponentsTool(
                new OpenUiCatalogLoadStateStore()).execute(Map.of(), nextTurn);

        Assert.assertEquals(GetUiComponentsTool.ALREADY_LOADED_OBSERVATION, result.getModelContent().text());
        Assert.assertTrue(((String) result.getLlmData()).contains("Map("));
    }

    @Test
    public void shouldReturnFullCatalogAfterStateCleared() throws Exception {
        OpenUiCatalogLoadStateStore store = new OpenUiCatalogLoadStateStore();
        AgentContext context = newContext("req-clear", "session-openui");
        GetUiComponentsTool tool = new GetUiComponentsTool(store);
        tool.execute(Map.of(), context);

        store.clear(context);
        Assert.assertNull(context.getLoadedOpenUiCatalogVersion());
        Assert.assertFalse(Files.exists(storeFile("session-openui")));

        ToolResultPayload result = (ToolResultPayload) tool.execute(Map.of(), context);

        Assert.assertEquals(result.getLlmData(), result.getModelContent().text());
        Assert.assertTrue(context.getLoadedOpenUiCatalogVersion() != null);
    }

    @Test
    public void subAgentShouldNotReuseMainCatalogState() throws Exception {
        OpenUiCatalogLoadStateStore store = new OpenUiCatalogLoadStateStore();
        AgentContext parent = newContext("req-parent", "session-openui");
        new GetUiComponentsTool(store).execute(Map.of(), parent);

        AgentContext child = SubAgentContextFactory.create(
                parent, "prompt", "desc", new ToolCollection(), "openui-child",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        Assert.assertNull(child.getLoadedOpenUiCatalogVersion());
        store.hydrate(child);

        ToolResultPayload childResult = (ToolResultPayload) new GetUiComponentsTool(store)
                .execute(Map.of(), child);
        Assert.assertEquals(childResult.getLlmData(), childResult.getModelContent().text());
        store.persist(child, child.getLoadedOpenUiCatalogVersion());
        Assert.assertTrue(Files.isRegularFile(storeFile(child.getSessionId())));
        Assert.assertTrue(Files.isRegularFile(storeFile("session-openui")));

        store.clear(child);
        Assert.assertFalse(Files.exists(storeFile(child.getSessionId())));
        Assert.assertTrue("子 Agent 不得删除主会话 sidecar",
                Files.isRegularFile(storeFile("session-openui")));
    }

    private AgentContext newContext(String requestId, String sessionId) throws Exception {
        return AgentContext.builder()
                .requestId(requestId)
                .sessionId(sessionId)
                .workspaceRoot(workspaceRoot().toString())
                .build();
    }

    private Path workspaceRoot() throws Exception {
        return folder.getRoot().toPath();
    }

    private Path storeFile(String sessionId) throws Exception {
        return AgentStatePaths.agentStateDir(workspaceRoot().toString(), sessionId)
                .resolve(OpenUiCatalogLoadStateStore.STORE_FILE_NAME);
    }
}
