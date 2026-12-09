package org.wwz.ai.domain.agent.rag;

import com.alibaba.fastjson.JSONObject;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.calcite.sql.SqlKind;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteHttpRequest;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamListener;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamPort;
import org.wwz.ai.domain.agent.adapter.port.RemoteStreamRequest;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryColumn;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryFilter;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryEventType;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgress;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgressListener;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryStreamEvent;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.model.schema.StandardColumnType;
import org.wwz.ai.domain.agent.rag.model.sql.ComparisonType;
import org.wwz.ai.domain.agent.rag.model.sql.DataOrderBy;
import org.wwz.ai.domain.agent.rag.model.sql.FromTable;
import org.wwz.ai.domain.agent.rag.model.sql.FromTableType;
import org.wwz.ai.domain.agent.rag.model.sql.ModelColumn;
import org.wwz.ai.domain.agent.rag.model.sql.SqlModel;
import org.wwz.ai.domain.agent.rag.model.sql.WhereCondition;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.domain.agent.rag.sql.SqlParserUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/** NL2SQL parsing, query validation, execution, and result projection. */
@Slf4j
@Service
@RequiredArgsConstructor
public class Nl2SqlQueryService {

    public static final String NL2SQL_URL = "/v1/tool/nl2sql";

    public static final int DEFAULT_MAX_RESULT_ROWS = 20_000;
    public static final int HARD_MAX_RESULT_ROWS = 100_000;

    /**
     * NL2SQL 结果行数上限。生成 SQL 即使没有 LIMIT，也必须在数据源侧把返回行数压到该值内，
     * 防止被提示词注入诱导的全表扫描把结果集读爆内存。
     * 直接 new 的测试实例保留字段默认值；Spring 装配时由配置覆盖。
     */
    @Value("${autobots.data-query.max-result-rows:20000}")
    private int configuredMaxResultRows = DEFAULT_MAX_RESULT_ROWS;

    /**
     * SSE 等待上限：远端可能保持连接却不关闭（或 onLine 异常后不再回调 onClosed/onFailure），
     * 无界 await 会让执行器线程永久挂起。
     */
    private static final long SSE_AWAIT_TIMEOUT_SECONDS = 120L;

    private final DataQuerySettings settings;
    private final DataQueryExecutionPort dataQueryExecutionPort;
    private final RemoteHttpPort remoteHttpPort;
    private final RemoteStreamPort remoteStreamPort;

    public List<DataQueryResult> runNL2SQLSync(Nl2SqlQuery request) throws Exception {
        request.setStream(false);
        String jsonResult = remoteHttpPort.execute(RemoteHttpRequest.builder()
                .method("POST")
                .url(settings.getAgentUrl() + NL2SQL_URL)
                .headers(Map.of("Content-Type", "application/json"))
                .body(JSONObject.toJSONString(request))
                .build());
        log.info("{},{} nl2sql result without sse:{}", request.getTraceId(), request.getRequestId(), jsonResult);
        Nl2SqlResult result = JSONObject.parseObject(jsonResult, Nl2SqlResult.class);
        return nl2sqlQueryData(request, result);
    }

    public List<DataQueryResult> runNL2SQLSse(Nl2SqlQuery request, AgentMessageStream stream) throws Exception {
        return runNL2SQLSse(request, stream, null);
    }

    public List<DataQueryResult> runNL2SQLSse(Nl2SqlQuery request,
                                              DataQueryProgressListener progress) throws Exception {
        return runNL2SQLSse(request, null, progress);
    }

    private List<DataQueryResult> runNL2SQLSse(Nl2SqlQuery request,
                                               AgentMessageStream stream,
                                               DataQueryProgressListener progress) throws Exception {
        Nl2SqlSseListener listener = new Nl2SqlSseListener(
                stream, request.getRequestId(), request.getTraceId(), progress);
        remoteStreamPort.openStream(RemoteStreamRequest.builder()
                .method("POST")
                .url(settings.getAgentUrl() + NL2SQL_URL)
                .headers(Map.of("Accept", "text/event-stream", "Content-Type", "application/json"))
                .body(JSONObject.toJSONString(request))
                .build(), listener);
        if (!awaitStream(listener, SSE_AWAIT_TIMEOUT_SECONDS)) {
            throw new RuntimeException("nl2sql sse stream timeout after " + SSE_AWAIT_TIMEOUT_SECONDS + "s");
        }
        log.info("{} sse event count:{}", request.getRequestId(), listener.getEventCount());
        if (!listener.isSuccess()) {
            throw new RuntimeException("sse listener failed " + listener.getErrorMessage());
        }
        return nl2sqlQueryData(request, listener.getNl2SQLResult(), progress);
    }

