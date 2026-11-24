package org.wwz.ai.infrastructure.dao.cute;

import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.wwz.ai.domain.agent.ledger.entity.LlmUsageSummary;
import org.wwz.ai.domain.agent.ledger.entity.LlmInvocation;

import java.util.List;

/**
 * LLM 调用账本 DAO。
 */
@Mapper
public interface ILlmInvocationLedgerDao {

    /** 插入 LLM 调用并回填自增主键 {@code invocation.id}。 */
    int insertLlmInvocation(LlmInvocation invocation);

    int updateLlmInvocationFinish(LlmInvocation invocation);

    LlmInvocation queryById(@Param("id") Long id);

    List<LlmInvocation> queryByRunId(@Param("runId") Long runId);

    List<LlmInvocation> queryByRunIds(@Param("runIds") List<Long> runIds);

    List<LlmUsageSummary> queryUsageSummariesByRunIds(@Param("runIds") List<Long> runIds);

    /**
     * 只读取 Responses 隐藏续接状态，避免把 invocation 的正文/用量大字段带进 hydrate。
     * 返回行只填 id 与 providerStateJson。
     */
    List<LlmInvocation> queryProviderStatesByIds(@Param("ids") List<Long> ids);

    int clearProviderStateByRunId(@Param("runId") Long runId);
}
