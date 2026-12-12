package org.wwz.ai.application.agent.conversation;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Map;

/**
 * 会话投影帧的业务载荷。
 *
 * <p>帧类型决定载荷类型，不再用 {@code Object} + 注释表达：
 * {@code hello} 是连接信息，{@code snapshot} / {@code delta} 是投影裁决结果，
 * {@code notice} 是只触发副作用、不占增量序号的轻量通知。</p>
 *
 * <p>{@link JsonValue} 只负责“载荷直接就是业务对象”，不额外包一层
 * {@code {"snapshot": …}}；wire JSON 与 2.0 协议保持一致。</p>
 */
public sealed interface ConversationFramePayload {

    record Hello(String connectionId, long heartbeatMillis)
            implements ConversationFramePayload {
    }

    record Snapshot(ConversationSnapshot snapshot) implements ConversationFramePayload {
        @JsonValue
        @Override
        public ConversationSnapshot snapshot() {
            return snapshot;
        }
    }

    record Delta(ConversationDelta delta) implements ConversationFramePayload {
        @JsonValue
        @Override
        public ConversationDelta delta() {
            return delta;
        }
    }

    record Notice(Map<String, Object> notice) implements ConversationFramePayload {
        @JsonValue
        @Override
        public Map<String, Object> notice() {
            return notice;
        }
    }

    record Error(String message, String code) implements ConversationFramePayload {
    }
}
