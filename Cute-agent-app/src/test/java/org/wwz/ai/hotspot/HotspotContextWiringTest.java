package org.wwz.ai.hotspot;

import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.Assert;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.wwz.ai.config.DataSourceConfig;
import org.wwz.ai.config.hotspot.HotspotDataSourceConfiguration;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.operations.port.HotspotStartupCheckPort;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobLeaseRecovery;
import org.wwz.ai.infrastructure.hotspot.source.HotspotHttpClient;
import org.wwz.ai.infrastructure.hotspot.source.MpAccountSourceAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import java.util.Set;

import static org.mockito.Mockito.mock;

public class HotspotContextWiringTest {

    @Test
    public void mainAndHotspotDataSourcesWireWithoutAmbiguity() {
        new ApplicationContextRunner()
                .withUserConfiguration(WiringConfig.class, DataSourceConfig.class,
                        HotspotDataSourceConfiguration.class, HotspotJobLeaseRecovery.class)
                .withPropertyValues(
                        "spring.profiles.active=wiring",
                        "spring.datasource.mysql.driver-class-name=org.h2.Driver",
                        "spring.datasource.mysql.url=jdbc:h2:mem:hotspot_wiring_main;MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "spring.datasource.mysql.username=sa",
                        "spring.datasource.mysql.password=",
                        "hotspot.datasource.driver-class-name=org.h2.Driver",
                        "hotspot.datasource.url=jdbc:h2:mem:hotspot_wiring_hot;MODE=MySQL;DB_CLOSE_DELAY=-1",
                        "hotspot.datasource.username=sa",
                        "hotspot.datasource.password=")
                .run(context -> {
                    Assert.assertNull(context.getStartupFailure());
                    Assert.assertSame(context.getBean("sqlSessionFactory"),
                            context.getBean(SqlSessionFactory.class));
                    Assert.assertSame(context.getBean("sqlSessionTemplate"),
                            context.getBean(SqlSessionTemplate.class));
                    Assert.assertNotNull(context.getBean(HotspotJobMapper.class));
                    Assert.assertNotNull(context.getBean(HotspotJobLeaseRecovery.class));
                });
    }

    @Test
    public void mpAccountAdapterCreatesThroughSpringConstructorInjection() {
        try (AnnotationConfigApplicationContext context = new AnnotationConfigApplicationContext()) {
            context.registerBean(HotspotProperties.class, HotspotProperties::new);
            context.register(HotspotHttpClient.class, MpAccountSourceAdapter.class);
            context.refresh();
            Assert.assertNotNull(context.getBean(MpAccountSourceAdapter.class));
        }
    }

    @Configuration(proxyBeanMethods = false)
    @EnableConfigurationProperties(HotspotProperties.class)
    static class WiringConfig {

        @Bean
        HotspotStartupCheckPort hotspotStartupCheckPort() {
            return new HotspotStartupCheckPort() {
                @Override
                public Set<String> existingTables() {
                    return Set.of();
                }

                @Override
                public boolean hasNgramFulltextOnSearchDocument() {
                    return false;
                }
            };
        }

        @Bean
        HotspotJobQueuePort hotspotJobQueuePort() {
            return mock(HotspotJobQueuePort.class);
        }
    }
}
