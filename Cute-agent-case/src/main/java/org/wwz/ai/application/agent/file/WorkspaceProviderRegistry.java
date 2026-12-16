package org.wwz.ai.application.agent.file;

import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.tool.workspace.WorkspaceProvider;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 按 providerId 选择 WorkspaceProvider 实现。
 *
 * <p>新增云存储实现时只需注册一个 Spring Bean，应用层无需改动。</p>
 */
@Component
public class WorkspaceProviderRegistry {

    private final Map<String, WorkspaceProvider> providers;
    private final String defaultProviderId;

    public WorkspaceProviderRegistry(List<WorkspaceProvider> providers) {
        Map<String, WorkspaceProvider> byId = new LinkedHashMap<>();
        for (WorkspaceProvider provider : providers) {
            byId.put(provider.providerId(), provider);
        }
        if (byId.isEmpty()) {
            throw new IllegalStateException("没有可用的 WorkspaceProvider");
        }
        this.providers = Map.copyOf(byId);
        this.defaultProviderId = byId.keySet().iterator().next();
    }

    public WorkspaceProvider resolve(String providerId) {
        WorkspaceProvider provider = providers.get(
                providerId == null || providerId.isBlank() ? defaultProviderId : providerId);
        if (provider == null) {
            throw new IllegalArgumentException("不支持的 workspace provider: " + providerId);
        }
        return provider;
    }

    public WorkspaceProvider defaultProvider() {
        return resolve(defaultProviderId);
    }
}
