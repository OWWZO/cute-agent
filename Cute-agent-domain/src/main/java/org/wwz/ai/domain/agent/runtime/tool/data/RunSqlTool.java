package org.wwz.ai.domain.agent.runtime.tool.data;

import com.alibaba.fastjson.JSON;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.metric.MetricPlaceholderExpander;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;
import org.wwz.ai.domain.agent.runtime.tool.workspace.AbstractWorkspacePathTool;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceFileRegistration;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceRuntimeOptions;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceService;

import java.io.BufferedWriter;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * 执行 Agent 手写的只读 SQL，并把完整结果写成工作区 CSV。
 * <p>回传给模型的只有列类型、预览行与文件路径；真实执行 SQL（重写后的物理表名）
 * 不会出现在 observation 里。</p>
 */
@Slf4j
public class RunSqlTool extends AbstractWorkspacePathTool {

    private static final String CSV_EXTENSION = ".csv";
    private static final int PREVIEW_MAX_ROWS = 200;
    private static final int PREVIEW_MAX_CHARS = 20_000;
    private static final int PLAN_MAX_ROWS = 20;
    private static final int PLAN_MAX_CHARS = 4_000;
    private static final Pattern METRIC_TOKEN =
            Pattern.compile("metric:([A-Za-z0-9_]+)", Pattern.CASE_INSENSITIVE);
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSS");

    /**
     * 同毫秒并发序号：时间戳只到毫秒，仍可能两个子 Agent 同时落盘。
     * 进程内原子自增保证同一毫秒内也不会撞名。
     */
    private static final java.util.concurrent.atomic.AtomicInteger FILE_SEQ =
            new java.util.concurrent.atomic.AtomicInteger();

    public RunSqlTool(WorkspaceService workspaceService,
                      WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return DataQueryToolNames.RUN_SQL;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.mutating(ToolSideEffectScope.WORKSPACE, false, false, false);
    }

