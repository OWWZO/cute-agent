package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.memory.ContextCompactionEvent;

/** 压缩检查点 DAO（agent_compactions + agent_runtime_state.active_compaction_id）。 */
@Mapper
public interface IContextCompactionDao {

    int insertCompaction(@Param("compactionId") String compactionId,
                         @Param("ownerUserId") String ownerUserId,
                         @Param("sessionId") String sessionId,
                         @Param("agentId") String agentId,
                         @Param("summaryText") String summaryText,
                         @Param("strategy") String strategy,
                         @Param("status") String status,
                         @Param("replacedFirstSeq") long replacedFirstSeq,
                         @Param("replacedLastSeq") long replacedLastSeq,
                         @Param("firstKeptSeq") long firstKeptSeq,
                         @Param("previousCompactionId") String previousCompactionId,
                         @Param("tokensBefore") int tokensBefore,
                         @Param("tokensAfter") int tokensAfter,
                         @Param("thresholdTokens") int thresholdTokens,
                         @Param("triggerRequestId") String triggerRequestId,
                         @Param("compactRequestId") String compactRequestId,
                         @Param("modelName") String modelName,
                         @Param("errorMessage") String errorMessage);

    ContextCompactionEvent queryActiveCompaction(@Param("agentId") String agentId,
                                                 @Param("ownerUserId") String ownerUserId);

    ContextCompactionEvent queryByCompactRequestId(@Param("compactRequestId") String compactRequestId);

    int setActiveCompaction(@Param("agentId") String agentId,
                            @Param("compactionId") String compactionId);
}
