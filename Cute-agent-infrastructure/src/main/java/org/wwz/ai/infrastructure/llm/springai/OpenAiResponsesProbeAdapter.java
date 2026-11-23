package org.wwz.ai.infrastructure.llm.springai;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatOptions;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.agent.catalog.model.ModelConnectionTestResult;
import org.wwz.ai.domain.agent.catalog.port.IResponsesModelProbePort;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.ApiMode;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;

import java.io.IOException;
import java.time.Duration;
import java.util.List;

/**
 * 使用 Spring AI OpenAI Responses 模型执行真实最小探测。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class OpenAiResponsesProbeAdapter implements IResponsesModelProbePort {

    private final LlmModelCatalog modelCatalog;
    private final SpringAiMessageMapper messageMapper;

    @Override
    public ModelConnectionTestResult probe(String modelReference) {
        long started = System.currentTimeMillis();
        try {
            LLMSettings settings = modelCatalog.resolve(modelReference)
                    .orElseThrow(() -> new IllegalStateException("找不到可用模型配置：" + modelReference));
            if (!ApiMode.RESPONSES.value().equalsIgnoreCase(
                    StringUtils.defaultIfBlank(settings.getApiMode(), ApiMode.RESPONSES.value()))) {
                return new ModelConnectionTestResult(false, 0, "模型所属 API 未选择 responses 协议");
            }
            String responsesPath = StringUtils.defaultIfBlank(settings.getResponsesPath(), "/responses");
            String baseUrl = StringUtils.trimToEmpty(settings.getBaseUrl());
            if (baseUrl.isBlank()) {
                return new ModelConnectionTestResult(false, 0, "API baseUrl 未配置");
            }
            String endpoint = joinEndpoint(baseUrl, responsesPath);
            OpenAiResponsesChatOptions options = OpenAiResponsesChatOptions.builder()
                    .model(settings.getModel())
                    .baseUrl(baseUrl)
                    .apiKey(StringUtils.defaultString(settings.getApiKey()))
                    .maxOutputTokens(1)
                    .temperature(0.0)
                    .timeout(Duration.ofMinutes(2))
                    .maxRetries(0)
                    .build();
            OpenAiResponsesChatModel model = OpenAiResponsesChatModel.builder()
                    .options(options)
                    .httpClientBuilderCustomizer(builder ->
                            builder.interceptor(new ResponsesEndpointInterceptor(endpoint)))
                    .build();
            Prompt prompt = new Prompt(List.of(new UserMessage("ping")));
            ChatResponse response = model.call(prompt);
            if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                return new ModelConnectionTestResult(false, 0, "Responses 返回无法解析");
            }
            return new ModelConnectionTestResult(true, System.currentTimeMillis() - started, "Responses 探测成功");
        } catch (Exception e) {
            log.warn("Responses 模型探测失败 modelReference={}", modelReference, e);
            return new ModelConnectionTestResult(false, 0, redact(e.getMessage()));
        }
    }

    private static String joinEndpoint(String baseUrl, String path) {
        return StringUtils.removeEnd(baseUrl, "/") + "/" + StringUtils.removeStart(path, "/");
    }

    private static String redact(String message) {
        if (message == null) {
            return "Responses 探测失败";
        }
        String value = message.replaceAll("(?i)(api[_-]?key|authorization|bearer)\\s*[:=]\\s*\\S+",
                "$1=[REDACTED]");
        return value.length() > 1024 ? value.substring(0, 1024) : value;
    }

    /** OpenAI Java SDK 会固定请求 /responses；这里支持 API 配置里的自定义 responsesPath。 */
    private static final class ResponsesEndpointInterceptor implements okhttp3.Interceptor {
        private final okhttp3.HttpUrl endpoint;

        private ResponsesEndpointInterceptor(String endpoint) {
            this.endpoint = okhttp3.HttpUrl.get(endpoint);
        }

        @Override
        public okhttp3.Response intercept(Chain chain) throws IOException {
            okhttp3.Request request = chain.request();
            if (request.url().encodedPath().endsWith("/responses")) {
                request = request.newBuilder().url(endpoint).build();
            }
            return chain.proceed(request);
        }
    }
}
