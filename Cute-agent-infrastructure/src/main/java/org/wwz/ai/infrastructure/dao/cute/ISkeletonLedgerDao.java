package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/**
 * spec 034 第 1 批骨架 DAO：agent_agents / sessions 身份同步与
 * runtime_requests / runtime_messages / runtime_events / agent_context_items /
 * agent_runtime_state / runtime_outbox 写入。owner 条件写死在 mapper SQL。
 */
@Mapper
public interface ISkeletonLedgerDao {

    /** 按 session 查 agent_id，无则 null。 */
    String queryAgentIdBySessionId(@Param("sessionId") String sessionId);

    /** 建 agent 身份行并回填 sessions.root_agent_id（仓储层同事务调用）。 */
    int insertAgent(@Param("agentId") String agentId,
                    @Param("ownerUserId") String ownerUserId,
                    @Param("sessionId") String sessionId,
                    @Param("rootSessionId") String rootSessionId,
                    @Param("kind") String kind,
                    @Param("parentSessionId") String parentSessionId,
                    @Param("agentType") String agentType,
                    @Param("mainAgentKey") String mainAgentKey,
                    @Param("modelName") String modelName,
                    @Param("thinking") Boolean thinking,
                    @Param("thinkingEffort") String thinkingEffort,
                    @Param("collaborationMode") String collaborationMode,
                    @Param("promptVersion") String promptVersion,
                    @Param("promptHash") String promptHash,
                    @Param("promptSnapshot") String promptSnapshot,
                    @Param("status") String status);

    /** 同步 agent 可变字段（偏好 COALESCE 新优先、prompt 首写冻结、状态覆盖）。 */
    int syncAgent(@Param("sessionId") String sessionId,
                  @Param("ownerUserId") String ownerUserId,
                  @Param("agentType") String agentType,
                  @Param("mainAgentKey") String mainAgentKey,
                  @Param("modelName") String modelName,
                  @Param("thinking") Boolean thinking,
                  @Param("thinkingEffort") String thinkingEffort,
                  @Param("collaborationMode") String collaborationMode,
                  @Param("promptVersion") String promptVersion,
                  @Param("promptHash") String promptHash,
                  @Param("promptSnapshot") String promptSnapshot,
                  @Param("status") String status);

    int bindSessionRootAgent(@Param("sessionId") String sessionId, @Param("agentId") String agentId);

    int updateAgentStatus(@Param("sessionId") String sessionId, @Param("status") String status);

    int insertRuntimeStateIfAbsent(@Param("agentId") String agentId, @Param("ownerUserId") String ownerUserId);

    /** 锁定 runtime_state 行并返回当前 context seq（同事务分配 seq）。 */
    Long lockCurrentContextSeq(@Param("agentId") String agentId);

    int advanceRuntimeState(@Param("agentId") String agentId,
                            @Param("currentContextSeq") long currentContextSeq,
                            @Param("lastEventSeq") long lastEventSeq,
                            @Param("latestUserMessageId") String latestUserMessageId);

    int insertRequest(@Param("requestId") String requestId,
                      @Param("ownerUserId") String ownerUserId,
                      @Param("sessionId") String sessionId,
                      @Param("agentId") String agentId,
                      @Param("requestOrigin") String requestOrigin);

    int insertMessage(@Param("messageId") String messageId,
                      @Param("ownerUserId") String ownerUserId,
                      @Param("sessionId") String sessionId,
                      @Param("agentId") String agentId,
                      @Param("requestId") String requestId,
                      @Param("runId") String runId,
                      @Param("role") String role,
                      @Param("messageKind") String messageKind,
                      @Param("bodyText") String bodyText,
                      @Param("isFinal") int isFinal);

    int insertEvent(@Param("eventId") String eventId,
                    @Param("ownerUserId") String ownerUserId,
                    @Param("eventKind") String eventKind,
                    @Param("eventName") String eventName,
                    @Param("sessionId") String sessionId,
                    @Param("agentId") String agentId,
                    @Param("requestId") String requestId,
                    @Param("messageId") String messageId,
                    @Param("source") String source,
                    @Param("role") String role,
                    @Param("idempotencyKey") String idempotencyKey,
                    @Param("payloadJson") String payloadJson);

    long queryLastInsertId();

    int insertContextItem(@Param("contextItemId") String contextItemId,
                          @Param("ownerUserId") String ownerUserId,
                          @Param("sessionId") String sessionId,
                          @Param("agentId") String agentId,
                          @Param("seq") long seq,
                          @Param("itemKind") String itemKind,
                          @Param("requestId") String requestId,
                          @Param("runId") String runId,
                          @Param("eventSeq") Long eventSeq,
                          @Param("messageId") String messageId,
                          @Param("toolCallId") String toolCallId,
                          @Param("role") String role,
                          @Param("toolName") String toolName,
                          @Param("success") Boolean success);

    int insertOutbox(@Param("outboxId") String outboxId,
                     @Param("ownerUserId") String ownerUserId,
                     @Param("eventSeq") long eventSeq,
                     @Param("projectionKind") String projectionKind);

    /** 跨 owner 查询必须返回空：按 owner 查 agent（攻击用例）。 */
    String queryAgentIdByOwnerAndSession(@Param("ownerUserId") String ownerUserId,
                                         @Param("sessionId") String sessionId);
}
