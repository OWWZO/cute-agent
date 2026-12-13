package org.wwz.ai.domain.agent.runtime.inbox;

import java.util.Collection;
import java.util.List;

/**
 * 会话 Inbox 持久化端口。数据库是唯一事实源；内存队列只允许作为唤醒提示。
 */
public interface SessionInboxPort {

    /**
     * 幂等入队；同一 session + idempotencyKey 只保留一条。
     * 非法枚举、空必填字段或超出列长度的消息返回 {@code null}。
     */
    SessionInboxItem offer(SessionInboxItem item);

    /**
     * 原子认领一批待投递消息。用户消息固定排在后台通知之前。
     */
    List<SessionInboxItem> claimPending(String sessionId, String runId, String kind, int limit);

    /**
     * 消息随工作记忆成功落库后 ACK。
     */
    int ackDelivered(String sessionId, Collection<Long> itemIds, String runId);

    /**
     * Run 未成功收口时释放本次认领，避免消息一直停在 CLAIMED。
     */
    int releaseClaims(String sessionId, String runId);

    /** 按 id 释放本次 run 尚未投递的 claim；已经 ACK 的行不会回到 PENDING。 */
    int releaseClaims(String sessionId, String runId, Collection<Long> itemIds);

    /**
     * Run 失败/未成功收口时按重试预算释放 claim。
     *
     * <p>未超过上限回到带退避的 PENDING；超过上限进入 FAILED，不再自动唤醒。</p>
     */
    int releaseClaimsForRetry(String sessionId,
                              String runId,
                              Collection<Long> itemIds,
                              String errorCode,
                              String errorMsg);

    /** 用户 Stop 时释放 claim 并冻结为 HELD，不能回到 PENDING 自动开新 run。 */
    int releaseClaimsForStop(String sessionId,
                             String runId,
                             Collection<Long> itemIds);

    /** 用户显式重试一条 FAILED 消息；成功返回 true。 */
    boolean retryFailed(String sessionId, long itemId);

    /**
     * 查询是否还有可投递消息（到期 PENDING 或租约过期的 CLAIMED）。
     * 有效 CLAIMED 即使属于其他 run 也不算可投递。
     */
    boolean hasDeliverableKindExceptRun(String sessionId, String kind, String runId);

    /**
     * 按入队顺序读取“待处理消息”展示队列。
     *
     * <p>只包含尚未被当前 run 接管的 PENDING / HELD / FAILED；CLAIMED 已进入
     * 执行中的 run，不再展示，避免指导消息被消费后仍长期停留在输入框上方。</p>
     */
    List<SessionInboxItem> listOutstandingUserMessages(String sessionId, int limit);

    /** 按会话 + 主键读取一条消息，用于取消结果判定。 */
    SessionInboxItem findItem(String sessionId, long itemId);

    /**
     * 取消尚未投递的用户消息；只允许 PENDING / HELD / FAILED。
     *
     * @return 是否真正从待投递状态变为 CANCELLED
     */
    boolean cancelPending(String sessionId, long itemId);

    /** 已取消的用户消息数量，仅用于诊断。 */
    int countCancelledUserMessages(String sessionId);

    /**
     * 用户 Stop 后冻结用户消息，不自动开新 Run。
     */
    int holdPendingUserMessages(String sessionId);

    /**
     * 用户显式确认后释放 HELD 消息；key 为空时释放该会话全部 HELD 用户消息。
     * 释放时清零尝试次数与退避，让用户动作获得一份新的投递预算。
     */
    int releaseHeldUserMessages(String sessionId, String idempotencyKey);

    boolean hasOutstanding(String sessionId);

    boolean hasDeliverableKind(String sessionId, String kind);

    boolean hasHeldUserMessage(String sessionId);

    /**
     * 最早一条可投递/待重试消息的时间；0 表示没有待投递消息。
     * 已到期返回当前时间，未来重试返回未来的 epoch ms。
     */
    long nextDeliverableAtMs(String sessionId, String kind);

    /**
     * 唤醒轮控制帧用于展示首条待投递用户输入。
     */
    String peekFirstDeliverableUserText(String sessionId);
}
