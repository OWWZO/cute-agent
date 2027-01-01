package org.wwz.ai.hotspot;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.core.config.GlobalConfig;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.session.SqlSessionFactory;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.type.classreading.CachingMetadataReaderFactory;
import org.springframework.core.type.classreading.MetadataReaderFactory;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.List;

/**
 * 热点集成测试统一使用真实 MySQL 8.4，不用 H2 模拟队列、FULLTEXT ngram 或事务。
 */
public abstract class HotspotMySqlTestSupport {

    public static final MySQLContainer<?> MYSQL = new MySQLContainer<>(
            DockerImageName.parse("mysql:8.4"))
            .withDatabaseName("hotspot_test")
            .withUsername("hotspot")
            .withPassword("hotspot")
            .withConfigurationOverride("hotspot-mysql");

    private static final List<String> MIGRATIONS = List.of(
            "db/migrations/20261223_hotspot_core.sql",
            "db/migrations/20261224_hotspot_events_reports.sql",
            "db/migrations/20261225_hotspot_admin_infra.sql",
            "db/migrations/20261226_hotspot_publication_time.sql",
            "db/migrations/20261227_hotspot_report_candidates_lock.sql",
            "db/migrations/20270101_034_batch7_hotspot_infra.sql",
            "db/migrations/20270101_034_batch8_feed_domain.sql");

    protected static DataSource newDataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(MYSQL.getJdbcUrl());
        config.setUsername(MYSQL.getUsername());
        config.setPassword(MYSQL.getPassword());
        config.setMaximumPoolSize(8);
        config.setPoolName("HotspotTestPool");
        config.setConnectionInitSql("SET time_zone = '+00:00'");
        config.setTransactionIsolation("TRANSACTION_READ_COMMITTED");
        return new HikariDataSource(config);
    }

    protected static void applyMigrations(DataSource dataSource) {
        try (Connection connection = dataSource.getConnection()) {
            for (String migration : MIGRATIONS) {
                ScriptUtils.executeSqlScript(connection, new ClassPathResource(migration));
            }
        } catch (Exception e) {
            throw new IllegalStateException("failed to apply hotspot migrations", e);
        }
    }

    protected static String jdbcUrl() {
        return MYSQL.getJdbcUrl();
    }

    protected static String username() {
        return MYSQL.getUsername();
    }

    protected static String password() {
        return MYSQL.getPassword();
    }

    protected static SqlSessionTemplate newSqlSession(DataSource dataSource) {
        try {
            MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
            factoryBean.setDataSource(dataSource);
            GlobalConfig globalConfig = new GlobalConfig();
            GlobalConfig.DbConfig dbConfig = new GlobalConfig.DbConfig();
            dbConfig.setIdType(IdType.AUTO);
            globalConfig.setDbConfig(dbConfig);
            factoryBean.setGlobalConfig(globalConfig);
            Resource[] mappers = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:/mybatis/mapper/hotspot/*.xml");
            if (mappers.length > 0) {
                factoryBean.setMapperLocations(mappers);
            }
            SqlSessionFactory factory = factoryBean.getObject();
            if (factory == null) {
                throw new IllegalStateException("hotspot SqlSessionFactory is null");
            }
            PathMatchingResourcePatternResolver resolver = new PathMatchingResourcePatternResolver();
            MetadataReaderFactory metadataReaderFactory = new CachingMetadataReaderFactory();
            for (Resource mapperResource : resolver.getResources(
                    "classpath*:org/wwz/ai/infrastructure/hotspot/dao/**/*.class")) {
                String className = metadataReaderFactory.getMetadataReader(mapperResource)
                        .getClassMetadata().getClassName();
                Class<?> mapper = Class.forName(className);
                if (mapper.isInterface() && mapper.isAnnotationPresent(Mapper.class)
                        && !factory.getConfiguration().hasMapper(mapper)) {
                    factory.getConfiguration().addMapper(mapper);
                }
            }
            return new SqlSessionTemplate(factory);
        } catch (Exception e) {
            throw new IllegalStateException("failed to build hotspot SqlSessionTemplate", e);
        }
    }

    protected static PlatformTransactionManager transactionManager(DataSource dataSource) {
        return new DataSourceTransactionManager(dataSource);
    }
}