    /** 有界等待 SSE 终态；返回 false 表示超时。 */
    static boolean awaitStream(Nl2SqlSseListener listener, long timeoutSeconds) throws InterruptedException {
        return listener.getCountDownLatch().await(Math.max(0L, timeoutSeconds), TimeUnit.SECONDS);
    }

    public String replaceFirstMatchedOrThrow(String input, List<String> codeList) {
        if (input == null || CollectionUtils.isEmpty(codeList)) {
            throw new IllegalArgumentException("模型编码列表为空，无法替换 nl2sql 结果中的模型占位符");
        }
        List<Pattern> patterns = codeList.stream()
                .filter(Objects::nonNull)
                .distinct()
                .map(code -> Pattern.compile("(?i)(?<!`)\\b" + Pattern.quote(code) + "\\b(?!`)"))
                .toList();
        for (Pattern pattern : patterns) {
            Matcher matcher = pattern.matcher(input);
            if (matcher.find()) {
                return matcher.replaceFirst("`$0`");
            }
        }
        return input;
    }

    private List<DataQueryResult> nl2sqlQueryData(Nl2SqlQuery request, Nl2SqlResult result) throws Exception {
        return nl2sqlQueryData(request, result, null);
    }

    private List<DataQueryResult> nl2sqlQueryData(Nl2SqlQuery request,
                                                  Nl2SqlResult result,
                                                  DataQueryProgressListener progress) throws Exception {
        if (result == null || result.getCode() == null) {
            throw new RuntimeException("nl2sql result is null");
        }
        if (result.getCode() != 200) {
            throw new RuntimeException("nl2sql server return error:" + result.getErrorMessage());
        }
        if (CollectionUtils.isEmpty(result.getData())) {
            throw new RuntimeException("nl2sql返回为空");
        }

        result.setRootQuery(request.getQuery());
        for (Nl2SqlResult.GeneratedQuery generatedQuery : result.getData()) {
            generatedQuery.setNl2sql(replaceFirstMatchedOrThrow(generatedQuery.getNl2sql(), request.getModelCodeList()));
        }
        return queryData(request, result, progress);
    }

    /**
     * 把 FROM 的模型编码改写成真实表名/子查询。
     * <p>只做精确标识符替换：编码和替换串都按字面量处理，模型编码不会再被当作正则或组引用。</p>
     */
    static String rewriteModelCode(String sql, String modelCode, String tableName) {
        if (StringUtils.isBlank(sql) || StringUtils.isBlank(modelCode)) {
            return sql;
        }
        Pattern pattern = Pattern.compile("(?<![\\w.])`?" + Pattern.quote(modelCode) + "`?(?![\\w.])");
        return pattern.matcher(sql).replaceAll(Matcher.quoteReplacement(tableName));
    }

    public String getTableName(DataQueryModelDescriptor model) {
        if ("table".equalsIgnoreCase(model.getType())) {
            return model.getContent();
        }
        if ("sql".equalsIgnoreCase(model.getType())) {
            // 别名必须按模型区分：多表时固定用 t 会和另一张子查询撞名。
            return "(" + model.getContent() + ") t_" + subqueryAlias(model.getModelCode());
        }
        throw new RuntimeException("不支持的模型类型" + model.getType());
    }

    private String subqueryAlias(String modelCode) {
        String alias = StringUtils.defaultString(modelCode).replaceAll("[^A-Za-z0-9_]", "_");
        return StringUtils.isBlank(alias) ? "model" : alias;
    }

    public List<DataQueryResult> queryData(Nl2SqlQuery request, Nl2SqlResult result) throws Exception {
        return queryData(request, result, null);
    }

