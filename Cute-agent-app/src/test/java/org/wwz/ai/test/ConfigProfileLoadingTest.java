package org.wwz.ai.test;

import org.junit.Assert;
import org.junit.Test;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/**
 * 配置文件加载回归。
 * 只验证 Spring Boot 默认配置装配结果，不拉起业务 Bean，避免噪音干扰根因判断。
 * <p>用 test resources 里的夹具配置链（config-profile-probe/）代替本机
 * gitignored 的 application-dev.yml：CI 干净环境没有 dev 配置，
 * 直接断言真实 dev 文件只会把环境差异误报成回归。
 */
public class ConfigProfileLoadingTest {

    @Test
    public void shouldLoadMysqlDatasourcePropertiesFromDefaultConfigurationChain() {
        try (ConfigurableApplicationContext context = new SpringApplicationBuilder(ConfigProbeApplication.class)
                .web(WebApplicationType.NONE)
                .run("--spring.main.banner-mode=off", "--spring.config.location=classpath:/config-profile-probe/")) {
            Assert.assertArrayEquals(new String[]{"dev"},
                    context.getEnvironment().getDefaultProfiles());
            Assert.assertEquals("com.mysql.cj.jdbc.Driver",
                    context.getEnvironment().getProperty("spring.datasource.mysql.driver-class-name"));
            Assert.assertNotNull(context.getEnvironment().getProperty("spring.datasource.mysql.url"));
        }
    }

    @TestConfiguration
    @ComponentScan(
            basePackages = "org.wwz.ai",
            excludeFilters = {
                    @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
                    @ComponentScan.Filter(type = FilterType.REGEX, pattern = "org\\.wwz\\.ai\\..*")
            }
    )
    static class ConfigProbeApplication {
    }
}
