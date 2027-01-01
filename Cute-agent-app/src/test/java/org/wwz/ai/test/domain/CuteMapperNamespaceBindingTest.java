package org.wwz.ai.test.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.session.Configuration;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import javax.sql.DataSource;

/**
 * Cute Mapper XML namespace 装配回归。
 * 只验证 XML 能和迁移后的 DAO namespace 正常绑定，不依赖真实业务数据库。
 */
public class CuteMapperNamespaceBindingTest {

    @Test
    public void shouldLoadMigratedCuteMapperNamespaces() throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(testDataSource());
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath:/mybatis/mapper/*.xml"));
        factoryBean.setConfiguration(testConfiguration());

        SqlSessionFactory sqlSessionFactory = factoryBean.getObject();
        Assert.assertNotNull(sqlSessionFactory);

        Configuration configuration = sqlSessionFactory.getConfiguration();
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IDialogueRunLedgerDao.queryByRequestId"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao.querySessionView"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao.queryRecentSessionsByUserIdAfter"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IDialogueSessionLedgerDao.bumpEventSeq"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.ILlmInvocationLedgerDao.queryByRunId"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IToolInvocationLedgerDao.queryByRunId"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao.queryByRunId"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao.queryBySessionIdLimit"));
        // spec 034 第 5 批：timeline 改 runtime_events 事件追加 + 投影折叠，旧 upsert/queryByRunIds 已退役。
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao.insertEvent"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao.queryEventsByRunIds"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao.queryEventsBySession"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.ITimelineItemDao.queryMaxEventSeq"));
        // spec 034 第 5 批：附件登记与 widget/渠道投递新读模型语句同样锁住。
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao.insertAttachmentForArtifact"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IArtifactLedgerDao.queryAttachmentsByRequestId"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IRuntimeWidgetDao.listBySession"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IRuntimeWidgetDao.find"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IRuntimeWidgetDao.insert"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IRuntimeWidgetDao.updateStateCas"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.channel.dao.IChatEventTransportDao.insertInbound"));
        // 分页重载必须和接口同步注册，否则运行期才会报 Invalid bound statement。
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.ISubAgentDefinitionDao.queryPage"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.catalog.IAiClientApiConfigDao.queryPage"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.catalog.IAiClientApiConfigDao.queryEnabledLimit"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.catalog.IAiClientModelConfigDao.queryPage"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.catalog.IAiClientModelConfigDao.queryEnabledLimit"));
        Assert.assertTrue(configuration.hasStatement("org.wwz.ai.infrastructure.dao.cute.IToolOutputImageGenerationDao.queryPageByRequestSourceAndOwner"));
        // 上下文链原文回读依赖这条语句；声明了但 XML 没实现时运行期才报
        // "Invalid bound statement (not found)"，所以在这里锁住。
        // （第 4 批已把 selectHistoryBySession/selectSessionSummaries 换成
        // selectChainRowsBySession/selectAssemblyRows，断言随之更新。）
        Assert.assertTrue(configuration.hasStatement(
                "org.wwz.ai.infrastructure.dao.cute.IContextChainDao.selectChainRowsBySession"));
        Assert.assertTrue(configuration.hasStatement(
                "org.wwz.ai.infrastructure.dao.cute.IContextChainDao.selectAssemblyRows"));
    }

    private DataSource testDataSource() {
        DriverManagerDataSource dataSource = new DriverManagerDataSource();
        dataSource.setDriverClassName("org.h2.Driver");
        dataSource.setUrl("jdbc:h2:mem:cute_mapper_binding;MODE=MySQL;DB_CLOSE_DELAY=-1");
        dataSource.setUsername("sa");
        dataSource.setPassword("");
        return dataSource;
    }

    private MybatisConfiguration testConfiguration() {
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        return configuration;
    }
}
