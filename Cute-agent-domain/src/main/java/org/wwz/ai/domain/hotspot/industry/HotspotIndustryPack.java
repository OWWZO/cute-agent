package org.wwz.ai.domain.hotspot.industry;

import lombok.Builder;
import lombok.Value;
import org.wwz.ai.domain.hotspot.events.GroupingPack;
import org.wwz.ai.domain.hotspot.selection.SelectionConfig;
import org.wwz.ai.domain.hotspot.selection.WordingRule;

import java.util.List;
import java.util.Map;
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
