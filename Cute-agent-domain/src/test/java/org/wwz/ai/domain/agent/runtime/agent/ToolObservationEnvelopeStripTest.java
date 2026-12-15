package org.wwz.ai.domain.agent.runtime.agent;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.runtime.tool.ToolObservationSerializer;
import org.wwz.ai.domain.agent.runtime.tool.ToolResultPayload;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * L0 信封剥离：模型通道不出现 tool/ok，账本通道与失败判定保持原样。
 */
public class ToolObservationEnvelopeStripTest {

    @Test
    public void modelPayloadStripsInjectedEnvelopeButLedgerKeepsIt() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("models", java.util.List.of("sales_order"));
        ToolResultPayload payload = ToolResultPayload.okData("list_data_sources", fields);

        Assert.assertEquals(Boolean.TRUE, payload.getEnveloped());
        String modelText = ToolObservationSerializer.serializeModelPayload(payload);
        Assert.assertFalse(modelText.contains("\"tool\""));
        Assert.assertFalse(modelText.contains("\"ok\""));
        Assert.assertTrue(modelText.contains("sales_order"));

        String ledgerText = ToolObservationSerializer.serializePayload(payload);
        Assert.assertTrue(ledgerText.contains("\"tool\":\"list_data_sources\""));
        Assert.assertTrue(ledgerText.contains("\"ok\":true"));
    }

    @Test
    public void softFailEnvelopeIsStrippedButBusinessFieldsStay() {
        Map<String, Object> fields = new LinkedHashMap<>();
        fields.put("hint", "换个关键词");
        ToolResultPayload payload = ToolResultPayload.softFailData("recall_schema", fields);

        String modelText = ToolObservationSerializer.serializeModelPayload(payload);
        Assert.assertFalse(modelText.contains("\"ok\""));
        Assert.assertFalse(modelText.contains("\"tool\""));
        Assert.assertTrue(modelText.contains("换个关键词"));
    }

    @Test
    public void plainMapWithSameBusinessKeysIsNotStripped() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("tool", "remote_search");
        data.put("ok", "accepted-by-upstream");

        ToolResultPayload payload = ToolResultPayload.fromData(data);

        Assert.assertEquals(Boolean.FALSE, payload.getEnveloped());
        Assert.assertTrue(ToolObservationSerializer.serializeModelPayload(payload)
                .contains("\"tool\":\"remote_search\""));
    }

    @Test
    public void softFailStillReadsAsFailureBeforeStripping() {
        ToolResultPayload payload = ToolResultPayload.softFailData("recall_schema", Map.of());

        Assert.assertNotNull(ToolExecutionPipeline.toolFailureSignal("recall_schema", payload.getLlmData(), null));
    }
}
