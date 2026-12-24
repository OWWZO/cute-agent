package org.wwz.ai.config.hotspot;

import com.alibaba.fastjson.JSON;
import com.alibaba.fastjson.JSONArray;
import com.alibaba.fastjson.JSONObject;
import com.alibaba.fastjson.parser.Feature;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;
import org.wwz.ai.domain.hotspot.events.GroupingPack;
import org.wwz.ai.domain.hotspot.industry.HotspotIndustryPack;
import org.wwz.ai.domain.hotspot.industry.TaxonomyEntity;
import org.wwz.ai.domain.hotspot.selection.SelectionConfig;
import org.wwz.ai.domain.hotspot.selection.WordingRule;
import org.wwz.ai.types.hotspot.config.HotspotProperties;
import org.wwz.ai.types.hotspot.enums.Tier;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 从行业包 JSON 和 Markdown 提示词装载配置；改文案或门槛不需要改 Java 代码。
 */
@Component
public class HotspotIndustryPackLoader {

    private static final Pattern INCLUDE = Pattern.compile("\\{\\{>\\s*([A-Za-z][\\w.-]*)\\s*}}");
    private static final Pattern SITE_NAME = Pattern.compile("\\{\\{siteName}}");

    private final HotspotIndustryPack pack;

    public HotspotIndustryPackLoader(HotspotProperties properties) {
        JSONObject taxonomy = readJson("hotspot/taxonomy.json");
        JSONObject selection = readJson("hotspot/selection.json");
        JSONObject wording = readJson("hotspot/wording.json");
        Map<String, String> prompts = loadPrompts(properties.getSiteName());
        this.pack = HotspotIndustryPack.builder()
                .categories(categories(taxonomy.getJSONArray("categories")))
                .selection(selection(selection))
                .wordingRules(wording(wording))
                .prompts(prompts)
                .vocabularies(vocabularies(taxonomy))
                .structurePromptVariables(structurePromptVariables(taxonomy))
                .entities(entities(taxonomy))
                .groupingPack(groupingPack(taxonomy.getJSONObject("groupingPack")))
                .raw(raw(taxonomy))
                .build();
    }

    public HotspotIndustryPack pack() {
        return pack;
    }

    private static List<HotspotIndustryPack.Category> categories(JSONArray array) {
        if (array == null) {
            return List.of();
        }
        List<HotspotIndustryPack.Category> out = new ArrayList<>();
        for (Object item : array) {
            JSONObject row = (JSONObject) item;
            out.add(HotspotIndustryPack.Category.builder()
                    .key(row.getString("key"))
                    .label(row.getString("label"))
                    .feedLabel(row.getString("feedLabel"))
                    .section(row.getString("section"))
                    .guide(row.getString("guide"))
                    .tagColor(row.getString("tagColor"))
                    .commentary(row.getBooleanValue("commentary"))
                    .build());
        }
        return List.copyOf(out);
    }

    private static SelectionConfig selection(JSONObject root) {
        Map<Tier, Integer> thresholds = new LinkedHashMap<>();
        JSONObject rawThresholds = root == null ? null : root.getJSONObject("thresholds");
        if (rawThresholds != null) {
            for (Tier tier : Tier.values()) {
                if (rawThresholds.containsKey(tier.value())) {
                    thresholds.put(tier, rawThresholds.getIntValue(tier.value()));
                }
            }
        }
        Map<String, Integer> classes = new LinkedHashMap<>();
        JSONObject rawClasses = root == null ? null : root.getJSONObject("classes");
        if (rawClasses != null) {
            for (String key : rawClasses.keySet()) {
                JSONObject value = rawClasses.getJSONObject(key);
                if (value != null && value.containsKey("threshold")) {
                    classes.put(key, value.getIntValue("threshold"));
                }
            }
        }
        return SelectionConfig.builder()
                .tierThresholds(thresholds.isEmpty()
                        ? SelectionConfig.builder().build().getTierThresholds() : Map.copyOf(thresholds))
                .classThresholds(classes.isEmpty()
                        ? SelectionConfig.builder().build().getClassThresholds() : Map.copyOf(classes))
                .understandFloor(root == null ? 50 : root.getIntValue("understandFloor"))
                .browseFloor(root == null ? 40 : root.getIntValue("browseFloor"))
                .build();
    }

    private static List<WordingRule> wording(JSONObject root) {
        if (root == null) {
            return List.of();
        }
        JSONArray rules = root.getJSONArray("readerWording");
        if (rules == null) {
            return List.of();
        }
        List<WordingRule> out = new ArrayList<>();
        for (Object item : rules) {
            String source = null;
            String replacement = "";
            if (item instanceof JSONArray pair && pair.size() >= 2) {
                source = pair.getString(0);
                replacement = pair.getString(1);
            } else if (item instanceof JSONObject row) {
                source = row.getString("source");
                if (source == null) {
                    source = row.getString("pattern");
                }
                if (source == null) {
                    source = row.getString("match");
                }
                replacement = row.getString("replacement");
                if (replacement == null) {
                    replacement = row.getString("replace");
                }
            }
            if (source != null && !source.isBlank()) {
                out.add(WordingRule.builder()
                        .pattern(Pattern.compile(source, Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE))
                        .replacement(replacement == null ? "" : replacement)
                        .build());
            }
        }
        return List.copyOf(out);
    }