    public List<DataQueryResult> queryData(Nl2SqlQuery request,
                                           Nl2SqlResult result,
                                           DataQueryProgressListener progress) throws Exception {
        Map<String, DataQueryModelDescriptor> modelsByCode = request.getSchemaInfo().stream()
                .collect(Collectors.toMap(DataQueryModelDescriptor::getModelCode, value -> value));
        List<DataQueryResult> dataList = new ArrayList<>();

        for (Nl2SqlResult.GeneratedQuery generatedQuery : result.getData()) {
            SqlModel sqlModel = SqlParserUtils.parseSelectSql(generatedQuery.getNl2sql(), request.getDbType());
            List<ModelRef> modelRefs = collectModelRefs(sqlModel.getFromTable(), modelsByCode);
            if (modelRefs.isEmpty()) {
                throw new RuntimeException("SQL 中未找到已登记的问数模型");
            }

            ColumnIndex columnIndex = buildColumnIndex(modelRefs);
            List<DataQueryColumn> columns = parseColumns(sqlModel, columnIndex);
            List<DataQueryFilter> filters = parseFilters(sqlModel, columnIndex);

            // 多表时逐个重写模型编码；按编码长度倒序，避免 order 先命中把 order_detail 改坏。
            String realSql = rewriteModelCodes(generatedQuery.getNl2sql(), modelRefs);

            // 真正执行的是替换表名后的 realSql，必须对最终 SQL 再做一次只读校验，
            // 否则配置的模型内容/替换结果可以把校验过的 SELECT 改写成非查询语句。
            if (!SqlParserUtils.isSelectSql(realSql, request.getDbType())) {
                throw new RuntimeException("nl2sql 生成的 SQL 不是只读 SELECT，已拒绝执行");
            }
            log.info("{},{} 执行sql:{}", request.getTraceId(), request.getRequestId(), realSql);
            int resultLimit = effectiveResultLimit(request);
            notifyProgress(progress, DataQueryProgress.executeSql(realSql));
            SqlExecutionResult queryResult = dataQueryExecutionPort.query(realSql, resultLimit + 1);
            if (queryResult == null) {
                throw new IllegalStateException("查询执行端口未返回结果");
            }
            if (Boolean.FALSE.equals(queryResult.getSuccess())
                    || StringUtils.isNotBlank(queryResult.getErrorMessage())) {
                throw new IllegalStateException("查询执行失败："
                        + StringUtils.defaultIfBlank(queryResult.getErrorMessage(), "unknown error"));
            }
            log.info("{},{} 查询sql结果大小：{}", request.getTraceId(), request.getRequestId(), queryResult.getDataSize());

            DataQueryResult queryData = new DataQueryResult();
            // 生产者是 loadSucceed 的唯一权威来源：GetDataTool 用 TRUE 判断成功，
            // 这里不写会让每条成功查询都被当成失败。
            queryData.setLoadSucceed(Boolean.TRUE);
            queryData.setColumnList(columns);
            queryData.setFilters(filters);
            queryData.setQuestion(generatedQuery.getQuery());
            queryData.setNl2sqlResult(realSql);
            List<Map<String, Object>> rawRows = queryResult.getDataList();
            queryData.setLimit(resultLimit);
            queryData.setTruncated(rawRows != null && rawRows.size() > resultLimit);
            queryData.setDataList(capResultRows(request, rawRows, resultLimit));
            dataList.add(queryData);
        }
        parseChartConfig(dataList);
        return dataList;
    }

    /**
     * 沿 FROM/JOIN 链收集本次 SQL 实际用到的模型。
     * <p>子查询节点（{@code INNER_SQL}）的 tableName 是整段 SQL，不是模型编码，跳过；
     * 模型编码未登记时立刻失败，避免把任意物理表名透传给执行端口。</p>
     */
    private List<ModelRef> collectModelRefs(FromTable root,
                                            Map<String, DataQueryModelDescriptor> modelsByCode) {
        Map<String, ModelRef> refs = new LinkedHashMap<>();
        FromTable current = root;
        while (current != null) {
            if (current.getFromTableType() != FromTableType.INNER_SQL
                    && StringUtils.isNotBlank(current.getTableName())) {
                String modelCode = current.getTableName();
                DataQueryModelDescriptor model = modelsByCode.get(modelCode);
                if (model == null) {
                    throw new RuntimeException("modelCode:" + modelCode + "不存在");
                }
                refs.putIfAbsent(modelCode,
                        new ModelRef(modelCode, current.getTableAlias(), model));
            }
            current = current.getRightTable();
        }
        return new ArrayList<>(refs.values());
    }

