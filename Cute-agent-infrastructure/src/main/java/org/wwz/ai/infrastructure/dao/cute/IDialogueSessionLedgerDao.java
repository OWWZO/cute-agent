package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.ledger.entity.DialogueSession;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionUpsertRecord;
import org.wwz.ai.domain.agent.ledger.model.DialogueSessionView;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 会话主表 DAO。
 */
@Mapper
public interface IDialogueSessionLedgerDao {

    int upsertSession(DialogueSessionUpsertRecord record);

    /**
     * 原子插入会话行；命中唯一键时不做任何更新，保留既有身份列与运行计数。
     */
    int insertSessionIfAbsent(DialogueSessionUpsertRecord record);

    /**
     * run 启动时的会话主表写入：行不存在则按 run_count=1 新建，已存在则 run_count 原子 +1。
     * 不覆盖 started_at 与 finished/failed 计数，避免并发下的丢更新。
     */
    int upsertSessionOnRunStart(DialogueSessionUpsertRecord record);

    /**
     * run 结束时的会话主表写入：按终态原子累加 finished/failed 计数，不做读-改-写。
     *
     * <p>{@code latestSummaryText} 会原样写入，传 null 会清空该列。调用方应只在首次进入终态时
     * 将一个 delta 设为 1，另一个设为 0；本方法不额外校验 delta。</p>
     */
    int updateSessionRunFinish(@Param("sessionId") String sessionId,
                               @Param("status") int status,
                               @Param("latestSummaryText") String latestSummaryText,
                               @Param("finishedDelta") int finishedDelta,
                               @Param("failedDelta") int failedDelta,
                               @Param("lastActiveAt") LocalDateTime lastActiveAt);

    /**
     * 同上，但不写 {@code latest_summary_text}：摘要读取失败时的安全结算路径。
     */
    int updateSessionRunFinishKeepingSummary(@Param("sessionId") String sessionId,
                                             @Param("status") int status,
                                             @Param("finishedDelta") int finishedDelta,
                                             @Param("failedDelta") int failedDelta,
                                             @Param("lastActiveAt") LocalDateTime lastActiveAt);

    DialogueSession queryBySessionId(@Param("sessionId") String sessionId);

    /**
     * 锁定会话行，供撤销与 run 创建在事务内串行化；未命中返回 null。
     */
    String lockSessionForRewind(@Param("sessionId") String sessionId);

    DialogueSession querySessionOwnership(@Param("sessionId") String sessionId);

    DialogueSessionView querySessionView(@Param("sessionId") String sessionId);

    DialogueSessionView querySessionHistoryView(@Param("sessionId") String sessionId);

    List<DialogueSessionView> queryRecentSessions(@Param("limit") int limit);

    DialogueSessionView querySessionViewByUserId(@Param("userId") String userId,
                                                  @Param("sessionId") String sessionId);

    List<DialogueSessionView> queryRecentSessionsByUserId(@Param("userId") String userId,
                                                           @Param("limit") int limit);

    List<DialogueSessionView> searchRecentSessionsByUserId(@Param("userId") String userId,
                                                           @Param("query") String query,
                                                           @Param("limit") int limit);

    /**
     * 按 {@code last_active_at DESC, id DESC} 做 keyset 分页。
     * {@code afterId} 非空时启用游标条件；{@code afterLastActiveAt} 为空仅续查
     * {@code last_active_at IS NULL} 的记录，两者共同保证同时间戳行不重不漏。
     */
    List<DialogueSessionView> queryRecentSessionsByUserIdAfter(@Param("userId") String userId,
                                                                @Param("afterLastActiveAt") LocalDateTime afterLastActiveAt,
                                                                @Param("afterPinnedAt") LocalDateTime afterPinnedAt,
                                                                @Param("afterId") Long afterId,
                                                                @Param("limit") int limit);

    /** IM 渠道：按绑定查会话，供 owner 查看自己 bot 下的对话。 */
    List<DialogueSessionView> querySessionsByBindingId(@Param("bindingId") Long bindingId,
                                                       @Param("limit") int limit);

