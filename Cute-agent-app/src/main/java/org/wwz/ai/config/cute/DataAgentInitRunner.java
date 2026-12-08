package org.wwz.ai.config.cute;


import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.commons.lang3.StringUtils;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;
import org.wwz.ai.application.agent.dataquery.initialization.DataAgentInitializationApplicationService;
import org.wwz.ai.config.cute.startup.H2SchemaBootstrap;
import org.wwz.ai.domain.agent.rag.capability.CapabilityRetryScheduler;
import org.wwz.ai.domain.agent.rag.model.config.DataQuerySettings;

/**
 * Adapts Spring startup ordering to the H2 bootstrap and DataAgent initialization use case.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataAgentInitRunner implements CommandLineRunner {

    private final H2SchemaBootstrap h2SchemaBootstrap;
    private final DataAgentInitializationApplicationService initializationApplicationService;
    private final DataQuerySettings dataQuerySettings;
    private final CapabilityRetryScheduler retryScheduler;

    @Override
    public void run(String... args) throws Exception {
        log.info("Starting DataAgent startup initialization");
        h2SchemaBootstrap.initializeIfConfigured();
        int embeddingDimension = resolveEmbeddingDimension();
        if (Boolean.TRUE.equals(dataQuerySettings.getForceRefresh())) {
            // 部署时显式重建索引仍保持 fail-fast：失败必须让启动失败。
            initializationApplicationService.initialize(embeddingDimension);
            return;
        }
        // 可选能力不阻塞应用启动；Python/ES 未就绪时由状态机安排重试。
        retryScheduler.submit(() -> {
            try {
                initializationApplicationService.initialize(embeddingDimension);
            } catch (Exception e) {
                log.error("DataAgent startup initialization failed", e);
            }
        });
    }

    private int resolveEmbeddingDimension() {
        String dimension = System.getenv("TEXT_EMBEDDING_DIMENSION");
        if (StringUtils.isBlank(dimension)) {
            return 1024;
        }
        try {
            return Integer.parseInt(dimension);
        } catch (NumberFormatException e) {
            log.warn("TEXT_EMBEDDING_DIMENSION 非法，回退默认值 1024: {}", dimension);
            return 1024;
        }
    }
}
