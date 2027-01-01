package org.wwz.ai.hotspot;

import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.domain.hotspot.model.Publication;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicationRepositoryAdapter;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * 公开投影门禁：归组未完成或同一新闻已精选过时不占精选位，人工明确选中可以覆盖。
 */
public class HotspotSelectionGateTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static HotspotPublicationService publicationService;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        SqlSessionTemplate session = newSqlSession(dataSource);
        publicationService = new HotspotPublicationService(
                new HotspotPublicationRepositoryAdapter(
                        session.getMapper(HotspotArticleMapper.class),
                        session.getMapper(HotspotSourceMapper.class),
                        session.getMapper(HotspotAnalysisMapper.class),
                        session.getMapper(HotspotEditorialOverrideMapper.class),
                        session.getMapper(HotspotPublicationMapper.class),
                        session.getMapper(HotspotSearchDocumentMapper.class),
                        session.getMapper(HotspotCacheVersionMapper.class)));
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        for (String table : List.of("hotspot_editorial_override", "runtime_search_documents",
                "hotspot_selected_ledger", "hotspot_selected_state", "hotspot_publication",
                "hotspot_analysis", "hotspot_article", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    public void publicationWaitsForGroupingAndRejectsRepeatedNews() {
        insertEditorialFixture("pending", null);

        Publication waiting = publicationService.rebuild("a-1");
        Assert.assertTrue(waiting.isSelectionCandidate());
        Assert.assertFalse("归组未完成前不占精选位", waiting.isSelected());
        Assert.assertTrue("无事实归属的报道保留自己的席位", waiting.isSeat());
        Assert.assertNotNull("候选在分析完成时就确定释放时间", waiting.getSelectedReadyAt());

        jdbc.update("UPDATE hotspot_article SET grouping_status = 'complete' WHERE id = 'a-1'");
        Publication ready = publicationService.rebuild("a-1");
        Assert.assertTrue(ready.isSelected());
        Assert.assertTrue(ready.isSeat());
        Assert.assertNotNull(ready.getSelectedReadyAt());

        jdbc.update("""
                UPDATE hotspot_article SET selection_adds_value = 0,
                    selection_value_reason = '读者已在精选看过同一条新闻'
                WHERE id = 'a-1'
                """);
        Publication blocked = publicationService.rebuild("a-1");
        Assert.assertFalse("重复报道不再进入精选", blocked.isSelected());
        Assert.assertTrue(blocked.isSelectionCandidate());
        Assert.assertEquals("0", string("SELECT selected FROM hotspot_publication WHERE article_id = 'a-1'"));

        jdbc.update("""
                INSERT INTO hotspot_editorial_override (article_id, fields)
                VALUES ('a-1', '{"selected":true}')
                """);
        Publication overridden = publicationService.rebuild("a-1");
        Assert.assertTrue("人工明确选中可以覆盖模型判断", overridden.isSelected());
    }

    @Test
    public void nonPassingMaterialNeverBecomesSelectionCandidate() {
        insertEditorialFixture("complete", 0);
        jdbc.update("UPDATE hotspot_analysis SET relevance = 'block' WHERE article_id = 'a-1'");

        Publication publication = publicationService.rebuild("a-1");
        Assert.assertFalse(publication.isEligible());
        Assert.assertFalse(publication.isSelectionCandidate());
        Assert.assertFalse(publication.isSelected());
    }

    private static void insertEditorialFixture(String groupingStatus, Integer selectionAddsValue) {
        Instant now = Instant.now();
        LocalDateTime published = LocalDateTime.ofInstant(now.minus(Duration.ofHours(1)), ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO hotspot_source (id, name, kind, config, tags, tier, participation_mode,
                    site_fulltext, syndicate_fulltext, enabled, health)
                VALUES ('s-1', '示例来源', 'rss', '{}', '[]', 'T1', 'editorial', 1, 1, 1, 'ok')
                """);
        jdbc.update("""
                INSERT INTO hotspot_article (id, source_id, identity_key, url, title, published_at,
                    discovered_at, timeline_at, body_text, media, processing_state, grouping_status,
                    selection_adds_value)
                VALUES ('a-1', 's-1', 'key-a-1', 'https://source.test/a-1', 'OpenAI 发布 GPT-5.4',
                    ?, ?, ?, 'OpenAI 发布 GPT-5.4 正文', '[]', 'analyzed', ?, ?)
                """, published, published, published, groupingStatus, selectionAddsValue);
        jdbc.update("""
                INSERT INTO hotspot_analysis (article_id, input_revision, origin, relevance, category,
                    tags, subjects, title_zh, summary_zh, reason_zh, score, selected)
                VALUES ('a-1', 1, 'model', 'pass', 'ai-models', '["openai"]', '["OpenAI"]',
                    'OpenAI 发布 GPT-5.4', 'GPT-5.4 发布，上下文 512K。', '值得关注', 86, 1)
                """);
    }

    private static String string(String sql) {
        return jdbc.queryForObject(sql, String.class);
    }
}
