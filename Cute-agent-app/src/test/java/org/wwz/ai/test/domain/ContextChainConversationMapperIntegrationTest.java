package org.wwz.ai.test.domain;

import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.extension.spring.MybatisSqlSessionFactoryBean;
import org.apache.ibatis.reflection.factory.DefaultObjectFactory;
import org.apache.ibatis.session.SqlSession;
import org.apache.ibatis.session.SqlSessionFactory;
import org.junit.Assert;
import org.junit.Test;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.wwz.ai.domain.agent.ledger.model.ContextConversationRow;
import org.wwz.ai.infrastructure.dao.cute.IContextConversationReadDao;

import javax.sql.DataSource;
import java.util.List;

/**
 * 真正走 MyBatis ObjectFactory 与 resultMap 的上下文链联表查询回归。
 */
public class ContextChainConversationMapperIntegrationTest {

    @Test
    public void queryBySessionIdsInstantiatesResultMapRow() throws Exception {
        DataSource dataSource = new DriverManagerDataSource(
                "jdbc:h2:mem:context_chain_conversation_mapper;MODE=MySQL;DB_CLOSE_DELAY=-1", "sa", "");
        JdbcTemplate jdbc = new JdbcTemplate(dataSource);
        createSchema(jdbc);

        try (SqlSession session = mapperFactory(dataSource).openSession(true)) {
            ContextConversationRow constructed = new DefaultObjectFactory()
                    .create(ContextConversationRow.class);
            Assert.assertNotNull("MyBatis 默认 ObjectFactory 必须能实例化 resultMap 类型", constructed);

            IContextConversationReadDao dao =
                    session.getMapper(IContextConversationReadDao.class);
            List<ContextConversationRow> rows = dao.queryBySessionIds(List.of("session-1"));

            Assert.assertEquals(1, rows.size());
            ContextConversationRow row = rows.get(0);
            Assert.assertEquals("msg-2", row.getMessageId());
            Assert.assertEquals("session-1", row.getSessionId());
            Assert.assertEquals("req-1", row.getRequestId());
            Assert.assertEquals("ASSISTANT", row.getRole());
            Assert.assertEquals("继续吗", row.getContent());
            Assert.assertEquals(Long.valueOf(1L), row.getSeq());
            Assert.assertNotNull(row.getCreateTime());
        }
    }

    private static SqlSessionFactory mapperFactory(DataSource dataSource) throws Exception {
        MybatisSqlSessionFactoryBean factoryBean = new MybatisSqlSessionFactoryBean();
        factoryBean.setDataSource(dataSource);
        factoryBean.setMapperLocations(new PathMatchingResourcePatternResolver()
                .getResources("classpath:/mybatis/mapper/context_conversation_read_mapper.xml"));
        MybatisConfiguration configuration = new MybatisConfiguration();
        configuration.setMapUnderscoreToCamelCase(true);
        factoryBean.setConfiguration(configuration);
        return factoryBean.getObject();
    }

    private static void createSchema(JdbcTemplate jdbc) {
        jdbc.execute("CREATE TABLE agent_context_items ("
                + "context_item_id VARCHAR(128) PRIMARY KEY,"
                + "owner_user_id VARCHAR(64) NOT NULL,"
                + "session_id VARCHAR(128) NOT NULL,"
                + "agent_id VARCHAR(128) NOT NULL,"
                + "seq BIGINT NOT NULL,"
                + "item_kind VARCHAR(64),"
                + "request_id VARCHAR(128),"
                + "run_id VARCHAR(128),"
                + "message_id VARCHAR(128),"
                + "variant_json VARCHAR(2048),"
                + "token_estimate INT,"
                + "created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP"
                + ")");
        jdbc.execute("CREATE TABLE runtime_messages ("
                + "message_id VARCHAR(128) PRIMARY KEY,"
                + "owner_user_id VARCHAR(64) NOT NULL,"
                + "session_id VARCHAR(128),"
                + "role VARCHAR(32),"
                + "message_kind VARCHAR(32),"
                + "body_text VARCHAR(1024),"
                + "visibility VARCHAR(32)"
                + ")");
        jdbc.update("INSERT INTO runtime_messages "
                + "(message_id, owner_user_id, session_id, role, message_kind, body_text, visibility) "
                + "VALUES ('msg-2', 'root', 'session-1', 'assistant', 'intermediate', '继续吗', 'visible')");
        jdbc.update("INSERT INTO agent_context_items "
                + "(context_item_id, owner_user_id, session_id, agent_id, seq, item_kind, "
                + "request_id, run_id, message_id, variant_json, token_estimate) "
                + "VALUES ('item-1', 'root', 'session-1', 'agent-1', 1, 'assistant_message', "
                + "'req-1', '9', 'msg-2', '{\"messageKind\":\"assistant\",\"visibility\":\"ALL\"}', 4)");
    }
}