    /**
     * 按树根查整棵会话树：根会话自身 + 其下所有子会话。
     * <p>根会话的 {@code root_session_id} 指向自己，因此一条等值查询即可覆盖全树。</p>
     */
    List<DialogueSessionView> querySessionsByRootId(@Param("rootSessionId") String rootSessionId,
                                                    @Param("limit") int limit);

    List<DialogueSessionView> queryDirectSubagents(@Param("parentSessionId") String parentSessionId,
                                                   @Param("limit") int limit);

    List<String> queryDirectSubagentIds(@Param("parentSessionId") String parentSessionId,
                                        @Param("limit") int limit);

    List<DialogueSessionView> querySessionViewsByIds(@Param("sessionIds") List<String> sessionIds);

    List<DialogueSessionView> queryDirectSubagentPage(@Param("parentSessionId") String parentSessionId,
                                                      @Param("endedOnly") boolean endedOnly,
                                                      @Param("afterEndedAt") LocalDateTime afterEndedAt,
                                                      @Param("afterSessionId") String afterSessionId,
                                                      @Param("limit") int limit);

    int countDirectSubagents(@Param("parentSessionId") String parentSessionId,
                             @Param("endedOnly") boolean endedOnly);

    /**
     * AI 标题写回。只覆盖 {@code default/first_input}，且要求首轮 requestId 仍是当前最新 run。
     *
     * @return 受影响行数；0 表示被来源守卫或 requestId 守卫拒绝
     */
    int updateSessionGeneratedTitle(@Param("sessionId") String sessionId,
                                    @Param("requestId") String requestId,
                                    @Param("title") String title,
                                    @Param("generatedAt") LocalDateTime generatedAt);

    /** 用户重命名：写入 {@code custom}，覆盖任何来源。 */
    int updateSessionCustomTitle(@Param("sessionId") String sessionId,
                                 @Param("title") String title);

    /** 置顶/取消置顶：pinnedAt 为 null 即取消。 */
    int updateSessionPinnedAt(@Param("sessionId") String sessionId,
                              @Param("pinnedAt") LocalDateTime pinnedAt);

    /**
     * 专用查询会话 cwd_rel。刻意不进主查询列清单：迁移未执行时此查询单独失败，
     * 调用方容错回退默认 cwd，会话主查询不受影响。
     */
    String querySessionCwdRel(@Param("sessionId") String sessionId);

    /** 更新会话 cwd 指针（相对 Home 的逻辑 POSIX 路径）；不进 upsert。 */
    int updateSessionCwdRel(@Param("sessionId") String sessionId,
                            @Param("cwdRel") String cwdRel);

    /** 用户删除会话：软删（deleted=1）。 */
    int softDeleteSession(@Param("sessionId") String sessionId);

    int bumpEventSeq(@Param("sessionId") String sessionId, @Param("eventSeq") long eventSeq);

    int allocateTimelineSeq(@Param("sessionId") String sessionId, @Param("count") int count);

    long queryLastInsertId();

    /**
     * 只更新会话偏好列；{@code null} 表示「不清空已有值」。
     * <p>不用 {@code upsertSession}：那个整行覆盖 title/status/run_count，传 null 会清空。</p>
     */
    int updateSessionPreferences(@Param("sessionId") String sessionId,
                                 @Param("model") String model,
                                 @Param("thinking") Boolean thinking,
                                 @Param("thinkingEffort") String thinkingEffort,
                                 @Param("collaborationMode") String collaborationMode);

    int updateSessionRuntimeBinding(@Param("sessionId") String sessionId,
                                    @Param("mainAgentKey") String mainAgentKey,
                                    @Param("collaborationMode") String collaborationMode,
                                    @Param("promptVersion") String promptVersion,
                                    @Param("promptHash") String promptHash,
                                    @Param("promptSnapshot") String promptSnapshot);
}
