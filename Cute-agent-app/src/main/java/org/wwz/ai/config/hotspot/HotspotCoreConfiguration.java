package org.wwz.ai.config.hotspot;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.site.HotspotSiteContent;
import org.wwz.ai.domain.hotspot.site.HotspotTopicCatalog;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

@Configuration
@EnableConfigurationProperties(HotspotProperties.class)
public class HotspotCoreConfiguration {

    @Bean
    @ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
    public HotspotIndustryPack hotspotIndustryPack(HotspotIndustryPackLoader loader) {
        return loader.pack();
    }

    @Bean
    public HotspotTopicCatalog hotspotTopicCatalog(HotspotTopicLoader loader) {
        return loader.catalog();
    }

    @Bean
    public HotspotSiteContent hotspotSiteContent(HotspotTopicLoader loader) {
        return loader.siteContent();
    }
}
