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
 * <p>新协议只接受扁平事件：业务身份直接位于事件顶层，专用卡阶段位于显式
 * {@code stage}。这里不再解析任何 {@code resultMap} 信封；旧账本兼容已移除。</p>
 */
public final class StreamPayloadResolver {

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

    /** 取专用卡阶段载荷：显式 {@code stage} 优先，否则用事件自身字段。 */
    public static Map<String, Object> stage(Map<String, Object> eventData) {
        if (eventData == null || eventData.isEmpty()) {
            return new LinkedHashMap<>();
        }
        Object explicit = eventData.get("stage");
        if (explicit instanceof Map<?, ?> stageMap) {
            Map<String, Object> merged = new LinkedHashMap<>(copy(stageMap));
            // 外层身份字段补进 stage，但不能覆盖阶段内更具体的同名字段。
            eventData.forEach((key, value) -> {
                if (!"stage".equals(key)) {
                    merged.putIfAbsent(key, value);
                }
            });
            return merged;
        }
        Map<String, Object> merged = copy(eventData);
        merged.remove("toolResult");
        return merged;
    }

    /** 事件自身与其 {@code toolResult} 视图，两层固定顺序。 */
    public static List<Map<String, Object>> layers(Map<String, Object> eventData) {
        List<Map<String, Object>> layers = new ArrayList<>();
        if (eventData == null || eventData.isEmpty()) {
            return layers;
        }
        layers.add(copy(eventData));
        Map<String, Object> toolLayer = toolLayer(eventData.get("toolResult"));
        if (toolLayer != null) {
            layers.add(toolLayer);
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
