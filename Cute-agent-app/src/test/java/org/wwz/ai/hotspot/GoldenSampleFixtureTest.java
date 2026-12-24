package org.wwz.ai.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import org.junit.Assert;
import org.junit.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 校验 T152 固化的黄金样本：规模、字段、类别覆盖和热度规则自洽，不调用任何外部服务。
 */
public class GoldenSampleFixtureTest {

    private static final Set<String> SELECTION_DECISIONS = Set.of("select", "reject", "either");
    private static final Set<String> SELECTION_CATEGORIES = Set.of(
            "ai-models", "ai-products", "industry", "paper", "tip", "opinion");
    private static final Set<String> RELATIONS = Set.of(
            "SAME_OCCURRENCE", "SAME_STORY", "UNRELATED", "ROUNDUP");

    @Test
    public void selectionSamplesCoverDecisionsCategoriesAndLanguages() throws IOException {
        List<JSONObject> rows = jsonl("hotspot/golden/selection.jsonl");
        Assert.assertTrue(rows.size() >= 100 && rows.size() <= 200);
        Set<String> ids = new HashSet<>();
        Map<String, Integer> decisions = new HashMap<>();
        Set<String> tiers = new HashSet<>();
        Set<String> languages = new HashSet<>();
        for (JSONObject row : rows) {
            Assert.assertTrue("duplicate caseId " + row.getString("caseId"), ids.add(row.getString("caseId")));
            JSONObject material = row.getJSONObject("material");
            Assert.assertFalse(material.getString("title").isBlank());
            Assert.assertFalse(material.getString("sourceName").isBlank());
            Assert.assertNotNull(Instant.parse(material.getString("publishedAt")));
            JSONObject gold = row.getJSONObject("gold");
            String decision = gold.getString("decision");
            Assert.assertTrue("unexpected decision " + decision, SELECTION_DECISIONS.contains(decision));
            decisions.merge(decision, 1, Integer::sum);
            if (!"reject".equals(decision)) {
                Assert.assertTrue("missing category for " + row.getString("caseId"),
                        SELECTION_CATEGORIES.contains(gold.getString("category")));
            }
            Assert.assertFalse(gold.getString("reason").isBlank());
            JSONObject facts = row.getJSONObject("sourceFacts");
            tiers.add(facts.getString("sourceTier"));
            languages.add(facts.getString("language"));
        }
        Assert.assertTrue(decisions.getOrDefault("select", 0) >= 40);
        Assert.assertTrue(decisions.getOrDefault("reject", 0) >= 40);
        Assert.assertTrue(decisions.getOrDefault("either", 0) >= 10);
        Assert.assertTrue(tiers.containsAll(Set.of("T1", "T1_5", "T2")));
        Assert.assertTrue(languages.containsAll(Set.of("zh", "en")));
    }

    @Test
    public void relationSamplesCoverAllFourClasses() throws IOException {
        List<JSONObject> rows = jsonl("hotspot/golden/relations.jsonl");
        Assert.assertTrue(rows.size() >= 100 && rows.size() <= 200);
        Set<String> ids = new HashSet<>();
        Map<String, Integer> classes = new HashMap<>();
        for (JSONObject row : rows) {
            Assert.assertTrue(ids.add(row.getString("caseId")));
            for (String side : List.of("a", "b")) {
                JSONObject report = row.getJSONObject(side);
                Assert.assertFalse(report.getString("title").isBlank());
                Assert.assertFalse(report.getString("source").isBlank());
                Assert.assertNotNull(Instant.parse(report.getString("publishedAt")));
                Assert.assertFalse(report.getString("summary").isBlank());
            }
            String relation = row.getJSONObject("gold").getString("relation");
            Assert.assertTrue("unexpected relation " + relation, RELATIONS.contains(relation));
            classes.merge(relation, 1, Integer::sum);
            Assert.assertFalse(row.getJSONObject("gold").getString("reason").isBlank());
        }
        for (String relation : RELATIONS) {
            Assert.assertTrue("missing relation class " + relation, classes.getOrDefault(relation, 0) >= 20);
        }
    }

    @Test
    public void heatTop20IsSortedAndMatchesTheHalfLifeRule() throws IOException {
        JSONObject heat = resourceJson("hotspot/golden/heat-top20.json");
        Assert.assertEquals(48, heat.getIntValue("windowHours"));
        Assert.assertEquals(24, heat.getIntValue("halfLifeHours"));
        Instant at = Instant.parse(heat.getString("computedAt"));
        JSONArray entries = heat.getJSONArray("entries");
        Assert.assertEquals(20, entries.size());
        double previous = Double.MAX_VALUE;
        for (int i = 0; i < entries.size(); i++) {
            JSONObject entry = entries.getJSONObject(i);
            Assert.assertEquals(i + 1, entry.getIntValue("rank"));
            JSONObject expected = entry.getJSONObject("expected");
            double heatValue = expected.getDoubleValue("heat");
            Assert.assertTrue("heat top20 must be descending", heatValue <= previous);
            previous = heatValue;
            Assert.assertTrue(expected.getIntValue("participantCount") >= 2);
            Assert.assertEquals(roundOneDecimal(recomputeHeat(entry.getJSONArray("evidence"), at)),
                    heatValue, 0.0001d);
        }
    }

