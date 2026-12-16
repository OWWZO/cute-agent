package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolCollection;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.domain.agent.runtime.tool.contract.ToolContract;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;

import java.util.List;
import java.util.Map;

/**
 * 管线接线：成功载荷按契约 outputSchema 校验并打标；不匹配只告警、不改写载荷与模型文本。
 */
public class ToolOutputSchemaPipelineTest {

    @Test
    public void successfulPayloadIsValidatedAndMarked() {
        AgentContext context = contextWithSchemaTool();

        ToolResultPayload good = ToolResultPayload.fromData(Map.of("value", 1));
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                context, "schema_probe", good);

        Assert.assertEquals(Boolean.TRUE, normalized.getOutputSchemaValidated());
        Assert.assertEquals(good.getLlmData(), normalized.getLlmData());
    }

    @Test
    public void mismatchIsFlaggedWithoutChangingPayloadOrObservation() {
        AgentContext context = contextWithSchemaTool();

        ToolResultPayload bad = ToolResultPayload.fromData(Map.of("value", "not-an-integer"))
                .toBuilder()
                .modelContent(ModelContent.text("preset observation"))
                .build();
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                context, "schema_probe", bad);

        Assert.assertEquals(Boolean.FALSE, normalized.getOutputSchemaValidated());
        Assert.assertEquals(bad.getLlmData(), normalized.getLlmData());
        Assert.assertEquals("preset observation", normalized.getModelContent().text());
    }

    @Test
    public void failedPayloadAndUnregisteredToolSkipValidation() {
        AgentContext context = contextWithSchemaTool();

        ToolResultPayload failed = ToolResultPayload.builder()
                .toolResult("boom")
                .llmData(Map.of("value", "not-an-integer"))
                .failed(Boolean.TRUE)
                .build();
        ToolResultPayload normalizedFailed = ToolExecutionPipeline.normalizeToolResultPayload(
                context, "schema_probe", failed);
        Assert.assertNull(normalizedFailed.getOutputSchemaValidated());

        ToolResultPayload noSchema = ToolResultPayload.fromData(Map.of("anything", true));
        ToolResultPayload normalizedNoSchema = ToolExecutionPipeline.normalizeToolResultPayload(
                context, "unknown_tool", noSchema);
        Assert.assertNull(normalizedNoSchema.getOutputSchemaValidated());
    }

    private static AgentContext contextWithSchemaTool() {
        ToolCollection tools = new ToolCollection();
        tools.addTool(new SchemaProbeTool());
        AgentContext context = AgentContext.builder().requestId("req-output-schema").build();
        context.setToolCollection(tools);
        return context;
    }

    private static final class SchemaProbeTool implements BaseTool {

        @Override
        public String getName() {
            return "schema_probe";
        }

        @Override
        public String getDescription() {
            return "test schema probe";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of("type", "object", "properties", Map.of(), "required", List.of());
        }

        @Override
        public ToolContract contract(AgentContext context) {
            return ToolContract.builder()
                    .outputSchema(Map.of(
                            "type", "object",
                            "properties", Map.of("value", Map.of("type", "integer")),
                            "required", List.of("value")))
                    .build();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return null;
        }
    }
}
