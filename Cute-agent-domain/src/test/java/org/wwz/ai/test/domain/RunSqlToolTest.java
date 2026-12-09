package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.data.DataQueryToolNames;
import org.wwz.ai.domain.agent.runtime.tool.data.RunSqlTool;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRegistry;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillVirtualPaths;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspacePathGuard;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** run_sql：只读执行、CSV 落盘、dryRun 与失败语义。 */
public class RunSqlToolTest {

    private Path workspace;
    private DataAgentQueryService queryService;
    private RunSqlTool tool;

    @Before
    public void setUp() throws Exception {
        workspace = Files.createTempDirectory("run-sql-tool");
        queryService = mock(DataAgentQueryService.class);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .rootTemplate(workspace.toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(
                options,
                new WorkspacePathGuard(),
                mock(SkillRegistry.class),
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        tool = new RunSqlTool(workspaceService, options);
    }

    @Test
    public void executesAndWritesCsv() throws Exception {
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(result(true)));

        Map<String, Object> data = execute(Map.of(
                "sql", "SELECT * FROM orders", "outputPath", "data/result.csv"));

        Assert.assertEquals("ok", data.get("status"));
        Assert.assertEquals(2, ((Number) data.get("rowCount")).intValue());
        Assert.assertEquals("data/result.csv", data.get("csvPath"));
        Assert.assertEquals("SELECT * FROM orders", data.get("sql"));
        Path csv = workspace.resolve("data/result.csv");
        Assert.assertTrue(Files.exists(csv));
        String content = Files.readString(csv, StandardCharsets.UTF_8);
        Assert.assertTrue(content.startsWith("客户名称,销售额"));
        Assert.assertTrue(content.contains("张三,10"));
        Assert.assertTrue(content.contains("李四,20"));
        Assert.assertEquals(2, ((List<?>) data.get("rows")).size());
    }

    @Test
    public void dryRunValidatesWithoutExecuting() throws Exception {
        Map<String, Object> data = execute(
                Map.of("sql", "SELECT * FROM orders", "dryRun", true));

        Assert.assertEquals(true, data.get("dryRun"));
        verify(queryService).validateSql("SELECT * FROM orders");
        verify(queryService, never()).runSql(anyString(), any());
        Assert.assertNull(data.get("csvPath"));
    }

    @Test
    public void emptyResultReturnsHintWithoutCsv() throws Exception {
        DataQueryResult empty = result(true);
        empty.setDataList(List.of());
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(empty));

        Map<String, Object> data = execute(Map.of("sql", "SELECT * FROM orders"));

        Assert.assertEquals(0, ((Number) data.get("rowCount")).intValue());
        Assert.assertEquals("查询成功但没有数据", data.get("hint"));
        Assert.assertNull(data.get("csvPath"));
    }

    @Test
    public void loadFailureReturnsFailedPayload() throws Exception {
        DataQueryResult failed = result(false);
        failed.setErrorMessage("Unknown column 'x'");
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(failed));

        ToolResultPayload payload = executePayload(Map.of("sql", "SELECT x FROM orders"));

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("Unknown column"));
    }

    @Test
    public void validationErrorBecomesFailure() throws Exception {
        when(queryService.runSql(anyString(), any()))
                .thenThrow(new IllegalArgumentException("未登记的模型：nope"));

        ToolResultPayload payload = executePayload(Map.of("sql", "SELECT * FROM nope"));

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("未登记的模型：nope"));
    }

    @Test
    public void usesSharedToolNameConstant() {
        Assert.assertEquals(DataQueryToolNames.RUN_SQL, tool.getName());
        Assert.assertTrue(DataQueryToolNames.ALL.contains(tool.getName()));
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input) {
        ToolResultPayload payload = executePayload(input);
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        return (Map<String, Object>) payload.getLlmData();
    }

    private ToolResultPayload executePayload(Map<String, Object> input) {
        return (ToolResultPayload) tool.execute(input, context());
    }

    private AgentContext context() {
        return AgentContext.builder()
                .requestId("req-run-sql")
                .sessionId("session-run-sql")
                .workspaceRoot(workspace.toString())
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .dataAgentQueryService(queryService)
                        .fileArtifactPort(mock(FileArtifactPort.class))
                        .build())
                .build();
    }

    private DataQueryResult result(boolean success) {
        DataQueryColumn name = new DataQueryColumn();
        name.setGuid("name");
        name.setCol("name");
        name.setName("客户名称");
        name.setDataType("varchar");
        DataQueryColumn total = new DataQueryColumn();
        total.setGuid("total");
        total.setCol("total");
        total.setName("销售额");
        total.setDataType("decimal");

        Map<String, Object> first = new LinkedHashMap<>();
        first.put("name", "张三");
        first.put("total", 10);
        Map<String, Object> second = new LinkedHashMap<>();
        second.put("name", "李四");
        second.put("total", 20);

        DataQueryResult result = new DataQueryResult();
        result.setLoadSucceed(success);
        result.setColumnList(List.of(name, total));
        result.setDataList(List.of(first, second));
        return result;
    }
}
