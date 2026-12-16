package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 旧参数名归一化：把模型可能沿用的历史参数名映射到当前 schema 的字段名。
 *
 * <p>规则只有一条：<b>显式给出的当前参数名优先</b>。别名命中且目标字段缺失时才补写，
 * 因此新旧参数同时出现时不会被旧值覆盖。原始参数表不被修改，返回值可安全继续传递。</p>
 */
public final class ToolArgumentNormalizer {

    private ToolArgumentNormalizer() {
    }

    public static Map<String, Object> normalize(Object args, Map<String, String> aliases) {
        if (!(args instanceof Map<?, ?> raw) || aliases == null || aliases.isEmpty()) {
            return args instanceof Map<?, ?> map ? stringKeyed(map) : Map.of();
        }
        Map<String, Object> normalized = stringKeyed(raw);
        for (Map.Entry<String, String> alias : aliases.entrySet()) {
            String legacy = alias.getKey();
            String current = alias.getValue();
            if (legacy == null || current == null || legacy.equals(current)) {
                continue;
            }
            Object legacyValue = normalized.get(legacy);
            if (legacyValue == null || normalized.get(current) != null) {
                continue;
            }
            normalized.put(current, legacyValue);
        }
        return normalized;
    }

    private static Map<String, Object> stringKeyed(Map<?, ?> raw) {
        Map<String, Object> result = new LinkedHashMap<>(raw.size());
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }
}
