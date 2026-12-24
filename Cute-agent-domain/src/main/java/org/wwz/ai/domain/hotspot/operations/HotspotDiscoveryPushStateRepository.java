package org.wwz.ai.domain.hotspot.operations;

import java.util.Optional;

/**
 * 搜索引擎推送状态存储：按 key 保存已接受/已基线的地址与指纹。
 */
public interface HotspotDiscoveryPushStateRepository {

    Optional<Object> find(String key);

    void save(String key, Object value);
}
