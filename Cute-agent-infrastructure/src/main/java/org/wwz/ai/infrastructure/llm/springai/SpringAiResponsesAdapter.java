package org.wwz.ai.infrastructure.llm.springai;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.infrastructure.http.ProxySupport;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.net.Proxy;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Responses 协议适配器。
 *
 * <p>首版只映射普通文本、reasoning、工具调用和流式事件；服务端会话、服务端工具和
 * provider-specific continuation item 由后续持久化层显式接入。</p>
 */
@Slf4j
@Component
public class SpringAiResponsesAdapter implements SpringAiProtocolRouter.ProtocolAdapter {

    private final SpringAiResponsesMessageMapper messageMapper;
    private final SpringAiResponsesOptionsMapper optionsMapper;
    private final SpringAiResponseMapper responseMapper;
    private final ResponsesContinuationCodec continuationCodec;
    private final CuteConfig cuteConfig;
    private final Map<String, OpenAiResponsesChatModel> modelCache = new ConcurrentHashMap<>();

    public SpringAiResponsesAdapter(SpringAiResponsesMessageMapper messageMapper,
                                    SpringAiResponsesOptionsMapper optionsMapper,
                                    SpringAiResponseMapper responseMapper,
                                    ResponsesContinuationCodec continuationCodec,
                                    CuteConfig cuteConfig) {
        this.messageMapper = messageMapper;
        this.optionsMapper = optionsMapper;
        this.responseMapper = responseMapper;
        this.continuationCodec = continuationCodec;
        this.cuteConfig = cuteConfig;
    }

    public LlmResponse complete(LlmRequest request) {
        ChatResponse response = resolve(request.getSettings()).call(buildPrompt(request));
        LlmResponse mapped = responseMapper.toResponse(response);
        String providerState = continuationCodec.capture(response, request.getSettings());
        if (StringUtils.isBlank(providerState)) {
            return mapped;
        }
        return mapped.toBuilder()
                .metadata(Map.of(ResponsesContinuationCodec.METADATA_KEY, providerState))
                .build();
    }

    public SpringAiChatCompletionAdapter.SpringAiStreamCall stream(LlmRequest request) {
        Flux<ChatResponse> stream = resolve(request.getSettings()).stream(buildPrompt(request));
        return new SpringAiChatCompletionAdapter.SpringAiStreamCall(stream, response -> {
            LlmStreamEvent event = responseMapper.toStreamEvent(response);
            event.setProviderStateJson(continuationCodec.capture(response, request.getSettings()));
            return event;
        });
    }

    public void invalidateAll() {
        modelCache.clear();
    }

    private Prompt buildPrompt(LlmRequest request) {
        return new Prompt(messageMapper.convert(request.getMessages(), request.getSettings()),
                optionsMapper.map(request));
    }

    private OpenAiResponsesChatModel resolve(LLMSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("LLMSettings must not be null");
        }
        if (!ApiMode.RESPONSES.value().equalsIgnoreCase(
                StringUtils.defaultIfBlank(settings.getApiMode(), ApiMode.RESPONSES.value()))) {
            throw new IllegalArgumentException("当前模型未选择 responses 协议");
        }
        return modelCache.computeIfAbsent(buildCacheKey(settings), ignored -> createModel(settings));
    }

    private String buildCacheKey(LLMSettings settings) {
        return String.join("::",
                "responses",
                StringUtils.defaultString(settings.getModel()),
                StringUtils.trimToEmpty(settings.getBaseUrl()),
                resolveResponsesPath(settings),
                sha256Hex(StringUtils.defaultString(settings.getApiKey())),
                StringUtils.defaultString(StringUtils.trimToNull(cuteConfig.getLlmProxy())));
    }

    private String resolveResponsesPath(LLMSettings settings) {
        return StringUtils.isNotBlank(settings.getResponsesPath())
                ? settings.getResponsesPath().trim()
                : "/responses";
    }

    private String sha256Hex(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is unavailable", e);
        }
    }

    private OpenAiResponsesChatModel createModel(LLMSettings settings) {
        String baseUrl = StringUtils.trimToEmpty(settings.getBaseUrl());
        if (StringUtils.isBlank(baseUrl)) {
            throw new IllegalArgumentException("Base URL is not configured for model: " + settings.getModel());
        }
        String responsesPath = resolveResponsesPath(settings);
        String proxy = StringUtils.trimToNull(cuteConfig.getLlmProxy());
        OpenAiResponsesChatOptions.Builder optionsBuilder = OpenAiResponsesChatOptions.builder()
                .model(settings.getModel())
                .baseUrl(baseUrl)
                .apiKey(StringUtils.defaultString(settings.getApiKey()))
                .timeout(requestTimeout())
                .maxRetries(0);
        if (proxy != null) {
            Proxy parsedProxy = ProxySupport.parse(proxy);
            if (parsedProxy != null) {
                optionsBuilder.proxy(parsedProxy);
            }
        }
        String targetEndpoint = joinEndpoint(baseUrl, responsesPath);
        OpenAiResponsesChatModel model = OpenAiResponsesChatModel.builder()
                .options(optionsBuilder.build())
                .httpClientBuilderCustomizer(clientBuilder ->
                        clientBuilder.interceptor(new EndpointOverrideInterceptor(targetEndpoint)))
                .build();
        log.info("初始化 Spring AI ResponsesModel: model={}, baseUrl={}, responsesPath={}, proxy={}",
                settings.getModel(), baseUrl, responsesPath, proxy == null ? "direct" : proxy);
        return model;
    }

    private Duration requestTimeout() {
        Integer configured = cuteConfig.getLlmTimeoutSeconds();
        return Duration.ofSeconds(configured == null || configured <= 0 ? 1200 : configured);
    }

    private String joinEndpoint(String baseUrl, String path) {
        return StringUtils.removeEnd(baseUrl, "/") + "/" + StringUtils.removeStart(path, "/");
    }

    private static final class EndpointOverrideInterceptor implements Interceptor {
        private final HttpUrl endpoint;

        private EndpointOverrideInterceptor(String endpoint) {
            this.endpoint = HttpUrl.get(endpoint);
        }

        @Override
        public Response intercept(Chain chain) throws IOException {
            Request request = chain.request();
            if (request.url().encodedPath().endsWith("/responses")) {
                request = request.newBuilder().url(endpoint).build();
            }
            return chain.proceed(request);
        }
    }
}
