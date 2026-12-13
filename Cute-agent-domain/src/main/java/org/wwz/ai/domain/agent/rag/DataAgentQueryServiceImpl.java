package org.wwz.ai.domain.agent.rag;

import org.apache.calcite.sql.parser.SqlParseException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.collections4.CollectionUtils;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.wwz.ai.domain.agent.adapter.port.AgentMessageStream;
import org.wwz.ai.domain.agent.rag.model.column.ColumnValueSearchRequest;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;
import org.wwz.ai.domain.agent.rag.model.query.ColumnSchemaRecallQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataAgentChatQuery;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryEventType;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgress;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryProgressListener;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryResult;
import org.wwz.ai.domain.agent.rag.model.query.DataQueryStreamEvent;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlQuery;
import org.wwz.ai.domain.agent.rag.model.query.Nl2SqlResult;
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.model.sql.FromTable;
import org.wwz.ai.domain.agent.rag.model.sql.FromTableType;
import org.wwz.ai.domain.agent.rag.model.sql.SqlModel;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.rag.service.ChatModelInfoService;
import org.wwz.ai.domain.agent.rag.service.ChatModelSchemaService;
import org.wwz.ai.domain.agent.rag.service.SchemaRecallService;
import org.wwz.ai.domain.agent.rag.sql.SqlParserUtils;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.types.agent.config.AgentExecutorNames;

import jakarta.annotation.Resource;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

/** Data Query domain orchestration for schema recall, NL2SQL, and result execution. */
@Slf4j
@Service
@RequiredArgsConstructor
public class DataAgentQueryServiceImpl implements DataAgentQueryService {

    private final DataQuerySettings settings;
    private final DataAgentCapabilityRegistry capabilityRegistry;
    private final DataAgentCapabilityRecoveryService recoveryService;
    private final TableRagService tableRagService;
    private final ChatModelInfoService chatModelInfoService;
    private final ChatModelSchemaService chatModelSchemaService;
    private final Nl2SqlQueryService nl2SqlQueryService;
    private final DataQueryExecutionPort dataQueryExecutionPort;
    private final SchemaRecallService schemaRecallService;
    private final IChatModelRelationRepository chatModelRelationRepository;

    /** run_sql 允许关联的最大模型数。 */
    private static final int MAX_SQL_MODELS = 3;

    /** 单列值采样上限：即使调用方要求更多，也只按频次返回 20 个值。 */
    private static final int MAX_VALUE_SAMPLES = 20;

    @Resource(name = AgentExecutorNames.TOOL_EXECUTOR)
    private Executor toolExecutor;

    @Override
    public Nl2SqlQuery buildQueryWithAllSchema() {
        Nl2SqlQuery query = buildBaseQuery("");
        List<DataQuerySchema> schemas = chatModelSchemaService.queryAllSchemas();
        Map<String, List<DataQuerySchema>> schemaMap = schemas.stream()
                .collect(Collectors.groupingBy(DataQuerySchema::getModelCode, Collectors.toList()));
        for (DataQueryModelDescriptor model : query.getSchemaInfo()) {
            model.setSchemaList(schemaMap.get(model.getModelCode()));
        }
        return query;
    }

    @Override
    public List<Map<String, Object>> recallSchemaColumns(ColumnSchemaRecallQuery query) {
        if (!capabilityRegistry.isAvailable(DataAgentCapabilityRegistry.QDRANT)) {
            return new ArrayList<>();
        }
        try {
            return schemaRecallService.vectorRecall(query);
        } catch (Exception e) {
            recoveryService.reportRuntimeFailure(DataAgentCapabilityRegistry.QDRANT, e);
            return new ArrayList<>();
        }
    }

    @Override
    public List<Map<String, Object>> recallColumnValues(ColumnValueSearchRequest query) {
        if (!capabilityRegistry.isAvailable(DataAgentCapabilityRegistry.ES)) {
            return new ArrayList<>();
        }
        try {
            return schemaRecallService.esValueRecall(query);
        } catch (Exception e) {
            recoveryService.reportRuntimeFailure(DataAgentCapabilityRegistry.ES, e);
            return new ArrayList<>();
        }
    }

