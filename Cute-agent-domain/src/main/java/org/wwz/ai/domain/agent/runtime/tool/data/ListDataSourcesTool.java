package org.wwz.ai.domain.agent.runtime.tool.data;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelCatalogEntry;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 列出可查询的模型目录。
 * <p>只返回模型名、描述与列数，不返回字段明细；模型较多时按页返回，
 * 防止目录本身把上下文撑爆。</p>
 */
@Slf4j
public class ListDataSourcesTool implements BaseTool {

    private static final int DEFAULT_PAGE_SIZE = 20;
    private static final int MAX_PAGE_SIZE = 50;
    private static final String DEFAULT_DATA_SOURCE_CODE = "default";

    @Override
    public String getName() {
        return DataQueryToolNames.LIST_DATA_SOURCES;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true);
    }

    @Override
    public String getDescription() {
        return "列出可查询的数据模型目录。只返回模型名、描述和列数，不返回列名。"
                + "模型较多时用 page 翻页；不确定用哪张表时先用 query 过滤。"
                + "这个工具只回答“有哪些数据”，具体字段请用 get_model_schema 查看。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> query = new LinkedHashMap<>();
        query.put("type", "string");
        query.put("description", "选填，按模型编码、名称或描述过滤");

        Map<String, Object> page = new LinkedHashMap<>();
        page.put("type", "integer");
        page.put("description", "页码，从 1 开始，默认 1");

        Map<String, Object> pageSize = new LinkedHashMap<>();
        pageSize.put("type", "integer");
        pageSize.put("description", "每页条数，默认 20，最大 50");

        Map<String, Object> includeColumns = new LinkedHashMap<>();
        includeColumns.put("type", "boolean");
        includeColumns.put("description", "是否附带列名，默认 false；只需要目录时不要打开");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("query", query);
        properties.put("page", page);
        properties.put("pageSize", pageSize);
        properties.put("includeColumns", includeColumns);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of());
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return ToolResultPayload.failureFrom("list_data_sources 执行失败：缺少 AgentContext", null);
        }
        IChatModelMetadataRepository repository = context.getRuntimeDependencies() == null
                ? null
                : context.getRuntimeDependencies().getChatModelMetadataRepository();
        if (repository == null) {
            return ToolResultPayload.failureFrom(
                    "list_data_sources 执行失败：未装配问数模型元数据", null);
        }
        try {
            Map<String, Object> params = ToolArgs.map(input);
            String query = ToolArgs.str(params.get("query"));
            int page = Math.max(1, parseInt(params.get("page"), 1));
            int pageSize = Math.max(1, Math.min(
                    parseInt(params.get("pageSize"), DEFAULT_PAGE_SIZE), MAX_PAGE_SIZE));
            boolean includeColumns = coerceBoolean(params.get("includeColumns"), false);

            long total = repository.countModels(query);
            List<ChatModelCatalogEntry> entries = repository.listModelCatalog(
                    query, (page - 1) * pageSize, pageSize);
            Map<String, List<Map<String, Object>>> columnsByModel =
                    includeColumns ? loadColumns(repository, entries) : Map.of();

            List<Map<String, Object>> dataSources = new ArrayList<>(entries.size());
            for (ChatModelCatalogEntry entry : entries) {
                dataSources.add(toView(entry, columnsByModel));
            }

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("total", total);
            fields.put("page", page);
            fields.put("pageSize", pageSize);
            fields.put("hasMore", (long) page * pageSize < total);
            fields.put("dataSources", dataSources);
            if (entries.isEmpty()) {
                fields.put("hint", "结果为空时用 query 换关键词，或直接调 recall_schema");
            }
            return ToolResultPayload.okData(DataQueryToolNames.LIST_DATA_SOURCES, fields);
        } catch (Exception e) {
            log.warn("list_data_sources failed", e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResultPayload.failureFrom("list_data_sources 执行失败：" + message, null);
        }
    }

    private Map<String, List<Map<String, Object>>> loadColumns(IChatModelMetadataRepository repository,
                                                               List<ChatModelCatalogEntry> entries) {
        if (entries.isEmpty()) {
            return Map.of();
        }
        List<String> modelCodes = entries.stream().map(ChatModelCatalogEntry::getModelCode).toList();
        Map<String, List<Map<String, Object>>> columnsByModel = new LinkedHashMap<>();
        for (ChatModelSchema schema : repository.listDistinctSchemas(modelCodes)) {
            Map<String, Object> column = new LinkedHashMap<>();
            column.put("id", schema.getColumnId());
            column.put("name", schema.getColumnName());
            column.put("type", schema.getDataType());
            columnsByModel.computeIfAbsent(schema.getModelCode(), ignored -> new ArrayList<>())
                    .add(column);
        }
        return columnsByModel;
    }

    private Map<String, Object> toView(ChatModelCatalogEntry entry,
                                       Map<String, List<Map<String, Object>>> columnsByModel) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("dataSourceCode", DEFAULT_DATA_SOURCE_CODE);
        view.put("modelCode", entry.getModelCode());
        view.put("modelName", entry.getModelName());
        view.put("description", entry.getDescription());
        view.put("type", entry.getType());
        view.put("columnCount", entry.getColumnCount());
        view.put("columns", columnsByModel.getOrDefault(entry.getModelCode(), List.of()));
        return view;
    }

    private static int parseInt(Object value, int defaultValue) {
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception ignored) {
            return defaultValue;
        }
    }

    private static boolean coerceBoolean(Object value, boolean defaultValue) {
        if (value == null) {
            return defaultValue;
        }
        if (value instanceof Boolean bool) {
            return bool;
        }
        String text = String.valueOf(value).trim().toLowerCase();
        if ("true".equals(text) || "1".equals(text) || "yes".equals(text)) {
            return true;
        }
        if ("false".equals(text) || "0".equals(text) || "no".equals(text)) {
            return false;
        }
        return defaultValue;
    }
}