    @Override
    public String getDescription() {
        return "执行只读 SELECT，并把完整结果写成工作区 CSV。"
                + "只返回列类型、预览行、行数和 csvPath，不返回完整数据。"
                + "SQL 直接使用 get_model_schema 给出的模型编码与字段名，不要写物理表名。"
                + "指标可写 metric:<code>（get_model_schema 的 metrics 段给出编码），会展开成口径公式。"
                + "最多关联 3 个模型；JOIN 必须命中已登记关系。"
                + "写错时按返回的错误修正后重跑，每次调用都会有独立结果。"
                + "dryRun=true 会先做静态校验再向数据库要执行计划，不取数。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> sql = new LinkedHashMap<>();
        sql.put("type", "string");
        sql.put("description", "只读 SELECT；表名用模型编码，字段名用 get_model_schema 返回的 id");

        Map<String, Object> dryRun = new LinkedHashMap<>();
        dryRun.put("type", "boolean");
        dryRun.put("description", "只做静态校验 + 数据库 EXPLAIN，不取数、不写 CSV，默认 false");

        Map<String, Object> outputPath = new LinkedHashMap<>();
        outputPath.put("type", "string");
        outputPath.put("description", "选填，CSV 路径（相对会话工作区）；省略时落在 data/ 下自动命名");

        Map<String, Object> maxRows = new LinkedHashMap<>();
        maxRows.put("type", "integer");
        maxRows.put("description", "选填，最多返回多少行；服务端会再夹一次硬上限");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("sql", sql);
        properties.put("dryRun", dryRun);
        properties.put("outputPath", outputPath);
        properties.put("maxRows", maxRows);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("sql"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return failResult("run_sql 执行失败：缺少 AgentContext");
        }
        DataAgentQueryService queryService = context.getRuntimeDependencies() == null
                ? null
                : context.getRuntimeDependencies().getDataAgentQueryService();
        if (queryService == null) {
            return failResult("run_sql 执行失败：未装配问数服务");
        }

        Map<String, Object> params = ToolArgs.map(input);
        String sql = ToolArgs.str(params.get("sql"));
        try {
            if (StringUtils.isBlank(sql)) {
                return failResult("run_sql 执行失败：sql 不能为空");
            }
            MetricPlaceholderExpander.ExpandedSql expansion = expandMetrics(sql, context);
            String effectiveSql = expansion.sql();
            if (coerceBoolean(params.get("dryRun"), false)) {
                SqlExecutionResult plan = queryService.explainSql(effectiveSql);
                Map<String, Object> fields = new LinkedHashMap<>();
                fields.put("status", "ok");
                fields.put("dryRun", true);
                fields.put("ok", true);
                fields.put("sql", sql);
                putExpansionFields(fields, expansion);
                List<String> planRows = planRows(plan);
                fields.put("planRows", planRows);
                if (planTruncated(plan, planRows)) {
                    fields.put("planTruncated", true);
                }
                fields.put("hint", "静态校验与执行计划均通过，未取数");
                return okResult(fields);
            }

            List<DataQueryResult> results = queryService.runSql(
                    effectiveSql, parseMaxRows(params.get("maxRows")));
            DataQueryResult result = firstResult(results);
            if (result == null) {
                return failResult("run_sql 执行失败：查询没有返回结果");
            }
            if (!Boolean.TRUE.equals(result.getLoadSucceed())) {
                return failResult("run_sql 执行失败："
                        + StringUtils.defaultIfBlank(result.getErrorMessage(), "未知错误"));
            }

            List<Map<String, Object>> rows = result.getDataList() == null
                    ? List.of() : result.getDataList();
            List<DataQueryColumn> columns = result.getColumnList() == null
                    ? List.of() : result.getColumnList();

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("status", "ok");
            fields.put("sql", sql);
            putExpansionFields(fields, expansion);
            fields.put("columns", columns.stream().map(this::columnView).toList());
            fields.put("rowCount", rows.size());
            fields.put("truncated", result.isTruncated());
            if (rows.isEmpty()) {
                fields.put("rows", List.of());
                fields.put("hint", "查询成功但没有数据");
                return okResult(fields);
            }

            Path root = requireCwdRoot(context);
            Path target = resolveTarget(root, params.get("outputPath"));
            // 并发撞名时 writeCsv 会换名重试，必须用真正落盘的那个路径回报给模型。
            target = writeCsv(target, columns, rows, root.toRealPath());
            String relativePath = root.relativize(target).toString().replace('\\', '/');
            try {
                WorkspaceFileRegistration.registerLocalFile(
                        context, WorkspaceService.normalizeCwd(context.getCwd()) + "/" + relativePath, target, "取数落盘");
            } catch (Exception registerError) {
                log.warn("{} run_sql artifact register failed: {}",
                        context.getRequestId(), registerError.getMessage());
            }

            fields.put("csvPath", relativePath);
            fields.put("rows", previewRows(columns, rows));
            return okResult(fields);
        } catch (IllegalArgumentException e) {
            return failResult("run_sql 执行失败：" + e.getMessage());
        } catch (Exception e) {
            log.warn("{} run_sql failed", context.getRequestId(), e);
            return failResult("run_sql 执行失败："
                    + StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    private DataQueryResult firstResult(List<DataQueryResult> results) {
        if (results == null || results.isEmpty()) {
            return null;
        }
        return results.get(0);
    }

    /** 只取 SQL 里出现过的指标编码，再交给展开器做引号感知的精确替换。 */
    private MetricPlaceholderExpander.ExpandedSql expandMetrics(String sql, AgentContext context) {
        IChatMetricRepository repository = context.getRuntimeDependencies() == null
                ? null : context.getRuntimeDependencies().getChatMetricRepository();
        if (repository == null || !sql.toLowerCase(Locale.ROOT).contains("metric:")) {
            return new MetricPlaceholderExpander.ExpandedSql(sql, List.of(), List.of());
        }
        Set<String> requested = new LinkedHashSet<>();
        Matcher matcher = METRIC_TOKEN.matcher(sql);
        while (matcher.find()) {
            requested.add(matcher.group(1));
        }
        if (requested.isEmpty()) {
            return new MetricPlaceholderExpander.ExpandedSql(sql, List.of(), List.of());
        }
        Map<String, ChatMetric> byCode = new LinkedHashMap<>();
        try {
            for (ChatMetric metric : repository.listEnabledByCodes(requested)) {
                if (metric != null && StringUtils.isNotBlank(metric.getMetricCode())) {
                    byCode.put(metric.getMetricCode(), metric);
                }
            }
        } catch (Exception e) {
            log.warn("{} run_sql metric lookup failed: {}", context.getRequestId(), e.getMessage());
            return new MetricPlaceholderExpander.ExpandedSql(sql, List.of(),
                    List.of("指标字典不可用，未展开指标：" + StringUtils.defaultIfBlank(
                            e.getMessage(), e.getClass().getSimpleName())));
        }
        return MetricPlaceholderExpander.expand(sql, byCode);
    }

    private void putExpansionFields(Map<String, Object> fields,
                                    MetricPlaceholderExpander.ExpandedSql expansion) {
        if (expansion.expanded()) {
            fields.put("expandedSql", expansion.sql());
            fields.put("expandedMetrics", expansion.metricCodes());
        }
        if (!expansion.warnings().isEmpty()) {
            fields.put("metricWarnings", expansion.warnings());
        }
    }

    /** EXPLAIN 只回计划文本；最多 20 行 / 4000 字符，避免计划本身撑爆上下文。 */
    private List<String> planRows(SqlExecutionResult plan) {
        if (plan == null || plan.getDataList() == null) {
            return List.of();
        }
        List<String> rows = new ArrayList<>();
        int chars = 0;
        for (Map<String, Object> row : plan.getDataList()) {
            if (rows.size() >= PLAN_MAX_ROWS) {
                break;
            }
            String text = row.values().stream()
                    .filter(Objects::nonNull)
                    .map(String::valueOf)
                    .collect(Collectors.joining(" | "));
            if (!rows.isEmpty() && chars + text.length() > PLAN_MAX_CHARS) {
                break;
            }
            rows.add(text);
            chars += text.length();
        }
        return rows;
    }

    private boolean planTruncated(SqlExecutionResult plan, List<String> rows) {
        int total = plan == null || plan.getDataList() == null ? 0 : plan.getDataList().size();
        return total > rows.size();
    }

    private Map<String, Object> columnView(DataQueryColumn column) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("name", StringUtils.firstNonBlank(column.getName(), column.getGuid(), column.getCol()));
        view.put("type", StringUtils.firstNonBlank(column.getDataType(), column.getColType(), "string"));
        return view;
    }

    /** 预览最多 200 行 / 20k 字符，按行整体加入，避免半行 JSON。 */
    private List<Map<String, Object>> previewRows(List<DataQueryColumn> columns,
                                                  List<Map<String, Object>> rows) {
        List<Map<String, Object>> preview = new ArrayList<>();
        int chars = 0;
        for (Map<String, Object> row : rows) {
            if (preview.size() >= PREVIEW_MAX_ROWS) {
                break;
            }
            Map<String, Object> normalized = normalizeRow(columns, row);
            int rowChars = JSON.toJSONString(normalized).length();
            if (!preview.isEmpty() && chars + rowChars > PREVIEW_MAX_CHARS) {
                break;
            }
            preview.add(normalized);
            chars += rowChars;
        }
        return preview;
    }

    /** 只保留 SQL 里出现过的列，统一小写键，避免把驱动附加列混进 observation。 */
    private Map<String, Object> normalizeRow(List<DataQueryColumn> columns, Map<String, Object> row) {
        Map<String, String> keysByLower = row.keySet().stream()
                .filter(StringUtils::isNotBlank)
                .collect(Collectors.toMap(
                        key -> key.toLowerCase(Locale.ROOT), key -> key, (left, right) -> left));
        Map<String, Object> normalized = new LinkedHashMap<>();
        for (DataQueryColumn column : columns) {
            String key = StringUtils.firstNonBlank(column.getGuid(), column.getCol(), column.getName());
            if (StringUtils.isBlank(key)) {
                continue;
            }
            String display = StringUtils.firstNonBlank(column.getName(), key);
            normalized.put(display, valueFor(row, keysByLower, key));
        }
        return normalized;
    }

    private Object valueFor(Map<String, Object> row, Map<String, String> keysByLower, String key) {
        if (row.containsKey(key)) {
            return row.get(key);
        }
        String actual = keysByLower.get(key.toLowerCase(Locale.ROOT));
        return actual == null ? null : row.get(actual);
    }

    private Path resolveTarget(Path root, Object rawOutputPath) throws IOException {
        String requested = StringUtils.trimToEmpty(ToolArgs.str(rawOutputPath));
        String fileName = "data-query-" + FILE_TIME.format(LocalDateTime.now())
                + "-" + String.format(Locale.ROOT, "%04d",
                        Math.floorMod(FILE_SEQ.getAndIncrement(), 10_000))
                + CSV_EXTENSION;
        String relative;
        if (requested.isEmpty()) {
            relative = "data/" + fileName;
        } else {
            String candidate = normalizeOutputPath(requested);
            rejectUnsafeOutputPath(candidate);
            relative = candidate.endsWith("/") ? candidate + fileName : ensureCsv(candidate);
        }
        if (relative.toLowerCase(Locale.ROOT).startsWith("skills")) {
            throw new IllegalArgumentException("outputPath 必须位于会话工作区内");
        }
        Path realRoot = root.toRealPath();
        Path target = workspaceService.resolveWritablePath(root, relative)
                .toAbsolutePath().normalize();
        if (!isWithinRealRoot(realRoot, target)) {
            throw new IllegalArgumentException("outputPath 必须位于会话工作区内");
        }
        // 显式指定 outputPath 时也不允许静默覆盖：模型按旧路径可能读到别人的结果。
        return uniqueTarget(target);
    }

    /**
     * 目标已存在时追加 {@code -2}、{@code -3}，保证每次取数都是独立文件。
     * <p>并发下两个线程可能同时看到「不存在」，所以真正落盘仍用不覆盖的原子移动，
     * 撞名时由 {@link #writeCsv} 重试。</p>
     */
    private Path uniqueTarget(Path target) {
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return target;
        }
        String fileName = target.getFileName().toString();
        String baseName = fileName.toLowerCase(Locale.ROOT).endsWith(CSV_EXTENSION)
                ? fileName.substring(0, fileName.length() - CSV_EXTENSION.length())
                : fileName;
        for (int index = 2; index < 10_000; index++) {
            Path candidate = target.resolveSibling(baseName + "-" + index + CSV_EXTENSION);
            if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) {
                return candidate;
            }
        }
        throw new IllegalStateException("无法为 CSV 找到未占用的文件名：" + fileName);
    }