    private static Map<String, List<String>> vocabularies(JSONObject taxonomy) {
        Map<String, List<String>> out = new LinkedHashMap<>();
        for (String key : List.of("plainTerms", "itemTypes", "categoryTags",
                "topicTags", "entityTags", "publisherDomains", "identityContextAliases")) {
            JSONArray array = taxonomy.getJSONArray(key);
            if (array != null) {
                out.put(key, array.toJavaList(String.class));
            }
        }
        return Map.copyOf(out);
    }

    private static Map<String, String> structurePromptVariables(JSONObject taxonomy) {
        JSONArray categories = taxonomy.getJSONArray("categories");
        List<String> guideLines = new ArrayList<>();
        int categoryCount = 0;
        if (categories != null) {
            for (Object item : categories) {
                JSONObject category = (JSONObject) item;
                categoryCount++;
                guideLines.add("- " + category.getString("key") + "（"
                        + category.getString("label") + "）：" + category.getString("guide"));
            }
        }
        Map<String, String> out = new LinkedHashMap<>();
        out.put("categoryCount", chineseCount(categoryCount));
        out.put("categoryGuide", String.join("\n", guideLines));
        out.put("categoryTags", joinStrings(taxonomy.getJSONArray("categoryTags"), "、"));
        out.put("topicTags", joinStrings(taxonomy.getJSONArray("topicTags"), "、"));
        out.put("entityTags", joinStrings(taxonomy.getJSONArray("entityTags"), "、"));
        out.put("entities", promptEntities(taxonomy.getJSONObject("entities")));
        return Map.copyOf(out);
    }

    private static String promptEntities(JSONObject entities) {
        if (entities == null) {
            return "";
        }
        List<String> rows = new ArrayList<>();
        for (Map.Entry<String, Object> entry : entities.entrySet()) {
            if (!(entry.getValue() instanceof JSONObject entity) || entity.getBooleanValue("ownerOnly")) {
                continue;
            }
            List<String> aliases = entity.getJSONArray("aliases") == null
                    ? List.of() : entity.getJSONArray("aliases").toJavaList(String.class);
            String names = aliases.stream().limit(3).collect(java.util.stream.Collectors.joining("/"));
            rows.add(entry.getKey() + "（" + names + "）");
        }
        return String.join("，", rows);
    }

    private static String joinStrings(JSONArray array, String separator) {
        if (array == null) {
            return "";
        }
        return String.join(separator, array.toJavaList(String.class));
    }

    private static String chineseCount(int count) {
        String[] zh = {"零", "一", "二", "三", "四", "五", "六", "七", "八", "九", "十", "十一", "十二"};
        return count >= 0 && count < zh.length ? zh[count] : String.valueOf(count);
    }

    private static List<TaxonomyEntity> entities(JSONObject taxonomy) {
        JSONArray lexicon = taxonomy.getJSONArray("identityLexicon");
        if (lexicon == null) {
            return List.of();
        }
        JSONObject known = taxonomy.getJSONObject("entities");
        List<TaxonomyEntity> out = new ArrayList<>();
        for (Object item : lexicon) {
            JSONObject row = (JSONObject) item;
            String id = row.getString("id");
            List<String> aliases = new ArrayList<>();
            JSONObject metadata = known == null ? null : known.getJSONObject(id);
            if (metadata != null && metadata.getJSONArray("aliases") != null) {
                aliases.addAll(metadata.getJSONArray("aliases").toJavaList(String.class));
            }
            List<Pattern> patterns = patterns(row.getJSONArray("patterns"));
            out.add(TaxonomyEntity.builder()
                    .id(id)
                    .name(row.getString("name"))
                    .aliases(List.copyOf(new LinkedHashSet<>(aliases)))
                    .patterns(patterns)
                    .build());
        }
        return List.copyOf(out);
    }

