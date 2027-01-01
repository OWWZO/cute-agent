package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;

import java.util.List;
import java.util.Map;

/**
 * spec 034 第 3 批 DAO：工具输出、LLM 侧表（provider state / reasoning / token usage）、
 * 子 Agent spawn/ancestors/progress、guidance mailbox、recovery 与 work lease。
 * owner 条件写死在 mapper SQL，跨 owner 查询返回空。
 */
@Mapper
public interface IRuntimeLedgerDao {

    int upsertToolOutput(@Param("toolCallLegacyId") Long toolCallLegacyId,
                         @Param("toolCallId") String toolCallId,
                         @Param("ownerUserId") String ownerUserId,
                         @Param("statusCode") Integer statusCode,
                         @Param("outputText") String outputText,
                         @Param("modelContentJson") String modelContentJson,
                         @Param("errorText") String errorText);

    int backfillToolCallIdentity(@Param("toolCallLegacyId") Long toolCallLegacyId,
                                 @Param("ownerUserId") String ownerUserId,
                                 @Param("sessionId") String sessionId,
                                 @Param("requestId") String requestId);

    int upsertTokenUsage(LlmInvocation invocation);

    int upsertProviderState(LlmInvocation invocation);

    int upsertReasoning(LlmInvocation invocation);

    int backfillLlmCallIdentity(@Param("llmCallLegacyId") Long llmCallLegacyId,
                                @Param("ownerUserId") String ownerUserId,
                                @Param("sessionId") String sessionId,
                                @Param("requestId") String requestId);

    Integer queryMaxSpawnRunNo(@Param("childAgentId") String childAgentId);

    int insertSpawn(@Param("spawnId") String spawnId,
                    @Param("ownerUserId") String ownerUserId,
                    @Param("parentAgentId") String parentAgentId,
                    @Param("childAgentId") String childAgentId,
                    @Param("parentSessionId") String parentSessionId,
                    @Param("childSessionId") String childSessionId,
                    @Param("parentRequestId") String parentRequestId,
                    @Param("childRequestId") String childRequestId,
                    @Param("spawnToolCallId") String spawnToolCallId,
                    @Param("agentType") String agentType,
                    @Param("promptText") String promptText,
                    @Param("status") String status,
                    @Param("runNo") int runNo,
                    @Param("approvalReuseFromRunNo") Integer approvalReuseFromRunNo);

    int completeSpawn(@Param("childAgentId") String childAgentId,
                      @Param("runNo") int runNo,
                      @Param("status") String status,
                      @Param("finalResponseText") String finalResponseText);

    /** 跨 owner 攻击面：owner 不匹配返回空。 */
    List<Map<String, Object>> querySpawnsByParentSession(@Param("ownerUserId") String ownerUserId,
                                                         @Param("parentSessionId") String parentSessionId,
                                                         @Param("limit") int limit);

    List<Map<String, Object>> querySpawnReports(@Param("ownerUserId") String ownerUserId,
                                                @Param("childAgentId") String childAgentId);

    Map<String, Object> queryRequestCausality(@Param("sessionId") String sessionId);

    int insertAncestor(@Param("agentId") String agentId,
                       @Param("ancestorAgentId") String ancestorAgentId,
                       @Param("ownerUserId") String ownerUserId,
                       @Param("distance") int distance);

    List<Map<String, Object>> queryAncestors(@Param("agentId") String agentId);

    List<String> queryDescendantAgentIds(@Param("ancestorAgentId") String ancestorAgentId);

    int upsertProgress(@Param("childAgentId") String childAgentId,
                       @Param("ownerUserId") String ownerUserId,
                       @Param("parentAgentId") String parentAgentId,
                       @Param("parentSessionId") String parentSessionId,
                       @Param("childSessionId") String childSessionId,
                       @Param("status") String status,
                       @Param("currentStep") String currentStep,
                       @Param("lastToolName") String lastToolName,
                       @Param("runNo") int runNo);

    int insertProgressToolEvent(@Param("progressEventId") String progressEventId,
                                @Param("childAgentId") String childAgentId,
                                @Param("ownerUserId") String ownerUserId,
                                @Param("toolCallId") String toolCallId,
                                @Param("toolName") String toolName,
                                @Param("status") String status,
                                @Param("durationMs") Long durationMs);

    int insertProgressMessageEvent(@Param("progressEventId") String progressEventId,
                                   @Param("childAgentId") String childAgentId,
                                   @Param("ownerUserId") String ownerUserId,
                                   @Param("messageId") String messageId,
                                   @Param("summaryText") String summaryText);

    List<Map<String, Object>> queryProgressByParentSession(@Param("ownerUserId") String ownerUserId,
                                                           @Param("parentSessionId") String parentSessionId);

    int insertGuidance(@Param("submissionId") String submissionId,
                       @Param("ownerUserId") String ownerUserId,
                       @Param("sessionId") String sessionId,
                       @Param("agentId") String agentId,
                       @Param("acceptedOrdinal") long acceptedOrdinal,
                       @Param("idempotencyKey") String idempotencyKey,
                       @Param("payloadJson") String payloadJson);

    List<Map<String, Object>> queryQueuedGuidance(@Param("sessionId") String sessionId,
                                                  @Param("agentId") String agentId);

    int countQueuedGuidance(@Param("sessionId") String sessionId,
                            @Param("agentId") String agentId);

    int markGuidanceMerged(@Param("ids") List<Long> ids);

    /** 运行中子 Agent 按自身 agentId drain 排队指导（父会话维度不参与）。 */
    List<Map<String, Object>> queryQueuedGuidanceByAgent(@Param("agentId") String agentId);

    Integer queryMaxRecoveryGeneration(@Param("agentId") String agentId);

    int insertRecoveryOwner(@Param("recoveryOwnerId") String recoveryOwnerId,
                            @Param("ownerUserId") String ownerUserId,
                            @Param("recoveryClass") String recoveryClass,
                            @Param("agentId") String agentId,
                            @Param("sessionId") String sessionId,
                            @Param("generation") int generation,
                            @Param("bootId") String bootId);

    int terminalizeRecoveryOwner(@Param("agentId") String agentId,
                                 @Param("generation") int generation,
                                 @Param("terminalStatus") String terminalStatus);

    int claimWorkLease(@Param("workId") String workId,
                       @Param("leaseOwner") String leaseOwner,
                       @Param("leaseSeconds") int leaseSeconds);

    int touchWorkHeartbeat(@Param("workId") String workId,
                           @Param("leaseOwner") String leaseOwner,
                           @Param("leaseSeconds") int leaseSeconds);
}
