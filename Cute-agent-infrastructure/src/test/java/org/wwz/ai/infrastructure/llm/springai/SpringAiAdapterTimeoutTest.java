package org.wwz.ai.infrastructure.llm.springai;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.responses.OpenAiResponsesChatModel;
import org.wwz.ai.domain.agent.cute.config.CuteConfig;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.time.Duration;

public class SpringAiAdapterTimeoutTest {

    @Test
    public void chatCompletionUsesConfiguredTimeoutAndDisablesSdkRetries() throws Exception {
        CuteConfig cuteConfig = cuteConfig(1200);
        SpringAiChatCompletionAdapter adapter = new SpringAiChatCompletionAdapter(
                null, null, null, cuteConfig);

        OpenAiChatModel model = (OpenAiChatModel) invokeCreateModel(adapter, "createModel");

        Assert.assertEquals(Duration.ofMinutes(20), model.getOptions().getTimeout());
        Assert.assertEquals(0, model.getOptions().getMaxRetries());
    }

    @Test
    public void responsesUsesConfiguredTimeoutAndDisablesSdkRetries() throws Exception {
        CuteConfig cuteConfig = cuteConfig(1200);
        SpringAiResponsesAdapter adapter = new SpringAiResponsesAdapter(
                null, null, null, null, cuteConfig);

        OpenAiResponsesChatModel model =
                (OpenAiResponsesChatModel) invokeCreateModel(adapter, "createModel");

        Assert.assertEquals(Duration.ofMinutes(20), model.getOptions().getTimeout());
        Assert.assertEquals(0, model.getOptions().getMaxRetries());
    }

    private static CuteConfig cuteConfig(int timeoutSeconds) throws Exception {
        CuteConfig config = new CuteConfig();
        Field field = CuteConfig.class.getDeclaredField("llmTimeoutSeconds");
        field.setAccessible(true);
        field.set(config, timeoutSeconds);
        return config;
    }

    private static Object invokeCreateModel(Object adapter, String methodName) throws Exception {
        Method createModel = adapter.getClass().getDeclaredMethod(methodName, LLMSettings.class);
        createModel.setAccessible(true);
        return createModel.invoke(adapter, LLMSettings.builder()
                .model("deepseek-test")
                .baseUrl("http://127.0.0.1:3425/v1")
                .interfaceUrl("/chat/completions")
                .responsesPath("/responses")
                .apiKey("test-key")
                .build());
    }
}
