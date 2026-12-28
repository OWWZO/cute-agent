package org.wwz.ai.application.agent.conversation;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.ConversationRow;

/**
 * 会话投影 SSE 帧（wire v1）。
 *
 * <p>{@code payload} 按 {@code frameType} 决定类型：{@code snapshot} 是
 * {@link ConversationSnapshot}，{@code delta} 是 {@link ConversationDelta}。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationFrame {

    public static final String FRAME_HELLO = "hello";
    public static final String FRAME_SNAPSHOT = "snapshot";
    public static final String FRAME_DELTA = "delta";
    public static final String FRAME_HEARTBEAT = "heartbeat";
    public static final String FRAME_NOTICE = "notice";
    public static final String FRAME_ERROR = "error";

    public static final String TOPIC_CONVERSATION = "conversation";

    private String protocolVersion;

    private String frameType;

    private String topic;

    private String sessionId;

    private String logEpoch;

    private long seq;

    /**
     * 增量帧覆盖的序号区间 {@code (fromSeq, toSeq]}；单条增量恒有
     * {@code fromSeq = seq - 1}、{@code toSeq = seq}。非增量帧不下发，
     * 旧客户端忽略未知字段，仍只看 {@code seq}。
     */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long fromSeq;

    @JsonInclude(JsonInclude.Include.NON_NULL)
    private Long toSeq;

    private String sentAt;

    private ConversationFramePayload payload;

    public static ConversationFrame heartbeat(String sessionId, String logEpoch, long seq) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(FRAME_HEARTBEAT)
                .topic(TOPIC_CONVERSATION)
                .sessionId(sessionId)
                .logEpoch(logEpoch)
                .seq(seq)
                .sentAt(java.time.Instant.now().toString())
                .payload(null)
                .build();
    }

    /**
     * 轻量通知帧：只承载“前端需要立即反应、但无法表达成一行”的事件。
     *
     * <p>{@code seq} 使用投影当前水位，<b>不推进</b>增量序号。增量契约是
     * {@code delta.seq == 本地 seq + 1}，通知帧如果占用序号会让客户端误判跳号并重连。</p>
     */
    public static ConversationFrame notice(String sessionId,
                                           String logEpoch,
                                           long seq,
                                           ConversationFramePayload.Notice payload) {
        return ConversationFrame.builder()
                .protocolVersion(ConversationRow.PROTOCOL_VERSION)
                .frameType(FRAME_NOTICE)
                .topic(TOPIC_CONVERSATION)
                .sessionId(sessionId)
                .logEpoch(logEpoch)
                .seq(seq)
                .sentAt(java.time.Instant.now().toString())
                .payload(payload)
                .build();
    }
}