    private ColumnIndex buildColumnIndex(List<ModelRef> modelRefs) {
        ColumnIndex index = new ColumnIndex();
        for (ModelRef ref : modelRefs) {
            if (ref.model.getSchemaList() == null) {
                continue;
            }
            for (DataQuerySchema schema : ref.model.getSchemaList()) {
                if (schema != null && StringUtils.isNotBlank(schema.getColumnId())) {
                    index.add(ref.modelCode, ref.alias, schema);
                }
            }
        }
        return index;
    }

    private String rewriteModelCodes(String sql, List<ModelRef> modelRefs) {
        List<ModelRef> sorted = new ArrayList<>(modelRefs);
        sorted.sort(Comparator.comparingInt((ModelRef ref) -> ref.modelCode.length()).reversed());
        String realSql = sql;
        for (ModelRef ref : sorted) {
            realSql = rewriteModelCode(realSql, ref.modelCode, getTableName(ref.model));
        }
        return realSql;
    }

    /** 一条 SQL 里实际用到的模型及其别名。 */
    private static final class ModelRef {
        private final String modelCode;
        private final String alias;
        private final DataQueryModelDescriptor model;

        private ModelRef(String modelCode, String alias, DataQueryModelDescriptor model) {
            this.modelCode = modelCode;
            this.alias = alias;
            this.model = model;
        }
    }

    /**
     * 列元数据索引：优先按 {@code 别名.列名} / {@code 模型.列名} 精确命中，
     * 再退回裸列名；裸列名在多个模型重复时视为歧义，不猜。
     */
    private static final class ColumnIndex {
        private final Map<String, DataQuerySchema> qualified =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private final Map<String, DataQuerySchema> bare =
                new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        private final Map<String, String> bareOwners = new HashMap<>();
        private final Set<String> ambiguous = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        private final List<DataQuerySchema> starColumns = new ArrayList<>();

        private void add(String modelCode, String alias, DataQuerySchema schema) {
            String columnId = normalize(schema.getColumnId());
            qualified.put(modelCode + "." + columnId, schema);
            if (StringUtils.isNotBlank(alias)) {
                qualified.put(normalize(alias) + "." + columnId, schema);
            }
            String owner = bareOwners.putIfAbsent(columnId, modelCode);
            if (owner == null) {
                bare.put(columnId, schema);
                starColumns.add(schema);
            } else if (!owner.equals(modelCode)) {
                bare.remove(columnId);
                ambiguous.add(columnId);
            }
        }

        private DataQuerySchema resolve(String identifier) {
            if (StringUtils.isBlank(identifier)) {
                return null;
            }
            String key = normalize(identifier);
            DataQuerySchema direct = qualified.get(key);
            if (direct != null) {
                return direct;
            }
            int dot = key.lastIndexOf('.');
            String columnId = dot >= 0 ? key.substring(dot + 1) : key;
            if (ambiguous.contains(columnId)) {
                return null;
            }
            return bare.get(columnId);
        }

        private List<DataQuerySchema> starColumns() {
            return starColumns;
        }

        private static String normalize(String value) {
            return StringUtils.trimToEmpty(value)
                    .replace("`", "")
                    .replace("\"", "");
        }
    }

    private void notifyProgress(DataQueryProgressListener progress, DataQueryProgress event) {
        if (progress == null || event == null) {
            return;
        }
        try {
            progress.onProgress(event);
        } catch (Exception exception) {
            log.warn("nl2sql progress callback failed: phase={}, error={}",
                    event.phase(), exception.getMessage(), exception);
        }
    }

