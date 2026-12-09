package org.wwz.ai.domain.agent.runtime.tool.data;

import java.util.List;

/**
 * 取数原子工具名。
 * <p>主对话 Agent 与 {@code data-query} 子 Agent 必须引用同一份常量，
 * 避免两处各写一份字符串导致挂载漂移。</p>
 */
public final class DataQueryToolNames {

    public static final String LIST_DATA_SOURCES = "list_data_sources";
    public static final String RECALL_SCHEMA = "recall_schema";
    public static final String GET_MODEL_SCHEMA = "get_model_schema";
    public static final String RUN_SQL = "run_sql";

    public static final List<String> ALL = List.of(
            LIST_DATA_SOURCES, RECALL_SCHEMA, GET_MODEL_SCHEMA, RUN_SQL);

    private DataQueryToolNames() {
    }
}
