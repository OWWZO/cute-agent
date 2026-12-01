package org.wwz.ai.test.domain.subagent;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.ArgumentCaptor;
import org.wwz.ai.domain.agent.ledger.AgentExecutionRecorder;
import org.wwz.ai.domain.agent.ledger.model.AgentRunState;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationFinishRecord;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.enums.AgentType;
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
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTask;
import org.wwz.ai.domain.agent.runtime.tasklist.RuntimeBackgroundTaskRegistry;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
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
        Assert.assertTrue(child.getToolMap().containsKey("TaskStop"));
        Assert.assertTrue(child.getToolMap().containsKey("SendMessage"));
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
        Assert.assertTrue(child.getToolMap().containsKey("TaskStop"));
        Assert.assertTrue(child.getToolMap().containsKey("AgentList"));
        Assert.assertTrue(child.getToolMap().containsKey("SendMessage"));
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
        Assert.assertTrue(child.getToolMap().containsKey("TaskStop"));
        Assert.assertTrue(child.getToolMap().containsKey("SendMessage"));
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
    public void agentPromptSchemaShouldRequireWorkspaceDirectorySplit() {
        AgentDispatchTool tool = new AgentDispatchTool();
        @SuppressWarnings("unchecked")
        Map<String, Object> params = (Map<String, Object>) tool.toParams().get("properties");
        @SuppressWarnings("unchecked")
        Map<String, Object> prompt = (Map<String, Object>) params.get("prompt");
        String description = String.valueOf(prompt.get("description"));

        Assert.assertTrue(description.contains("工作目录"));
        Assert.assertTrue(description.contains("只读目录"));
        Assert.assertTrue(description.contains("交付文件"));
        Assert.assertTrue(description.contains("禁止事项"));
        Assert.assertTrue(description.contains("互不重叠"));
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
        for (int i = 1; i <= org.wwz.ai.domain.agent.runtime.subagent.SubAgentTreeLimits.MAX_DIRECT_CHILDREN; i++) {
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
        Assert.assertEquals(SubAgentResult.ERROR_DIRECT_CHILD_LIMIT, result.getErrorCode());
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
        Assert.assertTrue(((java.util.List<?>) params.get("required")).contains("description"));
        Assert.assertTrue(((java.util.List<?>) params.get("required")).contains("prompt"));
        Assert.assertTrue(tool.getDescription(context).contains(SubAgentRegistry.TYPE_GENERAL_PURPOSE));
        Assert.assertTrue(tool.getDescription(context).contains("SendMessage"));
        Assert.assertTrue(tool.getDescription(context).contains("同轮并行派发"));
        Assert.assertTrue(tool.getDescription(context).contains("5 个直接子节点"));
        Assert.assertTrue(tool.getDescription(context).contains("status=rejected"));
        Assert.assertFalse(((java.util.Map<?, ?>) params.get("properties")).containsKey("resume_agent_id"));
        Assert.assertTrue(tool.getDescription(context).contains("不要用本工具续跑"));
        Assert.assertTrue(String.valueOf(
                ((java.util.Map<?, ?>) ((java.util.Map<?, ?>) params.get("properties")).get("subagent_type"))
                        .get("description")).contains(SubAgentRegistry.TYPE_GENERAL_PURPOSE));
    }

    @Test
    public void terminalBackgroundTaskUpdatesParentLedgerObservation() {
        RuntimeBackgroundTaskRegistry registry = new RuntimeBackgroundTaskRegistry();
        RuntimeBackgroundTask task = registry.registerLocalAgent(
                "探索前端", SubAgentRegistry.TYPE_GENERAL_PURPOSE, "scan ui");
        registry.complete(task.getId(), SubAgentResult.builder()
                .status(SubAgentResult.STATUS_COMPLETED)
                .agentId("agent-1")
                .agentType(SubAgentRegistry.TYPE_GENERAL_PURPOSE)
                .content("done")
                .build());

        AgentExecutionRecorder recorder = mock(AgentExecutionRecorder.class);
        AgentRunState runState = AgentRunState.builder().runId(42L).build();
        runState.bindToolInvocationIds(Map.of("parent-tool-1", 99L));
        AgentContext parent = AgentContext.builder()
                .requestId("req-ledger")
                .sessionId("session-ledger")
                .executionRecorder(recorder)
                .agentRunState(runState)
                .sessionControl(new SessionControl().withBackgroundTasks(registry))
                .build();

        // 回执对模型只暴露 agentId（task_id 不外露），结算按 agentId 找回任务
        String receipt = com.alibaba.fastjson.JSON.toJSONString(Map.of("agentId", "agent-1"));
        AgentDispatchTool.settleLedgerIfTerminal(parent, "parent-tool-1", receipt);

        ArgumentCaptor<ToolInvocationFinishRecord> captor =
                ArgumentCaptor.forClass(ToolInvocationFinishRecord.class);
        verify(recorder).finishToolInvocation(captor.capture());
        Assert.assertEquals(Integer.valueOf(ExecutionLedgerConstants.STATUS_SUCCESS),
                captor.getValue().getStatus());
        Assert.assertTrue(captor.getValue().getLlmObservation().contains("completed"));
        Assert.assertTrue(captor.getValue().getLlmObservation().contains("done"));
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
