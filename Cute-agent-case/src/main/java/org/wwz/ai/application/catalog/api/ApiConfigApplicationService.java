package org.wwz.ai.application.catalog.api;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;
import org.wwz.ai.application.catalog.api.ApiConfigCommand;
import org.wwz.ai.application.catalog.api.ApiConfigQueryCommand;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.application.catalog.CatalogErrorMessages;
import org.wwz.ai.domain.agent.catalog.model.AiClientApiConfig;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.port.IAiClientApiConfigRepository;
import org.wwz.ai.domain.agent.catalog.port.IAiClientModelConfigRepository;
import org.wwz.ai.domain.agent.catalog.port.ICatalogModelRuntimePort;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.types.enums.ResponseCode;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Objects;

/**
 * API 配置管理用例。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class ApiConfigApplicationService {

    private final IAiClientApiConfigRepository repository;
    private final ICatalogModelRuntimePort modelRuntimePort;
    @Autowired(required = false)
    private IAiClientModelConfigRepository modelRepository;

    public ApplicationResult<Boolean> create(ApiConfigCommand command) {
        if (command == null || StringUtils.isBlank(command.apiId())) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "API ID不能为空", false);
        }
        try {
            assertApiIdAvailable(command);
            assertApiContract(command);
            LocalDateTime now = LocalDateTime.now();
            AiClientApiConfig config = toConfig(command);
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
            log.error("创建 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("创建 API 配置", e), false);
        }
    }

    public ApplicationResult<Boolean> updateById(ApiConfigCommand command) {
        if (command == null || command.id() == null) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "ID不能为空", false);
        }
        try {
            AiClientApiConfig existing = repository.findById(command.id()).orElse(null);
            if (existing == null) {
                // 同模型配置：只对「记录不存在」让前端 fallback create。
                return ApplicationResult.failure(ResponseCode.UN_ERROR,
                        "未找到对应的AI客户端API配置，无法更新", false);
            }
            AiClientApiConfig config = toConfig(command);
            mergeMissingApiFields(config, existing);
            assertApiContract(config);
            config.setUpdateTime(LocalDateTime.now());
            boolean changed = repository.updateById(config);
            if (changed) {
                invalidateProbeIfProtocolChanged(existing, config);
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (IllegalArgumentException e) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, e.getMessage(), false);
        } catch (Exception e) {
            log.error("根据 ID 更新 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("更新 API 配置", e), false);
        }
    }

    public ApplicationResult<Boolean> updateByApiId(ApiConfigCommand command) {
        if (command == null || StringUtils.isBlank(command.apiId())) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "API ID不能为空", false);
        }
        try {
            AiClientApiConfig existing = repository.findByApiId(command.apiId()).orElse(null);
            if (existing == null) {
                return ApplicationResult.failure(ResponseCode.UN_ERROR,
                        "未找到对应的AI客户端API配置，无法更新", false);
            }
            AiClientApiConfig config = toConfig(command);
            mergeMissingApiFields(config, existing);
            assertApiContract(config);
            config.setUpdateTime(LocalDateTime.now());
            boolean changed = repository.updateByApiId(config);
            if (changed) {
                invalidateProbeIfProtocolChanged(existing, config);
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (IllegalArgumentException e) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, e.getMessage(), false);
        } catch (Exception e) {
            log.error("根据 API ID 更新 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("更新 API 配置", e), false);
        }
    }

    public ApplicationResult<Boolean> deleteById(Long id) {
        try {
            boolean changed = repository.deleteById(id);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (Exception e) {
            log.error("根据 ID 删除 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("删除 API 配置", e), false);
        }
    }

    public ApplicationResult<Boolean> deleteByApiId(String apiId) {
        try {
            boolean changed = repository.deleteByApiId(apiId);
            if (changed) {
                modelRuntimePort.invalidateAll();
            }
            return ApplicationResult.success(changed);
        } catch (Exception e) {
            log.error("根据 API ID 删除 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("删除 API 配置", e), false);
        }
    }

    public ApplicationResult<AiClientApiConfig> queryById(Long id) {
        try {
            return repository.findById(id)
                    .map(ApplicationResult::success)
                    .orElseGet(() -> ApplicationResult.failure(
                            ResponseCode.UN_ERROR, "未找到对应的AI客户端API配置", null));
        } catch (Exception e) {
            log.error("根据 ID 查询 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询 API 配置", e), null);
        }
    }

    public ApplicationResult<AiClientApiConfig> queryByApiId(String apiId) {
        try {
            return repository.findByApiId(apiId)
                    .map(ApplicationResult::success)
                    .orElseGet(() -> ApplicationResult.failure(
                            ResponseCode.UN_ERROR, "未找到对应的AI客户端API配置", null));
        } catch (Exception e) {
            log.error("根据 API ID 查询 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询 API 配置", e), null);
        }
    }

    public ApplicationResult<List<AiClientApiConfig>> queryEnabled() {
        try {
            return ApplicationResult.success(repository.findEnabled());
        } catch (Exception e) {
            log.error("查询所有启用的 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询 API 配置列表", e), null);
        }
    }

    public ApplicationResult<List<AiClientApiConfig>> queryList(ApiConfigQueryCommand command) {
        if (command == null) {
            return ApplicationResult.failure(ResponseCode.ILLEGAL_PARAMETER, "查询条件不能为空", null);
        }
        try {
            List<AiClientApiConfig> all = repository.findAll();
            List<AiClientApiConfig> filtered = all.stream()
                    .filter(Objects::nonNull)
                    .filter(api -> StringUtils.isBlank(command.apiId())
                            || StringUtils.contains(api.getApiId(), command.apiId()))
                    .filter(api -> StringUtils.isBlank(command.baseUrl())
                            || StringUtils.contains(api.getBaseUrl(), command.baseUrl()))
                    .filter(api -> command.status() == null
                            || Objects.equals(api.getStatus(), command.status()))
                    .toList();

            int pageNum = command.pageNum() != null ? command.pageNum() : 1;
            int pageSize = command.pageSize() != null ? command.pageSize() : 10;
            int startIndex = (pageNum - 1) * pageSize;
            int endIndex = Math.min(startIndex + pageSize, filtered.size());
            List<AiClientApiConfig> page = startIndex < filtered.size()
                    ? filtered.subList(startIndex, endIndex)
                    : List.of();
            return ApplicationResult.success(page);
        } catch (Exception e) {
            log.error("分页查询 AI 客户端 API 配置列表失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询 API 配置列表", e), null);
        }
    }

    public ApplicationResult<List<AiClientApiConfig>> queryAll() {
        try {
            return ApplicationResult.success(repository.findAll());
        } catch (Exception e) {
            log.error("查询所有 AI 客户端 API 配置失败", e);
            return ApplicationResult.failure(ResponseCode.UN_ERROR, CatalogErrorMessages.userFacing("查询 API 配置列表", e), null);
        }
    }

    private static AiClientApiConfig toConfig(ApiConfigCommand command) {
        return AiClientApiConfig.builder()
                .id(command.id())
                .apiId(command.apiId())
                .baseUrl(command.baseUrl())
                .apiKey(command.apiKey())
                .completionsPath(command.completionsPath())
                .apiMode(StringUtils.trimToNull(command.apiMode()))
                .responsesPath(StringUtils.trimToNull(command.responsesPath()))
                .embeddingsPath(command.embeddingsPath())
                .status(command.status())
                .build();
    }

    private void assertApiIdAvailable(ApiConfigCommand command) {
        if (command != null && StringUtils.isNotBlank(command.apiId())
                && repository.findByApiId(command.apiId()).isPresent()) {
            throw new IllegalArgumentException("API ID 已存在: " + command.apiId());
        }
    }

    private static String normalizeApiMode(String value) {
        // 仅用于比较库里的旧值：旧脏值不应让一次无关更新在写库之后抛异常。
        // 新值仍由 assertApiContract 的 parseStrict 拦截。
        return ApiMode.fromValue(value).value();
    }

    private static void assertApiContract(ApiConfigCommand command) {
        AiClientApiConfig config = toConfig(command);
        assertApiContract(config);
    }

    private static void assertApiContract(AiClientApiConfig config) {
        ApiMode mode = ApiMode.parseStrict(config.getApiMode());
        config.setApiMode(mode.value());
        if (mode == ApiMode.RESPONSES && StringUtils.isBlank(config.getResponsesPath())) {
            throw new IllegalArgumentException("Responses 模式下 responsesPath 不能为空");
        }
    }

    private static void mergeMissingApiFields(AiClientApiConfig target, AiClientApiConfig existing) {
        if (target == null || existing == null) {
            return;
        }
        if (StringUtils.isBlank(target.getApiId())) {
            target.setApiId(existing.getApiId());
        }
        if (target.getBaseUrl() == null) {
            target.setBaseUrl(existing.getBaseUrl());
        }
        if (StringUtils.isBlank(target.getApiKey())
                || "********".equals(target.getApiKey())) {
            // 管理台只回掩码：提交掩码/空表示保留原密钥，不覆盖。
            target.setApiKey(existing.getApiKey());
        }
        if (target.getCompletionsPath() == null) {
            target.setCompletionsPath(existing.getCompletionsPath());
        }
        if (target.getApiMode() == null) {
            target.setApiMode(existing.getApiMode());
        }
        if (target.getResponsesPath() == null) {
            target.setResponsesPath(existing.getResponsesPath());
        }
        if (target.getEmbeddingsPath() == null) {
            target.setEmbeddingsPath(existing.getEmbeddingsPath());
        }
        if (target.getStatus() == null) {
            target.setStatus(existing.getStatus());
        }
    }

    private void invalidateProbeIfProtocolChanged(AiClientApiConfig before, AiClientApiConfig after) {
        if (modelRepository == null || after == null) {
            return;
        }
        boolean changed = before == null
                || !Objects.equals(normalizeApiMode(before.getApiMode()), normalizeApiMode(after.getApiMode()))
                || !Objects.equals(StringUtils.defaultString(before.getResponsesPath()),
                        StringUtils.defaultString(after.getResponsesPath()));
        if (!changed) {
            return;
        }
        for (AiClientModelConfig model : modelRepository.findByApiId(after.getApiId())) {
            if (model == null || model.getId() == null) {
                continue;
            }
            model.setResponsesProbeStatus(ApiMode.RESPONSES == ApiMode.fromValue(after.getApiMode())
                    ? "NOT_CHECKED" : "NOT_REQUIRED");
            model.setResponsesProbeAt(null);
            model.setResponsesProbeError(null);
            modelRepository.updateById(model);
        }
    }
}
