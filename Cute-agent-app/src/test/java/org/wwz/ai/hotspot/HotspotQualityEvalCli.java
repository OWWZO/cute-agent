package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.wwz.ai.application.hotspot.editorial.HotspotScoringService;
import org.wwz.ai.application.hotspot.events.HotspotRelationJudge;
import org.wwz.ai.application.hotspot.events.HotspotReportView;
import org.wwz.ai.application.hotspot.support.HotspotJson;
import org.wwz.ai.config.hotspot.HotspotIndustryPackLoader;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.model.Article;
import org.wwz.ai.domain.hotspot.model.Source;
import org.wwz.ai.domain.hotspot.provider.HotspotModelPort;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.BodyStatus;
import org.wwz.ai.types.hotspot.enums.SourceKind;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 用真实模型运行黄金样本评测，输出与 AIHOT eval-selection/eval-relations 报告兼容的 JSON。
 *
 * <p>仅位于测试作用域；默认不执行，需显式传入 HOTSPOT_QUALITY_EVAL=true。</p>
 */
public final class HotspotQualityEvalCli {

    private static final int CONCURRENCY = 6;

    private HotspotQualityEvalCli() {
    }

    public static void main(String[] args) throws Exception {
        run(args);
    }

    public static void run(String[] args) throws Exception {
        Path outDir = Path.of(option(args, "--out",
                env("HOTSPOT_EVAL_OUT", "target/hotspot-eval")));
        String baseUrl = option(args, "--base-url",
                env("HOTSPOT_EVAL_BASE_URL", env("MAGPIE_BASE_URL", "http://127.0.0.1:3425/v1")));
        String apiKey = option(args, "--api-key",
                env("HOTSPOT_EVAL_API_KEY", env("MAGPIE_API_KEY", "")));
        String model = option(args, "--model",
                env("HOTSPOT_EVAL_MODEL", "group/hy"));
        long reasoningTokens = Long.parseLong(option(args, "--reasoning-tokens",
                env("HOTSPOT_EVAL_REASONING_TOKENS", "4096")));
        String only = option(args, "--only", env("HOTSPOT_EVAL_ONLY", "all"));
        if (apiKey == null || apiKey.isBlank()) {
            throw new IllegalArgumentException("缺少模型密钥：请设置 HOTSPOT_EVAL_API_KEY 或 MAGPIE_API_KEY");
        }

        HotspotProperties properties = new HotspotProperties();
        properties.setSiteName("AI热点");
        HotspotIndustryPack industry = new HotspotIndustryPackLoader(properties).pack();
        MagpieModelPort modelPort = new MagpieModelPort(baseUrl, apiKey, model, reasoningTokens);
        HotspotScoringService scoring = new HotspotScoringService(modelPort, industry);

        Files.createDirectories(outDir);
        Path selectionPath = outDir.resolve("java-selection-report.json");
        Path relationsPath = outDir.resolve("java-relations-report.json");
        if (!"relations".equalsIgnoreCase(only)) {
            JSONObject selectionReport = runSelection(scoring, model, modelPort);
            Files.writeString(selectionPath, selectionReport.toJSONString(), StandardCharsets.UTF_8);
        }
        if (!"selection".equalsIgnoreCase(only)) {
            JSONObject relationsReport = runRelations(industry, model, modelPort);
            Files.writeString(relationsPath, relationsReport.toJSONString(), StandardCharsets.UTF_8);
        }

        JSONObject summary = new JSONObject(true);
        summary.put("model", model);
        summary.put("only", only);
        summary.put("promptTokens", modelPort.promptTokens());
        summary.put("completionTokens", modelPort.completionTokens());
        if (!"relations".equalsIgnoreCase(only)) {
            summary.put("selectionReport", selectionPath.toAbsolutePath().toString());
        }
        if (!"selection".equalsIgnoreCase(only)) {
            summary.put("relationsReport", relationsPath.toAbsolutePath().toString());
        }
        System.out.println(summary.toJSONString());
    }

    private static JSONObject runSelection(HotspotScoringService scoring, String model,
                                           MagpieModelPort modelPort) throws Exception {
        List<JSONObject> rows = readJsonl("/hotspot/golden/selection.jsonl");
        List<JSONObject> cases = runConcurrent(rows.stream()
                .map(row -> (Callable<JSONObject>) () -> selectionCase(scoring, row))
                .toList());
        return report(model, "selection", "prefilter+selection-score", cases, modelPort);
    }

