package org.wwz.ai.domain.agent.runtime.tool.data;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatMetric;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelInfo;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelRelation;
import org.wwz.ai.domain.agent.rag.model.chatmodel.ChatModelSchema;
import org.wwz.ai.domain.agent.rag.port.IChatMetricRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelMetadataRepository;
import org.wwz.ai.domain.agent.rag.port.IChatModelRelationRepository;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolArgs;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 按模型编码读取字段、口径与可照抄的 JOIN 条件。
 * <p>{@code joinHints} 来自 {@code chat_model_relation} 的双向查询；
 * 它只是提示，不替代 {@code run_sql} 的白名单校验。</p>
 */
@Slf4j
public class GetModelSchemaTool implements BaseTool {

    private static final int MAX_MODELS = 8;
    private static final int MAX_JOIN_HINTS = 10;
    private static final int MAX_DEFAULT_FILTERS = 5;
    private static final int VALUES_PER_COLUMN = 10;
    private static final int VALUES_PER_MODEL = 3;
    private static final int VALUES_TOTAL_BUDGET = 10;
    private static final List<String> ENUM_COLUMN_HINTS = List.of(
            "status", "type", "level", "channel", "region", "city", "source", "category", "is_", "flag");
    /** 自由文本列不采样：`GROUP BY` 成本高且值域没有对齐价值。 */
    private static final List<String> NON_PROFILE_HINTS = List.of(
            "name", "remark", "desc", "address", "phone", "email", "url", "path", "note",
            "comment", "content");

