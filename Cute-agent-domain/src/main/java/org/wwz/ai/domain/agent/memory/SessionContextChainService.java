package org.wwz.ai.domain.agent.memory;

import org.wwz.ai.domain.agent.runtime.dto.Message;

import java.util.List;

/**
 * 上下文链服务（spec 034 第 2 批）：agent_context_items 有序引用清单 +
 * runtime_messages 正文 + agent_compactions 检查点，是跨轮装配的唯一真相源。
 * 隔离键是会话对应的 agent 身份，不再有 memory scope 分区；子会话按自己的
 * sessionId/agentId 独立成链。
 */
public interface SessionContextChainService {

    /**
     * 装配可见上下文：active compaction 的 head（replaced 范围之前）+
     * 摘要 + tail（first_kept_seq 起），无检查点时为全链。
     * 排除 {@code currentRequestId} 已落库的行（本轮消息由内存链携带，避免重复）；
     * 该 request 不在链中时不做排除。空结果返回不可变空列表，不返回 null。
     */
    List<Message> loadReadyMessages(String sessionId, String currentRequestId);

    /** 持久化本轮 delta（等价于 {@link #appendTurnMessages}）。 */
    default boolean persistTurn(String sessionId,
                                String requestId,
                                Long runId,
                                String entryAgent,
                                List<Message> turnMessages) {
        return appendTurnMessages(sessionId, requestId, runId, entryAgent, turnMessages);
    }

    /**
     * 增量追加消息到上下文链尾（append-only）。
     * 调用方传入相对已持久化前缀的 delta；空列表直接成功。
     * 实现保证同一 agent 的 seq 分配串行（runtime_state 行锁）。
     *
     * @return true 表示已（或无需）落库；false 表示失败，调用方不得据此标记通知已投递
     */
    boolean appendTurnMessages(String sessionId,
                               String requestId,
                               Long runId,
                               String entryAgent,
                               List<Message> messages);

    /**
     * 终态结算置位最终回复：本轮最后一条可见 assistant 消息
     * is_final=1 / message_kind='final'（与搜索 final_reply 同口径），
     * 蒸馏据此取结论。幂等；正文精确匹配优先，无匹配回退本轮最后一条。
     */
    default void markFinalReply(String sessionId, String requestId, String finalText) {
    }

    /** 该 run 是否已写入过任何上下文行；停止结算据此决定是否从账本重放。 */
    default boolean hasMessagesForRun(Long runId) {
        return false;
    }

    /**
     * 压缩检查点落库：只记摘要与被替代 seq 范围，不复制 head/tail 正文，
     * microcompact 改写落对应条目的 variant_json。失败抛异常，调用方按原状态继续。
     *
     * @param original 压缩前消息链（装配视图 + 本轮未落库后缀）
     * @param result   压缩后消息链
     * @return compactRequestId（检查点幂等键）；无结构变化时返回 null
     */
    String applyCompaction(String sessionId,
                           String triggerRequestId,
                           String compactRequestId,
                           List<Message> original,
                           List<Message> result,
                           String strategy,
                           int tokensBefore,
                           int tokensAfter,
                           int thresholdTokens,
                           String modelName,
                           String errorMessage);

    /** 压缩失败审计：写 failed 检查点行，不动 active 指针，原状态继续。 */
    default void recordCompactionFailure(String sessionId,
                                         String triggerRequestId,
                                         String strategy,
                                         int tokensBefore,
                                         int thresholdTokens,
                                         String errorMessage) {
    }

    /** 恢复投影快照（bootstrap 秒开用）；无投影返回 null。 */
    /** 重刷恢复投影（派生重试任务入口）；失败抛异常由重试/死信收口。 */
    default void refreshResumeProjection(String sessionId) {
    }

    default ContextResumeProjection loadResumeProjection(String sessionId) {
        return null;
    }

    record ContextResumeProjection(long currentContextSeq,
                                   String activeCompactionId,
                                   long lastEventSeq) {
    }
}
