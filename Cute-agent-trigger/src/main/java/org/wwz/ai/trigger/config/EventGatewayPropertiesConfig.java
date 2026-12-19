package org.wwz.ai.trigger.config;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(EventGatewayProperties.class)
public class EventGatewayPropertiesConfig {
}
