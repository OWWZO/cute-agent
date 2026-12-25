package org.wwz.ai.domain.agent.conversation;

import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;

import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 会话标题生成器：一次流式调用，只返回清洗后的标题。
 * <p>失败一律返回 empty，不向调用方抛业务异常；主对话不依赖标题结果。</p>
 */
@Slf4j
@Component
public class SessionTitleGenerator {

    /**
     * 标题正文只需要很短输出，但推理模型的思考 token 也计入 maxTokens；
     * 预算过小会在正文产出前耗尽，因此为推理 + JSON 预留足够空间。
     */
    private static final int MAX_TITLE_TOKENS = 8192;

    private final LlmCompletionPort completionPort;
    private final LlmModelCatalog modelCatalog;

    public SessionTitleGenerator(LlmCompletionPort completionPort, LlmModelCatalog modelCatalog) {
        this.completionPort = completionPort;
        this.modelCatalog = modelCatalog;
    }

    /**
     * @param query          首轮用户输入
     * @param sessionModel   会话当前模型；作为专用模型缺失时的回退
     * @param preferredModel 配置的标题专用模型；空表示不指定
     */
    public Optional<String> generate(String query,
                                     String sessionModel,
                                     String preferredModel,
                                     int maxInputChars,
                                     int maxTitleChars,
                                     long timeoutMs) {
        String input = StringUtils.left(
                StringUtils.trimToEmpty(query), Math.max(1, maxInputChars));
        if (StringUtils.isBlank(input)) {
            return Optional.empty();
        }
        LLMSettings settings = resolveSettings(preferredModel, sessionModel);
        if (settings == null) {
            log.debug("session title skipped: no usable model binding");
            return Optional.empty();
        }
        LlmRequest request = LlmRequest.builder()
                .model(settings.getModel())
                .settings(withTitleBudget(settings))
                .messages(SessionTitlePrompt.messages(input))
                .temperature(0.0)
                .build();
        String output;
        try {
            output = streamContentWithTimeout(request, timeoutMs);
        } catch (RuntimeException e) {
            log.warn("session title generation failed: {}", e.getMessage());
            return Optional.empty();
        }
        if (StringUtils.isBlank(output)) {
            log.warn("session title generation returned empty content: model={}",
                    settings.getModel());
            return Optional.empty();
        }
        return GeneratedTitleParser.parse(output, maxTitleChars);
    }

    private LLMSettings withTitleBudget(LLMSettings settings) {
        int budget = settings.getMaxTokens() > 0
                ? Math.min(MAX_TITLE_TOKENS, settings.getMaxTokens())
                : MAX_TITLE_TOKENS;
        return settings.toBuilder()
                .maxTokens(budget)
                // 标题不需要推理；置空让适配器不发送该字段，兼容不支持 reasoning 的模型。
                .reasoningEffort(null)
                .temperature(0.0)
                .build();
    }

    private LLMSettings resolveSettings(String preferredModel, String sessionModel) {
        for (String ref : new String[]{preferredModel, sessionModel, LlmModelCatalog.DEFAULT_MODEL}) {
            if (StringUtils.isBlank(ref)) {
                continue;
            }
            try {
                Optional<LLMSettings> resolved = modelCatalog.resolve(ref.trim());
                if (resolved.isPresent()) {
                    return resolved.get();
                }
            } catch (RuntimeException e) {
                log.warn("session title model resolve failed: model={} error={}", ref, e.getMessage());
            }
        }
        return null;
    }

    private String streamContentWithTimeout(LlmRequest request, long timeoutMs) {
        long effectiveTimeout = timeoutMs > 0 ? timeoutMs : 60_000L;
        CompletableFuture<String> future = new CompletableFuture<>();
        StringBuilder content = new StringBuilder();
        LlmCompletionPort.StreamCall call = completionPort.stream(request);
        call.subscribe(
                event -> {
                    if (event != null && event.getContent() != null) {
                        content.append(event.getContent());
                    }
                },
                future::completeExceptionally,
                () -> future.complete(content.toString()));
        try {
            return future.get(effectiveTimeout, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            call.cancel();
            future.cancel(true);
            throw new IllegalStateException("标题生成超时(" + effectiveTimeout + "ms)", e);
        } catch (InterruptedException e) {
            call.cancel();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("标题生成被中断", e);
        } catch (ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("标题生成失败: " + cause.getMessage(), cause);
        }
    }
}
