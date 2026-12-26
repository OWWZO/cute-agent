package org.wwz.ai.domain.hotspot.industry;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.domain.hotspot.events.GroupingPack;
import org.wwz.ai.domain.hotspot.selection.SelectionConfig;
import org.wwz.ai.domain.hotspot.selection.WordingRule;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Value
@Builder
public class HotspotIndustryPack {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{([A-Za-z][\\w.-]*)}}");

    @Builder.Default
    List<Category> categories = List.of();
    @Builder.Default
    SelectionConfig selection = SelectionConfig.builder().build();
    @Builder.Default
    List<WordingRule> wordingRules = List.of();
    @Builder.Default
    Map<String, String> prompts = Map.of();
    @Builder.Default
    Map<String, List<String>> vocabularies = Map.of();
    @Builder.Default
    Map<String, String> structurePromptVariables = Map.of();
    @Builder.Default
    List<TaxonomyEntity> entities = List.of();
    @Builder.Default
    GroupingPack groupingPack = GroupingPack.empty();
    @Builder.Default
    Map<String, Object> raw = Map.of();

    public String prompt(String name) {
        return prompts.getOrDefault(name, "");
    }

    public String renderPrompt(String name, Map<String, String> variables) {
        String template = prompts.get(name);
        if (template == null) {
            throw new IllegalArgumentException("unknown prompt: " + name);
        }
        Matcher matcher = PLACEHOLDER.matcher(template);
        StringBuilder out = new StringBuilder();
        while (matcher.find()) {
            String key = matcher.group(1);
            String value = variables == null ? null : variables.get(key);
            if (value == null) {
                throw new IllegalArgumentException("prompt " + name + ": no value for {{" + key + "}}");
            }
            matcher.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        matcher.appendTail(out);
        return out.toString();
    }

    public String promptVersion(String name) {
        String text = prompts.getOrDefault(name, "");
        try {
            byte[] hash = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return name + "@" + java.util.HexFormat.of().formatHex(hash).substring(0, 10);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    public Category category(String key) {
        if (key == null) {
            return null;
        }
        for (Category category : categories) {
            if (key.equals(category.getKey())) {
                return category;
            }
        }
        return null;
    }

    /**
     * 与 AIHOT 一致：按行业包顺序把同一 section 的多个分类合并成一个栏目，栏目 key 取首个分类 key。
     */
    public List<SectionDef> sections() {
        java.util.LinkedHashMap<String, SectionDef> seen = new java.util.LinkedHashMap<>();
        for (Category category : categories) {
            String label = category.getSection() == null || category.getSection().isBlank()
                    ? "行业动态" : category.getSection();
            seen.putIfAbsent(label, new SectionDef(category.getKey(), label));
        }
        if (seen.isEmpty()) {
            return List.of(new SectionDef("industry", "行业动态"));
        }
        return List.copyOf(seen.values());
    }

    public String sectionLabelOf(String categoryKey) {
        Category category = category(categoryKey);
        if (category != null && category.getSection() != null && !category.getSection().isBlank()) {
            return category.getSection();
        }
        List<SectionDef> defs = sections();
        for (SectionDef def : defs) {
            if ("industry".equals(def.key())) {
                return def.label();
            }
        }
        return defs.get(defs.size() - 1).label();
    }

    public String sectionKeyOf(String categoryKey) {
        String label = sectionLabelOf(categoryKey);
        for (SectionDef def : sections()) {
            if (def.label().equals(label)) {
                return def.key();
            }
        }
        return sections().get(0).key();
    }

    public String releaseCategory() {
        Object raw = this.raw.get("release");
        if (raw instanceof Map<?, ?> map && map.get("category") instanceof String value) {
            return value;
        }
        return null;
    }

    public String releaseTag() {
        Object raw = this.raw.get("release");
        if (raw instanceof Map<?, ?> map && map.get("tag") instanceof String value) {
            return value;
        }
        return null;
    }

    public String releaseLeadCategory() {
        Object raw = this.raw.get("release");
        if (raw instanceof Map<?, ?> map && map.get("leadCategory") instanceof String value) {
            return value;
        }
        return null;
    }

    public boolean isRelease(String categoryKey, Object tags) {
        String releaseCategory = releaseCategory();
        String releaseTag = releaseTag();
        if (releaseCategory == null || releaseTag == null || !releaseCategory.equals(categoryKey)) {
            return false;
        }
        if (tags instanceof Iterable<?> iterable) {
            for (Object tag : iterable) {
                if (releaseTag.equals(String.valueOf(tag))) {
                    return true;
                }
            }
            return false;
        }
        if (tags instanceof Object[] array) {
            for (Object tag : array) {
                if (releaseTag.equals(String.valueOf(tag))) {
                    return true;
                }
            }
            return false;
        }
        return tags != null && releaseTag.equals(String.valueOf(tags));
    }

    public record SectionDef(String key, String label) {
    }

    @Value
    @Builder
    public static class Category {
        String key;
        String label;
        String feedLabel;
        String section;
        String guide;
        String tagColor;
        boolean commentary;
    }
}
