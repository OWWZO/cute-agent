package org.wwz.ai.domain.agent.runtime.tool.common;

import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.query.DataAgentChatQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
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
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ThreadLocalRandom;
import java.util.regex.Pattern;

/**
 * 自然语言取数并落盘为 CSV。
 * <p>
 * 数据不进入模型上下文：工具只返回文件路径、行列数、列类型和生成 SQL。
 * 下一次 {@code code_execution} 会自动把新文件同步到沙箱，模型直接从文件读取。
 */
public class GetDataTool extends AbstractWorkspacePathTool {

    public static final String TOOL_NAME = "get_data";

    private static final String CSV_EXTENSION = ".csv";
    private static final Pattern WINDOWS_DRIVE = Pattern.compile("^[A-Za-z]:.*");
    private static final DateTimeFormatter FILE_TIME =
            DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss");

    public GetDataTool(WorkspaceService workspaceService,
                       WorkspaceRuntimeOptions workspaceRuntimeOptions) {
        super(workspaceService, workspaceRuntimeOptions);
    }

    @Override
    public String getName() {
        return TOOL_NAME;
    }

    @Override
    public String getDescription() {
        return "用自然语言取数，把结果写成工作区里的 CSV 文件。"
                + "只返回文件路径、行列数和列类型，不返回数据正文；"
                + "随后用 code_execution 直接 pd.read_csv(path) 分析。"
                + "取数描述必须一次性包含所需维度、指标和筛选条件，只取聚合结果，不要明细。"
                + "\nPath contract: outputPath is relative to the session workspace; "
                + "absolute paths and .. are rejected.";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "string");
        query.put("description", "自然语言取数描述，例如：根据销售渠道分组，统计最近30天的销售额");

        Map<String, Object> outputPath = new LinkedHashMap<>();
        outputPath.put("type", "string");
        outputPath.put("description", "选填，CSV 落盘路径（相对会话工作区）。"
                + "以 / 结尾视为目录并自动命名；省略时落在工作区根目录；"
                + "不是 .csv 结尾时自动补后缀。");

