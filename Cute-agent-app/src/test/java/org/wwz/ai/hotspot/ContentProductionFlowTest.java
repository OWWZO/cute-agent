package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONObject;
import org.junit.AfterClass;
import org.junit.Assert;
import org.junit.Assume;
import org.junit.BeforeClass;
import org.junit.Test;
import org.mybatis.spring.SqlSessionTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.collect.HotspotSourceCollectService;
import org.wwz.ai.application.hotspot.content.HotspotArticleUpsertService;
import org.wwz.ai.application.hotspot.editorial.HotspotAnalysisService;
import org.wwz.ai.application.hotspot.editorial.HotspotScoringService;
import org.wwz.ai.application.hotspot.editorial.HotspotWritingService;
import org.wwz.ai.application.hotspot.events.HotspotDigestGate;
import org.wwz.ai.application.hotspot.events.HotspotDigestService;
import org.wwz.ai.application.hotspot.events.HotspotGroupingService;
import org.wwz.ai.application.hotspot.events.HotspotSelectionValueService;
import org.wwz.ai.application.hotspot.events.HotspotRelatedStoryService;
import org.wwz.ai.application.hotspot.job.AnalyzeJobHandler;
import org.wwz.ai.application.hotspot.job.DigestJobHandler;
import org.wwz.ai.application.hotspot.job.ExtractBodyJobHandler;
import org.wwz.ai.application.hotspot.job.GroupJobHandler;
import org.wwz.ai.application.hotspot.job.GroupSignalJobHandler;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.application.hotspot.job.HotspotJobHandler;
import org.wwz.ai.application.hotspot.publication.HotspotPublicationService;
import org.wwz.ai.application.hotspot.reports.HotspotDailyReportService;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.domain.hotspot.content.ExtractedContent;
import org.wwz.ai.domain.hotspot.content.HotspotContentRepository;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.IndexedFact;
import org.wwz.ai.domain.hotspot.events.GroupingPolicy.StoryCandidate;
import org.wwz.ai.domain.hotspot.events.HotspotEditorialIndexPort;
import org.wwz.ai.domain.hotspot.events.HotspotEventRepository;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotEmbeddingPort;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.publication.port.HotspotPublicationRepository;
import org.wwz.ai.domain.hotspot.reports.HotspotReportRepository;
import org.wwz.ai.domain.hotspot.source.HotspotSourceAdapter;
import org.wwz.ai.domain.hotspot.source.SourceCandidate;
import org.wwz.ai.domain.hotspot.source.SourceFetchResult;
import org.wwz.ai.domain.hotspot.source.port.HotspotSourceRepository;
import org.wwz.ai.infrastructure.hotspot.content.HotspotContentRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotAnalysisMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotArticleMapper;
import org.wwz.ai.infrastructure.hotspot.dao.content.HotspotEditorialOverrideMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotCacheVersionMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotPublicationMapper;
import org.wwz.ai.infrastructure.hotspot.dao.publication.HotspotSearchDocumentMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotFetchRunMapper;
import org.wwz.ai.infrastructure.hotspot.dao.source.HotspotSourceMapper;
import org.wwz.ai.infrastructure.hotspot.events.ActiveEditorialIndex;
import org.wwz.ai.infrastructure.hotspot.events.HotspotEventRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.events.HotspotSelectionRecallAdapter;
import org.wwz.ai.infrastructure.hotspot.publication.HotspotPublicationRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.reports.HotspotReportRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.source.HotspotSourceRepositoryAdapter;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.JobStatus;
import org.wwz.ai.types.hotspot.enums.ParticipationMode;
import org.wwz.ai.types.hotspot.enums.ReportKind;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;
import org.wwz.ai.types.hotspot.enums.Visibility;

import javax.sql.DataSource;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

public class ContentProductionFlowTest extends HotspotMySqlTestSupport {

    private static final ZoneId BEIJING = ZoneId.of("Asia/Shanghai");
    private static DataSource dataSource;
    private static SqlSessionTemplate session;
    private static HotspotContentRepository content;
    private static HotspotSourceRepository sources;
    private static HotspotPublicationRepository publications;
    private static HotspotEventRepository events;
    private static HotspotReportRepository reports;
    private static HotspotIndustryPack pack;

