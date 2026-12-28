package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.List;
import java.util.Map;

public class ToolExecutionTruthfulnessTest {

    @Test
    public void okFalseInToolResultIsHardFailureEvenWhenStatusIsSuccess() {
        ToolResultPayload payload = ToolResultPayload.fromData(Map.of(
                "ok", Boolean.FALSE,
                "message", "soft failure"
        ));

        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "bash", payload);

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
    }

    @Test
    public void failureTextInToolResultIsHardFailureEvenWhenStatusIsSuccess() {
        ToolResultPayload payload = ToolResultPayload.fromData(Map.of(
                "ok", Boolean.TRUE,
                "message", "code_execution 403 forbidden"
        ));

        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "code_execution", payload);

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
    }

    @Test
    public void decimalContaining403IsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "metrics", Map.of("sharpe", 1.94034)));
    }

    @Test
    public void lineNumberContaining403IsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "content", "403 | borderWidth:2"));
    }

    @Test
    public void counterContaining403IsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "stdout", "unique 403 raw bytes"));
    }

    @Test
    public void hashContaining403IsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "data", "a8a40369308a6517"));
    }

    @Test
    public void bareMetaStatusIsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "stdout", "meta:403"));
    }

    @Test
    public void httpVersionResponseLineIsHttp403() {
        assertFailed(Map.of("ok", Boolean.TRUE, "message", "HTTP/1.1 403 Forbidden"));
    }

    @Test
    public void plainHttp403IsHttp403() {
        assertFailed(Map.of("ok", Boolean.TRUE, "error", "HTTP 403 Forbidden"));
    }

    @Test
    public void structuredStatusCodeIsHttp403() {
        assertFailed(Map.of("status", 403));
    }

    @Test
    public void rawJsonStatusIsHttp403() {
        assertFailedRaw("{\"status\":403}");
    }

    @Test
    public void rawStatusTextIsHttp403() {
        assertFailedRaw("status: 403");
    }

    @Test
    public void rawHttpResponseLineIsHttp403() {
        assertFailedRaw("HTTP/1.1 403 Forbidden");
    }

    @Test
    public void pageTitleContaining403IsNotHttp403() {
        assertNotFailedRaw("\"title\":\"# 403\"");
    }

    @Test
    public void curlRaw403WithAccessDeniedIsHttp403() {
        assertFailed(Map.of("ok", Boolean.TRUE, "stdout",
                "https://x 403 text/html 400  Access Denied"));
    }

    @Test
    public void accessDeniedWithout403IsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "stdout", "Access Denied"));
    }

    @Test
    public void nestedPayloadStatusIsNotHttp403() {
        // 抓网页/搜索的返回体里带 status:403 是数据，不是本次调用失败。
        assertNotFailed(Map.of("ok", Boolean.TRUE, "body", Map.of("status", 403)));
    }

    @Test
    public void nestedPayloadStatusTextIsNotHttp403() {
        assertNotFailed(Map.of("ok", Boolean.TRUE, "results", Map.of("status", "403")));
    }

    @Test
    public void nestedStatusWithExplicitFailureStillFails() {
        assertFailed(Map.of("ok", Boolean.TRUE, "body", Map.of("ok", Boolean.FALSE, "status", 403)));
    }

    @Test
    public void webSearchHitContainingHttp403IsNotAFailure() {
        assertSearchNotFailed(Map.of(
                "tool", "web_search",
                "ok", Boolean.TRUE,
                "query", "http status",
                "hits", List.of(Map.of(
                        "title", "HTTP 403 Forbidden",
                        "url", "https://example.com/403",
                        "snippet", "This page explains HTTP/1.1 403 responses."
                ))
        ));
    }

    @Test
    public void webSearchNestedOkFalseContentIsNotAFailure() {
        assertSearchNotFailed(Map.of(
                "tool", "web_search",
                "ok", Boolean.TRUE,
                "hits", List.of(Map.of(
                        "title", "JSON example",
                        "snippet", "{\"ok\":false}"
                ))
        ));
    }

    @Test
    public void webSearchTopLevel403StillFails() {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null,
                "web_search",
                ToolResultPayload.fromData(Map.of("tool", "web_search", "status", 403))
        );

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertTrue(normalized.getErrorMsg().contains("HTTP 403"));
    }

    @Test
    public void webFetchReaderFallbackSuccessWithOriginalError403IsNotAFailure() {
        assertFetchNotFailed(Map.of(
                "tool", "web_fetch",
                "ok", Boolean.TRUE,
                "url", "https://console.groq.com/docs/billing-faqs",
                "status", 200,
                "contentSource", "exa",
                "content", "GroqCloud billing FAQ content",
                "metadata", Map.of(
                        "readerFallback", Boolean.TRUE,
                        "provider", "exa",
                        "originalError", Map.of(
                                "statusCode", 403,
                                "errorCode", "HTTP_FORBIDDEN",
                                "stage", "download",
                                "message", "目标网页返回 HTTP 403 Forbidden"
                        )
                )
        ));
    }

    @Test
    public void webFetchReaderFallbackSuccessWithOriginalConnectionErrorIsNotAFailure() {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null,
                "web_fetch",
                ToolResultPayload.fromData(Map.of(
                        "tool", "web_fetch",
                        "ok", Boolean.TRUE,
                        "status", 200,
                        "contentSource", "exa",
                        "content", "Cohere rate limits content",
                        "metadata", Map.of(
                                "readerFallback", Boolean.TRUE,
                                "provider", "exa",
                                "originalError", Map.of(
                                        "statusCode", 502,
                                        "errorCode", "CONNECTION_FAILED",
                                        "stage", "download",
                                        "message", "网页连接失败"
                                )
                        )
                ))
        );

        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
    }

    @Test
    public void webFetchContentContainingHttp403IsNotAFailure() {
        assertFetchNotFailed(Map.of(
                "tool", "web_fetch",
                "ok", Boolean.TRUE,
                "status", 200,
                "content", "When a site returns HTTP/1.1 403 Forbidden, try another source.",
                "metadata", Map.of("originalError", Map.of("message", "HTTP 403"))
        ));
    }

    @Test
    public void webFetchTopLevelOkFalseStillFails() {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null,
                "web_fetch",
                ToolResultPayload.fromData(Map.of(
                        "tool", "web_fetch",
                        "ok", Boolean.FALSE,
                        "error", "web_fetch 失败：页面抓取失败"
                ))
        );

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertTrue(normalized.getErrorMsg().contains("页面抓取失败"));
    }

    @Test
    public void webFetchTopLevelStatus403StillFails() {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null,
                "web_fetch",
                ToolResultPayload.fromData(Map.of("tool", "web_fetch", "status", 403))
        );

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertTrue(normalized.getErrorMsg().contains("HTTP 403"));
    }

    @Test
    public void webFetchFailurePayloadRemainsFailed() {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null,
                "web_fetch",
                ToolResultPayload.failureFrom(
                        "web_fetch 失败：HTTP 502",
                        Map.of("tool", "web_fetch", "message", "网页连接失败")
                )
        );

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertTrue(normalized.getErrorMsg().contains("HTTP 502"));
    }

    @Test
    public void shellNonZeroExitIsBusinessResultNotToolFailure() {
        // 断言失败 / grep 无命中：退出码 1 是业务结果，账本记成功。
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "exec_command", ToolResultPayload.fromData(Map.of(
                        "tool", "exec_command",
                        "ok", Boolean.TRUE,
                        "status", "exited",
                        "exit_code", 1,
                        "output", "1 failed, 9 passed")));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNull(normalized.getErrorMsg());
        Assert.assertTrue(normalized.getModelContent().text().contains("exit_code: 1"));

        // 历史行 ok=false + 已知退出码同样不升级失败；输出里的失败文案是数据。
        ToolResultPayload legacy = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "write_stdin", ToolResultPayload.fromData(Map.of(
                        "tool", "write_stdin",
                        "ok", Boolean.FALSE,
                        "status", "idle",
                        "command_status", "done",
                        "command_exit_code", 1,
                        "output", "connection failed, HTTP 403 Forbidden")));
        Assert.assertNotEquals(Boolean.TRUE, legacy.getFailed());
        Assert.assertNull(legacy.getErrorMsg());
    }

    @Test
    public void shellChannelFailuresStillFail() {
        // 超时被杀、退出码未知、会话丢失、同步失败仍是工具失败。
        assertShellFailed(Map.of(
                "tool", "exec_command", "ok", Boolean.FALSE, "status", "exited",
                "exit_code", -1, "timed_out", true, "output", ""));
        assertShellFailed(Map.of(
                "tool", "exec_command", "ok", Boolean.FALSE, "status", "exited",
                "command_status", "unknown", "output", "killed"));
        assertShellFailed(Map.of(
                "tool", "write_stdin", "ok", Boolean.FALSE, "status", "lost",
                "output", ""));
        assertShellFailed(Map.of(
                "tool", "exec_command", "ok", Boolean.FALSE, "status", "exited",
                "exit_code", 0, "sync_warning", "workspace sync failed",
                "output", "done"));
    }

    @Test
    public void codeExecutionAssertionIsBusinessResultNotToolFailure() {
        // assert 1 == 2：退出码 1 是业务结果，账本记成功，模型仍拿到
        // stdout/stderr 与 exit_code；traceback 里的失败文案是数据。
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "code_execution", ToolResultPayload.fromData(Map.of(
                        "tool", "code_execution",
                        "ok", Boolean.TRUE,
                        "status", "error",
                        "error_type", "runtime",
                        "exit_code", 1,
                        "stdout", "before assert",
                        "stderr", "Traceback (most recent call last):\nAssertionError: connection failed")));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNull(normalized.getErrorMsg());
        Assert.assertTrue(normalized.getModelContent().text().contains("before assert"));
        Assert.assertTrue(normalized.getModelContent().text().contains("AssertionError"));
        Assert.assertTrue(normalized.getModelContent().text().contains("exit_code: 1"));

        // 历史行 ok=false + 已知退出码同样不升级失败。
        ToolResultPayload legacy = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "code_execution", ToolResultPayload.fromData(Map.of(
                        "tool", "code_execution",
                        "ok", Boolean.FALSE,
                        "status", "error",
                        "exit_code", 1,
                        "stdout", "",
                        "stderr", "AssertionError")));
        Assert.assertNotEquals(Boolean.TRUE, legacy.getFailed());
        Assert.assertNull(legacy.getErrorMsg());
    }

    @Test
    public void codeExecutionChannelFailuresStillFail() {
        // 超时、权限拒绝、同步冲突、边车内部错误、无退出码证据的 ok=false 仍爆红。
        assertCodeExecutionFailed(Map.of(
                "tool", "code_execution", "ok", Boolean.FALSE, "status", "timeout",
                "error_type", "timeout", "error", "timed out", "stdout", "", "stderr", ""));
        assertCodeExecutionFailed(Map.of(
                "tool", "code_execution", "ok", Boolean.FALSE, "status", "error",
                "error_type", "permission", "exit_code", 1,
                "error", "workspace write denied", "stdout", "", "stderr", "denied"));
        assertCodeExecutionFailed(Map.of(
                "tool", "code_execution", "ok", Boolean.FALSE, "status", "error",
                "error_type", "workspace_sync", "exit_code", 1,
                "error", "WORKSPACE_SYNC_CONFLICT", "stdout", "", "stderr", ""));
        assertCodeExecutionFailed(Map.of(
                "tool", "code_execution", "ok", Boolean.FALSE, "status", "error",
                "error", "sidecar exploded", "stdout", "", "stderr", ""));
    }

    private static void assertCodeExecutionFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "code_execution", ToolResultPayload.fromData(data));
        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
    }

    private static void assertShellFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, String.valueOf(data.get("tool")),
                ToolResultPayload.fromData(data));
        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
        Assert.assertFalse(normalized.getErrorMsg().contains("ok=false"));
    }

    @Test
    public void bashFailureSummaryIncludesStderr() {
        Map<String, Object> data = Map.of(
                "ok", Boolean.FALSE,
                "stderr", "Traceback (most recent call last):\n"
                        + "  File \"/home/user/workspace/run.py\", line 1\n"
                        + "IndentationError: unexpected indent"
        );

        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "bash", ToolResultPayload.fromData(data));

        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertTrue(normalized.getErrorMsg().contains("IndentationError"));
    }

    @Test
    public void tmpFileNotFoundFailureAddsPersistenceHint() {
        Map<String, Object> data = Map.of(
                "ok", Boolean.FALSE,
                "stderr", "FileNotFoundError: [Errno 2] No such file or directory: '/tmp/report.txt'"
        );

        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "bash", ToolResultPayload.fromData(data));

        Assert.assertTrue(normalized.getErrorMsg().contains("FileNotFoundError"));
        Assert.assertTrue(normalized.getErrorMsg().contains("/home/user/workspace"));
    }

    private static void assertFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "tool", ToolResultPayload.fromData(data));
        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
    }

    private static void assertNotFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "tool", ToolResultPayload.fromData(data));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
    }

    private static void assertFailedRaw(String raw) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "tool", ToolResultPayload.fromData(raw));
        Assert.assertEquals(Boolean.TRUE, normalized.getFailed());
        Assert.assertNotNull(normalized.getErrorMsg());
    }

    private static void assertNotFailedRaw(String raw) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "tool", ToolResultPayload.fromData(raw));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
    }

    private static void assertSearchNotFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "web_search", ToolResultPayload.fromData(data));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
    }

    private static void assertFetchNotFailed(Map<String, Object> data) {
        ToolResultPayload normalized = ToolExecutionPipeline.normalizeToolResultPayload(
                null, "web_fetch", ToolResultPayload.fromData(data));
        Assert.assertNotEquals(Boolean.TRUE, normalized.getFailed());
    }
}