    private static JSONObject selectionCase(HotspotScoringService scoring, JSONObject row) {
        String caseId = row.getString("caseId");
        JSONObject material = row.getJSONObject("material");
        JSONObject facts = row.getJSONObject("sourceFacts");
        JSONObject result = new JSONObject(true);
        result.put("caseId", caseId);
        result.put("title", material.getString("title"));
        result.put("gold", row.getJSONObject("gold").getString("decision"));
        result.put("decision", null);
        result.put("score", null);
        result.put("relevance", null);
        result.put("error", null);
        try {
            boolean isX = "x_search".equalsIgnoreCase(facts.getString("sourceKind"));
            String body = firstNonBlank(material.getString("bodyOriginal"), material.getString("bodyZh"));
            Article article = Article.builder()
                    .id("gold-" + caseId)
                    .sourceId("gold-source-" + caseId)
                    .revision(1)
                    .title(firstNonBlank(material.getString("originalTitle"), material.getString("title")))
                    .url("https://example.invalid/" + caseId)
                    .bodyText(isX ? null : body)
                    .xPost(isX ? xPost(material, body) : null)
                    .publishedAt(instant(material.getString("publishedAt")))
                    .bodyStatus(BodyStatus.OK)
                    .build();
            Source source = Source.builder()
                    .id("gold-source-" + caseId)
                    .name(material.getString("sourceName"))
                    .kind(sourceKind(facts.getString("sourceKind")))
                    .tier(tier(facts.getString("sourceTier")))
                    .ownerEntityId(facts.getBooleanValue("firstParty") ? "gold-owner" : null)
                    .build();
            HotspotScoringService.PrefilterResult prefilter = scoring.prefilter(article, source);
            result.put("relevance", prefilter.getRelevance() == null
                    ? null : prefilter.getRelevance().value());
            if (prefilter.getRelevance() == null
                    || prefilter.getRelevance() == org.wwz.ai.types.hotspot.enums.Relevance.BLOCK) {
                result.put("decision", "reject");
                return result;
            }
            HotspotScoringService.ScoreResult score = scoring.score(article, source, prefilter.getRelevance());
            if (score == null) {
                result.put("decision", "reject");
                return result;
            }
            result.put("decision", score.isSelected() ? "select" : "reject");
            result.put("score", score.getDisplayScore());
            result.put("firstScore", score.getFirstScore());
            result.put("secondScore", score.getSecondScore());
            result.put("threshold", score.getThreshold());
            return result;
        } catch (Exception e) {
            result.put("error", message(e));
            return result;
        }
    }

    private static JSONObject runRelations(HotspotIndustryPack industry, String model,
                                           MagpieModelPort metrics) throws Exception {
        List<JSONObject> rows = readJsonl("/hotspot/golden/relations.jsonl");
        HotspotRelationJudge judge = new HotspotRelationJudge(metrics, industry);
        List<JSONObject> cases = runConcurrent(rows.stream()
                .map(row -> (Callable<JSONObject>) () -> relationCase(judge, row))
                .toList());
        return report(model, "relations", "group-pair", cases, metrics);
    }

    private static JSONObject relationCase(HotspotRelationJudge judge, JSONObject row) {
        String caseId = row.getString("caseId");
        JSONObject result = new JSONObject(true);
        result.put("caseId", caseId);
        result.put("gold", row.getJSONObject("gold").getString("relation"));
        result.put("decision", null);
        result.put("confidence", null);
        result.put("a", null);
        result.put("b", null);
        result.put("difference", null);
        result.put("error", null);
        try {
            HotspotRelationJudge.Verdict verdict = judge.judgePair(
                    "relation-gold:" + caseId,
                    reportView(row.getJSONObject("a")),
                    reportView(row.getJSONObject("b")));
            result.put("decision", verdict.relation().name());
            result.put("confidence", verdict.confidence());
            result.put("a", verdict.a());
            result.put("b", verdict.b());
            result.put("difference", verdict.difference());
            return result;
        } catch (Exception e) {
            result.put("error", message(e));
            return result;
        }
    }

