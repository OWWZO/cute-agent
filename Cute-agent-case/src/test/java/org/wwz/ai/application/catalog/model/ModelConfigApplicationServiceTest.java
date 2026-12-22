package org.wwz.ai.application.catalog.model;

import org.junit.Assert;
import org.junit.Test;
import org.mockito.Mockito;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.model.CatalogModel;
import org.wwz.ai.domain.agent.catalog.model.ModelConnectionTestResult;
import org.wwz.ai.domain.agent.catalog.port.IAiClientModelConfigRepository;
import org.wwz.ai.domain.agent.catalog.port.ICatalogModelRuntimePort;
import org.wwz.ai.domain.agent.catalog.port.IModelConnectionTestPort;
import org.wwz.ai.domain.agent.catalog.port.IResponsesModelProbePort;

import java.util.List;
import java.util.Optional;

public class ModelConfigApplicationServiceTest {

    @Test
    public void shouldRejectDuplicateModelIdBeforeAdminInsert() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder().modelId("model-1").build();
        repository.matches = List.of(repository.existing);
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        ApplicationResult<Boolean> result = service.create(new ModelConfigCommand(
                null, "model-1", "api-1", "Model", "openai", "default", 0, 4096, 1));

        Assert.assertEquals("0002", result.code());
        Assert.assertFalse(result.data());
        Assert.assertNull(repository.inserted);
    }

    @Test
    public void shouldRejectChangingModelIdToAnotherRecordsId() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder().id(2L).modelId("model-b").build();
        repository.matches = List.of(AiClientModelConfig.builder().id(1L).modelId("model-a").build());
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        ApplicationResult<Boolean> result = service.updateById(new ModelConfigCommand(
                2L, "model-a", "api-1", "Model B", "openai", "default", 0, 4096, 1));

        Assert.assertEquals("0002", result.code());
        Assert.assertNull(repository.updated);
    }

    @Test
    public void responsesProbePersistsModelLevelStatusAndGate() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .responsesProbeStatus("NOT_CHECKED")
                .build();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());
        IResponsesModelProbePort probe = Mockito.mock(IResponsesModelProbePort.class);
        Mockito.when(probe.probe("__db_binding__:1"))
                .thenReturn(new ModelConnectionTestResult(true, 12, "ok"));
        setField(service, "responsesProbePort", probe);

        var result = service.probeResponsesById(1L);

        Assert.assertEquals("PASSED", result.data().status());
        Assert.assertEquals("PASSED", repository.updated.getResponsesProbeStatus());
        Assert.assertTrue(ModelConfigApplicationService.isSelectable(repository.updated));
    }

    @Test
    public void failedResponsesProbeBlocksOnlyThatModel() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .build();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());
        IResponsesModelProbePort probe = Mockito.mock(IResponsesModelProbePort.class);
        Mockito.when(probe.probe("__db_binding__:1"))
                .thenReturn(new ModelConnectionTestResult(false, 9, "401 unauthorized"));
        setField(service, "responsesProbePort", probe);

        service.probeResponsesById(1L);

        Assert.assertEquals("FAILED", repository.updated.getResponsesProbeStatus());
        Assert.assertFalse(ModelConfigApplicationService.isSelectable(repository.updated));
    }

    @Test
    public void chatCompletionsModelWithEmptyProbeStatusRemainsSelectable() {
        AiClientModelConfig model = AiClientModelConfig.builder().modelId("chat-model").build();

        Assert.assertTrue(ModelConfigApplicationService.isSelectable("chat_completions", model));
    }

    @Test
    public void createFillsProbeStatusWhenAdminOmitsIt() {
        Repository repository = new Repository();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        ApplicationResult<Boolean> result = service.create(new ModelConfigCommand(
                null, "model-new", "api-1", "Model", "openai", "default", 0, 4096, 1,
                null, null, null));

        Assert.assertEquals("0000", result.code());
        Assert.assertEquals("NOT_CHECKED", repository.inserted.getResponsesProbeStatus());
        Assert.assertNull(repository.inserted.getResponsesProbeAt());
        Assert.assertNull(repository.inserted.getResponsesProbeError());
    }

    @Test
    public void createIgnoresClientSuppliedProbeResult() {
        Repository repository = new Repository();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        service.create(new ModelConfigCommand(
                null, "model-new", "api-1", "Model", "openai", "default", 0, 4096, 1,
                "PASSED", java.time.LocalDateTime.now(), null));

        Assert.assertEquals("NOT_CHECKED", repository.inserted.getResponsesProbeStatus());
        Assert.assertNull(repository.inserted.getResponsesProbeAt());
    }

    @Test
    public void updateKeepsExistingProbeResult() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .responsesProbeStatus("PASSED")
                .responsesProbeAt(java.time.LocalDateTime.of(2026, 11, 20, 10, 0))
                .responsesProbeError(null)
                .build();
        repository.matches = List.of(repository.existing);
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        service.updateById(new ModelConfigCommand(
                1L, "model-1", "api-1", "Renamed", "openai", "default", 0, 8192, 1,
                null, null, null));

        Assert.assertEquals("PASSED", repository.updated.getResponsesProbeStatus());
        Assert.assertEquals("api-1", repository.updated.getApiId());
        Assert.assertEquals(java.time.LocalDateTime.of(2026, 11, 20, 10, 0),
                repository.updated.getResponsesProbeAt());
        Assert.assertEquals("Renamed", repository.updated.getModelName());
    }

    @Test
    public void notRequiredDoesNotUnlockResponsesModel() {
        AiClientModelConfig model = AiClientModelConfig.builder()
                .modelId("responses-model")
                .responsesProbeStatus("NOT_REQUIRED")
                .build();

        Assert.assertFalse(ModelConfigApplicationService.isSelectable("responses", model));
    }

    @Test
    public void updateResetsProbeResultWhenEndpointChanges() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .responsesProbeStatus("PASSED")
                .responsesProbeAt(java.time.LocalDateTime.of(2026, 11, 20, 10, 0))
                .build();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        service.updateById(new ModelConfigCommand(
                1L, "model-1", "api-2", "Renamed", "openai", "default", 0, 8192, 1,
                null, null, null));

        Assert.assertEquals("NOT_CHECKED", repository.updated.getResponsesProbeStatus());
        Assert.assertNull(repository.updated.getResponsesProbeAt());
        Assert.assertNull(repository.updated.getResponsesProbeError());
    }

    @Test
    public void updateWithoutApiIdKeepsProbeResult() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .responsesProbeStatus("PASSED")
                .responsesProbeAt(java.time.LocalDateTime.of(2026, 11, 20, 10, 0))
                .build();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        service.updateById(new ModelConfigCommand(
                1L, "model-1", null, "Renamed", "openai", "default", 0, 8192, 1,
                null, null, null));

        Assert.assertEquals("PASSED", repository.updated.getResponsesProbeStatus());
        Assert.assertEquals(java.time.LocalDateTime.of(2026, 11, 20, 10, 0),
                repository.updated.getResponsesProbeAt());
    }

    @Test
    public void updateWithExplicitBlankApiIdResetsProbeResult() {
        Repository repository = new Repository();
        repository.existing = AiClientModelConfig.builder()
                .id(1L)
                .modelId("model-1")
                .apiId("api-1")
                .responsesProbeStatus("PASSED")
                .responsesProbeAt(java.time.LocalDateTime.of(2026, 11, 20, 10, 0))
                .build();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        service.updateById(new ModelConfigCommand(
                1L, "model-1", "", "Renamed", "openai", "default", 0, 8192, 1,
                null, null, null));

        Assert.assertEquals("", repository.updated.getApiId());
        Assert.assertEquals("NOT_CHECKED", repository.updated.getResponsesProbeStatus());
        Assert.assertNull(repository.updated.getResponsesProbeAt());
    }

    @Test
    public void createFailureSurfacesSanitizedRootCauseNotUnknownFailure() {
        Repository repository = new Repository();
        repository.insertFailure = new RuntimeException(
                "Duplicate entry 'model-x' for key 'uk_model_id'");
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        ApplicationResult<Boolean> result = service.create(new ModelConfigCommand(
                null, "model-x", "api-1", "Model", "openai", "default", 0, 4096, 1));

        Assert.assertEquals("0001", result.code());
        Assert.assertTrue(result.info().contains("已存在相同标识"));
        Assert.assertFalse(result.info().contains("未知失败"));
    }

    @Test
    public void updateMissingRecordReportsNotFoundForFrontendFallback() {
        Repository repository = new Repository();
        ModelConfigApplicationService service = new ModelConfigApplicationService(
                repository, new Runtime(), new ConnectionTest());

        ApplicationResult<Boolean> result = service.updateById(new ModelConfigCommand(
                404L, "model-gone", "api-1", "Model", "openai", "default", 0, 4096, 1));

        Assert.assertEquals("0001", result.code());
        Assert.assertTrue(result.info().contains("未找到"));
        Assert.assertNull(repository.updated);
    }

    private static void setField(Object target, String name, Object value) {
        try {
            var field = target.getClass().getDeclaredField(name);
            field.setAccessible(true);
            field.set(target, value);
        } catch (ReflectiveOperationException e) {
            throw new AssertionError(e);
        }
    }

    private static final class Runtime implements ICatalogModelRuntimePort {
        @Override public List<CatalogModel> listUserSelectableModels() { return List.of(); }
        @Override public void invalidateAll() { }
    }

    private static final class ConnectionTest implements IModelConnectionTestPort {
        @Override public ModelConnectionTestResult test(String modelReference) { return new ModelConnectionTestResult(true, 1, "ok"); }
        @Override public ModelConnectionTestResult testByRecordId(Long id) { return new ModelConnectionTestResult(true, 1, "ok"); }
    }

    private static final class Repository implements IAiClientModelConfigRepository {
        private AiClientModelConfig existing;
        private AiClientModelConfig inserted;
        private AiClientModelConfig updated;
        private List<AiClientModelConfig> matches = List.of();
        private RuntimeException insertFailure;

        @Override public boolean insert(AiClientModelConfig config) {
            if (insertFailure != null) throw insertFailure;
            inserted = config;
            return true;
        }
        @Override public boolean updateById(AiClientModelConfig config) { updated = config; return true; }
        @Override public boolean updateByModelId(AiClientModelConfig config) { return true; }
        @Override public boolean deleteById(Long id) { return true; }
        @Override public boolean deleteByModelId(String modelId) { return true; }
        @Override public Optional<AiClientModelConfig> findById(Long id) {
            return existing != null && id != null && id.equals(existing.getId())
                    ? Optional.of(existing)
                    : Optional.empty();
        }
        @Override public Optional<AiClientModelConfig> findByModelId(String modelId) { return Optional.ofNullable(existing); }
        @Override public List<AiClientModelConfig> findAllByModelId(String modelId) {
            return matches;
        }
        @Override public List<AiClientModelConfig> findByApiId(String apiId) { return List.of(); }
        @Override public List<AiClientModelConfig> findByModelType(String modelType) { return List.of(); }
        @Override public List<AiClientModelConfig> findEnabled(int limit) { return List.of(); }
        @Override public List<AiClientModelConfig> findAll(int offset, int limit) { return List.of(); }
    }
}
