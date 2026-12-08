package org.wwz.ai.domain.agent.rag;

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
import org.wwz.ai.domain.agent.rag.model.query.SqlExecutionResult;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRegistry;
import org.wwz.ai.domain.agent.rag.capability.DataAgentCapabilityRecoveryService;
import org.wwz.ai.domain.agent.rag.port.DataQueryExecutionPort;
import org.wwz.ai.domain.agent.rag.service.ChatModelInfoService;
import org.wwz.ai.domain.agent.rag.service.ChatModelSchemaService;
import org.wwz.ai.domain.agent.rag.service.SchemaRecallService;
import org.wwz.ai.domain.agent.runtime.executor.AgentExecutorSupport;
import org.wwz.ai.types.agent.config.AgentExecutorNames;

import jakarta.annotation.Resource;
import java.io.IOException;
import java.time.LocalDate;
import java.time.format.TextStyle;
import java.util.ArrayList;
import java.util.Collections;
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
    public List<DataQueryModelDescriptor> queryAllModelsWithSchema() {
        return chatModelInfoService.queryAllModelsWithSchema();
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
            Nl2SqlQuery nl2SqlQuery = buildBaseQuery(query);
            nl2SqlQuery.setRequestId(UUID.randomUUID().toString());
            nl2SqlQuery.setTraceId(StringUtils.isNotBlank(traceId) ? traceId : nl2SqlQuery.getRequestId());
            nl2SqlQuery.setDbType(settings.getDbConfig().getType());
            nl2SqlQuery.setMaxResultRows(maxRows);
            enrichNl2Sql(nl2SqlQuery);
            return nl2SqlQuery;
        } catch (IOException e) {
            throw new IllegalStateException("构建 NL2SQL 请求失败", e);
        }
    }

    private List<DataQuerySchema> recallModelSchema(Nl2SqlQuery query) throws IOException {
        List<DataQuerySchema> recalled = null;
        try {
            recalled = tableRagService.tableRag(query);
        } catch (Exception e) {
            log.warn("{},{} tableRag 异常：{}", query.getTraceId(), query.getRequestId(), e.getMessage(), e);
        }

        if (CollectionUtils.isEmpty(recalled)) {
            log.warn("{},{} 召回schema为空，读取数据库", query.getTraceId(), query.getRequestId());
            return new ArrayList<>(chatModelSchemaService.queryAllSchemas());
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
            log.warn("get_data progress callback failed: phase={}, error={}",
                    event.phase(), exception.getMessage(), exception);
        }
    }
}
