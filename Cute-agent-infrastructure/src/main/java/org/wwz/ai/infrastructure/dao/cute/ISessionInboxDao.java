package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.infrastructure.dao.cute.po.SessionInboxPO;

import java.util.Collection;
import java.util.List;

@Mapper
public interface ISessionInboxDao {

    int insertIfAbsent(SessionInboxPO row);

    SessionInboxPO selectByKey(@Param("sessionId") String sessionId,
                               @Param("idempotencyKey") String idempotencyKey);

    List<SessionInboxPO> selectClaimableForUpdate(@Param("sessionId") String sessionId,
                                                  @Param("kind") String kind,
                                                  @Param("runId") String runId,
                                                  @Param("nowMs") long nowMs,
                                                  @Param("maxAttempts") int maxAttempts,
                                                  @Param("limit") int limit);

    int markClaimed(@Param("ids") Collection<Long> ids,
                    @Param("runId") String runId,
                    @Param("leaseUntilMs") long leaseUntilMs,
                    @Param("nowMs") long nowMs,
                    @Param("maxAttempts") int maxAttempts);

    List<SessionInboxPO> selectClaimedByRun(@Param("sessionId") String sessionId,
                                            @Param("runId") String runId,
                                            @Param("ids") Collection<Long> ids,
                                            @Param("limit") int limit);

    int releaseClaimForRetry(@Param("id") Long id,
                             @Param("sessionId") String sessionId,
                             @Param("runId") String runId,
                             @Param("state") String state,
                             @Param("nextAttemptAtMs") Long nextAttemptAtMs,
                             @Param("errorCode") String errorCode,
                             @Param("errorMsg") String errorMsg);

    int releaseClaimForStop(@Param("id") Long id,
                            @Param("sessionId") String sessionId,
                            @Param("runId") String runId);

    int retryFailed(@Param("sessionId") String sessionId,
                    @Param("itemId") long itemId);

    int ackDelivered(@Param("ids") Collection<Long> ids,
                     @Param("runId") String runId,
                     @Param("deliveredAtMs") long deliveredAtMs);

    int releaseClaims(@Param("sessionId") String sessionId,
                      @Param("runId") String runId);

    int releaseClaimsByIds(@Param("ids") Collection<Long> ids,
                           @Param("sessionId") String sessionId,
                           @Param("runId") String runId);

    int holdPendingUserMessages(@Param("sessionId") String sessionId);

    int releaseHeldUserMessages(@Param("sessionId") String sessionId,
                                @Param("idempotencyKey") String idempotencyKey);

    int countOutstanding(@Param("sessionId") String sessionId);

    int countDeliverableKind(@Param("sessionId") String sessionId,
                             @Param("kind") String kind,
                             @Param("nowMs") long nowMs,
                             @Param("maxAttempts") int maxAttempts);

    int countDeliverableKindExceptRun(@Param("sessionId") String sessionId,
                                      @Param("kind") String kind,
                                      @Param("runId") String runId,
                                      @Param("nowMs") long nowMs,
                                      @Param("maxAttempts") int maxAttempts);

    Long selectNextDeliverableAtMs(@Param("sessionId") String sessionId,
                                   @Param("kind") String kind,
                                   @Param("nowMs") long nowMs,
                                   @Param("maxAttempts") int maxAttempts);

    int failExhausted(@Param("sessionId") String sessionId,
                      @Param("kind") String kind,
                      @Param("maxAttempts") int maxAttempts,
                      @Param("nowMs") long nowMs);

    int countHeldUserMessages(@Param("sessionId") String sessionId);

    SessionInboxPO selectFirstDeliverableUser(@Param("sessionId") String sessionId,
                                              @Param("nowMs") long nowMs,
                                              @Param("maxAttempts") int maxAttempts);

    List<SessionInboxPO> selectOutstandingUserMessages(@Param("sessionId") String sessionId,
                                                       @Param("limit") int limit);

    SessionInboxPO selectByIdAndSession(@Param("sessionId") String sessionId,
                                        @Param("itemId") long itemId);

    int cancelPending(@Param("sessionId") String sessionId,
                      @Param("itemId") long itemId);

    int countCancelledUserMessages(@Param("sessionId") String sessionId);
}