    @Test
    public void dailyReportsCoverNormalFollowUpAndEmptyDays() throws IOException {
        JSONObject daily = resourceJson("hotspot/golden/daily-reports.json");
        JSONArray issues = daily.getJSONArray("issues");
        Assert.assertTrue(issues.size() >= 3 && issues.size() <= 5);
        boolean sawNormal = false;
        boolean sawFollowUp = false;
        boolean sawEmpty = false;
        for (int i = 0; i < issues.size(); i++) {
            JSONObject issue = issues.getJSONObject(i);
            Instant start = Instant.parse(issue.getString("windowStart"));
            Instant end = Instant.parse(issue.getString("windowEnd"));
            Assert.assertEquals(Duration.ofHours(24), Duration.between(start, end));
            JSONObject expected = issue.getJSONObject("expected");
            JSONArray main = expected.getJSONArray("mainEntryIds");
            if (Boolean.TRUE.equals(expected.getBoolean("emptyDay"))) {
                sawEmpty = true;
                Assert.assertEquals("今日安静，无大事发生", expected.getString("leadTitle"));
                Assert.assertTrue(main.isEmpty());
                continue;
            }
            sawNormal = true;
            Assert.assertTrue(main.size() >= 1);
            Assert.assertNotNull(expected.getString("leadItemId"));
            Set<String> candidateIds = new HashSet<>();
            JSONArray candidates = issue.getJSONArray("candidates");
            for (int j = 0; j < candidates.size(); j++) {
                candidateIds.add(candidates.getJSONObject(j).getString("id"));
            }
            Assert.assertTrue(candidateIds.containsAll(main));
            if (!expected.getJSONArray("followUpStoryIds").isEmpty()) {
                sawFollowUp = true;
            }
        }
        Assert.assertTrue(sawNormal && sawFollowUp && sawEmpty);
    }

    @Test
    public void publicOutletSamplesCoverEveryMajorSurface() throws IOException {
        JSONObject outlets = resourceJson("hotspot/golden/public-outlets.json");
        JSONArray fixtures = outlets.getJSONArray("fixtures");
        Assert.assertTrue(fixtures.size() >= 20);
        Set<String> ids = new HashSet<>();
        Set<String> covered = new HashSet<>();
        for (int i = 0; i < fixtures.size(); i++) {
            JSONObject fixture = fixtures.getJSONObject(i);
            Assert.assertTrue(ids.add(fixture.getString("id")));
            Assert.assertFalse(fixture.getString("pathAIHOT").isBlank());
            Assert.assertFalse(fixture.getString("pathJava").isBlank());
            Assert.assertNotNull(fixture.getJSONObject("expect"));
            String path = fixture.getString("pathAIHOT");
            if (path.contains("/api/v1/items")) covered.add("api-items");
            if (path.contains("/api/v1/agent")) covered.add("agent-markdown");
            if (path.endsWith(".xml") && path.contains("feed")) covered.add("rss");
            if (path.endsWith("/sitemap.xml")) covered.add("sitemap");
            if (path.endsWith("/openapi-v1.json")) covered.add("openapi");
            if (path.contains("/api/mcp")) covered.add("mcp");
            if (path.contains("withdrawn")) covered.add("withdrawn");
            if (path.contains("/api/v1/dailies")) covered.add("reports");
        }
        Assert.assertTrue(covered.containsAll(Set.of(
                "api-items", "agent-markdown", "rss", "sitemap", "openapi", "mcp", "withdrawn", "reports")));
    }

    @Test
    public void manifestMatchesSampleCounts() throws IOException {
        JSONObject manifest = resourceJson("hotspot/golden/manifest.json");
        JSONObject counts = manifest.getJSONObject("counts");
        Assert.assertEquals(120, counts.getIntValue("selection"));
        Assert.assertEquals(120, counts.getIntValue("relations"));
        Assert.assertEquals(20, counts.getIntValue("heatTop20"));
        Assert.assertEquals(4, counts.getIntValue("dailyReportIssues"));
        Assert.assertEquals(24, counts.getIntValue("publicOutlets"));
        Assert.assertEquals("ai-drafted-pending-user-spot-check", manifest.getString("labelReviewStatus"));
    }

    private static double recomputeHeat(JSONArray evidence, Instant at) {
        Instant windowStart = at.minus(Duration.ofHours(48));
        Map<String, Instant> latest = new HashMap<>();
        for (int i = 0; i < evidence.size(); i++) {
            JSONObject row = evidence.getJSONObject(i);
            Instant observed = Instant.parse(row.getString("observedAt"));
            if (!observed.isAfter(at) && observed.isAfter(windowStart)) {
                latest.merge(row.getString("participantKey"), observed,
                        (left, right) -> left.isAfter(right) ? left : right);
            }
        }
        double heat = 0d;
        for (Instant observed : latest.values()) {
            double hours = Duration.between(observed, at).toMillis() / 3_600_000d;
            heat += Math.pow(0.5d, hours / 24d);
        }
        return heat;
    }

    private static double roundOneDecimal(double heat) {
        return Math.round(heat * 100d) / 10d;
    }

    private static JSONObject resourceJson(String name) throws IOException {
        return JSON.parseObject(resourceText(name));
    }

    private static List<JSONObject> jsonl(String name) throws IOException {
        List<JSONObject> rows = new ArrayList<>();
        for (String line : resourceText(name).split("\\R")) {
            String trimmed = line.trim();
            if (!trimmed.isEmpty() && !trimmed.startsWith("//")) {
                rows.add(JSON.parseObject(trimmed));
            }
        }
        return rows;
    }

    private static String resourceText(String name) throws IOException {
        ClassLoader loader = GoldenSampleFixtureTest.class.getClassLoader();
        try (InputStream in = loader.getResourceAsStream(name)) {
            Assert.assertNotNull("missing fixture " + name, in);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
