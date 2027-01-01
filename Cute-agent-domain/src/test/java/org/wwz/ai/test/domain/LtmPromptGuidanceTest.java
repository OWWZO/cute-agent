package org.wwz.ai.test.domain;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.memory.ltm.LtmAgentForkSupport;
import org.wwz.ai.domain.agent.memory.ltm.LtmPromptGuidance;

/** spec 034 第 4 批：文件层记忆规范，检索走 memory_search。 */
public class LtmPromptGuidanceTest {

    @Test
    public void memoryGuidanceDescribesFileLayer() {
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("persistent memory"));
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("MEMORY.md"));
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("40000"));
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("memory/topics"));
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("declarative"));
        Assert.assertTrue(LtmPromptGuidance.MEMORY_GUIDANCE.contains("memory_search"));
        Assert.assertFalse(LtmPromptGuidance.MEMORY_GUIDANCE.contains("target=user"));
    }

    @Test
    public void forLoadedToolsGatesByToolPresence() {
        Assert.assertEquals("", LtmPromptGuidance.forLoadedTools(false, false));
        String memoryOnly = LtmPromptGuidance.forLoadedTools(true, false);
        Assert.assertTrue(memoryOnly.contains("persistent memory"));
        Assert.assertFalse(memoryOnly.contains(LtmPromptGuidance.MEMORY_SEARCH_GUIDANCE));
        String both = LtmPromptGuidance.forLoadedTools(true, true);
        Assert.assertTrue(both.contains("persistent memory"));
        Assert.assertTrue(both.contains("memory_search"));
    }

    @Test
    public void writeStandardsSharedAcrossForks() {
        Assert.assertEquals(LtmPromptGuidance.REVIEW_DIRECTIVE, LtmAgentForkSupport.REVIEW_DIRECTIVE);
        Assert.assertEquals(LtmPromptGuidance.FLUSH_DIRECTIVE, LtmAgentForkSupport.FLUSH_DIRECTIVE);
        Assert.assertTrue(LtmPromptGuidance.REVIEW_DIRECTIVE.contains("persona"));
        Assert.assertTrue(LtmPromptGuidance.REVIEW_DIRECTIVE.contains("Nothing to save"));
        Assert.assertTrue(LtmPromptGuidance.REVIEW_DIRECTIVE.contains(LtmPromptGuidance.SKIP));
        Assert.assertTrue(LtmPromptGuidance.REVIEW_DIRECTIVE.contains(LtmPromptGuidance.REVIEW_SKILL_GUIDANCE));
        Assert.assertTrue(LtmPromptGuidance.FLUSH_DIRECTIVE.contains("about to be compacted"));
        Assert.assertTrue(LtmPromptGuidance.FLUSH_DIRECTIVE.contains(LtmPromptGuidance.PRIORITY));
        Assert.assertTrue(LtmPromptGuidance.FLUSH_DIRECTIVE.contains(LtmPromptGuidance.FORK_RUNTIME_TOOL_NOTE_MEMORY));
    }
}