    @Override
    public void chatQuery(DataAgentChatQuery request, AgentMessageStream stream) throws Exception {
        try {
            Nl2SqlQuery nl2SqlQuery = prepareNl2SqlQuery(request.content(), null, null);
            stream.send(DataQueryStreamEvent.text(DataQueryEventType.DEBUG, nl2SqlQuery.getRequestId()));
            AgentExecutorSupport.execute(toolExecutor, "dataAgentChatQuery", () -> {
                try {
                    List<DataQueryResult> result = nl2SqlQueryService.runNL2SQLSse(nl2SqlQuery, stream);
                    stream.send(DataQueryStreamEvent.chartData(result));
                } catch (Exception e) {
                    log.error("{},{} 智能问数异常：{}", nl2SqlQuery.getTraceId(), nl2SqlQuery.getRequestId(), e.getMessage(), e);
                    try {
                        stream.send(DataQueryStreamEvent.text(DataQueryEventType.ERROR, e.getMessage()));
                    } catch (Exception sendException) {
                        log.warn("{},{} sse 发送异常：{}", nl2SqlQuery.getTraceId(), nl2SqlQuery.getRequestId(),
                                sendException.getMessage(), sendException);
                    }
                } finally {
                    try {
                        stream.send(DataQueryStreamEvent.text(DataQueryEventType.READY, ""));
                    } catch (Exception sendException) {
                        log.warn("{},{} sse 发送异常：{}", nl2SqlQuery.getTraceId(), nl2SqlQuery.getRequestId(),
                                sendException.getMessage(), sendException);
                    }
                    stream.complete();
                }
            });
        } catch (Exception e) {
            // 启动阶段失败（客户端已断开、执行器拒绝任务等）也必须给出终态帧，
            // 否则 SSE 连接会一直挂着直到客户端超时。
            log.error("智能问数请求启动失败，终止流：{}", e.getMessage(), e);
            stream.completeWithError(e);
        }
    }

    @Override
    public List<DataQueryResult> apiChatQuery(DataAgentChatQuery request) {
        long start = System.currentTimeMillis();
        Nl2SqlQuery nl2SqlQuery = prepareNl2SqlQuery(request.content(), request.traceId(), request.maxRows());
        log.info("{},api chat query request: {}", nl2SqlQuery.getRequestId(), request);
        try {
            return nl2SqlQueryService.runNL2SQLSync(nl2SqlQuery);
        } catch (Exception e) {
            log.error("{},{} api chat query error : {}", nl2SqlQuery.getTraceId(),
                    nl2SqlQuery.getRequestId(), e.getMessage(), e);
            return new ArrayList<>();
        } finally {
            log.info("{},{} query:{},数据分析取数耗时:{}", nl2SqlQuery.getTraceId(), nl2SqlQuery.getRequestId(),
                    request.content(), System.currentTimeMillis() - start);
        }
    }

    @Override
    public List<DataQueryResult> apiChatQueryStrict(DataAgentChatQuery request) throws Exception {
        Nl2SqlQuery nl2SqlQuery = prepareNl2SqlQuery(request.content(), request.traceId(), request.maxRows());
        log.info("{},api chat query (strict) request: {}", nl2SqlQuery.getRequestId(), request);
        return nl2SqlQueryService.runNL2SQLSync(nl2SqlQuery);
    }

    @Override
    public List<DataQueryResult> apiChatQueryStreaming(DataAgentChatQuery request,
                                                       DataQueryProgressListener progress)
            throws Exception {
        notifyProgress(progress, DataQueryProgress.prepare());
        Nl2SqlQuery nl2SqlQuery = prepareNl2SqlQuery(request.content(), request.traceId(), request.maxRows());
        log.info("{},api chat query (streaming) request: {}", nl2SqlQuery.getRequestId(), request);
        return nl2SqlQueryService.runNL2SQLSse(nl2SqlQuery, progress);
    }

    @Override
    public int maxResultRows() {
        return nl2SqlQueryService.maxResultRows();
    }

    @Override
    public SqlExecutionResult testQuery(DataAgentChatQuery request) {
        // 入参 SQL 完全由调用方提供：执行前必须挡住 DDL/DML 与多语句，
        // 不能只依赖端点鉴权或数据库账号权限。
        String sql = SqlReadOnlyGuard.requireReadOnly(request == null ? null : request.content());
        return dataQueryExecutionPort.query(sql);
    }