    @BeforeClass
    public static void startDatabase() {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        session = newSqlSession(dataSource);
        content = new HotspotContentRepositoryAdapter(dataSource);
        sources = new HotspotSourceRepositoryAdapter(
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotFetchRunMapper.class));
        publications = new HotspotPublicationRepositoryAdapter(
                session.getMapper(HotspotArticleMapper.class),
                session.getMapper(HotspotSourceMapper.class),
                session.getMapper(HotspotAnalysisMapper.class),
                session.getMapper(HotspotEditorialOverrideMapper.class),
                session.getMapper(HotspotPublicationMapper.class),
                session.getMapper(HotspotSearchDocumentMapper.class),
                session.getMapper(HotspotCacheVersionMapper.class));
        events = new HotspotEventRepositoryAdapter(dataSource);
        reports = new HotspotReportRepositoryAdapter(dataSource);
        HotspotProperties properties = new HotspotProperties();
        pack = new HotspotIndustryPackLoader(properties).pack();
    }

    @AfterClass
    public static void stopDatabase() {
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Test
    public void collectAnalyzeGroupDigestAndComposeDailyReport() {
        InMemoryQueue queue = new InMemoryQueue();
        HotspotModelPort model = model();
        HotspotEmbeddingPort embedding = embedding();
        AtomicInteger adapterCalls = new AtomicInteger();
        HotspotSourceAdapter adapter = new HotspotSourceAdapter() {
            @Override
            public SourceKind kind() {
                return SourceKind.RSS;
            }

            @Override
            public SourceFetchResult fetch(Source source, boolean force) {
                int call = adapterCalls.incrementAndGet();
                String title = "OpenAI 发布 GPT-5.2";
                return SourceFetchResult.builder()
                        .candidates(List.of(SourceCandidate.builder()
                                .url("https://example.com/article/" + call)
                                .title(title)
                                .publishedAt(Instant.now())
                                .publicationTime(Instant.now().toString())
                                .excerpt("OpenAI 发布 GPT-5.2，支持更长上下文和工具调用。")
                                .bodyText("OpenAI 发布 GPT-5.2，支持更长上下文和工具调用。官方已在 API 开放。")
                                .bodyStatus(BodyStatus.OK)
                                .build()))
                        .cursor(new JSONObject())
                        .build();
            }
        };
        HotspotArticleUpsertService upsert = new HotspotArticleUpsertService(content, sources, queue,
                (url, config) -> ExtractedContent.builder().ok(false).media(List.of()).build(), null);
        HotspotSourceCollectService collect = new HotspotSourceCollectService(
                sources, upsert, queue, List.of(adapter));
        HotspotPublicationService publicationService = new HotspotPublicationService(publications);
        HotspotAnalysisService analysis = new HotspotAnalysisService(content, sources,
                new HotspotScoringService(model, pack),
                new HotspotWritingService(model, pack),
                publicationService, queue, pack);
        HotspotEditorialIndexPort index = indexAdaptor();
        HotspotSelectionValueService selectionValue = new HotspotSelectionValueService(
                new HotspotSelectionRecallAdapter(dataSource), model, embedding, pack);
        HotspotGroupingService grouping = new HotspotGroupingService(events, content, publications,
                index, model, embedding, pack, selectionValue, publicationService);
        HotspotDigestService digest = new HotspotDigestService(events, model, pack);
        HotspotDigestGate gate = new HotspotDigestGate(events, queue);
        HotspotRelatedStoryService related = new HotspotRelatedStoryService(events);
        List<HotspotJobHandler> handlers = List.of(
                new ExtractBodyJobHandler(upsert),
                new AnalyzeJobHandler(analysis),
                new GroupJobHandler(grouping, gate),
                new GroupSignalJobHandler(grouping),
                new DigestJobHandler(digest, related));
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, handlers);

        Instant now = Instant.now();
        for (int i = 1; i <= 2; i++) {
            Source source = Source.builder()
                    .id("source-" + i)
                    .name("Test Source " + i)
                    .kind(SourceKind.RSS)
                    .config(new JSONObject())
                    .tier(Tier.T1)
                    .ownerEntityId("openai")
                    .participationMode(ParticipationMode.EDITORIAL)
                    .intervalMinutes(30)
                    .enabled(true)
                    .nextFetchAt(now)
                    .build();
            sources.insert(source);
            HotspotSourceCollectService.CollectResult collected = collect.collect(source.getId(), false);
            Assert.assertEquals(1, collected.getCreated());
        }
        int processed = dispatcher.dispatchAvailable("test-worker", Duration.ofSeconds(30), 60);
        Assert.assertTrue("queue should process analyze, group and digest jobs", processed >= 5);
        Assert.assertEquals(1, events.listActiveStories().size());
        long storyId = events.listActiveStories().get(0).getId();
        Assert.assertTrue(events.countStoryEvidence(storyId) >= 2);
        Assert.assertTrue(events.findLatestStoryDigest(storyId).isPresent());
        Assert.assertNotNull(events.findLatestStoryDigest(storyId).get().digest());
        Assert.assertFalse(publications.findPublication(
                content.findArticleByIdentityKey(
                        org.wwz.ai.domain.hotspot.content.ArticleIdentity.identityKey(
                                "https://example.com/article/1", null, null, "source-1", "OpenAI 发布 GPT-5.2"))
                        .orElseThrow().getId()).orElseThrow().getStoryId() == null);
        String articleId = content.findArticleByIdentityKey(
                org.wwz.ai.domain.hotspot.content.ArticleIdentity.identityKey(
                        "https://example.com/article/1", null, null, "source-1", "OpenAI 发布 GPT-5.2"))
                .orElseThrow().getId();
        Assert.assertEquals("single", org.wwz.ai.domain.hotspot.model.Analysis.analysisScope(
                content.findLatestAnalysis(articleId).orElseThrow().getOutput()));

        LocalDate today = LocalDate.now(BEIJING);
        LocalDate reportDate = LocalTime.now(BEIJING).isBefore(LocalTime.of(8, 0))
                ? today : today.plusDays(1);
        HotspotDailyReportService daily = new HotspotDailyReportService(reports, events, pack);
        HotspotDailyReportService.DailyResult result = daily.compose(reportDate.toString(), "test");
        Assert.assertTrue(result.getEntries() >= 1);
        Assert.assertTrue(reports.find(ReportKind.DAILY, reportDate.toString()).isPresent());
        JSONObject reportContent = org.wwz.ai.application.hotspot.support.HotspotJson.payload(
                reports.find(ReportKind.DAILY, reportDate.toString()).orElseThrow().getContent());
        Assert.assertNotNull(reportContent.getJSONArray("sections"));
        Assert.assertFalse(reportContent.getJSONArray("sections").isEmpty());
    }

    @Test
    public void compositeAnalysisStoresScopeAndDoesNotFoundStory() {
        InMemoryQueue queue = new InMemoryQueue();
        HotspotModelPort model = request -> {
            String content = switch (request.getPurpose()) {
                case "prefilter_article" -> "{\"label\":\"PASS\"}";
                case "score_article" -> "{\"attentionScore\":80}";
                case "structure_article" -> """
                        {"category":"ai-models","tags":["模型发布"],"subjects":["OpenAI"],
                         "scope":"composite",
                         "fact":{"subject":"OpenAI","action":"LAUNCH","object":"GPT-5.2","evidence":"官方博客"}}
                        """;
                case "understand_article" -> """
                        {"titleZh":"本周 AI 盘点","summaryZh":"汇总本周多个 AI 事件。",
                         "editorialJudgment":"汇总稿"}
                        """;
                case "group_gray" -> "{\"decisions\":[]}";
                case "selection_value" -> "{\"addsValue\":false,\"reason\":\"汇总稿\"}";
                default -> "{}";
            };
            return HotspotModelPort.ModelCompletion.builder()
                    .receiptId(1L)
                    .model("flow-model")
                    .content(content)
                    .build();
        };
        HotspotEmbeddingPort embedding = embedding();
        HotspotSourceAdapter adapter = new HotspotSourceAdapter() {
            @Override
            public SourceKind kind() {
                return SourceKind.RSS;
            }

            @Override
            public SourceFetchResult fetch(Source source, boolean force) {
                return SourceFetchResult.builder()
                        .candidates(List.of(SourceCandidate.builder()
                                .url("https://example.com/composite")
                                .title("本周 AI 盘点：GPT-5.2 与 Claude Opus")
                                .publishedAt(Instant.now())
                                .publicationTime(Instant.now().toString())
                                .excerpt("本周 AI 盘点：GPT-5.2 与 Claude Opus。")
                                .bodyText("本周 AI 盘点：GPT-5.2 与 Claude Opus，涵盖模型发布、融资与算力。")
                                .bodyStatus(BodyStatus.OK)
                                .build()))
                        .cursor(new JSONObject())
                        .build();
            }
        };
        HotspotArticleUpsertService upsert = new HotspotArticleUpsertService(content, sources, queue,
                (url, config) -> ExtractedContent.builder().ok(false).media(List.of()).build(), null);
        HotspotSourceCollectService collect = new HotspotSourceCollectService(
                sources, upsert, queue, List.of(adapter));
        HotspotPublicationService publicationService = new HotspotPublicationService(publications);
        HotspotAnalysisService analysis = new HotspotAnalysisService(content, sources,
                new HotspotScoringService(model, pack),
                new HotspotWritingService(model, pack),
                publicationService, queue, pack);
        HotspotEditorialIndexPort index = indexAdaptor();
        HotspotSelectionValueService selectionValue = new HotspotSelectionValueService(
                new HotspotSelectionRecallAdapter(dataSource), model, embedding, pack);
        HotspotGroupingService grouping = new HotspotGroupingService(events, content, publications,
                index, model, embedding, pack, selectionValue, publicationService);
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(
                new ExtractBodyJobHandler(upsert),
                new AnalyzeJobHandler(analysis),
                new GroupJobHandler(grouping, new HotspotDigestGate(events, queue)),
                new GroupSignalJobHandler(grouping)));
        int storiesBefore = events.listActiveStories().size();

        Source source = Source.builder()
                .id("source-composite")
                .name("Composite Source")
                .kind(SourceKind.RSS)
                .config(new JSONObject())
                .tier(Tier.T1)
                .ownerEntityId("openai")
                .participationMode(ParticipationMode.EDITORIAL)
                .intervalMinutes(30)
                .enabled(true)
                .nextFetchAt(Instant.now())
                .build();
        sources.insert(source);
        collect.collect(source.getId(), false);
        dispatcher.dispatchAvailable("test-worker", Duration.ofSeconds(30), 30);

        String articleId = content.findArticleByIdentityKey(
                org.wwz.ai.domain.hotspot.content.ArticleIdentity.identityKey(
                        "https://example.com/composite", null, null, "source-composite",
                        "本周 AI 盘点：GPT-5.2 与 Claude Opus")).orElseThrow().getId();
        Assert.assertEquals("composite", org.wwz.ai.domain.hotspot.model.Analysis.analysisScope(
                content.findLatestAnalysis(articleId).orElseThrow().getOutput()));
        Assert.assertNull(publications.findPublication(articleId).orElseThrow().getStoryId());
        Assert.assertNull(publications.findPublication(articleId).orElseThrow().getFactId());
        Assert.assertEquals(storiesBefore, events.listActiveStories().size());
    }

    private static HotspotEditorialIndexPort indexAdaptor() {
        ActiveEditorialIndex index = new ActiveEditorialIndex(events, content, publications, pack);
        return new HotspotEditorialIndexPort() {
            @Override
            public List<IndexedFact> activeFacts(Instant at) {
                return index.activeFacts(at);
            }

            @Override
            public List<StoryCandidate> activeStories(Instant at) {
                return index.activeStories(at);
            }

            @Override
            public void upsert(IndexedFact fact) {
                index.upsert(fact);
            }

            @Override
            public void removeFact(long factId) {
                index.removeFact(factId);
            }

            @Override
            public void invalidateFact(long factId) {
                index.invalidateFact(factId);
            }

            @Override
            public void invalidateStory(long storyId) {
                index.invalidateStory(storyId);
            }

            @Override
            public void refresh(Instant at) {
                index.refresh(at);
            }

            @Override
            public org.wwz.ai.domain.hotspot.events.GroupingPolicy.PreFilterSets preFilterSets(Instant at) {
                return index.preFilterSets(at);
            }
        };
    }

    private static HotspotModelPort model() {
        return request -> {
            String content = switch (request.getPurpose()) {
                case "prefilter_article" -> "{\"label\":\"PASS\"}";
                case "score_article" -> "{\"attentionScore\":80}";
                case "structure_article" -> """
                        {"category":"ai-models","tags":["模型发布"],"subjects":["OpenAI"],
                         "scope":"single",
                         "fact":{"subject":"OpenAI","action":"LAUNCH","object":"GPT-5.2","evidence":"官方博客"}}
                        """;
                case "understand_article" -> """
                        {"titleZh":"OpenAI 发布 GPT-5.2","summaryZh":"OpenAI 发布 GPT-5.2，支持更长上下文和工具调用。",
                         "editorialJudgment":"重要发布"}
                        """;
                case "group_gray" -> "{\"decisions\":[]}";
                case "selection_value" -> "{\"addsValue\":true,\"reason\":\"提供了新的发布细节\"}";
                case "story_digest" -> """
                        {"title":"OpenAI 发布 GPT-5.2",
                         "digest":"OpenAI 发布 GPT-5.2，支持更长上下文和工具调用，官方已在 API 开放。"}
                        """;
                default -> "{}";
            };
            return HotspotModelPort.ModelCompletion.builder()
                    .receiptId(1L)
                    .model("flow-model")
                    .content(content)
                    .build();
        };
    }

    private static HotspotEmbeddingPort embedding() {
        return (model, texts) -> {
            List<List<Float>> vectors = new ArrayList<>();
            for (int i = 0; i < texts.size(); i++) {
                List<Float> vector = new ArrayList<>();
                vector.add(1f);
                for (int d = 1; d < 256; d++) {
                    vector.add(0f);
                }
                vectors.add(vector);
            }
            return HotspotEmbeddingPort.EmbeddingBatch.builder()
                    .model(model)
                    .available(true)
                    .vectors(vectors)
                    .build();
        };
    }

    private static final class InMemoryQueue implements HotspotJobQueuePort {

        private final Map<Long, Job> jobs = new LinkedHashMap<>();
        private final AtomicInteger ids = new AtomicInteger();

        @Override
        public void enqueue(String queue, String dedupeKey, Object payload, int priority,
                            int maxAttempts, Instant availableAt) {
            boolean duplicate = jobs.values().stream().anyMatch(job ->
                    job.getQueue().equals(queue) && job.getDedupeKey().equals(dedupeKey)
                            && (job.getStatus() == JobStatus.PENDING || job.getStatus() == JobStatus.RUNNING));
            if (duplicate) {
                return;
            }
            long id = ids.incrementAndGet();
            jobs.put(id, Job.builder()
                    .id(id)
                    .queue(queue)
                    .dedupeKey(dedupeKey)
                    .payload(payload)
                    .priority(priority)
                    .status(JobStatus.PENDING)
                    .attempts(0)
                    .maxAttempts(maxAttempts)
                    .availableAt(availableAt)
                    .build());
        }

        @Override
        public Optional<Job> claimNext(String queue, String worker, Duration lease) {
            for (Job job : jobs.values()) {
                if (job.getStatus() == JobStatus.PENDING && job.getQueue().equals(queue)) {
                    Job claimed = Job.builder()
                            .id(job.getId())
                            .queue(job.getQueue())
                            .dedupeKey(job.getDedupeKey())
                            .payload(job.getPayload())
                            .priority(job.getPriority())
                            .status(JobStatus.RUNNING)
                            .attempts(job.getAttempts() + 1)
                            .maxAttempts(job.getMaxAttempts())
                            .availableAt(job.getAvailableAt())
                            .build();
                    jobs.put(job.getId(), claimed);
                    return Optional.of(claimed);
                }
            }
            return Optional.empty();
        }

        @Override
        public boolean renewLease(Long jobId, String worker, int attempts, Duration lease) {
            return true;
        }

        @Override
        public boolean succeed(Long jobId, String worker, int attempts) {
            jobs.remove(jobId);
            return true;
        }

        @Override
        public boolean fail(Long jobId, String worker, int attempts, int maxAttempts,
                            String error, Instant availableAt) {
            Job job = jobs.get(jobId);
            if (job == null) {
                return false;
            }
            if (attempts >= maxAttempts) {
                jobs.remove(jobId);
            } else {
                jobs.put(jobId, Job.builder()
                        .id(job.getId())
                        .queue(job.getQueue())
                        .dedupeKey(job.getDedupeKey())
                        .payload(job.getPayload())
                        .priority(job.getPriority())
                        .status(JobStatus.PENDING)
                        .attempts(attempts)
                        .maxAttempts(maxAttempts)
                        .availableAt(availableAt)
                        .build());
            }
            return true;
        }

        @Override
        public int recoverExpiredLeases() {
            return 0;
        }

        @Override
        public int deadLetterExpiredLeases() {
            return 0;
        }
    }
}
