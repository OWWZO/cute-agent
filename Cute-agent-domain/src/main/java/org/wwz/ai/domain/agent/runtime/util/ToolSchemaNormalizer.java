package org.wwz.ai.domain.agent.runtime.util;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.TypeReference;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/**
 * 工具 Schema 规范化工具。
 * 用于兼容上游返回的空对象 Schema，避免 OpenAI Function Calling 因缺少 properties/required 报错。
 */
@Slf4j
public final class ToolSchemaNormalizer {

    private static final DiagnosticLogWindow INCOMPLETE_SCHEMA_WARNINGS =
            new DiagnosticLogWindow(512, 10, TimeUnit.MINUTES);

    private ToolSchemaNormalizer() {
    }

    /**
     * 规范化 JSON 字符串格式的工具 Schema。
     */
    public static String normalizeSchema(String rawSchema, String toolName) {
        Map<String, Object> normalized = normalizeSchemaAsMap(rawSchema, toolName);
        return toStableJson(normalized);
    }

    /**
     * 规范化 Map 结构的工具 Schema。
     */
    public static Map<String, Object> normalizeSchema(Map<String, Object> rawSchema, String toolName) {
        Map<String, Object> normalized = deepCopy(rawSchema);
        boolean completedObjectSchema = sanitizeSchemaNode(normalized, true);

        if (completedObjectSchema) {
            String safeName = StringUtils.defaultIfBlank(toolName, "unknown");
            String stableSchema = toStableJson(normalized);
            String schemaFingerprint = Integer.toHexString(stableSchema.hashCode());
            int occurrences = INCOMPLETE_SCHEMA_WARNINGS.hit(safeName + "|" + stableSchema);
            if (occurrences == 1) {
                log.warn("检测到不完整 object schema，已自动补齐 properties/required: toolName={} schemaFp={}",
                        safeName, schemaFingerprint);
            } else {
                log.debug("不完整 object schema 告警已在当前时间窗内记录: toolName={} schemaFp={} count={}",
                        safeName, schemaFingerprint, occurrences);
            }
        }

        return normalized;
    }

    /**
     * 规范化 JSON 字符串格式的工具 Schema，并返回 Map 结构。
     */
    public static Map<String, Object> normalizeSchemaAsMap(String rawSchema, String toolName) {
        return normalizeSchema(parseSchema(rawSchema), toolName);
    }

    /**
     * 解析 JSON 字符串，解析失败时回退到标准空对象 Schema。
     */
    private static Map<String, Object> parseSchema(String rawSchema) {
        if (StringUtils.isBlank(rawSchema) || "{}".equals(StringUtils.trim(rawSchema))) {
            return createEmptyObjectSchema();
        }

        try {
            Map<String, Object> parsed = JSON.parseObject(rawSchema, new TypeReference<LinkedHashMap<String, Object>>() {
            });
            return parsed == null ? createEmptyObjectSchema() : parsed;
        } catch (Exception e) {
            log.warn("工具 Schema JSON 解析失败，已回退为空对象 Schema: reason={}", e.getMessage());
            return createEmptyObjectSchema();
        }
    }

    /**
     * 深拷贝 Schema，避免污染调用方传入的数据。
     */
    private static Map<String, Object> deepCopy(Map<String, Object> rawSchema) {
        if (rawSchema == null || rawSchema.isEmpty()) {
            return new LinkedHashMap<>();
        }

        try {
            Map<String, Object> copied = JSON.parseObject(JSON.toJSONString(rawSchema),
                    new TypeReference<LinkedHashMap<String, Object>>() {
                    });
            return copied == null ? new LinkedHashMap<>() : copied;
        } catch (Exception e) {
            log.warn("工具 Schema 深拷贝失败，已回退为空对象 Schema: reason={}", e.getMessage());
            return new LinkedHashMap<>();
        }
    }

    /**
     * 递归修复 Schema 节点。
     */
    @SuppressWarnings("unchecked")
    private static boolean sanitizeSchemaNode(Object node, boolean root) {
        return sanitizeSchemaNode(node, root, false);
    }

