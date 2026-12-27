package org.wwz.ai.domain.agent.runtime.prompt;

import org.apache.commons.lang3.StringUtils;

/**
 * 用户可见交互界面的输出协议。openui-lang DSL 已退役，只剩 cute-ui JS 通道；
 * 历史配置/会话里的 openui 一律按 CUTEUI 处理。
 */
public enum UiProtocolMode {
    NONE,
    CUTEUI;

    public static UiProtocolMode parse(String value) {
        if (StringUtils.isBlank(value)) {
            return CUTEUI;
        }
        return switch (value.trim().toLowerCase().replace("-", "").replace("_", "")) {
            case "none", "off", "disabled" -> NONE;
            case "openui" -> CUTEUI;
            case "cuteui" -> CUTEUI;
            default -> throw new IllegalArgumentException(
                    "未知 UI 协议: " + value + "（可选 cuteui / none，openui 已退役并按 cuteui 处理）");
        };
    }

    public static UiProtocolMode fromPrompt(String prompt, UiProtocolMode fallback) {
        String text = StringUtils.defaultString(prompt);
        if (text.contains(AgentPrompt.CUTEUI_PROTOCOL_MARKER)) {
            return CUTEUI;
        }
        if (text.contains(AgentPrompt.OPENUI_PROTOCOL_MARKER)) {
            return CUTEUI;
        }
        return fallback;
    }

    public static boolean protocolChanged(String prompt, UiProtocolMode configured) {
        if (configured == NONE) {
            return false;
        }
        UiProtocolMode existing = fromPrompt(prompt, NONE);
        return existing != NONE && existing != configured;
    }
}
