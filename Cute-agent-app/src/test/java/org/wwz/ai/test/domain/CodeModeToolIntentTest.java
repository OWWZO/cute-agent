package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.CuteRuntimeDependencies;
import org.wwz.ai.domain.agent.runtime.agent.AgentContext;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeExecutorPort;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeFailure;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeRequest;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeResult;
import org.wwz.ai.domain.agent.runtime.tool.codemode.CodeModeTool;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;
import org.wwz.ai.types.agent.config.CodeModeProperties;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

public class CodeModeToolIntentTest {

    @Test
    public void descriptionTeachesWorkspaceObjectArguments() {
        String description = new CodeModeTool(null).getDescription();
        Assert.assertTrue(description.contains("writeText({ path, content })"));
        Assert.assertTrue(description.contains("writeBytes({ path, base64 })"));
        Assert.assertTrue(description.contains("writeCsv({ path, columns, rows })"));
    }

    @Test
    public void descriptionStaysWithinCodeModeBoundary() {
        String description = new CodeModeTool(null).getDescription();
        Assert.assertFalse(description.contains("--session"));
        Assert.assertFalse(description.contains("--tab-id"));
        Assert.assertFalse(description.contains("替代"));
        Assert.assertTrue(description.contains("code_execution"));
        Assert.assertTrue(description.contains("workspace_read"));
    }

    @Test
    public void intentDoesNotEnterCodeModeRequest() {
        AtomicReference<CodeModeRequest> captured = new AtomicReference<>();
        CodeModeExecutorPort executor = (request, context) -> {
            captured.set(request);
            return CodeModeResult.success(
                    Map.of("ok", true), List.of(), 1, List.of(), 0, null, List.of(), 0, false);
        };
        CodeModeProperties properties = new CodeModeProperties();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .codeModeProperties(properties)
                .codeModeExecutorPort(executor)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-code-mode-intent")
                .sessionId("session-code-mode-intent")
                .runtimeDependencies(dependencies)
                .build();

        new CodeModeTool(properties).execute(Map.of(
                "intent", "批量读取商品页库存",
                "source", "async function main() { return { ok: true }; }"
        ), context);

        Assert.assertNotNull(captured.get());
        Assert.assertFalse(JSON.toJSONString(captured.get()).contains("\"intent\""));
    }

    @Test
    public void internalFailuresDoNotFlipOuterStatus() {
        CodeModeExecutorPort executor = (request, context) -> CodeModeResult.success(
                Map.of("ok", true), List.of(), 5, List.of(), 2, null,
                List.of(CodeModeFailure.builder()
                        .capability("browser")
                        .args("--session xhs tab list")
                        .error("opencli_execution_failed")
                        .build()),
                1, false);
        CodeModeProperties properties = new CodeModeProperties();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .codeModeProperties(properties)
                .codeModeExecutorPort(executor)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-code-mode-failures")
                .sessionId("session-code-mode-failures")
                .runtimeDependencies(dependencies)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new CodeModeTool(properties).execute(Map.of(
                "intent", "批量读取商品页库存",
                "source", "async function main() { return { ok: true }; }"
        ), context);

        Assert.assertEquals(Boolean.FALSE, payload.getFailed());
        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(Boolean.TRUE, data.get("ok"));
        Assert.assertEquals(1, data.get("failed_calls"));
        Assert.assertNull(data.get("failures_truncated"));
    }

    @Test
    public void reportsTrueFailureCountAndTruncationFlag() {
        List<CodeModeFailure> sample = new java.util.ArrayList<>();
        for (int i = 0; i < 20; i++) {
            sample.add(CodeModeFailure.builder()
                    .capability("browser")
                    .args("cmd " + i)
                    .error("failed " + i)
                    .build());
        }
        CodeModeExecutorPort executor = (request, context) -> CodeModeResult.success(
                Map.of("ok", true), List.of(), 5, List.of(), 25, null, sample, 25, true);
        CodeModeProperties properties = new CodeModeProperties();
        CuteRuntimeDependencies dependencies = CuteRuntimeDependencies.builder()
                .codeModeProperties(properties)
                .codeModeExecutorPort(executor)
                .build();
        AgentContext context = AgentContext.builder()
                .requestId("req-code-mode-truncated")
                .sessionId("session-code-mode-truncated")
                .runtimeDependencies(dependencies)
                .build();

        ToolResultPayload payload = (ToolResultPayload) new CodeModeTool(properties).execute(Map.of(
                "intent", "批量读取商品页库存",
                "source", "async function main() { return { ok: true }; }"
        ), context);

        Map<?, ?> data = (Map<?, ?>) payload.getLlmData();
        Assert.assertEquals(25, data.get("failed_calls"));
        Assert.assertEquals(Boolean.TRUE, data.get("failures_truncated"));
        Assert.assertEquals(20, ((List<?>) data.get("failures")).size());
    }
}
