package org.wwz.ai.application.agent.conversation;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.wwz.ai.domain.agent.conversation.ConversationRow;
import org.wwz.ai.domain.agent.conversation.ConversationRowStatus;

import java.util.List;

/**
 * 一次会话投影快照。
 *
 * <p>客户端收到快照必须整体替换本地行集合，不允许与已有行合并。</p>
 *
 * <p>{@code state} 是服务端从同一份行集合归约出的会话级状态（控制态、
 * 待确认、子 Agent、计划、队列壳），客户端刷新时一次恢复，不再靠旧链路补。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ConversationSnapshot {

    private String sessionId;

    /** 投影纪元；进程重启或投影重建后变化，客户端据此决定是否重新取快照。 */
    private String logEpoch;

    /** 本快照覆盖到的连续水位。 */
    private long seq;

    /** 已提交事实的最大序号。 */
    private long watermark;

    private ConversationRowStatus status;

    /**
     * 会话级完整状态；与 {@code rows} 来自同一份投影，不会出现
     * “行还在等确认、state 却说空闲”的漂移。
     */
    private ConversationSessionState state;

    private List<ConversationRow> rows;

    /** 是否还有更早的行（由“是否还有更早 run”判断，不按行数判断）。 */
    private boolean hasOlder;

    /**
     * 继续向前翻页的 run 游标（{@code create_time + id} 的 opaque 编码）。
     *
     * <p>只有 {@code hasOlder=true} 时才有值；客户端拿它请求更早一页，
     * 不能把更早页当成普通快照整体替换。</p>
     */
    private String oldestCursor;

    private String latestRequestId;

    /**
     * timeline 事件水位（runtime_events.event_seq，spec 034 第 5 批）。
     * wire 键 eventSeq 与其余快照字段同为 camelCase；客户端断线
     * 重连时以 last_event_seq 参数声明，增量续传仍以 logEpoch+seq
     * 为准，两者是不同序号空间。
     */
    private long eventSeq;
}
