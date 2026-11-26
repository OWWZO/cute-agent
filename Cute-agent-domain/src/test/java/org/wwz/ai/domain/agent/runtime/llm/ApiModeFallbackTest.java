package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.catalog.model.ResponsesProbePolicy;

/**
 * 脏配置不能让运行时请求直接崩：未知协议值按默认 Responses 兜底，
 * 但保存期仍要能识别它是非法值。
 */
public class ApiModeFallbackTest {

    @Test
    public void unknownValueFallsBackToResponses() {
        Assert.assertEquals(ApiMode.RESPONSES, ApiMode.fromValue("openai"));
        Assert.assertEquals(ApiMode.RESPONSES, ApiMode.fromValue("  chat-completions  "));
    }

    @Test
    public void knownValuesStillResolve() {
        Assert.assertEquals(ApiMode.CHAT_COMPLETIONS, ApiMode.fromValue("chat_completions"));
        Assert.assertEquals(ApiMode.RESPONSES, ApiMode.fromValue("RESPONSES"));
        Assert.assertEquals(ApiMode.RESPONSES, ApiMode.fromValue(null));
    }

    @Test
    public void strictParsingStillRejectsUnknownValue() {
        Assert.assertThrows(IllegalArgumentException.class, () -> ApiMode.parseStrict("openai"));
        Assert.assertEquals(ApiMode.CHAT_COMPLETIONS, ApiMode.parseStrict("chat_completions"));
    }

    @Test
    public void dirtyValueDoesNotBreakSelectabilityCheck() {
        Assert.assertFalse(ResponsesProbePolicy.isSelectable("openai", "NOT_CHECKED"));
        Assert.assertTrue(ResponsesProbePolicy.isSelectable("openai", "PASSED"));
    }
}
