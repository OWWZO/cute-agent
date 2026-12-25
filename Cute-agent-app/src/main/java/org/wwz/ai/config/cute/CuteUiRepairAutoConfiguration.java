package org.wwz.ai.config.cute;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.wwz.ai.domain.agent.runtime.cuteui.CuteUiAutofixService;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;

/**
 * cute-ui JS 修复装配：domain 服务不带 Spring 注解（DDD 守卫：domain 不得
 * import Spring），开关与依赖在 app 层注入。修复默认开启，
 * 关闭设 CUTE_UI_REPAIR_ENABLED=false。
 */
@Configuration
public class CuteUiRepairAutoConfiguration {

    @Bean
    public CuteUiAutofixService cuteUiAutofixService(
            LlmCompletionPort completionPort,
            LlmModelCatalog modelCatalog,
            @Value("${autobots.autoagent.cuteui.repair.enabled:true}") boolean enabled) {
        return new CuteUiAutofixService(completionPort, modelCatalog, enabled);
    }
}
