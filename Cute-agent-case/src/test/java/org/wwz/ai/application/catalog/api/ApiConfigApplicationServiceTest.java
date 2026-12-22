package org.wwz.ai.application.catalog.api;

import org.junit.Assert;
import org.junit.Test;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.domain.agent.catalog.model.AiClientApiConfig;
import org.wwz.ai.domain.agent.catalog.model.CatalogModel;
import org.wwz.ai.domain.agent.catalog.port.IAiClientApiConfigRepository;
import org.wwz.ai.domain.agent.catalog.port.ICatalogModelRuntimePort;
import org.wwz.ai.types.enums.ResponseCode;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

public class ApiConfigApplicationServiceTest {

    @Test
    public void responsesApiRequiresResponsesPath() {
        ApiConfigApplicationService service = new ApiConfigApplicationService(
                new InMemoryApiRepository(), new NoRuntime());

        ApplicationResult<Boolean> result = service.create(new ApiConfigCommand(
                null, "api-responses", "https://api.example.com", "key",
                "/v1/chat/completions", "responses", null, null, 1));

        Assert.assertEquals(ResponseCode.ILLEGAL_PARAMETER.getCode(), result.code());
        Assert.assertTrue(result.info().contains("responsesPath"));
    }

    @Test
    public void legacyBlankProtocolStaysNullAndDefaultsToResponses() {
        InMemoryApiRepository repository = new InMemoryApiRepository();
        ApiConfigApplicationService service = new ApiConfigApplicationService(
                repository, new NoRuntime());

        ApplicationResult<Boolean> result = service.create(new ApiConfigCommand(
                null, "api-legacy", "https://api.example.com", "key",
                "/v1/chat/completions", null, "/v1/responses", null, 1));

        Assert.assertEquals(ResponseCode.SUCCESS.getCode(), result.code());
        Assert.assertNull(repository.inserted.getApiMode());
    }

    @Test
    public void protocolChangeInvalidatesResponsesProbeState() {
        InMemoryApiRepository repository = new InMemoryApiRepository();
        repository.findByIdValue = AiClientApiConfig.builder()
                .id(1L)
                .apiId("api-1")
                .apiMode("chat_completions")
                .responsesPath(null)
                .status(1)
                .build();
        ApiConfigApplicationService service = new ApiConfigApplicationService(
                repository, new NoRuntime());

        service.updateById(new ApiConfigCommand(
                1L, "api-1", "https://api.example.com", "key",
                "/v1/chat/completions", "responses", "/v1/responses", null, 1));

        Assert.assertNotNull(repository.findByIdValue);
        Assert.assertEquals("responses", repository.updated.getApiMode());
    }

    @Test
    public void updateMissingRecordReportsNotFoundForFrontendFallback() {
        ApiConfigApplicationService service = new ApiConfigApplicationService(
                new InMemoryApiRepository(), new NoRuntime());

        ApplicationResult<Boolean> result = service.updateByApiId(new ApiConfigCommand(
                null, "api-gone", "https://api.example.com", "key",
                "/v1/chat/completions", "chat_completions", null, null, 1));

        Assert.assertEquals(ResponseCode.UN_ERROR.getCode(), result.code());
        Assert.assertTrue(result.info().contains("未找到"));
    }

    @Test
    public void updateContractViolationIsIllegalParameterNotUnknownFailure() {
        InMemoryApiRepository repository = new InMemoryApiRepository();
        repository.findByIdValue = AiClientApiConfig.builder()
                .id(1L).apiId("api-1").apiMode("chat_completions").status(1).build();
        ApiConfigApplicationService service = new ApiConfigApplicationService(
                repository, new NoRuntime());

        ApplicationResult<Boolean> result = service.updateById(new ApiConfigCommand(
                1L, "api-1", "https://api.example.com", "key",
                "/v1/chat/completions", "responses", null, null, 1));

        Assert.assertEquals(ResponseCode.ILLEGAL_PARAMETER.getCode(), result.code());
        Assert.assertTrue(result.info().contains("responsesPath"));
    }

    private static final class NoRuntime implements ICatalogModelRuntimePort {
        @Override public List<CatalogModel> listUserSelectableModels() { return List.of(); }
        @Override public void invalidateAll() { }
    }

    private static final class InMemoryApiRepository implements IAiClientApiConfigRepository {
        private AiClientApiConfig inserted;
        private AiClientApiConfig updated;
        private AiClientApiConfig findByIdValue;
        private final List<AiClientApiConfig> rows = new ArrayList<>();

        @Override public boolean insert(AiClientApiConfig config) {
            inserted = config;
            rows.add(config);
            return true;
        }

        @Override public boolean updateById(AiClientApiConfig config) {
            updated = config;
            findByIdValue = config;
            return true;
        }

        @Override public boolean updateByApiId(AiClientApiConfig config) { updated = config; return true; }
        @Override public boolean deleteById(Long id) { return true; }
        @Override public boolean deleteByApiId(String apiId) { return true; }
        @Override public Optional<AiClientApiConfig> findById(Long id) { return Optional.ofNullable(findByIdValue); }
        @Override public Optional<AiClientApiConfig> findByApiId(String apiId) {
            return rows.stream().filter(row -> row.getApiId().equals(apiId)).findFirst();
        }
        @Override public List<AiClientApiConfig> findEnabled(int limit) { return List.copyOf(rows); }
        @Override public List<AiClientApiConfig> findAll(int offset, int limit) { return List.copyOf(rows); }
    }
}
