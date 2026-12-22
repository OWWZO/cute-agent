package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.cancel.RunCancellation;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
import org.wwz.ai.domain.agent.runtime.prompt.AgentPrompt;
import org.wwz.ai.domain.agent.runtime.printer.Printer;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentDefinition;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRegistry;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentResult;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentRunner;
import org.wwz.ai.domain.agent.runtime.subagent.SubAgentToolFilter;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentDispatchTool;
import org.wwz.ai.domain.agent.runtime.tool.common.AgentOutputFormatter;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.wwz.ai.domain.agent.runtime.cancel.SessionControl;

/**
 * 同步 SubAgent 派发：工具过滤、参数校验、防递归。
 */
public class SubAgentDispatchTest {

    @Test
    public void shouldRegisterGeneralPurposeOnly() {
        SubAgentRegistry registry = new SubAgentRegistry();
        Assert.assertFalse(registry.find("Explore").isPresent());
        Assert.assertTrue(registry.find(SubAgentRegistry.TYPE_GENERAL_PURPOSE).isPresent());
        Assert.assertEquals(SubAgentRegistry.TYPE_GENERAL_PURPOSE,
                registry.resolveOrDefault(null).getAgentType());
        Assert.assertEquals(Integer.valueOf(200),
                registry.require(SubAgentRegistry.TYPE_GENERAL_PURPOSE).getMaxSteps());
    }