    /** 端口实现应已在数据源侧限流；这里再兜底截断一次，保证上限不依赖单个适配器实现。 */
    private List<Map<String, Object>> capResultRows(Nl2SqlQuery request,
                                                    List<Map<String, Object>> rows,
                                                    int limit) {
        if (rows == null || rows.size() <= limit) {
            return rows;
        }
        log.warn("{},{} 查询结果超过 {} 行，已截断", request.getTraceId(), request.getRequestId(), limit);
        return new ArrayList<>(rows.subList(0, limit));
    }

    private int effectiveResultLimit(Nl2SqlQuery request) {
        int serviceLimit = maxResultRows();
        Integer requested = request == null ? null : request.getMaxResultRows();
        if (requested == null) {
            return serviceLimit;
        }
        if (requested <= 0) {
            throw new IllegalArgumentException("maxRows must be positive");
        }
        return Math.min(requested, serviceLimit);
    }

    /** 生效的行数上限：配置值夹在 [1, 硬顶] 内。 */
    public int maxResultRows() {
        int configured = configuredMaxResultRows > 0
                ? configuredMaxResultRows
                : DEFAULT_MAX_RESULT_ROWS;
        if (configured > HARD_MAX_RESULT_ROWS) {
            log.warn("autobots.data-query.max-result-rows={} 超过硬顶 {}，按硬顶生效",
                    configured, HARD_MAX_RESULT_ROWS);
            return HARD_MAX_RESULT_ROWS;
        }
        return configured;
    }

    private List<DataQueryColumn> parseColumns(SqlModel sqlModel, ColumnIndex columnIndex) {
        List<DataQueryColumn> columns = new ArrayList<>();
        if (sqlModel.getColumnList().size() == 1 && sqlModel.getColumnList().get(0).isStar()) {
            return parseStarColumn(columnIndex);
        }
        List<DataOrderBy> orderByList = sqlModel.getOrderByList();
        if (orderByList == null) {
            orderByList = new ArrayList<>();
        }

        for (ModelColumn column : sqlModel.getColumnList()) {
            DataQueryColumn result = new DataQueryColumn();
            result.setCol(column.getColumnName());
            if (StringUtils.isBlank(column.getColumnAlias())) {
                result.setGuid(StringUtils.lowerCase(column.getColumnName()));
            } else {
                result.setGuid(StringUtils.lowerCase(column.getColumnAlias()));
                result.setName(column.getColumnAlias());
            }
            result.setColType(column.getColumnKind());
            if (SqlKind.IDENTIFIER.name().equalsIgnoreCase(column.getColumnKind())) {
                DataQuerySchema schema = columnIndex.resolve(column.getColumnName());
                if (schema != null) {
                    result.setName(schema.getColumnName());
                    result.setDataType(schema.getDataType());
                }
            } else {
                if (column.isAggregator()) {
                    result.setAgg(column.getFunctionName());
                    result.setDataType(StandardColumnType.DECIMAL.name());
                }
                if (CollectionUtils.isNotEmpty(column.getFunctionArgList())) {
                    String argument = column.getFunctionArgList().get(0);
                    DataQuerySchema schema = columnIndex.resolve(argument);
                    if (schema != null) {
                        if (StringUtils.isBlank(result.getName())) {
                            result.setName(schema.getColumnName());
                        }
                        result.setDataType(schema.getDataType());
                    }
                }
            }
            if (StringUtils.isBlank(result.getDataType()) && isNumberKind(column.getColumnKind())) {
                result.setDataType(StandardColumnType.DECIMAL.name());
            }
            if (StringUtils.isBlank(result.getName())) {
                result.setName(result.getGuid());
            }
            orderByList.stream()
                    .filter(order -> StringUtils.equalsIgnoreCase(order.getColumnName(), result.getGuid())
                            || StringUtils.equalsIgnoreCase(order.getColumnName(), result.getName()))
                    .findAny()
                    .ifPresent(order -> result.setOrder(order.getOrderType().name()));
            columns.add(result);
        }
        return columns;
    }

    private boolean isNumberKind(String kindName) {
        try {
            return SqlKind.BINARY_ARITHMETIC.contains(SqlKind.valueOf(kindName));
        } catch (Exception e) {
            return false;
        }
    }

