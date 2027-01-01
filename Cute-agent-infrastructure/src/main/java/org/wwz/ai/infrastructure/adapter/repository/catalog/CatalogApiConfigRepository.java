package org.wwz.ai.infrastructure.adapter.repository.catalog;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.catalog.model.AiClientApiConfig;
import org.wwz.ai.domain.agent.catalog.port.IAiClientApiConfigRepository;
import org.wwz.ai.infrastructure.dao.catalog.IAiClientApiConfigDao;
import org.wwz.ai.infrastructure.dao.po.catalog.AiClientApiPO;
import org.wwz.ai.infrastructure.security.ProviderSecretCipher;

import java.util.List;
import java.util.Optional;

/** API 配置仓储适配器。 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class CatalogApiConfigRepository implements IAiClientApiConfigRepository {
    private final IAiClientApiConfigDao dao;

    public boolean insert(AiClientApiConfig config) { return dao.insert(toPO(config)) > 0; }
    public boolean updateById(AiClientApiConfig config) { return dao.updateById(toPO(config)) > 0; }
    public boolean updateByApiId(AiClientApiConfig config) { return dao.updateByApiId(toPO(config)) > 0; }
    public boolean deleteById(Long id) { return dao.deleteById(id) > 0; }
    public boolean deleteByApiId(String apiId) { return dao.deleteByApiId(apiId) > 0; }
    public Optional<AiClientApiConfig> findById(Long id) { return Optional.ofNullable(toModel(dao.queryById(id))); }
    public Optional<AiClientApiConfig> findByApiId(String apiId) { return Optional.ofNullable(toModel(dao.queryByApiId(apiId))); }
    public List<AiClientApiConfig> findEnabled(int limit) {
        int normalized = normalizeLimit(limit);
        List<AiClientApiConfig> rows = toModels(dao.queryEnabledLimit(normalized));
        if (rows.size() >= normalized) {
            log.warn("aiClientApi.findEnabled reached limit={}；可能仍有未返回行", normalized);
        }
        return rows;
    }

    public List<AiClientApiConfig> findAll(int offset, int limit) {
        int normalized = normalizeLimit(limit);
        List<AiClientApiConfig> rows = toModels(dao.queryPage(Math.max(offset, 0), normalized));
        if (rows.size() >= normalized) {
            log.warn("aiClientApi.findAll reached limit offset={} limit={}；可能仍有未返回行",
                    Math.max(offset, 0), normalized);
        }
        return rows;
    }

    private static int normalizeLimit(int limit) {
        return limit <= 0 ? DEFAULT_LIST_LIMIT : Math.min(limit, DEFAULT_LIST_LIMIT);
    }

    private static AiClientApiPO toPO(AiClientApiConfig c) {
        // spec 034 第 6 批：落盘只存密钥引用+密文，明文只在内存。
        ProviderSecretCipher.EncryptedSecret secret = ProviderSecretCipher.encrypt(c.getApiKey());
        return AiClientApiPO.builder().id(c.getId()).apiId(c.getApiId()).baseUrl(c.getBaseUrl()).apiKey(c.getApiKey())
                .secretRef(secret.secretRef()).secretCiphertext(secret.secretCiphertext())
                .completionsPath(c.getCompletionsPath()).apiMode(c.getApiMode()).responsesPath(c.getResponsesPath())
                .embeddingsPath(c.getEmbeddingsPath()).status(c.getStatus())
                .createTime(c.getCreateTime()).updateTime(c.getUpdateTime()).build();
    }

    private AiClientApiConfig toModel(AiClientApiPO p) {
        if (p == null) return null;
        String apiKey = ProviderSecretCipher.decrypt(p.getSecretRef(), p.getSecretCiphertext());
        if (apiKey == null) { apiKey = p.getApiKey(); }
        if (ProviderSecretCipher.needsReencrypt(p.getSecretRef(), p.getSecretCiphertext())) {
            // 迁移 legacy-plain 在配置主密钥后首次读取自动重加密，落盘明文清零。
            try {
                ProviderSecretCipher.EncryptedSecret secret = ProviderSecretCipher.encrypt(apiKey);
                p.setSecretRef(secret.secretRef());
                p.setSecretCiphertext(secret.secretCiphertext());
                dao.updateById(p);
            } catch (RuntimeException e) {
                log.warn("provider 密钥重加密回写失败 apiId={}: {}", p.getApiId(), e.toString());
            }
        }
        return AiClientApiConfig.builder().id(p.getId()).apiId(p.getApiId()).baseUrl(p.getBaseUrl()).apiKey(apiKey)
                .completionsPath(p.getCompletionsPath()).apiMode(p.getApiMode()).responsesPath(p.getResponsesPath())
                .embeddingsPath(p.getEmbeddingsPath()).status(p.getStatus())
                .createTime(p.getCreateTime()).updateTime(p.getUpdateTime()).build();
    }

    private List<AiClientApiConfig> toModels(List<AiClientApiPO> rows) {
        return rows == null ? List.of() : rows.stream().map(this::toModel).toList();
    }
}
