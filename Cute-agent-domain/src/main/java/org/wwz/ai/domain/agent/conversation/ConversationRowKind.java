package org.wwz.ai.domain.agent.conversation;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

/**
 * 会话展示行类型（wire v1 冻结 10 种）。
 *
 * <p>该枚举只描述“这一行画什么”，不承载业务真相。业务事实仍在 Execution Ledger；
 * 行是可丢弃、可重建的派生结果。</p>
 *
 * <p>未知取值必须降级为 {@link #SYSTEM_NOTICE}，不允许让客户端因为一个未来的
 * 新类型整条会话解析失败。</p>
 */
public enum ConversationRowKind {

    TURN_HEADER("turnHeader"),
    USER_INPUT("userInput"),
    ASSISTANT_TEXT("assistantText"),
    REASONING("reasoning"),
    TOOL_CALL("toolCall"),
    ARTIFACT("artifact"),
    PLAN("plan"),
    HITL("hitl"),
    SUBAGENT("subagent"),
    SYSTEM_NOTICE("systemNotice");

    private final String wireValue;

    ConversationRowKind(String wireValue) {
        this.wireValue = wireValue;
    }

    @JsonValue
    public String wireValue() {
        return wireValue;
    }

    /**
     * 解析 wire 值；未知或空值降级为 {@link #SYSTEM_NOTICE}。
     */
    @JsonCreator
    public static ConversationRowKind fromWire(String value) {
        if (value == null || value.isBlank()) {
            return SYSTEM_NOTICE;
        }
        for (ConversationRowKind kind : values()) {
            if (kind.wireValue.equals(value)) {
                return kind;
            }
        }
        return SYSTEM_NOTICE;
    }
}