    private static GroupingPack groupingPack(JSONObject root) {
        if (root == null) {
            return GroupingPack.empty();
        }
        List<GroupingPack.EntityPattern> entities = new ArrayList<>();
        JSONArray rawEntities = root.getJSONArray("entities");
        if (rawEntities != null) {
            for (Object item : rawEntities) {
                JSONObject row = (JSONObject) item;
                Pattern pattern = pattern(row.getJSONObject("pattern"));
                if (pattern != null) {
                    entities.add(new GroupingPack.EntityPattern(row.getString("id"), pattern));
                }
            }
        }
        List<GroupingPack.BenchmarkPattern> benchmarks = new ArrayList<>();
        JSONArray rawBenchmarks = root.getJSONArray("benchmarks");
        if (rawBenchmarks != null) {
            for (Object item : rawBenchmarks) {
                JSONObject row = (JSONObject) item;
                Pattern pattern = pattern(row.getJSONObject("pattern"));
                if (pattern != null) {
                    benchmarks.add(new GroupingPack.BenchmarkPattern(row.getString("id"), pattern));
                }
            }
        }
        Map<String, String> aliases = new LinkedHashMap<>();
        JSONObject rawAliases = root.getJSONObject("familyAliases");
        if (rawAliases != null) {
            rawAliases.forEach((key, value) -> aliases.put(key, String.valueOf(value)));
        }
        return GroupingPack.builder()
                .entities(List.copyOf(entities))
                .productFamilies(strings(root.getJSONArray("productFamilies")))
                .familyAliases(Map.copyOf(aliases))
                .ambiguousBareFamilies(strings(root.getJSONArray("ambiguousBareFamilies")))
                .hostSurfaces(patterns(root.getJSONArray("hostSurfaces")))
                .benchmarks(List.copyOf(benchmarks))
                .researchOrgs(strings(root.getJSONArray("researchOrgs")))
                .rollingUrlPrefixes(strings(root.getJSONArray("rollingUrlPrefixes")))
                .build();
    }

    private static List<Pattern> patterns(JSONArray array) {
        if (array == null) {
            return List.of();
        }
        List<Pattern> out = new ArrayList<>();
        for (Object item : array) {
            Pattern pattern = item instanceof JSONObject row
                    ? pattern(row) : compile(String.valueOf(item), "");
            if (pattern != null) {
                out.add(pattern);
            }
        }
        return List.copyOf(out);
    }

    private static List<String> strings(JSONArray array) {
        return array == null ? List.of() : List.copyOf(array.toJavaList(String.class));
    }

    private static Pattern pattern(JSONObject row) {
        return row == null ? null : compile(row.getString("source"), row.getString("flags"));
    }

    private static Pattern compile(String source, String flags) {
        if (source == null || source.isBlank()) {
            return null;
        }
        int options = Pattern.UNICODE_CASE;
        String value = flags == null ? "" : flags;
        if (value.contains("i")) {
            options |= Pattern.CASE_INSENSITIVE;
        }
        if (value.contains("m")) {
            options |= Pattern.MULTILINE;
        }
        if (value.contains("s")) {
            options |= Pattern.DOTALL;
        }
        if (value.contains("u")) {
            options |= Pattern.UNICODE_CHARACTER_CLASS;
        }
        return Pattern.compile(source, options);
    }

    private static Map<String, Object> raw(JSONObject taxonomy) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (String key : List.of("release", "plainTerms", "tagSynonyms", "tagDisplay",
                "publisherDomains", "identityContextAliases")) {
            Object value = taxonomy.get(key);
            if (value != null) {
                out.put(key, value);
            }
        }
        return Map.copyOf(out);
    }

    private static Map<String, String> loadPrompts(String siteName) {
        Map<String, String> raw = new LinkedHashMap<>();
        try {
            Resource[] resources = new PathMatchingResourcePatternResolver()
                    .getResources("classpath*:/hotspot/prompts/*.md");
            for (Resource resource : resources) {
                String filename = resource.getFilename();
                if (filename == null || !filename.endsWith(".md")) {
                    continue;
                }
                raw.put(filename.substring(0, filename.length() - 3), read(resource));
            }
        } catch (IOException e) {
            throw new IllegalStateException("failed to scan hotspot prompts", e);
        }
        Map<String, String> out = new LinkedHashMap<>();
        for (String name : raw.keySet()) {
            String expanded = expand(name, raw, new ArrayList<>());
            out.put(name, SITE_NAME.matcher(expanded).replaceAll(Matcher.quoteReplacement(siteName)));
        }
        return Map.copyOf(out);
    }

    private static String expand(String name, Map<String, String> raw, List<String> stack) {
        String text = raw.get(name);
        if (text == null) {
            throw new IllegalStateException("missing prompt include: " + name);
        }
        if (stack.contains(name)) {
            List<String> chain = new ArrayList<>(stack);
            chain.add(name);
            throw new IllegalStateException("prompt include cycle: " + String.join(" -> ", chain));
        }
        List<String> next = new ArrayList<>(stack);
        next.add(name);
        Matcher matcher = INCLUDE.matcher(text);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            matcher.appendReplacement(out, Matcher.quoteReplacement(
                    expand(matcher.group(1), raw, next)));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    private static JSONObject readJson(String path) {
        try (InputStream in = Thread.currentThread().getContextClassLoader().getResourceAsStream(path)) {
            if (in == null) {
                throw new IllegalStateException("missing hotspot resource: " + path);
            }
            return JSON.parseObject(new String(in.readAllBytes(), StandardCharsets.UTF_8),
                    Feature.OrderedField);
        } catch (IOException e) {
            throw new IllegalStateException("failed to read hotspot resource: " + path, e);
        }
    }

    private static String read(Resource resource) throws IOException {
        try (InputStream in = resource.getInputStream()) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
