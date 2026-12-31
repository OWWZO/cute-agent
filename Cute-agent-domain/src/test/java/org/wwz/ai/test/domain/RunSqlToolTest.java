package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Before;
import org.junit.Test;
import org.wwz.ai.domain.agent.adapter.port.FileArtifactPort;
import org.wwz.ai.domain.agent.adapter.port.HomeFileClient;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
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
    private HomeFileClient homeClient;

    @Before
    public void setUp() throws Exception {
        workspace = Files.createDirectories(
                Files.createTempDirectory("run-sql-tool").resolve("1/home/workspace"));
        queryService = mock(DataAgentQueryService.class);
        WorkspaceRuntimeOptions options = WorkspaceRuntimeOptions.builder()
                .enabled(true)
                .homeRoot(workspace.getParent().getParent().getParent().toString())
                .build();
        WorkspaceService workspaceService = new WorkspaceService(
                options,
                new WorkspacePathGuard(),
                mock(SkillRegistry.class),
                new SkillVirtualPaths(SkillRuntimeOptions.builder().enabled(false).build()));
        // Home API 替身（第二批）：stat 判重 + 流式登记落临时 Home，
        // ifAbsent 撞名回 409，与 Python 语义一致。
        homeClient = mock(HomeFileClient.class);
        when(homeClient.isAvailable()).thenReturn(true);
        Path home = workspace.getParent();
        when(homeClient.stat(anyString(), anyString(), anyString()))
                .thenAnswer(inv -> {
                    Path target = home.resolve((String) inv.getArgument(1));
                    boolean exists = Files.exists(target);
                    return new HomeFileClient.HomeStat(inv.getArgument(0),
                            inv.getArgument(1), exists, "file", false,
                            exists ? Files.size(target) : null, null, null, null,
                            false, 0L);
                });
        when(homeClient.registerArtifactStream(anyString(), anyString(), any(),
                anyString(), anyString(),
                org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyBoolean()))
                .thenAnswer(inv -> {
                    String homePath = inv.getArgument(1);
                    Path target = home.resolve(homePath);
                    boolean ifAbsent = inv.getArgument(6);
                    if (ifAbsent && Files.exists(target)) {
                        throw new org.wwz.ai.domain.agent.adapter.port
                                .HomeClientException(409, "HOME_ARTIFACT_EXISTS",
                                        "artifact already exists: " + homePath);
                    }
                    byte[] bytes = ((java.io.InputStream) inv.getArgument(2))
                            .readAllBytes();
                    long maxBytes = inv.getArgument(5);
                    if (bytes.length > maxBytes) {
                        throw new org.wwz.ai.domain.agent.adapter.port
                                .HomeClientException(413, "HOME_UPLOAD_TOO_LARGE",
                                        "artifact exceeds " + maxBytes + " bytes limit");
                    }
                    Files.createDirectories(target.getParent());
                    Files.write(target, bytes);
                    String hash = java.util.HexFormat.of().formatHex(
                            java.security.MessageDigest.getInstance("SHA-256")
                                    .digest(bytes));
                    return new HomeFileClient.HomeArtifact(homePath,
                            target.getFileName().toString(), (long) bytes.length,
                            hash, 1L, 1L, "text/csv", false);
                });
        workspaceService.setHomeFileClient(homeClient);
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
    public void concurrentAutoNamedQueriesNeverOverwriteEachOther() throws Exception {
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(result(true)));

        Map<String, Object> first = execute(Map.of("sql", "SELECT * FROM orders"));
        Map<String, Object> second = execute(Map.of("sql", "SELECT * FROM orders"));

        Assert.assertNotEquals(first.get("csvPath"), second.get("csvPath"));
        Assert.assertTrue(Files.exists(workspace.resolve((String) first.get("csvPath"))));
        Assert.assertTrue(Files.exists(workspace.resolve((String) second.get("csvPath"))));
    }

    @Test
    public void explicitOutputPathIsNotSilentlyOverwritten() throws Exception {
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(result(true)));

        Map<String, Object> first = execute(Map.of(
                "sql", "SELECT * FROM orders", "outputPath", "data/result.csv"));
        Map<String, Object> second = execute(Map.of(
                "sql", "SELECT * FROM orders", "outputPath", "data/result.csv"));

        Assert.assertEquals("data/result.csv", first.get("csvPath"));
        Assert.assertEquals("data/result-2.csv", second.get("csvPath"));
        Assert.assertTrue(Files.exists(workspace.resolve("data/result-2.csv")));
    }

    @Test
    public void dryRunValidatesWithoutExecuting() throws Exception {
        SqlExecutionResult plan = new SqlExecutionResult("explain SELECT * FROM orders");
        plan.setDataList(List.of(Map.of("PLAN", "SCAN TABLE orders")));
        when(queryService.explainSql(anyString())).thenReturn(plan);

        Map<String, Object> data = execute(
                Map.of("sql", "SELECT * FROM orders", "dryRun", true));

        Assert.assertEquals(true, data.get("dryRun"));
        Assert.assertEquals(true, data.get("ok"));
        Assert.assertEquals(1, ((List<?>) data.get("planRows")).size());
        verify(queryService).explainSql("SELECT * FROM orders");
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

    @Test
    public void expandsMetricPlaceholderBeforeExecution() throws Exception {
        when(queryService.runSql(anyString(), any())).thenReturn(List.of(result(true)));
        IChatMetricRepository metrics = mock(IChatMetricRepository.class);
        when(metrics.listEnabledByCodes(any())).thenReturn(List.of(metric()));

        Map<String, Object> data = execute(
                Map.of("sql", "SELECT metric:sales_amount FROM orders"), metrics);

        Assert.assertEquals("SELECT (pay_amount - refund_amount) FROM orders",
                data.get("expandedSql"));
        Assert.assertEquals(List.of("sales_amount"), data.get("expandedMetrics"));
        verify(queryService).runSql(
                org.mockito.ArgumentMatchers.eq("SELECT (pay_amount - refund_amount) FROM orders"),
                any());
    }

    @Test
    public void unknownMetricFailsWithoutExecution() throws Exception {
        IChatMetricRepository metrics = mock(IChatMetricRepository.class);
        when(metrics.listEnabledByCodes(any())).thenReturn(List.of());

        ToolResultPayload payload = executePayload(
                Map.of("sql", "SELECT metric:nope FROM orders"), metrics);

        Assert.assertEquals(Boolean.TRUE, payload.getFailed());
        Assert.assertTrue(payload.getErrorMsg().contains("未登记的指标：nope"));
        verify(queryService, never()).runSql(anyString(), any());
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input) {
        return execute(input, null);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> execute(Map<String, Object> input, IChatMetricRepository metrics) {
        ToolResultPayload payload = executePayload(input, metrics);
        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        return (Map<String, Object>) payload.getLlmData();
    }

    private ToolResultPayload executePayload(Map<String, Object> input) {
        return executePayload(input, null);
    }

    private ToolResultPayload executePayload(Map<String, Object> input,
                                             IChatMetricRepository metrics) {
        return (ToolResultPayload) tool.execute(input, context(metrics));
    }

    private AgentContext context() {
        return context(null);
    }

    private AgentContext context(IChatMetricRepository metrics) {
        return AgentContext.builder()
                .requestId("req-run-sql")
                .sessionId("session-run-sql")
                .userId("1").workspaceRoot("home:1")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .dataAgentQueryService(queryService)
                        .chatMetricRepository(metrics)
                        .fileArtifactPort(mock(FileArtifactPort.class))
                        .homeFileClient(homeClient)
                        .fileRecordPort(inMemoryFileRecordPort())
                        .environment(testEnvironment())
                        .build())
                .build();
    }

    private static org.springframework.core.env.Environment testEnvironment() {
        org.springframework.core.env.Environment environment =
                mock(org.springframework.core.env.Environment.class);
        when(environment.getProperty("cute.tool.shared-secret"))
                .thenReturn("test-shared-secret");
        return environment;
    }

    private static org.wwz.ai.domain.agent.adapter.port.FileRecordPort
            inMemoryFileRecordPort() {
        java.util.Map<String, org.wwz.ai.domain.agent.adapter.port.FileRecordPort
                .FileRecord> rows = new java.util.concurrent.ConcurrentHashMap<>();
        return new org.wwz.ai.domain.agent.adapter.port.FileRecordPort() {
            @Override
            public boolean insert(FileRecord record) {
                return rows.putIfAbsent(record.getId(), record) == null;
            }

            @Override
            public FileRecord findById(String id) {
                return rows.get(id);
            }

            @Override
            public boolean transitionStatus(String id, String expectedStatus,
                                            String status, String homePath,
                                            Long size, String hash, String metaJson) {
                return false;
            }

            @Override
            public List<FileRecord> listPendingBefore(
                    java.time.LocalDateTime before, int limit) {
                return List.of();
            }
        };
    }

    private ChatMetric metric() {
        ChatMetric metric = new ChatMetric();
        metric.setMetricCode("sales_amount");
        metric.setModelCode("orders");
        metric.setFormula("pay_amount - refund_amount");
        return metric;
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
