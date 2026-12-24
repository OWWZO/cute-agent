package org.wwz.ai.config.hotspot;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.wwz.ai.application.hotspot.operations.HotspotStartupValidator;
import org.wwz.ai.application.hotspot.source.HotspotSeedImporter;
import org.wwz.ai.domain.hotspot.operations.port.HotspotStartupCheckPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;

import javax.sql.DataSource;
import java.util.Objects;

/**
 * 热点独立 Hikari 连接池、MyBatis 会话工厂与事务管理器。
 */
@Configuration
@Profile("!test")
@ConditionalOnProperty(prefix = "hotspot.datasource", name = "url")
@MapperScan(basePackages = "org.wwz.ai.infrastructure.hotspot.dao",
        sqlSessionTemplateRef = "hotspotSqlSessionTemplate")
public class HotspotDataSourceConfiguration {

    @Bean("hotspotDataSource")
    public DataSource hotspotDataSource(HotspotProperties properties) {
        HotspotProperties.Datasource config = properties.getDatasource();
        HikariDataSource dataSource = new HikariDataSource();
        dataSource.setDriverClassName(config.getDriverClassName());
        dataSource.setJdbcUrl(config.getUrl());
        dataSource.setUsername(config.getUsername());
        dataSource.setPassword(config.getPassword());
        dataSource.setMaximumPoolSize(config.getMaximumPoolSize());
        dataSource.setMinimumIdle(config.getMinimumIdle());
        dataSource.setIdleTimeout(180000);
        dataSource.setConnectionTimeout(30000);
        dataSource.setMaxLifetime(1800000);
        dataSource.setConnectionInitSql("SET time_zone = '+00:00'");
        dataSource.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        dataSource.setPoolName("HotspotHikariPool");
        return dataSource;
    }

    @Bean("hotspotSqlSessionFactory")
    public SqlSessionFactory hotspotSqlSessionFactory(
            @Qualifier("hotspotDataSource") DataSource hotspotDataSource) throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(hotspotDataSource);
        GlobalConfig globalConfig = new GlobalConfig();
        GlobalConfig.DbConfig dbConfig = new GlobalConfig.DbConfig();
        dbConfig.setIdType(IdType.AUTO);
        globalConfig.setDbConfig(dbConfig);
        factoryBean.setGlobalConfig(globalConfig);
        PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
        Resource[] mappers = resolver.getResources("classpath*:/mybatis/mapper/hotspot/*.xml");
        if (mappers.length > 0) {
            factoryBean.setMapperLocations(mappers);
        }
        return Objects.requireNonNull(factoryBean.getObject());
    }

    @Bean("hotspotSqlSessionTemplate")
    public SqlSessionTemplate hotspotSqlSessionTemplate(
            @Qualifier("hotspotSqlSessionFactory") SqlSessionFactory factory) {
        return new SqlSessionTemplate(factory);
    }

    @Bean("hotspotTransactionManager")
    public PlatformTransactionManager hotspotTransactionManager(
            @Qualifier("hotspotDataSource") DataSource hotspotDataSource) {
        return new DataSourceTransactionManager(hotspotDataSource);
    }

    @Bean
    public HotspotStartupValidator hotspotStartupValidator(HotspotStartupCheckPort checkPort,
                                                           HotspotProperties properties) {
        return new HotspotStartupValidator(checkPort, properties);
    }

    @Bean
    @ConditionalOnProperty(prefix = "hotspot.startup", name = "validate", havingValue = "true")
    public ApplicationRunner hotspotStartupRunner(HotspotStartupValidator validator) {
        return args -> validator.validate();
    }

    @Bean
    @ConditionalOnProperty(prefix = "hotspot.seed", name = "enabled", havingValue = "true")
    public ApplicationRunner hotspotSeedRunner(HotspotSeedImporter importer) {
        return args -> importer.loadIfAbsent();
    }
}
