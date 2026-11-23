package org.wwz.ai.test.dao;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.api.dto.AiClientApiRequestDTO;
import org.wwz.ai.api.dto.AiClientApiResponseDTO;
import org.wwz.ai.api.dto.AiClientModelRequestDTO;
import org.wwz.ai.api.dto.AiClientModelResponseDTO;

import java.nio.file.Files;
import java.nio.file.Path;

public class AiClientProtocolMigrationTest {

    @Test
    public void migrationAddsProtocolAndProbeColumnsWithSafeDefaults() throws Exception {
        Path migration = Path.of("db/migrations/20261122_dual_llm_mcp_streaming.sql");
        if (!Files.exists(migration)) {
            migration = Path.of("..", "db", "migrations",
                    "20261122_dual_llm_mcp_streaming.sql");
        }
        String sql = Files.readString(migration);

        Assert.assertTrue(sql.contains("api_mode"));
        Assert.assertTrue(sql.contains("responses_path"));
        Assert.assertTrue(sql.contains("responses_probe_status"));
        Assert.assertTrue(sql.contains("DEFAULT 'chat_completions'"));
        Assert.assertTrue(sql.contains("NOT_CHECKED"));
    }

    @Test
    public void adminDtosExposeOptionalProtocolAndProbeFields() {
        AiClientApiRequestDTO api = new AiClientApiRequestDTO();
        api.setApiMode("responses");
        api.setResponsesPath("/v1/responses");
        AiClientModelRequestDTO model = new AiClientModelRequestDTO();
        model.setResponsesProbeStatus("PASSED");
        AiClientApiResponseDTO apiResponse = AiClientApiResponseDTO.builder()
                .apiMode("responses")
                .responsesPath("/v1/responses")
                .build();
        AiClientModelResponseDTO modelResponse = AiClientModelResponseDTO.builder()
                .responsesProbeStatus("PASSED")
                .responsesProbeError(null)
                .build();

        Assert.assertEquals("responses", api.getApiMode());
        Assert.assertEquals("/v1/responses", api.getResponsesPath());
        Assert.assertEquals("PASSED", model.getResponsesProbeStatus());
        Assert.assertEquals("responses", apiResponse.getApiMode());
        Assert.assertEquals("/v1/responses", apiResponse.getResponsesPath());
        Assert.assertEquals("PASSED", modelResponse.getResponsesProbeStatus());
        Assert.assertNull(modelResponse.getResponsesProbeError());
    }
}
