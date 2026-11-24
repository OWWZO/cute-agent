package org.wwz.ai.infrastructure.memory;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.memory.ProviderContinuationStateCleaner;
import org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao;

/**
 * Clears Responses opaque provider state from the LLM invocation ledger.
 */
@Component
@RequiredArgsConstructor
public class WorkingMemoryProviderContinuationStateCleaner implements ProviderContinuationStateCleaner {

    private final ILlmInvocationLedgerDao llmInvocationLedgerDao;

    @Override
    public void clearByRunId(Long runId) {
        if (runId != null) {
            llmInvocationLedgerDao.clearProviderStateByRunId(runId);
        }
    }
}
