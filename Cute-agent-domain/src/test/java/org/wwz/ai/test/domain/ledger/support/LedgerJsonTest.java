package org.wwz.ai.test.domain.ledger.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.domain.agent.ledger.support.LedgerJson;

public class LedgerJsonTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Test
    public void validObjectPassesThrough() throws Exception {
        String raw = "{\"url\":\"https://example.com\",\"count\":3}";

        JsonNode node = MAPPER.readTree(LedgerJson.ensureJsonObject(raw));

        Assert.assertEquals("https://example.com", node.get("url").asText());
        Assert.assertEquals(3, node.get("count").asInt());
    }

    @Test
    public void invalidSummaryBecomesValidJsonWrapper() throws Exception {
        JsonNode node = MAPPER.readTree(
                LedgerJson.ensureJsonObject("{url=https://example.com, count=3}"));

        Assert.assertTrue(node.isObject());
        Assert.assertTrue(node.get("_invalid").asBoolean());
        Assert.assertTrue(node.get("_raw").asText().contains("url=https://example.com"));
    }

    @Test
    public void nonObjectJsonIsWrappedInsteadOfDropped() throws Exception {
        JsonNode node = MAPPER.readTree(LedgerJson.ensureJsonObject("[1,2,3]"));

        Assert.assertTrue(node.isObject());
        Assert.assertEquals(3, node.get("_value").size());
    }

}