    private List<DataQueryColumn> parseStarColumn(ColumnIndex columnIndex) {
        List<DataQueryColumn> columns = new ArrayList<>();
        for (DataQuerySchema schema : columnIndex.starColumns()) {
            DataQueryColumn column = new DataQueryColumn();
            String columnId = StringUtils.lowerCase(schema.getColumnId());
            column.setCol(columnId);
            column.setGuid(columnId);
            column.setColType(schema.getDataType());
            column.setName(schema.getColumnName());
            columns.add(column);
        }
        return columns;
    }

    private List<DataQueryFilter> parseFilters(SqlModel sqlModel, ColumnIndex columnIndex) {
        List<DataQueryFilter> filters = new ArrayList<>();
        List<WhereCondition> conditions = sqlModel.getWhereConditionList();
        if (CollectionUtils.isNotEmpty(conditions)) {
            for (WhereCondition condition : conditions) {
                if (SqlParserUtils.OR.equalsIgnoreCase(condition.getOperator())) {
                    DataQueryFilter filter = new DataQueryFilter();
                    filter.setSubFilters(new ArrayList<>());
                    filter.setOperator(SqlParserUtils.OR);
                    for (WhereCondition subCondition : condition.getConditionList()) {
                        filter.getSubFilters().add(parseOneFilter(subCondition, columnIndex));
                    }
                    filters.add(filter);
                } else {
                    filters.add(parseOneFilter(condition, columnIndex));
                }
            }
        }
        return filters;
    }

    private DataQueryFilter parseOneFilter(WhereCondition condition, ColumnIndex columnIndex) {
        DataQueryFilter filter = new DataQueryFilter();
        filter.setCol(condition.getIdentifier());
        filter.setOpt(condition.getComparisonType());
        filter.setOptName(resolveComparisonName(condition.getComparisonType()));
        filter.setVal(CollectionUtils.isEmpty(condition.getValueList())
                ? condition.getValue() : String.join(",", condition.getValueList()));
        DataQuerySchema schema = columnIndex.resolve(filter.getCol());
        filter.setName(schema == null ? filter.getCol() : schema.getColumnName());
        filter.setDataType(schema == null ? null : schema.getDataType());
        return filter;
    }

    /**
     * Calcite 会产出 ComparisonType 之外的算子（如 NOT_BETWEEN），未知算子不能让整条查询失败；
     * 此时用原始算子名作为展示名。
     */
    private String resolveComparisonName(String comparisonType) {
        try {
            return ComparisonType.of(comparisonType).getComparisonName();
        } catch (IllegalArgumentException e) {
            return comparisonType;
        }
    }

    public void parseChartConfig(List<DataQueryResult> dataList) {
        for (DataQueryResult data : dataList) {
            List<Map<String, Object>> rows = data.getDataList();
            if (CollectionUtils.isNotEmpty(rows)) {
                data.setDataList(rows.stream().map(this::convertKeysToLowerCase).collect(Collectors.toList()));
            }
            if (CollectionUtils.isEmpty(data.getColumnList())) {
                continue;
            }
            Map<Boolean, List<String>> partitioned = data.getColumnList().stream()
                    .collect(Collectors.partitioningBy(
                            column -> StringUtils.isNotBlank(column.getAgg())
                                    || StandardColumnType.DECIMAL.name().equalsIgnoreCase(column.getDataType()),
                            Collectors.mapping(DataQueryColumn::getGuid, Collectors.toList())));
            data.setDimCols(partitioned.get(false));
            data.setMeasureCols(partitioned.get(true));
        }
    }

    private Map<String, Object> convertKeysToLowerCase(Map<String, Object> originalMap) {
        if (originalMap == null) {
            return null;
        }
        Map<String, Object> lowerCaseMap = new HashMap<>();
        originalMap.forEach((key, value) -> lowerCaseMap.put(key == null ? null : key.toLowerCase(), value));
        return lowerCaseMap;
    }

    public static class Nl2SqlSseListener implements RemoteStreamListener {
        public static final String STATUS_THINK = "nl2sql_think";
        public static final String STATUS_DATA = "data";
        public static final String STATUS_STREAM_FINISHED = "finished_stream";