    private Path writeCsv(Path target,
                          List<DataQueryColumn> columns,
                          List<Map<String, Object>> rows,
                          Path realRoot) throws IOException {
        Path parent = target.getParent();
        if (parent == null) {
            throw new IOException("CSV 输出路径无效");
        }
        Files.createDirectories(parent);
        if (!parent.toRealPath().startsWith(realRoot) || Files.isSymbolicLink(target)) {
            throw new IOException("CSV 输出路径已不在工作区内");
        }
        Path temporary = Files.createTempFile(parent, ".run-sql-", ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(
                temporary, StandardCharsets.UTF_8, StandardOpenOption.WRITE)) {
            writer.write(renderCsvRow(columns.stream()
                    .map(column -> StringUtils.firstNonBlank(
                            column.getName(), column.getGuid(), column.getCol()))
                    .toList()));
            for (Map<String, Object> row : rows) {
                Map<String, String> keysByLower = row.keySet().stream()
                        .filter(StringUtils::isNotBlank)
                        .collect(Collectors.toMap(
                                key -> key.toLowerCase(Locale.ROOT), key -> key, (left, right) -> left));
                List<String> cells = new ArrayList<>(columns.size());
                for (DataQueryColumn column : columns) {
                    String key = StringUtils.firstNonBlank(column.getGuid(), column.getCol(), column.getName());
                    cells.add(formatCell(valueFor(row, keysByLower, key)));
                }
                writer.write(renderCsvRow(cells));
            }
        } catch (IOException exception) {
            Files.deleteIfExists(temporary);
            throw exception;
        }
        Path candidate = uniqueTarget(target);
        for (int attempt = 0; attempt < 100; attempt++) {
            try {
                // 不带 REPLACE_EXISTING：并发下由文件系统裁决，后到者换名重试。
                Files.move(temporary, candidate, StandardCopyOption.ATOMIC_MOVE);
                return candidate;
            } catch (java.nio.file.FileAlreadyExistsException exception) {
                candidate = uniqueTarget(candidate);
            } catch (IOException exception) {
                Files.deleteIfExists(temporary);
                throw exception;
            }
        }
        Files.deleteIfExists(temporary);
        throw new IOException("CSV 输出路径持续被并发写入占用：" + target);
    }

