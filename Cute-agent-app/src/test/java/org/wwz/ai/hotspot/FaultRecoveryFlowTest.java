package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSONArray;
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
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.DockerClientFactory;
import org.wwz.ai.application.hotspot.job.HotspotJobDispatcher;
import org.wwz.ai.application.hotspot.job.HotspotJobHandler;
import org.wwz.ai.application.hotspot.operations.HotspotHeartbeatService;
import org.wwz.ai.application.hotspot.operations.HotspotWorkerLifecycle;
import org.wwz.ai.application.hotspot.provider.HotspotBudgetService;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptRecoveryJob;
import org.wwz.ai.application.hotspot.provider.HotspotReceiptService;
import org.wwz.ai.config.hotspot.HotspotWorkerRunner;
import org.wwz.ai.domain.agent.runtime.enums.RoleType;
import org.wwz.ai.domain.agent.runtime.llm.LLMSettings;
import org.wwz.ai.domain.agent.runtime.llm.LlmCompletionPort;
import org.wwz.ai.domain.agent.runtime.llm.LlmMessage;
import org.wwz.ai.domain.agent.runtime.llm.LlmModelCatalog;
import org.wwz.ai.domain.agent.runtime.llm.LlmRequest;
import org.wwz.ai.domain.agent.runtime.llm.LlmResponse;
import org.wwz.ai.domain.agent.runtime.llm.LlmUsage;
import org.wwz.ai.domain.hotspot.job.port.HotspotJobQueuePort;
import org.wwz.ai.domain.hotspot.model.Job;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.domain.hotspot.receipt.port.HotspotReceiptPort;
import org.wwz.ai.hotspot.provider.HotspotModelAdapter;
import org.wwz.ai.infrastructure.hotspot.dao.job.HotspotJobMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotBudgetMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptAttemptMapper;
import org.wwz.ai.infrastructure.hotspot.dao.receipt.HotspotReceiptMapper;
import org.wwz.ai.infrastructure.hotspot.job.HotspotJobQueue;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotModelGateway;
import org.wwz.ai.infrastructure.hotspot.provider.HotspotReceiptRepositoryAdapter;
import org.wwz.ai.infrastructure.hotspot.provider.ProviderCircuitBreaker;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.exception.HotspotErrorCode;
import org.wwz.ai.types.hotspot.exception.HotspotException;

import javax.sql.DataSource;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * T138：进程被杀、MySQL 短暂不可用、模型 429/500/超时、结果不明回执和重复投递恢复。
 */
public class FaultRecoveryFlowTest extends HotspotMySqlTestSupport {

    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static DataSource dataSource;
    private static JdbcTemplate jdbc;
    private static SqlSessionTemplate session;
    private static HotspotJobQueue queue;
    private static HotspotReceiptPort receiptPort;
    private static TransactionTemplate transactions;
    private static FakeOpenAiProcess fake;

    @BeforeClass
    public static void startInfrastructure() throws Exception {
        Assume.assumeTrue("Docker is required for MySQL 8.4 integration tests",
                DockerClientFactory.instance().isDockerAvailable());
        MYSQL.start();
        dataSource = newDataSource();
        applyMigrations(dataSource);
        jdbc = new JdbcTemplate(dataSource);
        session = newSqlSession(dataSource);
        queue = new HotspotJobQueue(session.getMapper(HotspotJobMapper.class));
        receiptPort = new HotspotReceiptRepositoryAdapter(
                session.getMapper(HotspotReceiptMapper.class),
                session.getMapper(HotspotReceiptAttemptMapper.class),
                session.getMapper(HotspotBudgetMapper.class));
        transactions = new TransactionTemplate(transactionManager(dataSource));
        fake = FakeOpenAiProcess.start();
    }

    @AfterClass
    public static void stopInfrastructure() {
        if (fake != null) {
            fake.close();
        }
        if (MYSQL.isRunning()) {
            MYSQL.stop();
        }
    }

    @Before
    public void cleanState() {
        for (String table : List.of("runtime_work_items", "runtime_work_items",
                "runtime_llm_calls", "feed_budgets", "user_preferences")) {
            jdbc.update("DELETE FROM " + table);
        }
        fake.mode("ok");
        fake.reset();
    }

