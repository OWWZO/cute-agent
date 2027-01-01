package org.wwz.ai.infrastructure.adapter.repository.catalog;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Repository;
import org.wwz.ai.domain.agent.catalog.model.AiClientToolMcpConfig;
import org.wwz.ai.domain.agent.catalog.port.IAiClientToolMcpConfigRepository;
import org.wwz.ai.infrastructure.dao.catalog.IAiClientToolMcpConfigDao;
import org.wwz.ai.infrastructure.dao.po.catalog.AiClientToolMcpPO;
import org.wwz.ai.infrastructure.security.ProviderSecretCipher;

import java.util.List;
import java.util.Optional;

/** MCP 配置仓储适配器。transport_config 含 headers/env 等密钥，整值加密落盘。 */
@Slf4j
@Repository
@RequiredArgsConstructor
public class CatalogMcpConfigRepository implements IAiClientToolMcpConfigRepository {
    private final IAiClientToolMcpConfigDao dao;

    public boolean insert(AiClientToolMcpConfig c) { return dao.insert(toPO(c)) > 0; }
    public boolean updateById(AiClientToolMcpConfig c) { return dao.updateById(toPO(c)) > 0; }
    public boolean updateByMcpId(AiClientToolMcpConfig c) { return dao.updateByMcpId(toPO(c)) > 0; }
    public boolean deleteById(Long id) { return dao.deleteById(id) > 0; }
    public boolean deleteByMcpId(String mcpId) { return dao.deleteByMcpId(mcpId) > 0; }
    public Optional<AiClientToolMcpConfig> findById(Long id) { return Optional.ofNullable(toModel(dao.queryById(id))); }
    public Optional<AiClientToolMcpConfig> findByMcpId(String mcpId) { return Optional.ofNullable(toModel(dao.queryByMcpId(mcpId))); }
    public List<AiClientToolMcpConfig> findAll() { return toModels(dao.queryAll()); }
    public List<AiClientToolMcpConfig> findByStatus(Integer status) { return toModels(dao.queryByStatus(status)); }
    public List<AiClientToolMcpConfig> findByTransportType(String type) { return toModels(dao.queryByTransportType(type)); }
    public List<AiClientToolMcpConfig> findEnabled() { return toModels(dao.queryEnabled()); }

    private static AiClientToolMcpPO toPO(AiClientToolMcpConfig c) {
        return AiClientToolMcpPO.builder().id(c.getId()).mcpId(c.getMcpId()).mcpName(c.getMcpName())
                .transportType(c.getTransportType())
                .transportConfigCiphertext(ProviderSecretCipher.encryptValue(c.getTransportConfig())).requestTimeout(c.getRequestTimeout())
                .clientScope(c.getClientScope()).requiredCapabilitiesJson(c.getRequiredCapabilitiesJson())
                .cooldownSeconds(c.getCooldownSeconds())
                .status(c.getStatus()).createTime(c.getCreateTime()).updateTime(c.getUpdateTime()).build();
    }

    private AiClientToolMcpConfig toModel(AiClientToolMcpPO p) {
        if (p == null) return null;
        String transportConfig = ProviderSecretCipher.decryptValue(p.getTransportConfigCiphertext());
        if (ProviderSecretCipher.needsReencryptValue(p.getTransportConfigCiphertext())) {
            try {
                p.setTransportConfigCiphertext(ProviderSecretCipher.encryptValue(transportConfig));
                dao.updateById(p);
            } catch (RuntimeException e) {
                log.warn("MCP transport_config 重加密回写失败 mcpId={}: {}", p.getMcpId(), e.toString());
            }
        }
        return AiClientToolMcpConfig.builder().id(p.getId()).mcpId(p.getMcpId()).mcpName(p.getMcpName())
                .transportType(p.getTransportType()).transportConfig(transportConfig).requestTimeout(p.getRequestTimeout())
                .clientScope(p.getClientScope()).requiredCapabilitiesJson(p.getRequiredCapabilitiesJson())
                .cooldownSeconds(p.getCooldownSeconds())
                .status(p.getStatus()).createTime(p.getCreateTime()).updateTime(p.getUpdateTime()).build();
    }

    private List<AiClientToolMcpConfig> toModels(List<AiClientToolMcpPO> rows) {
        return rows == null ? List.of() : rows.stream().map(this::toModel).toList();
    }
}