    @Test
    public void shouldFilterOutBusinessToolsButKeepAgentManagementTools() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("workspace_read"));
        parent.addTool(new StubTool("workspace_write"));
        parent.addTool(new StubTool("deep_search"));
        parent.addTool(new StubTool("file_tool"));

        SubAgentDefinition readOnly = SubAgentDefinition.builder()
                .agentType("read-only")
                .allowedTools(java.util.Set.of("workspace_read", "deep_search"))
                .disallowedTools(java.util.Set.of("workspace_write", "file_tool"))
                .build();
        ToolCollection child = SubAgentToolFilter.filter(parent, readOnly);

        Assert.assertTrue(child.getToolMap().containsKey("workspace_read"));
        Assert.assertTrue(child.getToolMap().containsKey("deep_search"));
        Assert.assertFalse(child.getToolMap().containsKey("workspace_write"));
        Assert.assertFalse(child.getToolMap().containsKey("file_tool"));
        Assert.assertTrue(child.getToolMap().containsKey(AgentDispatchTool.NAME));
        Assert.assertTrue(child.getToolMap().containsKey("task_stop"));
        Assert.assertTrue(child.getToolMap().containsKey("send_message"));
    }

    @Test
    public void generalPurposeCanDispatchFurther() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("file_tool"));
        parent.addTool(new StubTool("code_interpreter"));

        SubAgentDefinition gp = new SubAgentRegistry().require(SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        ToolCollection child = SubAgentToolFilter.filter(parent, gp);

        Assert.assertTrue(child.getToolMap().containsKey("file_tool"));
        Assert.assertTrue(child.getToolMap().containsKey("code_interpreter"));
        Assert.assertTrue(child.getToolMap().containsKey(AgentDispatchTool.NAME));
    }

    @Test
    public void maxDepthKeepsManagementToolsButRemovesFurtherDispatch() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("file_tool"));

        SubAgentDefinition gp = new SubAgentRegistry().require(SubAgentRegistry.TYPE_GENERAL_PURPOSE);
        ToolCollection child = SubAgentToolFilter.filter(
                parent, gp, org.wwz.ai.domain.agent.runtime.subagent.SubAgentTreeLimits.MAX_DELEGATION_DEPTH);

        Assert.assertFalse(child.getToolMap().containsKey(AgentDispatchTool.NAME));
        Assert.assertTrue(child.getToolMap().containsKey("task_stop"));
        Assert.assertTrue(child.getToolMap().containsKey("agent_list"));
        Assert.assertTrue(child.getToolMap().containsKey("send_message"));
    }

    @Test
    public void customWhitelistCannotRemoveManagementTools() {
        ToolCollection parent = new ToolCollection();
        parent.addTool(new StubTool("file_tool"));

        SubAgentDefinition gp = SubAgentDefinition.builder()
                .agentType("custom")
                .allowedTools(java.util.Set.of("file_tool"))
                .build();
        ToolCollection child = SubAgentToolFilter.filter(parent, gp);

        Assert.assertTrue(child.getToolMap().containsKey("file_tool"));
        Assert.assertTrue(child.getToolMap().containsKey(AgentDispatchTool.NAME));
        Assert.assertTrue(child.getToolMap().containsKey("task_stop"));
        Assert.assertTrue(child.getToolMap().containsKey("send_message"));
    }

    @Test
    public void shouldRejectBlankPromptWithoutCallingRunner() {
        SubAgentRegistry registry = new SubAgentRegistry();
        SubAgentRunner runner = new SubAgentRunner(registry);
        AgentDispatchTool tool = new AgentDispatchTool();
        AgentContext context = AgentContext.builder()
                .requestId("req-1")
                .sessionId("s-1")
                .query("q")
                .printer(new NoopPrinter())
                .toolCollection(new ToolCollection())
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .subAgentRunner(runner)
                        .subAgentRegistry(registry)
                        .build())
                .build();

        Map<String, Object> input = new LinkedHashMap<>();
        input.put("description", "test");
        input.put("prompt", "  ");
        ToolResultPayload payload = (ToolResultPayload) tool.execute(input, context);

        Assert.assertTrue(Boolean.TRUE.equals(payload.getFailed()));
        Assert.assertTrue(payload.getToolResult().contains("prompt"));
    }

    @Test
    public void agentPromptSchemaAlignsZCodeAndKeepsWorkspaceBoundaryInSystemPrompt() {
        AgentDispatchTool tool = new AgentDispatchTool();
        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) tool.toParams().get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> prompt = (Map<String, Object>) params.get("prompt");
        Assert.assertEquals("The task for the agent to perform", prompt.get("description"));
        Assert.assertEquals(java.util.Set.of("description", "prompt", "subagent_type", "run_in_background"),
                params.keySet());
        Assert.assertTrue(AgentPrompt.AGENT_DISPATCH_GUIDANCE.contains("工作目录"));
        Assert.assertTrue(AgentPrompt.AGENT_DISPATCH_GUIDANCE.contains("只读目录"));
        Assert.assertTrue(AgentPrompt.AGENT_DISPATCH_GUIDANCE.contains("交付文件"));
        Assert.assertTrue(AgentPrompt.AGENT_DISPATCH_GUIDANCE.contains("禁止事项"));
        Assert.assertTrue(AgentPrompt.AGENT_DISPATCH_GUIDANCE.contains("互不重叠"));
    }

    @Test
    public void shouldFailWhenParentToolCollectionMissing() {
        SubAgentRegistry registry = new SubAgentRegistry();
        SubAgentRunner runner = new SubAgentRunner(registry);

        SubAgentResult result = runner.run(
                AgentContext.builder()
                        .requestId("req-2")
                        .sessionId("s-2")
                        .query("q")
                        .printer(new NoopPrinter())
                        .toolCollection(null)
                        .build(),
                "inspect files",
                "find all controllers",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE
        );

        Assert.assertEquals(SubAgentResult.STATUS_FAILED, result.getStatus());
        Assert.assertTrue(result.getErrorMsg().contains("工具池"));
        Assert.assertFalse(result.isAgentCreated());
        Assert.assertNull(result.getAgentId());
    }

    @Test
    public void quotaRejectionDoesNotExposeCandidateIdentity() {
        RuntimeBackgroundTaskRegistry tasks = new RuntimeBackgroundTaskRegistry();
        for (int i = 1; i <= org.wwz.ai.domain.agent.runtime.subagent.SubAgentTreeLimits.MAX_ALIVE_AGENTS_PER_TREE; i++) {
            Assert.assertTrue(tasks.reserveTreeAgent("session-quota", "session-quota", "child-" + i).allowed());
        }
        SubAgentRunner runner = new SubAgentRunner(new SubAgentRegistry());
        AgentContext context = AgentContext.builder()
                .requestId("req-quota")
                .sessionId("session-quota")
                .query("q")
                .toolCollection(new ToolCollection())
                .sessionControl(new SessionControl().withBackgroundTasks(tasks))
                .build();

        SubAgentResult result = runner.run(context, "第六个", "prompt",
                SubAgentRegistry.TYPE_GENERAL_PURPOSE, null, null, "candidate-only");

        Assert.assertEquals(SubAgentResult.STATUS_FAILED, result.getStatus());
        Assert.assertEquals("TREE_QUOTA_EXCEEDED", result.getErrorCode());
        Assert.assertTrue(result.isRetryable());
        Assert.assertFalse(result.isAgentCreated());
        Assert.assertFalse(result.isResumable());
        Assert.assertNull(result.getAgentId());
        Assert.assertNull(result.getChildSessionId());
    }

    @Test
    public void agentToolSchemaShouldRequireDescriptionAndPrompt() {
        SubAgentRegistry registry = new SubAgentRegistry();
        AgentDispatchTool tool = new AgentDispatchTool();
        AgentContext context = AgentContext.builder()
                .requestId("req-schema")
                .sessionId("s-schema")
                .query("q")
                .runtimeDependencies(CuteRuntimeDependencies.builder()
                        .subAgentRunner(new SubAgentRunner(registry))
                        .subAgentRegistry(registry)
                        .build())
                .build();
        Map<String, Object> params = tool.toParams(context);
        Assert.assertEquals("object", params.get("type"));
        Assert.assertEquals(java.util.List.of("description", "prompt"), params.get("required"));
        Assert.assertEquals("A short (3-5 word) description of the task",
                ((Map<?, ?>) ((Map<?, ?>) params.get("properties")).get("description")).get("description"));
        Assert.assertEquals("Optional. Omit to use general-purpose. Available values are listed in enum.",
                ((Map<?, ?>) ((Map<?, ?>) params.get("properties")).get("subagent_type")).get("description"));
        Assert.assertEquals("Set to true to run this agent in the background. You will be notified when it completes.",
                ((Map<?, ?>) ((Map<?, ?>) params.get("properties")).get("run_in_background")).get("description"));
        String description = tool.getDescription(context);
        Assert.assertTrue(description.startsWith(
                "Launch a new agent to handle complex, multi-step tasks."));
        Assert.assertTrue(description.contains("Available agent types and the tools they have access to:"));
        Assert.assertTrue(description.contains(SubAgentRegistry.TYPE_GENERAL_PURPOSE));
        Assert.assertTrue(description.contains("## When to use"));
        Assert.assertTrue(description.contains("`run_in_background: true` runs the agent asynchronously"));
        Assert.assertFalse(description.contains("同轮并行派发"));
        Assert.assertFalse(description.contains("同时存活"));
        Assert.assertFalse(description.contains("status=rejected"));
        Assert.assertFalse(description.contains("CreateWorkflow"));
        Assert.assertFalse(description.contains("outputFile"));
        Assert.assertFalse(description.contains("resume_agent_id"));
        Assert.assertFalse(((java.util.Map<?, ?>) params.get("properties")).containsKey("resume_agent_id"));
    }

    @Test
    public void backgroundDataUsesAsyncLaunchedContractWithoutOutputFile() {
        Map<String, Object> data = AgentOutputFormatter.backgroundData(
                "agent-1", SubAgentRegistry.TYPE_GENERAL_PURPOSE,
                "探索前端", "scan ui", "sub_agent-1");

        Assert.assertEquals("async_launched", data.get("status"));
        Assert.assertEquals(Boolean.TRUE, data.get("isAsync"));
        Assert.assertEquals("agent-1", data.get("agentId"));
        Assert.assertEquals("agent-1", data.get("backgroundTaskId"));
        Assert.assertEquals("sub_agent-1", data.get("childSessionId"));
        Assert.assertFalse(data.containsKey("outputFile"));
        Assert.assertFalse(data.containsKey("canReadOutputFile"));
        Assert.assertFalse(data.containsKey("run_in_background"));
        Assert.assertFalse(data.containsKey("ok"));

        String text = AgentOutputFormatter.formatForModel(data);
        Assert.assertTrue(text.startsWith("Async agent launched successfully."));
        Assert.assertTrue(text.contains("Briefly tell the user what you launched"));
        Assert.assertFalse(text.contains("output_file"));
    }

    @Test
    public void launchDispatchesToRunOrStartByBackgroundFlag() {
        DispatchingRunner runner = new DispatchingRunner();
        AgentContext context = AgentContext.builder()
                .requestId("req-launch")
                .sessionId("sess-launch")
                .build();

        ToolResultPayload completed = runner.launch(
                context, "同步探索", "scan", "Explore", false,
                "call-sync", AgentDispatchTool.NAME);
        Assert.assertFalse(completed.getFailed());
        Map<?, ?> completedData = (Map<?, ?>) completed.getLlmData();
        Assert.assertEquals("completed", completedData.get("status"));
        Assert.assertEquals(1, runner.runCalls);
        Assert.assertEquals(0, runner.startCalls);

        ToolResultPayload launched = runner.launch(
                context, "后台探索", "scan", "Explore", true,
                "call-bg", AgentDispatchTool.NAME);
        Assert.assertFalse(launched.getFailed());
        Map<?, ?> launchedData = (Map<?, ?>) launched.getLlmData();
        Assert.assertEquals("async_launched", launchedData.get("status"));
        Assert.assertEquals(Boolean.TRUE, launchedData.get("isAsync"));
        Assert.assertEquals(1, runner.runCalls);
        Assert.assertEquals(1, runner.startCalls);
        Assert.assertEquals("call-bg", runner.lastParentToolUseId);
    }

    private static final class StubTool implements BaseTool {
        private final String name;

        private StubTool(String name) {
            this.name = name;
        }

        @Override
        public String getName() {
            return name;
        }

        @Override
        public String getDescription() {
            return name;
        }

        @Override
        public Map<String, Object> toParams() {
            return Collections.emptyMap();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return "ok";
        }
    }

    private static final class DispatchingRunner extends SubAgentRunner {

        private int runCalls;
        private int startCalls;
        private String lastParentToolUseId;

        private DispatchingRunner() {
            super(new SubAgentRegistry());
        }

        @Override
        public SubAgentResult run(AgentContext parentContext,
                                  String description,
                                  String prompt,
                                  String subagentType,
                                  String resumeAgentId,
                                  RunCancellation cancellationOverride,
                                  String preferredAgentId,
                                  String explicitParentToolUseId) {
            runCalls++;
            lastParentToolUseId = explicitParentToolUseId;
            return SubAgentResult.builder()
                    .status(SubAgentResult.STATUS_COMPLETED)
                    .agentId("agent-sync")
                    .agentType(subagentType)
                    .description(description)
                    .prompt(prompt)
                    .content("done")
                    .build();
        }

        @Override
        public ToolResultPayload start(AgentContext parentContext,
                                       String description,
                                       String prompt,
                                       String subagentType,
                                       String resumeAgentId,
                                       String explicitParentToolUseId,
                                       String parentToolName) {
            startCalls++;
            lastParentToolUseId = explicitParentToolUseId;
            return ToolResultPayload.builder()
                    .llmData(AgentOutputFormatter.backgroundData(
                            "agent-bg", subagentType, description, prompt, "sub_agent-bg"))
                    .failed(Boolean.FALSE)
                    .build();
        }
    }

    private static final class NoopPrinter implements Printer {
        @Override
        public void send(String messageId, String messageType, Object message, String digitalEmployee, Boolean isFinal) {
        }

        @Override
        public void send(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, String digitalEmployee, Boolean isFinal) {
        }

        @Override
        public void send(String messageType, Object message) {
        }

        @Override
        public void send(String messageType, Object message, String digitalEmployee) {
        }

        @Override
        public void send(String messageId, String messageType, Object message, Boolean isFinal) {
        }

        @Override
        public void sendWithResultMap(String messageId, String messageType, Object message, Map<String, Object> extraResultMap, Boolean isFinal) {
        }

        @Override
        public void sendWithResultMap(String messageType, Object message, Map<String, Object> extraResultMap) {
        }

        @Override
        public void close() {
        }

        @Override
        public void updateAgentType(AgentType agentType) {
        }
    }
}