        @Getter
        private Nl2SqlResult nl2SQLResult;
        @Getter
        private int eventCount;
        @Getter
        private final CountDownLatch countDownLatch = new CountDownLatch(1);
        @Getter
        private boolean success = true;
        @Getter
        private String errorMessage;
        @Getter
        private final String requestId;
        @Getter
        private final String traceId;

        private final AgentMessageStream stream;
        private final DataQueryProgressListener progress;

        public Nl2SqlSseListener(AgentMessageStream stream, String requestId, String traceId) {
            this(stream, requestId, traceId, null);
        }

        public Nl2SqlSseListener(AgentMessageStream stream,
                                  String requestId,
                                  String traceId,
                                  DataQueryProgressListener progress) {
            this.stream = stream;
            this.requestId = requestId;
            this.traceId = traceId;
            this.progress = progress;
        }

        @Override
        public void onOpen() {
            log.info("SSE nl2sql连接建立");
        }

        @Override
        public void onLine(String data) {
            try {
                if (data.startsWith("data:")) {
                    data = data.substring(5).trim();
                }
                log.debug("{},{} SSE nl2sql消息:{}", traceId, requestId, data);
                eventCount++;
                if ("[DONE]".equalsIgnoreCase(data) || "heartbeat".equalsIgnoreCase(data)
                        || StringUtils.isBlank(data)) {
                    return;
                }

                Nl2SqlResult eventResult = parseEventResult(data);
                if (eventResult == null) {
                    return;
                }
                if (STATUS_THINK.equalsIgnoreCase(eventResult.getStatus())) {
                    notifyProgress(progress, DataQueryProgress.generateSql(eventResult.getNl2sqlThink()));
                    if (stream != null) {
                        stream.send(DataQueryStreamEvent.text(
                                DataQueryEventType.THINK, eventResult.getNl2sqlThink()));
                    }
                }
                if (STATUS_STREAM_FINISHED.equalsIgnoreCase(eventResult.getStatus())) {
                    if (stream != null) {
                        stream.send(DataQueryStreamEvent.text(
                                DataQueryEventType.FINISHED_STREAM, STATUS_STREAM_FINISHED));
                    }
                }
                if (STATUS_DATA.equalsIgnoreCase(eventResult.getStatus())) {
                    log.info("{},{} SSE数据结果：{}", traceId, requestId, data);
                    nl2SQLResult = eventResult;
                }
            } catch (Exception e) {
                log.error("{},{} nl2sql消息解析错误:{}", traceId, requestId, e.getMessage(), e);
                // onLine 抛错时下游不保证再回调 onClosed/onFailure；先自行释放等待方，
                // 否则 runNL2SQLSse 只能等满超时上限。
                success = false;
                errorMessage = "nl2sql listener failed " + traceId + "," + requestId + ": " + e.getMessage();
                countDownLatch.countDown();
                throw new RuntimeException(e);
            }
        }

        @Override
        public void onClosed() {
            log.info("{},{} SSE 连接关闭", traceId, requestId);
            countDownLatch.countDown();
        }

        @Override
        public void onFailure(Throwable throwable, Integer statusCode, String responseBody) {
            errorMessage = " nl2sql listener failed" + traceId + "," + requestId;
            success = false;
            if (throwable != null) {
                errorMessage += throwable.getMessage();
            }
            if (statusCode != null) {
                errorMessage += ", statusCode=" + statusCode;
            }
            log.error(errorMessage, throwable);
            countDownLatch.countDown();
        }

        private Nl2SqlResult parseEventResult(String data) {
            try {
                return JSONObject.parseObject(data, Nl2SqlResult.class);
            } catch (Exception e) {
                log.error("{},{} nl2sql 解析失败 {}", traceId, requestId, e.getMessage(), e);
                return null;
            }
        }

        private void notifyProgress(DataQueryProgressListener listener, DataQueryProgress event) {
            if (listener == null || event == null) {
                return;
            }
            try {
                listener.onProgress(event);
            } catch (Exception exception) {
                log.warn("{},{} nl2sql progress callback failed: phase={}, error={}",
                        traceId, requestId, event.phase(), exception.getMessage(), exception);
            }
        }
    }
}