    private String renderCsvRow(List<String> cells) {
        return cells.stream().map(this::escapeCsv).collect(Collectors.joining(",")) + "\n";
    }

    private String escapeCsv(String value) {
        String text = StringUtils.defaultString(value);
        if (text.contains(",") || text.contains("\"") || text.contains("\n") || text.contains("\r")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }

    private String formatCell(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        return String.valueOf(value);
    }

    private static boolean isWithinRealRoot(Path realRoot, Path target) {
        Path ancestor = target;
        while (ancestor != null && !Files.exists(ancestor, LinkOption.NOFOLLOW_LINKS)) {
            ancestor = ancestor.getParent();
        }
        if (ancestor == null) {
            return false;
        }
        try {
            Path realAncestor = ancestor.toRealPath();
            return realAncestor.resolve(ancestor.relativize(target)).normalize().startsWith(realRoot);
        } catch (IOException exception) {
            return false;
        }
    }

    private static String normalizeOutputPath(String raw) {
        String normalized = raw.strip().replace('\\', '/');
        while (normalized.startsWith("./")) {
            normalized = normalized.substring(2);
        }
        return normalized;
    }

    private static void rejectUnsafeOutputPath(String candidate) {
        if (candidate.startsWith("/")
                || candidate.startsWith("~")
                || candidate.matches("^[A-Za-z]:.*")
                || Path.of(candidate).isAbsolute()) {
            throw new IllegalArgumentException("outputPath 必须是相对会话工作区的路径");
        }
        for (String part : candidate.split("/")) {
            if ("..".equals(part)) {
                throw new IllegalArgumentException("outputPath 不允许包含 ..");
            }
        }
    }

    private static String ensureCsv(String path) {
        return path.toLowerCase(Locale.ROOT).endsWith(CSV_EXTENSION) ? path : path + CSV_EXTENSION;
    }

    private static Integer parseMaxRows(Object value) {
        if (value == null || StringUtils.isBlank(String.valueOf(value))) {
            return null;
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(value).trim());
            return parsed > 0 ? parsed : null;
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static boolean coerceBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim().toLowerCase(Locale.ROOT);
        if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
            return true;
        }
        if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
            return false;
        }
        return defaultValue;
    }
}
