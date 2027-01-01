package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.Before;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mockito.Mockito;
import org.mybatis.spring.SqlSessionTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.events.HotspotSelectionValueService;
import org.wwz.ai.application.hotspot.ingest.HotspotIngestService;
import org.wwz.ai.application.hotspot.provider.HotspotBudgetService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.provider.HotspotPaidCallPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.hotspot.provider.HotspotPaidCallAdapter;
import org.wwz.ai.infrastructure.hotspot.content.HotspotContentRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.events.ActiveEditorialIndex;
import org.wwz.ai.infrastructure.hotspot.events.HotspotEventRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.events.HotspotSelectionRecallAdapter;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotReceiptRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicationRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.source.HotspotSourceRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.ReceiptStatus;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;

/**
 * T128：重复入库、重复任务投递、重复归组和重复付费调用都不产生重复资料、事件或费用。
 */
public class IdempotencyTest extends HotspotMySqlTestSupport {

    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static SqlSessionTemplate session;
    private static HotspotSourceRepositoryAdapter sourceRepository;
    private static HotspotContentRepositoryAdapter contentRepository;
    private static HotspotEventRepositoryAdapter eventRepository;
    private static HotspotJobQueue queue;
    private static HotspotIngestService ingestService;
    private static HotspotReceiptPort receiptPort;
    private static HotspotPaidCallAdapter paidCall;
    private static HotspotProperties properties;
    private static HotspotIndustryPack industryPack;
    private static HotspotPublicationRepository publicationRepository;
    private static HotspotGroupingService groupingService;
    private static HotspotPublicDbFixture db;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        session = newSqlSession(dataSource);
        db = new HotspotPublicDbFixture(dataSource);

        properties = new HotspotProperties();
        properties.setIngestToken("test-ingest-token-123456");
        properties.getBudget().setPerMinute(10);
        properties.getBudget().setPerHour(100);
        properties.getBudget().setPerDay(1000);
        industryPack = new HotspotIndustryPackLoader(properties).pack();

