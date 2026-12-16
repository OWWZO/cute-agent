package org.wwz.ai.domain.agent.runtime.tool.contract;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;

/**
 * 入参校验用的轻量 JSON Schema 子集，关键字与 {@link ToolOutputSchemaValidator} 保持一致。
 *
 * <p>工具内部仍用 {@code ToolArgs} 宽松解析（数字写成字符串、布尔写成 {@code "true"} 也能工作），
 * 因此这里对类型做同样的可转换判定：字符串 {@code "120"} 视为整数，{@code "true"} 视为布尔。
 * 结构校验（必填 / 类型 / 枚举 / 组合）在工具执行前统一执行；取值边界（{@code minimum} /
 * {@code maxLength} / {@code minItems} 等）默认不拦，因为很多工具本来就会 clamp 或截断，
 * 提前拒绝会把原本能跑的调用挡掉。工具需要语义边界时通过 {@link ToolInputValidator} 显式声明。</p>
 */
public final class ToolInputSchemaValidator {

    public record Result(boolean valid, String error, String field) {
        public static Result ok() {
            return new Result(true, null, null);
        }

        public static Result fail(String field, String error) {
            return new Result(false, error, field);
        }
    }

    private ToolInputSchemaValidator() {
    }

    /** 完整校验：结构 + 取值边界。 */
    public static Result validate(Map<String, Object> schema, Object value) {
        return validate(schema, value, true);
    }

    /** 结构校验：忽略取值边界，供执行管线默认路径使用。 */
    public static Result validateStructure(Map<String, Object> schema, Object value) {
        return validate(schema, value, false);
    }

    static Result validate(Map<String, Object> schema, Object value, boolean enforceBounds) {
        if (schema == null || schema.isEmpty()) {
            return Result.ok();
        }
        return validateNode(schema, value, "$", enforceBounds);
    }

    private static Result validateNode(Map<String, Object> schema,
                                       Object value,
                                       String path,
                                       boolean enforceBounds) {
        if (schema == null || schema.isEmpty()) {
            return Result.ok();
        }
        // 必填字段的 null 已在父级 required 检查里拦下；可选字段显式传 null 视为未提供。
        if (value == null) {
            return Result.ok();
        }
        Result composed = validateCombinators(schema, value, path, enforceBounds);
        if (composed != null && !composed.valid()) {
            return composed;
        }
        Object type = schema.get("type");
        if (type != null && !matchesType(type, value)) {
            return Result.fail(path, path + ": expected " + type + " but was " + describe(value));
        }
        Object enumValues = schema.get("enum");
        if (enumValues instanceof List<?> allowed && !allowed.isEmpty() && !contains(allowed, value)) {
            return Result.fail(path, path + ": value " + value + " not in " + allowed);
        }
        if (value instanceof Map<?, ?> map) {
            return validateObject(schema, map, path, enforceBounds);
        }
        if (value instanceof List<?> list) {
            return validateArray(schema, list, path, enforceBounds);
        }
        if (value instanceof String text) {
            return validateString(schema, text, path, enforceBounds);
        }
        if (value instanceof Number number) {
            return validateNumber(schema, number, path, enforceBounds);
        }
        return Result.ok();
    }