    private static HotspotReportView reportView(JSONObject raw) {
        JSONObject frame = raw.getJSONObject("frame");
        return new HotspotReportView(
                raw.getString("title"),
                raw.getString("source"),
                raw.getBooleanValue("firstParty"),
                instant(raw.getString("publishedAt")),
                raw.getString("publicationTime"),
                raw.getString("summary"),
                raw.getString("scope"),
                raw.getString("conditions"),
                frame == null ? null : new HotspotReportView.Frame(
                        frame.getString("subject"),
                        frame.getString("action"),
                        frame.getString("object"),
                        frame.getString("occurredAt")),
                raw.getString("sourceText"));
    }

    private static JSONObject report(String model, String kind, String prompt,
                                     List<JSONObject> cases, MagpieModelPort modelPort) {
        JSONObject meta = new JSONObject(true);
        meta.put("runner", "java-hotspot-quality-eval");
        meta.put("kind", kind);
        meta.put("model", model);
        meta.put("prompt", prompt);
        meta.put("n", cases.size());
        meta.put("createdAt", Instant.now().toString());
        meta.put("promptTokens", modelPort.promptTokens());
        meta.put("completionTokens", modelPort.completionTokens());

        JSONObject summary = new JSONObject(true);
        summary.put("model", model);
        summary.put("n", cases.size());
        summary.put("errors", cases.stream().filter(c -> c.getString("error") != null).count());

        JSONObject modelReport = new JSONObject(true);
        modelReport.put("summary", summary);
        modelReport.put("cases", cases);
        JSONObject models = new JSONObject(true);
        models.put(model, modelReport);
        JSONObject root = new JSONObject(true);
        root.put("meta", meta);
        root.put("models", models);
        return root;
    }

    private static <T> List<T> runConcurrent(List<Callable<T>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(CONCURRENCY);
        try {
            List<Future<T>> futures = new ArrayList<>();
            for (Callable<T> task : tasks) {
                futures.add(pool.submit(task));
            }
            List<T> out = new ArrayList<>(tasks.size());
            for (Future<T> future : futures) {
                try {
                    out.add(future.get());
                } catch (ExecutionException e) {
                    throw new IllegalStateException(message(e.getCause()), e.getCause());
                }
            }
            return out;
        } finally {
            pool.shutdownNow();
        }
    }

    private static List<JSONObject> readJsonl(String resource) throws IOException {
        List<JSONObject> rows = new ArrayList<>();
        try (InputStream in = HotspotQualityEvalCli.class.getResourceAsStream(resource)) {
            if (in == null) {
                throw new IOException("missing classpath resource: " + resource);
            }
            String text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            for (String line : text.split("\\r?\\n")) {
                String trimmed = line.trim();
                if (!trimmed.isEmpty() && !trimmed.startsWith("//")) {
                    rows.add(JSON.parseObject(trimmed));
                }
            }
        }
        return rows;
    }

    private static JSONObject xPost(JSONObject material, String body) {
        JSONObject post = new JSONObject(true);
        post.put("authorName", material.getString("sourceName"));
        post.put("handle", "");
        post.put("text", body != null ? body : material.getString("title"));
        return post;
    }

    private static SourceKind sourceKind(String raw) {
        if (raw == null) {
            return SourceKind.RSS;
        }
        for (SourceKind kind : SourceKind.values()) {
            if (kind.value().equalsIgnoreCase(raw)) {
                return kind;
            }
        }
        return SourceKind.EXTERNAL;
    }

    private static Tier tier(String raw) {
        if (raw == null) {
            return Tier.T2;
        }
        for (Tier tier : Tier.values()) {
            if (tier.value().equalsIgnoreCase(raw)) {
                return tier;
            }
        }
        return Tier.T2;
    }

    private static Instant instant(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(raw).toInstant();
        } catch (RuntimeException ignored) {
            return Instant.parse(raw);
        }
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String option(String[] args, String name, String fallback) {
        for (int i = 0; i < args.length - 1; i++) {
            if (name.equals(args[i])) {
                return args[i + 1];
            }
        }
        return fallback;
    }

    private static String env(String name, String fallback) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static String message(Throwable error) {
        String text = error.getMessage();
        return text == null || text.isBlank() ? error.getClass().getSimpleName() : text;
    }

