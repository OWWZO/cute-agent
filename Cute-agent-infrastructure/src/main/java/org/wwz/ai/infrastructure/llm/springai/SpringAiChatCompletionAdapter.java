package org.wwz.ai.infrastructure.llm.springai;

import lombok.extern.slf4j.Slf4j;
import okhttp3.HttpUrl;
import okhttp3.Interceptor;
import okhttp3.Request;
import okhttp3.Response;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmStreamEvent;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.retry.LlmProviderStreamException;
import org.wwz.ai.infrastructure.http.ProxySupport;
import reactor.core.Disposable;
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
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Chat Completions 协议适配器。
 *
 * <p>单独持有模型缓存，避免协议切换时把两种 SDK 模型实例混在同一个缓存键空间。</p>
 */
@Slf4j
@Component
public class SpringAiChatCompletionAdapter implements SpringAiProtocolRouter.ProtocolAdapter {

    private final SpringAiMessageMapper messageMapper;
    private final SpringAiOptionsMapper optionsMapper;
    private final SpringAiResponseMapper responseMapper;
    private final CuteConfig cuteConfig;
    private final Map<String, OpenAiChatModel> modelCache = new ConcurrentHashMap<>();

    public SpringAiChatCompletionAdapter(SpringAiMessageMapper messageMapper,
                                         SpringAiOptionsMapper optionsMapper,
                                         SpringAiResponseMapper responseMapper,
                                         CuteConfig cuteConfig) {
        this.messageMapper = messageMapper;
        this.optionsMapper = optionsMapper;
        this.responseMapper = responseMapper;
        this.cuteConfig = cuteConfig;
    }

    public LlmResponse complete(LlmRequest request) {
        ChatResponse response = resolve(request.getSettings()).call(buildPrompt(request));
        return responseMapper.toResponse(response);
    }

    public SpringAiStreamCall stream(LlmRequest request) {
        Flux<ChatResponse> stream = resolve(request.getSettings()).stream(buildPrompt(request));
        return new SpringAiStreamCall(stream, responseMapper::toStreamEvent);
    }

    public void invalidateAll() {
        modelCache.clear();
    }

    private Prompt buildPrompt(LlmRequest request) {
        return new Prompt(messageMapper.convert(request.getMessages()), optionsMapper.map(request));
    }

    private OpenAiChatModel resolve(LLMSettings settings) {
        if (settings == null) {
            throw new IllegalArgumentException("LLMSettings must not be null");
        }
        return modelCache.computeIfAbsent(buildCacheKey(settings), ignored -> createModel(settings));
    }

    private String buildCacheKey(LLMSettings settings) {
        return String.join("::",
                StringUtils.defaultString(settings.getModel()),
                StringUtils.trimToEmpty(settings.getBaseUrl()),
                resolveCompletionsPath(settings),
                sha256Hex(StringUtils.defaultString(settings.getApiKey())),
                StringUtils.defaultString(StringUtils.trimToNull(cuteConfig.getLlmProxy())));
    }

    private String resolveCompletionsPath(LLMSettings settings) {
        return StringUtils.isNotBlank(settings.getInterfaceUrl())
                ? settings.getInterfaceUrl().trim()
                : "/v1/chat/completions";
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

    private OpenAiChatModel createModel(LLMSettings settings) {
        String baseUrl = StringUtils.trimToEmpty(settings.getBaseUrl());
        if (StringUtils.isBlank(baseUrl)) {
            throw new IllegalArgumentException("Base URL is not configured for model: " + settings.getModel());
        }
        String completionsPath = resolveCompletionsPath(settings);
        String proxy = StringUtils.trimToNull(cuteConfig.getLlmProxy());
        OpenAiChatOptions.Builder optionsBuilder = OpenAiChatOptions.builder()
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
        String targetEndpoint = joinEndpoint(baseUrl, completionsPath);
        OpenAiChatModel model = OpenAiChatModel.builder()
                .options(optionsBuilder.build())
                .httpClientBuilderCustomizer(clientBuilder ->
                        clientBuilder.interceptor(new EndpointOverrideInterceptor(targetEndpoint)))
                .build();
        log.info("初始化 Spring AI ChatModel: model={}, baseUrl={}, completionsPath={}, proxy={}",
                settings.getModel(), baseUrl, completionsPath, proxy == null ? "direct" : proxy);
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
            if (request.url().encodedPath().endsWith("/chat/completions")) {
                request = request.newBuilder().url(endpoint).build();
            }
            return chain.proceed(request);
        }
    }

    static final class SpringAiStreamCall implements LlmCompletionPort.StreamCall {
        private final Flux<ChatResponse> stream;
        private final Function<ChatResponse, LlmStreamEvent> eventMapper;
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();

        SpringAiStreamCall(Flux<ChatResponse> stream,
                          Function<ChatResponse, LlmStreamEvent> eventMapper) {
            this.stream = stream;
            this.eventMapper = eventMapper;
        }

        @Override
        public void subscribe(java.util.function.Consumer<LlmStreamEvent> onEvent,
                              java.util.function.Consumer<Throwable> onError,
                              Runnable onComplete) {
            Disposable disposable = stream.subscribe(
                    response -> onEvent.accept(eventMapper.apply(response)),
                    error -> onError.accept(LlmProviderStreamException.wrap(error)),
                    onComplete);
            subscription.set(disposable);
            if (disposable.isDisposed()) {
                subscription.set(null);
            }
        }

        @Override
        public void cancel() {
            Disposable disposable = subscription.getAndSet(null);
            if (disposable != null && !disposable.isDisposed()) {
                disposable.dispose();
            }
        }
    }
}