        Map<String, Object> maxRows = new LinkedHashMap<>();
        maxRows.put("type", "integer");
        maxRows.put("description", "选填，最多取多少行。默认和上限由服务端配置决定；"
                + "超过上限会被拒绝，不会静默截断。");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", query);
        properties.put("outputPath", outputPath);
        properties.put("maxRows", maxRows);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("query"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return failResult("get_data 执行失败：缺少 AgentContext");
        }
        try {
            Map<String, Object> params = requireInputMap(input);
            String query = text(params.get("query"));
            if (StringUtils.isBlank(query)) {
                return argumentError("INVALID_ARGUMENT",
                        "query is required", "传入一个非空的自然语言取数描述。");
            }

            DataAgentQueryService queryService =
                    context.requireRuntimeDependencies().getOptionalDataAgentQueryService();
            if (queryService == null) {
                return failResult("get_data 当前不可用：数据查询服务未装配。");
            }

            int limit = queryService.maxResultRows();
            Integer maxRows = parseInt(params.get("maxRows"));
            if (maxRows == null) {
                maxRows = limit;
            }
            if (maxRows <= 0) {
                return argumentError("INVALID_ARGUMENT",
                        "maxRows must be positive", "传一个大于 0 的整数。");
            }
            if (maxRows > limit) {
                return argumentError("MAX_ROWS_EXCEEDED",
                        "maxRows=" + maxRows + " exceeds the configured limit of " + limit,
                        "把 maxRows 降到 " + limit + " 或更小。");
            }

            Path root = requireWorkspaceRoot(context);
            Path target = resolveOutputPath(root, params.get("outputPath"));
            List<DataQueryResult> results = queryService.apiChatQueryStrict(
                    new DataAgentChatQuery(query.strip(), context.getRequestId(), maxRows));
            DataQueryResult result = firstResultWithData(results);
            if (result == null) {
                return failResult("get_data 查询没有返回结果，未写入文件。");
            }
            if (!Boolean.TRUE.equals(result.getLoadSucceed())) {
                return failResult("get_data 查询失败："
                        + StringUtils.defaultIfBlank(result.getErrorMessage(), "未知错误"));
            }

            List<Map<String, Object>> rows = result.getDataList();
            if (rows == null || rows.isEmpty()) {
                return failResult("get_data 查询成功但没有数据，未写入文件。");
            }

            List<Column> columns = resolveColumns(result, rows);
            boolean truncated = result.isTruncated() || rows.size() > maxRows;
            if (rows.size() > maxRows) {
                rows = new ArrayList<>(rows.subList(0, maxRows));
            }

            writeCsv(target, columns, rows, root.toRealPath());

            String relativePath = root.relativize(target).toString().replace('\\', '/');
            try {
                WorkspaceFileRegistration.registerLocalFile(
                        context, relativePath, target, "取数落盘");
            } catch (Exception registerError) {
                log.warn("{} get_data artifact register failed: {}",
                        context.getRequestId(), registerError.getMessage());
            }

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("path", relativePath);
            fields.put("rows", rows.size());
            fields.put("columns", columns.stream().map(Column::toPayload).toList());
            fields.put("bytes", Files.size(target));
            fields.put("sql", StringUtils.defaultString(result.getNl2sqlResult()));
            fields.put("truncated", truncated);
            return okResult(fields);
        } catch (Exception e) {
            log.error("{} get_data failed", context.getRequestId(), e);
            return failResult("get_data 执行失败："
                    + StringUtils.defaultIfBlank(e.getMessage(), e.getClass().getSimpleName()));
        }
    }

    private static DataQueryResult firstResultWithData(List<DataQueryResult> results) {
        if (results == null) {
            return null;
        }
        DataQueryResult empty = null;
        for (DataQueryResult result : results) {
            if (result == null || result.getDataList() == null) {
                continue;
            }
            if (!result.getDataList().isEmpty()) {
                return result;
            }
            if (empty == null) {
                empty = result;
            }
        }
        return empty;
    }

    private static List<Column> resolveColumns(DataQueryResult result,
                                               List<Map<String, Object>> rows) {
        List<Column> columns = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        if (result.getColumnList() != null) {
            for (DataQueryColumn item : result.getColumnList()) {
                if (item == null) {
                    continue;
                }
                String name = StringUtils.firstNonBlank(
                        item.getName(), item.getGuid(), item.getCol());
                if (StringUtils.isBlank(name)) {
                    continue;
                }
                String uniqueName = name;
                int suffix = 2;
                while (!seen.add(uniqueName)) {
                    uniqueName = name + "_" + suffix++;
                }
                columns.add(new Column(
                        uniqueName,
                        normalizeType(item),
                        lookupKeys(item, name)));
            }
        }
        if (columns.isEmpty() && !rows.isEmpty()) {
            for (String key : rows.get(0).keySet()) {
                if (StringUtils.isNotBlank(key)) {
                    columns.add(new Column(key, "string", List.of(key)));
                }
            }
        }
        return columns;
    }

    /** 行 Map 的键来自 JDBC 列标签，优先用 SQL 别名/列名匹配，再退回展示名。 */
    private static List<String> lookupKeys(DataQueryColumn column, String displayName) {
        List<String> keys = new ArrayList<>(3);
        for (String candidate : List.of(
                StringUtils.defaultString(column.getGuid()),
                StringUtils.defaultString(column.getCol()),
                displayName)) {
            if (StringUtils.isNotBlank(candidate) && !keys.contains(candidate)) {
                keys.add(candidate);
            }
        }
        return keys;
    }

    private static String normalizeType(DataQueryColumn column) {
        String type = StringUtils.firstNonBlank(column.getDataType(), column.getColType());
        return StringUtils.isBlank(type) ? "string" : type.toLowerCase(Locale.ROOT);
    }

    private Path resolveOutputPath(Path root, Object rawOutputPath) {
        String requested = text(rawOutputPath);
        String fileName = "query-"
                + FILE_TIME.format(LocalDateTime.now())
                + "-" + String.format("%04d", ThreadLocalRandom.current().nextInt(10_000))
                + CSV_EXTENSION;
        String relative;
        if (StringUtils.isBlank(requested)) {
            relative = fileName;
        } else {
            String candidate = normalizeOutputPath(requested);
            rejectUnsafeOutputPath(candidate);
            relative = candidate.endsWith("/") ? candidate + fileName : ensureCsv(candidate);
        }
        // 检查与解析必须用同一份规范化结果：resolveWritablePath 会把 ./skills/ 解析成全局技能库。
        String guardPath = relative.toLowerCase(Locale.ROOT);
        if (guardPath.equals("skills") || guardPath.startsWith("skills/")) {
            throw new IllegalArgumentException(
                    "outputPath must be inside the session workspace, not skills/");
        }
        Path realRoot;
        try {
            realRoot = root.toRealPath();
        } catch (IOException exception) {
            throw new IllegalArgumentException("workspace root is not available", exception);
        }
        Path target = workspaceService.resolveWritablePath(root, relative)
                .toAbsolutePath().normalize();
        if (!isWithinRealRoot(realRoot, target)) {
            throw new IllegalArgumentException(
                    "outputPath must be inside the session workspace");
        }
        return target;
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
            Path resolvedTarget = realAncestor.resolve(ancestor.relativize(target)).normalize();
            return resolvedTarget.startsWith(realRoot);
        } catch (IOException exception) {
            return false;
        }
    }

    /** 与 SkillVirtualPaths / WorkspaceService 保持一致：统一分隔符并剥掉开头的 {@code ./}。 */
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
                || WINDOWS_DRIVE.matcher(candidate).matches()
                || Path.of(candidate).isAbsolute()) {
            throw new IllegalArgumentException(
                    "outputPath must be relative to the session workspace, not an absolute path");
        }
        boolean escapes = Arrays.stream(candidate.split("/"))
                .anyMatch(part -> "..".equals(part));
        if (escapes) {
            throw new IllegalArgumentException(
                    "outputPath must not contain .. (workspace escape is rejected)");
        }
    }

    private static String ensureCsv(String path) {
        return path.toLowerCase(Locale.ROOT).endsWith(CSV_EXTENSION)
                ? path
                : path + CSV_EXTENSION;
    }

    private static void writeCsv(Path target,
                                 List<Column> columns,
                                 List<Map<String, Object>> rows,
                                 Path realRoot) throws IOException {
        Path parent = target.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }
        if (parent == null
                || !parent.toRealPath().startsWith(realRoot)
                || Files.isSymbolicLink(target)) {
            throw new IOException("CSV output path is no longer inside the session workspace");
        }
        Path temporary = Files.createTempFile(parent, ".get-data-", ".tmp");
        try (BufferedWriter writer = Files.newBufferedWriter(
                temporary, StandardCharsets.UTF_8, StandardOpenOption.WRITE)) {
            List<String> header = columns.stream().map(Column::name).toList();
            writer.write(renderCsvRow(header));
            for (Map<String, Object> row : rows) {
                Map<String, String> keysByLower = lowerCaseKeys(row);
                List<String> cells = new ArrayList<>(columns.size());
                for (Column column : columns) {
                    cells.add(formatCell(valueFor(row, keysByLower, column)));
                }
                writer.write(renderCsvRow(cells));
            }
        } catch (IOException exception) {
            Files.deleteIfExists(temporary);
            throw exception;
        }
        if (Files.isSymbolicLink(target) || !parent.toRealPath().startsWith(realRoot)) {
            Files.deleteIfExists(temporary);
            throw new IOException("CSV output path changed during write");
        }
        try {
            Files.move(temporary, target,
                    StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException exception) {
            Files.deleteIfExists(temporary);
            throw exception;
        }
    }

    private static Object valueFor(Map<String, Object> row,
                                   Map<String, String> keysByLower,
                                   Column column) {
        for (String key : column.lookupKeys()) {
            if (row.containsKey(key)) {
                return row.get(key);
            }
            String actualKey = keysByLower.get(key.toLowerCase(Locale.ROOT));
            if (actualKey != null) {
                return row.get(actualKey);
            }
        }
        return null;
    }

    private static Map<String, String> lowerCaseKeys(Map<String, Object> row) {
        Map<String, String> keys = new HashMap<>();
        for (String key : row.keySet()) {
            if (key != null) {
                keys.putIfAbsent(key.toLowerCase(Locale.ROOT), key);
            }
        }
        return keys;
    }

    private static String renderCsvRow(List<String> cells) {
        StringBuilder line = new StringBuilder();
        for (int index = 0; index < cells.size(); index++) {
            if (index > 0) {
                line.append(',');
            }
            line.append(escapeCsv(cells.get(index)));
        }
        line.append('\n');
        return line.toString();
    }

    private static String escapeCsv(String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        boolean quoted = value.indexOf(',') >= 0
                || value.indexOf('"') >= 0
                || value.indexOf('\n') >= 0
                || value.indexOf('\r') >= 0;
        if (!quoted) {
            return value;
        }
        return '"' + value.replace("\"", "\"\"") + '"';
    }

    private static String formatCell(Object value) {
        if (value == null) {
            return "";
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.toPlainString();
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime().toString();
        }
        if (value instanceof java.sql.Date date) {
            return date.toLocalDate().toString();
        }
        if (value instanceof byte[] bytes) {
            return "0x" + java.util.HexFormat.of().formatHex(bytes);
        }
        if (value instanceof String text) {
            return protectSpreadsheetFormula(text);
        }
        return String.valueOf(value);
    }

    private static String protectSpreadsheetFormula(String value) {
        if (value.isEmpty()) {
            return value;
        }
        // Excel 会跳过开头的空白/制表/换行再解析公式，只看 charAt(0) 仍可被
        // " \t=HYPERLINK(...)" 绕过；制表/回车本身也是已知的注入前缀。
        char first = value.charAt(0);
        int meaningfulIndex = 0;
        while (meaningfulIndex < value.length()
                && Character.isWhitespace(value.charAt(meaningfulIndex))) {
            meaningfulIndex++;
        }
        char meaningful = meaningfulIndex < value.length()
                ? value.charAt(meaningfulIndex)
                : 0;
        boolean risky = first == '\t' || first == '\r' || first == '\n'
                || meaningful == '=' || meaningful == '+' || meaningful == '-'
                || meaningful == '@';
        return risky ? "'" + value : value;
    }

    private static Integer parseInt(Object value) {
        if (value == null || String.valueOf(value).isBlank()) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        return Integer.valueOf(String.valueOf(value).strip());
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).strip();
    }

    private record Column(String name, String type, List<String> lookupKeys) {
        private Map<String, Object> toPayload() {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("name", name);
            payload.put("type", type);
            return payload;
        }
    }
}
