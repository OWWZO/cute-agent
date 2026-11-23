package org.wwz.ai.infrastructure.memory;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.memory.ProviderContinuationStateCleaner;
import org.wwz.ai.infrastructure.dao.cute.IWorkingMemoryMessageDao;

/**
 * Clears Responses opaque provider state from the working-memory projection.
 */
@Component
@RequiredArgsConstructor
public class WorkingMemoryProviderContinuationStateCleaner implements ProviderContinuationStateCleaner {

    private final IWorkingMemoryMessageDao workingMemoryMessageDao;

    @Override
    public void clearByRunId(Long runId) {
        if (runId != null) {
            workingMemoryMessageDao.clearProviderStateByRunId(runId);
        }
    }
}
