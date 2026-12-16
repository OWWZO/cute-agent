package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.model.ExecutionLedgerConstants;
import org.wwz.ai.domain.agent.ledger.model.ExecutionRunDetail;
import org.wwz.ai.domain.agent.ledger.model.ToolInvocationView;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.agent.BaseAgent;
import org.wwz.ai.domain.agent.runtime.llm.content.ImageBlock;
import org.wwz.ai.domain.agent.runtime.llm.content.ModelContent;
import org.wwz.ai.domain.agent.runtime.llm.content.TextBlock;
import org.wwz.ai.domain.agent.runtime.tool.BaseTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 账本双列契约：model_content_json 存模型实际看到的内容块，tool_result 存完整结果 JSON。
 * 两列独立写入，不再互相回落。
 */
public class ToolInvocationLedgerToolResultTest {

    @Test
    public void persistsModelObservationAndFullResultSeparately() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ledger = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        AgentContext context = ExecutionLedgerFixtureFactory.newAgentContext(
                "req-tool-result-split-001", "session-tool-result-split-001", ledger.recorder);
        ExecutionLedgerFixtureFactory.activateRun(context, ledger.recorder, ExecutionLedgerConstants.ENTRY_AGENT_REACT);
        ExecutionLedgerFixtureFactory.createLlmInvocation(
                context, ledger.recorder, "react", 1, ExecutionLedgerConstants.CALL_KIND_ASK_TOOL);

        context.getToolCollection().addTool(new SplitTool());
        TestAgent agent = new TestAgent(context);
        agent.availableTools = context.getToolCollection();

        String modelObservation = agent.executeTool(ExecutionLedgerFixtureFactory.newToolCall(
                "tool-call-split-001", "split_tool", "{}"));

        ExecutionRunDetail detail = ledger.queryService.queryRunDetail(context.getRequestId());
        Assert.assertNotNull(detail);
        Assert.assertEquals(1, detail.getToolInvocations().size());
        ToolInvocationView view = detail.getToolInvocations().get(0);

        // 模型侧：工具预填的紧凑文本原样落 model_content_json。
        Assert.assertEquals("split tool done", modelObservation);
        Assert.assertEquals("split tool done", view.resolveModelContentText());

        // 前端回放侧：完整结构化 JSON 落 tool_result，与模型侧内容不同。
        String toolResult = view.getToolResult();
        Assert.assertNotNull("tool_result 未落库", toolResult);
        Assert.assertNotEquals(view.resolveModelContentText(), toolResult);
        Assert.assertTrue(toolResult.contains("\"files\""));
        Assert.assertTrue(toolResult.contains("a.txt"));
        Assert.assertTrue(toolResult.contains("\"bytes\":42"));
    }

    @Test
    public void ledgerAuditReplacesBinaryMediaWithPlaceholder() {
        ExecutionLedgerFixtureFactory.LedgerTestContext ledger = ExecutionLedgerFixtureFactory.newLedgerTestContext();
        AgentContext context = ExecutionLedgerFixtureFactory.newAgentContext(
                "req-tool-result-image-001", "session-tool-result-image-001", ledger.recorder);
        ExecutionLedgerFixtureFactory.activateRun(context, ledger.recorder, ExecutionLedgerConstants.ENTRY_AGENT_REACT);
        ExecutionLedgerFixtureFactory.createLlmInvocation(
                context, ledger.recorder, "react", 1, ExecutionLedgerConstants.CALL_KIND_ASK_TOOL);

        context.getToolCollection().addTool(new ImageTool());
        TestAgent agent = new TestAgent(context);
        agent.availableTools = context.getToolCollection();

        agent.executeTool(ExecutionLedgerFixtureFactory.newToolCall(
                "tool-call-image-001", "image_tool", "{}"));

        ToolInvocationView view = ledger.queryService.queryRunDetail(context.getRequestId())
                .getToolInvocations().get(0);
        Assert.assertTrue(view.getModelContentJson().contains("[image omitted"));
        Assert.assertFalse(view.getModelContentJson().contains("data:image/png;base64"));
        Assert.assertFalse(view.resolveModelContent().hasMedia());
    }

    @Test
    public void resultTextFallsBackToModelContentWhenToolResultIsMissing() {
        ToolInvocationView view = ToolInvocationView.builder()
                .modelContentJson(ModelContent.of(
                        new TextBlock("split tool done"),
                        new ImageBlock("image/png", "data:image/png;base64,AAAA", null)).toJson())
                .build();

        Assert.assertEquals("split tool done", view.resolveModelContentText());
        Assert.assertEquals("split tool done", view.resolveResultText());
        Assert.assertTrue(view.resolveModelContent().hasMedia());
    }

    /** 预填 modelContent + llmData 走完整 JSON —— 正是投影层接入后的形态。 */
    private static final class SplitTool implements BaseTool {

        @Override
        public String getName() {
            return "split_tool";
        }

        @Override
        public String getDescription() {
            return "验证账本双列的测试工具";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            Map<String, Object> file = new LinkedHashMap<>();
            file.put("name", "a.txt");
            file.put("bytes", 42);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("files", List.of(file));
            return ToolResultPayload.builder()
                    .toolResult(JSON.toJSONString(data))
                    .modelContent(ModelContent.text("split tool done"))
                    .llmData(data)
                    .failed(Boolean.FALSE)
                    .build();
        }
    }

    private static final class TestAgent extends BaseAgent {

        private TestAgent(AgentContext context) {
            setContext(context);
        }

        @Override
        public String step() {
            return "";
        }
    }

    private static final class ImageTool implements BaseTool {

        @Override
        public String getName() {
            return "image_tool";
        }

        @Override
        public String getDescription() {
            return "验证账本媒体审计投影的测试工具";
        }

        @Override
        public Map<String, Object> toParams() {
            return Map.of();
        }

        @Override
        public Object execute(Object input, AgentContext context) {
            return ToolResultPayload.builder()
                    .toolResult("{\"type\":\"image\"}")
                    .modelContent(ModelContent.of(
                            new TextBlock("image read"),
                            new ImageBlock("image/png", "data:image/png;base64,AAAA", null)))
                    .llmData(Map.of("type", "image"))
                    .failed(Boolean.FALSE)
                    .build();
        }
    }
}
