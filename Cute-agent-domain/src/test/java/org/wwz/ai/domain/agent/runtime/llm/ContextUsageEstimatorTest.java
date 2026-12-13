package org.wwz.ai.domain.agent.runtime.llm;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.dto.Message;
import org.wwz.ai.domain.agent.runtime.tool.skill.SkillPromptIndexBuilder;

import java.util.List;

public class ContextUsageEstimatorTest {

    @Test
    public void estimatesChineseAsDoubleWeight() {
        Assert.assertEquals(0, ContextUsageEstimator.estimateText(null));
        Assert.assertEquals(1, ContextUsageEstimator.estimateText("a"));
        Assert.assertEquals(1, ContextUsageEstimator.estimateText("中"));
        Assert.assertEquals(2, ContextUsageEstimator.estimateText("中文"));
        Assert.assertEquals(2, ContextUsageEstimator.estimateText("abcd"));
    }

    @Test
    public void splitsSkillsAndMetaUserContext() {
        String skillBlock = SkillPromptIndexBuilder.AVAILABLE_SKILLS_OPEN
                + "\n- demo: demo skill\n"
                + SkillPromptIndexBuilder.AVAILABLE_SKILLS_CLOSE;
        String system = "core rules\n\n" + skillBlock;
        Message meta = Message.userMessage("<session_env>\n今天\n</session_env>", null);
        Message user = Message.userMessage("hello", null);
        PromptShape shape = PromptShape.functionCall(
                Message.systemMessage(system, null),
                List.of(meta, user),
                null);

        List<ContextUsageBreakdownItem> items =
                ContextUsageEstimator.breakdown(shape, new TokenCounter());

        ContextUsageBreakdownItem skills = find(items, "skills");
        ContextUsageBreakdownItem metaContext = find(items, "meta_user_context");
        ContextUsageBreakdownItem messages = find(items, "messages");
        ContextUsageBreakdownItem systemPrompt = find(items, "system_prompt");
        Assert.assertNotNull(skills);
        Assert.assertNotNull(metaContext);
        Assert.assertNotNull(messages);
        Assert.assertNotNull(systemPrompt);
        Assert.assertEquals(skillBlock.length(), skills.getChars());
        Assert.assertTrue(systemPrompt.getChars() < system.length());
        Assert.assertTrue(metaContext.getTokens() > 0);
        Assert.assertTrue(messages.getTokens() > 0);
    }

    @Test
    public void splitsOpenUiAndLongTermMemoryFromSystemPrompt() {
        String openUi = "# 可选输出通道：openui 智能界面 (OPENUI_PROTOCOL_V1)\n"
                + "openui body\n\n";
        String longTermMemory = "You have persistent memory across sessions. Save durable facts.\n"
                + "══════════════════════════════════════════════\n"
                + "MEMORY (curated notes) [0% — 0/2200 chars]\n"
                + "══════════════════════════════════════════════\n"
                + "memory body\n\n";
        String skillBlock = SkillPromptIndexBuilder.AVAILABLE_SKILLS_OPEN
                + "\n- demo: demo skill\n"
                + SkillPromptIndexBuilder.AVAILABLE_SKILLS_CLOSE;
        String skillHeader = "# Skills\n如果当前任务与某个 skill 相关，必须先调用 skill_view 加载它。\n\n";
        String system = "core rules\n\n" + openUi + longTermMemory + skillHeader + skillBlock;
        PromptShape shape = PromptShape.functionCall(
                Message.systemMessage(system, null),
                List.of(),
                null);

        List<ContextUsageBreakdownItem> items =
                ContextUsageEstimator.breakdown(shape, new TokenCounter());

        ContextUsageBreakdownItem systemPrompt = find(items, "system_prompt");
        ContextUsageBreakdownItem openUiItem = find(items, "openui_protocol");
        ContextUsageBreakdownItem ltmItem = find(items, "long_term_memory");
        ContextUsageBreakdownItem skills = find(items, "skills");
        Assert.assertNotNull(systemPrompt);
        Assert.assertNotNull(openUiItem);
        Assert.assertNotNull(ltmItem);
        Assert.assertNotNull(skills);
        Assert.assertEquals(openUi.length(), openUiItem.getChars());
        Assert.assertEquals(longTermMemory.length(), ltmItem.getChars());
        Assert.assertEquals(skillBlock.length(), skills.getChars());
        Assert.assertEquals(
                system.length(),
                systemPrompt.getChars() + openUiItem.getChars()
                        + ltmItem.getChars() + skills.getChars());
        Assert.assertFalse(systemPrompt.getChars() > 0
                && systemPrompt.getChars() == system.length());
    }

    @Test
    public void splitsOpenUiWithoutLongTermMemory() {
        String openUi = "# 可选输出通道：openui 智能界面 (OPENUI_PROTOCOL_V1)\nopenui body\n";
        String system = "core rules\n\n" + openUi;
        PromptShape shape = PromptShape.functionCall(
                Message.systemMessage(system, null),
                List.of(),
                null);

        List<ContextUsageBreakdownItem> items =
                ContextUsageEstimator.breakdown(shape, new TokenCounter());

        Assert.assertEquals(openUi.length(), find(items, "openui_protocol").getChars());
        Assert.assertNull(find(items, "long_term_memory"));
        Assert.assertEquals("core rules\n\n".length(), find(items, "system_prompt").getChars());
    }

    @Test
    public void measuredUsedAddsCompletionWithoutCachedTokens() {
        Assert.assertEquals(13_800, ContextUsagePayload.measuredUsed(13_100, 700));
        Assert.assertEquals(13_100, ContextUsagePayload.measuredUsed(13_100, null));
        Assert.assertEquals(700, ContextUsagePayload.measuredUsed(null, 700));
    }

    private static ContextUsageBreakdownItem find(List<ContextUsageBreakdownItem> items, String source) {
        return items.stream()
                .filter(item -> source.equals(item.getSource()))
                .findFirst()
                .orElse(null);
    }
}
