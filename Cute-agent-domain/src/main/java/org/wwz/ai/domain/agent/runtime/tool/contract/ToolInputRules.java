package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.Map;

/**
 * 一次工具调用需要的入参规则：结构 schema、旧参数别名、可选的语义校验器。
 *
 * @param schema        入参 schema；空 Map 表示不做结构校验
 * @param aliases       旧参数名 → 当前参数名
 * @param inputValidator 工具声明的语义校验器；null 表示只用结构校验
 */
public record ToolInputRules(Map<String, Object> schema,
                             Map<String, String> aliases,
                             ToolInputValidator inputValidator) {

    public static ToolInputRules empty() {
        return new ToolInputRules(Map.of(), Map.of(), null);
    }

    public boolean hasSchema() {
        return schema != null && !schema.isEmpty();
    }
}
