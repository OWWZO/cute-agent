package org.wwz.ai.test.domain;

import com.alibaba.fastjson.JSON;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 工具结果序列化契约的单元测试。
 */
public class ToolObservationSerializerTest {

    @Test
    public void successStringPassesThrough() {
        Assert.assertEquals("plain ok", ToolObservationSerializer.serializeSuccess("plain ok"));
    }

    @Test
    public void successObjectBecomesJson() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", "code_execution");
        data.put("ok", true);
        data.put("produced_files", List.of(Map.of("file_name", "a.pdf")));

        String serialized = ToolObservationSerializer.serializeSuccess(data);
        Assert.assertTrue(serialized.contains("\"tool\":\"code_execution\""));
        Assert.assertTrue(serialized.contains("\"ok\":true"));
        Assert.assertTrue(serialized.contains("a.pdf"));
    }

    @Test
    public void failureWithStringDetailKeepsDiagnostics() {
        String serialized = ToolObservationSerializer.serializeFailure(
                "boom", "java.lang.IllegalStateException: bad state\n\tat x.y", 4000);

        Map<String, Object> parsed = JSON.parseObject(serialized);
        Assert.assertEquals(Boolean.FALSE, parsed.get("tool_ok"));
        Assert.assertEquals("boom", parsed.get("error"));
        Assert.assertTrue(String.valueOf(parsed.get("detail")).contains("IllegalStateException"));
    }

    @Test
    public void failureWithDetailBecomesToolOkJson() {
        Map<String, Object> detail = Map.of("code", 400, "reason", "bad input");
        String serialized = ToolObservationSerializer.serializeFailure("boom", detail);
        Assert.assertTrue(serialized.contains("\"tool_ok\":false"));
        Assert.assertTrue(serialized.contains("\"error\":\"boom\""));
        Assert.assertTrue(serialized.contains("bad input"));
    }

    @Test
    public void failurePayloadWithoutDetailKeepsStructuredError() {
        ToolResultPayload payload = ToolResultPayload.failureFrom("network down", null);

        Assert.assertTrue(payload.getLlmData() instanceof Map<?, ?>);
        String serialized = ToolObservationSerializer.serializePayload(payload);
        Assert.assertTrue(serialized.contains("\"tool_ok\":false"));
        Assert.assertTrue(serialized.contains("tool_error"));
        Assert.assertTrue(serialized.contains("network down"));
    }

    @Test
    public void failureWithoutDetailUsesErrorPrefix() {
        Assert.assertEquals("Error: network down", ToolObservationSerializer.serializeFailure("network down", null));
    }

    @Test
    public void oversizedJsonIsCutToCapWithNotice() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("content", "x".repeat(500_000));

        String serialized = ToolObservationSerializer.serializeSuccess(data, 4096);

        Assert.assertEquals(4096, serialized.length());
        Assert.assertTrue(serialized.startsWith("{\"content\":\""));
        Assert.assertTrue(serialized.endsWith(ToolObservationSerializer.TRUNCATION_NOTICE));
    }

    @Test
    public void jsonUnderCapStaysByteIdenticalToDefaultSerializer() {
        Map<String, Object> data = Map.of("tool", "code_execution", "ok", true);

        Assert.assertEquals(JSON.toJSONString(data),
                ToolObservationSerializer.serializeSuccess(data, ToolObservationSerializer.DEFAULT_LLM_TOOL_STRING_CAP));
    }

    @Test
    public void truncateAppendsNotice() {
        String body = "a".repeat(400);
        // cap 必须大于提示长度，否则走的是「直接截到 cap」分支（见 truncateForLlm）。
        int cap = ToolObservationSerializer.TRUNCATION_NOTICE.length() + 120;
        String truncated = ToolObservationSerializer.truncateForLlm(body, cap);
        Assert.assertTrue(truncated.endsWith(ToolObservationSerializer.TRUNCATION_NOTICE));
        Assert.assertEquals(cap, truncated.length());
        Assert.assertTrue(truncated.startsWith("aaa"));
    }

    @Test
    public void payloadFromDataSerializesViaCentralPath() {
        Map<String, Object> data = Map.of("tool", "code_execution", "ok", true);
        ToolResultPayload payload = ToolResultPayload.fromData(data);
        Assert.assertNull(payload.getModelContent());
        String observation = ToolObservationSerializer.serializePayload(payload);
        Assert.assertTrue(observation.contains("code_execution"));
        Assert.assertTrue(observation.contains("\"ok\":true") || observation.contains("\"ok\": true"));
    }

    @Test
    public void payloadWithPresetObservationIsNotForCentralOnlyPath() {
        ToolResultPayload payload = ToolResultPayload.text("already crafted");
        // text() 预填 modelContent；BaseAgent 应保留。serializePayload 在未预填时才被调用。
        Assert.assertEquals("already crafted", payload.getModelContent().text());
    }
}
