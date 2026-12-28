package org.wwz.ai.application.agent.conversation;

/**
 * 会话流投递档位，随订阅传入（SSE {@code delivery} 参数）。
 *
 * <ul>
 *   <li>{@link #CONTINUOUS}：全流下发，会话级合并窗 30ms；</li>
 *   <li>{@link #REPLAYABLE}：弱网档，只流正文 appendText，工具/推理等
 *       行只给状态级更新，被过滤的流式内容由终态 upsert 整行收口；
 *       订阅端再攒约 120ms 窗，叠加会话合并窗总延迟约 150ms。</li>
 * </ul>
 *
 * <p>两档共用同一序号空间与增量日志；replayable 过滤掉的序号由
 * 下一帧的 {@code (fromSeq, toSeq]} 区间覆盖，终态逐行一致。</p>
 */
public enum ConversationDelivery {

    CONTINUOUS("continuous", 0L),
    REPLAYABLE("replayable", 120L);

    private final String wireValue;
    private final long sinkFlushMillis;

    ConversationDelivery(String wireValue, long sinkFlushMillis) {
        this.wireValue = wireValue;
        this.sinkFlushMillis = sinkFlushMillis;
    }

    public String wireValue() {
        return wireValue;
    }

    /** 订阅端额外合并窗（毫秒），continuous 为 0（只用会话级合并窗）。 */
    public long sinkFlushMillis() {
        return sinkFlushMillis;
    }

    /** 缺省与未知值都回落 continuous，兼容旧前端。 */
    public static ConversationDelivery parse(String value) {
        if (value != null) {
            for (ConversationDelivery delivery : values()) {
                if (delivery.wireValue.equalsIgnoreCase(value.trim())) {
                    return delivery;
                }
            }
        }
        return CONTINUOUS;
    }
}