        sourceRepository = new HotspotSourceRepositoryAdapter(
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotFetchRunMapper.class));
        contentRepository = new HotspotContentRepositoryAdapter(dataSource);
        eventRepository = new HotspotEventRepositoryAdapter(dataSource);
        publicationRepository = new HotspotPublicationRepositoryAdapter(
                session.getMapper(HotspotArticleMapper.class),
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotAnalysisMapper.class),
                session.getMapper(HotspotEditorialOverrideMapper.class),
                session.getMapper(HotspotPublicationMapper.class),
                session.getMapper(HotspotSearchDocumentMapper.class),
                session.getMapper(HotspotCacheVersionMapper.class));
        queue = new HotspotJobQueue(session.getMapper(HotspotJobMapper.class));

        HotspotArticleUpsertService articleService = new HotspotArticleUpsertService(
                contentRepository, sourceRepository, queue, (url, config) -> null, null);
        ingestService = new HotspotIngestService(properties, sourceRepository,
                articleService, contentRepository);

        receiptPort = new HotspotReceiptRepositoryAdapter(
                session.getMapper(HotspotReceiptMapper.class),
                session.getMapper(HotspotReceiptAttemptMapper.class),
                session.getMapper(HotspotBudgetMapper.class));
        HotspotBudgetService budget = new HotspotBudgetService(receiptPort, properties);
        paidCall = new HotspotPaidCallAdapter(
                new HotspotReceiptService(receiptPort, budget, null));

        HotspotEditorialIndexPort index = new ActiveEditorialIndex(
                eventRepository, contentRepository, publicationRepository, industryPack);
        HotspotEmbeddingPort embedding = (model, texts) -> HotspotEmbeddingPort.EmbeddingBatch.builder()
                .model(model)
                .available(true)
                .vectors(texts.stream()
                        .map(text -> Collections.nCopies(256, 1.0f))
                        .toList())
                .build();
        groupingService = new HotspotGroupingService(eventRepository, contentRepository,
                publicationRepository, index, Mockito.mock(HotspotModelPort.class),
                embedding, industryPack,
                new HotspotSelectionValueService(new HotspotSelectionRecallAdapter(dataSource),
                        Mockito.mock(HotspotModelPort.class), embedding, industryPack),
                new HotspotPublicationService(publicationRepository));
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanTables() {
        for (String table : List.of("runtime_work_items", "runtime_llm_calls",
                "feed_budgets", "runtime_work_items", "hotspot_ingest_event",
                "memory_embeddings", "hotspot_grouping_decision",
                "hotspot_story_signal", "hotspot_fact_article", "hotspot_publication",
                "hotspot_analysis", "hotspot_article_revision",
                "hotspot_article_discovery", "hotspot_article", "hotspot_fact",
                "hotspot_story", "hotspot_source")) {
            jdbc.update("DELETE FROM " + table);
        }
    }

    @Test
    public void duplicateIngestWithTrackingParamsCreatesOneArticleRevisionAndJob() {
        JSONObject first = ingestBody("https://example.com/news/openai?utm_source=mail");
        Assert.assertEquals(1, ingestService.ingest(
                "Bearer test-ingest-token-123456", "client-a", first));
        JSONObject second = ingestBody("https://example.com/news/openai/?utm_medium=social");
        Assert.assertEquals(0, ingestService.ingest(
                "Bearer test-ingest-token-123456", "client-a", second));

        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_article"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_article_revision"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_article_discovery"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE queue IS NOT NULL"));
        Assert.assertEquals(2, count("SELECT COUNT(*) FROM hotspot_ingest_event WHERE status = 'ok'"));
    }

    @Test
    public void duplicateJobDeliveryKeepsOneRowAndDoesNotResetAttempts() {
        Instant now = Instant.now().minusSeconds(1);
        queue.enqueue("content.extract-body", "article:a-1:1:extract",
                Map.of("articleId", "a-1"), 0, 3, now);
        Job claimed = queue.claimNext("content.extract-body", "worker-1",
                Duration.ofSeconds(30)).orElseThrow();
        Assert.assertEquals(1, claimed.getAttempts());

        queue.enqueue("content.extract-body", "article:a-1:1:extract",
                Map.of("articleId", "changed"), 99, 9, now);

        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE queue IS NOT NULL"));
        Map<String, Object> row = jdbc.queryForMap(
                "SELECT status, attempts, locked_by, payload FROM runtime_work_items WHERE legacy_id = ?",
                claimed.getId());
        Assert.assertEquals("running", row.get("status"));
        Assert.assertEquals(1, ((Number) row.get("attempts")).intValue());
        Assert.assertEquals("worker-1", row.get("locked_by"));
        Assert.assertTrue(String.valueOf(row.get("payload")).contains("a-1"));
        Assert.assertFalse(String.valueOf(row.get("payload")).contains("changed"));
        Assert.assertFalse(queue.claimNext("content.extract-body", "worker-2",
                Duration.ofSeconds(30)).isPresent());
    }

    @Test
    public void repeatedGroupingKeepsSingleFactStoryMembershipAndSignal() {
        Instant now = Instant.now();
        insertEditorialFixture(now);

        HotspotGroupingService.ProcessResult first = groupingService.process("a-1");
        Assert.assertEquals("new-story", first.verdict());
        Long factId = first.factId();
        Long storyId = first.storyId();

        HotspotGroupingService.ProcessResult second = groupingService.process("a-1");
        Assert.assertEquals("kept", second.verdict());
        Assert.assertEquals(factId, second.factId());
        Assert.assertEquals(storyId, second.storyId());

        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_fact"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_story"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_fact_article"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM hotspot_story_signal"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM memory_embeddings WHERE kind IS NOT NULL"));
        Map<String, Object> grouping = jdbc.queryForMap(
                "SELECT fact_id, story_id FROM hotspot_publication WHERE article_id = 'a-1'");
        Assert.assertEquals(factId.longValue(), ((Number) grouping.get("fact_id")).longValue());
        Assert.assertEquals(storyId.longValue(), ((Number) grouping.get("story_id")).longValue());
    }

    @Test
    public void duplicatePaidCallReplaysWithoutSecondCharge() {
        AtomicInteger calls = new AtomicInteger();
        Supplier<String> supplier = () -> {
            calls.incrementAndGet();
            return "{\"items\":[]}";
        };
        HotspotPaidCallPort.PaidCallRequest request = HotspotPaidCallPort.PaidCallRequest.builder()
                .logicalKey("paid:idempotent")
                .service("socialdata")
                .purpose("source_fetch")
                .subject("source:s1")
                .request(Map.of("query", "OpenAI"))
                .build();

        HotspotPaidCallPort.PaidCallResult first = paidCall.execute(request, supplier);
        HotspotPaidCallPort.PaidCallResult second = paidCall.execute(request, supplier);

        Assert.assertFalse(first.isReplayed());
        Assert.assertTrue(second.isReplayed());
        Assert.assertEquals(first.getContent(), second.getContent());
        Assert.assertEquals(1, calls.get());
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_llm_calls WHERE logical_key IS NOT NULL"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE work_class = 'receipt_attempt'"));
        Assert.assertEquals(ReceiptStatus.COMPLETED.value(), jdbc.queryForObject(
                "SELECT status FROM runtime_llm_calls WHERE logical_key = 'paid:idempotent'",
                String.class));
    }

    private static JSONObject ingestBody(String url) {
        JSONObject item = new JSONObject();
        item.put("title", "OpenAI 发布 GPT-5.2");
        item.put("url", url);
        JSONObject body = new JSONObject();
        body.put("sourceId", "external-source");
        body.put("sourceName", "外部推送");
        body.put("items", List.of(item));
        return body;
    }

    private static void insertEditorialFixture(Instant now) {
        jdbc.update("""
                INSERT INTO hotspot_source
                    (id, name, kind, config, tags, tier, participation_mode,
                     site_fulltext, syndicate_fulltext, enabled, health)
                VALUES ('s-editorial', '示例来源', 'rss', '{}', '[]', 'T1', 'editorial',
                        1, 1, 1, 'ok')
                """);
        LocalDateTime published = utc(now.minus(Duration.ofHours(1)));
        jdbc.update("""
                INSERT INTO hotspot_article
                    (id, source_id, identity_key, url, title, published_at, discovered_at,
                     timeline_at, body_text, body_html, media, processing_state, grouping_status)
                VALUES ('a-1', 's-editorial', 'key-a-1', 'https://source.test/a-1',
                        'OpenAI 发布 GPT-5.2', ?, ?, ?, 'OpenAI 发布 GPT-5.2 正文',
                        '<p>OpenAI 发布 GPT-5.2 正文</p>', '[]', 'analyzed', 'pending')
                """, published, utc(now.minus(Duration.ofMinutes(50))), utc(now.minus(Duration.ofMinutes(40))));
        jdbc.update("""
                INSERT INTO hotspot_analysis
                    (article_id, input_revision, origin, relevance, category, tags, subjects,
                     title_zh, summary_zh, reason_zh, score, selected)
                VALUES ('a-1', 1, 'model', 'pass', 'ai-models', '["openai"]', '["OpenAI"]',
                        'OpenAI 发布 GPT-5.2', 'OpenAI 发布新模型', '重要发布', 86, 1)
                """);
        db.insertPublication("a-1", "s-editorial", "public", true, true,
                "OpenAI 发布 GPT-5.2", "OpenAI 发布新模型", "重要发布", "ai-models", 86,
                now.minus(Duration.ofHours(1)), null, null, "full", true, true,
                "https://source.test/a-1");
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
