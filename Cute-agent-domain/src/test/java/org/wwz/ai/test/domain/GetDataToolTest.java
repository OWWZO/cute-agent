package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.rag.model.query.DataAgentChatQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgress;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgressListener;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.artifact.ToolArtifactSource;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.GetDataTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileSystemException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeast;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import org.mockito.ArgumentCaptor;

/** get_data：取数落 CSV、行数上限与路径约束。 */
public class GetDataToolTest {

    private Path workspace;
    private DataAgentQueryService queryService;
    private GetDataTool tool;
    private AgentContext context;
    private Printer printer;

    @Before
    public void setUp() throws Exception {
        workspace = Files.createTempDirectory("get-data-tool");
        queryService = mock(DataAgentQueryService.class);
        printer = mock(Printer.class);
        when(queryService.maxResultRows()).thenReturn(20_000);
        when(queryService.apiChatQueryStreaming(
                any(DataAgentChatQuery.class), any(DataQueryProgressListener.class)))
                .thenAnswer(invocation ->
                        queryService.apiChatQueryStrict(invocation.getArgument(0)));

        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .rootTemplate(workspace.toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(
                options,
                new WorkspacePathGuard(),
                mock(SkillRegistry.class),
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        tool = new GetDataTool(workspaceService, options);
        context = AgentContext.builder()
                .requestId("req-get-data")
                .sessionId("session-get-data")
                .workspaceRoot(workspace.toString())
                .printer(printer)
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .cuteConfig(new CuteConfig())
                        .fileArtifactPort(mock(FileArtifactPort.class))
                        .dataAgentQueryService(queryService)
                        .build())
                .build();
    }

    @Test
    public void writesCsvAndReturnsMetadataOnly() throws Exception {
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING"), column("amount", "DECIMAL")),
                        List.of(
                                Map.of("city", "北京", "amount", new BigDecimal("12.50")),
                                Map.of("city", "上海,浦东", "amount", new BigDecimal("8"))))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "sales/out.csv"), context);

        Assert.assertFalse(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals("sales/out.csv", data.get("path"));
        Assert.assertEquals(2, data.get("rows"));
        Assert.assertEquals(Boolean.FALSE, data.get("truncated"));
        Assert.assertNull("数据正文不得进入模型上下文", data.get("data"));
        List<?> columns = (List<?>) data.get("columns");
        Assert.assertEquals("city", ((Map<?, ?>) columns.get(0)).get("name"));
        Assert.assertEquals("decimal", ((Map<?, ?>) columns.get(1)).get("type"));

        String csv = Files.readString(workspace.resolve("sales/out.csv"), StandardCharsets.UTF_8);
        Assert.assertTrue(csv.startsWith("city,amount\n"));
        Assert.assertTrue(csv.contains("北京,12.50"));
        Assert.assertTrue(csv.contains("\"上海,浦东\",8"));
    }

    @Test
    public void streamsPhasesAndReturnsChartPreviewMetadata() throws Exception {
        when(queryService.apiChatQueryStreaming(
                any(DataAgentChatQuery.class), any(DataQueryProgressListener.class)))
                .thenAnswer(invocation -> {
                    DataQueryProgressListener listener = invocation.getArgument(1);
                    listener.onProgress(DataQueryProgress.generateSql("先确认渠道和销售额"));
                    listener.onProgress(DataQueryProgress.executeSql(
                            "SELECT city, SUM(amount) FROM sales GROUP BY city"));
                    return List.of(result(
                            List.of(column("city", "STRING"), column("amount", "DECIMAL")),
                            List.of(
                                    Map.of("city", "北京", "amount", new BigDecimal("12.50")),
                                    Map.of("city", "上海", "amount", new BigDecimal("8")))));
                });
        context.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .toolCallId("call-stream")
                .toolName("get_data")
                .build());

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "preview.csv"), context);

        Assert.assertFalse(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(2, data.get("previewRows"));
        Assert.assertEquals(Boolean.FALSE, data.get("previewTruncated"));
        Assert.assertEquals(2, ((List<?>) data.get("dataList")).size());
        Assert.assertEquals(4, ((List<?>) data.get("phases")).size());
        Map<?, ?> firstColumn = (Map<?, ?>) ((List<?>) data.get("columnList")).get(0);
        Assert.assertEquals("city", firstColumn.get("guid"));
        Assert.assertEquals("string", firstColumn.get("dataType"));

        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(printer, atLeast(4)).send(
                eq("call-stream"), eq("tool_call"), payloadCaptor.capture(), eq(false));
        Assert.assertTrue(payloadCaptor.getAllValues().stream()
                .filter(Map.class::isInstance)
                .map(Map.class::cast)
                .anyMatch(item -> item.get("dataQuery") instanceof Map<?, ?> query
                        && "generate_sql".equals(query.get("phase"))));
    }

    @Test
    public void previewIsCappedAtTwoHundredRows() throws Exception {
        List<Map<String, Object>> rows = new java.util.ArrayList<>();
        for (int index = 0; index < 250; index++) {
            rows.add(Map.of("city", "城市" + index));
        }
        when(queryService.apiChatQueryStreaming(
                any(DataAgentChatQuery.class), any(DataQueryProgressListener.class)))
                .thenReturn(List.of(result(List.of(column("city", "STRING")), rows)));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "列出城市", "outputPath", "large.csv"), context);

        Assert.assertFalse(payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(200, data.get("previewRows"));
        Assert.assertEquals(200, ((List<?>) data.get("dataList")).size());
        Assert.assertEquals(Boolean.TRUE, data.get("previewTruncated"));
    }

    @Test
    public void progressKeepsToolCallIdWhenListenerRunsOnAnotherThread() throws Exception {
        when(queryService.apiChatQueryStreaming(
                any(DataAgentChatQuery.class), any(DataQueryProgressListener.class)))
                .thenAnswer(invocation -> {
                    DataQueryProgressListener listener = invocation.getArgument(1);
                    Thread sseThread = new Thread(() -> {
                        listener.onProgress(DataQueryProgress.generateSql("先确认渠道"));
                        listener.onProgress(DataQueryProgress.executeSql(
                                "SELECT city, SUM(amount) FROM sales GROUP BY city"));
                    });
                    sseThread.start();
                    sseThread.join(5_000);
                    return List.of(result(
                            List.of(column("city", "STRING")),
                            List.of(Map.of("city", "北京"))));
                });
        context.bindCurrentToolArtifactSource(ToolArtifactSource.builder()
                .toolCallId("call-from-tool")
                .toolItemId("item-from-tool")
                .toolName("get_data")
                .build());

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "threaded.csv"), context);

        Assert.assertFalse(payload.getFailed());
        ArgumentCaptor<Object> payloadCaptor = ArgumentCaptor.forClass(Object.class);
        verify(printer, atLeast(3)).send(
                eq("call-from-tool"), eq("tool_call"), payloadCaptor.capture(), eq(false));
        Assert.assertTrue(payloadCaptor.getAllValues().stream()
                .filter(Map.class::isInstance)
                .map(Map.class::cast)
                .allMatch(item -> "call-from-tool".equals(item.get("toolCallId"))
                        && "item-from-tool".equals(item.get("toolItemId"))));
    }

    @Test
    public void escapesFormulaInjectionEvenAfterLeadingWhitespace() throws Exception {
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING"), column("amount", "DECIMAL")),
                        List.of(
                                Map.of("city", " =\tHYPERLINK(\"http://evil\")",
                                        "amount", new BigDecimal("1")),
                                Map.of("city", "@SUM(A1:A2)", "amount", new BigDecimal("2"))))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "formula.csv"), context);

        Assert.assertFalse(payload.getFailed());
        String csv = Files.readString(
                workspace.resolve("formula.csv"), StandardCharsets.UTF_8);
        Assert.assertTrue(csv.contains("\"' =\tHYPERLINK"));
        Assert.assertTrue(csv.contains("'@SUM(A1:A2)"));
    }

    @Test
    public void rejectsMaxRowsAboveConfiguredLimit() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "maxRows", 20_001), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("20000"));
    }

    @Test
    public void mapsRowsBySqlAliasWhenDisplayNameDiffers() throws Exception {
        DataQueryColumn city = column("城市", "STRING");
        city.setGuid("city");
        city.setCol("city");
        DataQueryColumn amount = column("销售额", "DECIMAL");
        amount.setGuid("sum(amount)");
        amount.setCol("SUM(amount)");
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(city, amount),
                        List.of(Map.of("city", "北京", "sum(amount)", new BigDecimal("12.50"))))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "mapped.csv"), context);

        Assert.assertFalse(payload.getFailed());
        String csv = Files.readString(workspace.resolve("mapped.csv"), StandardCharsets.UTF_8);
        Assert.assertTrue(csv, csv.startsWith("城市,销售额\n"));
        Assert.assertTrue(csv, csv.contains("北京,12.50"));
    }

    @Test
    public void emptyResultDoesNotWriteFile() throws Exception {
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING")), List.of())));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "不存在的城市"), context);

        Assert.assertTrue(payload.getFailed());
        try (Stream<Path> files = Files.list(workspace)) {
            Assert.assertEquals(0, files.count());
        }
    }

    @Test
    public void rejectsAbsoluteOutputPath() {
        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "/tmp/escape.csv"), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("relative"));
    }

    @Test
    public void rejectsSymlinkedOutputDirectoryOutsideWorkspace() throws Exception {
        Path outside = Files.createTempDirectory("get-data-outside");
        try {
            Files.createSymbolicLink(workspace.resolve("linked"), outside);
        } catch (UnsupportedOperationException | FileSystemException exception) {
            return;
        }
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING")),
                        List.of(Map.of("city", "北京")))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计", "outputPath", "linked/out.csv"), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertFalse(Files.exists(outside.resolve("out.csv")));
    }

    @Test
    public void rejectsSymlinkAsCsvTarget() throws Exception {
        Path outside = Files.createTempDirectory("get-data-target-outside");
        Path outsideFile = outside.resolve("outside.csv");
        Files.writeString(outsideFile, "untouched");
        try {
            Files.createSymbolicLink(workspace.resolve("linked.csv"), outsideFile);
        } catch (UnsupportedOperationException | FileSystemException exception) {
            return;
        }
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING")),
                        List.of(Map.of("city", "北京")))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计", "outputPath", "linked.csv"), context);

        Assert.assertTrue(payload.getFailed());
        Assert.assertEquals("untouched", Files.readString(outsideFile));
    }

    @Test
    public void rejectsDotSlashSkillsOutputPath() {
        for (String path : List.of("./skills/x.csv", "././skills/x.csv", "skills\\x.csv")) {
            ToolResultPayload payload = (ToolResultPayload) tool.execute(
                    Map.of("query", "按城市统计销售额", "outputPath", path), context);

            Assert.assertTrue(path, payload.getFailed());
            Assert.assertTrue(path, payload.getErrorMsg().contains("skills"));
        }
    }

    @Test
    public void keepsInnerDotSlashInsideWorkspace() throws Exception {
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING")),
                        List.of(Map.of("city", "北京")))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "sales/./out.csv"), context);

        Assert.assertFalse(payload.getFailed());
        Assert.assertTrue(Files.isRegularFile(workspace.resolve("sales/out.csv")));
    }

    @Test
    public void directoryOutputPathGetsGeneratedFileName() throws Exception {
        when(queryService.apiChatQueryStrict(any(DataAgentChatQuery.class)))
                .thenReturn(List.of(result(
                        List.of(column("city", "STRING")),
                        List.of(Map.of("city", "北京")))));

        ToolResultPayload payload = (ToolResultPayload) tool.execute(
                Map.of("query", "按城市统计销售额", "outputPath", "reports/"), context);

        Assert.assertFalse(payload.getFailed());
        String path = String.valueOf(((Map<?, ?>) payload.getLlmData()).get("path"));
        Assert.assertTrue(path, path.startsWith("reports/query-"));
        Assert.assertTrue(path, path.endsWith(".csv"));
        Assert.assertTrue(Files.isRegularFile(workspace.resolve(path)));
    }

    private static DataQueryResult result(List<DataQueryColumn> columns,
                                          List<Map<String, Object>> rows) {
        DataQueryResult result = new DataQueryResult();
        result.setLoadSucceed(true);
        result.setColumnList(columns);
        result.setDataList(rows);
        result.setNl2sqlResult("SELECT city, SUM(amount) FROM sales GROUP BY city");
        return result;
    }

    private static DataQueryColumn column(String name, String type) {
        DataQueryColumn column = new DataQueryColumn();
        column.setName(name);
        column.setDataType(type);
        return column;
    }
}
