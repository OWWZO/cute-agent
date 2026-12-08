package org.wwz.ai.domain.agent.memory;

import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.List;

/**
 * 跨轮工作记忆投影服务（working_memory_*）。
 * load 供下一轮 preload；写入以「每个 step 增量追加」为主链路，
 * run 结束时再调一次 append 作为幂等收口（通常为空操作）。
 * 读写按 {@code sessionId + memoryScope} 隔离；子会话已统一使用 {@link WorkingMemoryScopes#MAIN}，
 * 历史 {@code sub:{agentId}} 作用域只存在于迁移前的存量数据，仅可只读兼容，不应再作为写入 scope。
 */
public interface SessionWorkingMemoryService {

    /**
     * 加载 session 主 scope（main）内 READY 消息链（排除当前 request）。
     * <p>{@code currentRequestId} 为 {@code null} 或不在 READY 链中时，返回完整 READY 链，不做排除。</p>
     */
    default List<Message> loadReadyMessages(String sessionId, String currentRequestId) {
        return loadReadyMessages(sessionId, WorkingMemoryScopes.MAIN, currentRequestId);
    }

    /**
     * 加载指定 scope 的 READY 消息链。
     * <p>scope 取值由 {@link WorkingMemoryScopes} 约定：主链路用 {@code main}，
     * 实现写入前应调用 {@link WorkingMemoryScopes#normalize(String)} 归一空白值；
     * 未归一的自定义值会形成独立记忆分区，写入成功但主视图读不到。</p>
     * <p>返回值是调用方私有的新列表，可安全修改；空结果返回不可变空列表，不返回 {@code null}。</p>
     */
    List<Message> loadReadyMessages(String sessionId, String memoryScope, String currentRequestId);

    /**
     * 持久化本轮 delta 到主 scope。
     */
    default boolean persistTurn(String sessionId,
                                String requestId,
                                Long runId,
                                String entryAgent,
                                List<Message> turnMessages) {
        return persistTurn(sessionId, WorkingMemoryScopes.MAIN, requestId, runId, entryAgent, turnMessages);
    }

    /**
     * 持久化本轮 delta 到指定 scope（兼容入口，等价于 {@link #appendTurnMessages}）。
     * <p><b>幂等契约：</b>调用方传入的是「相对已持久化前缀的 delta」，重复调用应传空列表；
     * 空列表直接返回成功。同一段消息的精确重试由 {@code (turn_id, seq_no)} 唯一键兜底。</p>
     * <p>实现需保证同一 {@code (sessionId, memoryScope)} 的「读最大 seq + 插入」串行，
     * 否则并发追加会把两段消息算到同一段 seq 上。</p>
     * <p><b>入参所有权：</b>实现不得在调用返回后继续持有或修改 {@code turnMessages}；
     * 如需异步/延迟使用，必须自行复制。</p>
     *
     * @return true 表示本轮消息已经（或无需）落库；false 表示持久化失败，调用方不得据此标记通知已投递
     */
    boolean persistTurn(String sessionId,
                        String memoryScope,
                        String requestId,
                        Long runId,
                        String entryAgent,
                        List<Message> turnMessages);

    /**
     * 增量追加消息到当前 READY turn（工作记忆是 append-only 日志，不是终态快照）。
     *
     * <p><b>落点规则：</b>始终追加到 {@code (sessionId, memoryScope)} 下
     * {@code turn_seq} 最大的 READY turn；不存在时创建。mid-run compaction 会把旧 turn
     * 标为 INVALID 并新建 compaction turn，因此调用方不需要维护 turn 身份。</p>
     *
     * <p><b>幂等：</b>按 {@code (turn_id, seq_no)} 唯一键插入，重复写同一段消息不会产生重复行。
     * 调用方应传入「相对已持久化前缀的 delta」；失败只返回 false，不得阻断 ReAct 循环。</p>
     *
     * <p>默认实现退化为 {@link #persistTurn}，便于旧实现平滑迁移。</p>
     */
    default boolean appendTurnMessages(String sessionId,
                                       String memoryScope,
                                       String requestId,
                                       Long runId,
                                       String entryAgent,
                                       List<Message> messages) {
        return persistTurn(sessionId, memoryScope, requestId, runId, entryAgent, messages);
    }

    /**
     * 该 run 是否已经写入过任何投影行。
     * <p>停止结算据此判断是否需要从账本重放：增量写成功过就跳过，避免重复。
     * 默认返回 false（未知视为没有），对轻量实现是安全的。</p>
     */
    default boolean hasMessagesForRun(Long runId) {
        return false;
    }

    /**
     * 用压缩后的投影整体替换主 scope READY turns。
     */
    default void replaceReadyProjection(String sessionId, String compactRequestId, List<Message> compactedMessages) {
        replaceReadyProjection(sessionId, WorkingMemoryScopes.MAIN, compactRequestId, compactedMessages);
    }

    /**
     * 用压缩后的投影整体替换指定 scope 的 READY turns（旧 turns 标 INVALID）。
     * 仅服务 compaction；不改变 Execution Ledger。
     * <p>实现必须把「旧 turns 标 INVALID + 写入新投影」放在同一事务内原子完成；
     * 失败时必须抛出异常，不得吞掉错误留下半替换状态。</p>
     * <p><b>入参所有权：</b>实现不得在调用返回后继续持有或修改 {@code compactedMessages}。</p>
     */
    void replaceReadyProjection(String sessionId,
                                String memoryScope,
                                String compactRequestId,
                                List<Message> compactedMessages);
}