    private static Result validateCombinators(Map<String, Object> schema,
                                              Object value,
                                              String path,
                                              boolean enforceBounds) {
        if (schema.get("anyOf") instanceof List<?> branches) {
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema
                        && validateNode(stringKeyed(branchSchema), value, path, enforceBounds).valid()) {
                    return Result.ok();
                }
            }
            return Result.fail(path, path + ": value does not match any allowed schema");
        }
        if (schema.get("oneOf") instanceof List<?> branches) {
            int matched = 0;
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema
                        && validateNode(stringKeyed(branchSchema), value, path, enforceBounds).valid()) {
                    matched++;
                }
            }
            if (matched == 1) {
                return Result.ok();
            }
            return Result.fail(path, matched == 0
                    ? path + ": value does not match any allowed schema"
                    : path + ": value matches multiple exclusive schemas");
        }
        if (schema.get("allOf") instanceof List<?> branches) {
            for (Object branch : branches) {
                if (branch instanceof Map<?, ?> branchSchema) {
                    Result result = validateNode(stringKeyed(branchSchema), value, path, enforceBounds);
                    if (!result.valid()) {
                        return result;
                    }
                }
            }
        }
        return Result.ok();
    }

    private static Result validateObject(Map<String, Object> schema,
                                         Map<?, ?> map,
                                         String path,
                                         boolean enforceBounds) {
        if (schema.get("required") instanceof List<?> keys) {
            for (Object key : keys) {
                String name = String.valueOf(key);
                if (map.get(name) == null) {
                    return Result.fail(path + "." + name, "missing required field '" + name + "'");
                }
            }
        }
        Map<?, ?> properties = schema.get("properties") instanceof Map<?, ?> props ? props : Map.of();
        for (Map.Entry<?, ?> entry : properties.entrySet()) {
            String key = String.valueOf(entry.getKey());
            if (!map.containsKey(key) || !(entry.getValue() instanceof Map<?, ?> childSchema)) {
                continue;
            }
            Result result = validateNode(stringKeyed(childSchema), map.get(key),
                    path + "." + key, enforceBounds);
            if (!result.valid()) {
                return result;
            }
        }
        if (Boolean.FALSE.equals(schema.get("additionalProperties"))) {
            for (Object key : map.keySet()) {
                if (key != null && !properties.containsKey(key)) {
                    return Result.fail(path + "." + key, path + ": unexpected field '" + key + "'");
                }
            }
        }
        return Result.ok();
    }

    private static Result validateArray(Map<String, Object> schema,
                                        List<?> list,
                                        String path,
                                        boolean enforceBounds) {
        if (enforceBounds) {
            Object minItems = schema.get("minItems");
            if (minItems instanceof Number min && list.size() < min.intValue()) {
                return Result.fail(path, path + ": expected at least " + min + " items but was " + list.size());
            }
            Object maxItems = schema.get("maxItems");
            if (maxItems instanceof Number max && list.size() > max.intValue()) {
                return Result.fail(path, path + ": expected at most " + max + " items but was " + list.size());
            }
        }
        if (schema.get("items") instanceof Map<?, ?> itemSchema) {
            Map<String, Object> childSchema = stringKeyed(itemSchema);
            for (int index = 0; index < list.size(); index++) {
                Result result = validateNode(childSchema, list.get(index),
                        path + "[" + index + "]", enforceBounds);
                if (!result.valid()) {
                    return result;
                }
            }
        }
        return Result.ok();
    }

    private static Result validateString(Map<String, Object> schema,
                                         String text,
                                         String path,
                                         boolean enforceBounds) {
        if (!enforceBounds) {
            return Result.ok();
        }
        Object minLength = schema.get("minLength");
        if (minLength instanceof Number min && text.length() < min.intValue()) {
            return Result.fail(path, path + ": length must be at least " + min);
        }
        Object maxLength = schema.get("maxLength");
        if (maxLength instanceof Number max && text.length() > max.intValue()) {
            return Result.fail(path, path + ": length must be at most " + max);
        }
        return Result.ok();
    }

    private static Result validateNumber(Map<String, Object> schema,
                                         Number number,
                                         String path,
                                         boolean enforceBounds) {
        if (!enforceBounds) {
            return Result.ok();
        }
        double actual = number.doubleValue();
        Object minimum = schema.get("minimum");
        if (minimum instanceof Number min && actual < min.doubleValue()) {
            return Result.fail(path, path + ": must be >= " + min);
        }
        Object maximum = schema.get("maximum");
        if (maximum instanceof Number max && actual > max.doubleValue()) {
            return Result.fail(path, path + ": must be <= " + max);
        }
        return Result.ok();
    }

    private static boolean contains(List<?> allowed, Object value) {
        if (allowed.contains(value)) {
            return true;
        }
        if (value instanceof Number number) {
            for (Object candidate : allowed) {
                if (candidate instanceof Number other
                        && new BigDecimal(number.toString()).compareTo(new BigDecimal(other.toString())) == 0) {
                    return true;
                }
            }
        }
        return false;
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
            case "boolean" -> value instanceof Boolean || isBooleanText(value);
            case "number" -> value instanceof Number || isNumericText(value);
            case "integer" -> isInteger(value) || isIntegerText(value);
            case "null" -> value == null;
            default -> true;
        };
    }

    private static boolean isBooleanText(Object value) {
        if (!(value instanceof String text)) {
            return false;
        }
        return "true".equalsIgnoreCase(text.trim()) || "false".equalsIgnoreCase(text.trim());
    }

    private static boolean isNumericText(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return false;
        }
        try {
            new BigDecimal(text.trim());
            return true;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static boolean isIntegerText(Object value) {
        if (!(value instanceof String text) || text.isBlank()) {
            return false;
        }
        try {
            new BigDecimal(text.trim()).toBigIntegerExact();
            return true;
        } catch (ArithmeticException | NumberFormatException ignored) {
            return false;
        }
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
        Map<String, Object> result = new java.util.LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : raw.entrySet()) {
            if (entry.getKey() != null) {
                result.put(String.valueOf(entry.getKey()), entry.getValue());
            }
        }
        return result;
    }
}
