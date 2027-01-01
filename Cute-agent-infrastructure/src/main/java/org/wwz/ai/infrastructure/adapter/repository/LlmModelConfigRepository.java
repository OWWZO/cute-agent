package org.wwz.ai.infrastructure.adapter.repository;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.springframework.util.StringUtils;
import org.wwz.ai.domain.agent.adapter.repository.ILlmModelConfigRepository;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelBinding;
import org.wwz.ai.infrastructure.dao.IAiClientApiDao;
import org.wwz.ai.infrastructure.dao.IAiClientModelDao;
import org.wwz.ai.infrastructure.dao.po.AiClientApi;
import org.wwz.ai.infrastructure.dao.po.AiClientModel;
import org.wwz.ai.infrastructure.security.ProviderSecretCipher;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 从 {@code runtime_provider_models} + {@code runtime_providers} 组装可出站模型绑定（spec 034 第 6 批，密钥解密后仅内存使用）。
 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class LlmModelConfigRepository implements ILlmModelConfigRepository {

    private static final int STATUS_ENABLED = 1;

    private final IAiClientModelDao aiClientModelDao;
    private final IAiClientApiDao aiClientApiDao;

    @Override
    public List<LlmModelBinding> listUsable() {
        List<AiClientModel> models = aiClientModelDao.queryEnabledModels();
        if (models == null || models.isEmpty()) {
            return List.of();
        }
        Map<String, AiClientApi> enabledApisById = new LinkedHashMap<>();
        List<AiClientApi> enabledApis = aiClientApiDao.queryEnabledApis();
        if (enabledApis != null) {
            for (AiClientApi api : enabledApis) {
                if (api != null && StringUtils.hasText(api.getApiId())) {
                    String decrypted = ProviderSecretCipher.decrypt(api.getSecretRef(), api.getSecretCiphertext());
                    if (decrypted != null) { api.setApiKey(decrypted); }
                    if (decrypted != null && ProviderSecretCipher.needsReencrypt(
                            api.getSecretRef(), api.getSecretCiphertext())) {
                        // 聊天读路径同样触发 legacy-plain 自动重加密，落盘明文清零；
                        // 回写失败只记日志，本轮仍用内存明文，不阻断模型可用性。
                        try {
                            ProviderSecretCipher.EncryptedSecret secret =
                                    ProviderSecretCipher.encrypt(decrypted);
                            api.setSecretRef(secret.secretRef());
                            api.setSecretCiphertext(secret.secretCiphertext());
                            aiClientApiDao.updateById(api);
                        } catch (RuntimeException e) {
                            log.warn("provider 密钥重加密回写失败 apiId={}: {}",
                                    api.getApiId(), e.toString());
                        }
                    }
                    enabledApisById.putIfAbsent(api.getApiId(), api);
                }
            }
        }
        List<LlmModelBinding> result = new ArrayList<>();
        for (AiClientModel model : models) {
            if (model == null || !StringUtils.hasText(model.getModelId()) || !StringUtils.hasText(model.getModelName())) {
                continue;
            }
            if (!StringUtils.hasText(model.getApiId())) {
                continue;
            }
            AiClientApi api = enabledApisById.get(model.getApiId());
            if (api == null || !isEnabled(api.getStatus())) {
                continue;
            }
            if (!StringUtils.hasText(api.getBaseUrl()) || !StringUtils.hasText(api.getApiKey())) {
                log.debug("跳过模型 {}：API {} 缺少 baseUrl 或 apiKey", model.getModelId(), model.getApiId());
                continue;
            }
            result.add(LlmModelBinding.builder()
                    .id(model.getId())
                    .modelId(model.getModelId().trim())
                    .modelName(model.getModelName().trim())
                    .apiId(model.getApiId().trim())
                    .modelUsage(model.getModelUsage())
                    .modelType(model.getModelType())
                    .supportsThinking(model.getSupportsThinking())
                    .supportsImage(model.getSupportsImage())
                    .baseUrl(api.getBaseUrl().trim())
                    .apiKey(api.getApiKey().trim())
                    .completionsPath(StringUtils.hasText(api.getCompletionsPath())
                            ? api.getCompletionsPath().trim()
                            : null)
                    .apiMode(StringUtils.hasText(api.getApiMode())
                            ? api.getApiMode().trim()
                            : "responses")
                    .responsesPath(StringUtils.hasText(api.getResponsesPath())
                            ? api.getResponsesPath().trim()
                            : "/responses")
                    .responsesProbeStatus(model.getResponsesProbeStatus())
                    .contextWindow(model.getContextWindow())
                    .build());
        }
        return result;
    }

    private static boolean isEnabled(Integer status) {
        return status != null && status == STATUS_ENABLED;
    }
}