    @Override
    public Nl2SqlQuery buildNl2SqlQuery(String query) {
        return prepareNl2SqlQuery(query, null, null);
    }

    @Override
    public List<DataQueryModelDescriptor> recallModels(String question) {
        try {
            Nl2SqlQuery query = buildRecallQuery(question);
            List<DataQuerySchema> recalled = recallFromTableRag(query);
            Map<String, List<DataQuerySchema>> byModel = recalled.stream()
                    .filter(schema -> schema != null
                            && StringUtils.isNotBlank(schema.getColumnId())
                            && StringUtils.isNotBlank(schema.getModelCode()))
                    .collect(Collectors.groupingBy(
                            DataQuerySchema::getModelCode, LinkedHashMap::new, Collectors.toList()));
            List<DataQueryModelDescriptor> models = new ArrayList<>();
            for (DataQueryModelDescriptor model : query.getSchemaInfo()) {
                List<DataQuerySchema> columns = byModel.remove(model.getModelCode());
                if (CollectionUtils.isEmpty(columns)) {
                    continue;
                }
                model.setSchemaList(columns);
                models.add(model);
            }
            models.sort(Comparator.comparingDouble(this::modelScore).reversed());
            return models;
        } catch (IOException e) {
            throw new IllegalStateException("召回模型字段失败", e);
        }
    }

    @Override
    public List<DataQueryModelDescriptor> queryAllModelsWithSchema() {
        return chatModelInfoService.queryAllModelsWithSchema();
    }

    @Override
    public List<DataQueryResult> runSql(String sql, Integer maxRows) throws Exception {
        ValidatedSql validated = validateReadOnlySql(sql);
        return executeValidatedSql(validated, sql, maxRows, null);
    }

    @Override
    public void validateSql(String sql) {
        validateReadOnlySql(sql);
    }

    @Override
    public SqlExecutionResult explainSql(String sql) {
        ValidatedSql validated = validateReadOnlySql(sql);
        String physicalSql = buildPhysicalSql(validated, sql);
        try {
            return dataQueryExecutionPort.explain(physicalSql);
        } catch (IllegalStateException e) {
            Throwable cause = e.getCause();
            String message = cause == null || StringUtils.isBlank(cause.getMessage())
                    ? e.getMessage() : cause.getMessage();
            throw new IllegalArgumentException("执行计划解析失败：" + message, e);
        }
    }

    private List<DataQueryResult> executeValidatedSql(ValidatedSql validated,
                                                       String sql,
                                                       Integer maxRows,
                                                       DataQueryProgressListener progress) throws Exception {
        Nl2SqlQuery request = validated.request();
        request.setMaxResultRows(maxRows);
        Map<String, DataQueryModelDescriptor> allModels = request.getSchemaInfo().stream()
                .collect(Collectors.toMap(DataQueryModelDescriptor::getModelCode, value -> value));

        Map<String, List<DataQuerySchema>> schemaByModel = chatModelSchemaService
                .querySchemas(validated.modelCodes()).stream()
                .collect(Collectors.groupingBy(DataQuerySchema::getModelCode));
        List<DataQueryModelDescriptor> selected = new ArrayList<>();
        for (String modelCode : validated.modelCodes()) {
            DataQueryModelDescriptor model = allModels.get(modelCode);
            if (model == null) {
                throw new IllegalArgumentException("未登记的模型：" + modelCode);
            }
            model.setSchemaList(schemaByModel.getOrDefault(modelCode, List.of()));
            selected.add(model);
        }
        request.setSchemaInfo(selected);
        request.setModelCodeList(validated.modelCodes());

        Nl2SqlResult result = new Nl2SqlResult();
        result.setCode(200);
        Nl2SqlResult.GeneratedQuery generatedQuery = new Nl2SqlResult.GeneratedQuery();
        generatedQuery.setQuery(sql);
        generatedQuery.setNl2sql(sql);
        result.setData(List.of(generatedQuery));
        return nl2SqlQueryService.queryData(request, result, progress);
    }

