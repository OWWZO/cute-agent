package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.AgentRunState;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentToolDescriptionBuilder;
import org.wwz.ai.domain.agent.runtime.tool.common.planmode.AgentListTool;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * ZCode Agent 派发契约：输入 schema、profile 描述、completed/async_launched
 * DTO 与模型文本、AgentList 提示边界、真实 token 用量。
 */
public class AgentDispatchContractTest {

    @Test
    public void agentInputSchemaMatchesZCodeDescriptions() {
        Map<String, Object> schema = new AgentDispatchTool().toParams();

        Assert.assertEquals("object", schema.get("type"));
        Assert.assertEquals(List.of("description", "prompt"), schema.get("required"));
        Map<?, ?> properties = (Map<?, ?>) schema.get("properties");
        Assert.assertEquals(Set.of("description", "prompt", "subagent_type", "run_in_background"),
                properties.keySet());
        Assert.assertEquals("A short (3-5 word) description of the task",
                ((Map<?, ?>) properties.get("description")).get("description"));
        Assert.assertEquals("The task for the agent to perform",
                ((Map<?, ?>) properties.get("prompt")).get("description"));
        Assert.assertEquals("The type of specialized agent to use for this task",
                ((Map<?, ?>) properties.get("subagent_type")).get("description"));
        Assert.assertEquals(
                "Set to true to run this agent in the background. You will be notified when it completes.",
                ((Map<?, ?>) properties.get("run_in_background")).get("description"));
        Assert.assertFalse(properties.containsKey("resume_agent_id"));
    }

    @Test
    public void descriptionListsProfilesAndFiltersPlanModeTools() {
        SubAgentRegistry registry = new SubAgentRegistry();
        registry.register(SubAgentDefinition.builder()
                .agentType("Explore")
                .whenToUse("搜索代码库")
                .allowedTools(Set.of("Read", "Write", "EnterPlanMode", "ExitPlanMode"))
                .disallowedTools(Set.of("Write"))
                .build());

        String description = AgentToolDescriptionBuilder.describe(registry);

        Assert.assertTrue(description.startsWith(
                "Launch a new agent to handle complex, multi-step tasks."));
        Assert.assertTrue(description.contains("Available agent types and the tools they have access to:"));
        Assert.assertTrue(description.contains("- general-purpose: "));
        Assert.assertTrue(description.contains("(Tools: *)"));
        Assert.assertTrue(description.contains("- Explore: 搜索代码库 (Tools: Read)"));
        Assert.assertFalse(description.contains("EnterPlanMode"));
        Assert.assertFalse(description.contains("ExitPlanMode"));
        Assert.assertTrue(description.contains(
                "When using the Agent tool, specify a subagent_type parameter"));
        Assert.assertTrue(description.contains("## When to use"));
        Assert.assertTrue(description.contains(
                "- `run_in_background: true` runs the agent asynchronously; you'll be notified when it completes."));
        Assert.assertFalse(description.contains("CreateWorkflow"));
        Assert.assertFalse(description.contains("outputFile"));
        Assert.assertFalse(description.contains("同时存活"));
    }

    @Test
    public void completedOutputUsesZCodeUnionShapeAndContentBlocks() {
        SubAgentResult result = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-1")
                .agentType("general-purpose")
                .description("扫描项目")
                .prompt("scan ui")
                .content("找到入口")
                .totalToolUseCount(3)
                .totalDurationMs(1200L)
                .totalTokens(88)
                .build();

        Map<String, Object> data = AgentOutputFormatter.completedData(result);

        Assert.assertEquals("completed", data.get("status"));
        Assert.assertEquals("agent-1", data.get("agentId"));
        Assert.assertEquals("general-purpose", data.get("agentType"));
        Assert.assertEquals("扫描项目", data.get("description"));
        Assert.assertEquals("scan ui", data.get("prompt"));
        Assert.assertEquals(3, data.get("totalToolUseCount"));
        Assert.assertEquals(1200L, data.get("totalDurationMs"));
        Assert.assertEquals(88, data.get("totalTokens"));
        Assert.assertEquals(List.of(Map.of("type", "text", "text", "找到入口")),
                data.get("content"));
        for (String legacy : List.of("ok", "tool", "agentCreated", "resumable", "retryable",
                "run_in_background", "outputFile", "canReadOutputFile")) {
            Assert.assertFalse("completed DTO 不得包含旧字段: " + legacy, data.containsKey(legacy));
        }
    }