    private static boolean sanitizeSchemaNode(Object node, boolean root, boolean inComposition) {
        boolean completedObjectSchema = false;
        if (node instanceof Map<?, ?> mapNode) {
            Map<String, Object> schemaMap = (Map<String, Object>) mapNode;
            schemaMap.remove("$schema");
            schemaMap.remove("additionalProperties");

            if (root && schemaMap.isEmpty()) {
                resetToEmptyObjectSchema(schemaMap);
                completedObjectSchema = true;
            } else {
                Object type = schemaMap.get("type");
                // oneOf/anyOf/allOf 分支里只有 required 的节点（如 task_stop 二选一）
                // 不是独立 object schema，不补 type/properties、也不误报不完整。
                boolean compositionBranch = inComposition && type == null
                        && !schemaMap.containsKey("properties");
                boolean objectSchema = !compositionBranch && ("object".equals(type)
                        || (type == null && (root || schemaMap.containsKey("properties") || schemaMap.containsKey("required"))));

                if (objectSchema) {
                    if (!Objects.equals("object", type)) {
                        schemaMap.put("type", "object");
                        completedObjectSchema = true;
                    }

                    Object properties = schemaMap.get("properties");
                    if (!(properties instanceof Map<?, ?>)) {
                        schemaMap.put("properties", new LinkedHashMap<String, Object>());
                        completedObjectSchema = true;
                    }

                    Object required = schemaMap.get("required");
                    if (!(required instanceof List<?>)) {
                        schemaMap.put("required", new ArrayList<String>());
                        // oneOf/anyOf/allOf 组合 schema 的必填由组合分支表达
                        // （如 task_stop 二选一），不是不完整 schema，不误报。
                        boolean composition = schemaMap.get("oneOf") instanceof List<?>
                                || schemaMap.get("anyOf") instanceof List<?>
                                || schemaMap.get("allOf") instanceof List<?>;
                        if (!composition) {
                            completedObjectSchema = true;
                        }
                    }
                }
            }

            for (Map.Entry<String, Object> entry : schemaMap.entrySet()) {
                String key = entry.getKey();
                boolean childInComposition = "oneOf".equals(key)
                        || "anyOf".equals(key) || "allOf".equals(key);
                completedObjectSchema |= sanitizeSchemaNode(entry.getValue(), false, childInComposition);
            }
            return completedObjectSchema;
        }

        if (node instanceof List<?> listNode) {
            for (Object value : listNode) {
                completedObjectSchema |= sanitizeSchemaNode(value, false, inComposition);
            }
        }
        return completedObjectSchema;
    }

    
    /**
     * 将任意 schema 规范后以<strong>稳定字节序</strong>输出（递归 key 排序），服务 prompt cache。
     */
    public static String normalizeSchemaStable(Map<String, Object> rawSchema, String toolName) {
        return toStableJson(normalizeSchema(rawSchema, toolName));
    }

    /**
     * 稳定 JSON：对象 key 字典序，数组保序。避免 tools schema 字节漂移导致 cache miss。
     */
    public static String toStableJson(Object value) {
        return JSON.toJSONString(sortDeep(value));
    }

    /**
     * 递归排序 Map key；List 保序但元素递归处理。
     */
    @SuppressWarnings("unchecked")
    public static Object sortDeep(Object node) {
        if (node instanceof Map<?, ?> mapNode) {
            Map<String, Object> sorted = new java.util.TreeMap<>();
            for (Map.Entry<?, ?> entry : mapNode.entrySet()) {
                if (entry.getKey() == null) {
                    continue;
                }
                sorted.put(String.valueOf(entry.getKey()), sortDeep(entry.getValue()));
            }
            return sorted;
        }
        if (node instanceof List<?> listNode) {
            List<Object> sortedList = new ArrayList<>(listNode.size());
            for (Object value : listNode) {
                sortedList.add(sortDeep(value));
            }
            return sortedList;
        }
        return node;
    }

/**
     * 创建标准空对象 Schema。
     */
    private static Map<String, Object> createEmptyObjectSchema() {
        Map<String, Object> schema = new LinkedHashMap<>();
        resetToEmptyObjectSchema(schema);
        return schema;
    }

    /**
     * 将当前对象重置为标准空对象 Schema。
     */
    private static void resetToEmptyObjectSchema(Map<String, Object> schema) {
        schema.clear();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<String, Object>());
        schema.put("required", new ArrayList<String>());
    }
}
