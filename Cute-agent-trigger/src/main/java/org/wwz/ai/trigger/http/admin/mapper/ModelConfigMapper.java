package org.wwz.ai.trigger.http.admin.mapper;

import org.springframework.stereotype.Component;
import org.wwz.ai.api.dto.AiClientModelQueryRequestDTO;
import org.wwz.ai.api.dto.AiClientModelRequestDTO;
import org.wwz.ai.api.dto.AiClientModelResponseDTO;
import org.wwz.ai.api.response.Response;
import org.wwz.ai.application.catalog.ApplicationResult;
import org.wwz.ai.application.catalog.model.ModelConfigCommand;
import org.wwz.ai.application.catalog.model.ModelConfigQueryCommand;
import org.wwz.ai.domain.agent.catalog.model.AiClientModelConfig;
import org.wwz.ai.domain.agent.catalog.model.ModelConnectionTestResult;
import org.wwz.ai.domain.agent.catalog.model.ResponsesProbeResult;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 模型 Admin HTTP DTO 与 Catalog 应用命令/结果的转换。 */
@Component
public class ModelConfigMapper {

    public ModelConfigCommand toCommand(AiClientModelRequestDTO request) {
        if (request == null) {
            return null;
        }
        // 探测结果由 /probe-responses 专用流程写入。普通 CRUD 不透传这三个字段，
        // 否则管理台可以直接提交 PASSED 绕过真实探测门禁。
        return new ModelConfigCommand(
                request.getId(),
                request.getModelId(),
                request.getApiId(),
                request.getModelName(),
                request.getModelType(),
                request.getModelUsage(),
                request.getSupportsThinking(),
                request.getSupportsImage(),
                request.getContextWindow(),
                request.getStatus(),
                null,
                null,
                null);
    }

    public ModelConfigQueryCommand toQueryCommand(AiClientModelQueryRequestDTO request) {
        if (request == null) {
            return null;
        }
        return new ModelConfigQueryCommand(
                request.getModelId(),
                request.getApiId(),
                request.getModelType(),
                request.getStatus());
    }

    public Response<Map<String, Object>> toTestResponse(ApplicationResult<ModelConnectionTestResult> result) {
        ModelConnectionTestResult test = result.data();
        Map<String, Object> body = new LinkedHashMap<>();
        if (test != null) {
            body.put("ok", test.ok());
            body.put("ms", test.ms());
            body.put("message", test.message());
        }
        return Response.<Map<String, Object>>builder()
                .code(result.code())
                .info(result.info())
                .data(body)
                .build();
    }

    public Response<Map<String, Object>> toProbeResponse(ApplicationResult<ResponsesProbeResult> result) {
        ResponsesProbeResult probe = result.data();
        Map<String, Object> body = new LinkedHashMap<>();
        if (probe != null) {
            body.put("modelId", probe.modelId());
            body.put("apiId", probe.apiId());
            body.put("status", probe.status());
            body.put("probedAt", probe.probedAt());
            body.put("error", probe.error());
            // 保留旧管理台读取的字段，新增契约字段不回退旧客户端。
            body.put("ok", probe.ok());
            body.put("ms", probe.ms());
            body.put("message", probe.error());
        }
        return Response.<Map<String, Object>>builder()
                .code(result.code())
                .info(result.info())
                .data(body)
                .build();
    }

    public Response<Boolean> toBooleanResponse(ApplicationResult<Boolean> result) {
        return Response.<Boolean>builder()
                .code(result.code())
                .info(result.info())
                .data(result.data())
                .build();
    }

    public Response<AiClientModelResponseDTO> toResponse(ApplicationResult<AiClientModelConfig> result) {
        return Response.<AiClientModelResponseDTO>builder()
                .code(result.code())
                .info(result.info())
                .data(toResponse(result.data()))
                .build();
    }

    public Response<List<AiClientModelResponseDTO>> toListResponse(
            ApplicationResult<List<AiClientModelConfig>> result) {
        List<AiClientModelResponseDTO> data = result.data() == null
                ? null
                : result.data().stream().map(this::toResponse).toList();
        return Response.<List<AiClientModelResponseDTO>>builder()
                .code(result.code())
                .info(result.info())
                .data(data)
                .build();
    }

    private AiClientModelResponseDTO toResponse(AiClientModelConfig config) {
        if (config == null) {
            return null;
        }
        return AiClientModelResponseDTO.builder()
                .id(config.getId())
                .modelId(config.getModelId())
                .apiId(config.getApiId())
                .modelName(config.getModelName())
                .modelType(config.getModelType())
                .modelUsage(config.getModelUsage())
                .supportsThinking(config.getSupportsThinking())
                .supportsImage(config.getSupportsImage())
                .responsesProbeStatus(config.getResponsesProbeStatus())
                .responsesProbeAt(config.getResponsesProbeAt())
                .responsesProbeError(config.getResponsesProbeError())
                .contextWindow(config.getContextWindow())
                .status(config.getStatus())
                .createTime(config.getCreateTime())
                .updateTime(config.getUpdateTime())
                .build();
    }
}