    @Test
    public void completedModelTextMatchesZCodeWithAndWithoutTokens() {
        SubAgentResult withTokens = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-1")
                .agentType("general-purpose")
                .description("扫描项目")
                .prompt("scan ui")
                .content("完成")
                .totalToolUseCount(2)
                .totalDurationMs(120L)
                .totalTokens(88)
                .build();

        String withTokensText = AgentOutputFormatter.formatForModel(
                AgentOutputFormatter.completedData(withTokens));
        Assert.assertEquals(
                "完成\n"
                        + "agentId: agent-1 (use SendMessage with to: 'agent-1' to continue this agent)\n"
                        + "<usage>subagent_tokens: 88\ntool_uses: 2\nduration_ms: 120</usage>",
                withTokensText);

        SubAgentResult withoutTokens = SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-1")
                .agentType("general-purpose")
                .description("扫描项目")
                .prompt("scan ui")
                .content("")
                .totalToolUseCount(0)
                .totalDurationMs(10L)
                .build();
        Map<String, Object> data = AgentOutputFormatter.completedData(withoutTokens);
        Assert.assertFalse(data.containsKey("totalTokens"));
        String text = AgentOutputFormatter.formatForModel(data);
        Assert.assertTrue(text.startsWith("(Subagent completed but returned no output.)\n"));
        Assert.assertFalse(text.contains("subagent_tokens:"));
        Assert.assertTrue(text.endsWith(
                "agentId: agent-1 (use SendMessage with to: 'agent-1' to continue this agent)\n"
                        + "<usage>tool_uses: 0\nduration_ms: 10</usage>"));
    }

    @Test
    public void backgroundOutputMatchesZCodeNoFileBranch() {
        Map<String, Object> data = AgentOutputFormatter.backgroundData(
                "agent-bg", "general-purpose", "后台扫描", "scan", "sub_agent-bg");

        Assert.assertEquals("async_launched", data.get("status"));
        Assert.assertEquals(Boolean.TRUE, data.get("isAsync"));
        Assert.assertEquals("agent-bg", data.get("agentId"));
        Assert.assertEquals("agent-bg", data.get("backgroundTaskId"));
        Assert.assertEquals("sub_agent-bg", data.get("childSessionId"));
        Assert.assertFalse(data.containsKey("outputFile"));
        Assert.assertFalse(data.containsKey("canReadOutputFile"));
        Assert.assertFalse(data.containsKey("ok"));
        Assert.assertFalse(data.containsKey("run_in_background"));

        Assert.assertEquals(
                "Async agent launched successfully.\n"
                        + "agentId: agent-bg (internal ID - do not mention to user. "
                        + "Use SendMessage with to: 'agent-bg' to continue this agent.)\n"
                        + "The agent is working in the background. You will be notified automatically when it completes.\n"
                        + "Briefly tell the user what you launched and end your response. "
                        + "Do not generate any other text - agent results will arrive in a subsequent message.",
                AgentOutputFormatter.formatForModel(data));
        String text = AgentOutputFormatter.formatForModel(data);
        Assert.assertFalse(text.contains("output_file"));
        Assert.assertFalse(text.contains("Do NOT Read or tail"));
    }

    @Test
    public void backgroundGuidanceAndAgentListDescriptionRejectPolling() {
        Assert.assertFalse("后台提示不得再把 AgentList 当等待/轮询手段",
                AgentPrompt.BACKGROUND_TASK_GUIDANCE.contains("AgentList"));
        Assert.assertTrue(AgentPrompt.BACKGROUND_TASK_GUIDANCE.contains("不要轮询"));

        AgentListTool tool = new AgentListTool();
        Assert.assertTrue(tool.getDescription().contains("按需查询"));
        Assert.assertTrue(tool.getDescription().contains("不要为了等待结果反复轮询"));
        Map<String, Object> schema = tool.toParams();
        Assert.assertEquals(Set.of("limit", "includeTerminal"),
                ((Map<?, ?>) schema.get("properties")).keySet());
        Assert.assertEquals(List.of(), schema.get("required"));
    }

    @Test
    public void unknownTokenUsageStaysNullAndRealUsageAccumulates() {
        AgentRunState state = AgentRunState.builder().runId(1L).build();
        Assert.assertNull("没有真实用量时不能伪装成 0", state.getTotalTokens());
        state.recordTokenUsage(null);
        state.recordTokenUsage(-1);
        Assert.assertNull(state.getTotalTokens());

        state.recordTokenUsage(120);
        state.recordTokenUsage(30);
        Assert.assertEquals(Integer.valueOf(150), state.getTotalTokens());
    }
}
