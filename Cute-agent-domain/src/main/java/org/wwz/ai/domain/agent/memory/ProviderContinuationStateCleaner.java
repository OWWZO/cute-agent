package org.wwz.ai.domain.agent.memory;

/**
 * Clears opaque provider continuation state after its originating run is terminal.
 */
@FunctionalInterface
public interface ProviderContinuationStateCleaner {

    void clearByRunId(Long runId);
}
