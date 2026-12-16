package org.wwz.ai.domain.agent.runtime.tool.data;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.wwz.ai.domain.agent.rag.DataAgentQueryService;
import org.wwz.ai.domain.agent.rag.model.schema.DataQueryModelDescriptor;
import org.wwz.ai.domain.agent.rag.model.schema.DataQuerySchema;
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
 * 按自然语言问题召回相关模型与字段。
 * <p>召回为空就是空，不回退全量 schema；需要“有哪些表”时改用
 * {@code list_data_sources}。</p>
 */
@Slf4j
public class RecallSchemaTool implements BaseTool {

    private static final int DEFAULT_LIMIT = 8;
    private static final int MAX_LIMIT = 20;

    @Override
    public String getName() {
        return DataQueryToolNames.RECALL_SCHEMA;
    }

    @Override
    public ToolContract contract(AgentContext context) {
        return ToolContracts.readOnly(ToolSideEffectScope.NETWORK, true, true);
    }

    @Override
    public String getDescription() {
        return "按自然语言问题召回相关的模型与字段。只返回候选表、字段名和类型，不生成 SQL。"
                + "召回为空时不要猜表名，改用 list_data_sources 按关键词找表；"
                + "确认要用哪张表后，用 get_model_schema 看完整定义。";
    }

    @Override
    public Map<String, Object> toParams() {
        Map<String, Object> question = new LinkedHashMap<>();
        question.put("type", "string");
        question.put("description", "用户问题或一句话查询描述，越具体召回越准");

        Map<String, Object> limit = new LinkedHashMap<>();
        limit.put("type", "integer");
        limit.put("description", "最多返回多少个模型，默认 8，最大 20");

        Map<String, Object> properties = new LinkedHashMap<>();
        properties.put("question", question);
        properties.put("limit", limit);

        Map<String, Object> parameters = new LinkedHashMap<>();
        parameters.put("type", "object");
        parameters.put("properties", properties);
        parameters.put("required", List.of("question"));
        return parameters;
    }

    @Override
    public Object execute(Object input, AgentContext context) {
        if (context == null) {
            return ToolResultPayload.failureFrom("recall_schema 执行失败：缺少 AgentContext", null);
        }
        DataAgentQueryService queryService = context.getRuntimeDependencies() == null
                ? null
                : context.getRuntimeDependencies().getDataAgentQueryService();
        if (queryService == null) {
            return ToolResultPayload.failureFrom("recall_schema 执行失败：未装配问数服务", null);
        }
        try {
            Map<String, Object> params = ToolArgs.map(input);
            String question = ToolArgs.str(params.get("question"));
            if (StringUtils.isBlank(question)) {
                return ToolResultPayload.failureFrom("recall_schema 执行失败：question 不能为空", null);
            }
            int limit = Math.max(1, Math.min(
                    parseInt(params.get("limit"), DEFAULT_LIMIT), MAX_LIMIT));

            List<DataQueryModelDescriptor> recalled = queryService.recallModels(question);
            boolean truncated = recalled.size() > limit;
            List<Map<String, Object>> models = new ArrayList<>(Math.min(limit, recalled.size()));
            for (DataQueryModelDescriptor model : recalled.subList(0, Math.min(limit, recalled.size()))) {
                models.add(toView(model));
            }

            Map<String, Object> fields = new LinkedHashMap<>();
            fields.put("models", models);
            fields.put("truncated", truncated);
            if (models.isEmpty()) {
                fields.put("hint", "召回为空：改用 list_data_sources 按关键词找表，或换一种更具体的问法");
            }
            return ToolResultPayload.okData(DataQueryToolNames.RECALL_SCHEMA, fields);
        } catch (Exception e) {
            log.warn("recall_schema failed", e);
            String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
            return ToolResultPayload.failureFrom("recall_schema 执行失败：" + message, null);
        }
    }

    private Map<String, Object> toView(DataQueryModelDescriptor model) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("modelCode", model.getModelCode());
        view.put("modelName", model.getModelName());
        view.put("score", round(modelScore(model)));
        List<Map<String, Object>> columns = new ArrayList<>();
        if (model.getSchemaList() != null) {
            for (DataQuerySchema schema : model.getSchemaList()) {
                Map<String, Object> column = new LinkedHashMap<>();
                column.put("id", schema.getColumnId());
                column.put("name", schema.getColumnName());
                column.put("type", schema.getDataType());
                columns.add(column);
            }
        }
        view.put("columns", columns);
        return view;
    }

    private double modelScore(DataQueryModelDescriptor model) {
        double total = 0D;
        if (model.getSchemaList() != null) {
            for (DataQuerySchema schema : model.getSchemaList()) {
                if (schema != null && schema.getScore() != null) {
                    total += schema.getScore();
                }
            }
        }
        return total;
    }

    private double round(double value) {
        return Math.round(value * 100D) / 100D;
    }

    private static int parseInt(Object value, int defaultValue) {
        try {
            return Integer.parseInt(String.valueOf(value).trim());
        } catch (Exception ignored) {
            return defaultValue;
        }
    }
}