    static final class MagpieModelPort implements HotspotModelPort {
        private final HttpClient http = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        private final String endpoint;
        private final String apiKey;
        private final String model;
        private final long reasoningTokens;
        private final AtomicLong promptTokens = new AtomicLong();
        private final AtomicLong completionTokens = new AtomicLong();

        MagpieModelPort(String baseUrl, String apiKey, String model, long reasoningTokens) {
            this.endpoint = baseUrl.replaceAll("/+$", "") + "/chat/completions";
            this.apiKey = apiKey;
            this.model = model;
            this.reasoningTokens = reasoningTokens;
        }

        @Override
        public ModelCompletion complete(ModelRequest request) {
            JSONObject body = new JSONObject(true);
            body.put("model", model);
            JSONArray messages = new JSONArray();
            if (request.getSystemPrompt() != null && !request.getSystemPrompt().isBlank()) {
                JSONObject system = new JSONObject(true);
                system.put("role", "system");
                system.put("content", request.getSystemPrompt());
                messages.add(system);
            }
            JSONObject user = new JSONObject(true);
            user.put("role", "user");
            user.put("content", request.getUserPrompt() == null ? "" : request.getUserPrompt());
            messages.add(user);
            body.put("messages", messages);
            body.put("temperature", request.getTemperature() == null ? 0d : request.getTemperature());
            body.put("max_tokens", maxTokens(request.getPurpose()) + reasoningTokens);
            body.put("response_format", Map.of("type", "json_object"));
            body.put("stream", false);
            String payload = body.toJSONString();

            RuntimeException last = null;
            for (int attempt = 1; attempt <= 3; attempt++) {
                try {
                    HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(endpoint))
                            .timeout(Duration.ofSeconds(120))
                            .header("Authorization", "Bearer " + apiKey)
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString(payload, StandardCharsets.UTF_8))
                            .build();
                    HttpResponse<String> response = http.send(httpRequest,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
                    if (response.statusCode() >= 200 && response.statusCode() < 300) {
                        return parse(response.body());
                    }
                    String detail = "magpie http " + response.statusCode() + ": "
                            + HotspotJson.truncate(response.body(), 400);
                    if (response.statusCode() == 429 || response.statusCode() >= 500) {
                        last = new IllegalStateException(detail);
                        sleep(attempt);
                        continue;
                    }
                    throw new IllegalStateException(detail);
                } catch (IOException e) {
                    last = new IllegalStateException("magpie request failed: " + e.getMessage(), e);
                    sleep(attempt);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new IllegalStateException("magpie request interrupted", e);
                }
            }
            throw last == null ? new IllegalStateException("magpie request failed") : last;
        }

        long promptTokens() {
            return promptTokens.get();
        }

        long completionTokens() {
            return completionTokens.get();
        }

        private ModelCompletion parse(String raw) {
            JSONObject root = JSON.parseObject(raw);
            JSONArray choices = root == null ? null : root.getJSONArray("choices");
            if (choices == null || choices.isEmpty()) {
                throw new IllegalStateException("magpie response missing choices");
            }
            JSONObject choice = choices.getJSONObject(0);
            JSONObject message = choice.getJSONObject("message");
            String content = message == null ? null : message.getString("content");
            String finish = choice.getString("finish_reason");
            if (content == null || content.isBlank()) {
                throw new IllegalStateException("magpie returned empty content (finish_reason=" + finish + ")");
            }
            JSONObject usage = root.getJSONObject("usage");
            if (usage != null) {
                promptTokens.addAndGet(usage.getLongValue("prompt_tokens"));
                completionTokens.addAndGet(usage.getLongValue("completion_tokens"));
            }
            return ModelCompletion.builder()
                    .model(root.getString("model"))
                    .content(content)
                    .finishReason(finish)
                    .usage(usage)
                    .build();
        }

        private static int maxTokens(String purpose) {
            if ("prefilter_article".equals(purpose)) {
                return 512;
            }
            if ("score_article".equals(purpose)) {
                return 1024;
            }
            if ("group_gray".equals(purpose) || "group_pair".equals(purpose)) {
                return 512;
            }
            return 1024;
        }

        private static void sleep(int attempt) {
            try {
                Thread.sleep(1000L * attempt);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }
}

