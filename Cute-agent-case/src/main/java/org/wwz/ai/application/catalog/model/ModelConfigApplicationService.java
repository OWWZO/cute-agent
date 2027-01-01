package org.wwz.ai.application.catalog.model;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.application.catalog.CatalogErrorMessages;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.model.ModelConnectionTestResult;
import org.wwz.ai.domain.agent.catalog.model.ResponsesProbeResult;
import org.wwz.ai.domain.agent.catalog.model.ResponsesProbePolicy;
import org.wwz.ai.domain.agent.catalog.port.IAiClientModelConfigRepository;
import org.wwz.ai.domain.agent.catalog.port.ICatalogModelRuntimePort;
import org.wwz.ai.domain.agent.catalog.port.IModelConnectionTestPort;
import org.wwz.ai.domain.agent.catalog.port.IResponsesModelProbePort;
import org.wwz.ai.types.enums.ResponseCode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.function.Supplier;

/**
 * 模型配置管理用例。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ModelConfigApplicationService {

    private final IAiClientModelConfigRepository repository;
    private final ICatalogModelRuntimePort modelRuntimePort;
    private final IModelConnectionTestPort connectionTestPort;
    @Autowired(required = false)
    private IResponsesModelProbePort responsesProbePort;

    public ApplicationResult<ModelConnectionTestResult> testConnection(String modelReference) {
        return ApplicationResult.success(connectionTestPort.test(modelReference));
    }

    public ApplicationResult<ModelConnectionTestResult> testConnectionById(Long id) {
        return ApplicationResult.success(connectionTestPort.testByRecordId(id));
    }

    /**
     * 对单个模型执行真实 Responses 探测，并持久化模型级结果。
     */
    public ApplicationResult<ResponsesProbeResult> probeResponsesById(Long id) {
        if (id == null) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "ID不能为空", null);
        }
        AiClientModelConfig model = repository.findById(id).orElse(null);
        if (model == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "未找到对应的AI客户端模型配置", null);
        }
        return probeResponses(model);
    }

    public ApplicationResult<ResponsesProbeResult> probeResponsesByModelId(String modelId) {
        if (StringUtils.isBlank(modelId)) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "模型ID不能为空", null);
        }
        AiClientModelConfig model = repository.findByModelId(modelId).orElse(null);
        if (model == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "未找到对应的AI客户端模型配置", null);
        }
        return probeResponses(model);
    }

    private ApplicationResult<ResponsesProbeResult> probeResponses(AiClientModelConfig model) {
        if (responsesProbePort == null) {
            return ApplicationResult.failure(ResponseCode.UN_ERROR, "Responses 探测适配器未装配", null);
        }
        String reference = model.getId() == null ? model.getModelId() : "__db_binding__:" + model.getId();
        ModelConnectionTestResult result = responsesProbePort.probe(reference);
        model.setResponsesProbeStatus(result.ok() ? "PASSED" : "FAILED");
        LocalDateTime probedAt = LocalDateTime.now();
        model.setResponsesProbeAt(probedAt);
        model.setResponsesProbeError(result.ok() ? null : result.message());
        if (model.getId() != null) {
            repository.updateById(model);
        } else if (StringUtils.isNotBlank(model.getModelId())) {
            repository.updateByModelId(model);
        }
        repository.recordProbeWorkItem(model, result.ok(), result.ms());
        return ApplicationResult.success(new ResponsesProbeResult(
                model.getModelId(),
                model.getApiId(),
                model.getResponsesProbeStatus(),
                probedAt,
                model.getResponsesProbeError(),
                result.ms()));
    }

    /** 目录/用户选择层的统一门禁。 */
    public static boolean isSelectable(AiClientModelConfig model) {
        return isSelectable(null, model);
    }

    /** 已知 API 协议时使用该重载；空协议沿用当前运行时的 Responses 默认语义。 */
    public static boolean isSelectable(String apiMode, AiClientModelConfig model) {
        if (model == null) {
            return false;
        }
        return ResponsesProbePolicy.isSelectable(apiMode, model.getResponsesProbeStatus());
    }

    public ApplicationResult<Boolean> create(ModelConfigCommand command) {
        try {
            assertModelIdAvailable(command);
            AiClientModelConfig config = toConfig(command);
            // 探测结果只能由 probeResponses 写入，普通 CRUD 一律从 NOT_CHECKED 开始。
            config.setResponsesProbeStatus(ResponsesProbePolicy.NOT_CHECKED);
            config.setResponsesProbeAt(null);
            config.setResponsesProbeError(null);
            LocalDateTime now = LocalDateTime.now();
            config.setCreateTime(now);
            config.setUpdateTime(now);
            boolean changed = repository.insert(config);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (IllegalArgumentException e) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, e.getMessage(), false);
        } catch (Exception e) {
            log.error("创建 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("创建模型配置", e), false);
        }
    }

    public ApplicationResult<Boolean> updateById(ModelConfigCommand command) {
        if (command == null || command.id() == null) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "ID不能为空", false);
        }
        try {
            AiClientModelConfig existing = repository.findById(command.id()).orElse(null);
            if (existing == null) {
                // 明确区分「记录不存在」与其它更新失败：前端只对前者
                // fallback 到 create，其它失败必须原样报给用户。
                return ApplicationResult.failure(ResponseCode.UN_ERROR,
                        "未找到对应的AI客户端模型配置，无法更新", false);
            }
            assertModelIdAvailableForUpdate(command);
            AiClientModelConfig config = toConfig(command);
            mergeMissingFields(existing, config);
            preserveProbeResult(command.id(), config);
            config.setUpdateTime(LocalDateTime.now());
            boolean changed = repository.updateById(config);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (IllegalArgumentException e) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, e.getMessage(), false);
        } catch (Exception e) {
            log.error("根据 ID 更新 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("更新模型配置", e), false);
        }
    }

    public ApplicationResult<Boolean> updateByModelId(ModelConfigCommand command) {
        if (command == null || !StringUtils.isNotBlank(command.modelId())) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "模型ID不能为空", false);
        }
        if (command.id() != null) {
            return updateById(command);
        }
        try {
            int matches = repository.findAllByModelId(command.modelId()).size();
            if (matches == 0) {
                return ApplicationResult.failure(ResponseCode.UN_ERROR,
                        "未找到对应的AI客户端模型配置，无法更新", false);
            }
            if (matches != 1) {
                return ApplicationResult.failure(
                        ResponseCode.ILLEGAL_PARAMETER, "模型ID存在多条配置，请使用记录ID更新", false);
            }
            AiClientModelConfig existing = repository.findByModelId(command.modelId()).orElse(null);
            AiClientModelConfig config = toConfig(command);
            mergeMissingFields(existing, config);
            if (existing != null) {
                preserveProbeResult(existing.getId(), config);
            }
            config.setUpdateTime(LocalDateTime.now());
            boolean changed = repository.updateByModelId(config);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (IllegalArgumentException e) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, e.getMessage(), false);
        } catch (Exception e) {
            log.error("根据模型 ID 更新 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("更新模型配置", e), false);
        }
    }

    /**
     * 探测结果只能由 {@link #probeResponses} 写入。
     * 普通更新把旧值带回去，否则一次改名就会把 PASSED 擦成 null。
     * 但探测结果绑定的是 apiId + modelId：端点或模型变了，旧结果不再可信。
     */
    private void preserveProbeResult(Long id, AiClientModelConfig target) {
        AiClientModelConfig existing = id == null ? null : repository.findById(id).orElse(null);
        if (existing == null
                || endpointChanged(target.getApiId(), existing.getApiId())
                || endpointChanged(target.getModelId(), existing.getModelId())) {
            target.setResponsesProbeStatus(ResponsesProbePolicy.NOT_CHECKED);
            target.setResponsesProbeAt(null);
            target.setResponsesProbeError(null);
            return;
        }
        target.setResponsesProbeStatus(StringUtils.defaultIfBlank(
                existing.getResponsesProbeStatus(), ResponsesProbePolicy.NOT_CHECKED));
        target.setResponsesProbeAt(existing.getResponsesProbeAt());
        target.setResponsesProbeError(existing.getResponsesProbeError());
    }

    /** 更新命令是兼容性的选择性更新：未提供的字段沿用数据库现值，避免全量 Mapper 写入 NULL。 */
    private static void mergeMissingFields(AiClientModelConfig existing, AiClientModelConfig target) {
        if (existing == null || target == null) {
            return;
        }
        if (StringUtils.isBlank(target.getModelId())) target.setModelId(existing.getModelId());
        // 只有字段真正缺失（null）才沿用旧值；显式空串代表调用方要清空该字段。
        if (target.getApiId() == null) target.setApiId(existing.getApiId());
        if (target.getModelName() == null) target.setModelName(existing.getModelName());
        if (target.getModelType() == null) target.setModelType(existing.getModelType());
        if (target.getModelUsage() == null) target.setModelUsage(existing.getModelUsage());
        if (target.getSupportsThinking() == null) target.setSupportsThinking(existing.getSupportsThinking());
        if (target.getContextWindow() == null) target.setContextWindow(existing.getContextWindow());
        if (target.getStatus() == null) target.setStatus(existing.getStatus());
    }

    /** null 代表本次更新没带该字段；显式空串代表清空，绑定已经发生变化。 */
    private static boolean endpointChanged(String target, String existing) {
        if (target == null) {
            return false;
        }
        return !StringUtils.trimToEmpty(target).equals(StringUtils.trimToEmpty(existing));
    }

    public ApplicationResult<Boolean> deleteById(Long id) {
        try {
            boolean changed = repository.deleteById(id);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (Exception e) {
            log.error("根据 ID 删除 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("删除模型配置", e), false);
        }
    }

    public ApplicationResult<Boolean> deleteByModelId(String modelId) {
        try {
            if (repository.findAllByModelId(modelId).size() != 1) {
                return ApplicationResult.failure(
                        ResponseCode.ILLEGAL_PARAMETER, "模型ID存在多条配置，请使用记录ID删除", false);
            }
            boolean changed = repository.deleteByModelId(modelId);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (Exception e) {
            log.error("根据模型 ID 删除 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("删除模型配置", e), false);
        }
    }

    public ApplicationResult<AiClientModelConfig> queryById(Long id) {
        try {
            return repository.findById(id)
                    .map(ApplicationResult::success)
                    .orElseGet(() -> ApplicationResult.failure(
                            ResponseCode.UN_ERROR, "未找到对应的AI客户端模型配置", null));
        } catch (Exception e) {
            log.error("根据 ID 查询 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询模型配置", e), null);
        }
    }

    public ApplicationResult<AiClientModelConfig> queryByModelId(String modelId) {
        try {
            return repository.findByModelId(modelId)
                    .map(ApplicationResult::success)
                    .orElseGet(() -> ApplicationResult.failure(
                            ResponseCode.UN_ERROR, "未找到对应的AI客户端模型配置", null));
        } catch (Exception e) {
            log.error("根据模型 ID 查询 AI 客户端模型配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询模型配置", e), null);
        }
    }

    public ApplicationResult<List<AiClientModelConfig>> queryByApiId(String apiId) {
        return queryList(() -> repository.findByApiId(apiId), "根据 API 配置 ID 查询 AI 客户端模型配置列表失败");
    }

    public ApplicationResult<List<AiClientModelConfig>> queryByModelType(String modelType) {
        return queryList(() -> repository.findByModelType(modelType), "根据模型类型查询 AI 客户端模型配置列表失败");
    }

    public ApplicationResult<List<AiClientModelConfig>> queryEnabled() {
        return queryList(repository::findEnabled, "查询所有启用的 AI 客户端模型配置失败");
    }

    public ApplicationResult<List<AiClientModelConfig>> queryList(ModelConfigQueryCommand command) {
        try {
            List<AiClientModelConfig> models;
            if (StringUtils.isNotBlank(command.modelId())) {
                models = repository.findAllByModelId(command.modelId());
            } else if (StringUtils.isNotBlank(command.apiId())) {
                models = repository.findByApiId(command.apiId());
            } else if (StringUtils.isNotBlank(command.modelType())) {
                models = repository.findByModelType(command.modelType());
            } else if (command.status() != null) {
                models = command.status() == 1 ? repository.findEnabled() : repository.findAll();
            } else {
                models = repository.findAll();
            }
            return ApplicationResult.success(models);
        } catch (Exception e) {
            log.error("根据条件查询 AI 客户端模型配置列表失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询模型配置列表", e), null);
        }
    }

    public ApplicationResult<List<AiClientModelConfig>> queryAll() {
        return queryList(repository::findAll, "查询所有 AI 客户端模型配置失败");
    }

    private ApplicationResult<List<AiClientModelConfig>> queryList(
            Supplier<List<AiClientModelConfig>> query,
            String errorMessage) {
        try {
            return ApplicationResult.success(query.get());
        } catch (Exception e) {
            log.error(errorMessage, e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询模型配置列表", e), null);
        }
    }

    private static AiClientModelConfig toConfig(ModelConfigCommand command) {
        return AiClientModelConfig.builder()
                .id(command.id())
                .modelId(command.modelId())
                .apiId(command.apiId())
                .modelName(command.modelName())
                .modelType(command.modelType())
                .modelUsage(command.modelUsage())
                .supportsThinking(command.supportsThinking())
                .supportsImage(command.supportsImage())
                .responsesProbeStatus(command.responsesProbeStatus())
                .responsesProbeAt(command.responsesProbeAt())
                .responsesProbeError(command.responsesProbeError())
                .contextWindow(command.contextWindow())
                .status(command.status())
                .build();
    }

    private void assertModelIdAvailableForUpdate(ModelConfigCommand command) {
        if (StringUtils.isBlank(command.modelId())) {
            return;
        }
        List<AiClientModelConfig> existing = repository.findAllByModelId(command.modelId());
        if (existing == null) {
            return;
        }
        for (AiClientModelConfig config : existing) {
            if (config == null || !command.id().equals(config.getId())) {
                throw new IllegalArgumentException("模型 ID 已存在: " + command.modelId());
            }
        }
    }

    private void assertModelIdAvailable(ModelConfigCommand command) {
        if (command == null || !StringUtils.isNotBlank(command.modelId())) {
            return;
        }
        List<AiClientModelConfig> existing = repository.findAllByModelId(command.modelId());
        if (existing != null && !existing.isEmpty()) {
            throw new IllegalArgumentException("模型 ID 已存在: " + command.modelId());
        }
    }
}