    @Test
    public void rateLimitAndServerErrorRetryAfterProviderRecovers() {
        Fixture fixture = fixture();
        HotspotModelPort.ModelRequest rateLimited = modelRequest("fault:rate-limit");

        fake.mode("rate_limit");
        try {
            fixture.model.complete(rateLimited);
            Assert.fail("429 should fail the call");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("HTTP 429"));
        }
        Assert.assertEquals("failed", receiptStatus("fault:rate-limit"));
        Assert.assertEquals(1, receiptAttempts("fault:rate-limit"));

        fake.mode("ok");
        HotspotModelPort.ModelCompletion completed = fixture.model.complete(rateLimited);
        Assert.assertTrue(completed.getContent().contains("attentionScore"));
        Assert.assertEquals("completed", receiptStatus("fault:rate-limit"));
        Assert.assertEquals(2, receiptAttempts("fault:rate-limit"));

        HotspotModelPort.ModelRequest serverError = modelRequest("fault:server-error");
        fake.mode("server_error");
        try {
            fixture.model.complete(serverError);
            Assert.fail("500 should fail the call");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("HTTP 500"));
        }
        Assert.assertEquals("failed", receiptStatus("fault:server-error"));

        fake.mode("ok");
        fixture.model.complete(serverError);
        Assert.assertEquals("completed", receiptStatus("fault:server-error"));
        Assert.assertEquals(4, fake.logs().size());

        fixture.model.complete(serverError);
        Assert.assertEquals("replayed call must not reach the model again", 4, fake.logs().size());
        Assert.assertEquals(2, receiptAttempts("fault:server-error"));
    }

    @Test
    public void unknownOutcomeIsReleasedOnlyOnceAndNotResent() {
        Fixture fixture = fixture();
        HotspotModelPort.ModelRequest first = modelRequest("fault:unknown-once");

        fake.mode("accept_then_timeout");
        try {
            fixture.model.complete(first);
            Assert.fail("accepted then timed out call should fail");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        Assert.assertEquals("unknown", receiptStatus("fault:unknown-once"));
        Assert.assertEquals(1, fake.logs().size());
        JSONObject accepted = fake.logs().getJSONObject(0);
        Assert.assertEquals("accept_then_timeout", accepted.getString("result"));
        Assert.assertTrue(accepted.getBooleanValue("accepted"));

        try {
            fixture.model.complete(first);
            Assert.fail("unknown receipt must not be resent automatically");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
        }
        Assert.assertEquals(1, fake.logs().size());

        backdateReceipt("fault:unknown-once", Duration.ofMinutes(31));
        HotspotReceiptRecoveryJob.RecoveryResult released = fixture.recovery.runOnce();
        Assert.assertEquals(1, released.autoReleased());
        Assert.assertEquals("failed", receiptStatus("fault:unknown-once"));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items "
                + "WHERE auto_released = 1"));

        fake.mode("ok");
        HotspotModelPort.ModelCompletion recovered = fixture.model.complete(first);
        Assert.assertTrue(recovered.getContent().contains("attentionScore"));
        Assert.assertEquals(2, receiptAttempts("fault:unknown-once"));

        HotspotModelPort.ModelRequest secondUnknown = modelRequest("fault:unknown-twice");
        fake.mode("accept_then_timeout");
        try {
            fixture.model.complete(secondUnknown);
            Assert.fail("second unknown receipt should time out");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        backdateReceipt("fault:unknown-twice", Duration.ofMinutes(31));
        Assert.assertEquals(1, fixture.recovery.runOnce().autoReleased());
        try {
            fixture.model.complete(secondUnknown);
            Assert.fail("second unknown attempt should wait for a new result");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        backdateReceipt("fault:unknown-twice", Duration.ofMinutes(31));
        HotspotReceiptRecoveryJob.RecoveryResult again = fixture.recovery.runOnce();
        Assert.assertEquals(0, again.autoReleased());
        Assert.assertEquals("unknown", receiptStatus("fault:unknown-twice"));
    }

    @Test
    public void timeoutModeMarksUnknownAndIsNotResent() {
        Fixture fixture = fixture();
        HotspotModelPort.ModelRequest request = modelRequest("fault:timeout");
        fake.mode("timeout");
        try {
            fixture.model.complete(request);
            Assert.fail("timeout should fail the call");
        } catch (IllegalStateException expected) {
            Assert.assertTrue(expected.getMessage().contains("timeout"));
        }
        Assert.assertEquals("unknown", receiptStatus("fault:timeout"));
        Assert.assertEquals(1, fake.logs().size());
        Assert.assertEquals("timeout", fake.logs().getJSONObject(0).getString("result"));

        try {
            fixture.model.complete(request);
            Assert.fail("unknown timeout receipt must not be resent");
        } catch (HotspotException expected) {
            Assert.assertEquals(HotspotErrorCode.UPSTREAM_UNAVAILABLE, expected.getErrorCode());
        }
        Assert.assertEquals(1, fake.logs().size());
    }

    @Test
    public void killedProcessLeavesRecoverableLeaseWithoutResendingUnknownCall() {
        Fixture fixture = fixture();
        queue.enqueue("collect", "crash-job", Map.of("article", "a1"), 10, 5,
                Instant.now().minusSeconds(1));
        Job dead = transactions.execute(status ->
                queue.claimNext("collect", "worker-dead", Duration.ofSeconds(1))).orElseThrow();
        Assert.assertEquals("running", jobStatus("crash-job"));

        HotspotReceiptService.AttemptHandle pending = fixture.receipts.begin(
                HotspotReceiptService.ReceiptRequest.builder()
                        .logicalKey("fault:crash-call")
                        .service("llm")
                        .model("fake-model")
                        .purpose("score_article")
                        .subject("article:a1")
                        .request(Map.of("promptVersion", "v1"))
                        .build());
        Assert.assertFalse(pending.isReplayed());
        jdbc.update("UPDATE runtime_llm_calls SET updated_at = ? WHERE logical_key = ?",
                utc(Instant.now().minus(Duration.ofMinutes(11))), "fault:crash-call");

        jdbc.update("UPDATE runtime_work_items SET lease_expires_at = TIMESTAMPADD(SECOND, -1, NOW(3)) "
                + "WHERE id = ?", dead.getId());
        Assert.assertEquals(1, queue.recoverExpiredLeases());
        Assert.assertEquals("pending", jobStatus("crash-job"));
        jdbc.update("UPDATE runtime_work_items SET available_at = TIMESTAMPADD(SECOND, -1, NOW(3)) "
                + "WHERE id = ?", dead.getId());

        HotspotJobHandler crashingHandler = handler("collect",
                job -> fixture.model.complete(modelRequest("fault:crash-call")));
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue, List.of(crashingHandler));
        try {
            Assert.assertTrue(dispatcher.dispatchOnce("worker-new", Duration.ofSeconds(30)));
        } finally {
            dispatcher.shutdown();
        }

        Assert.assertEquals(0, fake.logs().size());
        Assert.assertEquals("unknown", receiptStatus("fault:crash-call"));
        Assert.assertEquals("pending", jobStatus("crash-job"));
        Assert.assertTrue(jobLastError("crash-job").contains("receipt outcome unknown"));
    }

    @Test
    public void mysqlOutageRetriesBackgroundPollWithoutLosingJob() {
        TogglingDataSource toggling = new TogglingDataSource(dataSource);
        SqlSessionTemplate outageSession = newSqlSession(toggling);
        HotspotJobQueue outageQueue = new HotspotJobQueue(
                outageSession.getMapper(HotspotJobMapper.class));
        outageQueue.enqueue("collect", "db-outage", Map.of("article", "a1"), 1, 5,
                Instant.now().minusSeconds(1));

        AtomicInteger sideEffects = new AtomicInteger();
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(outageQueue,
                List.of(handler("collect", job -> sideEffects.incrementAndGet())));
        HotspotProperties properties = new HotspotProperties();
        properties.getWorker().setBatchSize(5);
        HotspotWorkerLifecycle lifecycle = new HotspotWorkerLifecycle(
                Mockito.mock(HotspotHeartbeatService.class), properties, dispatcher);
        HotspotWorkerRunner runner = new HotspotWorkerRunner(dispatcher, properties, lifecycle);

        try {
            toggling.healthy = false;
            runner.poll();
            Assert.assertEquals(0, sideEffects.get());
            Assert.assertEquals("pending", jobStatus("db-outage"));

            toggling.healthy = true;
            runner.poll();
            Assert.assertEquals(1, sideEffects.get());
            Assert.assertEquals("succeeded", jobStatus("db-outage"));
        } finally {
            dispatcher.shutdown();
        }
    }

    @Test
    public void duplicateDeliveryReusesReceiptWithoutSecondCharge() {
        Fixture fixture = fixture();
        queue.enqueue("collect", "dup-job", Map.of("article", "a1"), 1, 5,
                Instant.now().minusSeconds(1));
        queue.enqueue("collect", "dup-job", Map.of("article", "a2"), 9, 5,
                Instant.now().minusSeconds(1));
        Assert.assertEquals(1, count("SELECT COUNT(*) FROM runtime_work_items WHERE queue IS NOT NULL AND dedupe_key = 'dup-job'"));

        AtomicInteger sideEffects = new AtomicInteger();
        HotspotJobDispatcher dispatcher = new HotspotJobDispatcher(queue,
                List.of(handler("collect", job -> {
                    sideEffects.incrementAndGet();
                    fixture.model.complete(modelRequest("fault:duplicate-call"));
                })));
        try {
            Assert.assertTrue(dispatcher.dispatchOnce("worker-1", Duration.ofSeconds(30)));
            Assert.assertEquals(1, sideEffects.get());
            Assert.assertEquals(1, fake.logs().size());
            Assert.assertEquals(1, receiptAttempts("fault:duplicate-call"));

            queue.enqueue("collect", "dup-job", Map.of("article", "a2"), 9, 5,
                    Instant.now().minusSeconds(1));
            Assert.assertTrue(dispatcher.dispatchOnce("worker-2", Duration.ofSeconds(30)));
            Assert.assertEquals(2, sideEffects.get());
            Assert.assertEquals("replayed receipt must not call the model twice",
                    1, fake.logs().size());
            Assert.assertEquals(1, receiptAttempts("fault:duplicate-call"));
            Assert.assertEquals("completed", receiptStatus("fault:duplicate-call"));
        } finally {
            dispatcher.shutdown();
        }
    }

    private static Fixture fixture() {
        HotspotProperties properties = new HotspotProperties();
        properties.getBudget().setPerMinute(100);
        properties.getBudget().setPerHour(1000);
        properties.getBudget().setPerDay(10000);
        HotspotBudgetService budget = new HotspotBudgetService(receiptPort, properties);
        ProviderCircuitBreaker health = new ProviderCircuitBreaker(dataSource);
        HotspotReceiptService receipts = new HotspotReceiptService(receiptPort, budget, health);
        HotspotReceiptRecoveryJob recovery = new HotspotReceiptRecoveryJob(receipts);

        LlmModelCatalog catalog = Mockito.mock(LlmModelCatalog.class);
        LLMSettings settings = LLMSettings.builder()
                .model("fake-model")
                .baseUrl(fake.baseUrl())
                .apiKey("test-key")
                .build();
        Mockito.when(catalog.resolve("default")).thenReturn(Optional.of(settings));
        LlmCompletionPort completion = new FakeOpenAiCompletionPort(fake.baseUrl(),
                Duration.ofMillis(300));
        HotspotModelGateway gateway = new HotspotModelGateway(catalog, completion);
        HotspotModelAdapter model = new HotspotModelAdapter(gateway, receipts);
        return new Fixture(receipts, recovery, model);
    }

    private static HotspotModelPort.ModelRequest modelRequest(String logicalKey) {
        return HotspotModelPort.ModelRequest.builder()
                .logicalKey(logicalKey)
                .purpose("score_article")
                .subject("article:a1")
                .promptVersion("v1")
                .systemPrompt("你是 AI热点 的事件注意力评分器。只返回合法 JSON attentionScore。")
                .userPrompt("【标题】\nOpenAI 发布 GPT-5.2\n\n【正文】\n"
                        + "OpenAI 发布 GPT-5.2，支持更长上下文和工具调用。")
                .temperature(0.2)
                .build();
    }

    private static HotspotJobHandler handler(String queueName, JobAction action) {
        return new HotspotJobHandler() {
            @Override
            public String queue() {
                return queueName;
            }

            @Override
            public void handle(Job job) throws Exception {
                action.run(job);
            }
        };
    }

    private static void backdateReceipt(String logicalKey, Duration age) {
        jdbc.update("UPDATE runtime_llm_calls SET updated_at = ? WHERE logical_key = ?",
                utc(Instant.now().minus(age)), logicalKey);
    }

    private static String receiptStatus(String logicalKey) {
        return jdbc.queryForObject("SELECT status FROM runtime_llm_calls WHERE logical_key = ?",
                String.class, logicalKey);
    }

    private static int receiptAttempts(String logicalKey) {
        Integer attempts = jdbc.queryForObject(
                "SELECT attempts FROM runtime_llm_calls WHERE logical_key = ?",
                Integer.class, logicalKey);
        return attempts == null ? 0 : attempts;
    }

    private static String jobStatus(String dedupeKey) {
        return jdbc.queryForObject("SELECT status FROM runtime_work_items WHERE dedupe_key = ?",
                String.class, dedupeKey);
    }

    private static String jobLastError(String dedupeKey) {
        return jdbc.queryForObject("SELECT last_error FROM runtime_work_items WHERE dedupe_key = ?",
                String.class, dedupeKey);
    }

    private static int count(String sql) {
        Integer value = jdbc.queryForObject(sql, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    @FunctionalInterface
    private interface JobAction {
        void run(Job job) throws Exception;
    }

    private record Fixture(HotspotReceiptService receipts,
                           HotspotReceiptRecoveryJob recovery,
                           HotspotModelAdapter model) {
    }

    private static final class TogglingDataSource extends DelegatingDataSource {
        private volatile boolean healthy = true;

        private TogglingDataSource(DataSource target) {
            super(target);
        }

        @Override
        public Connection getConnection() throws SQLException {
            if (!healthy) {
                throw new SQLException("simulated MySQL outage", "08006");
            }
            return super.getConnection();
        }

        @Override
        public Connection getConnection(String username, String password) throws SQLException {
            if (!healthy) {
                throw new SQLException("simulated MySQL outage", "08006");
            }
            return super.getConnection(username, password);
        }
    }

    private static final class FakeOpenAiCompletionPort implements LlmCompletionPort {
        private final String baseUrl;
        private final Duration timeout;

        private FakeOpenAiCompletionPort(String baseUrl, Duration timeout) {
            this.baseUrl = baseUrl;
            this.timeout = timeout;
        }

        @Override
        public LlmResponse complete(LlmRequest request) {
            JSONObject payload = new JSONObject();
            payload.put("model", request.getModel());
            JSONArray messages = new JSONArray();
            if (request.getMessages() != null) {
                for (LlmMessage message : request.getMessages()) {
                    JSONObject row = new JSONObject();
                    row.put("role", message.getRole() == null
                            ? RoleType.USER.getValue() : message.getRole().getValue());
                    row.put("content", message.getContent());
                    messages.add(row);
                }
            }
            payload.put("messages", messages);
            if (request.getTemperature() != null) {
                payload.put("temperature", request.getTemperature());
            }
            HttpRequest httpRequest = HttpRequest.newBuilder(
                            URI.create(baseUrl + "/chat/completions"))
                    .timeout(timeout)
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(payload.toJSONString()))
                    .build();
            try {
                HttpResponse<String> response = HTTP.send(httpRequest,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() >= 400) {
                    throw new IllegalStateException("HTTP " + response.statusCode() + ": "
                            + response.body());
                }
                JSONObject body = JSONObject.parseObject(response.body());
                JSONObject choice = body.getJSONArray("choices").getJSONObject(0);
                JSONObject message = choice.getJSONObject("message");
                JSONObject usage = body.getJSONObject("usage");
                return LlmResponse.builder()
                        .content(message.getString("content"))
                        .finishReason(choice.getString("finish_reason"))
                        .usage(usage == null ? LlmUsage.empty() : LlmUsage.builder()
                                .promptTokens(usage.getInteger("prompt_tokens"))
                                .completionTokens(usage.getInteger("completion_tokens"))
                                .totalTokens(usage.getInteger("total_tokens"))
                                .build())
                        .build();
            } catch (HttpTimeoutException e) {
                throw new IllegalStateException("upstream read timeout", e);
            } catch (IOException e) {
                throw new IllegalStateException("model transport failure: " + e.getMessage(), e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("model call interrupted", e);
            }
        }

        @Override
        public StreamCall stream(LlmRequest request) {
            throw new UnsupportedOperationException("fake completion port is non-streaming");
        }
    }

    private static final class FakeOpenAiProcess implements AutoCloseable {
        private static final Pattern STARTED = Pattern.compile(
                "fake-openai listening on http://[^:]+:(\\d+) mode=(\\S+)");

        private final Process process;
        private final String controlBaseUrl;
        private final String baseUrl;

        private FakeOpenAiProcess(Process process, String controlBaseUrl) {
            this.process = process;
            this.controlBaseUrl = controlBaseUrl;
            this.baseUrl = controlBaseUrl + "/v1";
        }

        static FakeOpenAiProcess start() throws Exception {
            Path server = findServer();
            ProcessBuilder builder = new ProcessBuilder("node", server.toString());
            builder.redirectErrorStream(true);
            builder.environment().put("FAKE_OPENAI_HOST", "127.0.0.1");
            builder.environment().put("FAKE_OPENAI_PORT", "0");
            builder.environment().put("FAKE_OPENAI_TIMEOUT_MS", "1500");
            Process process = builder.start();
            LinkedBlockingQueue<String> lines = new LinkedBlockingQueue<>();
            Thread reader = new Thread(() -> {
                try (BufferedReader input = new BufferedReader(
                        new InputStreamReader(process.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = input.readLine()) != null) {
                        lines.add(line);
                    }
                } catch (IOException ignored) {
                    // process shutdown closes the stream
                }
            }, "fake-openai-output");
            reader.setDaemon(true);
            reader.start();

            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            StringBuilder output = new StringBuilder();
            while (System.nanoTime() < deadline) {
                String line = lines.poll(100, TimeUnit.MILLISECONDS);
                if (line == null) {
                    if (!process.isAlive()) {
                        break;
                    }
                    continue;
                }
                output.append(line).append('\n');
                Matcher matcher = STARTED.matcher(line);
                if (matcher.find()) {
                    String port = matcher.group(1);
                    return new FakeOpenAiProcess(process, "http://127.0.0.1:" + port);
                }
            }
            process.destroyForcibly();
            throw new IllegalStateException("fake-openai failed to start: " + output);
        }

        private static Path findServer() {
            Path current = Path.of(System.getProperty("user.dir")).toAbsolutePath();
            while (current != null) {
                Path candidate = current.resolve("scripts/hotspot/fake-openai/server.mjs");
                if (Files.isRegularFile(candidate)) {
                    return candidate;
                }
                current = current.getParent();
            }
            throw new IllegalStateException("scripts/hotspot/fake-openai/server.mjs not found");
        }

        String baseUrl() {
            return baseUrl;
        }

        void mode(String mode) {
            JSONObject body = new JSONObject();
            body.put("mode", mode);
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(controlBaseUrl + "/__control/mode"))
                    .timeout(Duration.ofSeconds(5))
                    .header("content-type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toJSONString()))
                    .build();
            try {
                HttpResponse<String> response = HTTP.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                if (response.statusCode() != 200) {
                    throw new IllegalStateException("fake mode switch failed: " + response.body());
                }
            } catch (IOException | InterruptedException e) {
                if (e instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                throw new IllegalStateException("fake mode switch failed", e);
            }
        }

        void reset() {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(controlBaseUrl + "/__control/reset"))
                    .timeout(Duration.ofSeconds(5))
                    .POST(HttpRequest.BodyPublishers.noBody())
                    .build();
            try {
                HTTP.send(request, HttpResponse.BodyHandlers.discarding());
            } catch (IOException e) {
                throw new IllegalStateException("fake log reset failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("fake log reset interrupted", e);
            }
        }

        JSONArray logs() {
            HttpRequest request = HttpRequest.newBuilder(
                            URI.create(controlBaseUrl + "/__control/requests"))
                    .timeout(Duration.ofSeconds(5))
                    .GET()
                    .build();
            try {
                HttpResponse<String> response = HTTP.send(request,
                        HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                JSONObject body = JSONObject.parseObject(response.body());
                return body.getJSONArray("requests");
            } catch (IOException e) {
                throw new IllegalStateException("fake log read failed", e);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("fake log read interrupted", e);
            }
        }

        @Override
        public void close() {
            process.destroy();
            try {
                if (!process.waitFor(2, TimeUnit.SECONDS)) {
                    process.destroyForcibly();
                }
            } catch (InterruptedException e) {
                process.destroyForcibly();
                Thread.currentThread().interrupt();
            }
        }
    }
}
