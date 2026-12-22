package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * 轻量 JSON Schema 子集校验器，用于校验工具输出是否符合 {@code ToolContract.outputSchema}。
 *
 * <p>支持 type / properties / required / items / enum / additionalProperties / anyOf / oneOf / allOf。
 * 不引入外部 schema 校验依赖；未识别的关键字忽略，保证契约演进时向后兼容。</p>
 */
public final class ToolOutputSchemaValidator {

    public record Result(boolean valid, String error) {
        public static Result ok() {
            return new Result(true, null);
        }

        public static Result fail(String error) {
            return new Result(false, error);
        }
    }

    private ToolOutputSchemaValidator() {
    }

    public static Result validate(Map<String, Object> schema, Object value) {
        if (schema == null || schema.isEmpty()) {
            return Result.ok();
        }
        return validateNode(schema, value, "$", true);
    }

    private static Result validateNode(Map<String, Object> schema, Object value, String path, boolean root) {
        if (schema == null || schema.isEmpty()) {
            return Result.ok();
        }
        Result composed = validateCombinators(schema, value, path, root);
        if (composed != null && !composed.valid()) {
            return composed;
        }
        Object type = schema.get("type");
        if (type != null && !matchesType(type, value)) {
            return Result.fail(path + ": expected " + type + " but was " + describe(value));
        }
        Object enumValues = schema.get("enum");
        if (enumValues instanceof List<?> allowed && !allowed.contains(value)) {
            return Result.fail(path + ": value " + value + " not in " + allowed);
        }
        if (value instanceof Map<?, ?> map) {
            Result objectResult = validateObject(schema, map, path, root);
            if (!objectResult.valid()) {
                return objectResult;
            }
        } else if (value instanceof List<?> list) {
            Result arrayResult = validateArray(schema, list, path);
            if (!arrayResult.valid()) {
                return arrayResult;
            }
        }
        return Result.ok();
    }

    private static Result validateCombinators(Map<String, Object> schema, Object value,
                                               String path, boolean root) {
        if (schema.get("anyOf") instanceof List<?> branches) {
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema
                        && validateNode(stringKeyed(branchSchema), value, path, root).valid()) {
                    return Result.ok();
                }
            }
            return Result.fail(path + ": value does not match any allowed schema");
        }
        if (schema.get("oneOf") instanceof List<?> branches) {
            int matched = 0;
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema
                        && validateNode(stringKeyed(branchSchema), value, path, root).valid()) {
                    matched++;
                }
            }
            if (matched == 1) {
                return Result.ok();
            }
            return Result.fail(matched == 0
                    ? path + ": value does not match any allowed schema"
                    : path + ": value matches multiple exclusive schemas");
        }
        if (schema.get("allOf") instanceof List<?> branches) {
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema) {
                    Result result = validateNode(stringKeyed(branchSchema), value, path, root);
                    if (!result.valid()) {
                        return result;
                    }
                }
            }
        }
        return Result.ok();
    }

    private static Result validateObject(Map<String, Object> schema, Map<?, ?> map,
                                         String path, boolean root) {
        Object required = schema.get("required");
        if (required instanceof List<?> keys) {
            for (Object key : keys) {
                if (key != null && !map.containsKey(String.valueOf(key))) {
                    return Result.fail(path + ": missing required field '" + key + "'");
                }
            }
        }
        Object properties = schema.get("properties");
        Map<?, ?> propertySchemas = properties instanceof Map<?, ?> props ? props : Map.of();
        for (Map.Entry<?, ?> entry : propertySchemas.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!map.containsKey(key) || !(entry.getValue() instanceof Map<?, ?> childSchema)) {
                continue;
            }
            Result result = validateNode(stringKeyed(childSchema), map.get(key), path + "." + key, false);
            if (!result.valid()) {
                return result;
            }
        }
        if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
            for (Object key : map.keySet()) {
                if (root && ("tool".equals(key) || "ok".equals(key))) {
                    continue;
                }
                if (key != null && !propertySchemas.containsKey(key)) {
                    return Result.fail(path + ": unexpected field '" + key + "'");
                }
            }
        }
        return Result.ok();
    }

    private static Result validateArray(Map<String, Object> schema, List<?> list, String path) {
        Object items = schema.get("items");
        if (!(items instanceof Map<?, ?> itemSchema)) {
            return Result.ok();
        }
        Map<String, Object> childSchema = stringKeyed(itemSchema);
        for (int i = 0; i < list.size(); i++) {
            Result result = validateNode(childSchema, list.get(i), path + "[" + i + "]", false);
            if (!result.valid()) {
                return result;
            }
        }
        return Result.ok();
    }

    private static boolean matchesType(Object typeSpec, Object value) {
        if (typeSpec instanceof List<?> types) {
            for (Object type : types) {
                if (matchesType(type, value)) {
                    return true;
                }
            }
            return false;
        }
        String type = String.valueOf(typeSpec);
        return switch (type) {
            case "object" -> value instanceof Map<?, ?>;
            case "array" -> value instanceof List<?>;
            case "string" -> value instanceof String;
            case "boolean" -> value instanceof Boolean;
            case "number" -> value instanceof Number;
            case "integer" -> isInteger(value);
            case "null" -> value == null;
            default -> true;
        };
    }

    private static boolean isInteger(Object value) {
        if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long
                || value instanceof BigInteger) {
            return true;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal.stripTrailingZeros().scale() <= 0;
        }
        if (value instanceof Double || value instanceof Float) {
            double number = ((Number) value).doubleValue();
            return Double.isFinite(number) && number == Math.rint(number);
        }
        return false;
    }

    private static String describe(Object value) {
        return value == null ? "null" : value.getClass().getSimpleName();
    }

    private static Map<String, Object> stringKeyed(Map<?, ?> raw) {
        if (raw instanceof Map<?, ?> map) {
            Map<String, Object> result = new java.util.LinkedHashMap<>();
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (entry.getKey() != null) {
                    result.put(String.valueOf(entry.getKey()), entry.getValue());
                }
            }
            return result;
        }
        return Map.of();
    }
}