    @Override
    public String getName() {
        return DataQueryToolNames.GET_MODEL_SCHEMA;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true);
    }

    @Override
    public String getDescription() {
        return "按 modelCode 取模型定义：字段、类型、口径公式、默认过滤，以及 joinHints。"
                + "joinHints 是可直接照抄的 JOIN 条件；照抄时请把模型名替换成你实际使用的表别名。"
                + "metrics 是可命名的业务指标，写 SQL 时可写 metric:<code>，run_sql 会展开成公式。"
                + "includeValues=true 会返回候选列的值分布（有界采样），用于对齐过滤条件。"
                + "一次最多查 8 个模型；不确定字段名时先用 detail=\"brief\"，确认后再取 full。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> modelCodes = new LinkedHashMap<>();
        modelCodes.put("type", "array");
        modelCodes.put("description", "模型编码列表，1～8 个");
        Map<String, Object> items = new LinkedHashMap<>();
        items.put("type", "string");
        modelCodes.put("items", items);

        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("type", "string");
        detail.put("description", "brief 只返回列名/类型/口径标记与 joinHints；full 追加描述、同义词、枚举值");
        detail.put("enum", List.of("brief", "full"));

        Map<String, Object> includeRelations = new LinkedHashMap<>();
        includeRelations.put("type", "boolean");
        includeRelations.put("description", "是否返回 relations 与 joinHints，默认 true");

        Map<String, Object> includeValues = new LinkedHashMap<>();
        includeValues.put("type", "boolean");
        includeValues.put("description", "是否采样候选列的值分布（仅 detail=full 生效），默认 false");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("modelCodes", modelCodes);
        properties.put("detail", detail);
        properties.put("includeRelations", includeRelations);
        properties.put("includeValues", includeValues);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("modelCodes"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return ToolResultPayload.failureFrom("get_model_schema 执行失败：缺少 AgentContext", null);
        }
        CuteRuntimeDependencies dependencies = context.getRuntimeDependencies();
        IChatModelMetadataRepository metadataRepository = dependencies == null
                ? null
                : dependencies.getChatModelMetadataRepository();
        if (metadataRepository == null) {
            return ToolResultPayload.failureFrom(
                    "get_model_schema 执行失败：未装配问数模型元数据", null);
        }
        try {
            Map<String, Object> params = ToolArgs.map(input);
            List<String> modelCodes = normalizeCodes(params.get("modelCodes"));
            if (modelCodes.isEmpty()) {
                return ToolResultPayload.failureFrom(
                        "get_model_schema 执行失败：modelCodes 不能为空", null);
            }
            if (modelCodes.size() > MAX_MODELS) {
                return ToolResultPayload.failureFrom(
                        "get_model_schema 执行失败：一次最多查 " + MAX_MODELS + " 个模型", null);
            }
            boolean full = "full".equalsIgnoreCase(ToolArgs.str(params.get("detail")));
            boolean includeRelations = coerceBoolean(params.get("includeRelations"), true);
            boolean includeValues = full && coerceBoolean(params.get("includeValues"), false);

            List<ChatModelInfo> models = metadataRepository.listDistinctModels(modelCodes);
            List<ChatModelSchema> schemas = models.isEmpty()
                    ? List.of()
                    : metadataRepository.listDistinctSchemas(modelCodes);
            Map<String, List<ChatModelSchema>> schemaByModel = groupSchemas(schemas);

            List<ChatModelRelation> relations = List.of();
            if (includeRelations && dependencies.getChatModelRelationRepository() != null && !models.isEmpty()) {
                relations = dependencies.getChatModelRelationRepository()
                        .listEnabledByModels(modelCodes);
            }
            Map<String, List<ChatModelRelation>> relationsByModel = groupRelations(relations, modelCodes);
            Map<String, List<ChatMetric>> metricsByModel = loadMetrics(dependencies, modelCodes);
            DataAgentQueryService queryService = dependencies.getDataAgentQueryService();

            List<Map<String, Object>> views = new ArrayList<>(models.size());
            List<String> missing = missingCodes(modelCodes, models);
            boolean hintsTruncated = false;
            ValueBudget valueBudget = new ValueBudget(VALUES_TOTAL_BUDGET);
            for (ChatModelInfo model : models) {
                List<ChatModelRelation> modelRelations = relationsByModel
                        .getOrDefault(model.getCode(), List.of());
                hintsTruncated |= modelRelations.size() > MAX_JOIN_HINTS;
                views.add(toView(model,
                        schemaByModel.getOrDefault(model.getCode(), List.of()),
                        metricsByModel.getOrDefault(model.getCode(), List.of()),
                        modelRelations, full, includeRelations, includeValues,
                        queryService, valueBudget));
            }

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("models", views);
            if (!missing.isEmpty()) {
                fields.put("missing", missing);
            }
            if (hintsTruncated) {
                fields.put("hint", "关系已截断，请用 get_model_schema 缩小范围");
            }
            return ToolResultPayload.okData(DataQueryToolNames.GET_MODEL_SCHEMA, fields);
        } catch (Exception e) {
            log.warn("get_model_schema failed", e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResultPayload.failureFrom("get_model_schema 执行失败：" + message, null);
        }
    }

    private Map<String, Object> toView(ChatModelInfo model,
                                       List<ChatModelSchema> schemas,
                                       List<ChatMetric> metrics,
                                       List<ChatModelRelation> relations,
                                       boolean full,
                                       boolean includeRelations,
                                       boolean includeValues,
                                       DataAgentQueryService queryService,
                                       ValueBudget valueBudget) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("modelCode", model.getCode());
        view.put("modelName", model.getName());

        List<Map<String, Object>> columns = new ArrayList<>(schemas.size());
        Set<String> defaultFilters = new LinkedHashSet<>();
        for (ChatModelSchema schema : schemas) {
            columns.add(toColumnView(schema, full));
            if (StringUtils.isNotBlank(schema.getDefaultFilter())) {
                defaultFilters.add(schema.getDefaultFilter().trim());
            }
        }
        view.put("columns", columns);
        if (!defaultFilters.isEmpty()) {
            view.put("defaultFilters", defaultFilters.stream().limit(MAX_DEFAULT_FILTERS).toList());
        }
        if (!metrics.isEmpty()) {
            view.put("metrics", metrics.stream().map(this::toMetricView).toList());
        }
        if (includeValues && queryService != null && valueBudget.remaining > 0) {
            List<Map<String, Object>> columnValues = sampleValues(
                    model.getCode(), schemas, queryService, valueBudget);
            if (!columnValues.isEmpty()) {
                view.put("columnValues", columnValues);
            }
        }
        if (!includeRelations) {
            return view;
        }

        List<ChatModelRelation> sorted = relations.stream()
                .sorted(Comparator
                        .comparing((ChatModelRelation relation) -> StringUtils.isBlank(relation.getDescription()))
                        .thenComparing(relation -> otherModel(relation, model.getCode())))
                .toList();

        List<Map<String, Object>> relationViews = new ArrayList<>();
        List<String> joinHints = new ArrayList<>();
        for (ChatModelRelation relation : sorted.subList(0, Math.min(MAX_JOIN_HINTS, sorted.size()))) {
            String other = otherModel(relation, model.getCode());
            String on = relation.getFromModel() + "." + relation.getFromColumn()
                    + " = " + relation.getToModel() + "." + relation.getToColumn();
            Map<String, Object> relationView = new LinkedHashMap<>();
            relationView.put("to", other);
            relationView.put("on", on);
            relationView.put("type", relation.getJoinType());
            relationViews.add(relationView);
            joinHints.add(on + "  -- " + hintComment(relation));
        }
        view.put("relations", relationViews);
        view.put("joinHints", joinHints);
        return view;
    }

    private Map<String, Object> toMetricView(ChatMetric metric) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("code", metric.getMetricCode());
        view.put("name", metric.getDisplayName());
        view.put("formula", metric.getFormula());
        putIfNotBlank(view, "aggregation", metric.getAggregation());
        putIfNotBlank(view, "unit", metric.getUnit());
        putIfNotBlank(view, "timeColumn", metric.getTimeColumn());
        putIfNotBlank(view, "defaultFilter", metric.getDefaultFilter());
        putIfNotBlank(view, "synonyms", metric.getSynonyms());
        putIfNotBlank(view, "description", metric.getDescription());
        return view;
    }

    /** 只对“看起来是枚举”的列采样：每模型 3 列、单次调用共用 10 列预算。 */
    private List<Map<String, Object>> sampleValues(String modelCode,
                                                   List<ChatModelSchema> schemas,
                                                   DataAgentQueryService queryService,
                                                   ValueBudget budget) {
        List<Map<String, Object>> collected = new ArrayList<>();
        int modelCount = 0;
        for (ChatModelSchema schema : schemas) {
            if (modelCount >= VALUES_PER_MODEL || budget.remaining <= 0) {
                break;
            }
            if (!valueCandidate(schema)) {
                continue;
            }
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("column", schema.getColumnId());
            try {
                List<Map<String, Object>> rows = queryService.sampleColumnValues(
                        modelCode, schema.getColumnId(), VALUES_PER_COLUMN);
                if (rows.size() > VALUES_PER_COLUMN) {
                    view.put("values", rows.subList(0, VALUES_PER_COLUMN));
                    view.put("truncated", true);
                } else {
                    view.put("values", rows);
                }
                budget.remaining--;
                modelCount++;
            } catch (Exception e) {
                view.put("valuesError", StringUtils.defaultIfBlank(
                        e.getMessage(), e.getClass().getSimpleName()));
            }
            collected.add(view);
        }
        return collected;
    }

    private boolean valueCandidate(ChatModelSchema schema) {
        if (schema.getIsTimeField() == 1
                || schema.getAnalyzeSuggest() == -1
                || StringUtils.isNotBlank(schema.getMetricFormula())) {
            return false;
        }
        if (StringUtils.isNotBlank(schema.getFewShot())) {
            return true;
        }
        String columnId = StringUtils.lowerCase(StringUtils.trimToEmpty(schema.getColumnId()));
        for (String hint : ENUM_COLUMN_HINTS) {
            if (columnId.contains(hint)) {
                return true;
            }
        }
        String dataType = StringUtils.lowerCase(StringUtils.trimToEmpty(schema.getDataType()));
        if (dataType.contains("text") || dataType.contains("blob") || dataType.contains("json")) {
            return false;
        }
        for (String hint : NON_PROFILE_HINTS) {
            if (columnId.contains(hint)) {
                return false;
            }
        }
        return dataType.contains("char") || dataType.contains("string");
    }

    private Map<String, List<ChatMetric>> loadMetrics(CuteRuntimeDependencies dependencies,
                                                      List<String> modelCodes) {
        IChatMetricRepository repository = dependencies == null
                ? null : dependencies.getChatMetricRepository();
        if (repository == null || modelCodes.isEmpty()) {
            return Map.of();
        }
        try {
            return repository.listEnabledByModels(modelCodes).stream()
                    .filter(metric -> metric != null
                            && StringUtils.isNotBlank(metric.getMetricCode())
                            && StringUtils.isNotBlank(metric.getModelCode()))
                    .collect(Collectors.groupingBy(ChatMetric::getModelCode,
                            LinkedHashMap::new, Collectors.toList()));
        } catch (Exception e) {
            log.warn("get_model_schema metrics failed: {}", e.getMessage());
            return Map.of();
        }
    }

    private static final class ValueBudget {
        private int remaining;

        private ValueBudget(int remaining) {
            this.remaining = remaining;
        }
    }

    private Map<String, Object> toColumnView(ChatModelSchema schema, boolean full) {
        Map<String, Object> column = new LinkedHashMap<>();
        column.put("id", schema.getColumnId());
        column.put("name", schema.getColumnName());
        column.put("type", schema.getDataType());
        boolean metric = StringUtils.isNotBlank(schema.getMetricFormula());
        column.put("metric", metric);
        if (metric) {
            column.put("formula", schema.getMetricFormula());
        }
        if (schema.getIsTimeField() == 1) {
            column.put("timeField", true);
        }
        if (StringUtils.isNotBlank(schema.getAggregation())) {
            column.put("aggregation", schema.getAggregation());
        }
        if (!full) {
            return column;
        }
        putIfNotBlank(column, "comment", schema.getColumnComment());
        putIfNotBlank(column, "synonyms", schema.getSynonyms());
        putIfNotBlank(column, "fewShot", schema.getFewShot());
        putIfNotBlank(column, "defaultFilter", schema.getDefaultFilter());
        return column;
    }

    private Map<String, List<ChatModelSchema>> groupSchemas(List<ChatModelSchema> schemas) {
        Map<String, List<ChatModelSchema>> byModel = new LinkedHashMap<>();
        for (ChatModelSchema schema : schemas) {
            if (schema != null && StringUtils.isNotBlank(schema.getModelCode())) {
                byModel.computeIfAbsent(schema.getModelCode(), ignored -> new ArrayList<>()).add(schema);
            }
        }
        return byModel;
    }

    private Map<String, List<ChatModelRelation>> groupRelations(List<ChatModelRelation> relations,
                                                                List<String> modelCodes) {
        Set<String> requested = new LinkedHashSet<>(modelCodes);
        Map<String, List<ChatModelRelation>> byModel = new LinkedHashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (ChatModelRelation relation : relations) {
            if (relation == null) {
                continue;
            }
            String key = relation.getFromModel() + ":" + relation.getFromColumn()
                    + "->" + relation.getToModel() + ":" + relation.getToColumn();
            if (!seen.add(key)) {
                continue;
            }
            if (requested.contains(relation.getFromModel())) {
                byModel.computeIfAbsent(relation.getFromModel(), ignored -> new ArrayList<>()).add(relation);
            }
            if (requested.contains(relation.getToModel())) {
                byModel.computeIfAbsent(relation.getToModel(), ignored -> new ArrayList<>()).add(relation);
            }
        }
        return byModel;
    }

    private List<String> missingCodes(List<String> requested, List<ChatModelInfo> found) {
        Set<String> foundCodes = new LinkedHashSet<>();
        for (ChatModelInfo model : found) {
            foundCodes.add(model.getCode());
        }
        return requested.stream().filter(code -> !foundCodes.contains(code)).toList();
    }

    private String otherModel(ChatModelRelation relation, String modelCode) {
        return modelCode.equals(relation.getFromModel())
                ? relation.getToModel()
                : relation.getFromModel();
    }

    private String hintComment(ChatModelRelation relation) {
        String type = switch (StringUtils.defaultString(relation.getJoinType())) {
            case "many_to_one" -> "多对一";
            case "one_to_many" -> "一对多";
            case "one_to_one" -> "一对一";
            default -> relation.getJoinType();
        };
        if (StringUtils.isBlank(relation.getDescription())) {
            return type;
        }
        return relation.getDescription() + "，" + type;
    }

    private List<String> normalizeCodes(Object value) {
        Set<String> codes = new LinkedHashSet<>();
        if (value instanceof Iterable<?> iterable) {
            for (Object item : iterable) {
                String code = ToolArgs.str(item);
                if (StringUtils.isNotBlank(code)) {
                    codes.add(code);
                }
            }
        } else {
            String single = ToolArgs.str(value);
            if (StringUtils.isNotBlank(single)) {
                codes.add(single);
            }
        }
        return new ArrayList<>(codes);
    }

    private static void putIfNotBlank(Map<String, Object> target, String key, String value) {
        if (StringUtils.isNotBlank(value)) {
            target.put(key, value);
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