    private String buildPhysicalSql(ValidatedSql validated, String sql) {
        Nl2SqlQuery request = validated.request();
        Map<String, DataQueryModelDescriptor> allModels = request.getSchemaInfo().stream()
                .collect(Collectors.toMap(DataQueryModelDescriptor::getModelCode, value -> value));
        Map<String, List<DataQuerySchema>> schemaByModel = chatModelSchemaService
                .querySchemas(validated.modelCodes()).stream()
                .collect(Collectors.groupingBy(DataQuerySchema::getModelCode));
        String physicalSql = sql;
        List<String> sortedCodes = new ArrayList<>(validated.modelCodes());
        sortedCodes.sort(Comparator.comparingInt(String::length).reversed());
        for (String modelCode : sortedCodes) {
            DataQueryModelDescriptor model = allModels.get(modelCode);
            if (model == null) {
                throw new IllegalArgumentException("未登记的模型：" + modelCode);
            }
            model.setSchemaList(schemaByModel.getOrDefault(modelCode, List.of()));
            String source = nl2SqlQueryService.getTableName(model);
            physicalSql = Nl2SqlQueryService.rewriteModelCode(physicalSql, modelCode, source);
        }
        if (!SqlParserUtils.isSelectSql(physicalSql, settings.getDbConfig().getType())) {
            throw new IllegalArgumentException("模型改写后的 SQL 不是只读 SELECT");
        }
        return physicalSql;
    }

