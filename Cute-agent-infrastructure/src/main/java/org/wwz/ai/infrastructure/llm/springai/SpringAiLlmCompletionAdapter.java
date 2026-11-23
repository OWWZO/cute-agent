package org.wwz.ai.infrastructure.llm.springai;

import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Autowired;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmChatModelResolver;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;

/**
 * 向后兼容的 completion 门面。
 *
 * <p>Domain 仍只依赖 {@link LlmCompletionPort}；具体协议选择、模型缓存和 SDK
 * 生命周期由 {@link SpringAiProtocolRouter} 及两个内部适配器负责。</p>
 */
@Component
public class SpringAiLlmCompletionAdapter implements LlmCompletionPort, LlmChatModelResolver {

    private final SpringAiProtocolRouter protocolRouter;
    private final CuteConfig legacyCuteConfig;

    @Autowired
    public SpringAiLlmCompletionAdapter(SpringAiProtocolRouter protocolRouter) {
        this.protocolRouter = protocolRouter;
        this.legacyCuteConfig = null;
    }

    /**
     * 兼容历史单元测试/手工装配的四参数构造器；生产 Spring 容器使用协议路由器构造器。
     */
    public SpringAiLlmCompletionAdapter(SpringAiMessageMapper messageMapper,
                                        SpringAiOptionsMapper optionsMapper,
                                        SpringAiResponseMapper responseMapper,
                                        CuteConfig cuteConfig) {
        this.protocolRouter = null;
        this.legacyCuteConfig = cuteConfig == null ? new CuteConfig() : cuteConfig;
    }

    @Override
    public LlmResponse complete(LlmRequest request) {
        requireRouter();
        return protocolRouter.complete(request);
    }

    @Override
    public StreamCall stream(LlmRequest request) {
        requireRouter();
        return protocolRouter.stream(request);
    }

    @Override
    public void invalidateAll() {
        if (protocolRouter != null) {
            protocolRouter.invalidateAll();
        }
    }

    private void requireRouter() {
        if (protocolRouter == null) {
            throw new IllegalStateException("Spring AI 协议路由器未装配");
        }
    }

    /**
     * 保留历史测试可见的缓存键契约；真实缓存键由 chat 适配器维护。
     */
    private String buildCacheKey(LLMSettings settings) {
        String path = settings == null || settings.getInterfaceUrl() == null
                || settings.getInterfaceUrl().isBlank()
                ? "/v1/chat/completions"
                : settings.getInterfaceUrl().trim();
        String baseUrl = settings == null ? "" : String.valueOf(settings.getBaseUrl()).trim();
        String model = settings == null ? "" : String.valueOf(settings.getModel());
        String apiKey = settings == null ? "" : String.valueOf(settings.getApiKey());
        String proxy = legacyCuteConfig == null ? null : legacyCuteConfig.getLlmProxy();
        return String.join("::", model, baseUrl, path, sha256Hex(apiKey),
                proxy == null ? "" : proxy.trim());
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }
}
