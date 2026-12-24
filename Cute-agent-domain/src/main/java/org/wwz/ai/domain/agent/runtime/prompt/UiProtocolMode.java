package org.wwz.ai.domain.agent.runtime.prompt;

import org.apache.commons.lang3.StringUtils;

/**
 * 用户可见交互界面的输出协议。单次会话只使用一种协议，不混排两套 DSL。
 */
public enum UiProtocolMode {
    NONE,
    OPENUI,
    CUTEUI;

    public static UiProtocolMode parse(String value) {
        if (StringUtils.isBlank(value)) {
            return OPENUI;
        }
        return switch (value.trim().toLowerCase().replace("-", "").replace("_", "")) {
            case "none", "off", "disabled" -> NONE;
            case "openui" -> OPENUI;
            case "cuteui" -> CUTEUI;
            default -> throw new IllegalArgumentException(
                    "未知 UI 协议: " + value + "（可选 openui / cuteui / none）");
        };
    }

    public static UiProtocolMode fromPrompt(String prompt, UiProtocolMode fallback) {
        String text = StringUtils.defaultString(prompt);
        if (text.contains(AgentPrompt.CUTEUI_PROTOCOL_MARKER)) {
            return CUTEUI;
        }
        if (text.contains(AgentPrompt.OPENUI_PROTOCOL_MARKER)) {
            return OPENUI;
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