    @Override
    public List<Map<String, Object>> sampleColumnValues(String modelCode,
                                                        String columnId,
                                                        int limit) {
        if (StringUtils.isBlank(modelCode) || StringUtils.isBlank(columnId)) {
            throw new IllegalArgumentException("模型编码与列标识不能为空");
        }
        int capped = Math.min(Math.max(limit, 1), MAX_VALUE_SAMPLES);
        ChatModelInfo model = chatModelInfoService.listDistinctModels().stream()
                .filter(item -> modelCode.equalsIgnoreCase(item.getCode()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("未登记的模型：" + modelCode));
        DataQuerySchema column = chatModelSchemaService.querySchemas(List.of(model.getCode())).stream()
                .filter(item -> columnId.equalsIgnoreCase(item.getColumnId()))
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException(
                        "模型 " + modelCode + " 不存在列：" + columnId));

        String source = tableSource(model);
        String sql = "select " + column.getColumnId() + " as c_value, count(*) as c_count"
                + " from " + source
                + " where " + column.getColumnId() + " is not null"
                + " group by " + column.getColumnId()
                + " order by c_count desc limit " + (capped + 1);
        SqlExecutionResult result = dataQueryExecutionPort.query(sql);
        if (result != null && Boolean.FALSE.equals(result.getSuccess())) {
            throw new IllegalArgumentException("列值采样失败："
                    + StringUtils.defaultIfBlank(result.getErrorMessage(), "未知错误"));
        }
        List<Map<String, Object>> rows = result == null || result.getDataList() == null
                ? List.of() : result.getDataList();
        List<Map<String, Object>> values = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("value", firstPresent(row, "c_value", "C_VALUE"));
            item.put("count", firstPresent(row, "c_count", "C_COUNT"));
            values.add(item);
        }
        return values;
    }

    private String tableSource(ChatModelInfo model) {
        String type = StringUtils.trimToEmpty(model.getType());
        if ("table".equalsIgnoreCase(type)) {
            return model.getContent();
        }
        if ("sql".equalsIgnoreCase(type)) {
            return "(" + model.getContent() + ") t";
        }
        throw new IllegalArgumentException("不支持的模型类型：" + type);
    }

    private Object firstPresent(Map<String, Object> row, String... keys) {
        for (String key : keys) {
            if (row.containsKey(key)) {
                return row.get(key);
            }
        }
        return null;
    }

    private ValidatedSql validateReadOnlySql(String sql) {
        if (StringUtils.isBlank(sql)) {
            throw new IllegalArgumentException("SQL 不能为空");
        }
        String dbType = settings.getDbConfig().getType();
        if (!SqlParserUtils.isSelectSql(sql, dbType)) {
            throw new IllegalArgumentException("只允许只读 SELECT");
        }
        SqlModel sqlModel;
        try {
            sqlModel = SqlParserUtils.parseSelectSql(sql, dbType);
        } catch (SqlParseException e) {
            throw new IllegalArgumentException("SQL 解析失败：" + e.getMessage(), e);
        }
        List<String> modelCodes = collectSqlModelCodes(sqlModel.getFromTable());
        if (modelCodes.isEmpty()) {
            throw new IllegalArgumentException("SQL 中没有可识别的问数模型");
        }
        if (modelCodes.size() > MAX_SQL_MODELS) {
            throw new IllegalArgumentException("最多只允许关联 " + MAX_SQL_MODELS + " 个模型");
        }

        Nl2SqlQuery request = buildRecallQuery("");
        Map<String, DataQueryModelDescriptor> allModels = request.getSchemaInfo().stream()
                .collect(Collectors.toMap(DataQueryModelDescriptor::getModelCode, value -> value));
        for (String modelCode : modelCodes) {
            if (!allModels.containsKey(modelCode)) {
                throw new IllegalArgumentException("未登记的模型：" + modelCode);
            }
        }

        List<ChatModelRelation> relations = chatModelRelationRepository == null
                ? List.of()
                : chatModelRelationRepository.listEnabledByModels(modelCodes);
        validateJoins(sqlModel, modelCodes, relations);

        return new ValidatedSql(request, modelCodes);
    }

    private List<String> collectSqlModelCodes(FromTable root) {
        Set<String> codes = new java.util.LinkedHashSet<>();
        FromTable current = root;
        while (current != null) {
            if (current.getFromTableType() != FromTableType.INNER_SQL
                    && StringUtils.isNotBlank(current.getTableName())) {
                codes.add(current.getTableName());
            }
            current = current.getRightTable();
        }
        return new ArrayList<>(codes);
    }

    /**
     * JOIN 白名单：条件里能解析出两侧列时做列级匹配，否则退化为模型对匹配。
     * <p>Calcite 的 JOIN 条件序号形式无法反推列名，因此只在
     * {@code conditionIdentifiers} 可用时做严格校验。</p>
     */
    private void validateJoins(SqlModel sqlModel,
                               List<String> modelCodes,
                               List<ChatModelRelation> relations) {
        Map<String, String> aliasToModel = new LinkedHashMap<>();
        FromTable current = sqlModel.getFromTable();
        while (current != null) {
            if (current.getFromTableType() != FromTableType.INNER_SQL
                    && StringUtils.isNotBlank(current.getTableName())) {
                aliasToModel.put(current.getTableName(), current.getTableName());
                if (StringUtils.isNotBlank(current.getTableAlias())) {
                    aliasToModel.put(current.getTableAlias(), current.getTableName());
                }
            }
            current = current.getRightTable();
        }

        current = sqlModel.getFromTable();
        while (current != null) {
            if (current.getFromTableType() == FromTableType.JOIN_SQL
                    && !joinAllowed(current, aliasToModel, modelCodes, relations)) {
                throw new IllegalArgumentException(
                        "JOIN 未在 chat_model_relation 中登记：" + current.getCondition());
            }
            current = current.getRightTable();
        }
    }

    private boolean joinAllowed(FromTable joinTable,
                                Map<String, String> aliasToModel,
                                List<String> modelCodes,
                                List<ChatModelRelation> relations) {
        if (CollectionUtils.isEmpty(relations)) {
            return false;
        }
        List<ColumnRef> refs = new ArrayList<>();
        if (joinTable.getConditionIdentifiers() != null) {
            for (String identifier : joinTable.getConditionIdentifiers()) {
                ColumnRef ref = resolveColumnRef(identifier, aliasToModel);
                if (ref != null) {
                    refs.add(ref);
                }
            }
        }
        if (refs.size() >= 2) {
            for (int i = 0; i < refs.size(); i++) {
                for (int j = i + 1; j < refs.size(); j++) {
                    ColumnRef left = refs.get(i);
                    ColumnRef right = refs.get(j);
                    if (!left.modelCode().equalsIgnoreCase(right.modelCode())
                            && (matches(left, right, relations) || matches(right, left, relations))) {
                        return true;
                    }
                }
            }
            return false;
        }
        // 条件里没有可解析的列名时，至少要求两侧模型之间存在已登记关系。
        for (ChatModelRelation relation : relations) {
            if (modelCodes.contains(relation.getFromModel())
                    && modelCodes.contains(relation.getToModel())) {
                return true;
            }
        }
        return false;
    }

    private ColumnRef resolveColumnRef(String identifier, Map<String, String> aliasToModel) {
        if (StringUtils.isBlank(identifier)) {
            return null;
        }
        String normalized = identifier.replace("`", "").replace("\"", "");
        int dot = normalized.lastIndexOf('.');
        if (dot <= 0 || dot == normalized.length() - 1) {
            return null;
        }
        String alias = normalized.substring(0, dot);
        String column = normalized.substring(dot + 1);
        String modelCode = aliasToModel.get(alias);
        return modelCode == null ? null : new ColumnRef(modelCode, column);
    }

    private boolean matches(ColumnRef left, ColumnRef right, List<ChatModelRelation> relations) {
        for (ChatModelRelation relation : relations) {
            if (relation.getFromModel().equalsIgnoreCase(left.modelCode())
                    && relation.getFromColumn().equalsIgnoreCase(left.columnId())
                    && relation.getToModel().equalsIgnoreCase(right.modelCode())
                    && relation.getToColumn().equalsIgnoreCase(right.columnId())) {
                return true;
            }
        }
        return false;
    }

    private record ColumnRef(String modelCode, String columnId) {
    }

    private record ValidatedSql(Nl2SqlQuery request, List<String> modelCodes) {
    }

    @Override
    public SqlExecutionResult previewData(String modelCode) {
        return chatModelInfoService.previewData(modelCode);
    }

    void enrichNl2Sql(Nl2SqlQuery query) throws IOException {
        List<DataQuerySchema> recalled = recallModelSchema(query);
        Map<String, List<DataQuerySchema>> modelSchemaMap = recalled.stream()
                // groupingBy 不接受 null key：远端 tableRag 可能缺少 modelCode，不能拖垮整次查询。
                .filter(schema -> schema != null
                        && StringUtils.isNotBlank(schema.getColumnId())
                        && StringUtils.isNotBlank(schema.getModelCode()))
                .collect(Collectors.groupingBy(DataQuerySchema::getModelCode, Collectors.toList()));
        for (DataQueryModelDescriptor model : query.getSchemaInfo()) {
            model.setSchemaList(modelSchemaMap.getOrDefault(model.getModelCode(), new ArrayList<>()));
        }
    }

    private Nl2SqlQuery prepareNl2SqlQuery(String query, String traceId, Integer maxRows) {
        try {
            Nl2SqlQuery nl2SqlQuery = buildRecallQuery(query);
            if (StringUtils.isNotBlank(traceId)) {
                nl2SqlQuery.setTraceId(traceId);
            }
            nl2SqlQuery.setMaxResultRows(maxRows);
            enrichNl2Sql(nl2SqlQuery);
            return nl2SqlQuery;
        } catch (IOException e) {
            throw new IllegalStateException("构建 NL2SQL 请求失败", e);
        }
    }

    private List<DataQuerySchema> recallModelSchema(Nl2SqlQuery query) throws IOException {
        List<DataQuerySchema> recalled = recallFromTableRag(query);
        if (CollectionUtils.isEmpty(recalled)) {
            log.warn("{},{} 召回schema为空，读取数据库", query.getTraceId(), query.getRequestId());
            return new ArrayList<>(chatModelSchemaService.queryAllSchemas());
        }
        return recalled;
    }

    /**
     * 只走 table_rag 召回并合并默认召回字段，不做全量回退。
     * <p>全量回退只保留在 {@link #recallModelSchema}，供历史取数链路使用；
     * 原子工具需要知道“真的没召回”，不能被静默补齐成整库 schema。</p>
     */
    private List<DataQuerySchema> recallFromTableRag(Nl2SqlQuery query) throws IOException {
        List<DataQuerySchema> recalled = null;
        try {
            recalled = tableRagService.tableRag(query);
        } catch (Exception e) {
            log.warn("{},{} tableRag 异常：{}", query.getTraceId(), query.getRequestId(), e.getMessage(), e);
        }

        if (CollectionUtils.isEmpty(recalled)) {
            return new ArrayList<>();
        }

        List<String> modelCodes = recalled.stream()
                .map(DataQuerySchema::getModelCode)
                .filter(StringUtils::isNotBlank)
                .distinct()
                .toList();
        List<ChatModelSchema> defaults = chatModelSchemaService.queryDefaultRecallFields(modelCodes);
        mergeSchema(recalled, defaults);
        return recalled;
    }

    private Nl2SqlQuery buildRecallQuery(String question) {
        Nl2SqlQuery query = buildBaseQuery(question);
        query.setRequestId(UUID.randomUUID().toString());
        query.setTraceId(query.getRequestId());
        query.setDbType(settings.getDbConfig().getType());
        return query;
    }

    private double modelScore(DataQueryModelDescriptor model) {
        if (model == null || CollectionUtils.isEmpty(model.getSchemaList())) {
            return 0D;
        }
        double total = 0D;
        for (DataQuerySchema schema : model.getSchemaList()) {
            if (schema != null && schema.getScore() != null) {
                total += schema.getScore();
            }
        }
        return total;
    }

    private void mergeSchema(List<DataQuerySchema> schemas, List<ChatModelSchema> defaults) {
        if (CollectionUtils.isEmpty(defaults)) {
            return;
        }
        Map<String, Set<String>> existing = schemas.stream()
                .filter(schema -> schema != null && StringUtils.isNotBlank(schema.getModelCode()))
                .collect(Collectors.groupingBy(DataQuerySchema::getModelCode,
                        Collectors.mapping(DataQuerySchema::getColumnId, Collectors.toSet())));
        List<DataQuerySchema> missing = defaults.stream()
                .filter(schema -> !existing.getOrDefault(schema.getModelCode(), Collections.emptySet())
                        .contains(schema.getColumnId()))
                .map(this::toDataQuerySchema)
                .toList();
        schemas.addAll(missing);
    }

    private Nl2SqlQuery buildBaseQuery(String query) {
        Nl2SqlQuery nl2SqlQuery = new Nl2SqlQuery();
        nl2SqlQuery.setQuery(query);
        // enable 只表达配置意图；运行期是否可用由能力注册表决定。
        nl2SqlQuery.setUseElastic(capabilityRegistry.isAvailable(DataAgentCapabilityRegistry.ES));
        nl2SqlQuery.setUseVector(capabilityRegistry.isAvailable(DataAgentCapabilityRegistry.QDRANT));

        String week = LocalDate.now().getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.CHINA);
        nl2SqlQuery.setCurrentDateInfo(String.format(nl2SqlQuery.getCurrentDateInfo(), LocalDate.now(), week));

        List<ChatModelInfo> modelList = chatModelInfoService.listDistinctModels();
        if (CollectionUtils.isEmpty(modelList)) {
            throw new IllegalStateException("问数模型为空，请检查 chat_model_info 表是否存在 yn=1 的有效数据，以及 MyBatis-Plus 逻辑删除配置是否正确");
        }

        List<String> modelCodes = new ArrayList<>();
        List<DataQueryModelDescriptor> models = new ArrayList<>();
        nl2SqlQuery.setModelCodeList(modelCodes);
        nl2SqlQuery.setSchemaInfo(models);
        for (ChatModelInfo modelInfo : modelList) {
            DataQueryModelDescriptor model = new DataQueryModelDescriptor();
            model.setModelCode(modelInfo.getCode());
            model.setModelName(modelInfo.getName());
            model.setBusinessPrompt(modelInfo.getBusinessPrompt());
            model.setUsePrompt(modelInfo.getUsePrompt());
            model.setType(modelInfo.getType());
            model.setContent(modelInfo.getContent());
            modelCodes.add(modelInfo.getCode());
            models.add(model);
        }
        return nl2SqlQuery;
    }

    private DataQuerySchema toDataQuerySchema(ChatModelSchema schema) {
        DataQuerySchema result = new DataQuerySchema();
        BeanUtils.copyProperties(schema, result);
        return result;
    }

    private void notifyProgress(DataQueryProgressListener progress, DataQueryProgress event) {
        if (progress == null || event == null) {
            return;
        }
        try {
            progress.onProgress(event);
        } catch (Exception exception) {
            // 前端进度通道异常不能反过来杀死取数；账本和最终 tool_result 仍是权威结果。
            log.warn("data query progress callback failed: phase={}, error={}",
                    event.phase(), exception.getMessage(), exception);
        }
    }
}
