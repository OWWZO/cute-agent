package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.dto.tool.ToolCall;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContracts;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolInputSchemaValidator;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolSideEffectScope;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 执行管线的入参校验与别名归一：非法入参必须返回结构化 invalid_arguments，
 * 旧参数名必须在进入工具前补写成当前字段名。
 */
public class ToolInputValidationPipelineTest {

    @Test
    public void missingRequiredArgumentReturnsStructuredFailureWithoutExecuting() {
        AtomicReference<Object> received = new AtomicReference<>();
        ProbeTool tool = new ProbeTool("probe_required", received);
        ToolExecutionOutcome outcome = run(tool, "{\"optional\":\"x\"}");

        Assert.assertFalse(outcome.isSuccess());
        Assert.assertEquals("invalid_arguments", outcome.getErrorMsg());
        Assert.assertTrue(outcome.getModelContent().text().contains("missing required field 'path'"));
        Assert.assertNull("非法入参不能进入 execute", received.get());
    }

    @Test
    public void wrongArgumentTypeIsRejectedBeforeExecute() {
        AtomicReference<Object> received = new AtomicReference<>();
        ProbeTool tool = new ProbeTool("probe_type", received);
        ToolExecutionOutcome outcome = run(tool, "{\"path\":123,\"optional\":\"x\"}");

        Assert.assertFalse(outcome.isSuccess());
        Assert.assertEquals("invalid_arguments", outcome.getErrorMsg());
        Assert.assertTrue(outcome.getModelContent().text().contains("expected string"));
        Assert.assertNull(received.get());
    }

    @Test
    public void legacyAliasIsNormalizedBeforeExecute() {
        AtomicReference<Object> received = new AtomicReference<>();
        ProbeTool tool = new ProbeTool("probe_alias", received);

        ToolExecutionOutcome outcome = run(tool, "{\"file_path\":\"a.txt\",\"optional\":\"x\"}");

        Assert.assertTrue(outcome.getModelContent().text(), outcome.isSuccess());
        Map<?, ?> args = (Map<?, ?>) received.get();
        Assert.assertEquals("a.txt", args.get("path"));
        Assert.assertEquals("a.txt", args.get("file_path"));
    }

    @Test
    public void explicitCurrentNameWinsOverLegacyAlias() {
        AtomicReference<Object> received = new AtomicReference<>();
        ProbeTool tool = new ProbeTool("probe_alias_priority", received);

        run(tool, "{\"path\":\"new.txt\",\"file_path\":\"old.txt\",\"optional\":\"x\"}");

        Assert.assertEquals("new.txt", ((Map<?, ?>) received.get()).get("path"));
    }

    @Test
    public void toolSemanticValidatorRejectsOutOfBoundValues() {
        AtomicReference<Object> received = new AtomicReference<>();
        BaseTool tool = new BoundedTool("probe_bounded", received);

        ToolExecutionOutcome outcome = run(tool, "{\"count\":99}");

        Assert.assertFalse(outcome.isSuccess());
        Assert.assertEquals("invalid_arguments", outcome.getErrorMsg());
        Assert.assertTrue(outcome.getModelContent().text().contains("count must be <= 10"));
        Assert.assertNull(received.get());
    }

    @Test
    public void malformedJsonArgumentsReturnStructuredFailure() {
        AtomicReference<Object> received = new AtomicReference<>();
        ProbeTool tool = new ProbeTool("probe_bad_json", received);

        ToolExecutionOutcome outcome = run(tool, "{\"path\": ");

        Assert.assertFalse(outcome.isSuccess());
        Assert.assertEquals("invalid_arguments", outcome.getErrorMsg());
        // 坏 JSON 可能被上游降级成空对象，两种路径都必须落到结构化的 invalid_arguments。
        Assert.assertTrue(outcome.getModelContent().text(),
                outcome.getModelContent().text().contains("Invalid arguments for probe_bad_json"));
        Assert.assertNull(received.get());
    }

    @Test
    public void unknownToolHasNoInputRulesAndIsNotBlockedHere() {
        AgentContext context = AgentContext.builder().requestId("req-unknown").build();

        Assert.assertTrue(ToolInputValidationPipelineTestSupport
                .resolveRules("mcp__vendor__run", context)
                .aliases()
                .isEmpty());
    }

    private static ToolExecutionOutcome run(BaseTool tool, String arguments) {
        ToolCollection tools = new ToolCollection();
        AgentContext context = AgentContext.builder().requestId("req-input-validation").build();
        tools.setAgentContext(context);
        tools.addTool(tool);
        context.setToolCollection(tools);

        BaseAgent agent = mock(BaseAgent.class);
        when(agent.getContext()).thenReturn(context);
        when(agent.getAvailableTools()).thenReturn(tools);
        when(agent.buildFinalLlmObservation(any(), any()))
                .thenAnswer(invocation -> invocation.getArgument(0));
        ToolExecutionPipeline pipeline = new ToolExecutionPipeline(agent);

        return pipeline.executeOne(ToolCall.builder()
                .id("call-input")
                .type("function")
                .function(ToolCall.Function.builder()
                        .name(tool.getName())
                        .arguments(arguments)
                        .build())
                .build());
    }

    private static final class ProbeTool implements BaseTool {
        private final String name;
        private final AtomicReference<Object> received;

        private ProbeTool(String name, AtomicReference<Object> received) {
            this.name = name;
            this.received = received;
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
            Map<String, Object> properties = new LinkedHashMap<>();
            properties.put("path", Map.of("type", "string"));
            properties.put("optional", Map.of("type", "string"));
            return Map.of(
                    "type", "object",
                    "properties", properties,
                    "required", List.of("path"));
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                    .aliases(Map.of("file_path", "path"))
                    .build();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            received.set(input);
            return "ok";
        }
    }

    private static final class BoundedTool implements BaseTool {
        private final String name;
        private final AtomicReference<Object> received;

        private BoundedTool(String name, AtomicReference<Object> received) {
            this.name = name;
            this.received = received;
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
            return Map.of(
                    "type", "object",
                    "properties", Map.of("count", Map.of("type", "integer")),
                    "required", List.of("count"));
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContracts.readOnly(ToolSideEffectScope.NONE, true, true).toBuilder()
                    .inputValidator(args -> {
                        Object raw = args.get("count");
                        int count;
                        try {
                            count = Integer.parseInt(String.valueOf(raw));
                        } catch (NumberFormatException e) {
                            return ToolInputSchemaValidator.Result.fail("$.count", "count 必须是整数");
                        }
                        return count <= 10
                                ? ToolInputSchemaValidator.Result.ok()
                                : ToolInputSchemaValidator.Result.fail("$.count", "count must be <= 10");
                    })
                    .build();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            received.set(input);
            return "ok";
        }
    }
}
