package org.wwz.ai.domain.agent.catalog.model;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;

public class ResponsesProbePolicyTest {

    @Test
    public void chatCompletionsIsNeverBlockedByResponsesProbeStatus() {
        for (String status : new String[]{null, "", "NOT_CHECKED", "FAILED", "NOT_REQUIRED", "PASSED"}) {
            Assert.assertTrue(String.valueOf(status), ResponsesProbePolicy.isSelectable(
                    ApiMode.CHAT_COMPLETIONS.value(), status));
        }
    }

    @Test
    public void responsesIsSelectableOnlyWhenProbePassed() {
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), null));
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), ""));
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), "NOT_CHECKED"));
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), "FAILED"));
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), "NOT_REQUIRED"));
        Assert.assertTrue(ResponsesProbePolicy.isSelectable(ApiMode.RESPONSES.value(), "passed"));
    }

    @Test
    public void nullApiModeUsesTheCurrentResponsesDefault() {
        Assert.assertFalse(ResponsesProbePolicy.isSelectable(null, "NOT_REQUIRED"));
        Assert.assertTrue(ResponsesProbePolicy.isSelectable(null, "PASSED"));
    }
}
