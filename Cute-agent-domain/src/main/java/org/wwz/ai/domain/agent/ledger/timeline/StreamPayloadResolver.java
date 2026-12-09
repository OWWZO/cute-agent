package org.wwz.ai.domain.agent.ledger.timeline;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.apache.commons.lang3.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 实时/回放流事件的唯一 payload 解析入口。
 *
 * <p>历史数据与实时链路都可能携带多层 {@code resultMap} 信封；业务身份可能落在任意
 * 一层。这里把整条链按“外层 → 内层”收集成稳定层级，并提供一个深度优先的扁平视图。
 * 行投影与前端行映射只允许从这里取工具/子 Agent 身份，不允许再各写一套猜深度逻辑。</p>
 *
 * <p>{@code resultMap} 只作为旧信封兼容格式存在，不是新的业务协议。</p>
 */
public final class StreamPayloadResolver {

    private static final int MAX_DEPTH = 8;
    private static final String RESULT_MAP = "resultMap";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private StreamPayloadResolver() {
    }

    public record Resolved(List<Map<String, Object>> layers,
                           Map<String, Object> flattened) {

        /**
         * 取第一个非空文本。深层比外层更具体，因此从最内层向外查。
         */
        public String text(String... keys) {
            for (int index = layers.size() - 1; index >= 0; index--) {
                Map<String, Object> layer = layers.get(index);
                for (String key : keys) {
                    Object value = layer.get(key);
                    if (value != null && StringUtils.isNotBlank(String.valueOf(value))) {
                        return String.valueOf(value);
                    }
                }
            }
            return null;
        }

        /**
         * 取第一个非 null 值，语义与 {@link #text(String...)} 一致。
         */
        public Object value(String... keys) {
            for (int index = layers.size() - 1; index >= 0; index--) {
                Map<String, Object> layer = layers.get(index);
                for (String key : keys) {
                    Object value = layer.get(key);
                    if (value != null) {
                        return value;
                    }
                }
            }
            return null;
        }

        public boolean booleanValue(String key) {
            Object value = value(key);
            return Boolean.TRUE.equals(value)
                    || (value != null && "true".equalsIgnoreCase(String.valueOf(value)));
        }

        /**
         * 与旧 {@code resolveLogicalType} 保持一致的卡片类型：
         * 外层 {@code task} 只是传输包装，第一层非 {@code task} 的 messageType 才是业务类型。
         */
        public String logicalType() {
            String outer = textAt(layers.isEmpty() ? Map.of() : layers.get(0), "messageType");
            if (StringUtils.isNotBlank(outer) && !"task".equals(outer)) {
                return outer;
            }
            for (int index = 1; index < layers.size(); index++) {
                String type = textAt(layers.get(index), "messageType");
                if (StringUtils.isNotBlank(type) && !"task".equals(type)) {
                    return type;
                }
            }
            return StringUtils.defaultIfBlank(outer, "unknown");
        }
    }

    /**
     * 解析一个事件信封。{@code eventData} 可以是单层类型化事件，也可以是旧的多层
     * {@code resultMap}；返回值对两者形状一致。
     */
    public static Resolved resolve(Map<String, Object> eventData) {
        List<Map<String, Object>> layers = layers(eventData);
        Map<String, Object> flattened = new LinkedHashMap<>();
        // 从外层向内层写入，让更具体的层覆盖包装层的同名字段。
        for (int index = 0; index < layers.size(); index++) {
            flattened.putAll(layers.get(index));
        }
        return new Resolved(List.copyOf(layers), flattened);
    }

    /**
     * 合并 {@code resultMap} 信封链（不包含 {@code toolResult} 视图）的扁平载荷。
     *
     * <p>专用卡（deep_search / browser / session_tasks）的阶段事实只存在于信封链里：
     * 外层 {@code messageType} 是卡片类型，内层才是阶段类型（search / report / extend）。
     * 这里从外层向内层覆盖，并去掉 {@code resultMap} 键，保证返回值本身就是一张
     * 自包含的 stage，前端不需要再下钻。</p>
     */
    public static Map<String, Object> stage(Map<String, Object> eventData) {
        Map<String, Object> merged = new LinkedHashMap<>();
        Map<String, Object> current = eventData;
        int depth = 0;
        while (current != null && !current.isEmpty() && depth < MAX_DEPTH) {
            merged.putAll(copy(current));
            Object next = current.get(RESULT_MAP);
            current = next instanceof Map<?, ?> map ? copy(map) : null;
            depth++;
        }
        merged.remove(RESULT_MAP);
        return merged;
    }

    /**
     * 收集 {@code resultMap} 链以及每层的 {@code toolResult} 视图。
     * 顺序固定为外层 → 内层；工具结果紧跟在承载它的那一层之后。
     */
    public static List<Map<String, Object>> layers(Map<String, Object> eventData) {
        List<Map<String, Object>> layers = new ArrayList<>();
        Map<String, Object> current = eventData;
        int depth = 0;
        while (current != null && !current.isEmpty() && depth < MAX_DEPTH) {
            Map<String, Object> layer = copy(current);
            layers.add(layer);
            Object toolResult = current.get("toolResult");
            Map<String, Object> toolLayer = toolLayer(toolResult);
            if (toolLayer != null) {
                layers.add(toolLayer);
            }
            Object next = current.get(RESULT_MAP);
            current = next instanceof Map<?, ?> map ? copy(map) : null;
            depth++;
        }
        return layers;
    }

    /**
     * 实时链路偶尔还会把 typed payload 直接塞进 {@code toolResult}。
     * 解析入口必须把它归一成 Map，否则工具名/参数在行投影里全部读不到。
     */
    private static Map<String, Object> toolLayer(Object raw) {
        if (raw instanceof Map<?, ?> map) {
            return map.isEmpty() ? null : copy(map);
        }
        if (raw == null
                || raw instanceof CharSequence
                || raw instanceof Number
                || raw instanceof Boolean
                || raw instanceof Enum<?>) {
            return null;
        }
        try {
            Map<String, Object> converted = OBJECT_MAPPER.convertValue(
                    raw, new TypeReference<Map<String, Object>>() {
                    });
            return converted == null || converted.isEmpty() ? null : converted;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static String textAt(Map<String, Object> layer, String key) {
        Object value = layer == null ? null : layer.get(key);
        return value == null ? null : String.valueOf(value);
    }

    private static Map<String, Object> copy(Map<?, ?> raw) {
        Map<String, Object> copy = new LinkedHashMap<>();
        raw.forEach((key, value) -> {
            if (key != null) {
                copy.put(String.valueOf(key), value);
            }
        });
        return copy;
    }
}
