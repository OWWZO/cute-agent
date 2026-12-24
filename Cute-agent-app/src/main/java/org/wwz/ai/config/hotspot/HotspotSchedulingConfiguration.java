package org.wwz.ai.config.hotspot;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration
@Profile("!test")
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
@EnableScheduling
public class HotspotSchedulingConfiguration {
}
