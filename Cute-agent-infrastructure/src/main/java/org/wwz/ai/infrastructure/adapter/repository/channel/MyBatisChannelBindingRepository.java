package org.wwz.ai.infrastructure.adapter.repository.channel;

import lombok.extern.slf4j.Slf4j;
import org.wwz.ai.domain.agent.channel.model.ChannelBinding;
import org.wwz.ai.domain.agent.channel.port.ChannelBindingRepository;
import org.wwz.ai.infrastructure.channel.dao.IAiAgentChannelBindingDao;
import org.wwz.ai.infrastructure.channel.dao.po.AiAgentChannelBindingPO;
import org.wwz.ai.infrastructure.security.ProviderSecretCipher;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/**
 * 绑定仓储的 MyBatis 实现。
 */
@Slf4j
public class MyBatisChannelBindingRepository implements ChannelBindingRepository {

    private final IAiAgentChannelBindingDao dao;

    public MyBatisChannelBindingRepository(IAiAgentChannelBindingDao dao) {
        this.dao = dao;
    }

    @Override
    public Optional<ChannelBinding> findById(Long bindingId) {
        if (bindingId == null) {
            return Optional.empty();
        }
        return Optional.ofNullable(toDomain(dao.queryById(bindingId)));
    }

    @Override
    public Optional<ChannelBinding> findByOwner(String ownerUserId, String platform) {
        return Optional.ofNullable(toDomain(dao.queryByOwner(ownerUserId, platform)));
    }

    @Override
    public Optional<ChannelBinding> findByAppId(String platform, String appId) {
        return Optional.ofNullable(toDomain(dao.queryByAppId(platform, appId)));
    }

    @Override
    public List<ChannelBinding> listByStatus(String status, int limit) {
        int normalizedLimit = limit <= 0
                ? DEFAULT_STATUS_LIST_LIMIT
                : Math.min(limit, DEFAULT_STATUS_LIST_LIMIT);
        List<ChannelBinding> rows = dao.queryByStatus(status, normalizedLimit).stream()
                .map(this::toDomain)
                .toList();
        if (rows.size() >= normalizedLimit) {
            log.warn("channelBinding.listByStatus reached limit status={} limit={}；可能仍有未返回行",
                    status, normalizedLimit);
        }
        return rows;
    }

    @Override
    public long countAll() {
        return dao.countAll();
    }

    @Override
    public void insert(ChannelBinding binding) {
        AiAgentChannelBindingPO po = AiAgentChannelBindingPO.builder()
                .ownerUserId(binding.getOwnerUserId())
                .platform(binding.getPlatform())
                .appId(binding.getAppId())
                .appSecretCiphertext(ProviderSecretCipher.encryptValue(binding.getAppSecret()))
                .botOpenid(binding.getBotOpenid())
                .status(binding.getStatus())
                .lastError(binding.getLastError())
                .connectedAt(binding.getConnectedAt())
                .build();
        dao.insert(po);
        binding.setId(po.getId());
    }

    @Override
    public void updateStatus(Long bindingId, String status, String lastError, LocalDateTime connectedAt) {
        dao.updateStatus(bindingId, status, lastError, connectedAt);
    }

    @Override
    public void disable(Long bindingId) {
        dao.disable(bindingId);
    }

    private ChannelBinding toDomain(AiAgentChannelBindingPO po) {
        if (po == null) {
            return null;
        }
        String appSecret = ProviderSecretCipher.decryptValue(po.getAppSecretCiphertext());
        if (ProviderSecretCipher.needsReencryptValue(po.getAppSecretCiphertext())) {
            try {
                dao.updateAppSecretCiphertext(po.getId(),
                        ProviderSecretCipher.encryptValue(appSecret));
            } catch (RuntimeException e) {
                log.warn("channel app_secret 重加密回写失败 bindingId={}: {}",
                        po.getId(), e.toString());
            }
        }
        return ChannelBinding.builder()
                .id(po.getId())
                .ownerUserId(po.getOwnerUserId())
                .platform(po.getPlatform())
                .appId(po.getAppId())
                .appSecret(appSecret)
                .botOpenid(po.getBotOpenid())
                .status(po.getStatus())
                .lastError(po.getLastError())
                .connectedAt(po.getConnectedAt())
                .createTime(po.getCreateTime())
                .updateTime(po.getUpdateTime())
                .deleted(po.getDeleted())
                .build();
    }
}
