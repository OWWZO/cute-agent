package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.memory.ContextChainMessage;
import org.wwz.ai.domain.agent.memory.ContextSearchMessage;

import java.util.List;
import java.util.Map;

/**
 * 上下文链 DAO（spec 034 第 2 批）：agent_context_items + runtime_messages +
 * agent_runtime_state + agent_context_item_resume_projection。
 * owner 条件写死在 SQL，装配走 (agent_id, seq) 范围读加批量 join，禁止逐条查询。
 */
@Mapper
public interface IContextChainDao {

    /** 会话的 agent 身份与 owner；无身份返回 null。 */
    Map<String, Object> queryAgentIdentity(@Param("sessionId") String sessionId);

    /** sessions 行的 owner/kind/root；无会话返回 null。 */
    Map<String, Object> querySessionOwner(@Param("sessionId") String sessionId);

    /** 身份缺失时按会话补建（eval seed / 历史会话）；确定性 agentId 幂等。 */
    int insertAgentIdentityIfAbsent(@Param("agentId") String agentId,
                                    @Param("ownerUserId") String ownerUserId,
                                    @Param("sessionId") String sessionId,
                                    @Param("rootSessionId") String rootSessionId,
                                    @Param("kind") String kind);

    int insertRuntimeStateIfAbsent(@Param("agentId") String agentId,
                                   @Param("ownerUserId") String ownerUserId);

    /** 锁 runtime_state 行并返回 current_context_seq（seq 分配串行化）。 */
    Long lockCurrentContextSeq(@Param("agentId") String agentId);

    int advanceRuntimeState(@Param("agentId") String agentId,
                            @Param("currentContextSeq") long currentContextSeq,
                            @Param("latestUserMessageId") String latestUserMessageId);

    int insertRuntimeMessage(@Param("messageId") String messageId,
                             @Param("ownerUserId") String ownerUserId,
                             @Param("sessionId") String sessionId,
                             @Param("agentId") String agentId,
                             @Param("requestId") String requestId,
                             @Param("runId") String runId,
                             @Param("role") String role,
                             @Param("messageKind") String messageKind,
                             @Param("bodyText") String bodyText,
                             @Param("contentBlocksJson") String contentBlocksJson,
                             @Param("isFinal") int isFinal,
                             @Param("visibility") String visibility);

    int insertContextItem(@Param("contextItemId") String contextItemId,
                          @Param("ownerUserId") String ownerUserId,
                          @Param("sessionId") String sessionId,
                          @Param("agentId") String agentId,
                          @Param("seq") long seq,
                          @Param("itemKind") String itemKind,
                          @Param("requestId") String requestId,
                          @Param("runId") String runId,
                          @Param("messageId") String messageId,
                          @Param("role") String role,
                          @Param("toolName") String toolName,
                          @Param("visibility") String visibility,
                          @Param("variantJson") String variantJson,
                          @Param("tokenEstimate") int tokenEstimate);

    /**
     * 装配范围读：一次 join 取回可见链行。
     * replacedFirstSeq/firstKeptSeq 为 active compaction 范围；无检查点传 null。
     * excludeRequestId 非空时排除该 request 的行（本轮内存链已携带）。
     */
    List<ContextChainMessage> selectAssemblyRows(@Param("agentId") String agentId,
                                                 @Param("ownerUserId") String ownerUserId,
                                                 @Param("replacedFirstSeq") Long replacedFirstSeq,
                                                 @Param("firstKeptSeq") Long firstKeptSeq,
                                                 @Param("excludeRequestId") String excludeRequestId);

    /** 该 request 已落库的 origin 锚点（追加重试去重）。 */
    List<String> selectOriginKeysByRequest(@Param("agentId") String agentId,
                                           @Param("ownerUserId") String ownerUserId,
                                           @Param("requestId") String requestId);

    /** 全链行（压缩范围对账、会话回放读面）。 */
    List<ContextChainMessage> selectChainRowsBySession(@Param("sessionId") String sessionId);

    int updateVariantJson(@Param("contextItemId") String contextItemId,
                          @Param("ownerUserId") String ownerUserId,
                          @Param("variantJson") String variantJson);

    int countByRunId(@Param("runId") String runId);

    int upsertResumeProjection(@Param("agentId") String agentId,
                               @Param("ownerUserId") String ownerUserId,
                               @Param("projectionJson") String projectionJson,
                               @Param("lastEventSeq") long lastEventSeq);

    Map<String, Object> queryResumeProjection(@Param("sessionId") String sessionId);

    // ---- session_search 过渡读面（第 4 批退役）：改指上下文链，LIKE 扫描 ----
    List<ContextSearchMessage> searchFullTextBySession(@Param("sessionId") String sessionId,
                                                       @Param("query") String query,
                                                       @Param("limit") int limit,
                                                       @Param("roles") List<String> roles);

    List<ContextSearchMessage> searchFullTextByUserId(@Param("userId") String userId,
                                                      @Param("query") String query,
                                                      @Param("limit") int limit,
                                                      @Param("roles") List<String> roles);

    List<ContextSearchMessage> scanBySession(@Param("sessionId") String sessionId,
                                             @Param("query") String query,
                                             @Param("limit") int limit,
                                             @Param("roles") List<String> roles);

    List<ContextSearchMessage> scanByUserId(@Param("userId") String userId,
                                            @Param("query") String query,
                                            @Param("limit") int limit,
                                            @Param("roles") List<String> roles);

    List<ContextTermScanHit> scanTerms(@Param("userId") String userId,
                                       @Param("sessionId") String sessionId,
                                       @Param("terms") List<ContextTermScanTerm> terms,
                                       @Param("roles") List<String> roles);

    ContextSearchMessage selectScrollAnchor(@Param("sessionId") String sessionId,
                                            @Param("messageId") long messageId);

    List<ContextSearchMessage> selectScrollBefore(@Param("sessionId") String sessionId,
                                                  @Param("messageId") long messageId,
                                                  @Param("limit") int limit,
                                                  @Param("roles") List<String> roles);

    List<ContextSearchMessage> selectScrollAfter(@Param("sessionId") String sessionId,
                                                 @Param("messageId") long messageId,
                                                 @Param("limit") int limit,
                                                 @Param("roles") List<String> roles);

    List<ContextSearchMessage> selectHistoryBySession(@Param("sessionId") String sessionId);

    List<Map<String, Object>> selectRecentSessions(@Param("userId") String userId,
                                                   @Param("limit") int limit);

    Map<String, Object> selectSessionSummary(@Param("sessionId") String sessionId);

    List<Map<String, Object>> selectSessionSummaries(@Param("sessionIds") List<String> sessionIds);
}
